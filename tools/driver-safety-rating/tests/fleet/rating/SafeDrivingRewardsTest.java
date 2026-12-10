package fleet.rating;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

public final class SafeDrivingRewardsTest {
    public static void main(String[] args) {
        expect("rest pauses and a violation resets",
                "2026-12-09", "2026-11-01T00:00", 2, 2,
                new String[]{"2026-12-02"},
                "2026-11-21T12:00/2026-11-26T00:00", "2026-11-28T12:00/2026-11-30T00:00",
                "2026-12-01T12:00/2026-12-05T00:00");
        expect("overlap, midnight, rest day violation, incomplete current day",
                "2026-12-09", "2026-12-01T11:00", 2, 0,
                new String[]{"2026-12-05"},
                "2026-12-01T07:00/2026-12-01T11:00", "2026-12-02T23:00/2026-12-03T00:00",
                "2026-12-02T12:00/2026-12-02T14:00", "2026-12-03T22:00/2026-12-04T00:05",
                "2026-12-06T20:00/2026-12-07T00:00", "2026-12-08T23:00/2026-12-09T04:00");
        expect("award exactly 30 completed days ago still counts",
                "2026-12-09", "2026-11-01T00:00", 2, 0, new String[]{},
                "2026-11-05T12:00/2026-11-10T00:00");
        expect("older award expires, previous safe days can complete a group",
                "2026-12-10", "2026-11-01T00:00", 2, 2, new String[]{},
                "2026-11-05T12:00/2026-11-13T00:00", "2026-12-05T12:00/2026-12-09T00:00");
        expect("six rewards in thirty days cap at ten and carry progress",
                "2026-12-09", "2026-11-01T00:00", 10, 2, new String[]{},
                "2026-11-07T12:00/2026-12-09T00:00");
        expect("no tasked day means no reward",
                "2026-12-09", "2026-11-01T00:00", 0, 0, new String[]{});
        check("score caps at 100", "100.0", SafeDrivingRewards.score(new BigDecimal("1"), 2).toString());
        check("reward offsets existing deduction before clamping", "1.0", SafeDrivingRewards.score(new BigDecimal("101"), 2).toString());
        check("legacy score still floors at zero", "0.0", SafeDrivingRewards.score(new BigDecimal("101"), 0).toString());
        check("keeps one-place half-up rounding", "89.9", SafeDrivingRewards.score(new BigDecimal("14.15"), 4).toString());
        System.out.println("10 safe-driving rating cases passed.");
    }

    private static void expect(String scenario, String cutoff, String registered,
                               int bonus, int progress, String[] violations, String... tasks) {
        List<SafeDrivingRewards.TaskInterval> intervals = new ArrayList<>();
        for (String task : tasks) {
            String[] bounds = task.split("/");
            intervals.add(new SafeDrivingRewards.TaskInterval(LocalDateTime.parse(bounds[0]), LocalDateTime.parse(bounds[1])));
        }
        Set<LocalDate> days = Arrays.stream(violations).map(LocalDate::parse).collect(Collectors.toSet());
        SafeDrivingRewards.Result result = SafeDrivingRewards.calculate(
                intervals, days, LocalDateTime.parse(registered), LocalDate.parse(cutoff));
        check(scenario + " bonus", bonus, result.bonus());
        check(scenario + " progress", progress, result.progress());
    }

    private static void check(String name, Object expected, Object actual) {
        if (!expected.equals(actual)) {
            throw new AssertionError(name + ": expected " + expected + ", got " + actual);
        }
    }
}
