package dto.operations;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.annotation.OptBoolean;
import dto.telemetry.CoordinateSystem;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

public final class FleetCare {
    private FleetCare() { }

    public enum RepairStatus { REPORTED, IN_REPAIR, COMPLETED }
    public enum SubjectType { VEHICLE, DRIVER }
    public enum SourceType { MAINTENANCE, CERTIFICATE }

    public enum CertificateType {
        DRIVER_LICENSE(SubjectType.DRIVER, "驾驶证"),
        DRIVER_QUALIFICATION(SubjectType.DRIVER, "从业资格证"),
        VEHICLE_LICENSE(SubjectType.VEHICLE, "行驶证"),
        INSURANCE(SubjectType.VEHICLE, "交强险"),
        OPERATING_PERMIT(SubjectType.VEHICLE, "道路运输证");

        private final SubjectType subject;
        private final String label;

        CertificateType(SubjectType subject, String label) {
            this.subject = subject;
            this.label = label;
        }

        public SubjectType subject() { return subject; }
        public String label() { return label; }
    }

    public record PlanRequest(@Positive Integer intervalDays,
                              @Positive @Digits(integer = 12, fraction = 6) BigDecimal intervalKm) { }
    public record CompletePlan(@NotNull @Positive Integer cycle) { }
    public record Plan(long vehicleId, String plateNo, Integer intervalDays, BigDecimal intervalKm, int cycle,
                       LocalDate baselineOn, LocalDate nextDate, BigDecimal gpsTotalKm, BigDecimal cycleDistanceKm,
                       boolean due) { }
    public record Mileage(long vehicleId, BigDecimal gpsTotalKm) { }

    public record RepairRequest(@NotBlank @Size(max = 500) String description, @Positive Long vehicleId) { }
    public record Repair(long id, long vehicleId, String plateNo, long driverId, String driverName, String description,
                         RepairStatus status, LocalDateTime createdAt, LocalDateTime updatedAt) { }

    public record ExpiryRequest(@NotNull LocalDate expiresOn) { }
    public record CertificateRow(long id, SubjectType subjectType, long subjectId, CertificateType certificateType,
                                 LocalDate expiresOn) { }
    public record ImageRef(long id) { }
    public record Certificate(long id, SubjectType subjectType, long subjectId, CertificateType certificateType,
                              LocalDate expiresOn, boolean expired, List<ImageRef> images) { }
    public record CertificateImage(String contentType, byte[] imageBytes) { }

    public record FuelRequest(@NotNull @JsonFormat(lenient = OptBoolean.FALSE) LocalDateTime fueledAt,
                              @NotNull @DecimalMin("-90") @DecimalMax("90") BigDecimal latitude,
                              @NotNull @DecimalMin("-180") @DecimalMax("180") BigDecimal longitude,
                              @NotNull CoordinateSystem coordinateSystem,
                              @NotNull @Positive @Digits(integer = 12, fraction = 6) BigDecimal amount,
                              @Positive Long vehicleId) { }
    public record Fuel(long id, long driverId, String driverName, long vehicleId, String plateNo, LocalDateTime fueledAt,
                       BigDecimal amount, BigDecimal latitude, BigDecimal longitude, String coordinateSystem) { }

    public record Reminder(long id, SourceType sourceType, long sourceId, Long vehicleId, long driverId,
                           String driverName, String plateNo, String title, LocalDate dueDate,
                           LocalDateTime createdAt) { }
    public record ReminderCandidate(SourceType sourceType, long sourceId, String cycleKey, Long fleetId,
                                    Long vehicleId, long driverId, CertificateType certificateType, LocalDate dueDate) { }
}
