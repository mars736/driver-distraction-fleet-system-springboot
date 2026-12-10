package service.rating;

import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Base64;
import java.util.Locale;

final class RatingPaths {
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HHmmss-SSS", Locale.ROOT);

    private RatingPaths() { }

    static String component(String value) {
        if (value == null || value.isBlank()) { throw new IllegalArgumentException("缺少评级归档身份"); }
        if (value.matches("[A-Za-z0-9_-]+")) { return value; }
        return "~" + Base64.getUrlEncoder().withoutPadding().encodeToString(value.getBytes(StandardCharsets.UTF_8));
    }

    static String batch(LocalDateTime at, DriverSafetyRating.Roster driver) {
        String kind = driver == null ? "full" : "driver-" + component(driver.fleetNo()) + "-" + component(driver.username());
        return "batches/" + at.toLocalDate() + "/" + kind + "-" + TIME.format(at);
    }
}
