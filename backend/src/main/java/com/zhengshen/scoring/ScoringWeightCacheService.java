package com.zhengshen.scoring;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.zhengshen.entity.ScoringWeightConfig;
import com.zhengshen.mapper.ScoringWeightConfigMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Service
public class ScoringWeightCacheService {

    public static final String REDIS_WEIGHTS_KEY = "zhengshen:weights:active";
    public static final String KEY_W_COMPLETENESS = "W_COMPLETENESS";
    public static final String KEY_W_DEFECT = "W_DEFECT";
    public static final String KEY_W_VISION = "W_VISION";
    public static final String KEY_W_HOTSPOT = "W_HOTSPOT";
    public static final String KEY_TIER_HIGH_MIN = "TIER_HIGH_MIN";
    public static final String KEY_TIER_MINOR_MIN = "TIER_MINOR_MIN";

    private static final BigDecimal ONE = new BigDecimal("1.0000");
    private static final BigDecimal WEIGHT_TOLERANCE = new BigDecimal("0.0001");
    private static final BigDecimal HUNDRED = new BigDecimal("100.0000");
    private static final BigDecimal DEFAULT_W_COMPLETENESS = new BigDecimal("0.3000");
    private static final BigDecimal DEFAULT_W_DEFECT = new BigDecimal("0.3500");
    private static final BigDecimal DEFAULT_W_VISION = new BigDecimal("0.2000");
    private static final BigDecimal DEFAULT_W_HOTSPOT = new BigDecimal("0.1500");
    private static final BigDecimal DEFAULT_TIER_HIGH_MIN = new BigDecimal("75.0000");
    private static final BigDecimal DEFAULT_TIER_MINOR_MIN = new BigDecimal("40.0000");
    private static final Duration CACHE_TTL = Duration.ofMinutes(10);
    private static final Logger log = LoggerFactory.getLogger(ScoringWeightCacheService.class);

    private final ScoringWeightConfigMapper scoringWeightConfigMapper;
    private final StringRedisTemplate stringRedisTemplate;
    private final JsonMapper jsonMapper;

    public ScoringWeightCacheService(
            ScoringWeightConfigMapper scoringWeightConfigMapper,
            ObjectProvider<StringRedisTemplate> redisTemplateProvider,
            JsonMapper jsonMapper
    ) {
        this.scoringWeightConfigMapper = scoringWeightConfigMapper;
        this.stringRedisTemplate = redisTemplateProvider.getIfAvailable();
        this.jsonMapper = jsonMapper;
    }

    public record ScoringWeightsSnapshot(
            BigDecimal wCompleteness,
            BigDecimal wDefect,
            BigDecimal wVision,
            BigDecimal wHotspot,
            BigDecimal tierHighMin,
            BigDecimal tierMinorMin,
            List<ScoringWeightConfig> items
    ) {
        public static ScoringWeightsSnapshot defaults() {
            return new ScoringWeightsSnapshot(
                    new BigDecimal("0.3000"),
                    new BigDecimal("0.3500"),
                    new BigDecimal("0.2000"),
                    new BigDecimal("0.1500"),
                    new BigDecimal("75.0000"),
                    new BigDecimal("40.0000"),
                    List.of()
            );
        }
    }

    public ScoringWeightsSnapshot loadActiveWeights() {
        List<ScoringWeightConfig> cached = readFromRedis();
        if (cached != null && !cached.isEmpty()) {
            return buildSnapshot(cached);
        }
        List<ScoringWeightConfig> fromDb = scoringWeightConfigMapper.selectList(
                new LambdaQueryWrapper<ScoringWeightConfig>().orderByAsc(ScoringWeightConfig::getId)
        );
        if (fromDb != null && !fromDb.isEmpty()) {
            writeToRedis(fromDb);
        }
        return buildSnapshot(fromDb);
    }

    public void evictCache() {
        if (stringRedisTemplate == null) {
            return;
        }
        try {
            stringRedisTemplate.delete(REDIS_WEIGHTS_KEY);
        } catch (Exception ex) {
            log.warn("Failed to evict weights cache from Redis: {}", ex.getMessage());
        }
    }

    public ScoringWeightsSnapshot buildSnapshot(List<ScoringWeightConfig> list) {
        Map<String, BigDecimal> map = new LinkedHashMap<>();
        if (list != null) {
            for (ScoringWeightConfig cfg : list) {
                if (cfg.getWeightKey() != null && cfg.getWeightValue() != null) {
                    map.put(cfg.getWeightKey(), cfg.getWeightValue());
                }
            }
        }
        BigDecimal wCompleteness = map.getOrDefault(KEY_W_COMPLETENESS, DEFAULT_W_COMPLETENESS);
        BigDecimal wDefect = map.getOrDefault(KEY_W_DEFECT, DEFAULT_W_DEFECT);
        BigDecimal wVision = map.getOrDefault(KEY_W_VISION, DEFAULT_W_VISION);
        BigDecimal wHotspot = map.getOrDefault(KEY_W_HOTSPOT, DEFAULT_W_HOTSPOT);
        BigDecimal tierHighMin = map.getOrDefault(KEY_TIER_HIGH_MIN, DEFAULT_TIER_HIGH_MIN);
        BigDecimal tierMinorMin = map.getOrDefault(KEY_TIER_MINOR_MIN, DEFAULT_TIER_MINOR_MIN);

        BigDecimal sum = wCompleteness.add(wDefect).add(wVision).add(wHotspot);
        boolean weightsInvalid = wCompleteness.compareTo(BigDecimal.ZERO) < 0 || wCompleteness.compareTo(ONE) > 0
                || wDefect.compareTo(BigDecimal.ZERO) < 0 || wDefect.compareTo(ONE) > 0
                || wVision.compareTo(BigDecimal.ZERO) < 0 || wVision.compareTo(ONE) > 0
                || wHotspot.compareTo(BigDecimal.ZERO) < 0 || wHotspot.compareTo(ONE) > 0
                || sum.subtract(ONE).abs().compareTo(WEIGHT_TOLERANCE) > 0;
        boolean tiersInvalid = tierMinorMin.compareTo(BigDecimal.ZERO) <= 0
                || tierHighMin.compareTo(tierMinorMin) <= 0
                || tierHighMin.compareTo(HUNDRED) > 0;
        if (weightsInvalid || tiersInvalid) {
            log.warn("Invalid or incomplete scoring weights detected (sum={}, tierMinorMin={}, tierHighMin={}), falling back to defaults",
                    sum, tierMinorMin, tierHighMin);
            return new ScoringWeightsSnapshot(
                    DEFAULT_W_COMPLETENESS,
                    DEFAULT_W_DEFECT,
                    DEFAULT_W_VISION,
                    DEFAULT_W_HOTSPOT,
                    DEFAULT_TIER_HIGH_MIN,
                    DEFAULT_TIER_MINOR_MIN,
                    list == null ? List.of() : list
            );
        }
        return new ScoringWeightsSnapshot(
                wCompleteness,
                wDefect,
                wVision,
                wHotspot,
                tierHighMin,
                tierMinorMin,
                list == null ? List.of() : list
        );
    }

    private List<ScoringWeightConfig> readFromRedis() {
        if (stringRedisTemplate == null) {
            return null;
        }
        try {
            String raw = stringRedisTemplate.opsForValue().get(REDIS_WEIGHTS_KEY);
            if (raw == null || raw.isBlank()) {
                return null;
            }
            return jsonMapper.readValue(raw, new TypeReference<>() {
            });
        } catch (JacksonException ex) {
            log.warn("Failed to parse cached scoring weights JSON from Redis, degrading to DB: {}", ex.getMessage());
            return null;
        } catch (Exception ex) {
            log.debug("Redis unavailable when reading weights cache, degrading to DB: {}", ex.getMessage());
            return null;
        }
    }

    private void writeToRedis(List<ScoringWeightConfig> items) {
        if (stringRedisTemplate == null || items == null || items.isEmpty()) {
            return;
        }
        try {
            String payload = jsonMapper.writeValueAsString(items);
            stringRedisTemplate.opsForValue().set(REDIS_WEIGHTS_KEY, payload, CACHE_TTL);
        } catch (Exception ex) {
            log.debug("Redis unavailable when writing weights cache: {}", ex.getMessage());
        }
    }
}
