package mapper;

import dto.operations.DifyAgent.*;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;

@Mapper
public interface DifyAgentMapper {
    List<FleetOption> fleets(@Param("offset") int offset, @Param("limit") int limit);
    List<DriverOption> drivers(@Param("fleetId") Long fleetId, @Param("offset") int offset, @Param("limit") int limit);
    List<CatalogItem> lookup(@Param("kind") CatalogKind kind, @Param("keyword") String keyword,
                             @Param("fleetName") String fleetName, @Param("offset") int offset, @Param("limit") int limit);
    List<CertificateExpiry> expiringCertificates(@Param("filter") CertificateExpiryFilter filter,
                                                 @Param("offset") long offset, @Param("limit") int limit);
    long countExpiringCertificates(@Param("filter") CertificateExpiryFilter filter);
    List<MaintenanceRow> maintenance(@Param("vehicleId") Long vehicleId, @Param("fleetId") Long fleetId,
                                     @Param("today") LocalDate today, @Param("offset") long offset, @Param("limit") int limit);
    long countMaintenance(@Param("vehicleId") Long vehicleId, @Param("fleetId") Long fleetId);
    List<FleetOption> fleetNames(@Param("ids") Set<Long> ids);
    List<DriverLabel> driverLabels(@Param("ids") Set<Long> ids);
    int saveDraft(DraftRow draft);
    DraftRow findDraft(@Param("id") String id, @Param("actorId") long actorId);
    DraftRow lockDraft(@Param("id") String id, @Param("actorId") long actorId);
    int completeDraft(@Param("id") String id, @Param("result") String result);
    void purgeOldDrafts(@Param("before") LocalDateTime before);

    List<ArchiveFile> archiveFiles(@Param("start") LocalDateTime start, @Param("end") LocalDateTime end,
                                  @Param("fleetIds") Set<Long> fleetIds, @Param("driverIds") Set<Long> driverIds,
                                  @Param("vehicleId") Long vehicleId, @Param("limit") int limit);
    ArchiveCoverage archiveCoverage(@Param("start") LocalDateTime start, @Param("end") LocalDateTime end,
                                    @Param("fleetIds") Set<Long> fleetIds, @Param("driverIds") Set<Long> driverIds,
                                    @Param("vehicleId") Long vehicleId);
}
