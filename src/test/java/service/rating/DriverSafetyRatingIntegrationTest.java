package service.rating;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mars736.driverdistractionfleetsystemspringboot.DriverDistractionFleetSystemSpringbootApplication;
import common.util.JwtUtil;
import mapper.DriverSafetyRatingMapper;
import mapper.TransportOrderMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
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
    @Autowired TransportOrderMapper orders;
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
            var worker = new DriverSafetyRatingWorker(store, mapper, settings, new AlertArchiveProperties(), hdfs, json, orders);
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
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM driver_safety_rating_result", Integer.class)).isZero();

            var owner = mapper.ratingOwners(java.util.List.of(driver)).getFirst();
            String directory = "drivers/" + owner.fleetNo() + "/" + owner.username();
            var result = new DriverSafetyRating.PublishedRating(driver, owner.fleetNo(), owner.username(), batch.id(),
                    new java.math.BigDecimal("92.0"), DriverSafetyRating.Level.A, at, at, false, 1,
                    owner.inputVersion(), DriverSafetyRating.RULE_VERSION, directory + "/history/test.json");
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
        jdbc.update("INSERT INTO driver_safety_rating_batch(id,status,week_key,data_as_of,hdfs_path) VALUES(?,'PUBLISHED',?,?,'batches/previous')",
                UUID.randomUUID().toString(), DriverSafetyRatingStore.weekAt(at), at);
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
    void weeklyBoundaryUsesBeijingTime() {
        LocalDate monday = LocalDate.of(2026, 11, 30);
        assertThat(DriverSafetyRatingStore.weekAt(monday.atTime(1, 59))).isEqualTo(monday.minusWeeks(1));
        assertThat(DriverSafetyRatingStore.weekAt(monday.atTime(2, 0))).isEqualTo(monday);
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
        jdbc.update("UPDATE driver_safety_rating_control SET active_batch_id=NULL,published_batch_id=NULL");
        for (String table : new String[]{"driver_safety_rating_roster", "driver_safety_rating_result", "driver_safety_rating_input",
                "driver_safety_rating_refresh", "driver_safety_rating_batch", "alert_archive_bundle",
                "alert_archive_outbox", "alert_archive_batch", "alert_archive_backfill"}) {
            jdbc.update("DELETE FROM " + table);
        }
        jdbc.update("DELETE FROM sys_user WHERE username LIKE 'rating-fixture-%'");
    }

    private void fixture(long driver, LocalDateTime registered) {
        jdbc.update("""
                INSERT INTO sys_user(id,username,password,name,role,create_time,fleet_id)
                VALUES(?,?, 'fixture', '评级测试司机', 'DRIVER', ?, (SELECT MIN(id) FROM fleet))
                """, driver, "rating-fixture-" + driver, registered);
    }

    private String adminToken() {
        long id = jdbc.queryForObject("SELECT id FROM sys_user WHERE username='admin'", Long.class);
        return "Bearer " + jwt.generateToken(id, 0);
    }

    private byte[] bytes(String value) { return value.getBytes(java.nio.charset.StandardCharsets.UTF_8); }
}
