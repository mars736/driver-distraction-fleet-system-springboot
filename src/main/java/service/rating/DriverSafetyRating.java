package service.rating;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

public final class DriverSafetyRating {
    private DriverSafetyRating() { }

    public static final String LEGACY_RULE_VERSION = "lifetime-decay-v1";
    public static final String RULE_VERSION = "lifetime-decay-v2";
    public enum Status { PENDING, RUNNING, PUBLISHED, FAILED }
    public enum Level {
        S, A, B, C, D
    }

    public record Batch(String id, Status status, LocalDate weekKey, LocalDateTime dataAsOf,
                        LocalDateTime frozenAt, LocalDateTime publishedAt, String stage1ApplicationId,
                        String stage2ApplicationId, String errorMessage, Long targetDriverId, String hdfsPath,
                        LocalDate dayKey, String ruleVersion) {
        public SafetyRatingBatchView view() {
            return new SafetyRatingBatchView(id, status, dataAsOf, publishedAt, stage1ApplicationId, stage2ApplicationId,
                    errorMessage, ruleVersion);
        }
    }

    public record SafetyRatingBatchView(String batchId, Status status, LocalDateTime dataAsOf, LocalDateTime publishedAt,
                            String stage1ApplicationId, String stage2ApplicationId, String errorMessage,
                            String ruleVersion) { }
    public record Roster(long driverId, LocalDateTime registeredAt, boolean hasDrivingHistory,
                         String fleetNo, String username, long inputVersion) { }
    public record ArchiveFile(String id, LocalDate partitionDate) { }
    public record TaskInterval(long taskId, long driverId, LocalDateTime actualDepartedAt,
                               LocalDateTime actualEndExclusiveAt) { }

    public record SafetyRatingView(String batchId, BigDecimal score, Level level, LocalDateTime dataAsOf,
                       LocalDateTime publishedAt, boolean hasDrivingHistory, boolean updating) {
        public SafetyRatingView(String batchId, BigDecimal score, Level level, LocalDateTime dataAsOf,
                                LocalDateTime publishedAt, boolean hasDrivingHistory) {
            this(batchId, score, level, dataAsOf, publishedAt, hasDrivingHistory, false);
        }
    }

    public record MySafetyRatingView(BigDecimal score, Level level, LocalDateTime dataAsOf, LocalDateTime publishedAt,
                                     boolean updating, Integer safeDrivingBonus, Integer safeDrivingProgress) { }

    public record RatingOwner(long driverId, String fleetNo, String username, long inputVersion) { }

    public record PublishedRating(long driverId, String fleetNo, String username, String batchId, BigDecimal score,
                                  Level level, LocalDateTime dataAsOf, LocalDateTime publishedAt,
                                  boolean hasDrivingHistory, long eventCount, long inputVersion,
                                  String ruleVersion, String historyPath, Integer safeDrivingBonus, Integer safeDrivingProgress) {
        public SafetyRatingView view(boolean updating) {
            return new SafetyRatingView(batchId, score, level, dataAsOf, publishedAt, hasDrivingHistory, updating);
        }

        public MySafetyRatingView myView(boolean updating) {
            boolean hasReward = RULE_VERSION.equals(ruleVersion);
            return new MySafetyRatingView(score, level, dataAsOf, publishedAt, updating,
                    hasReward ? safeDrivingBonus : null, hasReward ? safeDrivingProgress : null);
        }
    }
}
