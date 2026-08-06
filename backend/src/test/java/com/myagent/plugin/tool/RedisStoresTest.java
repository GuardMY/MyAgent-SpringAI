package com.myagent.plugin.tool;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.myagent.core.context.SessionContextStore;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RedisStoresTest {

    private static final class FakeRedis {
        private final Map<String, String> data = new HashMap<>();
        private final StringRedisTemplate template;
        private final ValueOperations<String, String> valueOps;

        private FakeRedis() {
            this.template = mock(StringRedisTemplate.class);
            this.valueOps = mock(ValueOperations.class);
            when(template.opsForValue()).thenReturn(valueOps);
            doAnswer(invocation -> {
                data.put(invocation.getArgument(0), invocation.getArgument(1));
                return null;
            }).when(valueOps).set(anyString(), anyString(), anyLong(), any(TimeUnit.class));
            when(valueOps.get(anyString()))
                    .thenAnswer(invocation -> data.get(invocation.getArgument(0)));
            when(template.delete(anyString()))
                    .thenAnswer(invocation -> data.remove(invocation.getArgument(0)) != null);
        }
    }

    @Test
    void sessionSummaryUsesRedisWith24HourTtl() {
        FakeRedis redis = new FakeRedis();
        SessionContextStore store = new SessionContextStore(redis.template);

        store.setSummary("s1", "滚动摘要");
        assertThat(store.getSummary("s1")).contains("滚动摘要");
        assertThat(redis.data).containsKey("myagent:context:summary:s1");

        ArgumentCaptor<Long> ttl = ArgumentCaptor.forClass(Long.class);
        ArgumentCaptor<TimeUnit> unit = ArgumentCaptor.forClass(TimeUnit.class);
        verify(redis.valueOps).set(anyString(), anyString(), ttl.capture(), unit.capture());
        assertThat(ttl.getValue()).isEqualTo(24L);
        assertThat(unit.getValue()).isEqualTo(TimeUnit.HOURS);

        store.clear("s1");
        assertThat(store.getSummary("s1")).isEmpty();
    }

    @Test
    void toolResultsUseRedisWith30MinuteTtl() {
        FakeRedis redis = new FakeRedis();
        ToolResultStore store = new ToolResultStore(redis.template, new ObjectMapper());

        String id = store.store("大文件完整内容", Map.of("source", "file_reader"));
        assertThat(id).isNotBlank();
        assertThat(store.retrieve(id)).contains("大文件完整内容");
        assertThat(redis.data).containsKey("myagent:toolresult:" + id);

        ArgumentCaptor<Long> ttl = ArgumentCaptor.forClass(Long.class);
        ArgumentCaptor<TimeUnit> unit = ArgumentCaptor.forClass(TimeUnit.class);
        verify(redis.valueOps).set(anyString(), anyString(), ttl.capture(), unit.capture());
        assertThat(ttl.getValue()).isEqualTo(30L);
        assertThat(unit.getValue()).isEqualTo(TimeUnit.MINUTES);
    }
}
