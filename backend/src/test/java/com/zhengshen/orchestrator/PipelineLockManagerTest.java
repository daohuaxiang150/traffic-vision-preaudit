package com.zhengshen.orchestrator;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.data.redis.core.script.RedisScript;

import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class PipelineLockManagerTest {

    @SuppressWarnings("unchecked")
    private static ObjectProvider<StringRedisTemplate> providerOf(StringRedisTemplate template) {
        ObjectProvider<StringRedisTemplate> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(template);
        return provider;
    }

    @Test
    void nonStrictModeFallsBackToLocalLockWhenRedisUnavailable() {
        PipelineLockManager noRedis = new PipelineLockManager(providerOf(null), false);
        assertThat(noRedis.isStrictDistributedLock()).isFalse();

        PipelineLockManager.LockHandle h1 = noRedis.tryAcquire(101L);
        assertThat(h1).isNotNull();
        assertThat(h1.redisBacked()).isFalse();
        assertThat(noRedis.tryAcquire(101L)).isNull();
        assertThat(noRedis.renew(h1)).isTrue();
        noRedis.release(h1);
        assertThat(noRedis.isLocked(101L)).isFalse();

        StringRedisTemplate failingRedis = mock(StringRedisTemplate.class);
        @SuppressWarnings("unchecked")
        ValueOperations<String, String> valueOps = mock(ValueOperations.class);
        when(failingRedis.opsForValue()).thenReturn(valueOps);
        when(valueOps.setIfAbsent(anyString(), anyString(), any(Duration.class)))
                .thenThrow(new RedisConnectionFailureException("redis down"));

        PipelineLockManager fallbackMgr = new PipelineLockManager(providerOf(failingRedis), false);
        PipelineLockManager.LockHandle h2 = fallbackMgr.tryAcquire(102L);
        assertThat(h2).isNotNull();
        assertThat(h2.redisBacked()).isFalse();
        fallbackMgr.release(h2);
    }

    @Test
    @SuppressWarnings("unchecked")
    void strictModeRefusesLocalFallbackWhenRedisAbsentOrFailingOrNullResult() {
        PipelineLockManager noRedis = new PipelineLockManager(providerOf(null), true);
        assertThat(noRedis.isStrictDistributedLock()).isTrue();
        assertThat(noRedis.tryAcquire(201L)).isNull();
        assertThat(noRedis.isLocked(201L)).isFalse();
        assertThat(noRedis.renew(new PipelineLockManager.LockHandle(201L, "t1", false))).isFalse();

        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        @SuppressWarnings("unchecked")
        ValueOperations<String, String> valueOps = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(valueOps);
        when(valueOps.setIfAbsent(anyString(), anyString(), any(Duration.class)))
                .thenThrow(new RedisConnectionFailureException("redis down"))
                .thenReturn(null)
                .thenReturn(Boolean.TRUE);

        PipelineLockManager strictMgr = new PipelineLockManager(providerOf(redis), true);
        assertThat(strictMgr.tryAcquire(202L)).isNull();
        assertThat(strictMgr.tryAcquire(202L)).isNull();

        PipelineLockManager.LockHandle recovered = strictMgr.tryAcquire(202L);
        assertThat(recovered).isNotNull();
        assertThat(recovered.redisBacked()).isTrue();

        when(redis.execute(any(RedisScript.class), anyList(), any(), any()))
                .thenThrow(new RedisConnectionFailureException("renew failed"));
        assertThat(strictMgr.renew(recovered)).isFalse();

        strictMgr.release(recovered);
    }
}
