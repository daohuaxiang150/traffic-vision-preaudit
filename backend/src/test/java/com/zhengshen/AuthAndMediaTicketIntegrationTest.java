package com.zhengshen;

import com.zhengshen.common.enums.UserRole;
import com.zhengshen.common.util.ClientIpResolver;
import com.zhengshen.config.StartupSecretValidator;
import com.zhengshen.config.ZhengshenProperties;
import com.zhengshen.security.JwtTokenProvider;
import com.zhengshen.security.MediaTicketProvider;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class AuthAndMediaTicketIntegrationTest {

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private JsonMapper jsonMapper;
    @Autowired
    private MediaTicketProvider mediaTicketProvider;
    @Autowired
    private JwtTokenProvider jwtTokenProvider;
    @Autowired
    private ZhengshenProperties properties;

    @Test
    void seededDemoAccountsCanLoginRefreshAndQueryMe() throws Exception {
        MvcResult loginResult = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"officer01\",\"password\":\"Officer@2026\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("OK"))
                .andExpect(jsonPath("$.data.user.id").value("2"))
                .andExpect(jsonPath("$.data.user.role").value("ROLE_OFFICER"))
                .andExpect(jsonPath("$.data.user.badgeNo").value("JC10001"))
                .andReturn();

        JsonNode loginBody = jsonMapper.readTree(loginResult.getResponse().getContentAsString());
        assertThat(loginBody.get("timestamp").asString()).endsWith("+08:00");
        String accessToken = loginBody.get("data").get("accessToken").asString();
        String refreshToken = loginBody.get("data").get("refreshToken").asString();

        mockMvc.perform(get("/api/v1/auth/me")
                        .header("Authorization", "Bearer " + accessToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.username").value("officer01"))
                .andExpect(jsonPath("$.data.badgeNo").value("JC10001"));

        mockMvc.perform(post("/api/v1/auth/refresh")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"refreshToken\":\"" + refreshToken + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.accessToken").isNotEmpty());

        mockMvc.perform(post("/api/v1/auth/refresh")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"refreshToken\":\"" + accessToken + "\"}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));

        mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"citizen01\",\"password\":\"Citizen@2026\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.user.role").value("ROLE_CITIZEN"));

        mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"admin01\",\"password\":\"Admin@2026\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.user.role").value("ROLE_ADMIN"));
    }

    @Test
    void registerEnforcesCitizenRoleAndIgnoresPrivilegeEscalationFields() throws Exception {
        String payload = """
                {
                  "username": "citizen_escalate_test",
                  "password": "Password@2026",
                  "realName": "市民测试",
                  "phone": "13900001111",
                  "role": "ROLE_ADMIN",
                  "badgeNo": "JC99999"
                }
                """;
        mockMvc.perform(post("/api/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("OK"))
                .andExpect(jsonPath("$.data.user.username").value("citizen_escalate_test"))
                .andExpect(jsonPath("$.data.user.role").value("ROLE_CITIZEN"))
                .andExpect(jsonPath("$.data.user.badgeNo").isEmpty());
    }

    @Test
    void mediaTicketFilterRejectsCrossMediaIdWith403AndInvalidTicketWith401() throws Exception {
        String validTicketFor1001 = mediaTicketProvider.issueTicket(1001L, 1L, UserRole.ROLE_CITIZEN);

        mockMvc.perform(get("/api/v1/media/1002").param("ticket", validTicketFor1001))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));

        mockMvc.perform(get("/api/v1/media/1002/keyframes/0").param("ticket", validTicketFor1001))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));

        String expiredTicket = mediaTicketProvider.issueTicket(
                1001L,
                1L,
                UserRole.ROLE_CITIZEN,
                Instant.now().minusSeconds(60).getEpochSecond()
        );
        mockMvc.perform(get("/api/v1/media/1001").param("ticket", expiredTicket))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));

        mockMvc.perform(get("/api/v1/media/1001").param("ticket", validTicketFor1001 + "tampered"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));

        assertThat(mediaTicketProvider.verifyTicket(validTicketFor1001)).isPresent();
    }

    @Test
    void registerRejectsShortTrimmedAndBlankUsernames() throws Exception {
        for (String badUsername : List.of("   ", " a ", " ab ")) {
            String payload = "{\"username\":\"" + badUsername
                    + "\",\"password\":\"Password@2026\",\"realName\":\"市民测试\"}";
            mockMvc.perform(post("/api/v1/auth/register")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(payload))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("BAD_REQUEST"));
        }
    }

    @Test
    void jwtWithoutRoleClaimReturnsEmptyInsteadOfThrowingNpe() {
        byte[] keyBytes = properties.getJwt().getSecret().getBytes(StandardCharsets.UTF_8);
        String tokenWithoutRole = Jwts.builder()
                .subject("1")
                .claim("typ", "ACCESS")
                .claim("username", "citizen01")
                .issuedAt(Date.from(Instant.now()))
                .expiration(Date.from(Instant.now().plusSeconds(300)))
                .signWith(Keys.hmacShaKeyFor(keyBytes), Jwts.SIG.HS256)
                .compact();

        assertThat(jwtTokenProvider.parseAccessToken(tokenWithoutRole)).isEmpty();
    }

    @Test
    void traceIdFilterRejectsCrlfAndInvalidTraceIdsWhileKeepingValidOnes() throws Exception {
        MvcResult crlfRes = mockMvc.perform(post("/api/v1/auth/login")
                        .header("X-Trace-Id", "bad\r\ninjected")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"citizen01\",\"password\":\"Citizen@2026\"}"))
                .andExpect(status().isOk())
                .andReturn();
        String sanitized = crlfRes.getResponse().getHeader("X-Trace-Id");
        assertThat(sanitized).matches("^[A-Za-z0-9._-]{1,64}$");
        assertThat(sanitized).doesNotContain("injected");

        MvcResult tooLongRes = mockMvc.perform(post("/api/v1/auth/login")
                        .header("X-Trace-Id", "a".repeat(65))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"citizen01\",\"password\":\"Citizen@2026\"}"))
                .andExpect(status().isOk())
                .andReturn();
        assertThat(tooLongRes.getResponse().getHeader("X-Trace-Id")).hasSize(32);

        MvcResult validRes = mockMvc.perform(post("/api/v1/auth/login")
                        .header("X-Trace-Id", "req-trace_1.2")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"citizen01\",\"password\":\"Citizen@2026\"}"))
                .andExpect(status().isOk())
                .andReturn();
        assertThat(validRes.getResponse().getHeader("X-Trace-Id")).isEqualTo("req-trace_1.2");
    }

    @Test
    void clientIpResolverHonorsForwardedHeadersOnlyForTrustedProxies() {
        MockHttpServletRequest untrustedReq = new MockHttpServletRequest();
        untrustedReq.setRemoteAddr("198.51.100.20");
        untrustedReq.addHeader("X-Forwarded-For", "203.0.113.5");
        assertThat(ClientIpResolver.resolve(untrustedReq, List.of())).isEqualTo("198.51.100.20");

        MockHttpServletRequest trustedReq = new MockHttpServletRequest();
        trustedReq.setRemoteAddr("10.0.0.1");
        trustedReq.addHeader("X-Forwarded-For", ", 203.0.113.9, 10.0.0.2");
        assertThat(ClientIpResolver.resolve(trustedReq, List.of("10.0.0.1"))).isEqualTo("203.0.113.9");

        MockHttpServletRequest invalidHeaderReq = new MockHttpServletRequest();
        invalidHeaderReq.setRemoteAddr("10.0.0.1");
        invalidHeaderReq.addHeader("X-Forwarded-For", "bad\r\nip");
        invalidHeaderReq.addHeader("X-Real-IP", "203.0.113.77");
        assertThat(ClientIpResolver.resolve(invalidHeaderReq, List.of("10.0.0.1"))).isEqualTo("203.0.113.77");
    }

    @Test
    void startupSecretValidatorBlocksDefaultOrSharedSecretsInStrictMode() {
        ZhengshenProperties props = new ZhengshenProperties();
        props.getJwt().setSecret("zhengshen-dev-only-jwt-secret-key-must-be-at-least-48-chars-2026");
        props.getMediaTicket().setSecret("zhengshen-dev-only-jwt-secret-key-must-be-at-least-48-chars-2026");
        MockEnvironment prodEnv = new MockEnvironment()
                .withProperty("spring.datasource.password", "StrongDbPass!2026#Prod")
                .withProperty("spring.data.redis.password", "StrongRedisPass!2026#Prod");
        prodEnv.setActiveProfiles("prod");

        StartupSecretValidator prodValidator = new StartupSecretValidator(props, prodEnv);
        assertThatThrownBy(prodValidator::validate).isInstanceOf(IllegalStateException.class);

        props.getJwt().setSecret("prod-jwt-signing-secret-alpha-0123456789-abcdef-9876543210");
        props.getMediaTicket().setSecret("prod-jwt-signing-secret-alpha-0123456789-abcdef-9876543210");
        assertThatThrownBy(prodValidator::validate).isInstanceOf(IllegalStateException.class);

        props.getMediaTicket().setSecret("prod-ticket-signing-secret-beta-0123456789-xyz-9876543210");
        assertThatCode(prodValidator::validate).doesNotThrowAnyException();
    }
}
