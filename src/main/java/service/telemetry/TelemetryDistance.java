package service.telemetry;

import common.util.GeoDistance;
import vo.telemetry.VehiclePosition;

final class TelemetryDistance {
    private static final long MAX_GAP_MS = 30_000;
    private static final double MAX_IMPLIED_SPEED_KMH = 200;
    private static final double UNKNOWN_SPEED_NOISE_KM = 0.03;
    private static final double STATIONARY_SPEED_KMH = 2;

    private TelemetryDistance() { }

    static double mileageKm(VehiclePosition from, VehiclePosition to) {
        double distance = legKm(from, to);
        if (distance <= 0) { return 0; }
        Double startSpeed = from.speedKmh();
        Double endSpeed = to.speedKmh();
        if (startSpeed == null && endSpeed == null && distance <= UNKNOWN_SPEED_NOISE_KM) { return 0; }
        if (startSpeed != null && endSpeed != null
                && startSpeed <= STATIONARY_SPEED_KMH && endSpeed <= STATIONARY_SPEED_KMH) {
            return 0;
        }
        return distance;
    }

    /** 返回负值表示轨迹中断，当前位置从新路段开始。 */
    static double legKm(VehiclePosition from, VehiclePosition to) {
        if (from == null) { return -1; }
        long millis = to.sampledAt() - from.sampledAt();
        if (millis <= 0 || millis > MAX_GAP_MS || !from.driverId().equals(to.driverId())
                || !from.coordinateSystem().equals(to.coordinateSystem())) {
            return -1;
        }
        double distance = GeoDistance.kilometers(from.latitude(), from.longitude(), to.latitude(), to.longitude());
        return distance * 3_600_000 / millis <= MAX_IMPLIED_SPEED_KMH ? distance : -1;
    }
}
