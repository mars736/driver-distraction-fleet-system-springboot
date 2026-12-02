package mapper;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import service.alert.archive.AlertBundlePath;

import java.time.LocalDateTime;

@Mapper
public interface AlertBundleMapper {
    Location location(@Param("id") long id);
    Location lockDue(@Param("at") LocalDateTime at);
    int lease(@Param("id") long id, @Param("token") String token, @Param("until") LocalDateTime until);
    int finish(@Param("id") long id, @Param("token") String token, @Param("at") LocalDateTime at,
               @Param("mask") int mask);
    int retry(@Param("id") long id, @Param("token") String token, @Param("at") LocalDateTime at);
    Integer archivedFrames(@Param("id") long id);

    record Location(long alertId, Long fleetId, Long driverId, String fleetNo, String username,
                    LocalDateTime capturedAt, String keyFramePath) {
        public AlertBundlePath path(String root) {
            return new AlertBundlePath(root, fleetId, driverId, fleetNo, username, capturedAt.toLocalDate(), alertId);
        }
    }
}
