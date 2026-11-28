package service.operations;

import common.constant.CommonConstant;
import common.exception.BusinessException;
import common.security.LoginUser;
import common.security.UserContext;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

final class OperationsAccess {
    static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    private OperationsAccess() { }

    static LoginUser admin() {
        var user = UserContext.get();
        check(CommonConstant.ROLE_PLATFORM_ADMIN.equals(user.role()), 403, "仅平台管理员可以操作");
        return user;
    }

    static LoginUser driver() {
        var user = UserContext.get();
        check(CommonConstant.ROLE_DRIVER.equals(user.role()), 403, "仅司机可以操作");
        return user;
    }

    static long driverScope(Long requested) {
        var user = UserContext.get();
        if (CommonConstant.ROLE_PLATFORM_ADMIN.equals(user.role())) {
            check(requested != null && requested > 0, 400, "请选择司机");
            return requested;
        }
        driver();
        check(requested == null || requested.equals(user.userId()), 404, "司机不存在");
        return user.userId();
    }

    static void check(boolean condition, int code, String message) {
        if (!condition) { throw new BusinessException(code, message); }
    }

    static LocalDateTime now() { return LocalDateTime.now(ZONE); }

    static void dateRange(LocalDate start, LocalDate end) {
        check(start != null && end != null && start.getYear() >= 1000 && end.getYear() <= 9998
                && start.isBefore(end) && !end.isAfter(start.plusDays(366)), 400, "日期范围应为 1 至 366 天");
    }

    static void window(LocalDateTime start, LocalDateTime end, int maxDays) {
        check(start != null && end != null && start.getYear() >= 1000 && end.getYear() <= 9998
                && start.isBefore(end) && !end.isAfter(start.plusDays(maxDays)), 400, "开始时间应早于结束时间，且范围有效");
    }

    static long offset(int page, int size) {
        check(page >= 1 && size >= 1 && size <= 100, 400, "页码从 1 开始，每页最多 100 条");
        return (page - 1L) * size;
    }

    static Set<Long> idScope(Long single, List<Long> multiple, int maximum) {
        check(single == null || multiple == null, 400, "同一筛选条件不能同时提供单个编号和编号列表");
        if (single != null) {
            check(single > 0, 400, "编号必须为正数");
            return Set.of(single);
        }
        if (multiple == null) { return Set.of(); }
        check(!multiple.isEmpty() && multiple.size() <= maximum, 400, "编号列表长度超出范围");
        var unique = new LinkedHashSet<Long>();
        for (Long id : multiple) {
            check(id != null && id > 0 && unique.add(id), 400, "编号必须为正数且不能重复");
        }
        return unique;
    }
}
