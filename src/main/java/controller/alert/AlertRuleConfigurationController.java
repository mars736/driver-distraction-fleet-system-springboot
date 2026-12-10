package controller.alert;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.JsonNode;
import common.response.Result;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import service.alert.AlertRuleConfigurationService;
import service.alert.AlertRuleConfigurationService.Effective;

import java.time.Instant;

@RestController
@RequestMapping("/api/alerts/rule-configuration")
@RequiredArgsConstructor
public class AlertRuleConfigurationController {
    private final AlertRuleConfigurationService configuration;

    @GetMapping
    public Result<RuleConfiguration> effective() {
        return Result.success(view(configuration.effective()));
    }

    @PutMapping
    public Result<RuleConfiguration> update(@RequestBody UpdateRuleConfiguration request) {
        return Result.success(view(configuration.update(request.expectedVersion(), request.smsConsecutiveFrames(),
                request.otherHourlyThreshold(), request.silentSpeedKmh())));
    }

    private static RuleConfiguration view(Effective effective) {
        var snapshot = effective.snapshot();
        return new RuleConfiguration(snapshot.version(), "GLOBAL", effective.source(),
                Instant.ofEpochMilli(snapshot.effectiveSinceMs()),
                new Threshold(snapshot.smsConsecutiveFrames(), "FRAMES", "GTE"),
                new Threshold(snapshot.otherHourlyThreshold(), "EVENTS_PER_HOUR", "GT"),
                new Threshold(snapshot.silentSpeedKmh(), "KM_PER_HOUR", "LTE"));
    }

    public record UpdateRuleConfiguration(String expectedVersion, int smsConsecutiveFrames, int otherHourlyThreshold,
                                          double silentSpeedKmh) {
        @JsonCreator(mode = JsonCreator.Mode.PROPERTIES)
        public static UpdateRuleConfiguration parse(@JsonProperty("expectedVersion") JsonNode version,
                @JsonProperty("smsConsecutiveFrames") JsonNode consecutive,
                @JsonProperty("otherHourlyThreshold") JsonNode hourly,
                @JsonProperty("silentSpeedKmh") JsonNode speed) {
            if (version == null || !version.isTextual() || version.asText().isBlank() || version.asText().length() > 64
                    || speed == null || !speed.isNumber() || !Double.isFinite(speed.doubleValue()) || speed.doubleValue() < 0) {
                throw new IllegalArgumentException("告警规则配置参数无效");
            }
            return new UpdateRuleConfiguration(version.asText(), positiveInteger(consecutive), positiveInteger(hourly),
                    speed.doubleValue());
        }

        private static int positiveInteger(JsonNode number) {
            if (number == null || !number.isIntegralNumber() || !number.canConvertToInt() || number.intValue() < 1) {
                throw new IllegalArgumentException("告警帧数和每小时事件数必须为正整数");
            }
            return number.intValue();
        }
    }

    public record RuleConfiguration(String version, String scope, String source, Instant effectiveSince,
                                    Threshold smsConsecutiveFrames, Threshold otherHourlyThreshold,
                                    Threshold silentSpeedKmh) { }

    public record Threshold(Number value, String unit, String operator) { }
}
