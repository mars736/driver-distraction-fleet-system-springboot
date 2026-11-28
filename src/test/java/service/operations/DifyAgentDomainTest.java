package service.operations;

import com.fasterxml.jackson.databind.ObjectMapper;
import common.security.LoginUser;
import dto.operations.DifyAgent.*;
import dto.operations.TransportOrders.*;
import dto.operations.Workforce.Leave;
import dto.operations.Workforce.LeaveStatus;
import dto.operations.Workforce.LeaveType;
import dto.operations.Workforce.ShiftRequest;
import dto.operations.Workforce.Shift;
import dto.operations.Workforce.Task;
import dto.operations.Workforce.TaskStatus;
import entity.Fleet;
import entity.User;
import mapper.DifyAgentMapper;
import mapper.DriverSafetyRatingMapper;
import mapper.FleetMapper;
import mapper.OperationsRecordMapper;
import mapper.TransportOrderMapper;
import mapper.WorkforceMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;
import service.alert.archive.ArchiveEvent;
import service.alert.archive.ArchiveEvent.Source;
import service.alert.archive.WebHdfsArchiveClient;
import service.audit.OperationLogService;
import service.rating.DriverSafetyRating.Level;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static dto.operations.Workforce.ShiftType.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

class DifyAgentDomainTest {
    private final ObjectMapper json = new ObjectMapper().findAndRegisterModules();

    @AfterEach
    void clearActor() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void earlyOnlyDriverIsUsedForEarlyShift() {
        var mapper = mock(DifyAgentMapper.class);
        var workforce = mock(WorkforceMapper.class);
        var date = LocalDate.of(2030, 6, 1);
        var next = date.plusDays(1);
        when(mapper.drivers(5L, 0, 501)).thenReturn(List.of(
                new DriverOption(1, 5, "D1", "灵活司机"), new DriverOption(2, 5, "D2", "早班司机")));
        when(workforce.approved(2, date.atStartOfDay(), next.atStartOfDay())).thenReturn(List.of(
                new Leave(1, 2, 5, LeaveType.PERSONAL, date.atTime(16, 0), next.atStartOfDay(),
                        "测试", LeaveStatus.APPROVED, date.minusDays(1).atStartOfDay(), 1L, null, null)));
        var plan = new DifyShiftPlanner(mapper, workforce).plan(new ScheduleRequest(5L, date, next, 1, 1),
                date.minusDays(1).atStartOfDay());
        assertThat(plan.proposed()).extracting(ProposedShift::driverId).containsExactly(2L, 1L);
        assertThat(plan.proposed()).extracting(ProposedShift::type).containsExactly(EARLY, LATE);
        assertThat(plan.shortages()).isEmpty();
    }

    @Test
    void confirmedOrderDraftReplaysReceiptWithoutCreatingAnotherOrder() throws Exception {
        admin();
        var mapper = mock(DifyAgentMapper.class);
        var fleets = mock(FleetMapper.class);
        var orders = mock(TransportOrderService.class);
        var fleet = new Fleet();
        fleet.setEnabled(true);
        when(fleets.lockById(5L)).thenReturn(fleet);
        var end = OperationsAccess.now().plusDays(2);
        var draft = new Draft(5L, "运输", "测试", "A", "B", end.minusHours(2), end, Requirement.NORMAL);
        var id = "44c51ca9-6ed1-4c1e-89a7-d210cb1e1b0f";
        var receipt = Map.of("orderId", 9, "orderNo", "TO-9", "status", "WAITING_DISPATCH", "version", 1);
        when(mapper.lockDraft(id, 1)).thenReturn(
                new DraftRow(id, 1, Action.ORDER, json.writeValueAsString(draft), end, null),
                new DraftRow(id, 1, Action.ORDER, null, end, json.writeValueAsString(receipt)));
        when(orders.createForAgent(draft)).thenReturn(new OrderRow(9, "TO-9", 5, "运输", "测试", "A", "B",
                draft.startsAt(), draft.endsAt(), Requirement.NORMAL, 1, null, null, null,
                Status.WAITING_DISPATCH, end, end));
        when(orders.dispatchFleets(any(OrderRow.class))).thenReturn(List.of(5L));
        when(mapper.completeDraft(eq(id), anyString())).thenReturn(1);
        var service = new DifyDraftService(mapper, fleets, mock(OperationsRecordMapper.class),
                mock(DifyShiftPlanner.class), mock(WorkforceService.class), orders, json);
        assertThat(json.valueToTree(service.confirm(id).result()).get("orderId").asLong()).isEqualTo(9);
        assertThat(json.valueToTree(service.confirm(id).result()).get("orderId").asLong()).isEqualTo(9);
        verify(orders, times(1)).createForAgent(draft);
    }

    @Test
    void latestArchiveRevisionCancelsEarlierCountAndMonthsIncludeZero() throws Exception {
        admin();
        var mapper = mock(DifyAgentMapper.class);
        var client = mock(WebHdfsArchiveClient.class);
        @SuppressWarnings("unchecked")
        ObjectProvider<WebHdfsArchiveClient> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(client);
        var date = LocalDate.of(2026, 1, 1);
        var end = date.plusMonths(2);
        var capturedAt = date.atTime(9, 0);
        var sync = end.atStartOfDay();
        var file = new ArchiveFile("6fb25de8-fc80-4b4e-95ed-2f34ef42d449", end, sync);
        when(mapper.archiveCoverage(date.atStartOfDay(), end.atStartOfDay(), Set.of(5L), Set.of()))
                .thenReturn(new ArchiveCoverage(sync, 0, true));
        when(mapper.archiveFiles(date.atStartOfDay(), end.atStartOfDay(), Set.of(5L), Set.of(), 2001)).thenReturn(List.of(file));
        var initial = new ArchiveEvent(1, 1, 11, 3L, 5, 5L, null, capturedAt, "SMS_ALERT", "c1", "CONFIRMED",
                Source.DIRECT_REVIEW, capturedAt);
        var revoked = new ArchiveEvent(1, 2, 11, 3L, 5, 5L, null, capturedAt, "SMS_ALERT", "c1", "REVOKED",
                Source.APPEAL, capturedAt.plusDays(2));
        var confirmed = new ArchiveEvent(2, 1, 12, 7L, 6, 5L, null, capturedAt, "BACKLOG", null, "CONFIRMED",
                Source.DIRECT_REVIEW, capturedAt);
        var lines = json.writeValueAsString(initial) + "\n" + json.writeValueAsString(revoked) + "\n"
                + json.writeValueAsString(confirmed) + "\n";
        when(client.readAlertBatch(file.id(), end)).thenReturn(lines.getBytes(StandardCharsets.UTF_8));
        when(mapper.driverLabels(Set.of(7L))).thenReturn(List.of(new DriverLabel(7, "测试司机")));
        var summary = new DifyViolationService(mapper, provider, json).summary(date, end, 5L, null, null, null, 10, 1, 20);
        assertThat(summary.total()).isEqualTo(1);
        assertThat(summary.byMonth()).containsExactly(new Bucket("2026-01", 1), new Bucket("2026-02", 0));
        assertThat(summary.byBehavior()).containsExactly(new Bucket("UNCLASSIFIED", 1));
        assertThat(summary.records()).extracting(ViolationRow::alertId).containsExactly(2L);
    }

    @Test
    void quotasKeepEachFleetTargetAndSharedPoolCanFillAcrossFleets() {
        var mapper = mock(DifyAgentMapper.class);
        var workforce = mock(WorkforceMapper.class);
        var day = LocalDate.of(2030, 6, 1);
        var at = day.minusDays(1).atStartOfDay();
        when(mapper.driversInFleets(Set.of(5L, 7L), Set.of(), 0, 501)).thenReturn(List.of(
                new DriverOption(1, 5, "D1", "一队司机"), new DriverOption(2, 7, "D2", "二队司机"),
                new DriverOption(3, 7, "D3", "二队司机乙")));
        var planner = new DifyShiftPlanner(mapper, workforce);
        var quotas = new CrossFleetScheduleRequest(day, day.plusDays(1),
                List.of(new FleetQuota(7L, 1, 0), new FleetQuota(5L, 2, 0)), null, null, null, null);
        var quotaPlan = planner.planCrossFleet(quotas, planner.crossFleetIds(quotas), at);
        assertThat(quotaPlan.proposed()).extracting(ProposedShift::fleetId).containsExactly(5L, 7L);
        assertThat(quotaPlan.shortages()).containsExactly(new ShiftShortage(day, EARLY, 1, 5L));

        var pool = new CrossFleetScheduleRequest(day, day.plusDays(1), null, List.of(7L, 5L), null, 2, 1);
        var pooled = planner.planCrossFleet(pool, planner.crossFleetIds(pool), at);
        assertThat(pooled.proposed()).extracting(ProposedShift::driverId).containsExactly(1L, 2L, 3L);
        assertThat(pooled.shortages()).isEmpty();
        assertThatThrownBy(() -> planner.crossFleetIds(new CrossFleetScheduleRequest(day, day.plusDays(1),
                quotas.fleetQuotas(), pool.fleetIds(), null, 2, 1))).hasMessageContaining("其中一种");
    }

    @Test
    void crossFleetConfirmationKeepsEachDriversFleet() throws Exception {
        admin();
        var mapper = mock(DifyAgentMapper.class);
        var fleets = mock(FleetMapper.class);
        var records = mock(OperationsRecordMapper.class);
        var workforce = mock(WorkforceService.class);
        var at = OperationsAccess.now().plusDays(1);
        var day = at.toLocalDate();
        var id = "44c51ca9-6ed1-4c1e-89a7-d210cb1e1b0f";
        var plan = new CrossFleetSchedulePlan(List.of(5L, 7L), 0, List.of(
                new ProposedShift(1, "一队司机", day, EARLY, day.atTime(8, 0), day.atTime(16, 0), 5L),
                new ProposedShift(2, "二队司机", day, EARLY, day.atTime(8, 0), day.atTime(16, 0), 7L)), List.of());
        var fleet = new Fleet();
        fleet.setEnabled(true);
        when(fleets.lockById(5L)).thenReturn(fleet);
        when(fleets.lockById(7L)).thenReturn(fleet);
        when(records.lockUser(1)).thenReturn(driver(1, 5));
        when(records.lockUser(2)).thenReturn(driver(2, 7));
        when(mapper.lockDraft(id, 1)).thenReturn(new DraftRow(id, 1, Action.CROSS_FLEET_SHIFTS,
                json.writeValueAsString(plan), at, null));
        when(mapper.completeDraft(eq(id), anyString())).thenReturn(1);
        when(workforce.saveShift(any(ShiftRequest.class))).thenAnswer(invocation -> {
            ShiftRequest input = invocation.getArgument(0);
            return new Shift(input.driverId() + 10, input.driverId(), input.driverId() == 1 ? 5 : 7, day,
                    input.type(), input.startsAt(), input.endsAt(), 1);
        });
        var service = new DifyDraftService(mapper, fleets, records, mock(DifyShiftPlanner.class),
                workforce, mock(TransportOrderService.class), json);
        var receipt = (CrossFleetScheduleApplied) service.confirm(id).result();
        assertThat(receipt.shifts()).extracting(SavedShift::fleetId).containsExactly(5L, 7L);
        verify(workforce, times(2)).saveShift(argThat(request -> request.expectedVersion() == 0));
    }

    @Test
    void orderScopeControlsCandidateQueryAndAssignment() {
        admin();
        var orders = mock(TransportOrderMapper.class);
        var workforce = mock(WorkforceService.class);
        var day = OperationsAccess.now().plusDays(1);
        var order = new OrderRow(9, "TO-9", 5, "运输", "测试", "A", "B",
                day, day.plusHours(2), Requirement.NORMAL, 1, null, null, null, Status.WAITING_DISPATCH, day, day);
        when(orders.detail(9)).thenReturn(order);
        when(orders.lock(9)).thenReturn(9L);
        var service = new TransportOrderService(orders, mock(WorkforceMapper.class), workforce, mock(FleetMapper.class),
                mock(OperationsRecordMapper.class), mock(OperationLogService.class), mock(DriverSafetyRatingMapper.class));
        ReflectionTestUtils.setField(service, "highMinimumRating", Level.A);
        when(orders.dispatchFleets(9)).thenReturn(List.of());
        service.candidates(9, 1, 20);
        verify(orders).countCandidates(new CandidateFilter(day, day.plusHours(2), Requirement.NORMAL,
                List.of(5L), false, null, false));
        when(orders.dispatchFleets(9)).thenReturn(List.of(5L, 7L));
        var task = new Task(20, 2, 3, 7, "运输", "测试", day, day.plusHours(2), TaskStatus.PENDING, 1, day,
                null, null, null, null, null, null, 9L, "TO-9", "A", "B", Requirement.NORMAL);
        when(workforce.createOrderTask(any(), any())).thenReturn(task);
        when(orders.assign(eq(9L), eq(20L), eq(1L), any())).thenReturn(1);
        assertThat(service.assign(9, new TransportOrderAssignment(2L, 3L, 1L), "cross-fleet").taskId()).isEqualTo(20);
        verify(workforce).createOrderTask(argThat(request -> request.driverId() == 2),
                argThat(link -> link.dispatchFleetIds().equals(List.of(5L, 7L))));
    }

    @Test
    void agentCanLookUpAnyDriverInAnActiveAllFleetDraftAndKeepsTheScopeOnConfirmation() throws Exception {
        admin();
        var drafts = mock(DifyAgentMapper.class);
        var mapper = mock(TransportOrderMapper.class);
        var fleets = mock(FleetMapper.class);
        var records = mock(OperationsRecordMapper.class);
        var orders = new TransportOrderService(mapper, mock(WorkforceMapper.class), mock(WorkforceService.class),
                fleets, records, mock(OperationLogService.class), mock(DriverSafetyRatingMapper.class));
        ReflectionTestUtils.setField(orders, "highMinimumRating", Level.A);
        var service = new DifyDraftService(drafts, fleets, records, mock(DifyShiftPlanner.class),
                mock(WorkforceService.class), orders, json);
        var id = "44c51ca9-6ed1-4c1e-89a7-d210cb1e1b0f";
        var start = OperationsAccess.now().plusDays(1).withNano(0);
        var end = start.plusHours(2);
        var input = new Draft(5L, "运输", "测试", "A", "B", start, end, Requirement.NORMAL, null, true);
        var filter = new CandidateFilter(start, end, Requirement.NORMAL, List.of(5L), true, 20L, true);
        var stored = new DraftRow(id, 1, Action.ORDER, json.writeValueAsString(input), start, null);

        assertThatThrownBy(() -> service.orderCandidates(id, 20L, 1, 20)).hasMessageContaining("草稿不存在");
        when(drafts.findDraft(id, 1)).thenReturn(stored);
        when(mapper.countCandidates(filter)).thenReturn(1L);
        when(mapper.candidates(eq(filter), any(), eq(0L), eq(20), any())).thenReturn(List.of(
                new CandidateRow(20, "跨队司机", 10L, "TEST", null, null, null, null, null, null, null, 7, "二队")));
        var candidates = service.orderCandidates(id, 20L, 1, 20);
        assertThat(candidates.getList()).singleElement().satisfies(candidate -> {
            assertThat(candidate.driverId()).isEqualTo(20L);
            assertThat(candidate.fleetId()).isEqualTo(7L);
            assertThat(candidate.eligible()).isTrue();
        });

        when(drafts.lockDraft(id, 1)).thenReturn(stored);
        when(records.generatedId()).thenReturn(9L);
        when(mapper.lockEnabledDispatchFleets()).thenReturn(List.of(5L, 7L));
        when(mapper.insertDispatchFleets(9, List.of(5L, 7L))).thenReturn(2);
        when(mapper.dispatchFleets(9)).thenReturn(List.of(5L, 7L));
        when(mapper.detail(9)).thenReturn(new OrderRow(9, "TO-9", 5, "运输", "测试", "A", "B", start, end,
                Requirement.NORMAL, 1, null, null, null, Status.WAITING_DISPATCH, start, start));
        when(drafts.completeDraft(eq(id), anyString())).thenReturn(1);
        assertThat(json.valueToTree(service.confirm(id).result()).path("dispatchFleetIds").toString()).isEqualTo("[5,7]");
        verify(mapper).insertDispatchFleets(9, List.of(5L, 7L));
        verify(mapper, never()).assign(anyLong(), anyLong(), anyLong(), any());
        assertThatThrownBy(() -> orders.preview(new Draft(5L, "运输", "测试", "A", "B", start, end,
                Requirement.NORMAL, List.of(7L), true))).hasMessageContaining("只能选择一种");
    }

    @Test
    void explicitFleetAndDriverListsProduceOneCombinedRanking() throws Exception {
        admin();
        var mapper = mock(DifyAgentMapper.class);
        var client = mock(WebHdfsArchiveClient.class);
        @SuppressWarnings("unchecked")
        ObjectProvider<WebHdfsArchiveClient> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(client);
        var month = LocalDate.of(2026, 1, 1);
        var at = month.atTime(8, 0);
        var next = month.plusMonths(1);
        var file = new ArchiveFile("6fb25de8-fc80-4b4e-95ed-2f34ef42d449", month, at);
        var fleetIds = Set.of(5L, 7L);
        var driverIds = Set.of(19L, 20L);
        when(mapper.archiveFiles(month.atStartOfDay(), next.atStartOfDay(), fleetIds, driverIds, 2001))
                .thenReturn(List.of(file));
        when(mapper.archiveCoverage(month.atStartOfDay(), next.atStartOfDay(), fleetIds, driverIds))
                .thenReturn(new ArchiveCoverage(at, 0, true));
        var first = new ArchiveEvent(1, 1, 11, 19L, 5, 5L, null, at, "SMS_ALERT", "c1", "CONFIRMED",
                Source.DIRECT_REVIEW, at);
        var second = new ArchiveEvent(2, 1, 12, 19L, 6, 7L, null, at, "BACKLOG", "c2", "CONFIRMED",
                Source.DIRECT_REVIEW, at);
        var outside = new ArchiveEvent(3, 1, 13, 21L, 6, 7L, null, at, "BACKLOG", "c1", "CONFIRMED",
                Source.DIRECT_REVIEW, at);
        when(client.readAlertBatch(file.id(), month)).thenReturn((json.writeValueAsString(first) + "\n"
                + json.writeValueAsString(second) + "\n" + json.writeValueAsString(outside)).getBytes(StandardCharsets.UTF_8));
        when(mapper.fleetNames(fleetIds)).thenReturn(List.of(new FleetOption(5, "F5", "一队"), new FleetOption(7, "F7", "二队")));
        var service = new DifyViolationService(mapper, provider, json);
        var summary = service.summary(month, next, null, List.of(5L, 7L), null, List.of(19L, 20L), 10, 1, 20);
        assertThat(summary.total()).isEqualTo(2);
        assertThat(summary.topDrivers()).containsExactly(new DriverCount(19, null, 2));
        assertThat(summary.byFleet()).extracting(FleetViolationCount::count).containsExactly(1L, 1L);
        assertThatThrownBy(() -> service.summary(month, next, 5L, List.of(7L), null, null, 10, 1, 20))
                .hasMessageContaining("不能同时");
    }

    private static User driver(long id, long fleetId) {
        var user = new User();
        user.setId(id);
        user.setFleetId(fleetId);
        user.setEnabled(true);
        user.setRole("DRIVER");
        return user;
    }

    private static void admin() {
        var principal = new LoginUser(1L, "PLATFORM_ADMIN", null);
        SecurityContextHolder.getContext().setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(principal, null, List.of()));
    }
}
