# 车队运营接口与联调

## 数据库升级

已有第二批数据表的数据库执行 `src/main/resources/db/migrations/20261122_fleet_operations.sql`。新库运行完整 `schema.sql`。已有运营表的数据库按顺序执行 `20261126_workforce_task_attendance.sql`、`20261126_fleet_care_certificates_fuel.sql`，以及 README 列出的后续迁移。升级车辆运维前停止旧版后端写入，再执行 `20261208_fleet_care.sql`。启用的保养计划保留间隔、周期和上次保养日期。迁移会检查旧版维修、加油、证照和提醒记录，发现需要单独处理的历史数据时停止。已有排班或打卡表的数据库在停止旧版后端后，按 README 中的顺序执行迁移，最后运行 `20261210_retire_unused_business_schema.sql` 移除退役的表。接口使用现有 Bearer Token，业务时间统一为北京时间。列表默认第 1 页、每页 20 条，上限 100。

已有车辆运维表的数据库执行 `20261208_fleet_vehicle_archive_integrity.sql`，为司机、任务、请假、保养、维修和加油的档案引用补齐删除限制。

## 删除档案与车辆转队

- 管理员可通过 `DELETE /api/fleets/{id}`、`DELETE /api/vehicles/{id}` 删除空档案。有关联档案或业务历史时返回 HTTP 409，并说明关联类别。
- 使用 `PUT /api/vehicles/{id}?expectedFleetId=原车队编号` 编辑车辆。要转队，将正文中的 `fleetId` 改为目标车队编号。目标车队须启用，车辆须无待执行或执行中的运输任务并已解绑司机。摄像头随车保留，原有业务记录仍使用各自记录的归属。

## 司机状态、请假与运输任务

下表路径以 `/api/operations/workforce` 开头。

| 方法和路径 | 角色与用途 |
|---|---|
| `GET /available-drivers` | 管理员查可派任务司机，可按 `fleetId` 及 `page`、`pageSize` 筛选 |
| `GET /status` | 司机查自己，管理员填写 `driverId`。返回 `IDLE`、`ON_TASK`、`ON_LEAVE` 或 `DISABLED` |
| `POST /leaves` | 司机提交请假 |
| `GET /leaves`、`GET /leaves/page` | 司机查自己，可按 `status` 筛选。管理员可加 `driverId`、`fleetId` |
| `GET /leaves/{id}` | 司机查本人的请假，管理员可查指定记录 |
| `POST /leaves/{id}/decision` | 管理员审批请假 |
| `POST /tasks` | 管理员向运营中的车队派单，司机须启用、空闲且绑定同车队车辆 |
| `GET /tasks`、`GET /tasks/page` | 司机查自己的任务，管理员可按 `driverId`、`fleetId`、`status` 筛选 |
| `GET /tasks/{id}` | 司机查本人的任务，管理员可查指定记录 |
| `POST /tasks/{id}/departure`、`POST /tasks/{id}/completion` | 任务司机提交出发、完成报到 |
| `POST /tasks/{id}/cancel` | 管理员取消待执行任务 |

司机账号启用且没有执行中任务或当前获批请假时，状态为 `IDLE`。派单还会校验车队启用、车辆绑定及计划时段冲突。运输任务继续记录实际出发与完成。

请假示例 `{"type":"PERSONAL","startsAt":"2026-11-23T08:00:00","endsAt":"2026-11-23T16:00:00","reason":"个人事务"}`。类型支持 `PERSONAL`、`SICK`、`ANNUAL`、`OTHER`，审批正文如 `{"approved":true,"note":"同意"}`。已批准的请假与冲突的运输任务不能重叠。

派任务示例 `{"driverId":1,"vehicleId":11,"type":"运输","description":"送货","startsAt":"2026-11-22T20:00:00","endsAt":"2026-11-24T08:00:00"}`。同一司机或车辆的任务时间不能重叠。司机在计划时段内用 `{"latitude":24.48,"longitude":118.08}` 报到出发，任务执行期间使用任务报到入口，长任务可跨天。任务状态为 `PENDING → RUNNING → COMPLETED`，取消为 `CANCELED`。

### 任务冲突与分页

任务与获批请假按北京时间 `[start, end)` 判定重叠。
待执行任务按计划时间检查，执行中任务从实际出发开始，检查范围覆盖计划结束和当前进度。
车队停运后，管理员创建任务和司机出发都会返回 409，已出发的任务仍可报到完成。
发生冲突时可读取响应的 `data.reason`，例如 `TASK_NOT_PENDING`、`TASK_OVERLAPS_LEAVE`、`LEAVE_OVERLAPS_TASK` 和 `FLEET_STOPPED`。

派单支持可选的 `Idempotency-Key` 请求头。响应丢失时，管理员用相同标识和同一份请求重试，
返回原任务并只保留一次派单审计。相同标识搭配不同条件时返回 409，原因为 `TASK_REQUEST_KEY_REUSED`。
任务时间按毫秒保存。

原任务和请假列表保留数组响应。游标列表返回 `records`、`hasNext` 和 `nextCursor`，按 ID 倒序。
下一页把 `nextCursor` 传为 `beforeId`。筛选状态变化时从首页刷新。

## 司机档案与车辆绑定

新增司机、变更所属车队时，目标车队须启用。已属于停用车队的司机可编辑一般档案。创建司机和保存档案分别使用 `POST /api/drivers` 和 `PUT /api/drivers/{id}`，保存档案时只按已持久化的车辆绑定返回结果。

分配或换绑调用 `PATCH /api/drivers/{id}/vehicle?vehicleId=11`，需要启用且空闲的司机，且涉及的司机及车辆没有执行中的运输任务。省略 `vehicleId` 可解绑，执行中任务结束后才能解绑。工号与已有登录账号或工号冲突时返回 HTTP 409，`data.reason=EMPLOYEE_NO_CONFLICT`、`data.field=employeeNo`。其余档案业务异常沿用响应正文中的 `code`。

## 车辆运维

下表路径以 `/api/operations/fleet-care` 开头。

| 方法和路径 | 角色与用途 |
|---|---|
| `GET /vehicles/{vehicleId}/mileage` | 管理员查询车辆 GPS 累计公里数 |
| `GET /plans` | 管理员查询全部或按 `vehicleId` 筛选，司机查询当前绑定车辆 |
| `PUT /plans/{vehicleId}` | 管理员创建或调整该车的保养计划。提交 `intervalDays`、`intervalKm` 中至少一项正数 |
| `POST /plans/{vehicleId}/complete` | 当前绑定司机提交计划的 `cycle`，登记本周期完成 |
| `GET /repairs` | 管理员查全部，司机查自己创建的报修。可按 `vehicleId` 和 `status` 筛选 |
| `POST /repairs` | 当前绑定司机提交 `description` |
| `POST /repairs/{id}/start` | 管理员将 `REPORTED` 改为 `IN_REPAIR` |
| `POST /repairs/{id}/complete` | 原报修司机将 `IN_REPAIR` 改为 `COMPLETED`。司机换车后仍可完成 |
| `GET /certificates` | 管理员传 `subjectType=VEHICLE\|DRIVER` 和 `subjectId`。司机默认查看本人和当前绑定车辆的证照 |
| `POST /certificates/{subjectType}/{subjectId}/{certificateType}/images` | 管理员或证照所属司机提交到期日和全部新图片 |
| `PATCH /certificates/{id}/expiry` | 管理员提交 `expiresOn` 更正到期日 |
| `GET /certificate-images/{id}` | 管理员或有权访问所属证照的司机读取图片 |
| `GET /fuel-records` | 管理员查全部，司机查本人记录。可按 `vehicleId`、`driverId`、`start`、`end` 筛选 |
| `POST /fuel-records` | 当前绑定司机提交加油时间、金额和定位 |
| `GET /reminders` | 管理员查看提醒历史，司机查看本人当前有效提醒。可按 `fleetId`、`sourceType` 筛选 |

计划初始基线使用当天日期和该车当前 GPS 累计里程。调整间隔沿用原基线。天数或公里数任一达到间隔即算到期。
完成后按当前日期和 GPS 里程重置基线，`cycle` 加一。旧周期的重复提交返回 409。
`POST /api/vehicle-telemetry` 的 `coordinateSystem` 支持 `WGS-84` 和 `GCJ-02`，省略时使用 `GCJ-02`。
里程从升级后新接收的定位开始累计。同车、同司机、同坐标系的相邻点时间间隔最多 30 秒，推算速度最多 200 km/h。两点速度均未知时过滤 30 米以内的小幅漂移，两点速度均在 2 km/h 以内时按静止处理。

加油请求示例 `{"fueledAt":"2026-12-08T11:00:00","latitude":24.48,"longitude":118.08,"coordinateSystem":"WGS-84","amount":200.50}`。
查询日期格式为 `YYYY-MM-DD`，开始和结束日均包含整天。报修和加油记录均保留创建时的司机和车辆。提交时可附上页面显示的 `vehicleId`，页面打开后若车辆已换绑，服务端返回 404 并要求重新选择当前绑定。报修、加油和提醒列表使用 `data.list` 与 `data.total`。

### 证照和提醒

车辆证照类型为 `VEHICLE_LICENSE`（行驶证）、`INSURANCE`（交强险）、`OPERATING_PERMIT`（道路运输证），司机证照类型为 `DRIVER_LICENSE`（驾驶证）和 `DRIVER_QUALIFICATION`（从业资格证）。
证照图片按 `multipart/form-data` 提交，日期字段为 `expiresOn`，图片字段为 `image1` 至 `image10`。
一次可上传 1 至 10 张 JPEG 或 PNG，每张最多 5 MiB、3200 万像素，成功后整组替换当前图片。读取图片需要 Bearer JWT。证照在到期日当天仍有效。

提醒默认每分钟扫描。证照从到期前 30 天提醒至到期日当天，保养到期后提醒。车载证照和保养发送给当前绑定司机，司机证照发给证照本人。
同一司机每个保养周期或证照到期日最多收到一条提醒。司机解绑、证照过期或续期、保养完成后，对应旧提醒从司机列表隐藏。
管理员仍可查询历史并通过 `GET /api/alerts/stream` 接收新提醒的 `operations-reminder` 事件。
