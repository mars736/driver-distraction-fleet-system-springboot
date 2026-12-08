package service.operations;

import common.constant.CommonConstant;
import common.response.PageResult;
import dto.operations.FleetCare.*;
import lombok.RequiredArgsConstructor;
import mapper.FleetMapper;
import mapper.OperationsRecordMapper;
import mapper.OperationsReminderMapper;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import service.alert.live.OperationsReminderEvent;

import java.time.LocalDateTime;
import java.util.Objects;

import static service.operations.FleetCareService.driverScopeOrAdmin;
import static service.operations.OperationsAccess.now;
import static service.operations.OperationsAccess.offset;

@Service
@RequiredArgsConstructor
public class OperationsReminderService {
    private static final int CERTIFICATE_DAYS = 30;

    private final OperationsReminderMapper mapper;
    private final OperationsRecordMapper records;
    private final FleetMapper fleets;
    private final ApplicationEventPublisher events;
    private final TransactionTemplate transactions;

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public PageResult<Reminder> reminders(SourceType sourceType, Long fleetId, int page, int size) {
        var driverId = driverScopeOrAdmin();
        var today = now().toLocalDate();
        var until = today.plusDays(CERTIFICATE_DAYS);
        long offset = offset(page, size);
        return PageResult.of(mapper.reminders(sourceType, fleetId, driverId, today, until, offset, size),
                mapper.count(sourceType, fleetId, driverId, today, until), page, size);
    }

    @Scheduled(cron = "${operations.reminders.cron:0 * * * * *}", zone = "Asia/Shanghai")
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public void scan() {
        var at = now();
        var today = at.toLocalDate();
        for (var entry : mapper.candidates(today, today.plusDays(CERTIFICATE_DAYS))) {
            transactions.executeWithoutResult(status -> publish(entry, at));
        }
    }

    private void publish(ReminderCandidate entry, LocalDateTime at) {
        if (!lockCurrentRecipient(entry) || !mapper.isStillDue(entry, at.toLocalDate())) { return; }
        boolean maintenance = entry.sourceType() == SourceType.MAINTENANCE;
        String title = maintenance ? "车辆保养到期" : entry.certificateType().label() + "即将到期";
        if (!maintenance && entry.dueDate().equals(at.toLocalDate())) {
            title = entry.certificateType().label() + "今日到期";
        }
        if (mapper.claim(entry, title, at) == 1) {
            boolean vehicle = entry.vehicleId() != null;
            String stage = maintenance || entry.dueDate().equals(at.toLocalDate()) ? "DUE" : "DUE_SOON";
            events.publishEvent(new OperationsReminderEvent(records.generatedId(), entry.sourceType().name(),
                    entry.sourceId(), entry.fleetId(), vehicle ? "VEHICLE" : "DRIVER",
                    vehicle ? entry.vehicleId() : entry.driverId(), stage));
        }
    }

    private boolean lockCurrentRecipient(ReminderCandidate entry) {
        // 与派发和定位使用相同的车队、司机、车辆加锁顺序。每条提醒单独提交。
        if (entry.fleetId() != null && fleets.lockById(entry.fleetId()) == null) { return false; }
        var driver = records.lockUser(entry.driverId());
        if (driver == null || !CommonConstant.ROLE_DRIVER.equals(driver.getRole())
                || !Boolean.TRUE.equals(driver.getEnabled()) || !Objects.equals(driver.getFleetId(), entry.fleetId())) {
            return false;
        }
        if (entry.vehicleId() == null) { return true; }
        if (!Objects.equals(driver.getVehicleId(), entry.vehicleId())) { return false; }
        var vehicle = records.lockVehicle(entry.vehicleId());
        return vehicle != null && Objects.equals(vehicle.getFleetId(), entry.fleetId());
    }

}
