package com.deskpilot.server.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.ArrayList;
import java.util.List;

@ConfigurationProperties(prefix = "deskpilot")
public class DeskPilotProperties {

    private Jwt jwt = new Jwt();
    private Internal internal = new Internal();
    private AiEngine aiEngine = new AiEngine();
    private Cors cors = new Cors();
    private Deployment deployment = new Deployment();

    public Jwt getJwt() {
        return jwt;
    }

    public void setJwt(Jwt jwt) {
        this.jwt = jwt;
    }

    public Internal getInternal() {
        return internal;
    }

    public void setInternal(Internal internal) {
        this.internal = internal;
    }

    public AiEngine getAiEngine() {
        return aiEngine;
    }

    public void setAiEngine(AiEngine aiEngine) {
        this.aiEngine = aiEngine;
    }

    public Cors getCors() {
        return cors;
    }

    public void setCors(Cors cors) {
        this.cors = cors;
    }

    public Deployment getDeployment() {
        return deployment;
    }

    public void setDeployment(Deployment deployment) {
        this.deployment = deployment;
    }

    public static class Jwt {
        private String secret;
        private long expirationSeconds = 43200;

        public String getSecret() {
            return secret;
        }

        public void setSecret(String secret) {
            this.secret = secret;
        }

        public long getExpirationSeconds() {
            return expirationSeconds;
        }

        public void setExpirationSeconds(long expirationSeconds) {
            this.expirationSeconds = expirationSeconds;
        }
    }

    public static class Internal {
        private String hmacSecret;
        private long allowedSkewSeconds = 300;

        public String getHmacSecret() {
            return hmacSecret;
        }

        public void setHmacSecret(String hmacSecret) {
            this.hmacSecret = hmacSecret;
        }

        public long getAllowedSkewSeconds() {
            return allowedSkewSeconds;
        }

        public void setAllowedSkewSeconds(long allowedSkewSeconds) {
            this.allowedSkewSeconds = allowedSkewSeconds;
        }
    }

    public static class AiEngine {
        private String baseUrl = "http://127.0.0.1:8000";
        private long triageTimeoutSeconds = 30;

        public String getBaseUrl() {
            return baseUrl;
        }

        public void setBaseUrl(String baseUrl) {
            this.baseUrl = baseUrl;
        }

        public long getTriageTimeoutSeconds() {
            return triageTimeoutSeconds;
        }

        public void setTriageTimeoutSeconds(long triageTimeoutSeconds) {
            this.triageTimeoutSeconds = triageTimeoutSeconds;
        }
    }

    public static class Cors {
        private List<String> allowedOrigins = new ArrayList<>();

        public List<String> getAllowedOrigins() {
            return allowedOrigins;
        }

        public List<String> getNormalizedAllowedOrigins() {
            if (allowedOrigins == null) return List.of();
            return allowedOrigins.stream().filter(java.util.Objects::nonNull).map(String::trim)
                    .filter(origin -> !origin.isEmpty()).distinct().toList();
        }

        public void setAllowedOrigins(List<String> allowedOrigins) {
            this.allowedOrigins = allowedOrigins;
        }
    }

    public static class Deployment {
        /**
         * HUMAN_ONLY | AI_ASSIST | FULL_AI
         * 生产配置（application-prod.yml）默认 HUMAN_ONLY 且 allowMockTools=false；
         * 本地开发与自动化回归（application.yml）默认 FULL_AI 且 allowMockTools=true。
         */
        private String mode = "FULL_AI";
        private boolean allowMockTools = true;
        private String embeddingModel = "text-embedding-v3";
        private int embeddingDimension = 1024;

        public String getMode() {
            return mode;
        }

        public void setMode(String mode) {
            this.mode = mode;
        }

        public boolean isAllowMockTools() {
            return allowMockTools;
        }

        public void setAllowMockTools(boolean allowMockTools) {
            this.allowMockTools = allowMockTools;
        }

        public String getEmbeddingModel() {
            return embeddingModel;
        }

        public void setEmbeddingModel(String embeddingModel) {
            this.embeddingModel = embeddingModel;
        }

        public int getEmbeddingDimension() {
            return embeddingDimension;
        }

        public void setEmbeddingDimension(int embeddingDimension) {
            this.embeddingDimension = embeddingDimension;
        }

        public boolean isAutoAiAllowed() {
            return "FULL_AI".equalsIgnoreCase(mode);
        }

        public boolean isCopilotDraftAllowed() {
            return "AI_ASSIST".equalsIgnoreCase(mode) || "FULL_AI".equalsIgnoreCase(mode);
        }
    }
}
