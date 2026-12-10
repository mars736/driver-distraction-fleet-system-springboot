package regression.operations;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mars736.driverdistractionfleetsystemspringboot.DriverDistractionFleetSystemSpringbootApplication;
import common.exception.BusinessException;
import common.util.JwtUtil;
import dto.auth.RefreshTokenRequest;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import service.auth.AuthService;
import service.rating.DriverSafetyRating;
import service.rating.HdfsDriverRatings;
import service.operations.OperationsReminderService;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@EnabledIfEnvironmentVariable(named = "DRIVER_FLEET_DB_TESTS", matches = "true")
@SpringBootTest(classes = DriverDistractionFleetSystemSpringbootApplication.class,
        properties = "telemetry.offline-monitor.enabled=false")
@AutoConfigureMockMvc
class FleetOperationsIntegrationTest {
    private static final String WORK = "/api/operations/workforce";
    private static final String ORDERS = "/api/operations/transport-orders";
    private static final String CARE = "/api/operations/fleet-care";

    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper json;
    @Autowired JwtUtil jwt;
    @Autowired AuthService auth;
    @Autowired OperationsReminderService reminders;
    @MockitoBean HdfsDriverRatings ratings;

    private long fleet;
    private long vehicle;
    private long driver;
    private long otherDriver;
    private long admin;
    private LocalDateTime now;
    private LocalDate today;
    private String key;

    @BeforeEach
    void fixtures() {
        key = UUID.randomUUID().toString().substring(0, 8);
        now = LocalDateTime.now(ZoneId.of("Asia/Shanghai")).truncatedTo(ChronoUnit.SECONDS);
        today = now.toLocalDate();
        jdbc.update("INSERT INTO fleet(fleet_no,name) VALUES (?,?)", key, "运营测试车队");
        fleet = jdbc.queryForObject("SELECT id FROM fleet WHERE fleet_no=?", Long.class, key);
        vehicle = vehicle("a");
        driver = user("d", "DRIVER", vehicle);
        otherDriver = user("o", "DRIVER", null);
        admin = user("m", "PLATFORM_ADMIN", null);
    }

    @AfterEach
    void cleanup() {
        jdbc.update("DELETE FROM operation_reminder WHERE fleet_id=?", fleet);
        jdbc.update("DELETE c FROM operation_certificate c JOIN vehicle v ON v.id=c.subject_id WHERE c.subject_type='VEHICLE' AND v.fleet_id=?", fleet);
        jdbc.update("DELETE c FROM operation_certificate c JOIN sys_user u ON u.id=c.subject_id WHERE c.subject_type='DRIVER' AND u.fleet_id=?", fleet);
        for (String table : List.of("vehicle_telemetry", "vehicle_maintenance_plan", "vehicle_repair", "fuel_record")) {
            jdbc.update("DELETE FROM " + table + " WHERE vehicle_id IN (SELECT id FROM vehicle WHERE fleet_id=?)", fleet);
        }
        jdbc.update("DELETE FROM driver_leave WHERE fleet_id=?", fleet);
        jdbc.update("DELETE FROM transport_task WHERE fleet_id=?", fleet);
        jdbc.update("DELETE FROM transport_order WHERE fleet_id=?", fleet);
        jdbc.update("DELETE FROM operation_log WHERE fleet_id=?", fleet);
        jdbc.update("DELETE FROM sys_user WHERE fleet_id=?", fleet);
        jdbc.update("DELETE FROM vehicle WHERE fleet_id=?", fleet);
        jdbc.update("DELETE FROM fleet WHERE id=?", fleet);
    }

    @Test
    void idleDriverCanBeDispatchedOnceAndReturnsToIdleOnCompletion() throws Exception {
        var trip = Map.of("driverId", driver, "vehicleId", vehicle, "type", "运输",
                "description", "跨天运输", "startsAt", now.minusMinutes(1), "endsAt", now.plusDays(1));
        assertThat(call(HttpMethod.GET, WORK + "/available-drivers?fleetId=" + fleet, admin, null, 200).get(0).path("driverId").asLong())
                .isEqualTo(driver);

        var point = Map.of("latitude", 24.48, "longitude", 118.08);
        assertThat(call(HttpMethod.GET, WORK + "/status", driver, null, 200).asText()).isEqualTo("IDLE");
        try (var pool = Executors.newFixedThreadPool(2)) {
            var first = pool.submit(() -> rawStatus(HttpMethod.POST, WORK + "/tasks", admin, trip));
            var second = pool.submit(() -> rawStatus(HttpMethod.POST, WORK + "/tasks", admin, trip));
            assertThat(List.of(first.get(10, TimeUnit.SECONDS), second.get(10, TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder(200, 409);
        }

        var tasks = call(HttpMethod.GET, WORK + "/tasks?fleetId=" + fleet, admin, null, 200);
        assertThat(tasks).hasSize(1);
        long task = id(tasks.get(0));
        call(HttpMethod.POST, WORK + "/tasks/" + task + "/departure", otherDriver, point, 404);
        call(HttpMethod.POST, WORK + "/tasks/" + task + "/departure", driver, point, 200);
        assertThat(call(HttpMethod.GET, WORK + "/status", driver, null, 200).asText()).isEqualTo("ON_TASK");
        assertThat(call(HttpMethod.GET, WORK + "/available-drivers?fleetId=" + fleet, admin, null, 200)).isEmpty();
        call(HttpMethod.POST, WORK + "/tasks", admin, taskRequest(now.plusDays(2), now.plusDays(3)), 409);
        var completed = call(HttpMethod.POST, WORK + "/tasks/" + task + "/completion", driver, point, 200);
        assertThat(completed.path("status").asText()).isEqualTo("COMPLETED");
        assertThat(call(HttpMethod.GET, WORK + "/status", driver, null, 200).asText()).isEqualTo("IDLE");
        assertThat(call(HttpMethod.GET, WORK + "/available-drivers?fleetId=" + fleet, admin, null, 200)).hasSize(1);
        call(HttpMethod.POST, WORK + "/tasks", admin, taskRequest(now.plusDays(2), now.plusDays(3)), 200);
    }

    @Test
    void approvedLeaveIsScopedAvoidsDoubleDecisionAndBlocksDuty() throws Exception {
        var leave = call(HttpMethod.POST, WORK + "/leaves", driver, Map.of("type", "PERSONAL",
                "startsAt", now.minusMinutes(1), "endsAt", now.plusHours(2), "reason", "请假测试"), 200);
        var decision = Map.of("approved", true, "note", "同意");
        String path = WORK + "/leaves/" + id(leave) + "/decision";
        call(HttpMethod.POST, path, otherDriver, decision, 403);
        assertThat(call(HttpMethod.POST, path, admin, decision, 200).path("status").asText()).isEqualTo("APPROVED");
        call(HttpMethod.POST, path, admin, decision, 409);
        call(HttpMethod.GET, WORK + "/leaves?driverId=" + driver, otherDriver, null, 404);
        assertThat(call(HttpMethod.GET, WORK + "/status", driver, null, 200).asText()).isEqualTo("ON_LEAVE");
        assertThat(call(HttpMethod.GET, WORK + "/available-drivers?fleetId=" + fleet, admin, null, 200)).isEmpty();
        assertThat(call(HttpMethod.POST, WORK + "/tasks", admin, taskRequest(now, now.plusHours(1)), 409)
                .path("reason").asText()).isEqualTo("TASK_OVERLAPS_LEAVE");
    }

    @Test
    void cancellationOnlySucceedsBeforeDeparture() throws Exception {
        var body = taskRequest(now.minusMinutes(2), now.plusHours(1));
        long pending = id(call(HttpMethod.POST, WORK + "/tasks", admin, body, 200));
        String pendingPath = WORK + "/tasks/" + pending;
        assertThat(call(HttpMethod.POST, pendingPath + "/cancel", admin, null, 200).path("status").asText())
                .isEqualTo("CANCELED");
        assertThat(call(HttpMethod.GET, WORK + "/status", driver, null, 200).asText()).isEqualTo("IDLE");

        var point = Map.of("latitude", 24.48, "longitude", 118.08);
        long next = id(call(HttpMethod.POST, WORK + "/tasks", admin, body, 200));
        String path = WORK + "/tasks/" + next;
        race(() -> rawStatus(HttpMethod.POST, path + "/departure", driver, point),
                () -> rawStatus(HttpMethod.POST, path + "/cancel", admin, null));
        var result = call(HttpMethod.GET, path, admin, null, 200);
        String state = result.path("status").asText();
        assertThat(state).isIn("RUNNING", "CANCELED");
        assertThat(result.path("departedAt").isTextual()).isEqualTo(state.equals("RUNNING"));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM operation_log WHERE action='TASK_CANCEL' AND target_id=?",
                Integer.class, next)).isEqualTo(state.equals("CANCELED") ? 1 : 0);
        assertThat(call(HttpMethod.POST, path + "/cancel", admin, null, 409).path("reason").asText())
                .isEqualTo("TASK_NOT_PENDING");

        if (state.equals("RUNNING")) { call(HttpMethod.POST, path + "/completion", driver, point, 200); }
        long confirmed = id(call(HttpMethod.POST, WORK + "/tasks", admin, body, 200));
        String confirmedPath = WORK + "/tasks/" + confirmed;
        call(HttpMethod.POST, confirmedPath + "/departure", driver, point, 200);
        call(HttpMethod.POST, confirmedPath + "/cancel", admin, null, 409);
        call(HttpMethod.POST, confirmedPath + "/completion", driver, point, 200);
        call(HttpMethod.POST, confirmedPath + "/cancel", admin, null, 409);
    }

    @Test
    void leaveApprovalAndOverlappingDispatchShareTheDriverLock() throws Exception {
        var start = now.plusDays(2);
        long leave = requestLeave(start, start.plusHours(1));
        var approve = Map.of("approved", true, "note", "同意");
        race(() -> rawStatus(HttpMethod.POST, WORK + "/leaves/" + leave + "/decision", admin, approve),
                () -> rawStatus(HttpMethod.POST, WORK + "/tasks", admin,
                        taskRequest(start, start.plusHours(1))));
    }

    @Test
    void stoppedFleetRejectsNewDispatchAndDepartureButAllowsCompletion() throws Exception {
        var body = taskRequest(now.minusMinutes(1), now.plusHours(1));
        long task = id(call(HttpMethod.POST, WORK + "/tasks", admin, body, 200));
        String path = WORK + "/tasks/" + task;
        String fleetPath = "/api/fleets/" + fleet + "/enabled?enabled=";
        var point = Map.of("latitude", 24.48, "longitude", 118.08);
        assertThat(call(HttpMethod.GET, WORK + "/available-drivers?fleetId=" + fleet, admin, null, 200)).hasSize(1);
        call(HttpMethod.PATCH, fleetPath + "false", admin, null, 200);
        assertThat(call(HttpMethod.GET, WORK + "/available-drivers?fleetId=" + fleet, admin, null, 200)).isEmpty();
        assertThat(call(HttpMethod.POST, WORK + "/tasks", admin, body, 409).path("reason").asText())
                .isEqualTo("FLEET_STOPPED");
        assertThat(call(HttpMethod.POST, path + "/departure", driver, point, 409).path("reason").asText())
                .isEqualTo("FLEET_STOPPED");
        call(HttpMethod.PATCH, fleetPath + "true", admin, null, 200);
        call(HttpMethod.POST, path + "/departure", driver, point, 200);
        call(HttpMethod.PATCH, fleetPath + "false", admin, null, 200);
        assertThat(call(HttpMethod.POST, path + "/completion", driver, point, 200).path("status").asText())
                .isEqualTo("COMPLETED");
    }

    @Test
    void dispatchRetryKeepsOneAuditAndCursorAndDetailsEnforceDriverScope() throws Exception {
        var at = now.plusDays(3).withNano(123456789);
        var body = taskRequest(at, at.plusHours(2));
        String requestKey = UUID.randomUUID().toString();
        long first;
        try (var pool = Executors.newFixedThreadPool(2)) {
            var a = pool.submit(() -> createWithKey(body, requestKey, 200));
            var b = pool.submit(() -> createWithKey(body, requestKey, 200));
            first = id(a.get(10, TimeUnit.SECONDS));
            assertThat(id(b.get(10, TimeUnit.SECONDS))).isEqualTo(first);
        }
        assertThat(id(createWithKey(body, requestKey, 200))).isEqualTo(first);
        assertThat(createWithKey(taskRequest(at, at.plusHours(3)), requestKey, 409).path("reason").asText())
                .isEqualTo("TASK_REQUEST_KEY_REUSED");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM operation_log WHERE fleet_id=? AND action='TASK_CREATE'",
                Integer.class, fleet)).isEqualTo(1);

        call(HttpMethod.POST, WORK + "/tasks", admin, taskRequest(at.plusDays(1), at.plusDays(1).plusHours(1)), 200);
        String tasks = WORK + "/tasks/page?pageSize=1&status=PENDING";
        var page = call(HttpMethod.GET, tasks, driver, null, 200);
        assertThat(page.path("hasNext").asBoolean()).isTrue();
        call(HttpMethod.POST, WORK + "/tasks", admin, taskRequest(at.plusDays(2), at.plusDays(2).plusHours(1)), 200);
        var next = call(HttpMethod.GET, tasks + "&beforeId=" + page.path("nextCursor").asLong(), driver, null, 200);
        assertThat(id(next.path("records").get(0))).isEqualTo(first);
        assertThat(next.path("hasNext").asBoolean()).isFalse();
        call(HttpMethod.GET, tasks + "&beforeId=0", driver, null, 400);
        call(HttpMethod.GET, WORK + "/tasks/" + first, driver, null, 200);
        call(HttpMethod.GET, WORK + "/tasks/" + first, otherDriver, null, 404);

        long olderLeave = requestLeave(at.plusDays(6), at.plusDays(6).plusHours(1));
        long newerLeave = requestLeave(at.plusDays(7), at.plusDays(7).plusHours(1));
        String leaves = WORK + "/leaves/page?pageSize=1";
        var leavePage = call(HttpMethod.GET, leaves, driver, null, 200);
        assertThat(id(leavePage.path("records").get(0))).isEqualTo(newerLeave);
        assertThat(id(call(HttpMethod.GET, leaves + "&beforeId=" + leavePage.path("nextCursor").asLong(),
                driver, null, 200).path("records").get(0))).isEqualTo(olderLeave);
        assertThat(call(HttpMethod.GET, leaves, otherDriver, null, 200).path("records")).isEmpty();
        call(HttpMethod.GET, WORK + "/leaves/" + olderLeave, admin, null, 200);
        call(HttpMethod.GET, WORK + "/leaves/" + olderLeave, otherDriver, null, 404);
    }

    @Test
    void transportOrderKeepsAddressSnapshotsAcrossCancellationRedispatchAndDriverReports() throws Exception {
        var invalid = orderBody("NORMAL", "  ", "仓库 B");
        call(HttpMethod.POST, ORDERS, admin, invalid, 400);
        var draft = orderBody("NORMAL", "  仓库 A  ", "仓库 B");
        var created = call(HttpMethod.POST, ORDERS, admin, draft, 200);
        long orderId = id(created);
        String path = ORDERS + "/" + orderId;
        assertThat(created.path("status").asText()).isEqualTo("WAITING_DISPATCH");
        assertThat(created.path("originAddress").asText()).isEqualTo("仓库 A");
        assertThat(created.path("taskId").isNull()).isTrue();
        call(HttpMethod.GET, path, driver, null, 403);
        call(HttpMethod.GET, path + "/candidates", otherDriver, null, 403);
        var candidates = call(HttpMethod.GET, path + "/candidates", admin, null, 200);
        assertThat(candidates.path("total").asLong()).isEqualTo(2);
        assertThat(candidates.path("list").get(0).path("driverId").asLong()).isEqualTo(driver);
        assertThat(candidates.path("list").get(0).path("eligible").asBoolean()).isTrue();
        assertThat(candidates.path("list").get(1).path("unavailableReason").asText()).isEqualTo("DRIVER_NOT_ELIGIBLE");

        var assign = Map.of("driverId", driver, "vehicleId", vehicle, "expectedVersion", 1);
        call(HttpMethod.POST, path + "/assign", admin, assign, 400);
        var first = orderAssign(path, admin, assign, "first-dispatch", 200);
        long taskId = first.path("taskId").asLong();
        assertThat(first.path("version").asLong()).isEqualTo(2);
        assertThat(orderAssign(path, admin, assign, "first-dispatch", 200)).isEqualTo(first);
        assertThat(orderAssign(path, admin, Map.of("driverId", otherDriver, "vehicleId", vehicle, "expectedVersion", 1),
                "first-dispatch", 409).path("reason").asText()).isEqualTo("ORDER_REQUEST_KEY_REUSED");

        String firstPath = WORK + "/tasks/" + taskId;
        assertThat(call(HttpMethod.GET, firstPath, driver, null, 200).path("orderNo").asText())
                .isEqualTo(created.path("orderNo").asText());
        assertThat(call(HttpMethod.GET, WORK + "/tasks/page", driver, null, 200).path("records").get(0)
                .path("destinationAddress").asText()).isEqualTo("仓库 B");
        call(HttpMethod.GET, firstPath, otherDriver, null, 404);
        assertThat(call(HttpMethod.POST, path + "/cancel", admin, Map.of("expectedVersion", 2), 409)
                .path("reason").asText()).isEqualTo("ORDER_NOT_DISPATCHABLE");
        call(HttpMethod.POST, firstPath + "/cancel", admin, null, 200);
        var returned = call(HttpMethod.GET, path, admin, null, 200);
        assertThat(returned.path("status").asText()).isEqualTo("WAITING_DISPATCH");
        assertThat(returned.path("taskId").isNull()).isTrue();
        assertThat(returned.path("assignments")).hasSize(1);

        var edit = new java.util.HashMap<>(orderBody("NORMAL", "仓库 A", "仓库 C"));
        edit.put("expectedVersion", 2);
        var edited = call(HttpMethod.PUT, path, admin, edit, 200);
        assertThat(edited.path("version").asLong()).isEqualTo(3);
        assertThat(call(HttpMethod.PUT, path, admin, edit, 409).path("reason").asText()).isEqualTo("ORDER_VERSION_CONFLICT");
        var second = orderAssign(path, admin, Map.of("driverId", driver, "vehicleId", vehicle, "expectedVersion", 3),
                "second-dispatch", 200);
        long secondId = second.path("taskId").asLong();
        assertThat(secondId).isNotEqualTo(taskId);
        assertThat(orderAssign(path, admin, assign, "first-dispatch", 200)).isEqualTo(first);

        var point = Map.of("latitude", 24.48, "longitude", 118.08);
        String secondPath = WORK + "/tasks/" + secondId;
        var departed = call(HttpMethod.POST, secondPath + "/departure", driver, point, 200);
        assertThat(departed.path("destinationAddress").asText()).isEqualTo("仓库 C");
        assertThat(departed.path("departLat").asDouble()).isEqualTo(24.48);
        assertThat(call(HttpMethod.GET, path, admin, null, 200).path("status").asText()).isEqualTo("IN_TRANSIT");
        call(HttpMethod.POST, secondPath + "/completion", driver, point, 200);
        var detail = call(HttpMethod.GET, path, admin, null, 200);
        assertThat(detail.path("status").asText()).isEqualTo("COMPLETED");
        assertThat(detail.path("assignments")).hasSize(2);
        assertThat(detail.path("assignments").get(1).path("destinationAddress").asText()).isEqualTo("仓库 B");
        assertThat(detail.path("assignments").get(1).path("status").asText()).isEqualTo("CANCELED");
        assertThat(call(HttpMethod.GET, ORDERS + "?fleetId=" + fleet + "&status=COMPLETED&requirement=NORMAL",
                admin, null, 200).path("total").asLong()).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM transport_task WHERE transport_order_id=?", Long.class, orderId))
                .isEqualTo(2);
    }

    @Test
    void transportOrdersHandleConcurrentAssignmentEligibilityAndUnavailableRating() throws Exception {
        var high = call(HttpMethod.POST, ORDERS, admin, orderBody("HIGH", "仓库 A", "仓库 B"), 200);
        String highPath = ORDERS + "/" + id(high);
        var request = Map.of("driverId", driver, "vehicleId", vehicle, "expectedVersion", 1);
        assertThat(call(HttpMethod.GET, highPath + "/candidates", admin, null, 200).path("list").get(0)
                .path("unavailableReason").asText()).isEqualTo("RATING_UNAVAILABLE");
        assertThat(orderAssign(highPath, admin, request, "high-dispatch", 409).path("reason").asText())
                .isEqualTo("RATING_UNAVAILABLE");
        assertThat(call(HttpMethod.POST, highPath + "/cancel", admin, Map.of("expectedVersion", 1), 200)
                .path("status").asText()).isEqualTo("CANCELED");

        long secondAdmin = user("reviewer", "PLATFORM_ADMIN", null);
        long orderId = id(call(HttpMethod.POST, ORDERS, admin, orderBody("NORMAL", "仓库 A", "仓库 B"), 200));
        String path = ORDERS + "/" + orderId;
        race(() -> orderDispatch(path, admin, request, "concurrent-a").getStatus(),
                () -> orderDispatch(path, secondAdmin, request, "concurrent-b").getStatus());
        assertThat(call(HttpMethod.GET, path, admin, null, 200).path("assignments")).hasSize(1);

        var overlapping = id(call(HttpMethod.POST, ORDERS, admin, orderBody("NORMAL", "仓库 C", "仓库 D"), 200));
        String overlapPath = ORDERS + "/" + overlapping;
        assertThat(orderAssign(overlapPath, admin, request, "overlap", 409).path("reason").asText())
                .isEqualTo("DRIVER_NOT_ELIGIBLE");
        assertThat(call(HttpMethod.GET, overlapPath, admin, null, 200).path("assignments")).isEmpty();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM transport_task WHERE transport_order_id=?", Long.class, orderId))
                .isEqualTo(1);
    }

    @Test
    void highOrderUsesTheRatingAtConfirmationAndKeepsEachDispatchSnapshot() throws Exception {
        String firstRating = UUID.randomUUID().toString();
        setDispatchRating(firstRating, "85.0", DriverSafetyRating.Level.A, false);
        long orderId = id(call(HttpMethod.POST, ORDERS, admin, orderBody("HIGH", "仓库 A", "仓库 B"), 200));
        String path = ORDERS + "/" + orderId;
        var request = Map.of("driverId", driver, "vehicleId", vehicle, "expectedVersion", 1);
        var preview = call(HttpMethod.GET, path + "/candidates?pageSize=1", admin, null, 200)
                .path("list").get(0);
        assertThat(preview.path("eligible").asBoolean()).isTrue();
        assertThat(preview.path("safetyRating").path("batchId").asText()).isEqualTo(firstRating);
        assertThat(preview.path("safetyRating").path("level").asText()).isEqualTo("A");

        setDispatchRating(firstRating, "85.0", DriverSafetyRating.Level.A, true);
        assertThat(orderAssign(path, admin, request, "rated-first", 409).path("reason").asText())
                .isEqualTo("RATING_UNAVAILABLE");
        String lowerRating = UUID.randomUUID().toString();
        setDispatchRating(lowerRating, "84.9", DriverSafetyRating.Level.B, false);
        var downgraded = call(HttpMethod.GET, path + "/candidates", admin, null, 200).path("list").get(0);
        assertThat(downgraded.path("safetyRating").path("batchId").asText()).isEqualTo(lowerRating);
        assertThat(downgraded.path("safetyRating").path("level").asText()).isEqualTo("B");
        assertThat(downgraded.path("eligible").asBoolean()).isFalse();
        assertThat(downgraded.path("unavailableReason").asText()).isEqualTo("RATING_BELOW_REQUIREMENT");
        assertThat(orderAssign(path, admin, request, "rated-first", 409).path("reason").asText())
                .isEqualTo("RATING_BELOW_REQUIREMENT");
        var unassigned = call(HttpMethod.GET, path, admin, null, 200);
        assertThat(unassigned.path("version").asLong()).isEqualTo(1);
        assertThat(unassigned.path("assignments")).isEmpty();

        String normal = ORDERS + "/" + id(call(HttpMethod.POST, ORDERS, admin, orderBody("NORMAL", "仓库 A", "仓库 C"), 200));
        var normalCandidate = call(HttpMethod.GET, normal + "/candidates", admin, null, 200).path("list").get(0);
        assertThat(normalCandidate.path("safetyRating").path("batchId").asText()).isEqualTo(lowerRating);
        assertThat(normalCandidate.path("eligible").asBoolean()).isTrue();

        setDispatchRating(firstRating, "85.0", DriverSafetyRating.Level.A, false);
        var first = orderAssign(path, admin, request, "rated-first", 200);
        long firstTask = first.path("taskId").asLong();
        var taskPath = WORK + "/tasks/" + firstTask;
        assertThat(call(HttpMethod.GET, taskPath, driver, null, 200).has("safetyRating")).isFalse();
        setDispatchRating(lowerRating, "84.9", DriverSafetyRating.Level.B, false);
        assertThat(orderAssign(path, admin, request, "rated-first", 200)).isEqualTo(first);
        call(HttpMethod.POST, taskPath + "/cancel", admin, null, 200);
        var secondRequest = Map.of("driverId", driver, "vehicleId", vehicle, "expectedVersion", 2);
        assertThat(orderAssign(path, admin, secondRequest, "rated-second", 409).path("reason").asText())
                .isEqualTo("RATING_BELOW_REQUIREMENT");

        String topRating = UUID.randomUUID().toString();
        setDispatchRating(topRating, "97.0", DriverSafetyRating.Level.S, false);
        long secondTask = orderAssign(path, admin, secondRequest, "rated-second", 200).path("taskId").asLong();
        var history = call(HttpMethod.GET, path, admin, null, 200).path("assignments");
        assertThat(history).hasSize(2);
        assertThat(history.get(0).path("id").asLong()).isEqualTo(secondTask);
        assertThat(history.get(0).path("safetyRating").path("batchId").asText()).isEqualTo(topRating);
        assertThat(history.get(0).path("safetyRating").path("score").asDouble()).isEqualTo(97.0);
        assertThat(history.get(1).path("id").asLong()).isEqualTo(firstTask);
        assertThat(history.get(1).path("status").asText()).isEqualTo("CANCELED");
        assertThat(history.get(1).path("safetyRating").path("batchId").asText()).isEqualTo(firstRating);
        assertThat(history.get(1).path("safetyRating").path("level").asText()).isEqualTo("A");
        assertThat(jdbc.queryForObject("SELECT hdfs_path FROM transport_task_rating_reference WHERE task_id=?",
                String.class, firstTask)).isEqualTo("sample/history/" + firstRating + ".json");
        assertThat(orderAssign(path, admin, request, "rated-first", 200)).isEqualTo(first);
    }

    private void setDispatchRating(String batch, String score, DriverSafetyRating.Level level, boolean updating) {
        String path = "sample/history/" + batch + ".json";
        var document = new DriverSafetyRating.PublishedRating(driver, key, "D", batch, new BigDecimal(score), level,
                now, now, true, 1, 1, DriverSafetyRating.LEGACY_RULE_VERSION, path, null, null);
        var reading = new HdfsDriverRatings.Reading(document, updating);
        when(ratings.current(driver)).thenReturn(reading);
        when(ratings.current(org.mockito.ArgumentMatchers.argThat(ids -> ids != null && ids.contains(driver))))
                .thenReturn(Map.of(driver, reading));
        when(ratings.history(path)).thenReturn(document.view(false));
    }

    private Map<String, Object> orderBody(String requirement, String originAddress, String destinationAddress) {
        return Map.of("fleetId", fleet, "taskType", "器械运输", "description", "交接测试货物",
                "originAddress", originAddress, "destinationAddress", destinationAddress,
                "startsAt", now.minusMinutes(1), "endsAt", now.plusHours(1), "requirement", requirement);
    }

    private JsonNode orderAssign(String orderPath, long actor, Object input, String key, int expectedStatus)
            throws Exception {
        var result = orderDispatch(orderPath, actor, input, key);
        assertThat(result.getStatus()).isEqualTo(expectedStatus);
        return json.readTree(result.getContentAsByteArray()).path("data");
    }

    private MockHttpServletResponse orderDispatch(String path, long actor, Object input,
            String key) throws Exception {
        return mvc.perform(request(HttpMethod.POST, path + "/assign")
                        .header("Authorization", "Bearer " + jwt.generateToken(actor, 0))
                        .header("Idempotency-Key", key).contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsBytes(input)))
                .andReturn().getResponse();
    }

    @Test
    void driverProfilesPreserveBindingsAndStoppedFleetAndRunningTaskRejectChanges() throws Exception {
        String path = "/api/drivers/" + driver;
        var profile = Map.of("fleetId", fleet, "employeeNo", key + "-updated", "name", "资料更新", "phone", "13800138000");
        call(HttpMethod.PATCH, "/api/fleets/" + fleet + "/enabled?enabled=false", admin, null, 200);
        var create = Map.of("fleetId", fleet, "employeeNo", key + "-new", "name", "司机", "phone", "13800138001", "password", "Test1234");
        assertThat(driverResponse(HttpMethod.POST, "/api/drivers", create).path("code").asInt()).isEqualTo(409);
        var savedProfile = call(HttpMethod.PUT, path, admin, profile, 200);
        assertThat(savedProfile.path("vehicleId").asLong()).isEqualTo(vehicle);
        assertThat(savedProfile.path("phone").asText()).isEqualTo("13800138000");

        call(HttpMethod.PATCH, "/api/fleets/" + fleet + "/enabled?enabled=true", admin, null, 200);
        String stoppedFleetNo = key + "-stopped";
        jdbc.update("INSERT INTO fleet(fleet_no,name,enabled) VALUES (?, ?, 0)", stoppedFleetNo, "停运测试车队");
        long stoppedFleet = jdbc.queryForObject("SELECT id FROM fleet WHERE fleet_no=?", Long.class, stoppedFleetNo);
        try {
            var transfer = Map.of("fleetId", stoppedFleet, "employeeNo", key + "-transfer",
                    "name", "转队测试司机", "phone", "13800138002");
            String otherPath = "/api/drivers/" + otherDriver;
            assertThat(driverResponse(HttpMethod.PUT, otherPath, transfer).path("code").asInt()).isEqualTo(409);
            assertThat(call(HttpMethod.GET, otherPath, admin, null, 200).path("fleetId").asLong()).isEqualTo(fleet);
        } finally {
            jdbc.update("UPDATE sys_user SET fleet_id=? WHERE id=? AND fleet_id=?", fleet, otherDriver, stoppedFleet);
            jdbc.update("DELETE FROM fleet WHERE id=?", stoppedFleet);
        }
        long replacement = vehicle("n");
        var stale = new java.util.HashMap<>(profile);
        stale.put("vehicleId", vehicle);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var edit = pool.submit(() -> driverResponse(HttpMethod.PUT, path, stale));
            var bind = pool.submit(() -> driverResponse(HttpMethod.PATCH, path + "/vehicle?vehicleId=" + replacement, null));
            assertThat(edit.get(10, TimeUnit.SECONDS).path("code").asInt()).isEqualTo(200);
            assertThat(bind.get(10, TimeUnit.SECONDS).path("code").asInt()).isEqualTo(200);
        }
        assertThat(driverResponse(HttpMethod.GET, path, null).path("data").path("vehicleId").asLong()).isEqualTo(replacement);
        jdbc.update("""
                INSERT INTO transport_task(driver_id,vehicle_id,fleet_id,task_type,description,starts_at,ends_at,status,
                    created_by,created_at,departed_at)
                VALUES(?,?,?,'测试','在途保护',?,?,'RUNNING',?,?,?)
                """, driver, replacement, fleet, now.minusMinutes(10), now.plusHours(1), admin, now, now);
        assertThat(driverResponse(HttpMethod.PATCH, path + "/vehicle", null).path("code").asInt()).isEqualTo(409);
        assertThat(driverResponse(HttpMethod.PATCH, path + "/vehicle?vehicleId=" + vehicle, null)
                .path("code").asInt()).isEqualTo(409);
        var collision = new java.util.HashMap<>(create);
        collision.put("employeeNo", key + "m");
        var conflict = call(HttpMethod.POST, "/api/drivers", admin, collision, 409);
        assertThat(conflict.path("reason").asText()).isEqualTo("EMPLOYEE_NO_CONFLICT");
        assertThat(conflict.path("field").asText()).isEqualTo("employeeNo");
    }

    private JsonNode driverResponse(HttpMethod method, String path, Object body) throws Exception {
        var req = request(method, path).header("Authorization", "Bearer " + jwt.generateToken(admin, 0));
        if (body != null) { req.contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsBytes(body)); }
        return json.readTree(mvc.perform(req).andReturn().getResponse().getContentAsByteArray());
    }

    private Map<String, Object> taskRequest(LocalDateTime starts, LocalDateTime ends) {
        return Map.of("driverId", driver, "vehicleId", vehicle, "type", "运输", "description", "派单校验",
                "startsAt", starts, "endsAt", ends);
    }

    private long requestLeave(LocalDateTime starts, LocalDateTime ends) throws Exception {
        return id(call(HttpMethod.POST, WORK + "/leaves", driver,
                Map.of("type", "PERSONAL", "startsAt", starts, "endsAt", ends, "reason", "请假校验"), 200));
    }

    private JsonNode createWithKey(Object body, String requestKey, int expected) throws Exception {
        var req = request(HttpMethod.POST, WORK + "/tasks").header("Authorization", "Bearer " + jwt.generateToken(admin, 0))
                .header("Idempotency-Key", requestKey).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsBytes(body));
        var response = mvc.perform(req).andReturn().getResponse();
        assertThat(response.getStatus())
                .as("派单响应 %s", response.getContentAsString(java.nio.charset.StandardCharsets.UTF_8))
                .isEqualTo(expected);
        return json.readTree(response.getContentAsByteArray()).path("data");
    }

    private void race(Callable<Integer> first, Callable<Integer> second) throws Exception {
        var ready = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var a = pool.submit(() -> { ready.await(); return first.call(); });
            var b = pool.submit(() -> { ready.await(); return second.call(); });
            ready.countDown();
            assertThat(List.of(a.get(10, TimeUnit.SECONDS), b.get(10, TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder(200, 409);
        }
    }

    @Test
    void logoutInvalidatesATokenRenewedByAnOverlappingRequest() throws Exception {
        var input = new RefreshTokenRequest();
        input.setToken(jwt.generateToken(driver, 0));
        try (var connection = jdbc.getDataSource().getConnection(); var pool = Executors.newFixedThreadPool(2)) {
            connection.setAutoCommit(false);
            try (var lock = connection.prepareStatement("SELECT id FROM sys_user WHERE id=? FOR UPDATE")) {
                lock.setLong(1, driver);
                try (var row = lock.executeQuery()) { assertThat(row.next()).isTrue(); }
            }
            var renewal = pool.submit(() -> {
                try { return auth.refresh(input); }
                catch (BusinessException expired) {
                    assertThat(expired.getCode()).isEqualTo(401);
                    return null;
                }
            });
            var logout = pool.submit(() -> auth.logout(driver));
            try {
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
                while (true) {
                    var waiters = jdbc.queryForObject("""
                            SELECT COUNT(DISTINCT w.REQUESTING_THREAD_ID)
                            FROM performance_schema.data_lock_waits w
                            JOIN performance_schema.data_locks l
                              ON l.ENGINE_LOCK_ID=w.REQUESTING_ENGINE_LOCK_ID AND l.ENGINE=w.ENGINE
                            WHERE l.OBJECT_SCHEMA=DATABASE() AND l.OBJECT_NAME='sys_user'
                              AND l.INDEX_NAME='PRIMARY' AND l.LOCK_DATA=?
                            """, Integer.class, Long.toString(driver));
                    if (waiters == 2) { break; }
                    assertThat(System.nanoTime()).as("both requests reached the same account").isLessThan(deadline);
                    Thread.sleep(25);
                }
            } finally {
                connection.commit();
            }
            String issued = renewal.get(10, TimeUnit.SECONDS);
            logout.get(10, TimeUnit.SECONDS);
            if (issued != null) {
                mvc.perform(request(HttpMethod.GET, "/api/auth/me").header("Authorization", "Bearer " + issued))
                        .andExpect(status().isUnauthorized());
            }
            mvc.perform(request(HttpMethod.GET, "/api/auth/me").header("Authorization", "Bearer " + input.getToken()))
                    .andExpect(status().isUnauthorized());
        }
    }

    @Test
    void maintenanceMileageUsesOnlyNewOrderedCompatibleSamplesAndResetsOneCycle() throws Exception {
        String plan = CARE + "/plans/" + vehicle;
        long at = System.currentTimeMillis() - 150_000;
        jdbc.update("""
                INSERT INTO vehicle_telemetry(vehicle_id,driver_id,sampled_at,latitude,longitude,
                    received_at,coordinate_system) VALUES(?,?,?,24,118,?,'WGS-84')
                """, vehicle, driver, at, at);
        call(HttpMethod.PUT, plan, admin, Map.of(), 400);
        var created = call(HttpMethod.PUT, plan, admin, Map.of("intervalKm", 0.1), 200);
        assertThat(created.path("baselineOn").asText()).isEqualTo(today.toString());
        assertThat(created.path("gpsTotalKm").asDouble()).isZero();

        telemetry(at + 10_000, 24.001, "WGS-84");
        telemetry(at + 20_000, 24.002, "WGS-84");
        assertThat(call(HttpMethod.GET, CARE + "/vehicles/" + vehicle + "/mileage", admin, null, 200)
                .path("gpsTotalKm").asDouble()).isBetween(0.110, 0.112);
        telemetry(at + 20_000, 30, "WGS-84");
        telemetry(at + 15_000, 24.006, "WGS-84");
        telemetry(at + 30_000, 24.003, "WGS-84");
        telemetry(at + 40_000, 24.004, null);
        telemetry(at + 80_000, 24.005, null);
        telemetry(at + 90_000, 30, null);
        var changed = call(HttpMethod.PUT, plan, admin, Map.of("intervalDays", 7, "intervalKm", 0.1), 200);
        assertThat(changed.path("due").asBoolean()).isTrue();
        assertThat(changed.path("cycleDistanceKm").asDouble()).isBetween(0.221, 0.223);
        assertThat(call(HttpMethod.GET, CARE + "/plans", driver, null, 200)).hasSize(1);
        assertThat(call(HttpMethod.GET, CARE + "/plans", otherDriver, null, 200)).isEmpty();
        call(HttpMethod.POST, plan + "/complete", admin, Map.of("cycle", 1), 403);
        call(HttpMethod.POST, plan + "/complete", otherDriver, Map.of("cycle", 1), 404);
        reminders.scan();
        reminders.scan();
        String history = CARE + "/reminders?fleetId=" + fleet + "&sourceType=MAINTENANCE";
        assertThat(call(HttpMethod.GET, history, driver, null, 200).path("total").asLong()).isEqualTo(1);
        race(() -> rawStatus(HttpMethod.POST, plan + "/complete", driver, Map.of("cycle", 1)),
                () -> rawStatus(HttpMethod.POST, plan + "/complete", driver, Map.of("cycle", 1)));
        assertThat(call(HttpMethod.GET, CARE + "/plans", driver, null, 200).get(0)
                .path("cycleDistanceKm").asDouble()).isZero();
        assertThat(call(HttpMethod.GET, history, driver, null, 200).path("total").asLong()).isZero();
        assertThat(call(HttpMethod.GET, history, admin, null, 200).path("total").asLong()).isEqualTo(1);
        jdbc.update("UPDATE sys_user SET vehicle_id=NULL WHERE id=?", driver);
        jdbc.update("UPDATE sys_user SET vehicle_id=? WHERE id=?", vehicle, otherDriver);
        telemetry(otherDriver, at + 100_000, 30.001, null);
        telemetry(otherDriver, at + 110_000, 30.002, null);
        assertThat(call(HttpMethod.GET, CARE + "/vehicles/" + vehicle + "/mileage", admin, null, 200)
                .path("gpsTotalKm").asDouble()).isBetween(0.332, 0.335);
    }

    @Test
    void mileageFiltersStationaryNoiseWhileKeepingShortLegsWithMeasuredMotion() throws Exception {
        long at = System.currentTimeMillis() - 70_000;
        telemetry(driver, at, 24.0000, null, null);
        telemetry(driver, at + 10_000, 24.0001, null, null);
        telemetry(driver, at + 20_000, 24.0001, null, 0.1);
        telemetry(driver, at + 30_000, 24.0011, null, 0.2);
        telemetry(driver, at + 40_000, 24.0012, null, 3.0);
        assertThat(call(HttpMethod.GET, CARE + "/vehicles/" + vehicle + "/mileage", admin, null, 200)
                .path("gpsTotalKm").asDouble()).isBetween(0.010, 0.012);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM vehicle_telemetry WHERE vehicle_id=?",
                Integer.class, vehicle)).isEqualTo(5);
    }

    @Test
    void repairAndFuelHistoryStaysWithTheOriginalDriverAfterRebinding() throws Exception {
        String repairs = CARE + "/repairs";
        var description = Map.of("description", "制动检查");
        call(HttpMethod.POST, repairs, admin, description, 403);
        call(HttpMethod.POST, repairs, otherDriver, description, 404);
        call(HttpMethod.POST, repairs, driver, Map.of("description", "制动检查", "vehicleId", Long.MAX_VALUE), 404);
        long repairId = id(call(HttpMethod.POST, repairs, driver, description, 200));
        String repair = repairs + "/" + repairId;
        call(HttpMethod.POST, repair + "/complete", driver, null, 409);
        call(HttpMethod.POST, repair + "/start", driver, null, 403);
        assertThat(call(HttpMethod.POST, repair + "/start", admin, null, 200).path("status").asText())
                .isEqualTo("IN_REPAIR");
        String fuel = CARE + "/fuel-records";
        var payload = Map.of("fueledAt", today.atTime(23, 59, 59), "latitude", 24.48,
                "longitude", 118.08, "coordinateSystem", "WGS-84", "amount", 200.01);
        call(HttpMethod.POST, fuel, admin, payload, 403);
        var wrongVehicle = new java.util.HashMap<String, Object>(payload);
        wrongVehicle.put("vehicleId", Long.MAX_VALUE);
        call(HttpMethod.POST, fuel, driver, wrongVehicle, 404);
        call(HttpMethod.POST, fuel, driver, payload, 200);
        jdbc.update("UPDATE sys_user SET vehicle_id=NULL WHERE id=?", driver);
        jdbc.update("UPDATE sys_user SET vehicle_id=? WHERE id=?", vehicle, otherDriver);
        call(HttpMethod.POST, repair + "/complete", otherDriver, null, 404);
        assertThat(call(HttpMethod.POST, repair + "/complete", driver, null, 200).path("status").asText())
                .isEqualTo("COMPLETED");
        assertThat(call(HttpMethod.GET, repairs, driver, null, 200).path("total").asLong()).isEqualTo(1);
        assertThat(call(HttpMethod.GET, repairs, otherDriver, null, 200).path("total").asLong()).isZero();
        String dailyFuel = fuel + "?start=" + today + "&end=" + today + "&vehicleId=" + vehicle;
        var adminFuel = call(HttpMethod.GET, dailyFuel, admin, null, 200);
        assertThat(adminFuel.path("total").asLong()).isEqualTo(1);
        assertThat(adminFuel.path("list").get(0).path("driverId").asLong()).isEqualTo(driver);
        assertThat(call(HttpMethod.GET, dailyFuel, driver, null, 200).path("total").asLong()).isEqualTo(1);
        assertThat(call(HttpMethod.GET, dailyFuel, otherDriver, null, 200).path("total").asLong()).isZero();
    }

    @Test
    void certificateImagesReplaceTogetherAndRemindersTrackTheCurrentDriverAndExpiry() throws Exception {
        String certificates = CARE + "/certificates";
        String upload = certificates + "/VEHICLE/" + vehicle + "/INSURANCE/images";
        var generated = new java.awt.image.BufferedImage(1, 1, java.awt.image.BufferedImage.TYPE_INT_RGB);
        var output = new java.io.ByteArrayOutputStream();
        assertThat(javax.imageio.ImageIO.write(generated, "png", output)).isTrue();
        byte[] image = output.toByteArray();
        var validImage = new MockMultipartFile("image1", "proof.png", "image/png", image);
        var invalidImage = new MockMultipartFile("image2", "fake.png", "image/png", new byte[]{1, 2, 3});
        var truncatedImage = new MockMultipartFile("image2", "truncated.png", "image/png",
                java.util.Arrays.copyOf(image, 33));
        upload(upload, otherDriver, today, 404, validImage);
        var certificate = upload(upload, driver, today, 200, validImage);
        assertThat(certificate.path("expired").asBoolean()).isFalse();
        long certificateId = id(certificate);
        String imagePath = CARE + "/certificate-images/" + id(certificate.path("images").get(0));
        assertThat(mvc.perform(request(HttpMethod.GET, imagePath).header("Authorization", "Bearer " + jwt.generateToken(driver, 0)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray()).isEqualTo(image);
        call(HttpMethod.GET, imagePath, otherDriver, null, 404);
        upload(upload, admin, today.plusDays(2), 400, validImage, invalidImage);
        upload(upload, admin, today.plusDays(2), 400, validImage, truncatedImage);
        var list = call(HttpMethod.GET, certificates, driver, null, 200);
        assertThat(id(list.get(0).path("images").get(0))).isEqualTo(id(certificate.path("images").get(0)));
        reminders.scan();
        reminders.scan();
        String history = CARE + "/reminders?fleetId=" + fleet + "&sourceType=CERTIFICATE";
        assertThat(call(HttpMethod.GET, history, driver, null, 200).path("total").asLong()).isEqualTo(1);
        jdbc.update("UPDATE sys_user SET vehicle_id=NULL WHERE id=?", driver);
        jdbc.update("UPDATE sys_user SET vehicle_id=? WHERE id=?", vehicle, otherDriver);
        assertThat(call(HttpMethod.GET, history, driver, null, 200).path("total").asLong()).isZero();
        reminders.scan();
        assertThat(call(HttpMethod.GET, history, otherDriver, null, 200).path("total").asLong()).isEqualTo(1);
        assertThat(call(HttpMethod.GET, history, admin, null, 200).path("total").asLong()).isEqualTo(2);
        var expired = call(HttpMethod.PATCH, certificates + "/" + certificateId + "/expiry", admin,
                Map.of("expiresOn", today.minusDays(1)), 200);
        assertThat(expired.path("expired").asBoolean()).isTrue();
        assertThat(call(HttpMethod.GET, history, otherDriver, null, 200).path("total").asLong()).isZero();
        assertThat(upload(upload, otherDriver, today.plusDays(1), 200, validImage).path("images")).hasSize(1);
        call(HttpMethod.GET, imagePath, admin, null, 404);
    }

    private void telemetry(long at, double latitude, String system) throws Exception {
        telemetry(driver, at, latitude, system);
    }

    private void telemetry(long driverId, long at, double latitude, String system) throws Exception {
        telemetry(driverId, at, latitude, system, null);
    }

    private void telemetry(long driverId, long at, double latitude, String system, Double speedMps) throws Exception {
        var data = new java.util.HashMap<String, Object>(Map.of(
                "vehicleId", vehicle, "sampledAt", at, "latitude", latitude, "longitude", 118));
        if (system != null) { data.put("coordinateSystem", system); }
        if (speedMps != null) { data.put("speedMps", speedMps); }
        call(HttpMethod.POST, "/api/vehicle-telemetry", driverId, data, 200);
    }

    private JsonNode upload(String path, long actor, LocalDate expiry, int expected, MockMultipartFile... files)
            throws Exception {
        var req = org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart(path);
        for (var file : files) { req.file(file); }
        var result = mvc.perform(req.param("expiresOn", expiry.toString())
                        .header("Authorization", "Bearer " + jwt.generateToken(actor, 0)))
                .andExpect(status().is(expected)).andReturn().getResponse();
        return json.readTree(result.getContentAsByteArray()).path("data");
    }

    private long user(String suffix, String role, Long binding) {
        String username = key + suffix;
        jdbc.update("INSERT INTO sys_user(username,password,name,fleet_id,role,vehicle_id) VALUES (?,'unused',?,?,?,?)",
                username, username, fleet, role, binding);
        return jdbc.queryForObject("SELECT id FROM sys_user WHERE username=?", Long.class, username);
    }

    private long vehicle(String suffix) {
        String plate = key + suffix;
        jdbc.update("INSERT INTO vehicle(fleet_id,plate_no,vehicle_type) VALUES (?,?,?)", fleet, plate, "货车");
        return jdbc.queryForObject("SELECT id FROM vehicle WHERE plate_no=?", Long.class, plate);
    }

    private JsonNode call(HttpMethod method, String path, long actor, Object body, int expected) throws Exception {
        var req = request(method, path).header("Authorization", "Bearer " + jwt.generateToken(actor, 0));
        if (body != null) { req.contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsBytes(body)); }
        var result = mvc.perform(req).andExpect(status().is(expected)).andReturn().getResponse();
        return json.readTree(result.getContentAsByteArray()).path("data");
    }

    private int rawStatus(HttpMethod method, String path, long actor, Object body) throws Exception {
        return mvc.perform(request(method, path).header("Authorization", "Bearer " + jwt.generateToken(actor, 0))
                        .contentType(MediaType.APPLICATION_JSON).content(body == null ? new byte[0] : json.writeValueAsBytes(body)))
                .andReturn().getResponse().getStatus();
    }

    private static long id(JsonNode value) { return value.path("id").asLong(); }
}
