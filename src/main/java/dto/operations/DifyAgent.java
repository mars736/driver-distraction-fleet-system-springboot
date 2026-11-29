package dto.operations;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

public final class DifyAgent {
    private DifyAgent() { }

    public enum Action { ORDER }

    public record FleetOption(long id, String fleetNo, String name) { }
    public record DriverOption(long id, long fleetId, String employeeNo, String name) { }
    public record DriverLabel(long id, String name) { }
    public record Catalog<T>(List<T> items, boolean hasMore) { }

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
