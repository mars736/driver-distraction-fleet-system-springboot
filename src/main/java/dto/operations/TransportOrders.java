package dto.operations;

import com.fasterxml.jackson.annotation.JsonUnwrapped;
import dto.operations.Workforce.Task;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import service.rating.DriverSafetyRating.Level;
import service.rating.DriverSafetyRating.SafetyRatingView;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

public final class TransportOrders {
    private TransportOrders() { }

    public enum Requirement { NORMAL, HIGH }
    public enum Status { WAITING_DISPATCH, ASSIGNED, IN_TRANSIT, COMPLETED, CANCELED }
    public enum ConflictReason {
        ORDER_VERSION_CONFLICT, ORDER_NOT_DISPATCHABLE, ORDER_REQUEST_KEY_REUSED,
        RATING_UNAVAILABLE, RATING_BELOW_REQUIREMENT, DRIVER_NOT_ELIGIBLE
    }

    public record Draft(@NotNull @Positive Long fleetId, @NotBlank @Size(max = 40) String taskType,
                        @NotBlank @Size(max = 500) String description,
                        @NotBlank @Size(max = 255) String originAddress,
                        @NotBlank @Size(max = 255) String destinationAddress,
                        @NotNull LocalDateTime startsAt, @NotNull LocalDateTime endsAt, Requirement requirement,
                        @Size(max = 50) List<@NotNull @Positive Long> dispatchFleetIds, Boolean allDispatchFleets) {
        public Draft(Long fleetId, String taskType, String description, String originAddress,
                     String destinationAddress, LocalDateTime startsAt, LocalDateTime endsAt, Requirement requirement) {
            this(fleetId, taskType, description, originAddress, destinationAddress, startsAt, endsAt, requirement, null, null);
        }

        public Draft(Long fleetId, String taskType, String description, String originAddress, String destinationAddress,
                     LocalDateTime startsAt, LocalDateTime endsAt, Requirement requirement, List<Long> dispatchFleetIds) {
            this(fleetId, taskType, description, originAddress, destinationAddress, startsAt, endsAt, requirement,
                    dispatchFleetIds, null);
        }
    }

    public record Edit(@NotNull @Positive Long fleetId, @NotBlank @Size(max = 40) String taskType,
                       @NotBlank @Size(max = 500) String description,
                       @NotBlank @Size(max = 255) String originAddress,
                       @NotBlank @Size(max = 255) String destinationAddress,
                       @NotNull LocalDateTime startsAt, @NotNull LocalDateTime endsAt, Requirement requirement,
                       @NotNull @Positive Long expectedVersion,
                       @Size(max = 50) List<@NotNull @Positive Long> dispatchFleetIds) {
        public Draft draft() {
            return new Draft(fleetId, taskType, description, originAddress, destinationAddress, startsAt, endsAt,
                    requirement, dispatchFleetIds);
        }
    }

    public record TransportOrderAssignment(@NotNull @Positive Long driverId, @NotNull @Positive Long vehicleId,
                         @NotNull @Positive Long expectedVersion) { }
    public record Cancel(@NotNull @Positive Long expectedVersion) { }

    public record OrderRow(long id, String orderNo, long fleetId, String taskType, String description,
                           String originAddress, String destinationAddress, LocalDateTime startsAt,
                           LocalDateTime endsAt, Requirement requirement, long version, Long taskId,
                           Long driverId, Long vehicleId, Status status, LocalDateTime createdAt,
                           LocalDateTime updatedAt) { }

    public record TransportOrderDetail(long id, String orderNo, long fleetId, String taskType, String description,
                         String originAddress, String destinationAddress, LocalDateTime startsAt,
                         LocalDateTime endsAt, Requirement requirement, long version, Long taskId,
                         Long driverId, Long vehicleId, Status status, LocalDateTime createdAt,
                         LocalDateTime updatedAt, List<AssignmentHistory> assignments, List<Long> dispatchFleetIds) {
        public TransportOrderDetail(OrderRow row, List<AssignmentHistory> assignments, List<Long> dispatchFleetIds) {
            this(row.id(), row.orderNo(), row.fleetId(), row.taskType(), row.description(), row.originAddress(),
                    row.destinationAddress(), row.startsAt(), row.endsAt(), row.requirement(), row.version(),
                    row.taskId(), row.driverId(), row.vehicleId(), row.status(), row.createdAt(), row.updatedAt(),
                    assignments, dispatchFleetIds);
        }
    }

    public record AssignmentHistory(@JsonUnwrapped Task task, SafetyRatingView safetyRating) { }

    public record CandidateFilter(LocalDateTime startsAt, LocalDateTime endsAt, Requirement requirement,
                                  List<Long> fleetIds, boolean allDispatchFleets, Long driverId, boolean rankByRating) { }

    public record DispatchRatingRow(long taskId, String batchId, BigDecimal score, Level level,
                                    LocalDateTime dataAsOf, LocalDateTime publishedAt, boolean hasDrivingHistory) {
        public SafetyRatingView rating() {
            return new SafetyRatingView(batchId, score, level, dataAsOf, publishedAt, hasDrivingHistory);
        }
    }

    public record CandidateRow(long driverId, String driverName, Long vehicleId, String plateNo,
                               ConflictReason unavailableReason, String batchId, BigDecimal score, Level level,
                               LocalDateTime dataAsOf, LocalDateTime publishedAt, Boolean hasDrivingHistory,
                               long fleetId, String fleetName) {
        public SafetyRatingView rating() {
            return batchId == null ? null : new SafetyRatingView(batchId, score, level, dataAsOf, publishedAt,
                    Boolean.TRUE.equals(hasDrivingHistory));
        }
    }

    public record TransportOrderCandidate(long driverId, String driverName, Long vehicleId, String plateNo,
                            SafetyRatingView safetyRating, boolean eligible, ConflictReason unavailableReason,
                            long fleetId, String fleetName) {
        public TransportOrderCandidate(CandidateRow row) {
            this(row.driverId(), row.driverName(), row.vehicleId(), row.plateNo(), row.rating(),
                    row.unavailableReason() == null, row.unavailableReason(), row.fleetId(), row.fleetName());
        }
    }

    public record DispatchReceipt(long orderId, long taskId, Status status, long version) { }
    public record Replay(long taskId, long driverId, long vehicleId, long expectedVersion) { }
    public record TaskLink(long orderId, List<Long> dispatchFleetIds, String originAddress, String destinationAddress,
                           Requirement requirement, String requestKey, long expectedVersion) { }
}
