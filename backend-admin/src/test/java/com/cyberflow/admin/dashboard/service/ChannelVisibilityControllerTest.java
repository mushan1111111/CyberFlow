package com.cyberflow.admin.dashboard.service;

import com.cyberflow.admin.common.*;
import com.cyberflow.admin.crawler.config.controller.CrawlerConfigController;
import com.cyberflow.admin.crawler.config.service.CrawlerConfigService;
import com.cyberflow.admin.crawler.service.CrawlerService;
import com.cyberflow.admin.crawler.siteaccount.service.SiteAccountSyncService;
import com.cyberflow.admin.dashboard.controller.OrderChannelController;
import com.cyberflow.admin.dashboard.mapper.RevenueMapper;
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
import org.springframework.http.MediaType;
import java.util.List;
import java.util.Map;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@ExtendWith(SpringExtension.class)
@ContextConfiguration(classes=ChannelVisibilityControllerTest.Config.class)
class ChannelVisibilityControllerTest {
    @Configuration @EnableMethodSecurity
    static class Config {
        @Bean CrawlerConfigService configService() {return mock(CrawlerConfigService.class);}
        @Bean DataScopeService scopes() {return mock(DataScopeService.class);}
        @Bean RevenueMapper mapper() {return mock(RevenueMapper.class);}
        @Bean CrawlerConfigController configController(CrawlerConfigService config,DataScopeService scope) {
            return new CrawlerConfigController(config,mock(CrawlerService.class),mock(SiteAccountSyncService.class),scope);
        }
        @Bean OrderChannelController channelController(RevenueMapper mapper) {return new OrderChannelController(mapper);}
    }
    @Autowired CrawlerConfigController configController;
    @Autowired OrderChannelController channelController;
    @Autowired CrawlerConfigService configService;
    @Autowired DataScopeService scopes;
    @Autowired RevenueMapper mapper;
    MockMvc mvc;
    @BeforeEach void setup() {
        reset(configService,scopes,mapper);
        mvc=MockMvcBuilders.standaloneSetup(configController,channelController).setControllerAdvice(new GlobalExceptionHandler()).build();
        var config=Map.<String,Object>of("specialChannels",List.of("private-channel"),"specialChannelOrderAmount",30,
                "c4ChannelMerchants", List.of("private-merchant"));
        var runtime = Map.<String, Object>of("revenue", config, "c4ChannelApi", Map.of("password", "******"));
        when(configService.getRevenueConfig()).thenReturn(config);
        when(configService.updateRevenueConfig(anyMap())).thenReturn(config);
        when(configService.getRuntimeConfig(true)).thenReturn(runtime);
        when(configService.updateRuntimeConfig(anyMap())).thenReturn(runtime);
        when(mapper.paymentChannels()).thenReturn(List.of("private-channel"));
    }
    @AfterEach void clearAuth() {SecurityContextHolder.clearContext();}
    void member() {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken("member",null,
                AuthorityUtils.createAuthorityList("ROLE_OPERATOR","crawler:revenue:view","crawler:revenue:update","crawler:order:view","crawler:order:config")));
        when(scopes.current()).thenReturn(new DataScope(false,false,"A-member",List.of(),java.util.Set.of()));
    }
    @Test void memberCannotReadListOrReceiveNamesInConfigReadAndSaveResponses() throws Exception {
        member();
        mvc.perform(get("/admin/crawler/config/revenue/channels")).andExpect(status().isForbidden());
        verifyNoInteractions(mapper);
        mvc.perform(get("/admin/crawler/config/revenue")).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.specialChannels").doesNotExist()).andExpect(jsonPath("$.data.specialChannelOrderAmount").value(30))
                .andExpect(jsonPath("$.data.c4ChannelMerchants").doesNotExist());
        mvc.perform(put("/admin/crawler/config/revenue").contentType(MediaType.APPLICATION_JSON).content("{\"rateFactor\":0.5}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.specialChannels").doesNotExist());
    }
    @Test void memberCannotChangeChannelNamesEvenWithRevenueEditPermission() throws Exception {
        member();
        mvc.perform(put("/admin/crawler/config/revenue").contentType(MediaType.APPLICATION_JSON).content("{\"specialChannels\":[\"private-channel\"]}"))
                .andExpect(status().isForbidden());
        mvc.perform(put("/admin/crawler/config/revenue").contentType(MediaType.APPLICATION_JSON).content("{\"c4ChannelMerchants\":[\"private-merchant\"]}"))
                .andExpect(status().isForbidden());
        verify(configService,never()).updateRevenueConfig(anyMap());
    }
    @Test void memberCannotReadOrChangeC4SettingsEvenWithOrderEditPermission() throws Exception {
        member();
        mvc.perform(get("/admin/crawler/config")).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.c4ChannelApi").doesNotExist());
        mvc.perform(put("/admin/crawler/config").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.c4ChannelApi").doesNotExist())
                .andExpect(jsonPath("$.data.revenue").doesNotExist());
        mvc.perform(put("/admin/crawler/config").contentType(MediaType.APPLICATION_JSON).content("{\"c4ChannelApi\":{\"enabled\":true}}"))
                .andExpect(status().isForbidden());
        verify(configService).updateRuntimeConfig(Map.of());
    }
    @Test void adminCanReadAndConfigureChannels() throws Exception {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken("admin",null,AuthorityUtils.createAuthorityList("ROLE_ADMIN")));
        when(scopes.current()).thenReturn(DataScope.all());
        mvc.perform(get("/admin/crawler/config/revenue/channels")).andExpect(status().isOk()).andExpect(jsonPath("$.data[0]").value("private-channel"));
        mvc.perform(get("/admin/crawler/config/revenue")).andExpect(status().isOk()).andExpect(jsonPath("$.data.specialChannels[0]").value("private-channel"));
        mvc.perform(put("/admin/crawler/config/revenue").contentType(MediaType.APPLICATION_JSON).content("{\"specialChannels\":[\"private-channel\"]}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.specialChannels[0]").value("private-channel"));
    }
}
