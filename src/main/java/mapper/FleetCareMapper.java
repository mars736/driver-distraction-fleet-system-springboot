package mapper;

import dto.operations.FleetCare.*;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

@Mapper
public interface FleetCareMapper {
    Mileage mileage(long vehicleId);
    List<Plan> plans(@Param("vehicleId") Long vehicleId, @Param("driverId") Long driverId,
                     @Param("today") LocalDate today);
    void savePlan(@Param("vehicleId") long vehicleId, @Param("input") PlanRequest input,
                  @Param("today") LocalDate today, @Param("baselineKm") BigDecimal baselineKm);
    int completePlan(@Param("vehicleId") long vehicleId, @Param("cycle") int cycle,
                     @Param("today") LocalDate today, @Param("baselineKm") BigDecimal baselineKm);

    void createRepair(@Param("vehicleId") long vehicleId, @Param("driverId") long driverId,
                      @Param("description") String description, @Param("at") LocalDateTime at);
    Repair repair(long id);
    int changeRepairStatus(@Param("id") long id, @Param("from") RepairStatus from, @Param("to") RepairStatus to,
                           @Param("at") LocalDateTime at);
    long countRepairs(@Param("vehicleId") Long vehicleId, @Param("driverId") Long driverId,
                      @Param("status") RepairStatus status);
    List<Repair> repairs(@Param("vehicleId") Long vehicleId, @Param("driverId") Long driverId,
                         @Param("status") RepairStatus status, @Param("offset") long offset, @Param("size") int size);

    List<CertificateRow> certificates(@Param("type") SubjectType type, @Param("subjectId") long subjectId);
    CertificateRow certificate(long id);
    CertificateRow certificateByType(@Param("type") SubjectType type, @Param("subjectId") long subjectId,
                                     @Param("certificateType") CertificateType certificateType);
    CertificateRow certificateForImage(long imageId);
    CertificateImage image(long imageId);
    List<ImageRef> imageRefs(long certificateId);
    void saveCertificate(@Param("type") SubjectType type, @Param("subjectId") long subjectId,
                         @Param("certificateType") CertificateType certificateType,
                         @Param("expiresOn") LocalDate expiresOn, @Param("at") LocalDateTime at);
    void changeExpiry(@Param("id") long id, @Param("expiresOn") LocalDate expiresOn, @Param("at") LocalDateTime at);
    void deleteImages(long certificateId);
    void insertImage(@Param("certificateId") long certificateId, @Param("image") CertificateImage image);

    void createFuel(@Param("vehicleId") long vehicleId, @Param("driverId") long driverId,
                    @Param("input") FuelRequest input, @Param("coordinateSystem") String coordinateSystem);
    Fuel fuel(long id);
    long countFuel(@Param("vehicleId") Long vehicleId, @Param("driverId") Long driverId,
                   @Param("start") LocalDate start, @Param("until") LocalDate until);
    List<Fuel> fuelRecords(@Param("vehicleId") Long vehicleId, @Param("driverId") Long driverId,
                           @Param("start") LocalDate start, @Param("until") LocalDate until,
                           @Param("offset") long offset, @Param("size") int size);
}
