# Hadoop 司机长期安全评级

## 计算与读取

告警新增、确认或撤销后，先写入 HDFS。已归档的变化进入司机重算队列。同一司机排队期间的多条变化合并，作业运行中的变化会安排下一批。建档、工号变更和转队会安排新路径的评分，已有司机通过首次全量批次初始化。

单司机、手动和每日全量都在 node1 提交同一套两个 MapReduce 作业。第一阶段按告警 ID 取截止时间内的最新修订，筛选注册后发生的有效告警。OPEN 和 CONFIRMED 计分，REVOKED 排除。第二阶段按司机汇总，包含来自名单的零告警司机。SMS_ALERT 基础扣 8 分，BACKLOG 扣 2 分，按事发至截止的时间每 180 天减半。100 分减去总扣分并加上安全驾驶奖励，结果限制在 0 到 100 分并四舍五入到一位小数。S ≥ 95，A ≥ 85，B ≥ 70，C ≥ 60，其余 D。

安全驾驶日按运输任务的实际执行区间和北京时间判断。结束时刻不计入区间。跨天按天算，同一天多单只算一天，今天的数据在当天结束后结算。实际出任务当天有有效违规则重新累计，没出任务的日期跳过。每连续 5 个安全驾驶日奖励 2 分，最近 30 个已结束自然日内的奖励最多计入 10 分。全量调度的周期边界为北京时间每天 02:00。

MapReduce 成功后，Hadoop 先写历史评分，再发布司机的 current.json。发布顺序比较输入版本和计算截止时间。高要求派单在事务内再读一次 HDFS，写入任务时只保存历史文件引用。归档尚未完成、评分仍未覆盖新输入或 HDFS 读取失败时，高要求派单返回 RATING_UNAVAILABLE。普通订单继续按业务条件判断资格。

MySQL 保存调度和归档进度、冻结的输入清单索引及派单引用。长期评分结果和历史派单快照从 HDFS 读取。月度评分继续由 /api/scores 提供。

## HDFS 目录

| 路径（相对 /fleet-safety/ratings） | 用途 |
| --- | --- |
| drivers/F001/F001D002/current.json | 司机当前正式评分 |
| drivers/F001/F001D002/history/2026-12-03/rating-093012-001.json | 不可变评分历史 |
| alert-input/F001/F001D002/2026-12-03/alerts-092958-001-00000047-000001.jsonl | Hadoop 按司机生成的输入文件，末两段是该组首条告警编号和修订号 |
| batches/2026-12-03/driver-F001-F001D002-092959-001/ | 指定司机的批次 |
| batches/2026-12-03/full-020000-001/ | 全量批次 |
| batch-index.json | 批次 UUID 与命名路径的索引 |
| dispatch-history/legacy/ | 一次性迁移的旧派单评级快照 |
| yarn-staging/ | YARN 提交资源和日志 |

名称中的时间为北京时间，HHmmss 后接三位毫秒。JSONL 日期是原归档批次的日期，告警发生时间以行内 capturedAt 为准。车队和司机目录使用车队号和工号。

每批包含 request.json、roster.tsv、source-manifest.txt、manifest.txt、ready.ok 和 outcome.json。新版批次的 task-intervals.tsv 冻结司机的实际任务区间。source-manifest.txt 引向原始归档文件，manifest.txt 引向 Hadoop 分组整理后的文件。attempt-001/eligible-alerts/part-r-00000 每行记录司机、事发时间、类型和告警 ID。第二阶段产生每位司机的分数和等级，并发布奖励分和下一组的累计天数。每个成功阶段有 _SUCCESS。

## 部署顺序

1. 先在独立 HDFS 根目录试跑新 JAR。对已有目录，保留旧 UUID 批次和原始 JSONL，确认所有已归档的 MySQL 批次都能找到对应原始文件。原始告警证据目录 /fleet-safety/fleets 保持正常归档。新格式可先从旧格式原始归档构建评分输入。
2. 暂停旧后端和评分提交程序，确认没有旧 YARN 评分应用仍在运行。已有库按顺序执行尚未应用的 src/main/resources/db/migrations/20261203_hdfs_rating_publication.sql 和 src/main/resources/db/migrations/20261209_safe_driving_rewards.sql，新库直接执行 schema.sql。旧批次的 week_key 保留当时的每周调度日期，新批次使用 day_key。
3. 若旧原始目录位于 ratings/alert-input/date=…，建议把这些原始分区完整复制到 /fleet-safety/archive/alert-events，核对文件集合后更新 Spring Boot 的 alert.archive.directory 与提交脚本的归档参数。先验证新根路径可以读取，再归档原路径中的旧分区。其它旧 UUID 批次和现场资料可以归档到原 ratings 根以外，保留原样。
4. 将 tools/driver-safety-rating 复制到 node1，使用集群 JDK 8 执行 build.sh。node2 和 node3 沿用现有 YARN 配置。确认新程序可以读原始归档、写 ratings 及 YARN 暂存目录，然后启动一个持续提交实例。
5. 启动新版后端并确认首次全量批次成功。核对司机管理、高要求候选、Agent 和确认派单是否读取同一个结果。核对派单历史的 HDFS 文件引用以及月度评分接口的原有数据。若切换需回退，停止新版提交程序，恢复旧后端和原始归档配置，保留新版结果供复盘。

启动示例（在 node1 的新版工具目录执行）

~~~bash
export HADOOP_USER_NAME=Admin1
bash build.sh
nohup bash run.sh target/driver-safety-rating.jar /fleet-safety/ratings /fleet-safety/archive/alert-events \
  > rating-worker.log 2>&1 &
~~~

如果原始归档尚未搬迁，第三个参数使用当前 Spring Boot 的 alert.archive.directory。末尾追加 --once 可只扫描一次。同一评级根目录只运行一个写入实例。批次成功后在 HDFS 查看 outcome.json 和 current.json，并可在 YARN 中通过两个 application ID 查看运行日志。

## 管理端接口

| 操作 | 接口 |
| --- | --- |
| 手动全量重算 | POST /api/operations/driver-safety-rating/batches，202 返回批次编号，已有作业时返回 409 |
| 查询批次 | GET /api/operations/driver-safety-rating/batches/{id} |
| 读取评分 | GET /api/drivers 和 GET /api/drivers/{id} 返回 safetyRating，新增 updating 表示等待覆盖新输入 |
| 司机读取本人评级和奖励 | GET /api/operations/driver-safety-rating/me，返回本人评级和近 30 天奖励分、下一组的累计天数 |

验收应覆盖零告警 S 级、待审核降级、确认不重复扣分、撤销恢复、HDFS 暂不可读时封住高要求派单、较旧的全量结果迟到时保持最新成绩，以及普通订单和已派订单的历史快照。
