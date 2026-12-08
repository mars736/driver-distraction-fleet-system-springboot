package controller.operations;

import common.response.PageResult;
import common.response.Result;
import dto.operations.FleetCare.*;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartHttpServletRequest;
import service.operations.FleetCareService;
import service.operations.OperationsReminderService;

import java.io.IOException;
import java.time.LocalDate;
import java.util.List;

@RestController
@RequestMapping("/api/operations/fleet-care")
@RequiredArgsConstructor
public class FleetCareController {
    private final FleetCareService service;
    private final OperationsReminderService reminders;

    @GetMapping("/vehicles/{vehicleId}/mileage")
    public Result<Mileage> mileage(@PathVariable long vehicleId) {
        return Result.success(service.mileage(vehicleId));
    }

    @GetMapping("/plans")
    public Result<List<Plan>> plans(@RequestParam(required = false) Long vehicleId) {
        return Result.success(service.plans(vehicleId));
    }

    @PutMapping("/plans/{vehicleId}")
    public Result<Plan> savePlan(@PathVariable long vehicleId, @Valid @RequestBody PlanRequest input) {
        return Result.success(service.savePlan(vehicleId, input));
    }

    @PostMapping("/plans/{vehicleId}/complete")
    public Result<Plan> completePlan(@PathVariable long vehicleId, @Valid @RequestBody CompletePlan input) {
        return Result.success(service.completePlan(vehicleId, input));
    }

    @GetMapping("/repairs")
    public Result<PageResult<Repair>> repairs(@RequestParam(required = false) Long vehicleId,
                                             @RequestParam(required = false) RepairStatus status,
                                             @RequestParam(defaultValue = "1") int page,
                                             @RequestParam(defaultValue = "20") int pageSize) {
        return Result.success(service.repairs(vehicleId, status, page, pageSize));
    }

    @PostMapping("/repairs")
    public Result<Repair> createRepair(@Valid @RequestBody RepairRequest input) {
        return Result.success(service.reportRepair(input));
    }

    @PostMapping("/repairs/{id}/start")
    public Result<Repair> startRepair(@PathVariable long id) {
        return Result.success(service.startRepair(id));
    }

    @PostMapping("/repairs/{id}/complete")
    public Result<Repair> completeRepair(@PathVariable long id) {
        return Result.success(service.completeRepair(id));
    }

    @GetMapping("/certificates")
    public Result<List<Certificate>> certificates(@RequestParam(required = false) SubjectType subjectType,
                                                   @RequestParam(required = false) Long subjectId) {
        return Result.success(service.certificates(subjectType, subjectId));
    }

    @PostMapping(path = "/certificates/{subjectType}/{subjectId}/{certificateType}/images",
            consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public Result<Certificate> replaceImages(@PathVariable SubjectType subjectType, @PathVariable long subjectId,
                                             @PathVariable CertificateType certificateType,
                                             @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate expiresOn,
                                             MultipartHttpServletRequest request) throws IOException {
        return Result.success(service.replaceImages(subjectType, subjectId, certificateType, expiresOn,
                request.getMultiFileMap()));
    }

    @PatchMapping("/certificates/{id}/expiry")
    public Result<Certificate> changeExpiry(@PathVariable long id, @Valid @RequestBody ExpiryRequest input) {
        return Result.success(service.changeExpiry(id, input));
    }

    @GetMapping("/certificate-images/{id}")
    public ResponseEntity<byte[]> image(@PathVariable long id) {
        var image = service.image(id);
        return ResponseEntity.ok().contentType(MediaType.parseMediaType(image.contentType()))
                .cacheControl(CacheControl.noStore()).header("X-Content-Type-Options", "nosniff")
                .body(image.imageBytes());
    }

    @GetMapping("/fuel-records")
    public Result<PageResult<Fuel>> fuelRecords(@RequestParam(required = false) Long vehicleId,
                                               @RequestParam(required = false) Long driverId,
                                               @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate start,
                                               @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate end,
                                               @RequestParam(defaultValue = "1") int page,
                                               @RequestParam(defaultValue = "20") int pageSize) {
        return Result.success(service.fuelRecords(vehicleId, driverId, start, end, page, pageSize));
    }

    @PostMapping("/fuel-records")
    public Result<Fuel> createFuel(@Valid @RequestBody FuelRequest input) {
        return Result.success(service.createFuel(input));
    }

    @GetMapping("/reminders")
    public Result<PageResult<Reminder>> reminders(@RequestParam(required = false) SourceType sourceType,
                                                  @RequestParam(required = false) Long fleetId,
                                                  @RequestParam(defaultValue = "1") int page,
                                                  @RequestParam(defaultValue = "20") int pageSize) {
        return Result.success(reminders.reminders(sourceType, fleetId, page, pageSize));
    }
}
