package service.fleet;

import common.exception.BusinessException;

import java.util.List;

public class FleetInUseException extends BusinessException {
    public FleetInUseException(int vehicleCount, long driverCount, long orderCount, List<String> references) {
        super(409, "车队仍关联 %d 辆车辆和 %d 名司机%s%s，无法删除".formatted(vehicleCount, driverCount,
                orderCount == 0 ? "" : "及 %d 笔运输订单".formatted(orderCount),
                references.isEmpty() ? "" : "，并有关联的" + String.join("、", references)));
    }
}
