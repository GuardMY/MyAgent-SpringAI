package com.myagent;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.TestPropertySource;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 启动期冒烟测试：防止 ToolRegistry / SubAgentTool / SubAgentService /
 * ToolCallingService 之间的循环依赖再次出现。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@TestPropertySource(properties = {
        "spring.datasource.url=jdbc:h2:mem:smoke;MODE=MySQL;DB_CLOSE_DELAY=-1",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "spring.sql.init.mode=never",
        "spring.data.redis.repositories.enabled=false",
        "spring.main.allow-circular-references=false"
})
class ApplicationContextSmokeTest {

    @Test
    void contextLoads() {
        assertThat(true).isTrue();
    }
}
