package service.operations;

import common.response.PageResult;
import dto.operations.DifyAgent.*;
import lombok.RequiredArgsConstructor;
import mapper.DifyAgentMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

import static service.operations.OperationsAccess.admin;
import static service.operations.OperationsAccess.now;
import static service.operations.OperationsAccess.offset;

@Service
@RequiredArgsConstructor
public class DifyReadService {
    private final DifyAgentMapper mapper;

    public List<CatalogItem> lookup(CatalogKind kind, String keyword, String fleetName, int offset, int limit) {
        admin();
        return mapper.lookup(kind, stripFilter(keyword), stripFilter(fleetName), offset, limit);
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public PageResult<CertificateExpiry> expiringCertificates(int days, ExpiryStatus status,
            Long driverId, Long vehicleId, Long fleetId, int page, int size) {
        admin();
        var today = now().toLocalDate();
        var filter = new CertificateExpiryFilter(status, today, today.plusDays(days), driverId, vehicleId, fleetId);
        return PageResult.of(mapper.expiringCertificates(filter, offset(page, size), size),
                mapper.countExpiringCertificates(filter), page, size);
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public PageResult<MaintenanceRow> maintenance(Long vehicleId, Long fleetId, int page, int size) {
        admin();
        return PageResult.of(mapper.maintenance(vehicleId, fleetId, now().toLocalDate(), offset(page, size), size),
                mapper.countMaintenance(vehicleId, fleetId), page, size);
    }

    private static String stripFilter(String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }
}
