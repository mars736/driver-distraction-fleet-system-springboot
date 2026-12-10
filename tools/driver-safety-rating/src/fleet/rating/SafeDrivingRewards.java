package fleet.rating;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

final class SafeDrivingRewards {
    static final int DAYS_PER_REWARD = 5;
    static final int POINTS_PER_REWARD = 2;
    static final int MAX_BONUS = 10;

    private SafeDrivingRewards() { }

    static final class TaskInterval {
        final LocalDateTime start;
        final LocalDateTime end;

        TaskInterval(LocalDateTime start, LocalDateTime end) {
            this.start = start;
            this.end = end;
        }
    }

    static final class Result {
        private final int bonus;
        private final int progress;

        Result(int bonus, int progress) {
            this.bonus = bonus;
            this.progress = progress;
        }

        int bonus() { return bonus; }
        int progress() { return progress; }
    }

    static Result calculate(List<TaskInterval> tasks, Set<LocalDate> violations,
                            LocalDateTime registeredAt, LocalDate cutoffDate) {
        LocalDateTime midnight = cutoffDate.atStartOfDay();
        TreeSet<LocalDate> taskDays = new TreeSet<>();
        for (TaskInterval task : tasks) {
            LocalDateTime start = task.start.isBefore(registeredAt) ? registeredAt : task.start;
            LocalDateTime end = task.end.isAfter(midnight) ? midnight : task.end;
            if (!start.isBefore(end)) { continue; }
            for (LocalDate date = start.toLocalDate(); date.atStartOfDay().isBefore(end); date = date.plusDays(1)) {
                taskDays.add(date);
            }
        }

        LocalDate firstRewardDay = cutoffDate.minusDays(30);
        int progress = 0;
        int bonus = 0;
        for (LocalDate date : taskDays) {
            if (violations.contains(date)) {
                progress = 0;
            } else if (++progress == DAYS_PER_REWARD) {
                progress = 0;
                if (!date.isBefore(firstRewardDay)) { bonus += POINTS_PER_REWARD; }
            }
        }
        return new Result(Math.min(bonus, MAX_BONUS), progress);
    }

    static BigDecimal score(BigDecimal penalty, int bonus) {
        BigDecimal maximum = BigDecimal.valueOf(100);
        return maximum.subtract(penalty).add(BigDecimal.valueOf(bonus))
                .max(BigDecimal.ZERO).min(maximum).setScale(1, RoundingMode.HALF_UP);
    }
}
