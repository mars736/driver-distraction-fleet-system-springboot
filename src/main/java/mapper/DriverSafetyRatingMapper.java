package mapper;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import service.rating.DriverSafetyRating.*;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

@Mapper
public interface DriverSafetyRatingMapper {
    Long nextRefresh(@Param("cutoff") LocalDateTime cutoff, @Param("fleetLayout") boolean fleetLayout);
    boolean hasPendingFleetArchive(@Param("cutoff") LocalDateTime cutoff, @Param("driver") Long driver);
    void completeRefresh(@Param("id") String id, @Param("cutoff") LocalDateTime cutoff);
    void postponeRefresh(@Param("driver") long driver, @Param("until") LocalDateTime until);
    void enqueueUnrated(@Param("at") LocalDateTime at);
    void requestForDriver(@Param("driver") long driver, @Param("at") LocalDateTime at);
    List<RatingOwner> ratingOwners(@Param("drivers") List<Long> drivers);

    Integer lockControl();
    Batch active();
    Batch find(@Param("id") String id);
    boolean hasDay(@Param("day") LocalDate day);
    int create(@Param("id") String id, @Param("at") LocalDateTime at, @Param("day") LocalDate day,
               @Param("driver") Long driver, @Param("ruleVersion") String ruleVersion);
    void setActive(@Param("id") String id);
    boolean backfillComplete();
    boolean hasPendingArchive(@Param("cutoff") LocalDateTime cutoff, @Param("driver") Long driver);
    List<Roster> rosterAt(@Param("cutoff") LocalDateTime cutoff, @Param("driver") Long driver);
    List<ArchiveFile> archivedFiles(@Param("cutoff") LocalDateTime cutoff, @Param("driver") Long driver);
    void saveRoster(@Param("id") String id, @Param("rows") List<Roster> rows);
    void saveFiles(@Param("id") String id, @Param("rows") List<ArchiveFile> files);
    List<TaskInterval> taskIntervalsAt(@Param("id") String id, @Param("cutoff") LocalDateTime cutoff,
                                       @Param("limit") int limit);
    void saveTaskIntervals(@Param("id") String id, @Param("rows") List<TaskInterval> rows);
    List<TaskInterval> loadTaskIntervals(@Param("id") String id);
    void freeze(@Param("id") String id, @Param("at") LocalDateTime at, @Param("path") String path);
    List<Roster> loadRoster(@Param("id") String id);
    List<ArchiveFile> loadFiles(@Param("id") String id);
    void running(@Param("id") String id);
    void progress(@Param("id") String id, @Param("one") String one, @Param("two") String two);
    void published(@Param("id") String id, @Param("at") LocalDateTime at);
    void failed(@Param("id") String id, @Param("message") String message);
}
