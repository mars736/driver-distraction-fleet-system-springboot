package service.alert.archive;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.Base64;
import java.util.Locale;

public record AlertBundlePath(String root, Long fleetId, Long driverId, String fleetNo, String username,
                              LocalDate date, long alertId) {
    public AlertBundlePath {
        if (root == null || !root.matches("(?:/[A-Za-z0-9_-]+)+") || date == null || alertId <= 0) {
            throw new IllegalArgumentException("无效的告警归档路径");
        }
    }

    public String directory() {
        return bundleDirectory(component(fleetNo, "fleet-unknown"), component(username, "driver-unknown"));
    }

    String legacyDirectory() {
        return bundleDirectory(numericOwner("fleet", fleetId), numericOwner("driver", driverId));
    }

    private String bundleDirectory(String fleet, String driver) {
        return root + "/" + fleet + "/" + driver + "/" + date + "/"
                + String.format(Locale.ROOT, "alert-%08d", alertId);
    }

    public String revision(long revision) {
        if (revision < 0) { throw new IllegalArgumentException("无效的告警版本"); }
        return String.format(Locale.ROOT, "revision-%06d.json", revision);
    }

    public static String frameFile(int offset) {
        return switch (offset) {
            case -1 -> "01-before.jpg";
            case 0 -> "02-trigger.jpg";
            case 1 -> "03-after.jpg";
            default -> throw new IllegalArgumentException("无效的关键帧位置");
        };
    }

    private static String numericOwner(String type, Long id) {
        return type + "-" + (id == null || id <= 0 ? "unknown" : String.format(Locale.ROOT, "%06d", id));
    }

    private static String component(String value, String missing) {
        if (value == null || value.isBlank()) { return missing; }
        if (value.equals(missing) || value.startsWith("~") || value.equals(".") || value.equals("..")
                || value.indexOf('/') >= 0 || value.indexOf(':') >= 0 || value.indexOf('\\') >= 0
                || value.chars().anyMatch(Character::isISOControl)) {
            return "~" + Base64.getUrlEncoder().withoutPadding().encodeToString(value.getBytes(StandardCharsets.UTF_8));
        }
        return value;
    }
}
