package controller.vehicle;

import common.exception.BusinessException;
import common.response.PageResult;
import common.response.Result;
import entity.Vehicle;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import service.vehicle.VehicleService;
import service.camera.CameraDriverBinding;

/**
 * 车辆档案 REST 接口。
 */
@RestController
@RequestMapping("/api/vehicles")
@RequiredArgsConstructor
public class VehicleController {

    private final VehicleService vehicleService;

    @GetMapping
    public Result<PageResult<Vehicle>> list(@RequestParam(required = false) Long fleetId,
                                            @RequestParam(defaultValue = "1") Integer page,
                                            @RequestParam(defaultValue = "10") Integer pageSize) {
        return Result.success(vehicleService.list(fleetId, page, pageSize));
    }

    @GetMapping("/{id}")
    public ResponseEntity<Result<Vehicle>> get(@PathVariable long id) {
        try {
            return ResponseEntity.ok(Result.success(vehicleService.getReadableById(id)));
        } catch (BusinessException exception) {
            return ResponseEntity.status(exception.getCode())
                    .body(Result.error(exception.getCode(), exception.getMessage()));
        }
    }

    @GetMapping("/{id}/current-driver")
    public Result<CameraDriverBinding.Binding> currentDriver(@PathVariable long id) {
        return Result.success(vehicleService.currentDriver(id));
    }

    @PostMapping
    public Result<Vehicle> create(@Valid @RequestBody Vehicle vehicle) {
        return Result.success(vehicleService.create(vehicle));
    }

    @PutMapping("/{id}")
    public ResponseEntity<Result<Vehicle>> update(@PathVariable Long id, @Valid @RequestBody Vehicle vehicle,
                                                   @RequestParam(required = false) Long expectedFleetId) {
        vehicle.setId(id);
        try {
            return ResponseEntity.ok(Result.success(vehicleService.update(vehicle, expectedFleetId)));
        } catch (BusinessException exception) {
            if (exception.getCode() != 404 && exception.getCode() != 409) { throw exception; }
            return ResponseEntity.status(exception.getCode())
                    .body(Result.error(exception.getCode(), exception.getMessage()));
        }
    }

    @PatchMapping("/{id}/monitor-enabled")
    public Result<Void> updateMonitorEnabled(@PathVariable Long id, @RequestParam Integer monitorEnabled) {
        vehicleService.updateMonitorEnabled(id, monitorEnabled);
        return Result.success();
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Result<Void>> delete(@PathVariable Long id) {
        try {
            vehicleService.delete(id);
            return ResponseEntity.ok(Result.success());
        } catch (BusinessException exception) {
            return ResponseEntity.status(exception.getCode())
                    .body(Result.error(exception.getCode(), exception.getMessage()));
        }
    }
}
