package service.operations;

import common.exception.BusinessException;
import common.response.PageResult;
import dto.operations.TransportOrders.*;
import dto.operations.Workforce.TaskRequest;
import lombok.RequiredArgsConstructor;
import mapper.FleetMapper;
import mapper.OperationsRecordMapper;
import mapper.TransportOrderMapper;
import mapper.WorkforceMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import service.audit.OperationAction;
import service.audit.OperationLogService;
import service.rating.DriverSafetyRating.Level;
import service.rating.HdfsDriverRatings;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static dto.operations.TransportOrders.ConflictReason.*;
import static service.operations.OperationsAccess.*;

@Service
@RequiredArgsConstructor
public class TransportOrderService {
    private final TransportOrderMapper orders;
    private final WorkforceMapper tasks;
    private final WorkforceService workforce;
    private final FleetMapper fleets;
    private final OperationsRecordMapper records;
    private final OperationLogService audit;
    private final HdfsDriverRatings ratings;

    @Value("${transport-orders.high-minimum-rating:A}")
    private Level highMinimumRating;

    @Transactional(readOnly = true)
    public Draft preview(Draft input) {
        admin();
        var draft = normalize(input, now());
        validateFleets(draft, false, true);
        return draft;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public OrderRow create(Draft input) {
        return create(input, false);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public OrderRow createForAgent(Draft input) {
        return create(input, true);
    }

    private OrderRow create(Draft input, boolean requireEnabledOwner) {
        long actor = admin().userId();
        var at = now();
        var draft = normalize(input, at);
        List<Long> dispatchScope;
        if (Boolean.TRUE.equals(draft.allDispatchFleets())) {
            dispatchScope = orders.lockEnabledDispatchFleets();
            if (!dispatchScope.contains(draft.fleetId())) {
                check(fleets.selectById(draft.fleetId()) != null, 404, "车队不存在：" + draft.fleetId());
                throw new BusinessException(409, "车队已停运：" + draft.fleetId());
            }
        } else {
            validateFleets(draft, true, requireEnabledOwner);
            dispatchScope = draft.dispatchFleetIds();
        }
        String day = at.toLocalDate().format(DateTimeFormatter.BASIC_ISO_DATE);
        String number = "TO-" + day + "-" + UUID.randomUUID();
        orders.create(draft, number, actor, at);
        long id = records.generatedId();
        insertDispatchFleets(id, dispatchScope);
        audit.success(OperationAction.TRANSPORT_ORDER_CREATE, id, draft.fleetId());
        return load(id);
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public PageResult<OrderRow> list(Long fleetId, Status status, Requirement requirement, int page, int size) {
        admin();
        check(fleetId == null || fleetId > 0, 400, "车队 ID 必须为正数");
        var rows = orders.list(fleetId, status, requirement, offset(page, size), size);
        return PageResult.of(rows, orders.count(fleetId, status, requirement), page, size);
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public TransportOrderDetail detail(long id) {
        admin();
        var order = load(id);
        var snapshots = orders.dispatchRatings(id).stream()
                .collect(Collectors.toMap(DispatchRatingReference::taskId, DispatchRatingReference::hdfsPath));
        var history = tasks.orderedTasks(id).stream()
                .map(task -> new AssignmentHistory(task, snapshots.containsKey(task.id())
                        ? ratings.history(snapshots.get(task.id())) : null)).toList();
        return new TransportOrderDetail(order, history, dispatchFleets(order));
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public OrderRow update(long id, Edit input) {
        admin();
        var order = lock(id);
        requireWaiting(order, input.expectedVersion());
        var at = now();
        var draft = normalize(input.draft(), at);
        validateFleets(draft, true, false);
        checkUpdated(orders.update(id, draft, order.version(), at));
        if (draft.dispatchFleetIds() != null || order.fleetId() != draft.fleetId()) {
            orders.clearDispatchFleets(id);
            insertDispatchFleets(id, draft.dispatchFleetIds());
        }
        audit.success(OperationAction.TRANSPORT_ORDER_UPDATE, id, draft.fleetId());
        return load(id);
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public PageResult<TransportOrderCandidate> candidates(long id, int page, int size) {
        admin();
        var order = load(id);
        requireWaiting(order);
        return loadCandidates(new CandidateFilter(order.startsAt(), order.endsAt(), order.requirement(),
                dispatchFleets(order), false, null, false), page, size);
    }

    PageResult<TransportOrderCandidate> previewCandidates(Draft draft, Long driverId, int page, int size) {
        return loadCandidates(new CandidateFilter(draft.startsAt(), draft.endsAt(), draft.requirement(),
                dispatchFleets(draft), Boolean.TRUE.equals(draft.allDispatchFleets()), driverId, true), page, size);
    }

    private PageResult<TransportOrderCandidate> loadCandidates(CandidateFilter filter, int page, int size) {
        var rows = orders.candidates(filter, now());
        var current = ratings.current(rows.stream().map(CandidateRow::driverId).toList());
        Comparator<TransportOrderCandidate> order = Comparator.comparing(TransportOrderCandidate::eligible).reversed();
        if (filter.rankByRating()) {
            order = order.thenComparing(row -> row.safetyRating() == null ? null : row.safetyRating().score(),
                    Comparator.nullsLast(Comparator.reverseOrder()));
        }
        var candidates = rows.stream().map(row -> {
            var reading = current.get(row.driverId());
            var reason = row.unavailableReason();
            if (reason == null && filter.requirement() == Requirement.HIGH) { reason = ratingConflict(reading); }
            return new TransportOrderCandidate(row, reading == null ? null : reading.view(), reason);
        }).sorted(order.thenComparingLong(TransportOrderCandidate::driverId))
                .skip(offset(page, size)).limit(size).toList();
        return PageResult.of(candidates, rows.size(), page, size);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public DispatchReceipt assign(long id, TransportOrderAssignment input, String requestKey) {
        admin();
        check(requestKey != null, 400, "需要提供派发请求标识");
        WorkforceService.validateRequestKey(requestKey);
        var order = lock(id);
        var previous = orders.replay(id, requestKey);
        if (previous != null) {
            if (previous.driverId() != input.driverId() || previous.vehicleId() != input.vehicleId()
                    || previous.expectedVersion() != input.expectedVersion()) {
                throw new TransportOrderConflict(ORDER_REQUEST_KEY_REUSED, "请求标识已用于不同派发条件");
            }
            return new DispatchReceipt(id, previous.taskId(), Status.ASSIGNED, previous.expectedVersion() + 1);
        }
        requireWaiting(order, input.expectedVersion());
        var taskRequest = new TaskRequest(input.driverId(), input.vehicleId(), order.taskType(), order.description(),
                order.startsAt(), order.endsAt());
        var link = new TaskLink(id, dispatchFleets(order), order.originAddress(), order.destinationAddress(),
                order.requirement(), requestKey, order.version());
        var task = workforce.createOrderTask(taskRequest, link);
        if (order.requirement() == Requirement.HIGH) { saveRatingForDispatch(task.id(), task.driverId()); }
        checkUpdated(orders.assign(id, task.id(), order.version(), now()));
        audit.success(OperationAction.TRANSPORT_ORDER_ASSIGN, id, order.fleetId(), Long.toString(task.id()));
        return new DispatchReceipt(id, task.id(), Status.ASSIGNED, order.version() + 1);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public OrderRow cancel(long id, Cancel input) {
        admin();
        var order = lock(id);
        requireWaiting(order, input.expectedVersion());
        checkUpdated(orders.cancel(id, order.version(), now()));
        audit.success(OperationAction.TRANSPORT_ORDER_CANCEL, id, order.fleetId());
        return load(id);
    }

    private List<Level> acceptedLevels() {
        return Arrays.stream(Level.values()).filter(level -> level.compareTo(highMinimumRating) <= 0).toList();
    }

    List<Long> dispatchFleets(OrderRow order) {
        var configured = orders.dispatchFleets(order.id());
        return configured.isEmpty() ? List.of(order.fleetId()) : configured;
    }

    private static List<Long> dispatchFleets(Draft draft) {
        var configured = draft.dispatchFleetIds();
        return configured == null || configured.isEmpty() ? List.of(draft.fleetId()) : configured;
    }

    private void insertDispatchFleets(long orderId, List<Long> fleetIds) {
        if (fleetIds != null && !fleetIds.isEmpty()) {
            check(orders.insertDispatchFleets(orderId, fleetIds) == fleetIds.size(), 500, "承运车队范围保存失败");
        }
    }

    private void validateFleets(Draft draft, boolean lock, boolean requireEnabledOwner) {
        List<Long> explicit = draft.dispatchFleetIds() == null ? List.of() : draft.dispatchFleetIds();
        var ids = Stream.concat(Stream.of(draft.fleetId()), explicit.stream()).distinct().sorted().toList();
        for (long id : ids) {
            var fleet = lock ? fleets.lockById(id) : fleets.selectById(id);
            check(fleet != null, 404, "车队不存在：" + id);
            if (requireEnabledOwner || explicit.contains(id)) {
                check(Boolean.TRUE.equals(fleet.getEnabled()), 409, "车队已停运：" + id);
            }
        }
    }

    private ConflictReason ratingConflict(HdfsDriverRatings.Reading reading) {
        if (reading == null || reading.updating()) { return RATING_UNAVAILABLE; }
        return acceptedLevels().contains(reading.rating().level()) ? null : RATING_BELOW_REQUIREMENT;
    }

    private void saveRatingForDispatch(long taskId, long driverId) {
        // 任务创建持有司机行锁，告警写入在同一把锁下分配输入版本。
        var current = ratings.current(driverId);
        var reason = ratingConflict(current);
        if (reason == RATING_UNAVAILABLE) {
            throw new TransportOrderConflict(reason, "司机长期评级正在更新或暂不可读，请稍后刷新候选");
        }
        if (reason == RATING_BELOW_REQUIREMENT) {
            throw new TransportOrderConflict(RATING_BELOW_REQUIREMENT,
                    "司机长期评级低于订单要求，最低为 " + highMinimumRating + " 级");
        }
        if (orders.saveDispatchRating(taskId, current.rating().historyPath()) != 1) {
            throw new IllegalStateException("派发评级快照保存失败");
        }
    }

    private OrderRow lock(long id) {
        check(id > 0, 400, "订单 ID 必须为正数");
        check(orders.lock(id) != null, 404, "运输订单不存在");
        return load(id);
    }

    private OrderRow load(long id) {
        check(id > 0, 400, "订单 ID 必须为正数");
        var order = orders.detail(id);
        if (order == null) { throw new BusinessException(404, "运输订单不存在"); }
        return order;
    }

    private static Draft normalize(Draft input, LocalDateTime at) {
        var starts = input.startsAt().truncatedTo(ChronoUnit.MILLIS);
        var ends = input.endsAt().truncatedTo(ChronoUnit.MILLIS);
        window(starts, ends, 366);
        check(ends.isAfter(at), 400, "订单结束时间应晚于当前时间");
        var explicit = input.dispatchFleetIds();
        check(!Boolean.TRUE.equals(input.allDispatchFleets()) || explicit == null || explicit.isEmpty(), 400,
                "全平台派单与指定承运车队名单只能选择一种");
        var fleets = explicit == null || explicit.isEmpty() ? explicit
                : idScope(null, explicit, 50).stream().sorted().toList();
        return new Draft(input.fleetId(), input.taskType().strip(), input.description().strip(),
                input.originAddress().strip(), input.destinationAddress().strip(), starts, ends,
                input.requirement() == null ? Requirement.NORMAL : input.requirement(), fleets, input.allDispatchFleets());
    }

    private static void requireWaiting(OrderRow order, long version) {
        if (order.version() != version) {
            throw new TransportOrderConflict(ORDER_VERSION_CONFLICT, "订单已变化，请刷新后再操作");
        }
        requireWaiting(order);
    }

    private static void requireWaiting(OrderRow order) {
        if (order.status() != Status.WAITING_DISPATCH) {
            throw new TransportOrderConflict(ORDER_NOT_DISPATCHABLE, "订单当前不在待派单状态");
        }
    }

    private static void checkUpdated(int changed) {
        if (changed != 1) {
            throw new TransportOrderConflict(ORDER_VERSION_CONFLICT, "订单已变化，请刷新后再操作");
        }
    }
}
