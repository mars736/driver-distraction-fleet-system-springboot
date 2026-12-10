package dto.operations;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonProperty;
import dto.operations.FleetCare.CertificateType;
import dto.operations.FleetCare.SubjectType;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

public final class DifyAgent {
    private DifyAgent() { }

    public enum Action { ORDER }
    public enum CatalogKind { FLEET, DRIVER, VEHICLE }
    public enum ExpiryStatus { EXPIRING, EXPIRED, ALL }
    public enum MaintenanceStatus { DUE, DUE_SOON, OK, NO_PLAN }

    public record FleetOption(long id, String fleetNo, String name) { }
    public record DriverOption(long id, long fleetId, String employeeNo, String name) { }
    public record DriverLabel(long id, String name) { }
    public record Catalog<T>(List<T> items, boolean hasMore) { }
    public record CatalogItem(long id, String name, String fleetName, String plateNo, boolean enabled) { }
    public record CertificateExpiryFilter(ExpiryStatus status, LocalDate today, LocalDate windowEnd,
                                          Long driverId, Long vehicleId, Long fleetId) { }
    public record CertificateExpiry(long id, SubjectType subjectType, String subjectName, String plateNo,
                                    String fleetName, @JsonIgnore CertificateType certificateType,
                                    LocalDate expiresOn, ExpiryStatus status) {
        @JsonProperty("certificateName")
        public String certificateName() { return certificateType.label(); }
    }
    public record MaintenanceRow(long vehicleId, String plateNo, String fleetName, MaintenanceStatus status,
                                 LocalDate nextDate, BigDecimal remainingKm) { }

    public static final String DRAFT_ID_PATTERN = "[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}";

    public record ConfirmRequest(@NotBlank @Pattern(regexp = DRAFT_ID_PATTERN) String draftId) { }
    public record Preview<T>(String draftId, LocalDateTime expiresAt, T preview) { }
    public record Confirmation(String draftId, Action action, Object result) { }
    public record DraftRow(String id, long actorId, Action action, String payload, LocalDateTime expiresAt, String result) { }
    public record ArchiveFile(String id, LocalDate partitionDate, LocalDateTime syncedAt) { }
    public record ArchiveCoverage(LocalDateTime latestBatchSyncedAt, long pendingEvents, boolean backfillComplete) { }
    public record Bucket(String label, long count) { }
    public record DriverCount(long driverId, String driverName, long count) { }
    public record FleetViolationCount(Long fleetId, String fleetName, long count, List<Bucket> byMonth) { }
    public record ViolationRow(long alertId, long driverId, String driverName, Long fleetId, long vehicleId,
                               LocalDateTime capturedAt, String behaviorCode, String recordType) { }
    public record ViolationSummary(LocalDate startDate, LocalDate endDate, LocalDateTime queryTime,
                                   ArchiveCoverage coverage, int filesRead, long total,
                                   List<Bucket> byMonth, List<Bucket> byBehavior, List<DriverCount> topDrivers,
                                   int page, int pageSize, List<ViolationRow> records,
                                   List<FleetViolationCount> byFleet) { }
}
