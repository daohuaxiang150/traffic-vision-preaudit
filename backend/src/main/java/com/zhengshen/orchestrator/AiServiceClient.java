package com.zhengshen.orchestrator;

import com.zhengshen.config.ZhengshenProperties;
import com.zhengshen.orchestrator.dto.OrchestratorDtos.AiHealthResponse;
import com.zhengshen.orchestrator.dto.OrchestratorDtos.AiOpinionGenerateRequest;
import com.zhengshen.orchestrator.dto.OrchestratorDtos.AiOpinionGenerateResponse;
import com.zhengshen.orchestrator.dto.OrchestratorDtos.AiVisionInspectRequest;
import com.zhengshen.orchestrator.dto.OrchestratorDtos.AiVisionInspectResponse;
import jakarta.annotation.PreDestroy;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.resilience.annotation.ConcurrencyLimit;
import org.springframework.resilience.annotation.Retryable;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import tools.jackson.databind.json.JsonMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.concurrent.ConcurrentHashMap;

@Component
public class AiServiceClient {

    private static final String DEFAULT_BASE_URL = "http://localhost:8001";

    private final ZhengshenProperties properties;
    private final JsonMapper jsonMapper;
    private final String internalToken;
    private final ConcurrentHashMap<Long, HttpClient> httpClients = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<ClientKey, RestClient> restClients = new ConcurrentHashMap<>();

    private record ClientKey(long connectTimeoutMs, long readTimeoutMs) {
    }

    public AiServiceClient(ZhengshenProperties properties, JsonMapper jsonMapper) {
        this(properties, jsonMapper, "");
    }

    @Autowired
    public AiServiceClient(
            ZhengshenProperties properties,
            JsonMapper jsonMapper,
            @Value("${zhengshen.ai-service.internal-token:}") String internalToken
    ) {
        this.properties = properties;
        this.jsonMapper = jsonMapper;
        this.internalToken = internalToken == null ? "" : internalToken.trim();
    }

    @Retryable(
            includes = {RestClientException.class},
            excludes = {HttpClientErrorException.class},
            maxRetriesString = "${zhengshen.ai-service.max-retries:1}",
            delayString = "${zhengshen.ai-service.retry-delay-ms:200}"
    )
    @ConcurrencyLimit(limit = 16)
    public AiVisionInspectResponse inspectVision(AiVisionInspectRequest request) {
        return postVisionInspect(request, resolveVisionReadTimeoutMs(false));
    }

    @ConcurrencyLimit(limit = 4)
    public AiVisionInspectResponse inspectVisionPreview(AiVisionInspectRequest request) {
        return postVisionInspect(request, resolveVisionReadTimeoutMs(true));
    }

    private long resolveVisionReadTimeoutMs(boolean preview) {
        ZhengshenProperties.AiService cfg = properties.getAiService();
        if (cfg.getVisionTimeoutMs() > 0) {
            return cfg.getVisionTimeoutMs();
        }
        int baseSeconds = Math.max(1, cfg.getVisionTimeoutSeconds());
        return (preview ? Math.max(25, baseSeconds) : baseSeconds) * 1000L;
    }

    private AiVisionInspectResponse postVisionInspect(AiVisionInspectRequest request, long readTimeoutMs) {
        ZhengshenProperties.AiService cfg = properties.getAiService();
        RestClient client = getOrCreateClient(cfg.getConnectTimeoutMs(), readTimeoutMs);

        String requestBody = jsonMapper.writeValueAsString(request);
        String responseBody = client.post()
                .uri(buildEndpointUri(cfg.getUrl(), "/internal/v1/vision/inspect"))
                .contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.APPLICATION_JSON)
                .headers(this::applyInternalHeaders)
                .body(requestBody)
                .retrieve()
                .body(String.class);

        if (responseBody == null || responseBody.isBlank()) {
            throw new RestClientException("Empty response from AI vision inspect endpoint");
        }
        return jsonMapper.readValue(responseBody, AiVisionInspectResponse.class);
    }

    @Retryable(
            includes = {RestClientException.class},
            excludes = {HttpClientErrorException.class},
            maxRetriesString = "${zhengshen.ai-service.max-retries:1}",
            delayString = "${zhengshen.ai-service.retry-delay-ms:200}"
    )
    @ConcurrencyLimit(limit = 16)
    public AiOpinionGenerateResponse generateOpinion(AiOpinionGenerateRequest request) {
        ZhengshenProperties.AiService cfg = properties.getAiService();
        long readTimeoutMs = cfg.getOpinionTimeoutMs() > 0
                ? cfg.getOpinionTimeoutMs()
                : Math.max(1, cfg.getOpinionTimeoutSeconds()) * 1000L;
        RestClient client = getOrCreateClient(cfg.getConnectTimeoutMs(), readTimeoutMs);

        String requestBody = jsonMapper.writeValueAsString(request);
        String responseBody = client.post()
                .uri(buildEndpointUri(cfg.getUrl(), "/internal/v1/opinion/generate"))
                .contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.APPLICATION_JSON)
                .headers(this::applyInternalHeaders)
                .body(requestBody)
                .retrieve()
                .body(String.class);

        if (responseBody == null || responseBody.isBlank()) {
            throw new RestClientException("Empty response from AI opinion generate endpoint");
        }
        return jsonMapper.readValue(responseBody, AiOpinionGenerateResponse.class);
    }

    public AiHealthResponse checkHealth() {
        ZhengshenProperties.AiService cfg = properties.getAiService();
        long timeoutMs = Math.max(100L, cfg.getHealthTimeoutMs());
        RestClient client = getOrCreateClient(Math.min(cfg.getConnectTimeoutMs(), timeoutMs), timeoutMs);

        String responseBody = client.get()
                .uri(buildEndpointUri(cfg.getUrl(), "/internal/v1/health"))
                .accept(MediaType.APPLICATION_JSON)
                .headers(this::applyInternalHeaders)
                .retrieve()
                .body(String.class);
        if (responseBody == null || responseBody.isBlank()) {
            throw new RestClientException("Empty response from AI health endpoint");
        }
        return jsonMapper.readValue(responseBody, AiHealthResponse.class);
    }

    @PreDestroy
    void closeHttpClients() {
        restClients.clear();
        for (HttpClient client : httpClients.values()) {
            try {
                client.close();
            } catch (Exception ignored) {
            }
        }
        httpClients.clear();
    }

    private RestClient getOrCreateClient(long connectTimeoutMs, long readTimeoutMs) {
        long clampedConnectMs = Math.max(50L, connectTimeoutMs);
        long clampedReadMs = Math.max(50L, readTimeoutMs);
        ClientKey key = new ClientKey(clampedConnectMs, clampedReadMs);
        return restClients.computeIfAbsent(key, k -> {
            HttpClient httpClient = httpClients.computeIfAbsent(
                    k.connectTimeoutMs(),
                    timeout -> HttpClient.newBuilder()
                            .version(HttpClient.Version.HTTP_1_1)
                            .connectTimeout(Duration.ofMillis(timeout))
                            .build()
            );
            JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient);
            requestFactory.setReadTimeout(Duration.ofMillis(k.readTimeoutMs()));
            return RestClient.builder()
                    .requestFactory(requestFactory)
                    .build();
        });
    }

    private URI buildEndpointUri(String baseUrl, String path) {
        String raw = (baseUrl == null || baseUrl.isBlank()) ? DEFAULT_BASE_URL : baseUrl.trim();
        String cleanBase = raw.endsWith("/") ? raw.substring(0, raw.length() - 1) : raw;
        return URI.create(cleanBase + path);
    }

    private void applyInternalHeaders(HttpHeaders headers) {
        String traceId = MDC.get("traceId");
        if (traceId != null && !traceId.isBlank()) {
            headers.set("X-Trace-Id", traceId);
        }
        if (!internalToken.isEmpty()) {
            headers.set("X-Internal-Token", internalToken);
        }
    }
}
