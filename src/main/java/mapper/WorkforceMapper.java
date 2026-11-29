package mapper;

import dto.operations.TransportOrders.TaskLink;
import dto.operations.Workforce.*;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.time.LocalDateTime;
import java.util.List;

@Mapper
public interface WorkforceMapper {
    List<AvailableDriver> availableDrivers(@Param("fleetId") Long fleetId,
            @Param("now") LocalDateTime now,
            @Param("offset") long offset,
            @Param("size") int size);

    Leave leave(@Param("id") long id);

    List<Leave> leaves(@Param("driverId") Long driverId,
            @Param("fleetId") Long fleetId,
            @Param("status") LeaveStatus status,
            @Param("beforeId") Long beforeId,
            @Param("offset") long offset,
            @Param("size") int size);

    boolean leaveOverlap(@Param("driverId") long driverId,
            @Param("exceptId") long exceptId,
            @Param("start") LocalDateTime start,
            @Param("end") LocalDateTime end);

    boolean onLeave(@Param("driverId") long driverId, @Param("now") LocalDateTime now);

    void requestLeave(@Param("driverId") long driverId,
            @Param("fleetId") long fleetId,
            @Param("input") LeaveRequest input,
            @Param("now") LocalDateTime now);

    int decideLeave(@Param("id") long id,
            @Param("status") LeaveStatus status,
            @Param("admin") long admin,
            @Param("now") LocalDateTime now,
            @Param("note") String note);

    boolean runningDriver(@Param("id") long id);

    Task task(@Param("id") long id);

    List<Task> orderedTasks(@Param("orderId") long orderId);

    List<Task> tasks(@Param("driverId") Long driverId,
            @Param("fleetId") Long fleetId,
            @Param("status") TaskStatus status,
            @Param("beforeId") Long beforeId,
            @Param("offset") long offset,
            @Param("size") int size);

    boolean taskConflict(@Param("driverId") long driverId,
            @Param("vehicleId") Long vehicleId,
            @Param("start") LocalDateTime start,
            @Param("end") LocalDateTime end,
            @Param("now") LocalDateTime now);

    boolean running(@Param("driverId") long driverId,
            @Param("vehicleId") long vehicleId,
            @Param("exceptId") long exceptId);

    void createTask(@Param("input") TaskRequest input,
            @Param("fleetId") long fleetId,
            @Param("actor") long actor,
            @Param("now") LocalDateTime now,
            @Param("requestKey") String requestKey,
            @Param("order") TaskLink order);

    int depart(@Param("id") long id, @Param("now") LocalDateTime now, @Param("position") Position position);

    int finishTask(@Param("id") long id, @Param("now") LocalDateTime now, @Param("position") Position position);

    int cancelTask(@Param("id") long id, @Param("now") LocalDateTime now);

    Task taskByRequest(@Param("actor") long actor, @Param("requestKey") String requestKey);
}
