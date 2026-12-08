package service.operations;

import common.constant.CommonConstant;
import common.exception.BusinessException;
import common.response.PageResult;
import common.security.UserContext;
import dto.operations.FleetCare.*;
import entity.User;
import entity.Vehicle;
import lombok.RequiredArgsConstructor;
import mapper.FleetCareMapper;
import mapper.OperationsRecordMapper;
import mapper.UserMapper;
import mapper.VehicleMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.MultiValueMap;
import org.springframework.web.multipart.MultipartFile;
import service.audit.OperationAction;
import service.audit.OperationLogService;

import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

import static service.operations.OperationsAccess.*;

@Service
@RequiredArgsConstructor
public class FleetCareService {
    private static final int MAX_IMAGE_BYTES = 5 * 1024 * 1024;
    private static final long MAX_IMAGE_PIXELS = 32_000_000;

    private final FleetCareMapper mapper;
    private final OperationsRecordMapper records;
    private final VehicleMapper vehicles;
    private final UserMapper users;
    private final OperationLogService audit;

    public Mileage mileage(long vehicleId) {
        admin();
        var result = mapper.mileage(vehicleId);
        check(result != null, 404, "车辆不存在");
        return result;
    }

    public List<Plan> plans(Long vehicleId) {
        return mapper.plans(vehicleId, driverScopeOrAdmin(), now().toLocalDate());
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Plan savePlan(long vehicleId, PlanRequest input) {
        admin();
        check(input.intervalDays() != null || input.intervalKm() != null, 400, "请至少设置一项保养间隔");
        var vehicle = records.lockVehicle(vehicleId);
        check(vehicle != null, 404, "车辆不存在");
        var today = now().toLocalDate();
        var previous = plan(vehicleId, today);
        var baselineOn = previous == null ? today : previous.baselineOn();
        check(input.intervalDays() == null || baselineOn.plusDays(input.intervalDays()).getYear() <= 9999,
                400, "保养天数超出日期范围");
        mapper.savePlan(vehicleId, input, today, mapper.mileage(vehicleId).gpsTotalKm());
        audit.success(previous == null ? OperationAction.MAINTENANCE_CREATE : OperationAction.MAINTENANCE_UPDATE,
                vehicleId, vehicle.getFleetId());
        return plan(vehicleId, today);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Plan completePlan(long vehicleId, CompletePlan input) {
        var vehicle = lockBoundVehicle(driver().userId(), vehicleId);
        var today = now().toLocalDate();
        var previous = plan(vehicleId, today);
        check(previous != null, 404, "保养计划不存在");
        check(previous.intervalDays() == null || today.plusDays(previous.intervalDays()).getYear() <= 9999,
                409, "保养间隔超出日期范围，请联系管理员调整");
        check(mapper.completePlan(vehicleId, input.cycle(), today, mapper.mileage(vehicleId).gpsTotalKm()) == 1,
                409, "保养周期已更新，请刷新");
        audit.success(OperationAction.MAINTENANCE_COMPLETE, vehicleId, vehicle.getFleetId());
        return plan(vehicleId, today);
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public PageResult<Repair> repairs(Long vehicleId, RepairStatus status, int page, int size) {
        var driverId = driverScopeOrAdmin();
        long offset = offset(page, size);
        return PageResult.of(mapper.repairs(vehicleId, driverId, status, offset, size),
                mapper.countRepairs(vehicleId, driverId, status), page, size);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Repair reportRepair(RepairRequest input) {
        long driverId = driver().userId();
        var vehicle = lockBoundVehicle(driverId, input.vehicleId());
        mapper.createRepair(vehicle.getId(), driverId, input.description().strip(), now());
        long id = records.generatedId();
        audit.success(OperationAction.REPAIR_CREATE, id, vehicle.getFleetId());
        return mapper.repair(id);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Repair startRepair(long id) {
        admin();
        return changeStatus(id, null, RepairStatus.REPORTED, RepairStatus.IN_REPAIR);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Repair completeRepair(long id) {
        return changeStatus(id, driver().userId(), RepairStatus.IN_REPAIR, RepairStatus.COMPLETED);
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public List<Certificate> certificates(SubjectType type, Long subjectId) {
        var driverId = driverScopeOrAdmin();
        var today = now().toLocalDate();
        if (type != null || subjectId != null || driverId == null) {
            check(type != null && subjectId != null && subjectId > 0, 400, "请选择证照归属和编号");
            requireSubject(type, subjectId, driverId, false);
            return mapper.certificates(type, subjectId).stream().map(row -> certificate(row, today)).toList();
        }
        var owner = currentDriver(driverId, false);
        var rows = new ArrayList<>(mapper.certificates(SubjectType.DRIVER, driverId));
        var vehicleId = owner.getVehicleId();
        if (vehicleId != null && vehicles.selectBoundToDriver(vehicleId, driverId) != null) {
            rows.addAll(mapper.certificates(SubjectType.VEHICLE, vehicleId));
        }
        return rows.stream().map(row -> certificate(row, today)).toList();
    }

    @Transactional(isolation = Isolation.READ_COMMITTED, rollbackFor = IOException.class)
    public Certificate replaceImages(SubjectType type, long subjectId, CertificateType certificateType,
                                     LocalDate expiresOn, MultiValueMap<String, MultipartFile> uploads) throws IOException {
        var driverId = driverScopeOrAdmin();
        check(type == certificateType.subject(), 400, "证照类型与归属不符");
        checkDate(expiresOn);
        var fleetId = requireSubject(type, subjectId, driverId, true);
        check(!uploads.isEmpty() && uploads.size() <= 10 && uploads.entrySet().stream()
                        .allMatch(entry -> entry.getKey().matches("image(?:[1-9]|10)") && entry.getValue().size() == 1),
                400, "请上传 1 至 10 张证照图片，且每个图片字段只能出现一次");
        var images = new ArrayList<CertificateImage>(uploads.size());
        for (String part : uploads.keySet().stream().sorted(Comparator.comparingInt(key -> Integer.parseInt(key.substring(5)))).toList()) {
            images.add(readImage(uploads.getFirst(part)));
        }
        var at = now();
        mapper.saveCertificate(type, subjectId, certificateType, expiresOn, at);
        var row = mapper.certificateByType(type, subjectId, certificateType);
        mapper.deleteImages(row.id());
        for (var image : images) { mapper.insertImage(row.id(), image); }
        audit.success(OperationAction.CERTIFICATE_SAVE, row.id(), fleetId, certificateType.name());
        return certificate(row, at.toLocalDate());
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Certificate changeExpiry(long id, ExpiryRequest input) {
        admin();
        checkDate(input.expiresOn());
        var row = mapper.certificate(id);
        check(row != null, 404, "证照不存在");
        var fleetId = requireSubject(row.subjectType(), row.subjectId(), null, true);
        var at = now();
        mapper.changeExpiry(id, input.expiresOn(), at);
        audit.success(OperationAction.CERTIFICATE_SAVE, id, fleetId, row.certificateType().name());
        return certificate(mapper.certificate(id), at.toLocalDate());
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public CertificateImage image(long imageId) {
        var driverId = driverScopeOrAdmin();
        var row = mapper.certificateForImage(imageId);
        check(row != null, 404, "证照图片不存在");
        requireSubject(row.subjectType(), row.subjectId(), driverId, false);
        return mapper.image(imageId);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Fuel createFuel(FuelRequest input) {
        long driverId = driver().userId();
        checkDate(input.fueledAt().toLocalDate());
        var vehicle = lockBoundVehicle(driverId, input.vehicleId());
        mapper.createFuel(vehicle.getId(), driverId, input, input.coordinateSystem().code());
        long id = records.generatedId();
        audit.success(OperationAction.FUEL_SAVE, id, vehicle.getFleetId());
        return mapper.fuel(id);
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public PageResult<Fuel> fuelRecords(Long vehicleId, Long driverId, LocalDate start, LocalDate end, int page, int size) {
        var owner = driverScopeOrAdmin();
        if (owner != null) {
            check(driverId == null || owner.equals(driverId), 404, "司机不存在");
            driverId = owner;
        }
        if (start != null) { checkDate(start); }
        if (end != null) { checkDate(end); }
        check(start == null || end == null || !start.isAfter(end), 400, "开始日期应早于或等于结束日期");
        var until = end == null ? null : end.plusDays(1);
        long offset = offset(page, size);
        return PageResult.of(mapper.fuelRecords(vehicleId, driverId, start, until, offset, size),
                mapper.countFuel(vehicleId, driverId, start, until), page, size);
    }

    static Long driverScopeOrAdmin() {
        return CommonConstant.ROLE_PLATFORM_ADMIN.equals(UserContext.get().role()) ? null : driver().userId();
    }

    private Plan plan(long vehicleId, LocalDate today) {
        var plans = mapper.plans(vehicleId, null, today);
        return plans.isEmpty() ? null : plans.getFirst();
    }

    private Repair changeStatus(long id, Long owner, RepairStatus from, RepairStatus to) {
        var row = mapper.repair(id);
        check(row != null && (owner == null || owner == row.driverId()), 404, "报修记录不存在");
        check(mapper.changeRepairStatus(id, from, to, now()) == 1, 409, "报修状态已变更或当前状态无法进行此操作");
        var vehicle = vehicles.selectById(row.vehicleId());
        audit.success(OperationAction.REPAIR_TRANSITION, id, vehicle == null ? null : vehicle.getFleetId(), to.name());
        return mapper.repair(id);
    }

    private Vehicle lockBoundVehicle(long driverId, Long expectedVehicleId) {
        var owner = currentDriver(driverId, true);
        var boundId = owner.getVehicleId();
        check(boundId != null && (expectedVehicleId == null || expectedVehicleId.equals(boundId)),
                404, "当前司机未绑定此车辆");
        var vehicle = records.lockVehicle(boundId);
        check(vehicle != null && Objects.equals(owner.getFleetId(), vehicle.getFleetId()), 404, "当前司机未绑定此车辆");
        return vehicle;
    }

    private User currentDriver(long driverId, boolean lock) {
        var owner = lock ? records.lockUser(driverId) : users.selectById(driverId);
        check(owner != null && CommonConstant.ROLE_DRIVER.equals(owner.getRole()) && Boolean.TRUE.equals(owner.getEnabled()),
                404, "司机不存在");
        return owner;
    }

    private Long requireSubject(SubjectType type, long id, Long driverId, boolean lock) {
        if (type == SubjectType.VEHICLE) {
            Vehicle vehicle;
            if (driverId == null) {
                vehicle = lock ? records.lockVehicle(id) : vehicles.selectById(id);
            } else {
                vehicle = lock ? lockBoundVehicle(driverId, id) : vehicles.selectBoundToDriver(id, driverId);
            }
            check(vehicle != null, 404, "车辆不存在");
            return vehicle.getFleetId();
        }
        check(driverId == null || driverId == id, 404, "司机不存在");
        var owner = lock ? records.lockUser(id) : users.selectById(id);
        check(owner != null && CommonConstant.ROLE_DRIVER.equals(owner.getRole()), 404, "司机不存在");
        return owner.getFleetId();
    }

    private Certificate certificate(CertificateRow row, LocalDate today) {
        return new Certificate(row.id(), row.subjectType(), row.subjectId(), row.certificateType(),
                row.expiresOn(), row.expiresOn().isBefore(today), mapper.imageRefs(row.id()));
    }

    private static void checkDate(LocalDate date) {
        check(date != null && date.getYear() >= 1000 && date.getYear() <= 9998, 400, "日期无效");
    }

    private static CertificateImage readImage(MultipartFile file) throws IOException {
        check(!file.isEmpty(), 400, "图片不能为空");
        check(file.getSize() <= MAX_IMAGE_BYTES, 413, "每张证照图片最多 5 MiB");
        byte[] bytes;
        try (var stream = file.getInputStream()) {
            bytes = stream.readNBytes(MAX_IMAGE_BYTES + 1);
        }
        check(bytes.length <= MAX_IMAGE_BYTES, 413, "每张证照图片最多 5 MiB");
        try (var stream = new MemoryCacheImageInputStream(new ByteArrayInputStream(bytes))) {
            var readers = ImageIO.getImageReaders(stream);
            check(readers.hasNext(), 400, "仅接受有效的 JPEG 或 PNG 图片");
            var reader = readers.next();
            try {
                String format = reader.getFormatName();
                check("JPEG".equalsIgnoreCase(format) || "PNG".equalsIgnoreCase(format), 400, "仅接受 JPEG 或 PNG 图片");
                reader.setInput(stream, true, true);
                int width = reader.getWidth(0);
                int height = reader.getHeight(0);
                check(width > 0 && height > 0 && (long) width * height <= MAX_IMAGE_PIXELS,
                        400, "证照图片尺寸无效或超过 3200 万像素");
                reader.addIIOReadWarningListener((source, warning) -> {
                    throw new BusinessException(400, "图片内容不完整或无效");
                });
                reader.read(0).flush();
                return new CertificateImage("PNG".equalsIgnoreCase(format) ? "image/png" : "image/jpeg", bytes);
            } finally {
                reader.dispose();
            }
        } catch (IOException invalidImage) {
            throw new BusinessException(400, "图片内容不完整或无效");
        }
    }
}
