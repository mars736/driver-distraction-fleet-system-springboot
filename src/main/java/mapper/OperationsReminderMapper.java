package mapper;

import dto.operations.FleetCare.*;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

@Mapper
public interface OperationsReminderMapper {
    List<ReminderCandidate> candidates(@Param("today") LocalDate today, @Param("until") LocalDate until);
    boolean isStillDue(@Param("candidate") ReminderCandidate candidate, @Param("today") LocalDate today);
    int claim(@Param("candidate") ReminderCandidate candidate, @Param("title") String title,
              @Param("at") LocalDateTime at);
    long count(@Param("sourceType") SourceType sourceType, @Param("fleetId") Long fleetId,
               @Param("driverId") Long driverId, @Param("today") LocalDate today, @Param("until") LocalDate until);
    List<Reminder> reminders(@Param("sourceType") SourceType sourceType, @Param("fleetId") Long fleetId,
                             @Param("driverId") Long driverId, @Param("today") LocalDate today,
                             @Param("until") LocalDate until, @Param("offset") long offset, @Param("size") int size);
}
