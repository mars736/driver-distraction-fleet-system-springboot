package service.vehicle;

import common.constant.CommonConstant;
import common.exception.BusinessException;
import common.response.PageResult;
import common.security.UserContext;
import entity.Fleet;
import entity.Vehicle;
import lombok.RequiredArgsConstructor;
import service.audit.OperationAction;
import service.audit.OperationLogService;
import lombok.extern.slf4j.Slf4j;
import mapper.FleetMapper;
import mapper.OperationsRecordMapper;
import mapper.VehicleMapper;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import service.camera.CameraCaptureCoordinator.VehicleChanged;
import service.camera.CameraDriverBinding;

import java.util.List;
import java.util.Objects;

/**
 * 车辆档案业务。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class VehicleService {

    private final VehicleMapper vehicleMapper;
    private final FleetMapper fleetMapper;
    private final OperationLogService audit;
    private final ApplicationEventPublisher events;
    private final CameraDriverBinding cameraBindings;
    private final OperationsRecordMapper records;

    public PageResult<Vehicle> list(Long fleetId, Integer page, Integer pageSize) {
        int currentPage = (page == null || page < 1) ? 1 : page;
        int size = (pageSize == null || pageSize < 1) ? 10 : Math.min(pageSize, 100);
        int offset = (currentPage - 1) * size;

        List<Vehicle> list = vehicleMapper.list(fleetId, offset, size);
        long total = vehicleMapper.count(fleetId);
        return PageResult.of(list, total, currentPage, size);
    }

    public Vehicle getById(Long id) {
        Vehicle vehicle = vehicleMapper.selectById(id);
        if (vehicle == null) {
            throw new BusinessException(404, "车辆不存在");
        }
        return vehicle;
    }

    public CameraDriverBinding.Binding currentDriver(long id) {
        getById(id);
        return cameraBindings.current(id);
    }

    public Vehicle getReadableById(long id) {
        var actor = UserContext.get();
        if (CommonConstant.ROLE_PLATFORM_ADMIN.equals(actor.role())) { return getById(id); }
        if (!CommonConstant.ROLE_DRIVER.equals(actor.role()) || actor.userId() == null) {
            throw new BusinessException(403, "无权限查询车辆");
        }
        // 一条查询同时验证当前绑定和查详情，换绑后无需重新登录。
        Vehicle vehicle = vehicleMapper.selectBoundToDriver(id, actor.userId());
        if (vehicle == null) { throw new BusinessException(404, "车辆不存在"); }
        return vehicle;
    }

    @Transactional
    public Vehicle create(Vehicle vehicle) {
        requireEnabledFleet(vehicle.getFleetId());
        if (vehicleMapper.countByPlateNo(vehicle.getPlateNo(), null) > 0) {
            throw new BusinessException("车牌号已存在");
        }
        validateMonitor(vehicle.getMonitorEnabled());
        if (vehicle.getMonitorEnabled() == null) {
            vehicle.setMonitorEnabled(1);
        }
        vehicleMapper.insert(vehicle);
        audit.success(OperationAction.VEHICLE_CREATE, vehicle.getId(), vehicle.getFleetId());
        log.info("新增车辆 id={}, plateNo={}", vehicle.getId(), vehicle.getPlateNo());
        return vehicle;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Vehicle update(Vehicle vehicle, Long expectedFleetId) {
        // 派发、定位和绑车同样先锁车队，再锁车辆。
        Fleet destination = fleetMapper.lockById(vehicle.getFleetId());
        Vehicle existing = records.lockVehicle(vehicle.getId());
        if (existing == null) { throw new BusinessException(404, "车辆不存在"); }
        if (expectedFleetId != null && !Objects.equals(existing.getFleetId(), expectedFleetId)) {
            throw new BusinessException(409, "车辆所属车队已变更，请刷新后重试");
        }
        boolean transfer = !Objects.equals(existing.getFleetId(), vehicle.getFleetId());
        if (transfer) {
            checkTransfer(existing, destination);
        }
        if (vehicleMapper.countByPlateNo(vehicle.getPlateNo(), vehicle.getId()) > 0) {
            throw new BusinessException("车牌号已存在");
        }
        validateMonitor(vehicle.getMonitorEnabled());
        vehicleMapper.update(vehicle);
        audit.success(OperationAction.VEHICLE_UPDATE, vehicle.getId(), vehicle.getFleetId(),
                transfer ? "TRANSFER_FROM_" + existing.getFleetId() : null);
        events.publishEvent(new VehicleChanged(vehicle.getId(), false));
        return getById(vehicle.getId());
    }

    private void checkTransfer(Vehicle existing, Fleet destination) {
        if (destination == null || !Boolean.TRUE.equals(destination.getEnabled())) {
            throw new BusinessException(409, destination == null ? "目标车队不存在，请重新选择" : "目标车队已停用，请选择启用的车队");
        }
        if (vehicleMapper.hasBoundDriver(existing.getId())) {
            throw new BusinessException(409, "车辆仍绑定司机，请先解绑再转队");
        }
        if (vehicleMapper.hasActiveTransportTask(existing.getId())) {
            throw new BusinessException(409, "车辆有待出发或执行中的运输任务，请先完成或取消任务");
        }
    }

    @Transactional
    public void updateMonitorEnabled(Long id, Integer monitorEnabled) {
        if (monitorEnabled == null) { throw new BusinessException("监控开关不能为空"); }
        validateMonitor(monitorEnabled);
        Vehicle vehicle = getById(id);
        vehicleMapper.updateMonitorEnabled(id, monitorEnabled);
        audit.success(OperationAction.VEHICLE_MONITOR, id, vehicle.getFleetId(),
                Integer.valueOf(1).equals(monitorEnabled) ? "ENABLED" : "DISABLED");
        events.publishEvent(new VehicleChanged(id, monitorEnabled == 0));
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void delete(Long id) {
        Vehicle vehicle = records.lockVehicle(id);
        if (vehicle == null) { throw new BusinessException(404, "车辆不存在"); }
        var references = vehicleMapper.archiveReferences(id);
        if (!references.isEmpty()) {
            throw new BusinessException(409, "车辆仍关联" + String.join("、", references) + "，无法删除");
        }
        try {
            vehicleMapper.deleteById(id);
        } catch (DataIntegrityViolationException conflict) {
            throw new BusinessException(409, "车辆仍有关联数据，请刷新后检查司机绑定、摄像头及运输和车辆运维记录");
        }
        events.publishEvent(new VehicleChanged(id, true));
        audit.success(OperationAction.VEHICLE_DELETE, id, vehicle.getFleetId());
        log.info("删除车辆 id={}", id);
    }

    private Fleet requireFleet(Long fleetId) {
        if (fleetId == null) {
            throw new BusinessException("所属车队不能为空");
        }
        Fleet fleet = fleetMapper.lockById(fleetId);
        if (fleet == null) {
            throw new BusinessException("所属车队不存在");
        }
        return fleet;
    }

    private void requireEnabledFleet(Long fleetId) {
        Fleet fleet = requireFleet(fleetId);
        if (!Boolean.TRUE.equals(fleet.getEnabled())) {
            throw new BusinessException("所属车队已停用");
        }
    }

    private void validateMonitor(Integer monitorEnabled) {
        if (monitorEnabled != null && monitorEnabled != 0 && monitorEnabled != 1) {
            throw new BusinessException("监控开关只能是 0 或 1");
        }
    }
}
