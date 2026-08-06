# 上下文管理与 LLM 缓存设计

本文档说明项目如何复刻主流 Agent 的上下文管理策略，并在请求构造上做缓存友好化。

## 1. 核心原则

上下文是有限资源，且边际收益递减（context rot）：上下文越长，模型准确召回信息的能力越差。
因此所有策略都围绕一个目标：**用最小的、高信号 token 集合达成任务**。

## 2. 三层上下文管理

### 2.1 Compaction（滚动摘要）

`ContextManager` 在上下文超过阈值时：

1. 先按“系统提示 + 长期记忆 + 滚动摘要 + 最近历史 + 当前消息”的优先级做保序裁剪；
2. 仍然超限时调用 LLM 把历史压缩为摘要，保留最近 4 条历史 + 当前消息；
3. 摘要写入 `SessionContextStore`（Redis，24 小时 TTL），下一轮直接复用，避免重复压缩。

与旧实现的区别：

- 不再按 role 重排消息，`U1,A1,U2,A2` 的顺序不会被破坏；
- 压缩只针对 history 与旧摘要，system/memory 前缀保持稳定；
- 摘要作为独立 system 块位于 memory 之后，记忆内容变化不会连带失效系统提示缓存。

### 2.2 Tool result clearing（工具结果清理 + 按需取回）

`ToolCallingService` 现在：

- 工具结果超过 `myagent.context.tool-result-max-chars`（默认 4000 字符）时，完整内容写入
  `ToolResultStore`（30 分钟 TTL），上下文只保留预览 + `result_id`；
- 模型需要细节时调用新增工具 `tool_result_lookup` 按需取回，支持 `max_chars` 控制；
- 工具调用对话超过 `conversation-token-budget`（默认 32000 tokens）时，从最旧开始把
  tool 结果替换为占位符，始终保留最近 `keep-last-tool-results`（默认 2）条；
- 被清理的结果未过期时仍可重新取回，等价于 Anthropic 的 tool-result clearing。

### 2.3 子 Agent（独立上下文）

新增工具 `run_subagent`（`SubAgentTool` → `SubAgentService`）：

- 主 Agent 只传 `task` + 提炼后的 `context`，子 Agent 看不到主会话完整历史；
- 子 Agent 有自己的工具调用循环与 token 预算；
- 支持嵌套委派：默认最多 2 层（主 Agent 为第 0 层），
  `MYAGENT_SUBAGENT_MAX_DEPTH` 环境变量可调整；达到上限时 `run_subagent`
  才从工具列表移除，防止无限制递归膨胀；
- 结果超过 `myagent.subagent.max-report-chars`（默认 3000 字符）时先由 LLM 压缩再回传；
- 大文件阅读、多步调研等重上下文任务可以委派出去，主上下文只接收高信号报告。

## 3. LLM 缓存优化

缓存命中依赖**精确前缀匹配**，因此消息构造遵循：

稳定前缀在前：系统提示 → 长期记忆 → 滚动摘要；动态内容在后：历史 → 当前消息。

具体实现：

- `ContextMessage.cacheBreakpoint`：系统提示与长期记忆标记为断点；`AgentService` 把标记
  透传到消息 map，`OpenAiLlmClient` 在 GPT-5.6+ 模型上渲染为
  `prompt_cache_breakpoint` 内容块；
- `ContextResult.cacheKey`：按 `userId + model + systemPrompt 版本` 生成稳定的
  `prompt_cache_key`，跨会话复用同一前缀时路由到同一缓存；
- 只有官方 OpenAI 端点（`api.openai.com` / `api.openai.org`）会实际发送缓存参数，
  DeepSeek / DashScope / Ollama 等兼容端点不会收到这些字段；
- DashScope / Ollama 客户端新增消息清洗，`cache_breakpoint`、`result_id` 等内部字段
  不会泄漏到请求体；
- 响应解析采集 `cached_tokens` / `cache_write_tokens`，计入
  `ChatResponse.TokenUsageInfo` 与 `TokenStatisticsService`（`total_cached_tokens`），
  便于观察实际命中率。

## 4. 配置

```yaml
myagent:
  context:
    tool-result-max-chars: 4000      # 大结果暂存阈值
    tool-result-preview-chars: 1500  # 上下文中的预览长度
    conversation-token-budget: 32000 # 工具对话清理水位
    keep-last-tool-results: 2        # 清理时保留的最近结果数
    prompt-cache-enabled: true       # 是否生成 prompt_cache_key
  subagent:
    enabled: true
    max-depth: 2              # 环境变量 MYAGENT_SUBAGENT_MAX_DEPTH 可覆盖
    max-report-chars: 3000           # 回传主上下文前的报告上限
    max-context-chars: 12000         # 主 Agent 可传的附加上下文上限
```

## 5. 已知边界

- `SessionContextStore` 与 `ToolResultStore` 以 Redis 为共享事实源
  （key 前缀 `myagent:context:summary:*` / `myagent:toolresult:*`，
  摘要 TTL 24 小时、工具结果 TTL 30 分钟）；Redis 不可用时降级到 JVM 内存并告警，
  此时多实例间不共享、重启会丢失。
- 流式最终回答轮暂不采集缓存命中（`chatStream` 不返回 usage），
  同步决策轮与同步普通对话会正常采集。
