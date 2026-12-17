package com.zhengshen.orchestrator;

import com.zhengshen.config.ZhengshenProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.Collections;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

@Component
public class PipelineLockManager {

    public static final String REDIS_PIPELINE_LOCK_PREFIX = "zhengshen:lock:pipeline:";
    public static final Duration PIPELINE_LOCK_TTL = Duration.ofSeconds(180);

    private static final DefaultRedisScript<Long> UNLOCK_SCRIPT = new DefaultRedisScript<>(
            "if redis.call('get', KEYS[1]) == ARGV[1] then return redis.call('del', KEYS[1]) else return 0 end",
            Long.class
    );
    private static final DefaultRedisScript<Long> RENEW_SCRIPT = new DefaultRedisScript<>(
            "if redis.call('get', KEYS[1]) == ARGV[1] then return redis.call('pexpire', KEYS[1], ARGV[2]) else return 0 end",
            Long.class
    );
    private static final Logger log = LoggerFactory.getLogger(PipelineLockManager.class);

    private final StringRedisTemplate stringRedisTemplate;
    private final boolean strictDistributedLock;
    private final ConcurrentHashMap<Long, LocalLockEntry> localLocks = new ConcurrentHashMap<>();

    @Autowired
    public PipelineLockManager(
            ObjectProvider<StringRedisTemplate> redisTemplateProvider,
            ZhengshenProperties properties
    ) {
        this(redisTemplateProvider, properties != null && properties.getOrchestrator().isStrictDistributedLock());
    }

    public PipelineLockManager(ObjectProvider<StringRedisTemplate> redisTemplateProvider) {
        this(redisTemplateProvider, false);
    }

    public PipelineLockManager(
            ObjectProvider<StringRedisTemplate> redisTemplateProvider,
            boolean strictDistributedLock
    ) {
        this.stringRedisTemplate = redisTemplateProvider != null ? redisTemplateProvider.getIfAvailable() : null;
        this.strictDistributedLock = strictDistributedLock;
    }

    public boolean isStrictDistributedLock() {
        return strictDistributedLock;
    }

    public record LockHandle(Long packageId, String token, boolean redisBacked) {
    }

    private record LocalLockEntry(String token, long expiresAtNanos) {
    }

    public LockHandle tryAcquire(Long packageId) {
        if (packageId == null) {
            return null;
        }
        String token = UUID.randomUUID().toString();
        long nowNanos = System.nanoTime();
        evictExpiredLocalLocks(nowNanos);
        long expiresAtNanos = nowNanos + PIPELINE_LOCK_TTL.toNanos();
        AtomicBoolean acquiredLocal = new AtomicBoolean(false);

        localLocks.compute(packageId, (id, existing) -> {
            if (existing == null || isExpired(existing, nowNanos)) {
                acquiredLocal.set(true);
                return new LocalLockEntry(token, expiresAtNanos);
            }
            return existing;
        });

        if (!acquiredLocal.get()) {
            return null;
        }

        if (stringRedisTemplate != null) {
            String key = REDIS_PIPELINE_LOCK_PREFIX + packageId;
            try {
                Boolean locked = stringRedisTemplate.opsForValue().setIfAbsent(key, token, PIPELINE_LOCK_TTL);
                if (Boolean.FALSE.equals(locked)) {
                    releaseLocal(packageId, token);
                    return null;
                }
                if (Boolean.TRUE.equals(locked)) {
                    return new LockHandle(packageId, token, true);
                }
                if (strictDistributedLock) {
                    log.warn("Redis returned indeterminate lock state for package {} in strict mode; refusing local fallback",
                            packageId);
                    releaseLocal(packageId, token);
                    return null;
                }
            } catch (Exception ex) {
                if (strictDistributedLock) {
                    log.warn("Redis unavailable for pipeline lock on package {} in strict mode; refusing local fallback: {}",
                            packageId, ex.getMessage());
                    releaseLocal(packageId, token);
                    return null;
                }
                log.warn("Redis unavailable for pipeline lock on package {}, using local fallback lock: {}",
                        packageId, ex.getMessage());
            }
        } else if (strictDistributedLock) {
            log.warn("StringRedisTemplate unavailable for pipeline lock on package {} in strict mode; refusing local fallback",
                    packageId);
            releaseLocal(packageId, token);
            return null;
        }

        return new LockHandle(packageId, token, false);
    }

    public boolean renew(LockHandle handle) {
        if (handle == null || handle.packageId() == null || handle.token() == null) {
            return false;
        }
        long newExpiresAtNanos = System.nanoTime() + PIPELINE_LOCK_TTL.toNanos();
        AtomicBoolean localRenewed = new AtomicBoolean(false);
        localLocks.computeIfPresent(handle.packageId(), (id, existing) -> {
            if (existing.token().equals(handle.token())) {
                localRenewed.set(true);
                return new LocalLockEntry(existing.token(), newExpiresAtNanos);
            }
            return existing;
        });

        if (handle.redisBacked() && stringRedisTemplate != null) {
            String key = REDIS_PIPELINE_LOCK_PREFIX + handle.packageId();
            try {
                Long renewed = stringRedisTemplate.execute(
                        RENEW_SCRIPT,
                        Collections.singletonList(key),
                        handle.token(),
                        String.valueOf(PIPELINE_LOCK_TTL.toMillis())
                );
                if (Long.valueOf(1L).equals(renewed)) {
                    localLocks.putIfAbsent(handle.packageId(), new LocalLockEntry(handle.token(), newExpiresAtNanos));
                    return true;
                }
                return false;
            } catch (Exception ex) {
                if (strictDistributedLock) {
                    log.warn("Redis unavailable while renewing pipeline lock for package {} in strict mode: {}",
                            handle.packageId(), ex.getMessage());
                    return false;
                }
                log.warn("Redis unavailable while renewing pipeline lock for package {}: {}",
                        handle.packageId(), ex.getMessage());
                return localRenewed.get();
            }
        }

        if (strictDistributedLock) {
            return false;
        }
        return localRenewed.get();
    }

    public String getLockToken(Long packageId) {
        if (packageId == null) {
            return null;
        }
        if (stringRedisTemplate != null) {
            try {
                String redisToken = stringRedisTemplate.opsForValue().get(REDIS_PIPELINE_LOCK_PREFIX + packageId);
                if (redisToken != null && !redisToken.isBlank()) {
                    return redisToken;
                }
            } catch (Exception ex) {
                log.warn("Redis unavailable while reading pipeline lock token for package {}: {}",
                        packageId, ex.getMessage());
            }
        }
        long nowNanos = System.nanoTime();
        LocalLockEntry local = localLocks.get(packageId);
        if (local != null) {
            if (!isExpired(local, nowNanos)) {
                return local.token();
            }
            localLocks.remove(packageId, local);
        }
        return null;
    }

    public boolean isLocked(Long packageId) {
        if (packageId == null) {
            return false;
        }
        long nowNanos = System.nanoTime();
        evictExpiredLocalLocks(nowNanos);
        LocalLockEntry local = localLocks.get(packageId);
        if (local != null && !isExpired(local, nowNanos)) {
            return true;
        }
        if (stringRedisTemplate != null) {
            try {
                Boolean hasKey = stringRedisTemplate.hasKey(REDIS_PIPELINE_LOCK_PREFIX + packageId);
                if (Boolean.TRUE.equals(hasKey)) {
                    return true;
                }
            } catch (Exception ex) {
                log.debug("Redis unavailable while checking pipeline lock for package {}: {}",
                        packageId, ex.getMessage());
            }
        }
        return false;
    }

    public void release(LockHandle handle) {
        if (handle == null) {
            return;
        }
        if (handle.redisBacked() && stringRedisTemplate != null) {
            String key = REDIS_PIPELINE_LOCK_PREFIX + handle.packageId();
            try {
                stringRedisTemplate.execute(UNLOCK_SCRIPT, Collections.singletonList(key), handle.token());
            } catch (Exception ex) {
                log.warn("Failed to release Redis pipeline lock {}: {}", key, ex.getMessage());
            }
        }
        releaseLocal(handle.packageId(), handle.token());
    }

    public boolean forceClearIfTokenMatches(Long packageId, String expectedToken) {
        if (packageId == null || expectedToken == null || expectedToken.isBlank()) {
            return false;
        }
        AtomicBoolean clearedLocal = new AtomicBoolean(false);
        localLocks.computeIfPresent(packageId, (id, existing) -> {
            if (existing.token().equals(expectedToken)) {
                clearedLocal.set(true);
                return null;
            }
            return existing;
        });

        boolean clearedRedis = false;
        if (stringRedisTemplate != null) {
            String key = REDIS_PIPELINE_LOCK_PREFIX + packageId;
            try {
                Long deleted = stringRedisTemplate.execute(
                        UNLOCK_SCRIPT,
                        Collections.singletonList(key),
                        expectedToken
                );
                clearedRedis = Long.valueOf(1L).equals(deleted);
            } catch (Exception ex) {
                log.warn("Failed to force-clear Redis pipeline lock for package {}: {}",
                        packageId, ex.getMessage());
            }
        }
        return clearedLocal.get() || clearedRedis;
    }

    public void forceClear(Long packageId) {
        if (packageId == null) {
            return;
        }
        String token = getLockToken(packageId);
        if (token != null) {
            forceClearIfTokenMatches(packageId, token);
        }
    }

    private void releaseLocal(Long packageId, String token) {
        localLocks.computeIfPresent(packageId, (id, existing) ->
                existing.token().equals(token) ? null : existing
        );
    }

    private void evictExpiredLocalLocks(long nowNanos) {
        for (Map.Entry<Long, LocalLockEntry> entry : localLocks.entrySet()) {
            LocalLockEntry value = entry.getValue();
            if (isExpired(value, nowNanos)) {
                localLocks.remove(entry.getKey(), value);
            }
        }
    }

    private boolean isExpired(LocalLockEntry entry, long nowNanos) {
        return entry.expiresAtNanos() - nowNanos <= 0L;
    }
}
