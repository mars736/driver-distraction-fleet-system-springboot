package service.alert;

import common.exception.BusinessException;
import mapper.AlertRuleConfigMapper;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import service.alert.rule.AlertRuleEngine;
import service.audit.OperationAction;
import service.audit.OperationLogService;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.UUID;

@Service
public class AlertRuleConfigurationService {
    public record Snapshot(String version, int smsConsecutiveFrames, int otherHourlyThreshold,
                           double silentSpeedKmh, long effectiveSinceMs) {
        public AlertRuleEngine engine() {
            return new AlertRuleEngine(smsConsecutiveFrames, otherHourlyThreshold, silentSpeedKmh);
        }
    }

    public record Effective(Snapshot snapshot, String source) { }

    private final AlertRuleConfigMapper mapper;
    private final OperationLogService audit;
    private final Snapshot defaults;

    public AlertRuleConfigurationService(AlertRuleConfigMapper mapper, OperationLogService audit,
                                         AlertProperties properties) {
        this.mapper = mapper;
        this.audit = audit;
        int consecutiveFrames = properties.getSmsConsecutiveFrames();
        int hourlyCount = properties.getOtherHourlyThreshold();
        double silentSpeed = properties.getSilentSpeedKmh();
        String identity = "1:" + consecutiveFrames + ":" + hourlyCount + ":" + silentSpeed;
        String version = UUID.nameUUIDFromBytes(identity.getBytes(StandardCharsets.UTF_8)).toString();
        this.defaults = new Snapshot(version, consecutiveFrames, hourlyCount, silentSpeed, Instant.now().toEpochMilli());
        defaults.engine(); // 启动时验证 YAML 阈值。
    }

    public Snapshot current() {
        var saved = mapper.read();
        return saved == null ? defaults : saved;
    }

    public Effective effective() {
        var snapshot = current();
        return new Effective(snapshot, snapshot == defaults ? "SPRING_BOOT_STARTUP" : "DATABASE");
    }

    @Transactional
    public Effective update(String expectedVersion, int consecutiveFrames, int hourlyCount, double silentSpeed) {
        var next = new Snapshot(UUID.randomUUID().toString(), consecutiveFrames, hourlyCount,
                silentSpeed, Instant.now().toEpochMilli());
        if (defaults.version().equals(expectedVersion)) {
            try {
                mapper.insert(next);
            } catch (DuplicateKeyException stale) {
                throw stale();
            }
        } else if (mapper.replace(expectedVersion, next) != 1) {
            throw stale();
        }
        audit.success(OperationAction.ALERT_RULE_CONFIGURATION_UPDATE, 1L, null);
        return new Effective(next, "DATABASE");
    }

    private static BusinessException stale() {
        return new BusinessException(409, "告警规则配置已更新，请刷新后重试");
    }
}
