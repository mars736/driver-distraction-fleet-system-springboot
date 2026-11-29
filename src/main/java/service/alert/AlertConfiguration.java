package service.alert;

import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import service.alert.archive.AlertArchiveProperties;
import service.alert.rule.AlertRuleEngine;
import service.alert.sms.SmsChannelProperties;

@Configuration
@EnableConfigurationProperties({AlertProperties.class, SmsChannelProperties.class, AlertArchiveProperties.class})
public class AlertConfiguration {
    @Bean
    public AlertRuleEngine alertRuleEngine(AlertProperties properties) {
        return new AlertRuleEngine(properties.getSmsConsecutiveFrames(),
                properties.getOtherHourlyThreshold(), properties.getSilentSpeedKmh());
    }

    @Bean
    @ConditionalOnMissingBean(SmsSender.class)
    public SmsSender unconfiguredSmsSender() {
        return (alert, phone) -> SmsSender.Delivery.SKIPPED_CHANNEL_DISABLED;
    }
}
