package com.myagent.plugin.auth;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;

/**
 * Spring Security配置 — 预留扩展
 *
 * 安全策略：
 * - 所有API端点开放 (开发阶段)
 * - 后续开启JWT认证拦截
 * - 禁用CSRF (REST API)
 * - 无状态会话 (JWT)
 */
@Configuration
@EnableWebSecurity
public class SecurityConfig {

    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
        http
            // 禁用CSRF (REST API不需要)
            .csrf(csrf -> csrf.disable())

            // 无状态会话
            .sessionManagement(session ->
                session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))

            // 请求授权规则
            .authorizeHttpRequests(auth -> auth
                // 认证端点公开
                .requestMatchers("/api/auth/**").permitAll()
                // 预留: 管理端点需要ADMIN角色
                // .requestMatchers("/api/admin/**").hasRole("ADMIN")
                // 其他所有端点先开放 (后续逐步收紧)
                .anyRequest().permitAll()
            )

            // 预留: 添加JWT过滤器
            // .addFilterBefore(jwtAuthenticationFilter, UsernamePasswordAuthenticationFilter.class)
            ;

        return http.build();
    }

    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }
}
