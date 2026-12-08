package dto.telemetry;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;

public enum CoordinateSystem {
    WGS_84("WGS-84"),
    GCJ_02("GCJ-02");

    private final String code;

    CoordinateSystem(String code) { this.code = code; }

    @JsonValue
    public String code() { return code; }

    @JsonCreator
    public static CoordinateSystem parse(String code) {
        return switch (code) {
            case "WGS-84" -> WGS_84;
            case "GCJ-02" -> GCJ_02;
            default -> throw new IllegalArgumentException("定位坐标系无效");
        };
    }
}
