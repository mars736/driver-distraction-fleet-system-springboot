# Hadoop 司机长期安全评级

## 计分范围

司机从注册起，到本批截止时刻，已完整进入 HDFS 的历史分心告警参与计算。
对 SMS_ALERT 和 BACKLOG 按告警编号取截止时间内的最新版本。OPEN（待复核）开始扣分，CONFIRMED 保留对该告警的一次扣分，REVOKED 恢复扣分。
速度未知和注册前的事件不计分。

短信告警基础扣 8 分，后台告警基础扣 2 分。每条扣分乘以 0.5 的「距事发天数 ÷ 180」次方，100 分减去总扣分后最低为 0，四舍五入保留 1 位小数。按显示分数分级。S ≥ 95，A ≥ 85，B ≥ 70，C ≥ 60，其余为 D。零违规司机为 100.0 分。hasDrivingHistory 表示截止前有已完成的运输任务。

## 单司机即时更新

长期评级启用时，在 HDFS 确认待复核、确认或撤销版本同步成功后登记单司机重算。
单司机重算和 Hadoop 全量作业执行同样的最新版本和状态规则。视频和关键帧的可用性由证据任务维护。
后端用已确认写入 HDFS 的归档事件索引获取司机的历史版本，按上述同一公式计算。归档暂时失败时，界面继续显示已有结果。
重算任务按司机合并，批量归档中的多条变化可以共用一次计算。后端默认每 3 秒检查可处理的重算，整体延迟还包含告警归档等待时间。
每周批次继续更新全体司机的时间衰减。司机档案和高要求订单共用同一份最新评级，发布时间更晚的旧周批不会覆盖截止时间更新的单司机评分。

## 部署和运行

1. 正式数据库按顺序完成前几批迁移，执行 src/main/resources/db/migrations/20261128_driver_safety_rating.sql、20261201_alert_hdfs_layout_and_live_rating.sql 和 20261202_hdfs_archive_owner.sql。新库使用 schema.sql。
2. 在 node1 创建 HDFS 目录 /fleet-safety/ratings 并将其授予 Spring Boot 与 Hadoop 运行账号。教学集群沿用 Admin1。本模块单独使用 /fleet-safety/ratings/yarn-staging，原集群暂存目录的权限按原配置管理。
3. 将仓库的 tools/driver-safety-rating 目录复制到 node1。确保 hadoop、mapred、javac、jar 和 flock 已在 PATH 中。用当前 Hadoop 集群的 Java 8 编译作业，Spring Boot 继续使用 JDK 21。

升级计分规则时先暂停归档和评分调度，等运行中的评分批次结束，再执行迁移、替换 Hadoop JAR 并启动新版后端。

~~~bash
cd ~/driver-safety-rating
bash build.sh
export HADOOP_USER_NAME=Admin1
nohup bash run.sh target/driver-safety-rating.jar /fleet-safety/ratings /fleet-safety/alert-events > rating-worker.log 2>&1 &
~~~

持续模式只需在一台边缘节点运行一个实例。命令末尾可加 --once，只处理这一轮已经准备好的待处理批次。正式部署让系统服务在虚拟机重启后拉起该进程。HDFS 文件清单、版本号与实际作业输出是评级输入和结果的可追溯依据。

4. 在后端本机配置启用告警归档与长期评级，HDFS 连接沿用 [告警归档联调](alert-hdfs-archive.md)。

~~~yaml
alert:
  archive:
    enabled: true
driver-safety-rating:
  enabled: true
  directory: /fleet-safety/ratings
~~~

应用默认每周一北京时间 02:00 后发起一批。停机错过时，在下次启动补最近一次周期，截止时间取该批实际创建时刻。管理员可手动重算。同一时刻只有一批，回填或归档仍有积压时，批次保留在 PENDING。就绪后把司机名单和归档文件清单冻结为同一批输入，再经 HDFS 交接给 node1。

YARN 第一步按告警 ID 选截止前最新版本，第二步按司机汇总并为零违规司机输出分数。后端校验作业编号、结果等级和司机集合，在同一 MySQL 事务发布新批。失败时页面保留上一批，作业编号可用于查看 YARN 日志。超过 6 小时仍未完成的任务失败，修复原因后可手动重算。

## 管理端接口

| 操作 | 接口 | 说明 |
| --- | --- | --- |
| 手动重算 | POST /api/operations/driver-safety-rating/batches | 可传空请求体或空对象，202 返回批次编号。运行中返回 409，未启用返回 503 |
| 查批次 | GET /api/operations/driver-safety-rating/batches/{id} | 返回 dataAsOf、publishedAt、stage1ApplicationId、stage2ApplicationId、ruleVersion 和错误说明 |
| 司机档案 | GET /api/drivers 和 GET /api/drivers/{id} | 已发布结果在 safetyRating 中，字段含 batchId、score、level、dataAsOf、publishedAt、hasDrivingHistory |

批次状态为 PENDING、RUNNING、PUBLISHED、FAILED。单司机重算发布后也有 batchId，两个 YARN 作业 ID 为空。字段 safetyRating 缺失时页面显示「暂无评级」，hasDrivingHistory 为 false 时可提示「暂无驾驶记录」。现有月度评分继续由 /api/scores 提供。高要求订单的评级准入及确认规则见 [运输订单与派单联调](transport-orders.md)。

## 验收

- 确认 HDFS 归档已完成后，用管理员账号发起评级，查看两条 YARN 作业进入 SUCCEEDED，再刷新司机管理页。
- 六名合成司机可验证 100.0/S、92.0/A、76.0/B、66.0/C、52.0/D 和 96.0/S。样本可覆盖注册前提醒、已撤销告警、截止后裁决、重复版本和 180 天半衰期。
- 创建一条待复核告警，等待归档并检查对应司机扣分。确认后仍只计一次，撤销并归档后检查分数恢复。
- 在有单司机新版评级时补发一个截止时间较早的周批，确认司机档案与派单仍选择较新的结果。
- 暂时断开节点作业提交或注入损坏结果，验证之前发布的评级仍然可查。
