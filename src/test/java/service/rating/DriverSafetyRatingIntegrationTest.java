package service.rating;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mars736.driverdistractionfleetsystemspringboot.DriverDistractionFleetSystemSpringbootApplication;
import common.util.JwtUtil;
import mapper.DriverSafetyRatingMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import service.alert.archive.AlertArchiveProperties;
import service.alert.archive.AlertArchiveQueue;
import service.alert.archive.WebHdfsArchiveClient;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@EnabledIfEnvironmentVariable(named = "DRIVER_FLEET_RATING_DB_TESTS", matches = "true")
@SpringBootTest(classes = DriverDistractionFleetSystemSpringbootApplication.class,
        properties = {"driver-safety-rating.enabled=false", "alert.archive.enabled=false", "video.evidence.enabled=false"})
@AutoConfigureMockMvc
class DriverSafetyRatingIntegrationTest {
    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        String url = System.getenv("DRIVER_FLEET_RATING_TEST_DB_URL");
        if (url == null || !url.matches("jdbc:mysql://127\\.0\\.0\\.1:[0-9]+/driver_rating_test(?:_[a-f0-9]{8})?(\\?.*)?")) {
            throw new IllegalArgumentException("评级验收必须使用本机隔离的 driver_rating_test");
        }
        registry.add("spring.datasource.url", () -> url);
    }

    @Autowired JdbcTemplate jdbc;
    @Autowired DriverSafetyRatingStore store;
    @Autowired AlertArchiveQueue archiveQueue;
    @Autowired DriverSafetyRatingMapper mapper;
    @Autowired DriverSafetyRatingProperties settings;
    @Autowired ObjectMapper json;
    @Autowired JwtUtil jwt;
    @Autowired MockMvc mvc;
    @MockitoBean WebHdfsArchiveClient hdfs;

    @Test
    void publishesOnlyHdfsResultsAndMarksNewInputsAsUpdating() throws Exception {
        reset();
        var at = DriverSafetyRatingStore.now();
        long driver = 901;
        fixture(driver, at.minusYears(1));
        jdbc.update("INSERT INTO alert_archive_backfill(id,through_id,last_id) VALUES(1,0,0)");
        var admin = adminToken();
        mvc.perform(post("/api/operations/driver-safety-rating/batches").header("Authorization", admin))
                .andExpect(status().isServiceUnavailable());
        settings.setEnabled(true);
        try {
            var batch = store.manual();
            var worker = new DriverSafetyRatingWorker(store, mapper, settings, new AlertArchiveProperties(), hdfs, json);
            addVersion(at, driver, 1, "OPEN");
            worker.runOnce(at.plusSeconds(1));
            verifyNoInteractions(hdfs);
            var archive = archiveQueue.claim(at.plusSeconds(2), 10);
            assertThat(archiveQueue.complete(archive, at.plusSeconds(2), true)).isTrue();
            worker.runOnce(at.plusSeconds(3));
            String path = store.get(batch.id()).hdfsPath();
            assertThat(path).matches("batches/[0-9-]+/full-[0-9-]+");
            verify(hdfs).publishRatingDocument(anyString(), eq(path + "/source-manifest.txt"), argThat(input ->
                    new String(input, java.nio.charset.StandardCharsets.UTF_8).contains(archive.batch().id())));
            when(hdfs.readRatingDocument(anyString(), eq(path + "/outcome.json"), anyInt())).thenReturn(bytes("""
                    {"attempt":"attempt-001","status":"SUCCEEDED","stage1ApplicationId":"application_100_0001","stage2ApplicationId":"application_100_0002"}
                    """));
            worker.runOnce(at.plusSeconds(4));
            assertThat(store.get(batch.id()).status()).isEqualTo(DriverSafetyRating.Status.PUBLISHED);

            var owner = mapper.ratingOwners(java.util.List.of(driver)).getFirst();
            String directory = "drivers/" + owner.fleetNo() + "/" + owner.username();
            var result = new DriverSafetyRating.PublishedRating(driver, owner.fleetNo(), owner.username(), batch.id(),
                    new java.math.BigDecimal("92.0"), DriverSafetyRating.Level.A, at, at, false, 1,
                    owner.inputVersion(), DriverSafetyRating.RULE_VERSION, directory + "/history/test.json", 1, 2);
            when(hdfs.readRatingDocument(anyString(), eq(directory + "/current.json"), anyInt()))
                    .thenReturn(json.writeValueAsBytes(result));
            mvc.perform(get("/api/drivers/" + driver).header("Authorization", admin))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data.safetyRating.score").value(92.0))
                    .andExpect(jsonPath("$.data.safetyRating.updating").value(false));
            addVersion(at.plusSeconds(5), driver, 2, "REVOKED");
            mvc.perform(get("/api/drivers/" + driver).header("Authorization", admin))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data.safetyRating.updating").value(true));
        } finally {
            settings.setEnabled(false);
        }
    }

    @Test
    void driverBatchWaitsForDurableInputAndFreezesOnlyThatDriver() {
        reset();
        var at = DriverSafetyRatingStore.now();
        long driver = 901;
        fixture(driver, at.minusYears(1));
        fixture(902, at.minusYears(1));
        jdbc.update("INSERT INTO alert_archive_backfill(id,through_id,last_id) VALUES(1,0,0)");
        jdbc.update("""
                INSERT INTO driver_safety_rating_batch(id,status,day_key,data_as_of,hdfs_path,rule_version)
                VALUES(?,'PUBLISHED',?,?,'batches/previous',?)
                """, UUID.randomUUID().toString(), DriverSafetyRatingStore.dayAt(at), at, DriverSafetyRating.RULE_VERSION);
        archiveVersion(at, driver, 1, "OPEN");
        addVersion(at.plusSeconds(1), driver, 2, "CONFIRMED");
        var unrelated = store.next(at.plusSeconds(2));
        assertThat(unrelated.targetDriverId()).isEqualTo(902);
        assertThat(store.freeze(unrelated, at.plusSeconds(2))).isTrue();
        assertThat(mapper.loadRoster(unrelated.id())).extracting(DriverSafetyRating.Roster::driverId).containsExactly(902L);
        store.fail(unrelated.id(), "test retry");
        var confirmed = archiveQueue.claim(at.plusSeconds(2), 10);
        assertThat(archiveQueue.complete(confirmed, at.plusSeconds(2), true)).isTrue();
        var next = store.next(at.plusSeconds(3));
        assertThat(next.targetDriverId()).isEqualTo(driver);
        assertThat(store.freeze(next, at.plusSeconds(3))).isTrue();
        assertThat(mapper.loadRoster(next.id()).getFirst().inputVersion())
                .isEqualTo(mapper.ratingOwners(java.util.List.of(driver)).getFirst().inputVersion());
        assertThat(mapper.loadFiles(next.id())).hasSize(2);
    }

    @Test
    void dailyBoundaryUsesBeijingTime() {
        LocalDate monday = LocalDate.of(2026, 11, 30);
        assertThat(DriverSafetyRatingStore.dayAt(monday.atTime(1, 59))).isEqualTo(monday.minusDays(1));
        assertThat(DriverSafetyRatingStore.dayAt(monday.atTime(2, 0))).isEqualTo(monday);
        assertThat(DriverSafetyRatingStore.dayAt(monday.plusDays(1).atTime(2, 0))).isEqualTo(monday.plusDays(1));
    }

    @Test
    void manualBatchFreezesActualIntervalsIncludingHistoricalAndRunningTasks() throws Exception {
        reset();
        var at = DriverSafetyRatingStore.now();
        long driver = 901;
        fixture(driver, at.minusYears(2));
        long vehicle = jdbc.queryForObject("SELECT id FROM vehicle WHERE plate_no='rating-test-v'", Long.class);
        var oldDeparture = at.minusYears(1);
        var oldArrival = oldDeparture.plusHours(4);
        var runningDeparture = at.minusMinutes(5);
        var completedAfterCutoff = at.minusMinutes(2);
        task(driver, vehicle, "COMPLETED", oldDeparture, oldArrival);
        task(driver, vehicle, "RUNNING", runningDeparture, null);
        task(driver, vehicle, "COMPLETED", completedAfterCutoff, at.plusMinutes(1));
        task(driver, vehicle, "COMPLETED", oldDeparture, oldDeparture);
        task(driver, vehicle, "PENDING", null, null);
        jdbc.update("INSERT INTO alert_archive_backfill(id,through_id,last_id) VALUES(1,0,0)");
        settings.setEnabled(true);
        try {
            var batch = store.manual();
            var worker = new DriverSafetyRatingWorker(store, mapper, settings, new AlertArchiveProperties(), hdfs, json);
            worker.runOnce(batch.dataAsOf().plusSeconds(1));
            var path = store.get(batch.id()).hdfsPath();
            var intervals = "%d\t%s\t%s\n%d\t%s\t%s\n%d\t%s\t%s\n".formatted(
                    driver, oldDeparture, oldArrival, driver, runningDeparture, batch.dataAsOf(),
                    driver, completedAfterCutoff, batch.dataAsOf());
            verify(hdfs).publishRatingDocument(anyString(), eq(path + "/task-intervals.tsv"), eq(bytes(intervals)));
            verify(hdfs).publishRatingDocument(anyString(), eq(path + "/request.json"), argThat(payload ->
                    new String(payload, java.nio.charset.StandardCharsets.UTF_8).contains("\"ruleVersion\":\"lifetime-decay-v2\"")));
            jdbc.update("UPDATE transport_task SET ended_at=? WHERE vehicle_id=? AND status='COMPLETED'", oldArrival.plusHours(3), vehicle);
            jdbc.update("UPDATE driver_safety_rating_batch SET status='PENDING' WHERE id=?", batch.id());
            worker.runOnce(batch.dataAsOf().plusSeconds(2));
            verify(hdfs, times(2)).publishRatingDocument(anyString(), eq(path + "/task-intervals.tsv"), eq(bytes(intervals)));
        } finally {
            settings.setEnabled(false);
        }
    }

    @Test
    void driverReadsOnlyOwnRatingAndLegacyScoresHaveNoReward() throws Exception {
        reset();
        var at = DriverSafetyRatingStore.now();
        long driver = 901;
        fixture(driver, at.minusYears(1));
        fixture(902, at.minusYears(1));
        String path = "/api/operations/driver-safety-rating/me";
        String token = "Bearer " + jwt.generateToken(driver, 0);
        mvc.perform(get(path)).andExpect(status().isUnauthorized());
        mvc.perform(get(path).header("Authorization", adminToken())).andExpect(status().isForbidden());
        settings.setEnabled(true);
        try {
            mvc.perform(get(path).header("Authorization", token))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data").value(org.hamcrest.Matchers.nullValue()));
            var owner = mapper.ratingOwners(java.util.List.of(driver)).getFirst();
            String directory = "drivers/" + owner.fleetNo() + "/" + owner.username();
            var document = json.createObjectNode()
                    .put("driverId", driver).put("fleetNo", owner.fleetNo()).put("username", owner.username())
                    .put("batchId", UUID.randomUUID().toString()).put("score", 96.0).put("level", "S")
                    .put("dataAsOf", at.toString()).put("publishedAt", at.toString()).put("hasDrivingHistory", true)
                    .put("eventCount", 0L).put("inputVersion", owner.inputVersion())
                    .put("ruleVersion", "lifetime-decay-v1").put("historyPath", directory + "/history/test.json");
            when(hdfs.readRatingDocument(anyString(), eq(directory + "/current.json"), anyInt()))
                    .thenReturn(json.writeValueAsBytes(document));
            mvc.perform(get(path).param("driverId", "902").header("Authorization", token)).andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.score").value(96.0))
                    .andExpect(jsonPath("$.data.safeDrivingBonus").value(org.hamcrest.Matchers.nullValue()))
                    .andExpect(jsonPath("$.data.safeDrivingProgress").value(org.hamcrest.Matchers.nullValue()));

            document.put("ruleVersion", "lifetime-decay-v2").put("safeDrivingBonus", 8).put("safeDrivingProgress", 3);
            when(hdfs.readRatingDocument(anyString(), eq(directory + "/current.json"), anyInt()))
                    .thenReturn(json.writeValueAsBytes(document));
            mvc.perform(get(path).header("Authorization", token)).andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.level").value("S"))
                    .andExpect(jsonPath("$.data.safeDrivingBonus").value(8))
                    .andExpect(jsonPath("$.data.safeDrivingProgress").value(3))
                    .andExpect(jsonPath("$.data.updating").value(false));
            mvc.perform(get("/api/drivers/" + driver).header("Authorization", adminToken()))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data.safetyRating.score").value(96.0))
                    .andExpect(jsonPath("$.data.safetyRating.safeDrivingBonus").doesNotHaveJsonPath());
        } finally {
            settings.setEnabled(false);
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void driverRatingReturns503ForAnUnreadableOrInvalidSnapshot(boolean ioFailure) throws Exception {
        reset();
        long driver = 901;
        fixture(driver, DriverSafetyRatingStore.now().minusYears(1));
        String path = "/api/operations/driver-safety-rating/me";
        String token = "Bearer " + jwt.generateToken(driver, 0);
        var owner = mapper.ratingOwners(java.util.List.of(driver)).getFirst();
        String snapshot = "drivers/" + owner.fleetNo() + "/" + owner.username() + "/current.json";
        if (ioFailure) {
            when(hdfs.readRatingDocument(anyString(), eq(snapshot), anyInt()))
                    .thenThrow(new java.io.IOException("HDFS unavailable"));
        } else {
            when(hdfs.readRatingDocument(anyString(), eq(snapshot), anyInt()))
                    .thenReturn(bytes("{}"));
        }
        mvc.perform(get(path).header("Authorization", token)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data").value(org.hamcrest.Matchers.nullValue()));
        settings.setEnabled(true);
        try {
            mvc.perform(get(path).header("Authorization", token)).andExpect(status().isServiceUnavailable())
                    .andExpect(jsonPath("$.message").value("长期安全评级暂不可用，请稍后重试"));
            mvc.perform(get("/api/drivers/" + driver).header("Authorization", adminToken()))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data.safetyRating").doesNotHaveJsonPath());
        } finally {
            settings.setEnabled(false);
        }
    }

    @Test
    void legacyFrozenBatchContinuesAndDailySchedulerBootstrapsV2ThenRefreshesAfterTwo() throws Exception {
        reset();
        var morning = DriverSafetyRatingStore.now().toLocalDate().atTime(2, 0);
        long driver = 901;
        fixture(driver, morning.minusYears(1));
        String legacyBatchId = UUID.randomUUID().toString();
        String legacyPath = "batches/legacy-retry";
        jdbc.update("""
                INSERT INTO driver_safety_rating_batch(id,status,week_key,data_as_of,frozen_at,hdfs_path)
                VALUES(?,'PENDING',?,?,?,?)
                """, legacyBatchId, morning.toLocalDate(), morning, morning, legacyPath);
        jdbc.update("UPDATE driver_safety_rating_control SET active_batch_id=?", legacyBatchId);
        var worker = new DriverSafetyRatingWorker(store, mapper, settings, new AlertArchiveProperties(), hdfs, json);
        worker.runOnce(morning.plusSeconds(1));
        verify(hdfs).publishRatingDocument(anyString(), eq(legacyPath + "/request.json"), argThat(payload ->
                new String(payload, java.nio.charset.StandardCharsets.UTF_8).contains("\"ruleVersion\":\"lifetime-decay-v1\"")));
        verify(hdfs, never()).publishRatingDocument(anyString(), eq(legacyPath + "/task-intervals.tsv"), any());
        store.publish(legacyBatchId, "application_1_1", "application_1_2", morning.plusMinutes(1));

        var bootstrap = store.next(morning.plusMinutes(2));
        assertThat(bootstrap.targetDriverId()).isNull();
        assertThat(bootstrap.view().ruleVersion()).isEqualTo("lifetime-decay-v2");
        mapper.running(bootstrap.id());
        store.publish(bootstrap.id(), "application_1_3", "application_1_4", morning.plusMinutes(3));

        var refresh = store.next(morning.plusDays(1).minusMinutes(1));
        if (refresh != null) {
            assertThat(refresh.targetDriverId()).isEqualTo(driver);
            store.fail(refresh.id(), "test");
        }
        var tomorrow = store.next(morning.plusDays(1));
        assertThat(tomorrow.targetDriverId()).isNull();
        assertThat(tomorrow.view().ruleVersion()).isEqualTo("lifetime-decay-v2");
    }

    private void task(long driver, long vehicle, String status, LocalDateTime departedAt, LocalDateTime endedAt) {
        jdbc.update("""
                INSERT INTO transport_task(driver_id,vehicle_id,fleet_id,task_type,description,starts_at,ends_at,status,
                    created_by,created_at,departed_at,ended_at)
                SELECT ?,v.id,v.fleet_id,'运输','评级任务',NOW()-INTERVAL 1 DAY,NOW()+INTERVAL 1 DAY,?,1,NOW(),?,?
                FROM vehicle v WHERE v.id=?
                """, driver, status, departedAt, endedAt, vehicle);
    }

    private void archiveVersion(LocalDateTime at, long driver, int revision, String status) {
        addVersion(at, driver, revision, status);
        var lease = archiveQueue.claim(at, 10);
        assertThat(archiveQueue.complete(lease, at, true)).isTrue();
    }

    private void addVersion(LocalDateTime at, long driver, int revision, String status) {
        jdbc.update("""
                INSERT INTO alert_archive_outbox(alert_id,revision,recognition_id,driver_id,vehicle_id,
                    captured_at,record_type,status,source,recorded_at)
                VALUES(500,?,500,?,1,COALESCE((SELECT captured_at FROM
                    (SELECT captured_at FROM alert_archive_outbox WHERE alert_id=500 ORDER BY revision LIMIT 1) original),?),'SMS_ALERT',?,'DIRECT_REVIEW',?)
                """, revision, driver, at, status, at);
    }

    private void reset() {
        jdbc.update("UPDATE driver_safety_rating_control SET active_batch_id=NULL");
        for (String table : new String[]{"driver_safety_rating_roster", "driver_safety_rating_input",
                "driver_safety_rating_refresh", "driver_safety_rating_batch", "alert_archive_bundle",
                "alert_archive_outbox", "alert_archive_batch", "alert_archive_backfill"}) {
            jdbc.update("DELETE FROM " + table);
        }
        jdbc.update("DELETE FROM transport_task WHERE vehicle_id IN (SELECT id FROM vehicle WHERE plate_no='rating-test-v')");
        jdbc.update("DELETE FROM vehicle WHERE plate_no='rating-test-v'");
        jdbc.update("DELETE FROM sys_user WHERE username LIKE 'rating-fixture-%'");
        jdbc.update("""
                INSERT INTO vehicle(fleet_id,plate_no) SELECT MIN(id),'rating-test-v' FROM fleet
                """);
    }

    private void fixture(long driver, LocalDateTime registered) {
        jdbc.update("""
                INSERT INTO sys_user(id,username,password,name,role,create_time,fleet_id)
                VALUES(?,?, 'fixture', '评级测试司机', 'DRIVER', ?, (SELECT MIN(id) FROM fleet))
                """, driver, "rating-fixture-" + driver, registered);
    }

    private String adminToken() {
        var row = jdbc.queryForMap("SELECT id,token_version FROM sys_user WHERE username='admin'");
        return "Bearer " + jwt.generateToken(((Number) row.get("id")).longValue(), ((Number) row.get("token_version")).intValue());
    }

    private byte[] bytes(String value) { return value.getBytes(java.nio.charset.StandardCharsets.UTF_8); }
}
