package service.rating;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

public final class DriverSafetyRating {
    private DriverSafetyRating() { }

    public static final String RULE_VERSION = "lifetime-decay-v1";
    public enum Status { PENDING, RUNNING, PUBLISHED, FAILED }
    public enum Level {
        S, A, B, C, D
    }

    public record Batch(String id, Status status, LocalDate weekKey, LocalDateTime dataAsOf,
                        LocalDateTime frozenAt, LocalDateTime publishedAt, String stage1ApplicationId,
                        String stage2ApplicationId, String errorMessage, Long targetDriverId, String hdfsPath) {
        public SafetyRatingBatchView view() {
            return new SafetyRatingBatchView(id, status, dataAsOf, publishedAt, stage1ApplicationId, stage2ApplicationId,
                    errorMessage, RULE_VERSION);
        }
    }

    public record SafetyRatingBatchView(String batchId, Status status, LocalDateTime dataAsOf, LocalDateTime publishedAt,
                            String stage1ApplicationId, String stage2ApplicationId, String errorMessage,
                            String ruleVersion) { }
    public record Roster(long driverId, LocalDateTime registeredAt, boolean hasDrivingHistory,
                         String fleetNo, String username, long inputVersion) { }
    public record ArchiveFile(String id, LocalDate partitionDate) { }

    public record SafetyRatingView(String batchId, BigDecimal score, Level level, LocalDateTime dataAsOf,
                       LocalDateTime publishedAt, boolean hasDrivingHistory, boolean updating) {
        public SafetyRatingView(String batchId, BigDecimal score, Level level, LocalDateTime dataAsOf,
                                LocalDateTime publishedAt, boolean hasDrivingHistory) {
            this(batchId, score, level, dataAsOf, publishedAt, hasDrivingHistory, false);
        }
    }

    public record RatingOwner(long driverId, String fleetNo, String username, long inputVersion) { }

    public record PublishedRating(long driverId, String fleetNo, String username, String batchId, BigDecimal score,
                                  Level level, LocalDateTime dataAsOf, LocalDateTime publishedAt,
                                  boolean hasDrivingHistory, long eventCount, long inputVersion,
                                  String ruleVersion, String historyPath) {
        public SafetyRatingView view(boolean updating) {
            return new SafetyRatingView(batchId, score, level, dataAsOf, publishedAt, hasDrivingHistory, updating);
        }
    }

}
