package com.myagent.plugin.tool.impl;

import com.myagent.config.CodeExecutorConfig;
import com.myagent.plugin.tool.ToolDefinition;
import com.myagent.plugin.tool.ToolExecutor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;

/**
 * 代码执行沙箱工具 — 对标 ChatGPT Code Interpreter / Coze 代码节点
 *
 * 在隔离环境中安全执行 Python/JavaScript 代码。
 *
 * 两种执行模式：
 * - docker: Docker 容器沙箱（生产环境推荐，对标 ChatGPT 的沙箱隔离）
 * - process: 本地进程 + 代码安全检查（开发环境）
 *
 * 安全措施（对标主流实现）：
 * - 代码关键词黑名单过滤
 * - 执行超时强制终止
 * - 输出大小限制
 * - Docker 模式：内存/CPU 限制、网络隔离
 */
@Slf4j
@Component
public class CodeExecutorTool implements ToolExecutor {

    private final CodeExecutorConfig config;
    private final ExecutorService executor = Executors.newCachedThreadPool();

    private static final String NAME = "code_executor";

    public CodeExecutorTool(CodeExecutorConfig config) {
        this.config = config;
    }

    @Override
    public ToolResult execute(Map<String, Object> parameters) {
        long start = System.currentTimeMillis();
        String code = (String) parameters.getOrDefault("code", "");
        String language = ((String) parameters.getOrDefault("language", "python")).toLowerCase();

        if (code == null || code.isBlank()) {
            return ToolResult.fail("代码不能为空", System.currentTimeMillis() - start);
        }

        if (!config.getAllowedLanguages().contains(language)) {
            return ToolResult.fail("不支持的语言: " + language + " (允许: " + config.getAllowedLanguages() + ")",
                    System.currentTimeMillis() - start);
        }

        // 安全检查
        String blocked = checkBlockedKeywords(code);
        if (blocked != null) {
            return ToolResult.fail("代码包含禁止的关键词/模块: " + blocked,
                    System.currentTimeMillis() - start);
        }

        try {
            ExecutionResult result;
            if ("docker".equals(config.getMode())) {
                result = executeInDocker(code, language);
            } else {
                result = executeInProcess(code, language);
            }

            long duration = System.currentTimeMillis() - start;
            String output = formatOutput(result, duration);
            return ToolResult.ok(output, duration);

        } catch (TimeoutException e) {
            return ToolResult.fail("代码执行超时 (" + config.getExecutionTimeout() / 1000 + "s)",
                    System.currentTimeMillis() - start);
        } catch (Exception e) {
            log.error("Code execution failed", e);
            return ToolResult.fail("代码执行失败: " + e.getMessage(),
                    System.currentTimeMillis() - start);
        }
    }

    /**
     * Docker 容器沙箱执行 — 对标 ChatGPT Code Interpreter 的隔离级别
     */
    private ExecutionResult executeInDocker(String code, String language) throws Exception {
        String image = switch (language) {
            case "python" -> config.getDockerImage();
            case "javascript" -> "node:22-alpine3.23";
            default -> throw new IllegalArgumentException("Unsupported language: " + language);
        };

        Path tmpDir = Files.createTempDirectory("code-exec-");
        Path codeFile = tmpDir.resolve(language.equals("python") ? "script.py" : "script.js");
        Files.writeString(codeFile, code);

        List<String> cmd = new ArrayList<>(List.of(
                "docker", "run", "--rm",
                "--memory=" + config.getMemoryLimitMb() + "m",
                "--cpu-shares=" + config.getCpuLimit(),
                "--network=none",
                "-v", tmpDir.toAbsolutePath() + ":/code:ro",
                "-w", "/code",
                image
        ));

        if ("python".equals(language)) {
            cmd.addAll(List.of("python", "-c", code));
        } else {
            cmd.addAll(List.of("node", "-e", code));
        }

        return runCommand(cmd);
    }

    /**
     * 本地进程执行 — 带安全检查
     */
    private ExecutionResult executeInProcess(String code, String language) throws Exception {
        Path tmpDir = Path.of(config.getWorkDir());
        Files.createDirectories(tmpDir);
        Path codeFile = Files.createTempFile(tmpDir, "script-", language.equals("python") ? ".py" : ".js");
        Files.writeString(codeFile, code);

        List<String> cmd = new ArrayList<>();
        if ("python".equals(language)) {
            cmd.addAll(List.of("python3", codeFile.toString()));
        } else if ("javascript".equals(language)) {
            cmd.addAll(List.of("node", codeFile.toString()));
        }

        try {
            return runCommand(cmd);
        } finally {
            try { Files.deleteIfExists(codeFile); } catch (IOException ignored) {}
        }
    }

    private ExecutionResult runCommand(List<String> cmd) throws Exception {
        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.redirectErrorStream(true);

        Process process = pb.start();
        Future<ExecutionResult> future = executor.submit(() -> {
            try {
                String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
                int exitCode = process.waitFor();

                if (output.length() > config.getMaxOutputSize()) {
                    output = output.substring(0, config.getMaxOutputSize())
                            + "\n\n[输出已截断，原大小: " + output.length() + " bytes]";
                }
                return new ExecutionResult(exitCode, output.trim());
            } catch (Exception e) {
                return new ExecutionResult(-1, "执行异常: " + e.getMessage());
            }
        });

        try {
            return future.get(config.getExecutionTimeout(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            process.destroyForcibly();
            future.cancel(true);
            throw e;
        }
    }

    /**
     * 检查代码中是否包含禁止的关键词
     */
    private String checkBlockedKeywords(String code) {
        String lower = code.toLowerCase();
        for (String keyword : config.getBlockedKeywords()) {
            if (lower.contains(keyword.toLowerCase())) {
                return keyword;
            }
        }
        return null;
    }

    private String formatOutput(ExecutionResult result, long durationMs) {
        StringBuilder sb = new StringBuilder();
        if (result.exitCode() == 0) {
            sb.append("✅ 代码执行成功");
        } else {
            sb.append("❌ 代码执行异常 (exit code: ").append(result.exitCode()).append(")");
        }
        sb.append(" | 耗时: ").append(durationMs).append("ms\n\n");
        sb.append("```\n");
        sb.append(result.output().isEmpty() ? "(无输出)" : result.output());
        sb.append("\n```");
        return sb.toString();
    }

    @Override
    public ValidationResult validate(Map<String, Object> parameters) {
        String code = (String) parameters.getOrDefault("code", "");
        if (code.isBlank()) {
            return ValidationResult.fail("参数 code (代码内容) 不能为空");
        }
        String language = (String) parameters.getOrDefault("language", "python");
        if (!config.getAllowedLanguages().contains(language.toLowerCase())) {
            return ValidationResult.fail("不支持的语言: " + language);
        }
        return ValidationResult.ok();
    }

    @Override
    public ToolDefinition getDefinition() {
        return ToolDefinition.builder()
                .name(NAME)
                .description("""
                        代码执行沙箱：在安全隔离环境中执行 Python 或 JavaScript 代码。
                        适用于：
                        - 数据分析、统计计算、图表数据准备
                        - 数学运算（比 LLM 更精确）
                        - 数据处理、格式转换
                        - 文本处理、正则表达式验证

                        安全限制：
                        - 代码在沙箱中执行，无法访问网络
                        - 禁止文件系统和系统调用
                        - 执行超时限制 30 秒
                        - 输出限制 100KB""")
                .parametersSchema(Map.of(
                        "type", "object",
                        "properties", Map.of(
                                "code", Map.of("type", "string", "description", "要执行的代码内容"),
                                "language", Map.of("type", "string", "description", "编程语言", "enum", config.getAllowedLanguages())
                        ),
                        "required", List.of("code", "language")
                ))
                .category("function")
                .requireAuth(false)
                .requiresApproval(true)
                .enabled(false)
                .timeout(config.getExecutionTimeout() + 5000)
                .build();
    }

    @Override
    public String getName() {
        return NAME;
    }

    private record ExecutionResult(int exitCode, String output) {}
}
