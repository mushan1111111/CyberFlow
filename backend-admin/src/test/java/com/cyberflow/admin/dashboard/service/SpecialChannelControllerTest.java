package com.cyberflow.admin.dashboard.service;

import com.cyberflow.admin.common.GlobalExceptionHandler;
import com.cyberflow.admin.dashboard.controller.SpecialChannelController;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.junit.jupiter.SpringExtension;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.Map;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@ExtendWith(SpringExtension.class)
@ContextConfiguration(classes = SpecialChannelControllerTest.Config.class)
class SpecialChannelControllerTest {
    @Configuration
    @EnableMethodSecurity
    static class Config {
        @Bean SpecialChannelImportService service() { return mock(SpecialChannelImportService.class); }
        @Bean SpecialChannelController controller(SpecialChannelImportService service) { return new SpecialChannelController(service); }
    }
    @Autowired private SpecialChannelController controller;
    @Autowired private SpecialChannelImportService service;
    private MockMvc mvc;

    @BeforeEach void setup() {
        reset(service);
        mvc = MockMvcBuilders.standaloneSetup(controller).setControllerAdvice(new GlobalExceptionHandler()).build();
    }
    @AfterEach void clearAuth() { SecurityContextHolder.clearContext(); }
    private void authenticate(String role) {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                "test-user", null, AuthorityUtils.createAuthorityList(role)));
    }

    @Test void adminCanCountAndClearAllSpecialUploads() throws Exception {
        authenticate("ROLE_ADMIN");
        when(service.getSummary()).thenReturn(Map.of("total_orders", 1161));
        when(service.clearAll()).thenReturn(Map.of("deleted_orders", 1161));
        mvc.perform(get("/admin/dashboard/special-channel/summary"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.total_orders").value(1161));
        mvc.perform(delete("/admin/dashboard/special-channel/clear"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.deleted_orders").value(1161));
        verify(service).getSummary();
        verify(service).clearAll();
    }

    @Test void viewingAndRevenueEditPermissionsDoNotGrantClearAccess() throws Exception {
        for (String role : new String[]{"ROLE_OPERATOR", "dashboard:overview", "crawler:revenue:update"}) {
            authenticate(role);
            mvc.perform(get("/admin/dashboard/special-channel/summary")).andExpect(status().isForbidden());
            mvc.perform(delete("/admin/dashboard/special-channel/clear")).andExpect(status().isForbidden());
        }
        verifyNoInteractions(service);
    }

    @Test void deletionFailureIsNotReportedAsSuccess() throws Exception {
        authenticate("ROLE_ADMIN");
        when(service.clearAll()).thenThrow(new IllegalArgumentException("清空失败"));
        mvc.perform(delete("/admin/dashboard/special-channel/clear"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.msg").value("清空失败"));
    }
}
