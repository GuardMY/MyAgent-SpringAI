package com.myagent.config;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import redis.clients.jedis.DefaultJedisClientConfig;
import redis.clients.jedis.HostAndPort;
import redis.clients.jedis.JedisPooled;

/**
 * Jedis 客户端配置
 *
 * 用于 Redis Stack (RediSearch) 的向量索引操作。
 * Spring Data Redis 用于通用缓存，Jedis 用于 RediSearch 原生命令。
 */
@Slf4j
@Configuration
public class JedisConfig {

    @Value("${spring.data.redis.host:localhost}")
    private String host;

    @Value("${spring.data.redis.port:6379}")
    private int port;

    @Value("${spring.data.redis.password:}")
    private String password;

    @Value("${spring.data.redis.database:0}")
    private int database;

    @Bean
    public JedisPooled jedisPooled() {
        HostAndPort hostAndPort = new HostAndPort(host, port);

        DefaultJedisClientConfig.Builder builder = DefaultJedisClientConfig.builder()
                .database(database);

        if (password != null && !password.isBlank()) {
            builder.password(password);
        }

        JedisPooled jedis = new JedisPooled(hostAndPort, builder.build());
        log.info("JedisPooled: connected to {}:{}/{}", host, port, database);

        return jedis;
    }
}
