package com.myagent.service;

import com.myagent.config.SubAgentConfig;
import com.myagent.core.llm.BaseLlmClient;
import com.myagent.core.llm.LlmClientFactory;
import com.myagent.core.llm.LlmParam;
import com.myagent.core.llm.LlmResponse;
import com.myagent.core.llm.LlmResponse.TokenUsage;
import com.myagent.service.ToolCallingService.ToolCallingOptions;
import com.myagent.service.ToolCallingService.ToolCallingResult;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 子 Agent 编排 — 独立上下文的任务委派执行。
 *
 * 主 Agent 通过 run_subagent 工具把大任务交给子 Agent：
 * - 子 Agent 只拿到“任务 + 主 Agent 提炼的上下文”，看不到主会话完整历史；
 * - 子 Agent 有自己的工具调用循环和 token 预算；
 * - 回传主上下文的是压缩后的结果报告，而不是原始大段输出；
 * - 支持嵌套委派，默认最多 2 层（myagent.subagent.max-depth 可配置）；
 *   达到上限时 run_subagent 才从工具列表移除，防止无限制递归膨胀。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SubAgentService {

    private final LlmClientFactory llmClientFactory;
    private final ToolCallingService toolCallingService;
    private final SubAgentConfig config;

    public record SubAgentResult(String content, int toolCalls, long tokens,
                                 long durationMs, boolean compacted) {
    }

    private static final String SUB_AGENT_SYSTEM_PROMPT = """
            你是一个子 Agent，负责独立完成主 Agent 委派的任务。
            工作原则：
            1. 你的上下文只包含本任务和附加上下文，不要假设主对话中还有其他信息。
            2. 需要外部信息、计算或检索时，优先调用工具获取真实数据，不要编造。
            3. 在嵌套层级未达上限时，你可以调用 run_subagent 把更独立的大任务继续下放；
               不要做无意义的递归委派。
            4. 完成任务后，返回一份高信息密度的报告，包含：
               - 任务结论 / 关键结果
               - 重要数据、来源或证据（可验证的才写）
               - 未完成事项与建议的下一步
            5. 报告要简洁，只保留上一级 Agent 继续工作真正需要的信息，不要复述任务过程。
            """;

    private static final String COMPACT_PROMPT = """
            请把下面的子 Agent 工作成果压缩成高信息密度的报告（中文，不超过 600 字）：
            保留：任务结论、关键数据、可验证来源、未完成事项与下一步。
            去掉：过程描述、重复内容、寒暄语。

            工作成果：
            %s

            压缩后的报告：
            """;

    /** 当前调用线程的子 Agent 嵌套深度（0 = 主 Agent 上下文） */
    private static final ThreadLocal<Integer> DEPTH = ThreadLocal.withInitial(() -> 0);

    public SubAgentResult run(String task, String context, String requestedModel) {
        long start = System.currentTimeMillis();

        if (task == null || task.isBlank()) {
            throw new IllegalArgumentException("子任务内容不能为空");
        }

        int currentDepth = DEPTH.get();
        int level = currentDepth + 1;
        if (level > config.getMaxDepth()) {
            long duration = System.currentTimeMillis() - start;
            log.info("SubAgent nesting limit reached: level={}, maxDepth={}",
                    level, config.getMaxDepth());
            return new SubAgentResult(
                    "子 Agent 嵌套层级已达上限（" + config.getMaxDepth() + " 层），"
                            + "请基于已有信息直接完成任务，不要再继续委派。",
                    0, 0, duration, false);
        }

        BaseLlmClient client = resolveClient(requestedModel);
        String model = resolveModel(requestedModel, client);

        List<Map<String, String>> history = new ArrayList<>();
        if (context != null && !context.isBlank()) {
            String cappedContext = context.length() > config.getMaxContextChars()
                    ? context.substring(0, config.getMaxContextChars())
                    : context;
            history.add(Map.of(
                    "role", "system",
                    "content", "主 Agent 提供的任务附加上下文（可能经过提炼或截断）：\n" + cappedContext));
        }

        log.info("SubAgent started: level={}, maxDepth={}, model={}, taskChars={}, contextChars={}",
                level, config.getMaxDepth(), model, task.length(),
                context == null ? 0 : context.length());

        DEPTH.set(level);
        ToolCallingResult result;
        try {
            // 达到最大深度后不再暴露 run_subagent，天然阻止更深一层递归
            Set<String> excluded = level >= config.getMaxDepth()
                    ? Set.of("run_subagent")
                    : Set.of();
            if (toolCallingService.hasAvailableToolsExcept(excluded)) {
                result = toolCallingService.executeWithTools(
                        client, model, SUB_AGENT_SYSTEM_PROMPT, task, history,
                        new ToolCallingOptions(null, excluded));
            } else {
                result = plainChat(client, model, task, history);
            }
        } finally {
            DEPTH.set(currentDepth);
        }

        String raw = result.getFinalContent() != null ? result.getFinalContent() : "";
        boolean compacted = raw.length() > config.getMaxReportChars();
        String report = compacted ? compact(raw, client, model) : raw;
        long duration = System.currentTimeMillis() - start;

        log.info("SubAgent finished: duration={}ms, rawChars={}, reportChars={}, tools={}, tokens={}",
                duration, raw.length(), report.length(),
                result.getToolCallRecords() == null ? 0 : result.getToolCallRecords().size(),
                result.getTotalTokens());

        return new SubAgentResult(
                report,
                result.getToolCallRecords() == null ? 0 : result.getToolCallRecords().size(),
                result.getTotalTokens(),
                duration,
                compacted);
    }

    /** 无可用工具时的兜底：直接让子 Agent 基于任务回答 */
    private ToolCallingResult plainChat(BaseLlmClient client, String model,
                                        String task, List<Map<String, String>> history) {
        List<Map<String, String>> messages = new ArrayList<>(history);
        messages.add(Map.of("role", "user", "content", task));
        LlmParam param = LlmParam.builder()
                .model(model)
                .systemPrompt(SUB_AGENT_SYSTEM_PROMPT)
                .messages(messages)
                .temperature(0.3)
                .maxTokens(4096)
                .build();
        LlmResponse response = client.chatSync(param);
        long tokens = 0;
        TokenUsage usage = response.getTokenUsage();
        if (usage != null) {
            tokens = usage.getTotalTokens();
        }
        return ToolCallingResult.builder()
                .finalContent(response.isSuccess() && response.getContent() != null
                        ? response.getContent()
                        : "子 Agent 未能完成任务。")
                .totalTokens(tokens)
                .toolCallRecords(List.of())
                .durationMs(0)
                .success(response.isSuccess())
                .build();
    }

    private String compact(String raw, BaseLlmClient client, String model) {
        try {
            String prompt = String.format(COMPACT_PROMPT, raw);
            LlmParam param = LlmParam.builder()
                    .model(model)
                    .systemPrompt("你是一个上下文压缩器，只保留高信号信息。")
                    .messages(List.of(Map.of("role", "user", "content", prompt)))
                    .temperature(0.2)
                    .maxTokens(800)
                    .build();
            LlmResponse response = client.chatSync(param);
            if (response.isSuccess() && response.getContent() != null
                    && !response.getContent().isBlank()) {
                return response.getContent().trim();
            }
            log.warn("SubAgent compaction failed, using truncation: {}", response.getErrorMessage());
        } catch (Exception e) {
            log.warn("SubAgent compaction error, using truncation: {}", e.getMessage());
        }
        return raw.substring(0, Math.min(raw.length(), config.getMaxReportChars()))
                + "\n...[结果已截断，未完成压缩]";
    }

    private BaseLlmClient resolveClient(String requestedModel) {
        BaseLlmClient defaultClient = llmClientFactory.getDefaultClient();
        if (requestedModel == null || requestedModel.isBlank()) {
            return defaultClient;
        }
        if (requestedModel.equalsIgnoreCase(defaultClient.getProviderName())) {
            return defaultClient;
        }
        Map<String, BaseLlmClient> clients = llmClientFactory.getAllClients();
        return clients.entrySet().stream()
                .filter(entry -> entry.getKey().equalsIgnoreCase(requestedModel)
                        || entry.getValue().getProviderName().equalsIgnoreCase(requestedModel))
                .map(Map.Entry::getValue)
                .findFirst()
                .orElse(defaultClient);
    }

    private String resolveModel(String requestedModel, BaseLlmClient client) {
        if (requestedModel == null || requestedModel.isBlank()
                || requestedModel.equalsIgnoreCase(client.getProviderName())) {
            return client.getModelName();
        }
        return requestedModel;
    }
}
