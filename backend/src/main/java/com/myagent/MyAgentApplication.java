package com.myagent;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableAsync;

/**
 * MyAgent Spring AI — 可扩展智能Agent系统
 */
@SpringBootApplication
@EnableAsync
@MapperScan("com.myagent.dao.mapper")
public class MyAgentApplication {

    public static void main(String[] args) {
        SpringApplication.run(MyAgentApplication.class, args);
    }
}
