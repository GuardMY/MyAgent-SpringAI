package com.myagent.core.planner.impl;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.myagent.config.PlannerConfig;
import com.myagent.core.intent.IntentResult;
import com.myagent.core.llm.BaseLlmClient;
import com.myagent.core.llm.LlmClientFactory;
import com.myagent.core.llm.LlmParam;
import com.myagent.core.llm.LlmResponse;
import com.myagent.core.planner.SubTask;
import com.myagent.core.planner.TaskPlan;
import com.myagent.core.planner.TaskPlanner;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.*;
import java.util.stream.Collectors;

/**
 * 思维链(CoT)任务规划器
 *
 * 四阶段规划流程：
 * 1. 任务解析 → 2. 任务拆解 → 3. 迭代执行 → 4. 结果汇总
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class CoTPlanner implements TaskPlanner {

    private final LlmClientFactory llmClientFactory;
    private final PlannerConfig plannerConfig;
    private final ObjectMapper objectMapper = new ObjectMapper();

    private static final String COMPLEXITY_PROMPT = """
            分析以下用户请求的复杂程度，输出 simple、medium 或 complex。

            判断标准：
            - simple: 简单问答、闲聊、单一知识点查询 (1步完成)
            - medium: 需要2-3步分析、比较、解释的问题
            - complex: 需要多步骤深度分析、多维度比较、综合评估的任务

            只输出一个词：simple、medium 或 complex。

            用户请求：%s
            """;

    private static final String DECOMPOSE_PROMPT = """
            你是一个任务规划专家。请将以下用户请求拆解为可执行的有序子任务。

            要求：
            1. 每个子任务应该是可独立执行的步骤
            2. 子任务之间有序依赖关系
            3. 每个子任务有明确的输出目标
            4. 子任务数量控制在%d个以内

            请按以下JSON格式输出（不要输出其他内容）：
            {
              "executionStrategy": "sequential|parallel",
              "subTasks": [
                {
                  "id": "step-1",
                  "description": "子任务描述",
                  "dependencies": []
                }
              ]
            }

            用户请求：%s
            """;

    @Override
    public String assessComplexity(String userInput, IntentResult intentResult) {
        // 简单启发式判断
        if (userInput == null || userInput.isBlank()) {
            return "simple";
        }

        int length = userInput.length();
        if (length < 30 && !userInput.contains("分析") && !userInput.contains("比较")
                && !userInput.contains("总结") && !userInput.contains("规划")) {
            return "simple";
        }

        // 包含复杂关键词的用LLM评估
        if (length > 100 || userInput.contains("分析") || userInput.contains("比较")
                || userInput.contains("总结") || userInput.contains("方案")) {
            try {
                BaseLlmClient client = llmClientFactory.getDefaultClient();
                String prompt = String.format(COMPLEXITY_PROMPT, userInput);

                LlmResponse response = client.chatSync(LlmParam.builder()
                        .temperature(0.1)
                        .maxTokens(20)
                        .messages(List.of(Map.of("role", "user", "content", prompt)))
                        .build());

                if (response.isSuccess() && response.getContent() != null) {
                    String result = response.getContent().trim().toLowerCase();
                    if (result.contains("complex")) return "complex";
                    if (result.contains("medium")) return "medium";
                }
            } catch (Exception e) {
                log.warn("LLM complexity assessment failed", e);
            }
        }

        return "medium";
    }

    @Override
    public TaskPlan createPlan(String userInput, String context, IntentResult intentResult) {
        log.info("Creating plan for: {} (complexity assessment...)",
                userInput.substring(0, Math.min(50, userInput.length())));

        String complexity = assessComplexity(userInput, intentResult);

        // 简单任务：直接应答，不拆解
        if ("simple".equals(complexity)) {
            return TaskPlan.builder()
                    .id(UUID.randomUUID().toString())
                    .originalQuery(userInput)
                    .complexity("simple")
                    .executionStrategy("direct")
                    .subTasks(List.of(SubTask.builder()
                            .id("step-1")
                            .description("直接回答用户问题")
                            .dependencies(List.of())
                            .build()))
                    .status("created")
                    .build();
        }

        // 中等/复杂任务：LLM思维链拆解
        try {
            BaseLlmClient client = llmClientFactory.getDefaultClient();
            String prompt = String.format(DECOMPOSE_PROMPT,
                    plannerConfig.getMaxSubtasks(), userInput);

            if (context != null && !context.isBlank()) {
                prompt += "\n\n上下文信息：\n" + context;
            }

            LlmResponse response = client.chatSync(LlmParam.builder()
                    .temperature(0.3)
                    .maxTokens(2000)
                    .systemPrompt("你是一个任务规划专家。只输出JSON，不要有其他内容。")
                    .messages(List.of(Map.of("role", "user", "content", prompt)))
                    .build());

            if (response.isSuccess()) {
                return parsePlan(response.getContent(), userInput, complexity);
            }
        } catch (Exception e) {
            log.error("Task decomposition failed", e);
        }

        // Fallback: 创建单任务计划
        return TaskPlan.builder()
                .id(UUID.randomUUID().toString())
                .originalQuery(userInput)
                .complexity(complexity)
                .executionStrategy("sequential")
                .subTasks(List.of(SubTask.builder()
                        .id("step-1")
                        .description(userInput)
                        .dependencies(List.of())
                        .build()))
                .status("created")
                .build();
    }

    @Override
    public SubTask executeStep(SubTask subTask, String context) {
        log.info("Executing sub task: {}", subTask.getId());
        subTask.setStatus("running");

        long startTime = System.currentTimeMillis();

        try {
            // 子任务通过Agent的LLM调用执行
            // 这里只是标记状态，实际LLM调用由AgentService编排
            subTask.setStatus("success");
            subTask.setActualDurationMs(System.currentTimeMillis() - startTime);

            log.info("Sub task completed: {} ({}ms)", subTask.getId(), subTask.getActualDurationMs());
        } catch (Exception e) {
            subTask.setStatus("failed");
            subTask.setErrorMessage(e.getMessage());
            subTask.setActualDurationMs(System.currentTimeMillis() - startTime);
            log.error("Sub task failed: {} - {}", subTask.getId(), e.getMessage());
        }

        return subTask;
    }

    @Override
    public String aggregate(TaskPlan plan) {
        if (plan.getSubTasks() == null || plan.getSubTasks().isEmpty()) {
            return plan.getOriginalQuery();
        }

        List<SubTask> completedTasks = plan.getSubTasks().stream()
                .filter(t -> "success".equals(t.getStatus()))
                .collect(Collectors.toList());

        if (completedTasks.isEmpty()) {
            return "任务执行失败，未获取到有效结果。";
        }

        // 简单场景：合并所有子任务结果
        String aggregated = completedTasks.stream()
                .map(t -> {
                    String prefix = "【" + t.getId() + "】";
                    return t.getResult() != null ? prefix + "\n" + t.getResult() : prefix + " (无结果)";
                })
                .collect(Collectors.joining("\n\n"));

        // 对于复杂任务，可再次调用LLM生成汇总
        if ("complex".equals(plan.getComplexity()) && completedTasks.size() > 1) {
            try {
                return generateSummary(plan.getOriginalQuery(), aggregated);
            } catch (Exception e) {
                log.warn("LLM summary generation failed, using simple aggregation", e);
            }
        }

        return aggregated;
    }

    @Override
    public String getName() {
        return "CoTPlanner";
    }

    /**
     * 使用LLM生成汇总
     */
    private String generateSummary(String originalQuery, String subTaskResults) {
        BaseLlmClient client = llmClientFactory.getDefaultClient();

        String prompt = String.format("""
                请基于以下子任务执行结果，为原始问题生成一个完整、连贯的总结回答。

                原始问题：%s

                子任务执行结果：
                %s

                请生成一个清晰、有条理的综合回答：
                """, originalQuery, subTaskResults);

        LlmResponse response = client.chatSync(LlmParam.builder()
                .temperature(0.5)
                .maxTokens(2000)
                .messages(List.of(Map.of("role", "user", "content", prompt)))
                .build());

        return response.isSuccess() ? response.getContent() : subTaskResults;
    }

    @SuppressWarnings("unchecked")
    private TaskPlan parsePlan(String llmOutput, String originalQuery, String complexity) {
        try {
            String json = llmOutput.trim();
            if (json.startsWith("```")) {
                json = json.substring(json.indexOf("{"));
                json = json.substring(0, json.lastIndexOf("}") + 1);
            }

            Map<String, Object> parsed = objectMapper.readValue(json, Map.class);
            String executionStrategy = (String) parsed.getOrDefault("executionStrategy", "sequential");
            List<Map<String, Object>> subTaskMaps = (List<Map<String, Object>>) parsed.get("subTasks");

            List<SubTask> subTasks = new ArrayList<>();
            if (subTaskMaps != null) {
                for (Map<String, Object> taskMap : subTaskMaps) {
                    SubTask subTask = SubTask.builder()
                            .id((String) taskMap.getOrDefault("id", "step-" + (subTasks.size() + 1)))
                            .description((String) taskMap.getOrDefault("description", ""))
                            .dependencies((List<String>) taskMap.getOrDefault("dependencies", List.of()))
                            .build();
                    subTasks.add(subTask);
                }
            }

            return TaskPlan.builder()
                    .id(UUID.randomUUID().toString())
                    .originalQuery(originalQuery)
                    .complexity(complexity)
                    .executionStrategy(executionStrategy)
                    .subTasks(subTasks)
                    .status("created")
                    .build();
        } catch (JsonProcessingException e) {
            log.warn("Failed to parse plan JSON: {}", llmOutput);
            return TaskPlan.builder()
                    .id(UUID.randomUUID().toString())
                    .originalQuery(originalQuery)
                    .complexity(complexity)
                    .executionStrategy("sequential")
                    .subTasks(List.of(SubTask.builder()
                            .id("step-1")
                            .description(originalQuery)
                            .dependencies(List.of())
                            .build()))
                    .status("created")
                    .build();
        }
    }
}
