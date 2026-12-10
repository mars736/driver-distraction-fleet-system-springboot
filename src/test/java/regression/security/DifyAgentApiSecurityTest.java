package regression.security;

import common.config.DifyAgentSecurityConfig;
import common.config.SecurityConfig;
import common.response.PageResult;
import common.security.JwtAuthFilter;
import common.security.SecurityResponseWriter;
import common.util.JwtUtil;
import controller.operations.DifyAgentController;
import entity.User;
import mapper.DifyAgentMapper;
import mapper.UserMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import service.operations.DifyDraftService;
import service.operations.DifyReadService;
import service.operations.DifyViolationService;
import service.operations.TransportOrderService;

import java.util.List;

import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.http.HttpHeaders.AUTHORIZATION;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(properties = {
        "dify-agent.enabled=true", "dify-agent.actor-id=1",
        "dify-agent.api-key=integration-test-key-only-0123456789"
})
@ContextConfiguration(classes = {DifyAgentController.class, DifyAgentSecurityConfig.class, SecurityConfig.class,
        SecurityResponseWriter.class, JwtAuthFilter.class})
class DifyAgentApiSecurityTest {
    private static final String KEY = "Bearer integration-test-key-only-0123456789";
    private static final String ROOT = "/api/agent/v1";

    @Autowired MockMvc mvc;
    @MockitoBean UserMapper users;
    @MockitoBean JwtUtil jwt;
    @MockitoBean DifyAgentMapper mapper;
    @MockitoBean DifyDraftService drafts;
    @MockitoBean DifyReadService reads;
    @MockitoBean DifyViolationService violations;
    @MockitoBean TransportOrderService orders;

    @BeforeEach
    void configureActor() {
        var admin = new User();
        admin.setId(1L);
        admin.setRole("PLATFORM_ADMIN");
        admin.setEnabled(true);
        when(users.selectById(1L)).thenReturn(admin);
    }

    @Test
    void agentKeyIsScopedToAgentRoutes() throws Exception {
        when(mapper.fleets(0, 51)).thenReturn(List.of());
        mvc.perform(get(ROOT + "/fleets")).andExpect(status().isUnauthorized());
        mvc.perform(get(ROOT + "/fleets").header(AUTHORIZATION, "Bearer wrong")).andExpect(status().isUnauthorized());
        mvc.perform(get(ROOT + "/fleets").header(AUTHORIZATION, KEY))
                .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(200));
        mvc.perform(get("/api/operations/transport-orders").header(AUTHORIZATION, KEY))
                .andExpect(status().isUnauthorized());
        mvc.perform(get(ROOT + "/unlisted").header(AUTHORIZATION, KEY)).andExpect(status().isForbidden());
    }

    @Test
    void newCatalogAndFleetCareReadsAreGetOnlyAndRequireTheAgentKey() throws Exception {
        for (var route : List.of("/catalog", "/certificates/expiring", "/maintenance")) {
            var request = get(ROOT + route);
            if (route.equals("/catalog")) { request.param("kind", "FLEET"); }
            mvc.perform(request).andExpect(status().isUnauthorized());
            mvc.perform(request.header(AUTHORIZATION, KEY)).andExpect(status().isOk());
            mvc.perform(post(ROOT + route).header(AUTHORIZATION, KEY)).andExpect(status().isForbidden());
        }
        mvc.perform(get(ROOT + "/violations").header(AUTHORIZATION, KEY).param("vehicleId", "0"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void unavailableActorAndMissingDraftCannotWrite() throws Exception {
        mvc.perform(post(ROOT + "/confirm").header(AUTHORIZATION, KEY)
                .contentType("application/json").content("{}")).andExpect(status().isBadRequest());
        when(users.selectById(1L)).thenReturn(null);
        mvc.perform(post(ROOT + "/confirm").header(AUTHORIZATION, KEY)
                .contentType("application/json").content("{\"draftId\":\"9bddc0fd-947c-4ddf-a1b0-75a80e580b83\"}"))
                .andExpect(status().isForbidden());
        verifyNoInteractions(drafts);
    }

    @Test
    void crossFleetEndpointsAcceptScopedAgentRequests() throws Exception {
        when(orders.candidates(9, 1, 20)).thenReturn(PageResult.of(List.of(), 0, 1, 20));
        mvc.perform(get(ROOT + "/orders/9/candidates").header(AUTHORIZATION, KEY))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.total").value(0));
        mvc.perform(get(ROOT + "/violations").header(AUTHORIZATION, KEY)
                .param("fleetIds", "5,7").param("driverIds", "8", "9").param("vehicleId", "6")).andExpect(status().isOk());
        verify(violations).summary(null, null, null, List.of(5L, 7L), null, List.of(8L, 9L), 6L, 10, 1, 20);
        mvc.perform(post(ROOT + "/orders/9/assign").header(AUTHORIZATION, KEY))
                .andExpect(status().isForbidden());
    }

    @Test
    void onlyAuthenticatedRequestsCanReadDraftCandidatesByDriverId() throws Exception {
        var draft = "9bddc0fd-947c-4ddf-a1b0-75a80e580b83";
        var path = ROOT + "/orders/drafts/" + draft + "/candidates";
        when(drafts.orderCandidates(draft, 8L, 1, 20)).thenReturn(PageResult.of(List.of(), 0, 1, 20));
        mvc.perform(get(path)).andExpect(status().isUnauthorized());
        mvc.perform(get(path).header(AUTHORIZATION, KEY).param("driverId", "8"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.total").value(0));
        mvc.perform(get(path).header(AUTHORIZATION, KEY).param("driverId", "0"))
                .andExpect(status().isBadRequest());
        mvc.perform(post(path).header(AUTHORIZATION, KEY)).andExpect(status().isForbidden());
        verify(drafts).orderCandidates(draft, 8L, 1, 20);
    }
}
