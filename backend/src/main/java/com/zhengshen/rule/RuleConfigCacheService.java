package com.zhengshen.rule;

import com.zhengshen.common.enums.DefectSeverity;
import com.zhengshen.entity.RuleConfig;
import com.zhengshen.mapper.RuleConfigMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Service
public class RuleConfigCacheService {

    public static final String REDIS_RULES_KEY = "zhengshen:rules:active";
    private static final Duration CACHE_TTL = Duration.ofMinutes(10);
    private static final Logger log = LoggerFactory.getLogger(RuleConfigCacheService.class);

    private final RuleConfigMapper ruleConfigMapper;
    private final StringRedisTemplate stringRedisTemplate;
    private final JsonMapper jsonMapper;

    public RuleConfigCacheService(
            RuleConfigMapper ruleConfigMapper,
            ObjectProvider<StringRedisTemplate> redisTemplateProvider,
            JsonMapper jsonMapper
    ) {
        this.ruleConfigMapper = ruleConfigMapper;
        this.stringRedisTemplate = redisTemplateProvider.getIfAvailable();
        this.jsonMapper = jsonMapper;
    }

    public Map<String, RuleConfig> loadActiveRules() {
        List<RuleConfig> cached = readFromRedis();
        if (cached != null && !cached.isEmpty()) {
            return toMap(cached);
        }
        List<RuleConfig> fromDb = ruleConfigMapper.selectList(null);
        if (fromDb != null && !fromDb.isEmpty()) {
            writeToRedis(fromDb);
        }
        return toMap(fromDb);
    }

    public void evictCache() {
        if (stringRedisTemplate == null) {
            return;
        }
        try {
            stringRedisTemplate.delete(REDIS_RULES_KEY);
        } catch (Exception ex) {
            log.warn("Failed to evict rules cache from Redis: {}", ex.getMessage());
        }
    }

    public boolean isRuleEnabled(Map<String, RuleConfig> rules, String ruleCode, boolean defaultEnabled) {
        RuleConfig rule = rules.get(ruleCode);
        if (rule == null || rule.getEnabled() == null) {
            return defaultEnabled;
        }
        return Boolean.TRUE.equals(rule.getEnabled());
    }

    public int getIntRuleValue(Map<String, RuleConfig> rules, String ruleCode, int defaultValue) {
        RuleConfig rule = rules.get(ruleCode);
        if (rule == null || rule.getRuleValue() == null || rule.getRuleValue().isBlank()) {
            return defaultValue;
        }
        try {
            return Integer.parseInt(rule.getRuleValue().trim());
        } catch (NumberFormatException ex) {
            log.warn("Invalid int value '{}' for rule {}, falling back to {}",
                    rule.getRuleValue(), ruleCode, defaultValue);
            return defaultValue;
        }
    }

    public double getDoubleRuleValue(Map<String, RuleConfig> rules, String ruleCode, double defaultValue) {
        RuleConfig rule = rules.get(ruleCode);
        if (rule == null || rule.getRuleValue() == null || rule.getRuleValue().isBlank()) {
            return defaultValue;
        }
        try {
            double parsed = Double.parseDouble(rule.getRuleValue().trim());
            if (!Double.isFinite(parsed)) {
                log.warn("Non-finite double value '{}' for rule {}, falling back to {}",
                        rule.getRuleValue(), ruleCode, defaultValue);
                return defaultValue;
            }
            return parsed;
        } catch (NumberFormatException ex) {
            log.warn("Invalid double value '{}' for rule {}, falling back to {}",
                    rule.getRuleValue(), ruleCode, defaultValue);
            return defaultValue;
        }
    }

    public boolean getBooleanRuleValue(Map<String, RuleConfig> rules, String ruleCode, boolean defaultValue) {
        RuleConfig rule = rules.get(ruleCode);
        if (rule == null || rule.getRuleValue() == null || rule.getRuleValue().isBlank()) {
            return defaultValue;
        }
        String normalized = rule.getRuleValue().trim();
        if ("true".equalsIgnoreCase(normalized)) {
            return true;
        }
        if ("false".equalsIgnoreCase(normalized)) {
            return false;
        }
        log.warn("Invalid boolean value '{}' for rule {}, falling back to {}",
                normalized, ruleCode, defaultValue);
        return defaultValue;
    }

    public DefectSeverity getRuleSeverity(Map<String, RuleConfig> rules, String ruleCode, DefectSeverity defaultSeverity) {
        RuleConfig rule = rules.get(ruleCode);
        if (rule == null || rule.getSeverity() == null || rule.getSeverity().isBlank()) {
            return defaultSeverity;
        }
        try {
            return DefectSeverity.valueOf(rule.getSeverity().trim());
        } catch (IllegalArgumentException ex) {
            log.warn("Invalid severity '{}' for rule {}, falling back to {}",
                    rule.getSeverity(), ruleCode, defaultSeverity);
            return defaultSeverity;
        }
    }

    public String getLegalBasis(Map<String, RuleConfig> rules, String ruleCode, String fallback) {
        RuleConfig rule = rules.get(ruleCode);
        if (rule == null || rule.getLegalBasis() == null || rule.getLegalBasis().isBlank()) {
            return fallback;
        }
        return rule.getLegalBasis().trim();
    }

    private List<RuleConfig> readFromRedis() {
        if (stringRedisTemplate == null) {
            return null;
        }
        try {
            String raw = stringRedisTemplate.opsForValue().get(REDIS_RULES_KEY);
            if (raw == null || raw.isBlank()) {
                return null;
            }
            return jsonMapper.readValue(raw, new TypeReference<>() {
            });
        } catch (JacksonException ex) {
            log.warn("Failed to parse cached rules JSON from Redis, degrading to DB: {}", ex.getMessage());
            return null;
        } catch (Exception ex) {
            log.debug("Redis unavailable when reading rules cache, degrading to DB: {}", ex.getMessage());
            return null;
        }
    }

    private void writeToRedis(List<RuleConfig> rules) {
        if (stringRedisTemplate == null || rules == null || rules.isEmpty()) {
            return;
        }
        try {
            String payload = jsonMapper.writeValueAsString(rules);
            stringRedisTemplate.opsForValue().set(REDIS_RULES_KEY, payload, CACHE_TTL);
        } catch (Exception ex) {
            log.debug("Redis unavailable when writing rules cache: {}", ex.getMessage());
        }
    }

    private Map<String, RuleConfig> toMap(List<RuleConfig> list) {
        Map<String, RuleConfig> map = new LinkedHashMap<>();
        if (list != null) {
            for (RuleConfig rule : list) {
                if (rule.getRuleCode() != null) {
                    map.put(rule.getRuleCode(), rule);
                }
            }
        }
        return map;
    }
}
