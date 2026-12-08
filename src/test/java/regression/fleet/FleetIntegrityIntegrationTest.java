package regression.fleet;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mars736.driverdistractionfleetsystemspringboot.DriverDistractionFleetSystemSpringbootApplication;
import common.util.JwtUtil;
import dto.auth.RegisterRequest;
import mapper.OperationsReminderMapper;
import org.mybatis.spring.SqlSessionTemplate;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.support.TransactionTemplate;
import service.auth.AuthService;
import service.fleet.FleetService;
import service.operations.OperationsReminderService;

import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.reset;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@EnabledIfEnvironmentVariable(named = "DRIVER_FLEET_DB_TESTS", matches = "true")
@SpringBootTest(classes = DriverDistractionFleetSystemSpringbootApplication.class)
@AutoConfigureMockMvc
class FleetIntegrityIntegrationTest {
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired JwtUtil jwt;
    @Autowired ObjectMapper json;
    @Autowired TransactionTemplate transactions;
    @Autowired FleetService fleets;
    @Autowired AuthService auth;
    @Autowired SqlSessionTemplate sqlSession;
    @Autowired OperationsReminderService reminders;
    @MockitoSpyBean OperationsReminderMapper reminderMapper;

    private final String key = "fleet-" + UUID.randomUUID().toString().substring(0, 8);
    private Long fleetId;
    private Long destinationId;
    private Long vehicleId;
    private Long driverCertificateFixture;
    private String administrator;

    @BeforeEach
    void createFleet() {
        jdbc.update("INSERT INTO fleet(fleet_no,name) VALUES (?,?)", key, "车队完整性测试");
        fleetId = jdbc.queryForObject("SELECT id FROM fleet WHERE fleet_no=?", Long.class, key);
        var admin = jdbc.queryForMap("SELECT id, token_version FROM sys_user WHERE username='admin'");
        administrator = "Bearer " + jwt.generateToken(((Number) admin.get("id")).longValue(),
                ((Number) admin.get("token_version")).intValue());
    }

    @AfterEach
    void cleanup() {
        if (fleetId == null) { return; }
        if (vehicleId != null) {
            jdbc.update("DELETE FROM vehicle_maintenance_plan WHERE vehicle_id=?", vehicleId);
            jdbc.update("DELETE FROM operation_certificate WHERE subject_id=? AND subject_type='VEHICLE'", vehicleId);
            jdbc.update("DELETE FROM fuel_record WHERE vehicle_id=?", vehicleId);
            jdbc.update("DELETE FROM vehicle_repair WHERE vehicle_id=?", vehicleId);
            jdbc.update("DELETE FROM recognition_record WHERE source_key=?", key);
            jdbc.update("DELETE FROM vehicle_telemetry WHERE vehicle_id=?", vehicleId);
            jdbc.update("DELETE FROM camera WHERE vehicle_id=?", vehicleId);
            jdbc.update("DELETE FROM transport_task WHERE vehicle_id=?", vehicleId);
            jdbc.update("DELETE FROM sys_user WHERE vehicle_id=?", vehicleId);
            jdbc.update("DELETE FROM vehicle WHERE id=?", vehicleId);
        }
        if (driverCertificateFixture != null) {
            jdbc.update("DELETE FROM operation_reminder WHERE source_type='CERTIFICATE' AND source_id=?", driverCertificateFixture);
            jdbc.update("DELETE FROM operation_certificate WHERE id=?", driverCertificateFixture);
        }
        jdbc.update("DELETE FROM sys_user WHERE fleet_id=? AND username=?", destinationId, key);
        jdbc.update("DELETE FROM driver_leave WHERE fleet_id=?", fleetId);
        jdbc.update("DELETE FROM transport_order WHERE order_no=?", key);
        jdbc.update("DELETE FROM operation_log WHERE fleet_id IN (?,?)", fleetId, destinationId);
        jdbc.update("DELETE FROM sys_user WHERE fleet_id=?", fleetId);
        jdbc.update("DELETE FROM vehicle WHERE fleet_id=?", fleetId);
        jdbc.update("DELETE FROM fleet WHERE id IN (?,?)", fleetId, destinationId);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void eitherTypeOfInactiveReferenceBlocksDeletionOverHttp(boolean driverReference) throws Exception {
        if (driverReference) {
            jdbc.update("""
                    INSERT INTO sys_user(username,password,name,fleet_id,role,enabled)
                    VALUES (?, ?, '司机', ?, 'DRIVER', 0)
                    """, key, "test-only", fleetId);
        } else {
            jdbc.update("INSERT INTO vehicle(fleet_id,plate_no,monitor_enabled) VALUES (?,?,0)", fleetId, key);
        }

        mvc.perform(delete("/api/fleets/{id}", fleetId).header("Authorization", administrator))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(409))
                .andExpect(jsonPath("$.message", containsString(driverReference ? "1 名司机" : "1 辆车辆")));

        assertThat(fleetCount()).isEqualTo(1);
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM operation_log WHERE fleet_id=? AND action='FLEET_DELETE'
                """, Integer.class, fleetId)).isZero();
    }

    @Test
    void fleetWithoutReferencesCanBeDeletedAndAudited() throws Exception {
        mvc.perform(delete("/api/fleets/{id}", fleetId).header("Authorization", administrator))
                .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(200));

        assertThat(fleetCount()).isZero();
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM operation_log WHERE fleet_id=? AND action='FLEET_DELETE'
                """, Integer.class, fleetId)).isEqualTo(1);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", ",\"enabled\":true"})
    void editingReturnsPersistedFieldsAndActualEnabledStatus(String requestedEnabled) throws Exception {
        jdbc.update("UPDATE fleet SET enabled=0 WHERE id=?", fleetId);
        mvc.perform(put("/api/fleets/{id}", fleetId).header("Authorization", administrator)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"fleetNo":"%s","name":"新车队名"%s}
                                """.formatted(key, requestedEnabled)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.name").value("新车队名"))
                .andExpect(jsonPath("$.data.enabled").value(false))
                .andExpect(jsonPath("$.data.createTime").isNotEmpty());
        assertThat(jdbc.queryForObject("SELECT enabled FROM fleet WHERE id=?", Integer.class, fleetId)).isZero();
    }

    @Test
    void disabledFleetIsHiddenFromRegistrationAndDirectRegistrationCannotUseIt() throws Exception {
        jdbc.update("UPDATE fleet SET enabled=0 WHERE id=?", fleetId);
        mvc.perform(get("/api/auth/fleets"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[*].fleetId", not(hasItem(fleetId.intValue()))));
        mvc.perform(post("/api/auth/register").contentType(MediaType.APPLICATION_JSON).content(registrationBody()))
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message", containsString("已停用")));

        assertThat(driverCount()).isZero();
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void concurrentDeleteAndRegistrationCannotLeaveAnOrphan(boolean registerFirst) throws Exception {
        var request = json.readValue(registrationBody(), RegisterRequest.class);
        var firstWrite = new CountDownLatch(1);
        var secondStarted = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            try {
                var first = pool.submit(() -> transactions.executeWithoutResult(status -> {
                    if (registerFirst) { auth.register(request); }
                    else { fleets.delete(fleetId); }
                    firstWrite.countDown();
                    awaitRelease(release);
                }));
                assertThat(firstWrite.await(10, TimeUnit.SECONDS)).isTrue();
                var second = pool.submit(() -> {
                    secondStarted.countDown();
                    if (registerFirst) {
                        mvc.perform(delete("/api/fleets/{id}", fleetId).header("Authorization", administrator))
                                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value(409));
                    } else {
                        mvc.perform(post("/api/auth/register").contentType(MediaType.APPLICATION_JSON).content(registrationBody()))
                                .andExpect(jsonPath("$.code").value(400));
                    }
                    return null;
                });
                assertThat(secondStarted.await(10, TimeUnit.SECONDS)).isTrue();
                assertThatThrownBy(() -> second.get(300, TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);
                release.countDown();
                first.get(10, TimeUnit.SECONDS);
                second.get(10, TimeUnit.SECONDS);
            } finally {
                release.countDown();
            }
        }
        assertThat(fleetCount()).isEqualTo(registerFirst ? 1 : 0);
        assertThat(driverCount()).isEqualTo(registerFirst ? 1 : 0);
    }

    @ParameterizedTest
    @ValueSource(strings = {"PENDING", "RUNNING"})
    void transferRejectsActiveTasksEvenIfTheVehicleIsUnbound(String status) throws Exception {
        long vehicle = vehicle();
        long destination = destination();
        createTask(vehicle, status);
        mvc.perform(transfer(vehicle, destination, fleetId))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message", containsString("运输任务")));
        assertThat(currentFleet(vehicle)).isEqualTo(fleetId);
    }

    @Test
    void transferRejectsAnInactiveBindingEvenIfTheDriverAlreadyBelongsToTheTargetFleet() throws Exception {
        long vehicle = vehicle();
        long destination = destination();
        jdbc.update("""
                INSERT INTO sys_user(username,password,name,fleet_id,role,enabled,vehicle_id)
                VALUES (?, 'test-only', '司机', ?, 'DRIVER', 0, ?)
                """, key, destination, vehicle);
        mvc.perform(transfer(vehicle, destination, fleetId))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message", containsString("解绑")));
        assertThat(currentFleet(vehicle)).isEqualTo(fleetId);
    }

    @Test
    void transferPreservesCameraAndCompletedTaskAndChecksTheOpenedFleet() throws Exception {
        long vehicle = vehicle();
        long destination = destination();
        jdbc.update("INSERT INTO camera(vehicle_id,stream_url,enabled) VALUES (?,'',0)", vehicle);
        createTask(vehicle, "COMPLETED");
        mvc.perform(transfer(vehicle, destination, fleetId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.fleetId").value(destination))
                .andExpect(jsonPath("$.data.createTime").isNotEmpty());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM camera WHERE vehicle_id=?", Integer.class, vehicle))
                .isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT fleet_id FROM transport_task WHERE vehicle_id=?", Long.class, vehicle))
                .isEqualTo(fleetId);
        mvc.perform(transfer(vehicle, destination, fleetId))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message", containsString("刷新")));
        mvc.perform(transfer(vehicle, fleetId, fleetId))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message", containsString("刷新")));
        assertThat(currentFleet(vehicle)).isEqualTo(destination);
        mvc.perform(delete("/api/fleets/{id}", fleetId).header("Authorization", administrator))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message", containsString("运输任务")));
        mvc.perform(delete("/api/vehicles/{id}", vehicle).header("Authorization", administrator))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message", containsString("摄像头")))
                .andExpect(jsonPath("$.message", containsString("运输任务")));
    }

    @Test
    void ordinaryEditWorksInAStoppedFleetButTransferToOneFails() throws Exception {
        long vehicle = vehicle();
        long destination = destination();
        jdbc.update("UPDATE fleet SET enabled=0 WHERE id IN (?,?)", fleetId, destination);
        mvc.perform(transfer(vehicle, fleetId, fleetId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.vehicleType").value("轻型货车"));
        mvc.perform(transfer(vehicle, destination, null))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message", containsString("已停用")));
        assertThat(currentFleet(vehicle)).isEqualTo(fleetId);
    }

    @Test
    void fleetDeletionReportsCrossFleetDispatchScopeAndKeepsTheOrder() throws Exception {
        long owner = destination();
        jdbc.update("""
                INSERT INTO transport_order (order_no,fleet_id,task_type,description,origin_address,destination_address,
                    starts_at,ends_at,created_by,created_at,updated_at)
                VALUES (?,?, '运输','测试','装货点','卸货点', NOW(),NOW()+INTERVAL 1 HOUR,1,NOW(),NOW())
                """, key, owner);
        jdbc.update("INSERT INTO transport_order_dispatch_fleet(order_id,fleet_id) SELECT id,? FROM transport_order WHERE order_no=?",
                fleetId, key);
        mvc.perform(delete("/api/fleets/{id}", fleetId).header("Authorization", administrator))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message", containsString("承运范围")));
        assertThat(fleetCount()).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM transport_order WHERE order_no=?", Integer.class, key))
                .isEqualTo(1);
    }

    @Test
    void fleetDeletionReportsHistoricalSafetyAndLeaveAfterVehicleTransfer() throws Exception {
        long vehicle = vehicle();
        long destination = destination();
        jdbc.update("""
                INSERT INTO recognition_record(source_key,source_frame_id,vehicle_id,fleet_id,captured_at,
                    pred,ood,participated,decision_reason,speed_status)
                VALUES(?,1,?,?,NOW(),0,0,0,'LOW_SPEED','KNOWN')
                """, key, vehicle, fleetId);
        jdbc.update("""
                INSERT INTO driver_leave(driver_id,fleet_id,leave_type,starts_at,ends_at,reason,status,created_at)
                VALUES(1,?,'PERSONAL',NOW(),NOW()+INTERVAL 1 HOUR,'测试','APPROVED',NOW())
                """, fleetId);
        mvc.perform(transfer(vehicle, destination, null))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.fleetId").value(destination));
        assertThat(jdbc.queryForObject("SELECT fleet_id FROM recognition_record WHERE source_key=?", Long.class, key))
                .isEqualTo(fleetId);
        mvc.perform(delete("/api/fleets/{id}", fleetId).header("Authorization", administrator))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message", containsString("安全识别与告警记录")))
                .andExpect(jsonPath("$.message", containsString("司机请假记录")));
    }

    @Test
    void vehicleDeletionReportsCareAndTelemetryAndRetainsRecords() throws Exception {
        long vehicle = vehicle();
        jdbc.update("""
                INSERT INTO vehicle_maintenance_plan(vehicle_id,interval_days,baseline_on,baseline_km)
                VALUES (?,30,CURRENT_DATE(),0)
                """, vehicle);
        jdbc.update("INSERT INTO vehicle_telemetry(vehicle_id,driver_id,sampled_at,latitude,longitude) VALUES(?,1,1,24,118)",
                vehicle);
        jdbc.update("""
                INSERT INTO operation_certificate (subject_type,subject_id,certificate_type,expires_on,updated_at)
                VALUES ('VEHICLE',?,'VEHICLE_LICENSE',CURRENT_DATE(),NOW())
                """, vehicle);
        jdbc.update("""
                INSERT INTO fuel_record(vehicle_id,driver_id,fueled_at,amount,latitude,longitude,coordinate_system)
                VALUES(?,1,NOW(),100,24,118,'WGS-84')
                """, vehicle);
        jdbc.update("""
                INSERT INTO vehicle_repair(vehicle_id,driver_id,description,status,created_at,updated_at)
                VALUES(?,1,'制动检查','COMPLETED',NOW(),NOW())
                """, vehicle);
        mvc.perform(delete("/api/vehicles/{id}", vehicle).header("Authorization", administrator))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(409))
                .andExpect(jsonPath("$.message", containsString("保养计划")))
                .andExpect(jsonPath("$.message", containsString("定位")))
                .andExpect(jsonPath("$.message", containsString("车辆证照")))
                .andExpect(jsonPath("$.message", containsString("加油记录")))
                .andExpect(jsonPath("$.message", containsString("报修记录")));
        assertThat(currentFleet(vehicle)).isEqualTo(fleetId);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM vehicle_maintenance_plan WHERE vehicle_id=?", Integer.class, vehicle))
                .isEqualTo(1);
    }

    @Test
    void emptyVehicleAndFleetDeleteOverHttpWhileRetainingAuditAndIgnoringDriverCertificateId() throws Exception {
        long vehicle = vehicle();
        jdbc.update("""
                INSERT INTO operation_certificate (subject_type,subject_id,certificate_type,expires_on,updated_at)
                VALUES ('DRIVER',?,'DRIVER_LICENSE',CURRENT_DATE(),NOW())
                """, vehicle);
        driverCertificateFixture = jdbc.queryForObject("""
                SELECT id FROM operation_certificate
                WHERE subject_type='DRIVER' AND subject_id=? AND certificate_type='DRIVER_LICENSE'
                """, Long.class, vehicle);
        mvc.perform(delete("/api/vehicles/{id}", vehicle).header("Authorization", administrator))
                .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(200));
        mvc.perform(delete("/api/vehicles/{id}", vehicle).header("Authorization", administrator))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value(404));
        mvc.perform(delete("/api/fleets/{id}", fleetId).header("Authorization", administrator))
                .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(200));
        mvc.perform(delete("/api/fleets/{id}", fleetId).header("Authorization", administrator))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value(404));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM operation_log WHERE fleet_id=? AND action='VEHICLE_DELETE'",
                Integer.class, fleetId)).isEqualTo(1);
    }

    @Test
    void leaveWaitsOnFleetBeforeTakingTheDriverLock() throws Exception {
        jdbc.update("""
                INSERT INTO sys_user(username,password,name,fleet_id,role)
                VALUES (?,'test-only','司机',?,'DRIVER')
                """, key, fleetId);
        long driver = jdbc.queryForObject("SELECT id FROM sys_user WHERE username=?", Long.class, key);
        var start = java.time.LocalDateTime.now(java.time.ZoneId.of("Asia/Shanghai")).plusHours(1);
        var input = json.writeValueAsString(java.util.Map.of(
                "type", "PERSONAL", "startsAt", start, "endsAt", start.plusHours(1), "reason", "测试"));
        String token = "Bearer " + jwt.generateToken(driver, 0);
        try (var connection = jdbc.getDataSource().getConnection(); var executor = Executors.newSingleThreadExecutor()) {
            connection.setAutoCommit(false);
            try (var lock = connection.prepareStatement("SELECT id FROM fleet WHERE id=? FOR UPDATE")) {
                lock.setLong(1, fleetId);
                try (var rows = lock.executeQuery()) { assertThat(rows.next()).isTrue(); }
            }
            var leave = executor.submit(() -> mvc.perform(post("/api/operations/workforce/leaves")
                    .header("Authorization", token).contentType(MediaType.APPLICATION_JSON).content(input))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("PENDING")));
            try {
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
                while (jdbc.queryForObject("""
                        SELECT COUNT(*) FROM performance_schema.data_lock_waits w
                        JOIN performance_schema.data_locks l
                          ON l.ENGINE_LOCK_ID=w.REQUESTING_ENGINE_LOCK_ID AND l.ENGINE=w.ENGINE
                        WHERE l.OBJECT_SCHEMA=DATABASE() AND l.OBJECT_NAME='fleet'
                          AND l.INDEX_NAME='PRIMARY' AND l.LOCK_DATA=?
                        """, Integer.class, Long.toString(fleetId)) == 0) {
                    assertThat(System.nanoTime()).as("leave request reached the fleet lock").isLessThan(deadline);
                    Thread.sleep(25);
                }
                assertThat(jdbc.queryForObject("SELECT id FROM sys_user WHERE id=? FOR UPDATE NOWAIT", Long.class, driver))
                        .isEqualTo(driver);
            } finally {
                connection.commit();
            }
            leave.get(10, TimeUnit.SECONDS);
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void reminderRereadsTheDriverFleetAfterAConcurrentMove(boolean deleteFormerFleet) throws Exception {
        long destination = destination();
        jdbc.update("""
                INSERT INTO sys_user(username,password,name,fleet_id,role)
                VALUES (?,'test-only','司机',?,'DRIVER')
                """, key, fleetId);
        long driver = jdbc.queryForObject("SELECT id FROM sys_user WHERE username=?", Long.class, key);
        jdbc.update("""
                INSERT INTO operation_certificate(subject_type,subject_id,certificate_type,expires_on,updated_at)
                VALUES ('DRIVER',?,'DRIVER_LICENSE',CURRENT_DATE()+INTERVAL 5 DAY,NOW())
                """, driver);
        driverCertificateFixture = jdbc.queryForObject("""
                SELECT id FROM operation_certificate WHERE subject_type='DRIVER' AND subject_id=?
                """, Long.class, driver);
        var realMapper = sqlSession.getMapper(OperationsReminderMapper.class);
        try (var executor = Executors.newSingleThreadExecutor()) {
            doAnswer(call -> {
                var candidates = realMapper.candidates(call.getArgument(0), call.getArgument(1));
                assertThat(candidates).anySatisfy(candidate -> {
                    assertThat(candidate.driverId()).isEqualTo(driver);
                    assertThat(candidate.fleetId()).isEqualTo(fleetId);
                });
                executor.submit(() -> {
                    jdbc.update("UPDATE sys_user SET fleet_id=? WHERE id=?", destination, driver);
                    if (deleteFormerFleet) { fleets.delete(fleetId); }
                }).get(10, TimeUnit.SECONDS);
                return candidates;
            }).when(reminderMapper).candidates(any(), any());
            reminders.scan();
        }
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM operation_reminder WHERE driver_id=?", Long.class, driver))
                .isZero();
        reset(reminderMapper);
        reminders.scan();
        assertThat(jdbc.queryForObject("SELECT fleet_id FROM operation_reminder WHERE driver_id=?", Long.class, driver))
                .isEqualTo(destination);
    }

    private long vehicle() {
        jdbc.update("INSERT INTO vehicle(fleet_id,plate_no) VALUES (?,?)", fleetId, key);
        vehicleId = jdbc.queryForObject("SELECT id FROM vehicle WHERE plate_no=?", Long.class, key);
        return vehicleId;
    }

    private long destination() {
        jdbc.update("INSERT INTO fleet(fleet_no,name) VALUES (?,?)", key + "-target", "目标车队");
        destinationId = jdbc.queryForObject("SELECT id FROM fleet WHERE fleet_no=?", Long.class, key + "-target");
        return destinationId;
    }

    private long currentFleet(long vehicle) {
        return jdbc.queryForObject("SELECT fleet_id FROM vehicle WHERE id=?", Long.class, vehicle);
    }

    private void createTask(long vehicle, String status) {
        jdbc.update("""
                INSERT INTO transport_task(driver_id,vehicle_id,fleet_id,task_type,description,starts_at,
                    ends_at,status,created_by,created_at)
                VALUES (1,?,?,'运输','测试',NOW(),NOW()+INTERVAL 1 HOUR,?,1,NOW())
                """, vehicle, fleetId, status);
    }

    private MockHttpServletRequestBuilder transfer(long vehicle, long destination, Long expectedFleet) {
        var request = put("/api/vehicles/{id}", vehicle).header("Authorization", administrator)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"fleetId":%d,"plateNo":"%s","vehicleType":"轻型货车"}
                        """.formatted(destination, key));
        if (expectedFleet != null) { request.param("expectedFleetId", expectedFleet.toString()); }
        return request;
    }

    private String registrationBody() {
        return """
                {"fleetId":%d,"employeeNo":"%s","name":"测试司机","phone":"13900001234","password":"testPassword"}
                """.formatted(fleetId, key);
    }

    private int fleetCount() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM fleet WHERE id=?", Integer.class, fleetId);
    }

    private int driverCount() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM sys_user WHERE fleet_id=?", Integer.class, fleetId);
    }

    private static void awaitRelease(CountDownLatch release) {
        try {
            if (!release.await(15, TimeUnit.SECONDS)) { throw new IllegalStateException("Timed out holding fleet lock"); }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while holding fleet lock", e);
        }
    }
}
