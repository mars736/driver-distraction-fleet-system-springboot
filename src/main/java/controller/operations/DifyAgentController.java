package controller.operations;

import common.config.DifyAgentSecurityConfig;
import common.exception.BusinessException;
import common.response.PageResult;
import common.response.Result;
import dto.operations.DifyAgent.*;
import dto.operations.TransportOrders.Draft;
import dto.operations.TransportOrders.TransportOrderCandidate;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import mapper.DifyAgentMapper;
import org.springframework.dao.DataAccessException;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import service.operations.DifyDraftService;
import service.operations.DifyReadService;
import service.operations.DifyViolationService;
import service.operations.TransportOrderConflict;
import service.operations.TransportOrderService;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static dto.operations.DifyAgent.DRAFT_ID_PATTERN;

@RestController
@RequestMapping(DifyAgentSecurityConfig.PATH)
@RequiredArgsConstructor
public class DifyAgentController {
    private final DifyAgentMapper mapper;
    private final DifyDraftService drafts;
    private final DifyReadService reads;
    private final DifyViolationService violations;
    private final TransportOrderService orders;

    @GetMapping("/fleets")
    public Result<Catalog<FleetOption>> fleets(@RequestParam(defaultValue = "0") @Min(0) int offset,
            @RequestParam(defaultValue = "50") @Min(1) @Max(100) int limit) {
        return Result.success(catalog(mapper.fleets(offset, limit + 1), limit));
    }

    @GetMapping("/drivers")
    public Result<Catalog<DriverOption>> drivers(@RequestParam(required = false) @Positive Long fleetId,
            @RequestParam(defaultValue = "0") @Min(0) int offset,
            @RequestParam(defaultValue = "50") @Min(1) @Max(100) int limit) {
        return Result.success(catalog(mapper.drivers(fleetId, offset, limit + 1), limit));
    }

    @GetMapping("/catalog")
    public Result<Catalog<CatalogItem>> catalog(@RequestParam CatalogKind kind,
            @RequestParam(required = false) @Size(max = 100) String keyword,
            @RequestParam(required = false) @Size(max = 100) String fleetName,
            @RequestParam(defaultValue = "0") @Min(0) int offset,
            @RequestParam(defaultValue = "50") @Min(1) @Max(100) int limit) {
        return Result.success(catalog(reads.lookup(kind, keyword, fleetName, offset, limit + 1), limit));
    }

    @GetMapping("/certificates/expiring")
    public Result<PageResult<CertificateExpiry>> expiringCertificates(
            @RequestParam(defaultValue = "30") @Min(0) @Max(366) int days,
            @RequestParam(defaultValue = "EXPIRING") ExpiryStatus status,
            @RequestParam(required = false) @Positive Long driverId,
            @RequestParam(required = false) @Positive Long vehicleId,
            @RequestParam(required = false) @Positive Long fleetId,
            @RequestParam(defaultValue = "1") @Min(1) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int pageSize) {
        return Result.success(reads.expiringCertificates(days, status, driverId, vehicleId, fleetId, page, pageSize));
    }

    @GetMapping("/maintenance")
    public Result<PageResult<MaintenanceRow>> maintenance(@RequestParam(required = false) @Positive Long vehicleId,
            @RequestParam(required = false) @Positive Long fleetId,
            @RequestParam(defaultValue = "1") @Min(1) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int pageSize) {
        return Result.success(reads.maintenance(vehicleId, fleetId, page, pageSize));
    }

    @PostMapping("/orders/preview")
    public Result<Preview<Draft>> order(@Valid @RequestBody Draft request) {
        return Result.success(drafts.previewOrder(request));
    }

    @GetMapping("/orders/drafts/{draftId}/candidates")
    public Result<PageResult<TransportOrderCandidate>> orderDraftCandidates(
            @PathVariable @Pattern(regexp = DRAFT_ID_PATTERN) String draftId,
            @RequestParam(required = false) @Positive Long driverId,
            @RequestParam(defaultValue = "1") @Min(1) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int pageSize) {
        return Result.success(drafts.orderCandidates(draftId, driverId, page, pageSize));
    }

    @GetMapping("/orders/{id}/candidates")
    public Result<PageResult<TransportOrderCandidate>> orderCandidates(@PathVariable @Positive long id,
            @RequestParam(defaultValue = "1") @Min(1) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int pageSize) {
        return Result.success(orders.candidates(id, page, pageSize));
    }

    @PostMapping("/confirm")
    public Result<Confirmation> confirm(@Valid @RequestBody ConfirmRequest request) {
        return Result.success(drafts.confirm(request.draftId()));
    }

    @GetMapping("/violations")
    public Result<ViolationSummary> violations(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate startDate,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate endDate,
            @RequestParam(required = false) @Positive Long fleetId,
            @RequestParam(required = false) @Size(min = 1, max = 50) List<Long> fleetIds,
            @RequestParam(required = false) @Positive Long driverId,
            @RequestParam(required = false) @Size(min = 1, max = 500) List<Long> driverIds,
            @RequestParam(required = false) @Positive Long vehicleId,
            @RequestParam(defaultValue = "10") @Min(1) @Max(50) int top,
            @RequestParam(defaultValue = "1") @Min(1) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int pageSize) {
        return Result.success(violations.summary(startDate, endDate, fleetId, fleetIds, driverId, driverIds, vehicleId, top, page, pageSize));
    }

    @ExceptionHandler(TransportOrderConflict.class)
    ResponseEntity<Result<Map<String, String>>> orderConflict(TransportOrderConflict exception) {
        return ResponseEntity.status(409).body(new Result<>(409, exception.getMessage(),
                Map.of("reason", exception.reason().name())));
    }

    @ExceptionHandler(BusinessException.class)
    ResponseEntity<Result<Void>> business(BusinessException exception) {
        return ResponseEntity.status(exception.getCode()).body(Result.error(exception.getCode(), exception.getMessage()));
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    ResponseEntity<Result<Map<String, String>>> invalidBody(MethodArgumentNotValidException exception) {
        var field = exception.getBindingResult().getFieldError();
        var data = Map.of("field", field == null ? "" : field.getField());
        return ResponseEntity.badRequest().body(new Result<>(400, "请求字段缺失或不符合约束", data));
    }

    @ExceptionHandler({HandlerMethodValidationException.class, MethodArgumentTypeMismatchException.class,
            HttpMessageNotReadableException.class})
    ResponseEntity<Result<Void>> invalidInput() {
        return ResponseEntity.badRequest().body(Result.error(400, "请求参数格式或取值无效"));
    }

    @ExceptionHandler(DataAccessException.class)
    ResponseEntity<Result<Void>> databaseUnavailable() {
        return ResponseEntity.status(503).body(Result.error(503, "Agent 数据库操作失败，请检查部署与迁移"));
    }

    private static <T> Catalog<T> catalog(List<T> rows, int limit) {
        return new Catalog<>(rows.subList(0, Math.min(limit, rows.size())), rows.size() > limit);
    }
}
