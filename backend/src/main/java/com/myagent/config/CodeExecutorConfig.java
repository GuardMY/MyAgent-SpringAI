package com.myagent.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;

import java.util.List;

/**
 * 代码执行沙箱配置 — 对标 ChatGPT Code Interpreter / Coze 代码节点
 *
 * 支持两种执行模式:
 * - docker: Docker 容器沙箱 (生产环境推荐, 强隔离)
 * - process: 本地进程执行 (开发环境, 需信任代码)
 */
@Data
@Configuration
@ConfigurationProperties(prefix = "myagent.tool.code-executor")
public class CodeExecutorConfig {

    /** 执行模式: docker | process */
    private String mode = "process";

    /** Docker 镜像名 (mode=docker 时使用) */
    private String dockerImage = "python:3.12-slim";

    /** 容器内存限制 */
    private long memoryLimitMb = 256;

    /** 容器 CPU 限制 (CPU shares) */
    private int cpuLimit = 512;

    /** 代码执行超时(ms) */
    private long executionTimeout = 30000;

    /** 输出最大长度(bytes) */
    private int maxOutputSize = 1024 * 100;

    /** 允许的编程语言 */
    private List<String> allowedLanguages = List.of("python", "javascript");

    /** 禁止的 Python 模块/关键字 (安全沙箱补充) */
    private List<String> blockedKeywords = List.of(
            "os.system", "subprocess", "__import__", "eval(", "exec(",
            "open(", "shutil", "socket", "http", "urllib", "requests"
    );

    /** 工作目录 (mode=process) */
    private String workDir = "/tmp/myagent-code-executor";
}
