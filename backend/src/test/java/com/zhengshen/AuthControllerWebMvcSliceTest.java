package com.zhengshen;

import com.zhengshen.auth.AuthController;
import com.zhengshen.auth.AuthService;
import com.zhengshen.auth.dto.UserInfoResponse;
import com.zhengshen.common.enums.UserRole;
import com.zhengshen.config.JacksonConfig;
import com.zhengshen.config.SecurityConfig;
import com.zhengshen.security.JwtAuthenticationFilter;
import com.zhengshen.security.JwtTokenProvider;
import com.zhengshen.security.MediaTicketAuthenticationFilter;
import com.zhengshen.security.MediaTicketProvider;
import com.zhengshen.security.RestAccessDeniedHandler;
import com.zhengshen.security.RestAuthenticationEntryPoint;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(AuthController.class)
@Import({
        SecurityConfig.class,
        JacksonConfig.class,
        JwtAuthenticationFilter.class,
        MediaTicketAuthenticationFilter.class,
        RestAuthenticationEntryPoint.class,
        RestAccessDeniedHandler.class
})
class AuthControllerWebMvcSliceTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private AuthService authService;

    @MockitoBean
    private JwtTokenProvider jwtTokenProvider;

    @MockitoBean
    private MediaTicketProvider mediaTicketProvider;

    @Test
    @WithMockUser(username = "officer01", roles = "OFFICER")
    void meEndpointReturnsMockedUserProfileInWebMvcSlice() throws Exception {
        when(authService.getCurrentUserByUsername("officer01")).thenReturn(
                new UserInfoResponse(2L, "officer01", "李审核", "JC10001", UserRole.ROLE_OFFICER)
        );

        mockMvc.perform(get("/api/v1/auth/me"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("OK"))
                .andExpect(jsonPath("$.data.id").value("2"))
                .andExpect(jsonPath("$.data.username").value("officer01"))
                .andExpect(jsonPath("$.data.badgeNo").value("JC10001"))
                .andExpect(jsonPath("$.data.role").value("ROLE_OFFICER"));
    }
}
