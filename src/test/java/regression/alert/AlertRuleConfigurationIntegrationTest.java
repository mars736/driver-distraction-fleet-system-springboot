package regression.alert;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mars736.driverdistractionfleetsystemspringboot.DriverDistractionFleetSystemSpringbootApplication;
import common.util.JwtUtil;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import service.alert.AlertDecisionService;
import service.alert.CapturedInference;
import service.telemetry.VehicleTelemetryService;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@EnabledIfEnvironmentVariable(named = "DRIVER_FLEET_ALERT_RULE_DB_TESTS", matches = "true")
@SpringBootTest(classes = DriverDistractionFleetSystemSpringbootApplication.class, properties = {
        "alert.sms-consecutive-frames=5", "alert.other-hourly-threshold=30", "alert.silent-speed-kmh=5",
        "alert.archive.enabled=false", "driver-safety-rating.enabled=false", "video.evidence.enabled=false",
        "sms.mode=disabled"
})
@AutoConfigureMockMvc
class AlertRuleConfigurationIntegrationTest {
    private static final String PATH = "/api/alerts/rule-configuration";
    @TempDir static Path uploads;

    @DynamicPropertySource
    static void uploads(DynamicPropertyRegistry registry) {
        registry.add("file.upload-dir", () -> uploads.toString());
    }

    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired JwtUtil jwt;
    @Autowired ObjectMapper json;
    @Autowired AlertDecisionService decisions;
    @MockitoBean VehicleTelemetryService speeds;

    private long adminId;
    private long driverId;
    private long fleetId;
    private long vehicleId;
    private byte[] jpeg;
    private long sequence;

    @BeforeEach
    void fixtures() throws Exception {
        assertThat(jdbc.queryForObject("SELECT DATABASE()", String.class)).startsWith("codex_alert_rules_");
        adminId = jdbc.queryForObject("SELECT id FROM sys_user WHERE username='admin'", Long.class);
        String key = UUID.randomUUID().toString().substring(0, 12);
        jdbc.update("INSERT INTO fleet(fleet_no,name) VALUES (?, '告警参数测试车队')", key);
        fleetId = jdbc.queryForObject("SELECT id FROM fleet WHERE fleet_no=?", Long.class, key);
        jdbc.update("INSERT INTO vehicle(fleet_id,plate_no) VALUES (?,?)", fleetId, key);
        vehicleId = jdbc.queryForObject("SELECT id FROM vehicle WHERE plate_no=?", Long.class, key);
        jdbc.update("""
                INSERT INTO sys_user(username,password,name,role,fleet_id,vehicle_id)
                VALUES (?,'unused','规则测试司机','DRIVER',?,?)
                """, key, fleetId, vehicleId);
        driverId = jdbc.queryForObject("SELECT id FROM sys_user WHERE username=?", Long.class, key);
        try (var bytes = new ByteArrayOutputStream()) {
            ImageIO.write(new BufferedImage(8, 8, BufferedImage.TYPE_INT_RGB), "jpg", bytes);
            jpeg = bytes.toByteArray();
        }
    }

    @AfterEach
    void cleanup() {
        if (vehicleId == 0) return;
        jdbc.update("DELETE FROM alert_record WHERE vehicle_id=?", vehicleId);
        jdbc.update("DELETE FROM recognition_record WHERE vehicle_id=?", vehicleId);
        jdbc.update("DELETE FROM alert_vehicle_state WHERE vehicle_id=?", vehicleId);
        jdbc.update("DELETE FROM sys_user WHERE id=?", driverId);
        jdbc.update("DELETE FROM vehicle WHERE id=?", vehicleId);
        jdbc.update("DELETE FROM fleet WHERE id=?", fleetId);
        jdbc.update("DELETE FROM operation_log WHERE action='ALERT_RULE_CONFIGURATION_UPDATE' AND actor_id=?", adminId);
        if (jdbc.queryForObject("""
                SELECT COUNT(*) FROM information_schema.tables
                WHERE table_schema=DATABASE() AND table_name='alert_rule_config'
                """, Integer.class) == 1) {
            jdbc.update("DELETE FROM alert_rule_config WHERE id=1");
        }
    }

    @Test
    void savesRulesAndAppliesAllThreeThresholdsImmediately() throws Exception {
        JsonNode initial = configuration();
        assertThat(initial.path("smsConsecutiveFrames").path("value").asInt()).isEqualTo(5);
        when(speeds.speedKmh(anyLong(), anyLong(), anyLong())).thenReturn(20.0);
        frame(1);
        assertThat(countAlerts("SMS_ALERT")).isZero();

        String version = initial.path("version").asText();
        mvc.perform(update(version, 2, 2, 7.5).header("Authorization", token(adminId)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.smsConsecutiveFrames.operator").value("GTE"))
                .andExpect(jsonPath("$.data.otherHourlyThreshold.operator").value("GT"))
                .andExpect(jsonPath("$.data.silentSpeedKmh.operator").value("LTE"));
        JsonNode saved = configuration();
        assertThat(saved.path("version").asText()).isNotEqualTo(version);
        assertThat(saved.path("source").asText()).isEqualTo("DATABASE");
        assertThat(saved.path("silentSpeedKmh").path("value").asDouble()).isEqualTo(7.5);
        assertThat(jdbc.queryForObject("SELECT sms_consecutive_frames FROM alert_rule_config WHERE id=1", Integer.class))
                .isEqualTo(2);

        frame(3);
        frame(1);
        assertThat(countAlerts("SMS_ALERT")).isEqualTo(1);
        frame(0);
        for (int i = 0; i < 2; i++) {
            frame(2);
            frame(0);
        }
        assertThat(countAlerts("BACKLOG")).isZero();
        frame(2);
        frame(0);
        frame(2);
        assertThat(countAlerts("BACKLOG")).isEqualTo(1);

        when(speeds.speedKmh(anyLong(), anyLong(), anyLong())).thenReturn(7.5);
        String silent = frame(1);
        frame(1);
        assertThat(jdbc.queryForObject("SELECT decision_reason FROM recognition_record WHERE source_key=?",
                String.class, silent)).isEqualTo("LOW_SPEED");
        assertThat(countAlerts("SMS_ALERT")).isEqualTo(1);
        assertThat(auditCount()).isEqualTo(1);
    }

    @Test
    void rejectsInvalidUnauthorizedAndStaleSubmissions() throws Exception {
        String version = configuration().path("version").asText();
        mvc.perform(update(version, 6, 20, 3)).andExpect(status().isUnauthorized());
        mvc.perform(update(version, 6, 20, 3).header("Authorization", token(driverId)))
                .andExpect(status().isForbidden());
        for (Number invalid : List.of(0, -1, 1.5, 2147483648L)) {
            mvc.perform(update(version, invalid, 20, 3).header("Authorization", token(adminId)))
                    .andExpect(status().isBadRequest());
        }
        mvc.perform(update(version, 6, 0, 3).header("Authorization", token(adminId)))
                .andExpect(status().isBadRequest());
        mvc.perform(update(version, 6, 20, -0.1).header("Authorization", token(adminId)))
                .andExpect(status().isBadRequest());
        mvc.perform(put(PATH).contentType(MediaType.APPLICATION_JSON).content("{}")
                .header("Authorization", token(adminId))).andExpect(status().isBadRequest());
        assertThat(configuration().path("version").asText()).isEqualTo(version);
        assertThat(auditCount()).isZero();

        mvc.perform(update(version, 6, 20, 0).header("Authorization", token(adminId)))
                .andExpect(status().isOk());
        mvc.perform(update(version, 9, 40, 15).header("Authorization", token(adminId)))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value(409));
        assertThat(configuration().path("smsConsecutiveFrames").path("value").asInt()).isEqualTo(6);
        assertThat(auditCount()).isEqualTo(1);
    }

    @Test
    void concurrentFirstSaveCommitsExactlyOneVersionAndAudit() throws Exception {
        String version = configuration().path("version").asText();
        String authorization = token(adminId);
        var start = new CyclicBarrier(2);
        try (var workers = Executors.newFixedThreadPool(2)) {
            var first = workers.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                return mvc.perform(update(version, 6, 30, 5).header("Authorization", authorization))
                        .andReturn().getResponse().getStatus();
            });
            var second = workers.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                return mvc.perform(update(version, 7, 31, 6).header("Authorization", authorization))
                        .andReturn().getResponse().getStatus();
            });
            assertThat(List.of(first.get(10, TimeUnit.SECONDS), second.get(10, TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder(200, 409);
        }
        assertThat(auditCount()).isEqualTo(1);
    }

    private JsonNode configuration() throws Exception {
        var response = mvc.perform(get(PATH).header("Authorization", token(adminId)))
                .andExpect(status().isOk()).andReturn().getResponse();
        return json.readTree(response.getContentAsByteArray()).path("data");
    }

    private MockHttpServletRequestBuilder update(String version, Number frames, Number hourly, Number speed) throws Exception {
        return put(PATH).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsBytes(Map.of(
                "expectedVersion", version, "smsConsecutiveFrames", frames,
                "otherHourlyThreshold", hourly, "silentSpeedKmh", speed)));
    }

    private String token(long id) {
        return "Bearer " + jwt.generateToken(id, 0);
    }

    private String frame(int prediction) throws Exception {
        String key = UUID.randomUUID().toString();
        long capturedAt = Instant.parse("2026-12-10T03:20:00Z").toEpochMilli() + sequence++;
        decisions.process(new CapturedInference(key, sequence, null, vehicleId, driverId,
                capturedAt, prediction, false, 0.9, -1, 0.5, jpeg), false);
        return key;
    }

    private long countAlerts(String type) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM alert_record WHERE vehicle_id=? AND record_type=?",
                Long.class, vehicleId, type);
    }

    private long auditCount() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM operation_log WHERE actor_id=? AND action=?",
                Long.class, adminId, "ALERT_RULE_CONFIGURATION_UPDATE");
    }
}
