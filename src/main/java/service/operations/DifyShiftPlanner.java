package service.operations;

import dto.operations.DifyAgent.*;
import dto.operations.Workforce.Leave;
import dto.operations.Workforce.Shift;
import dto.operations.Workforce.ShiftType;
import lombok.RequiredArgsConstructor;
import mapper.DifyAgentMapper;
import mapper.WorkforceMapper;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static dto.operations.Workforce.ShiftType.*;
import static service.operations.OperationsAccess.*;

@Service
@RequiredArgsConstructor
public class DifyShiftPlanner {
    private final DifyAgentMapper agent;
    private final WorkforceMapper workforce;

    public SchedulePlan plan(ScheduleRequest request, LocalDateTime now) {
        var period = period(request.startDate(), request.endDate(), now);
        var drivers = agent.drivers(request.fleetId(), 0, 501);
        check(drivers.size() <= 500, 422, "该车队超过单次自动排班的 500 人上限");
        var demand = demand(request.earlyPerDay(), request.latePerDay());
        var plan = group(period, drivers, request.fleetId(), demand, now);
        return new SchedulePlan(request.fleetId(), plan.existingSlots(), plan.proposed(), plan.shortages());
    }

    public List<Long> crossFleetIds(CrossFleetScheduleRequest request) {
        boolean byQuota = request.fleetQuotas() != null;
        check(byQuota != (request.fleetIds() != null), 400, "请选择分车队配额或共享司机池其中一种排班方式");
        check(!byQuota || (request.earlyPerDay() == null && request.latePerDay() == null),
                400, "分车队配额方式请把班次人数写在各车队内");
        List<Long> fleetIds = byQuota ? request.fleetQuotas().stream().map(FleetQuota::fleetId).toList()
                : request.fleetIds();
        return idScope(null, fleetIds, 50).stream().sorted().toList();
    }

    public CrossFleetSchedulePlan planCrossFleet(CrossFleetScheduleRequest request, List<Long> fleetIds, LocalDateTime now) {
        var period = period(request.startDate(), request.endDate(), now);
        var driverIds = idScope(null, request.driverIds(), 500);
        var drivers = agent.driversInFleets(Set.copyOf(fleetIds), driverIds, 0, 501);
        check(drivers.size() <= 500, 422, "单次自动排班最多核对 500 名司机，请缩小司机范围");
        check(driverIds.isEmpty() || drivers.size() == driverIds.size(), 409, "有指定司机不在所选车队或账号已停用");

        if (request.fleetQuotas() == null) {
            var combined = group(period, drivers, null, demand(request.earlyPerDay(), request.latePerDay()), now);
            return new CrossFleetSchedulePlan(fleetIds, combined.existingSlots(), combined.proposed(), combined.shortages());
        }

        var groups = request.fleetQuotas().stream()
                .map(quota -> group(period, drivers.stream().filter(driver -> driver.fleetId() == quota.fleetId()).toList(),
                        quota.fleetId(), demand(quota.earlyPerDay(), quota.latePerDay()), now)).toList();
        var proposed = groups.stream().flatMap(group -> group.proposed().stream())
                .sorted(Comparator.comparing(ProposedShift::date).thenComparing(ProposedShift::type)
                        .thenComparing(ProposedShift::fleetId).thenComparingLong(ProposedShift::driverId)).toList();
        var shortages = groups.stream().flatMap(group -> group.shortages().stream())
                .sorted(Comparator.comparing(ShiftShortage::date).thenComparing(ShiftShortage::type)
                        .thenComparing(ShiftShortage::fleetId)).toList();
        return new CrossFleetSchedulePlan(fleetIds, groups.stream().mapToInt(GroupPlan::existingSlots).sum(),
                proposed, shortages);
    }

    private static Period period(LocalDate start, LocalDate end, LocalDateTime now) {
        dateRange(start, end);
        check(!start.isBefore(now.toLocalDate()), 400, "自动排班起始日期不能是历史日期");
        check(!end.isAfter(start.plusDays(14)), 400, "单次自动排班最多 14 天");
        return new Period(start, end);
    }

    private static Demand demand(Integer early, Integer late) {
        check(early != null && late != null && early + late > 0, 400, "请提供早晚班人数，且至少有一项大于零");
        return new Demand(early, late);
    }

    private GroupPlan group(Period period, List<DriverOption> drivers, Long quotaFleetId, Demand demand,
                            LocalDateTime now) {
        var calendars = drivers.stream().map(driver -> new Calendar(driver,
                workforce.shifts(driver.id(), period.start().minusDays(1), period.end().plusDays(1)),
                workforce.approved(driver.id(), period.start().atStartOfDay(), period.end().atStartOfDay())))
                .toList();
        var counts = new HashMap<Long, Integer>();
        for (var calendar : calendars) {
            int assigned = (int) calendar.shifts().stream().filter(shift -> shift.shiftType() != REST
                    && !shift.shiftDate().isBefore(period.start()) && shift.shiftDate().isBefore(period.end()))
                    .count();
            counts.put(calendar.driver().id(), assigned);
        }

        var proposed = new ArrayList<ProposedShift>();
        var shortages = new ArrayList<ShiftShortage>();
        int existingSlots = 0;
        for (var date = period.start(); date.isBefore(period.end()); date = date.plusDays(1)) {
            var early = new Slot(date, EARLY, date.atTime(8, 0), date.atTime(16, 0));
            var late = new Slot(date, LATE, date.atTime(16, 0), date.plusDays(1).atStartOfDay());
            var earlyEligible = eligible(calendars, early, now);
            var lateEligible = eligible(calendars, late, now);
            int earlyExisting = Math.min(demand.early(), existing(calendars, early));
            int lateExisting = Math.min(demand.late(), existing(calendars, late));
            existingSlots += earlyExisting + lateExisting;
            var used = new HashSet<Long>();
            fill(early, demand.early() - earlyExisting, earlyEligible, lateEligible.keySet(), quotaFleetId,
                    counts, used, proposed, shortages);
            fill(late, demand.late() - lateExisting, lateEligible, Set.of(), quotaFleetId,
                    counts, used, proposed, shortages);
        }
        return new GroupPlan(existingSlots, List.copyOf(proposed), List.copyOf(shortages));
    }

    private static int existing(List<Calendar> calendars, Slot slot) {
        return (int) calendars.stream().filter(calendar -> calendar.shifts().stream().anyMatch(shift ->
                shift.fleetId() == calendar.driver().fleetId() && shift.shiftDate().equals(slot.date())
                        && shift.shiftType() == slot.type())).count();
    }

    private static Map<Long, DriverOption> eligible(List<Calendar> calendars, Slot slot, LocalDateTime now) {
        var eligible = new HashMap<Long, DriverOption>();
        if (slot.start().isBefore(now)) { return eligible; }
        for (var calendar : calendars) {
            if (calendar.shifts().stream().anyMatch(shift -> slot.conflicts(shift))
                    || calendar.leaves().stream().anyMatch(leave -> slot.overlaps(leave.startsAt(), leave.endsAt()))) {
                continue;
            }
            eligible.put(calendar.driver().id(), calendar.driver());
        }
        return eligible;
    }

    private static void fill(Slot slot, int required, Map<Long, DriverOption> eligible, Set<Long> alternative,
                             Long quotaFleetId,
                             Map<Long, Integer> counts, Set<Long> used, List<ProposedShift> proposed,
                             List<ShiftShortage> shortages) {
        if (required == 0) { return; }
        // 先安排只能上这一班的人，再按本周期工作班数量少者优先。
        var selected = eligible.values().stream().filter(driver -> !used.contains(driver.id()))
                .sorted(Comparator.comparing((DriverOption driver) -> alternative.contains(driver.id()))
                        .thenComparingInt(driver -> counts.get(driver.id())).thenComparingLong(DriverOption::id))
                .limit(required).toList();
        for (var driver : selected) {
            proposed.add(new ProposedShift(driver.id(), driver.name(), slot.date(), slot.type(), slot.start(),
                    slot.end(), driver.fleetId()));
            used.add(driver.id());
            counts.merge(driver.id(), 1, Integer::sum);
        }
        if (selected.size() < required) {
            shortages.add(new ShiftShortage(slot.date(), slot.type(), required - selected.size(), quotaFleetId));
        }
    }

    private record Calendar(DriverOption driver, List<Shift> shifts, List<Leave> leaves) { }
    private record Period(LocalDate start, LocalDate end) { }
    private record Demand(int early, int late) { }
    private record GroupPlan(int existingSlots, List<ProposedShift> proposed, List<ShiftShortage> shortages) { }

    private record Slot(LocalDate date, ShiftType type, LocalDateTime start, LocalDateTime end) {
        boolean conflicts(Shift shift) {
            if (shift.shiftDate().equals(date)) { return true; }
            return shift.shiftType() != REST && overlaps(shift.startsAt(), shift.endsAt());
        }

        boolean overlaps(LocalDateTime otherStart, LocalDateTime otherEnd) {
            return otherStart.isBefore(end) && otherEnd.isAfter(start);
        }
    }
}
