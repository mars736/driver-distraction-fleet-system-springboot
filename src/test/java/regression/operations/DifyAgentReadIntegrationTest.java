package regression.operations;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mars736.driverdistractionfleetsystemspringboot.DriverDistractionFleetSystemSpringbootApplication;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import service.alert.archive.ArchiveEvent;
import service.alert.archive.WebHdfsArchiveClient;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@EnabledIfEnvironmentVariable(named = "DRIVER_FLEET_DIFY_DB_TESTS", matches = "true")
@SpringBootTest(classes = DriverDistractionFleetSystemSpringbootApplication.class, properties = {
        "dify-agent.enabled=true", "dify-agent.actor-id=1", "dify-agent.api-key=integration-test-key-only-0123456789",
        "alert.archive.enabled=false", "driver-safety-rating.enabled=false", "video.evidence.enabled=false"
})
@AutoConfigureMockMvc
class DifyAgentReadIntegrationTest {
    private static final String KEY = "Bearer integration-test-key-only-0123456789";
    private static final String ROOT = "/api/agent/v1";

    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper json;
    @MockitoBean WebHdfsArchiveClient hdfs;

    private final String key = UUID.randomUUID().toString().substring(0, 8);
    private final List<String> archiveIds = new ArrayList<>();
    private final LocalDate today = LocalDate.now(ZoneId.of("Asia/Shanghai"));
    private long fleet;
    private long inactiveFleet;

    @BeforeEach
    void fixtures() {
        fleet = fleet("A", "东区" + key, true);
        inactiveFleet = fleet("B", "西区" + key, false);
    }

    @AfterEach
    void cleanup() {
        jdbc.update("DELETE FROM alert_archive_outbox WHERE fleet_id IN (?,?)", fleet, inactiveFleet);
        for (var archiveId : archiveIds) {
            jdbc.update("DELETE FROM alert_archive_batch WHERE id=?", archiveId);
        }
        jdbc.update("""
                DELETE FROM operation_certificate WHERE
                    (subject_type='DRIVER' AND subject_id IN (SELECT id FROM sys_user WHERE fleet_id IN (?,?)))
                    OR (subject_type='VEHICLE' AND subject_id IN (SELECT id FROM vehicle WHERE fleet_id IN (?,?)))
                """, fleet, inactiveFleet, fleet, inactiveFleet);
        jdbc.update("DELETE FROM vehicle_maintenance_plan WHERE vehicle_id IN (SELECT id FROM vehicle WHERE fleet_id IN (?,?))",
                fleet, inactiveFleet);
        jdbc.update("DELETE FROM sys_user WHERE fleet_id IN (?,?)", fleet, inactiveFleet);
        jdbc.update("DELETE FROM vehicle WHERE fleet_id IN (?,?)", fleet, inactiveFleet);
        jdbc.update("DELETE FROM fleet WHERE id IN (?,?)", fleet, inactiveFleet);
    }

    @Test
    void catalogRanksExactBeforeLiteralMatchesAndKeepsInactiveSameNameDrivers() throws Exception {
        user("x", "AA_%extra", fleet, true);
        long active = user("y", "aa_%", fleet, true);
        long inactive = user("z", "AA_%", inactiveFleet, false);
        user("w", "aa_OTHER", fleet, true);
        mvc.perform(read("/catalog").param("kind", "DRIVER").param("keyword", "aA_%").param("limit", "2"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.items.length()").value(2))
                .andExpect(jsonPath("$.data.items[0].id").value(active))
                .andExpect(jsonPath("$.data.items[1].id").value(inactive))
                .andExpect(jsonPath("$.data.items[1].enabled").value(false))
                .andExpect(jsonPath("$.data.hasMore").value(true));
        mvc.perform(read("/catalog").param("kind", "DRIVER").param("keyword", "AA_%")
                        .param("offset", "2").param("limit", "2"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.items.length()").value(1))
                .andExpect(jsonPath("$.data.items[0].name").value("AA_%extra"))
                .andExpect(jsonPath("$.data.hasMore").value(false));
        mvc.perform(read("/catalog").param("kind", "DRIVER").param("fleetName", "西区" + key))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.items[0].id").value(inactive))
                .andExpect(jsonPath("$.data.items[0].fleetName").value("西区" + key));
        mvc.perform(read("/catalog").param("kind", "FLEET").param("keyword", "西区" + key))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.items[0].id").value(inactiveFleet))
                .andExpect(jsonPath("$.data.items[0].enabled").value(false));

        long truck = vehicle("C", fleet, 0);
        jdbc.update("UPDATE sys_user SET vehicle_id=? WHERE id=?", truck, active);
        mvc.perform(read("/catalog").param("kind", "VEHICLE").param("keyword", key.toUpperCase() + "C"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.items[0].plateNo").value(key + "C"));
        mvc.perform(read("/catalog").param("kind", "DRIVER").param("keyword", "aa_%").param("limit", "2"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.items[0].plateNo").value(key + "C"));
    }

    @Test
    void certificateBoundaryAndFiltersUseBeijingDateAndCertificateLabels() throws Exception {
        long driver = user("a", "证照司机", fleet, false);
        long truck = vehicle("A", fleet, 0);
        certificate("DRIVER", driver, "DRIVER_LICENSE", today.minusDays(1));
        certificate("DRIVER", driver, "DRIVER_QUALIFICATION", today);
        certificate("VEHICLE", truck, "INSURANCE", today.plusDays(30));
        certificate("VEHICLE", truck, "VEHICLE_LICENSE", today.plusDays(31));
        mvc.perform(read("/certificates/expiring").param("fleetId", Long.toString(fleet)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.total").value(2))
                .andExpect(jsonPath("$.data.list[0].subjectType").value("DRIVER"))
                .andExpect(jsonPath("$.data.list[0].subjectName").value("证照司机"))
                .andExpect(jsonPath("$.data.list[0].expiresOn").value(today.toString()))
                .andExpect(jsonPath("$.data.list[0].status").value("EXPIRING"))
                .andExpect(jsonPath("$.data.list[1].certificateName").value("交强险"))
                .andExpect(jsonPath("$.data.list[1].plateNo").value(key + "A"));
        mvc.perform(read("/certificates/expiring").param("status", "EXPIRED").param("driverId", Long.toString(driver)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.list[0].certificateName").value("驾驶证"))
                .andExpect(jsonPath("$.data.list[0].status").value("EXPIRED"));
        mvc.perform(read("/certificates/expiring").param("status", "ALL").param("days", "0")
                        .param("driverId", Long.toString(driver)).param("vehicleId", Long.toString(truck))
                        .param("page", "2").param("pageSize", "1"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.total").value(2))
                .andExpect(jsonPath("$.data.list[0].expiresOn").value(today.toString()));
    }

    @Test
    void maintenanceIncludesVehiclesWithoutPlansAndUsesBothThresholds() throws Exception {
        long due = vehicle("A", fleet, 1000);
        long soon = vehicle("B", fleet, 1600);
        long ok = vehicle("C", fleet, 0);
        long none = vehicle("D", fleet, 0);
        plan(due, 10, null, today.minusDays(10), 1000);
        plan(soon, null, 1000, today.minusDays(90), 1000);
        plan(ok, 30, null, today, 0);
        mvc.perform(read("/maintenance").param("fleetId", Long.toString(fleet)).param("pageSize", "3"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.total").value(4))
                .andExpect(jsonPath("$.data.list[0].status").value("DUE"))
                .andExpect(jsonPath("$.data.list[0].nextDate").value(today.toString()))
                .andExpect(jsonPath("$.data.list[1].status").value("DUE_SOON"))
                .andExpect(jsonPath("$.data.list[1].remainingKm").value(400))
                .andExpect(jsonPath("$.data.list[2].status").value("OK"));
        mvc.perform(read("/maintenance").param("vehicleId", Long.toString(none)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.list[0].plateNo").value(key + "D"))
                .andExpect(jsonPath("$.data.list[0].status").value("NO_PLAN"));
    }

    @Test
    void vehicleArchiveScopeAppliesToFilesCoverageAndEventsWithinSharedFiles() throws Exception {
        long driver = user("a", "司机", fleet, true);
        long truck = vehicle("A", fleet, 0);
        long other = vehicle("B", fleet, 0);
        long first = truck + 1_000_000;
        var shared = archive();
        var otherOnly = archive();
        archiveEvent(first, truck, driver, shared);
        archiveEvent(first + 1, other, driver, otherOnly);
        archiveEvent(first + 2, truck, driver, null);
        archiveEvent(first + 3, other, driver, null);
        archiveEvent(first + 4, other, driver, shared);
        when(hdfs.readAlertBatch(shared, today)).thenReturn((archiveLine(first, truck, driver) + "\n"
                + archiveLine(first + 4, other, driver) + "\n").getBytes(StandardCharsets.UTF_8));

        mvc.perform(read("/violations").param("vehicleId", Long.toString(truck)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.filesRead").value(1))
                .andExpect(jsonPath("$.data.coverage.pendingEvents").value(1))
                .andExpect(jsonPath("$.data.records[0].vehicleId").value(truck));
        verify(hdfs, never()).readAlertBatch(eq(otherOnly), any());
    }

    private MockHttpServletRequestBuilder read(String path) {
        return get(ROOT + path).header("Authorization", KEY);
    }

    private long fleet(String suffix, String name, boolean enabled) {
        jdbc.update("INSERT INTO fleet(fleet_no,name,enabled) VALUES (?,?,?)", key + suffix, name, enabled);
        return jdbc.queryForObject("SELECT id FROM fleet WHERE fleet_no=?", Long.class, key + suffix);
    }

    private long user(String suffix, String name, long fleetId, boolean enabled) {
        jdbc.update("INSERT INTO sys_user(username,password,name,fleet_id,role,enabled) VALUES (?,'unused',?,?,'DRIVER',?)",
                key + suffix, name, fleetId, enabled);
        return jdbc.queryForObject("SELECT id FROM sys_user WHERE username=?", Long.class, key + suffix);
    }

    private long vehicle(String suffix, long fleetId, long gpsKm) {
        jdbc.update("INSERT INTO vehicle(plate_no,fleet_id,gps_total_km) VALUES (?,?,?)", key + suffix, fleetId, gpsKm);
        return jdbc.queryForObject("SELECT id FROM vehicle WHERE plate_no=?", Long.class, key + suffix);
    }

    private void certificate(String subject, long id, String type, LocalDate expiry) {
        jdbc.update("""
                INSERT INTO operation_certificate(subject_type,subject_id,certificate_type,expires_on,updated_at)
                VALUES (?,?,?,?,NOW())
                """, subject, id, type, expiry);
    }

    private void plan(long vehicle, Integer intervalDays, Integer intervalKm, LocalDate baseline, int baselineKm) {
        jdbc.update("""
                INSERT INTO vehicle_maintenance_plan(vehicle_id,interval_days,interval_km,baseline_on,baseline_km)
                VALUES (?,?,?,?,?)
                """, vehicle, intervalDays, intervalKm, baseline, baselineKm);
    }

    private String archive() {
        var id = UUID.randomUUID().toString();
        archiveIds.add(id);
        jdbc.update("INSERT INTO alert_archive_batch(id,partition_date,next_attempt_at,synced_at) VALUES (?,?,NOW(),NOW())", id, today);
        return id;
    }

    private void archiveEvent(long alertId, long vehicle, long driver, String batch) {
        jdbc.update("""
                INSERT INTO alert_archive_outbox(alert_id,revision,recognition_id,driver_id,vehicle_id,fleet_id,
                    captured_at,record_type,status,source,recorded_at,batch_id)
                VALUES (?,1,?,?,?,?,?,'SMS_ALERT','CONFIRMED','DIRECT_REVIEW',NOW(),?)
                """, alertId, alertId, driver, vehicle, fleet, today.atStartOfDay(), batch);
    }

    private String archiveLine(long alertId, long vehicle, long driver) throws Exception {
        return json.writeValueAsString(new ArchiveEvent(alertId, 1, alertId, driver, vehicle, fleet, null, today.atStartOfDay(),
                "SMS_ALERT", "c1", "CONFIRMED", ArchiveEvent.Source.DIRECT_REVIEW, today.atStartOfDay()));
    }
}
