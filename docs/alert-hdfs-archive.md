# 告警元数据 HDFS 归档联调

## 同步范围

- 归档 `SMS_ALERT` 与 `BACKLOG`。新告警、管理员直接复核引起的状态变更、申诉裁决引起的状态变更都会写入版本记录。
- 告警业务变更和归档队列在同一个 MySQL 事务中提交。归档 worker 独立批量写入 HDFS，失败批次会重试。MySQL 仍是查询和复核的数据源。
- 第一次启用时，worker 分批扫描迁移前的告警。历史告警补写当前状态，版本为 `0`。由新业务事务写入的版本从 `1` 开始，同一告警的最新状态按最高版本读取。
- 归档包含告警元数据。视频证据、每周评级和订单使用评级属于独立交付。本批无前端、App 接口变更。

## 部署

1. 已有 MySQL 库执行 `src/main/resources/db/migrations/20261128_alert_hdfs_archive.sql`。新库使用 `src/main/resources/db/schema.sql`。迁移需先于应用升级，启用 HDFS 前也需完成迁移。
2. 在集群启动 HDFS。将 `/fleet-safety/alert-events` 的写权限授予应用所用的 HDFS 用户。以下示例用于 VMware 教学集群的 Simple 模式。Windows 需要能够访问 NameNode WebHDFS 端口和各 DataNode HTTP 端口。
3. 在仓库外新建本机配置文件，例如 `C:/Users/Admin1/fleet-safety/application-local.yml`，填写以下配置。在 IDEA 的 Spring Boot 运行配置中设置环境变量 `SPRING_PROFILES_ACTIVE=local` 和 `SPRING_CONFIG_ADDITIONAL_LOCATION=file:C:/Users/Admin1/fleet-safety/`。如果已有本机配置目录，把以下内容合入现有配置。

```yaml
alert:
  archive:
    enabled: true
    webhdfs-uri: http://192.168.88.161:9870
    user: Admin1
    directory: /fleet-safety/alert-events
    datanode-port: 9864
    batch-size: 250
    interval: 1m
    datanodes:
      node1: 192.168.88.161
      node2: 192.168.88.162
      node3: 192.168.88.163
```

默认关闭上传。应用仍会积累待同步事件，开启后按批处理。批次先写临时文件，再重命名为固定路径。若 HDFS 已成功写入而 MySQL 尚未确认，重试会核对同一文件的内容后补记成功。

## 归档格式

文件为 UTF-8 JSON Lines，路径为 `/fleet-safety/alert-events/date=YYYY-MM-DD/batch-<UUID>.jsonl`。分区日期是批次归档日期，事件发生时间使用行内的 `capturedAt`。两个时间字段均为北京时间。

```json
{"alertId":1,"revision":2,"recognitionId":1001,"driverId":952,"vehicleId":951,"fleetId":1,"cameraId":7,"capturedAt":"2026-11-28T16:35:00.000","recordType":"BACKLOG","behaviorCode":null,"status":"CONFIRMED","source":"DIRECT_REVIEW","recordedAt":"2026-11-28T16:36:00.000"}
```

业务键为 `(alertId, revision)`，`source` 为 `CREATED`、`DIRECT_REVIEW`、`APPEAL` 或 `BACKFILL`。未知归属、摄像头及行为编码字段可为 `null`。消费者直接读取日期分区内的 `batch-*.jsonl`，隐藏临时文件和验收目录均在该范围之外。

## 按车队归档及旧数据回填

已有 MySQL 实例按顺序执行 20261201_alert_hdfs_layout_and_live_rating.sql
和 20261202_hdfs_archive_owner.sql。新库直接用 schema.sql。
在本机配置增加 alert.archive.fleet-directory，推荐设置为 /fleet-safety/fleets。
保留 file.upload-dir 指向原图片目录，以便复制以前的关键帧。已有视频按原 video.evidence.directory 查找。
开启车队目录后，归档任务会依序重放 MySQL 中已经确认同步的旧批次，并继续接收新事件。重复执行时核对 HDFS 文件内容再确认同步。

目录使用告警创建时保存的车队编号（fleet.fleet_no）、司机账号（sys_user.username）、事发北京时间日期和告警 ID。
司机与告警所属车队通过数据库关联校验。后续复核、撤销和证据读取沿用当时保存的编号。

~~~text
/fleet-safety/fleets/F001/F001D002/2026-12-01/alert-00008241/
├── alert.json
├── revisions/revision-000001.json
├── revisions/revision-000002.json
├── evidence.json
├── evidence.mp4
└── keyframes/
    ├── 01-before.jpg
    ├── 02-trigger.jpg
    └── 03-after.jpg
~~~

归属缺失时使用 fleet-unknown 或 driver-unknown，含路径分隔符等不适合作为 HDFS 单级名称的编号使用可逆编码。
alert.json 保存事件身份和事发归属。新告警生成版本 1，确认和撤销追加版本，状态取截止时间内版本号最大的记录。
视频和帧在证据任务结束后写入 evidence.json，缺失的文件会标记为 MISSING，视频尚无可用片段时会标记为 UNAVAILABLE。
页面接口仍使用原地址。证据回填可以从旧数字目录复制视频和关键帧。视频优先从新目录读取，关键帧优先读现有本地文件。
只凭数据库可以重建告警记录及版本，视频和关键帧需要保留原文件才能迁移。

原 JSONL 批次仍用于 Hadoop 周批。保留已有 alert.archive.directory 配置时，node1 的作业无需更新。
如果要把计算输入集中到 /fleet-safety/ratings/alert-input，请在第一次启用车队目录前确定该路径，暂停提交周批并等待正在执行的作业结束，
将该路径同时配置到 alert.archive.directory 及 node1 的 run.sh 第三个参数，再启用回填。HDFS 应用账号需要两个新目录的写权限。
已经完成新版回填的实例迁移目录时，需要单独复制文件并核查清单。部署完成后再决定何时清理旧目录。

## 验收

- 创建或复核一条测试告警，等待一个调度周期。查询批次同步时间、尝试次数及最近一次错误。集群断开期间可继续操作告警，集群恢复后观察已有批次重试。

```sql
SELECT id, partition_date, attempts, synced_at, last_error
FROM alert_archive_batch
ORDER BY partition_date DESC, next_attempt_at DESC
LIMIT 10;
```

- 在集群用 `hdfs dfs -ls /fleet-safety/alert-events` 查看日期分区，再用 `hdfs dfs -cat` 读取对应批次文件，核对告警编号、版本和状态。
