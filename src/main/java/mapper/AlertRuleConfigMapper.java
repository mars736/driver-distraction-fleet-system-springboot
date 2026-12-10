package mapper;

import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;
import service.alert.AlertRuleConfigurationService.Snapshot;

@Mapper
public interface AlertRuleConfigMapper {
    @Select("""
            SELECT version,sms_consecutive_frames,other_hourly_threshold,silent_speed_kmh,effective_since_ms
            FROM alert_rule_config WHERE id=1
            """)
    Snapshot read();

    @Insert("""
            INSERT INTO alert_rule_config(id,version,sms_consecutive_frames,other_hourly_threshold,
                silent_speed_kmh,effective_since_ms)
            VALUES(1,#{version},#{smsConsecutiveFrames},#{otherHourlyThreshold},#{silentSpeedKmh},#{effectiveSinceMs})
            """)
    void insert(Snapshot snapshot);

    @Update("""
            UPDATE alert_rule_config SET version=#{next.version},sms_consecutive_frames=#{next.smsConsecutiveFrames},
                other_hourly_threshold=#{next.otherHourlyThreshold},silent_speed_kmh=#{next.silentSpeedKmh},
                effective_since_ms=#{next.effectiveSinceMs}
            WHERE id=1 AND version=#{expectedVersion}
            """)
    int replace(@Param("expectedVersion") String expectedVersion, @Param("next") Snapshot next);
}
