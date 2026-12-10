package regression.alert;

import controller.alert.AlertApiExceptionHandler;
import controller.alert.AlertRuleConfigurationController;
import mapper.AlertRuleConfigMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import service.alert.AlertProperties;
import service.alert.AlertRuleConfigurationService;
import service.audit.OperationAction;
import service.audit.OperationLogService;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class AlertRuleConfigurationWebTest {
    private static final String PATH = "/api/alerts/rule-configuration";
    private final AlertRuleConfigMapper mapper = mock(AlertRuleConfigMapper.class);
    private final OperationLogService audit = mock(OperationLogService.class);
    private final AlertRuleConfigurationService rules = new AlertRuleConfigurationService(mapper, audit, new AlertProperties());
    private MockMvc mvc;

    @BeforeEach
    void buildController() {
        mvc = MockMvcBuilders.standaloneSetup(new AlertRuleConfigurationController(rules))
                .setControllerAdvice(new AlertApiExceptionHandler()).build();
    }

    @Test
    void putRejectsFractionalFrameThresholdInsteadOfRoundingIt() throws Exception {
        mvc.perform(put(PATH).contentType(MediaType.APPLICATION_JSON).content("""
                {"expectedVersion":"previous","smsConsecutiveFrames":2.5,"otherHourlyThreshold":3,"silentSpeedKmh":1.25}
                """)).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(400));
    }

    @Test
    void putRejectsStringNumberAndNegativeSpeed() throws Exception {
        mvc.perform(put(PATH).contentType(MediaType.APPLICATION_JSON).content("""
                {"expectedVersion":"previous","smsConsecutiveFrames":2,"otherHourlyThreshold":"3","silentSpeedKmh":1.25}
                """)).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(400));
        mvc.perform(put(PATH).contentType(MediaType.APPLICATION_JSON).content("""
                {"expectedVersion":"previous","smsConsecutiveFrames":2,"otherHourlyThreshold":3,"silentSpeedKmh":-0.1}
                """)).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(400));
    }

    @Test
    void firstSaveReturnsTheCompleteSnapshotAndAnotherWriterWithTheOldVersionConflicts() throws Exception {
        var before = rules.current();
        var write = put(PATH).contentType(MediaType.APPLICATION_JSON).content("""
                {"expectedVersion":"%s","smsConsecutiveFrames":2,"otherHourlyThreshold":3,"silentSpeedKmh":1.25}
                """.formatted(before.version()));
        doThrow(new DuplicateKeyException("singleton already persisted")).when(mapper).insert(any());

        mvc.perform(write).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value(409));
        verifyNoInteractions(audit);
    }

    @Test
    void savedSnapshotUsesTheSameResponseAndOnlyWritesAuditOnSuccess() throws Exception {
        var write = put(PATH).contentType(MediaType.APPLICATION_JSON).content("""
                {"expectedVersion":"database-version","smsConsecutiveFrames":2,"otherHourlyThreshold":3,"silentSpeedKmh":1.25}
                """);
        when(mapper.replace(eq("database-version"), any())).thenReturn(1);
        var response = mvc.perform(write).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.version").isString())
                .andExpect(jsonPath("$.data.scope").value("GLOBAL"))
                .andExpect(jsonPath("$.data.source").value("DATABASE"))
                .andExpect(jsonPath("$.data.smsConsecutiveFrames.value").value(2))
                .andExpect(jsonPath("$.data.smsConsecutiveFrames.operator").value("GTE"))
                .andExpect(jsonPath("$.data.otherHourlyThreshold.operator").value("GT"))
                .andExpect(jsonPath("$.data.silentSpeedKmh.value").value(1.25))
                .andExpect(jsonPath("$.data.silentSpeedKmh.operator").value("LTE"))
                .andReturn();
        var recorded = ArgumentCaptor.forClass(AlertRuleConfigurationService.Snapshot.class);
        verify(mapper).replace(eq("database-version"), recorded.capture());
        verify(audit).success(OperationAction.ALERT_RULE_CONFIGURATION_UPDATE, 1L, null);
        when(mapper.read()).thenReturn(recorded.getValue());
        mvc.perform(get(PATH)).andExpect(status().isOk())
                .andExpect(content().json(response.getResponse().getContentAsString()));
    }
}
