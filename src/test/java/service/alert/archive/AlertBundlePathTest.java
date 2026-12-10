package service.alert.archive;

import org.junit.jupiter.api.Test;

import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AlertBundlePathTest {
    @Test
    void usesIncidentDateAndKeepsVersionAndFrameNamesStable() {
        var day = LocalDate.of(2026, 12, 1);
        var path = new AlertBundlePath("/fleet-safety/fleets", 12L, 387L, "F001", "F001D002", day, 8241);
        assertThat(path.directory()).isEqualTo("/fleet-safety/fleets/F001/F001D002/2026-12-01/alert-00008241");
        assertThat(path.legacyDirectory()).isEqualTo("/fleet-safety/fleets/fleet-000012/driver-000387/2026-12-01/alert-00008241");
        assertThat(path.revision(0)).isEqualTo("revision-000000.json");
        assertThat(path.revision(2)).isEqualTo("revision-000002.json");
        assertThat(AlertBundlePath.frameFile(-1)).isEqualTo("01-before.jpg");
        assertThat(AlertBundlePath.frameFile(0)).isEqualTo("02-trigger.jpg");
        assertThat(AlertBundlePath.frameFile(1)).isEqualTo("03-after.jpg");
        assertThat(new AlertBundlePath("/fleet-safety/fleets", null, null, null, null, day, 1).directory())
                .contains("/fleet-unknown/driver-unknown/");
        var unsafe = new AlertBundlePath("/fleet-safety/fleets", 1L, 2L, "F001", "../F002", day, 1);
        assertThat(unsafe.directory().split("/")).containsExactly("", "fleet-safety", "fleets", "F001",
                "~Li4vRjAwMg", "2026-12-01", "alert-00000001");
        assertThatThrownBy(() -> new AlertBundlePath("/fleet-safety/../fleets", 1L, 2L, "F001", "F001D002", day, 1))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
