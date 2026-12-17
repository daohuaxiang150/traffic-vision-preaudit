package com.zhengshen.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;

import java.util.ArrayList;
import java.util.List;

@Configuration
@ConfigurationProperties(prefix = "zhengshen")
public class ZhengshenProperties {

    private final Jwt jwt = new Jwt();
    private final MediaTicket mediaTicket = new MediaTicket();
    private final Storage storage = new Storage();
    private final AiService aiService = new AiService();
    private final Geocoder geocoder = new Geocoder();
    private final Scheduling scheduling = new Scheduling();
    private final Media media = new Media();
    private final Security security = new Security();
    private final Orchestrator orchestrator = new Orchestrator();

    public Jwt getJwt() {
        return jwt;
    }

    public MediaTicket getMediaTicket() {
        return mediaTicket;
    }

    public Storage getStorage() {
        return storage;
    }

    public AiService getAiService() {
        return aiService;
    }

    public Geocoder getGeocoder() {
        return geocoder;
    }

    public Scheduling getScheduling() {
        return scheduling;
    }

    public Media getMedia() {
        return media;
    }

    public Security getSecurity() {
        return security;
    }

    public Orchestrator getOrchestrator() {
        return orchestrator;
    }

    public static class Jwt {
        private String secret;
        private long accessExpirationSeconds = 7200;
        private long refreshExpirationSeconds = 604800;

        public String getSecret() {
            return secret;
        }

        public void setSecret(String secret) {
            this.secret = secret;
        }

        public long getAccessExpirationSeconds() {
            return accessExpirationSeconds;
        }

        public void setAccessExpirationSeconds(long accessExpirationSeconds) {
            this.accessExpirationSeconds = accessExpirationSeconds;
        }

        public long getRefreshExpirationSeconds() {
            return refreshExpirationSeconds;
        }

        public void setRefreshExpirationSeconds(long refreshExpirationSeconds) {
            this.refreshExpirationSeconds = refreshExpirationSeconds;
        }
    }

    public static class MediaTicket {
        private String secret;
        private long ttlSeconds = 900;

        public String getSecret() {
            return secret;
        }

        public void setSecret(String secret) {
            this.secret = secret;
        }

        public long getTtlSeconds() {
            return ttlSeconds;
        }

        public void setTtlSeconds(long ttlSeconds) {
            this.ttlSeconds = ttlSeconds;
        }
    }

    public static class Storage {
        private String type = "local";
        private String localRoot = "./uploads";
        private String rustfsEndpoint = "http://localhost:9000";
        private String rustfsAccessKey = "dev-only-access-key";
        private String rustfsSecretKey = "dev-only-secret-key";
        private String rustfsBucket = "zhengshen-evidence";

        public String getType() {
            return type;
        }

        public void setType(String type) {
            this.type = type;
        }

        public String getLocalRoot() {
            return localRoot;
        }

        public void setLocalRoot(String localRoot) {
            this.localRoot = localRoot;
        }

        public String getRustfsEndpoint() {
            return rustfsEndpoint;
        }

        public void setRustfsEndpoint(String rustfsEndpoint) {
            this.rustfsEndpoint = rustfsEndpoint;
        }

        public String getRustfsAccessKey() {
            return rustfsAccessKey;
        }

        public void setRustfsAccessKey(String rustfsAccessKey) {
            this.rustfsAccessKey = rustfsAccessKey;
        }

        public String getRustfsSecretKey() {
            return rustfsSecretKey;
        }

        public void setRustfsSecretKey(String rustfsSecretKey) {
            this.rustfsSecretKey = rustfsSecretKey;
        }

        public String getRustfsBucket() {
            return rustfsBucket;
        }

        public void setRustfsBucket(String rustfsBucket) {
            this.rustfsBucket = rustfsBucket;
        }
    }

    public static class AiService {
        private String url = "http://localhost:8001";
        private String internalToken = "";
        private int maxConcurrentPipelines = 4;
        private int visionTimeoutSeconds = 15;
        private int opinionTimeoutSeconds = 10;
        private long visionTimeoutMs = 0;
        private long opinionTimeoutMs = 0;
        private long visionHardTimeoutMs = 0;
        private long opinionHardTimeoutMs = 0;
        private long connectTimeoutMs = 2000;
        private long healthTimeoutMs = 2000;
        private int maxRetries = 1;
        private long retryDelayMs = 200;

        public String getUrl() {
            return url;
        }

        public void setUrl(String url) {
            this.url = url;
        }

        public String getInternalToken() {
            return internalToken;
        }

        public void setInternalToken(String internalToken) {
            this.internalToken = internalToken;
        }

        public int getMaxConcurrentPipelines() {
            return maxConcurrentPipelines;
        }

        public void setMaxConcurrentPipelines(int maxConcurrentPipelines) {
            this.maxConcurrentPipelines = maxConcurrentPipelines;
        }

        public int getVisionTimeoutSeconds() {
            return visionTimeoutSeconds;
        }

        public void setVisionTimeoutSeconds(int visionTimeoutSeconds) {
            this.visionTimeoutSeconds = visionTimeoutSeconds;
        }

        public int getOpinionTimeoutSeconds() {
            return opinionTimeoutSeconds;
        }

        public void setOpinionTimeoutSeconds(int opinionTimeoutSeconds) {
            this.opinionTimeoutSeconds = opinionTimeoutSeconds;
        }

        public long getVisionTimeoutMs() {
            return visionTimeoutMs;
        }

        public void setVisionTimeoutMs(long visionTimeoutMs) {
            this.visionTimeoutMs = visionTimeoutMs;
        }

        public long getOpinionTimeoutMs() {
            return opinionTimeoutMs;
        }

        public void setOpinionTimeoutMs(long opinionTimeoutMs) {
            this.opinionTimeoutMs = opinionTimeoutMs;
        }

        public long getVisionHardTimeoutMs() {
            return visionHardTimeoutMs;
        }

        public void setVisionHardTimeoutMs(long visionHardTimeoutMs) {
            this.visionHardTimeoutMs = visionHardTimeoutMs;
        }

        public long getOpinionHardTimeoutMs() {
            return opinionHardTimeoutMs;
        }

        public void setOpinionHardTimeoutMs(long opinionHardTimeoutMs) {
            this.opinionHardTimeoutMs = opinionHardTimeoutMs;
        }

        public long getConnectTimeoutMs() {
            return connectTimeoutMs;
        }

        public void setConnectTimeoutMs(long connectTimeoutMs) {
            this.connectTimeoutMs = connectTimeoutMs;
        }

        public long getHealthTimeoutMs() {
            return healthTimeoutMs;
        }

        public void setHealthTimeoutMs(long healthTimeoutMs) {
            this.healthTimeoutMs = healthTimeoutMs;
        }

        public int getMaxRetries() {
            return maxRetries;
        }

        public void setMaxRetries(int maxRetries) {
            this.maxRetries = maxRetries;
        }

        public long getRetryDelayMs() {
            return retryDelayMs;
        }

        public void setRetryDelayMs(long retryDelayMs) {
            this.retryDelayMs = retryDelayMs;
        }
    }

    public static class Geocoder {
        private String mode = "mock";
        private String amapApiKey = "";
        private String amapBaseUrl = "https://restapi.amap.com";
        private int timeoutSeconds = 3;

        public String getMode() {
            return mode;
        }

        public void setMode(String mode) {
            this.mode = mode;
        }

        public String getAmapApiKey() {
            return amapApiKey;
        }

        public void setAmapApiKey(String amapApiKey) {
            this.amapApiKey = amapApiKey;
        }

        public String getAmapBaseUrl() {
            return amapBaseUrl;
        }

        public void setAmapBaseUrl(String amapBaseUrl) {
            this.amapBaseUrl = amapBaseUrl;
        }

        public int getTimeoutSeconds() {
            return timeoutSeconds;
        }

        public void setTimeoutSeconds(int timeoutSeconds) {
            this.timeoutSeconds = timeoutSeconds;
        }
    }

    public static class Scheduling {
        private boolean enabled = true;

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }
    }

    public static class Media {
        private String ffprobeBinary = "ffprobe";
        private String ffmpegBinary = "ffmpeg";
        private int processTimeoutSeconds = 20;
        private long maxImagePixels = 36_000_000L;
        private int maxProcessOutputBytes = 4 * 1024 * 1024;

        public String getFfprobeBinary() {
            return ffprobeBinary;
        }

        public void setFfprobeBinary(String ffprobeBinary) {
            this.ffprobeBinary = ffprobeBinary;
        }

        public String getFfmpegBinary() {
            return ffmpegBinary;
        }

        public void setFfmpegBinary(String ffmpegBinary) {
            this.ffmpegBinary = ffmpegBinary;
        }

        public int getProcessTimeoutSeconds() {
            return processTimeoutSeconds;
        }

        public void setProcessTimeoutSeconds(int processTimeoutSeconds) {
            this.processTimeoutSeconds = processTimeoutSeconds;
        }

        public long getMaxImagePixels() {
            return maxImagePixels;
        }

        public void setMaxImagePixels(long maxImagePixels) {
            this.maxImagePixels = maxImagePixels;
        }

        public int getMaxProcessOutputBytes() {
            return maxProcessOutputBytes;
        }

        public void setMaxProcessOutputBytes(int maxProcessOutputBytes) {
            this.maxProcessOutputBytes = maxProcessOutputBytes;
        }
    }

    public static class Security {
        private boolean allowDefaultSecrets = true;
        private List<String> trustedProxies = new ArrayList<>();

        public boolean isAllowDefaultSecrets() {
            return allowDefaultSecrets;
        }

        public void setAllowDefaultSecrets(boolean allowDefaultSecrets) {
            this.allowDefaultSecrets = allowDefaultSecrets;
        }

        public List<String> getTrustedProxies() {
            return trustedProxies;
        }

        public void setTrustedProxies(List<String> trustedProxies) {
            this.trustedProxies = trustedProxies == null ? new ArrayList<>() : new ArrayList<>(trustedProxies);
        }
    }

    public static class Orchestrator {
        private boolean strictDistributedLock = false;

        public boolean isStrictDistributedLock() {
            return strictDistributedLock;
        }

        public void setStrictDistributedLock(boolean strictDistributedLock) {
            this.strictDistributedLock = strictDistributedLock;
        }
    }
}
