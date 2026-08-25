package com.myagent.config;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestTemplate;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.concurrent.ThreadPoolExecutor;

/**
 * HTTP 客户端配置 — RestClient + RestTemplate
 */
@Configuration
public class RestClientConfig {

    @Bean
    public ThreadPoolTaskExecutor outboundHttpExecutor() {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(8);
        executor.setMaxPoolSize(16);
        executor.setQueueCapacity(200);
        executor.setThreadNamePrefix("outbound-http-");
        executor.setRejectedExecutionHandler(new ThreadPoolExecutor.CallerRunsPolicy());
        return executor;
    }

    @Bean
    public HttpClient outboundHttpClient(
            @Qualifier("outboundHttpExecutor") ThreadPoolTaskExecutor outboundHttpExecutor) {
        return HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .executor(outboundHttpExecutor)
                .build();
    }

    @Bean(name = "taskExecutor")
    public ThreadPoolTaskExecutor taskExecutor() {
        return executor("application-async-", 2, 4, 64);
    }

    @Bean(name = "healthCheckExecutor")
    public ThreadPoolTaskExecutor healthCheckExecutor() {
        return executor("llm-health-", 1, 1, 8);
    }

    @Bean(name = "healthEventExecutor")
    public ThreadPoolTaskExecutor healthEventExecutor() {
        return executor("llm-health-event-", 1, 1, 32);
    }

    @Bean
    public RestClient.Builder restClientBuilder(HttpClient outboundHttpClient) {
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(outboundHttpClient);
        factory.setReadTimeout(Duration.ofSeconds(120));

        return RestClient.builder()
                .requestFactory(factory);
    }

    /**
     * RestTemplate Bean — 供 WebSearchTool、HttpRequestTool 等使用
     */
    @Bean
    public RestTemplate restTemplate(HttpClient outboundHttpClient) {
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(outboundHttpClient);
        factory.setReadTimeout(Duration.ofSeconds(60));
        return new RestTemplate(factory);
    }

    private ThreadPoolTaskExecutor executor(String threadNamePrefix, int corePoolSize,
                                            int maxPoolSize, int queueCapacity) {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(corePoolSize);
        executor.setMaxPoolSize(maxPoolSize);
        executor.setQueueCapacity(queueCapacity);
        executor.setThreadNamePrefix(threadNamePrefix);
        executor.setRejectedExecutionHandler(new ThreadPoolExecutor.CallerRunsPolicy());
        return executor;
    }
}
