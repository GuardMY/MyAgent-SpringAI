# 一轮对话的完整内部流程

> 本文以 **一次流式对话 + 工具调用 + 知识库 RAG 检索** 为例，按真实代码执行顺序说明一轮对话内部发生了什么。所有代码链接都指向当前仓库中的具体实现。

## 0. 可点击方法流程图（前端发起的一次流式对话）

下图中的编号对应下方的“主链跳转”。`Mermaid` 渲染器支持链接时可直接点击节点；若当前 Markdown 预览器禁用了图内链接，使用主链跳转中的同名链接，二者指向同一方法。

```mermaid
flowchart TD
    FE[1 前端创建占位消息并发起 SSE]
    API[2 解析 SSE 事件]
    AUTH[3 JWT 认证]
    CTRL[4 创建或校验会话，保存用户消息]
    AGENT[5 读取历史、构建上下文、选择模型]
    TOOLS{6 有可用工具？}
    DIRECT[7a 直接调用模型真流式]
    ROUTE[7b 路由候选工具]
    DECIDE[8 工具决策轮]
    EXEC[9 执行工具并追加结果]
    ANSWER[10 最终回答真流式]
    SSE[11 转为 SSE 并实时写出]
    SAVE[12 保存 assistant 消息与工具记录]
    UI[13 前端固化消息气泡]

    FE --> API --> AUTH --> CTRL --> AGENT --> TOOLS
    TOOLS -- 否 --> DIRECT --> SSE
    TOOLS -- 是 --> ROUTE --> DECIDE
    DECIDE -- 请求工具 --> EXEC --> DECIDE
    DECIDE -- 无工具调用或达到限制 --> ANSWER --> SSE
    SSE --> SAVE
    SSE --> UI

    click FE href "../frontend/src/composables/useChat.ts#L275" "doSendStream"
    click API href "../frontend/src/api/chat.ts#L167" "streamMessage"
    click AUTH href "../backend/src/main/java/com/myagent/plugin/auth/JwtAuthenticationFilter.java#L51" "JwtAuthenticationFilter.doFilterInternal"
    click CTRL href "../backend/src/main/java/com/myagent/controller/ChatController.java#L111" "ChatController.sendMessageStream"
    click AGENT href "../backend/src/main/java/com/myagent/service/AgentService.java#L207" "AgentService.processChatStream"
    click DIRECT href "../backend/src/main/java/com/myagent/core/llm/impl/OpenAiLlmClient.java#L110" "OpenAiLlmClient.chatStream"
    click ROUTE href "../backend/src/main/java/com/myagent/service/ToolCallingService.java#L531" "ToolCallingService.executeWithToolsStream"
    click DECIDE href "../backend/src/main/java/com/myagent/service/ToolCallingService.java#L577" "ToolCallingService.runToolRound"
    click EXEC href "../backend/src/main/java/com/myagent/plugin/tool/ToolRegistry.java#L97" "ToolRegistry.executeTool"
    click ANSWER href "../backend/src/main/java/com/myagent/service/ToolCallingService.java#L919" "ToolCallingService.finalAnswerFlux"
    click SSE href "../backend/src/main/java/com/myagent/controller/ChatController.java#L152" "ChatController contentEvents"
    click SAVE href "../backend/src/main/java/com/myagent/controller/ChatController.java#L274" "ChatController.persistStreamedMessage"
    click UI href "../frontend/src/composables/useChat.ts#L392" "doSendStream completion callback"
```

### 主链跳转

> 这一段是流程图的可访问版本：每个方法名均为可点击链接，按箭头从左到右阅读即可。

[1. `doSendStream`](../frontend/src/composables/useChat.ts#L275)
→ [2. `streamMessage`](../frontend/src/api/chat.ts#L167)
→ `POST /api/chat/stream`
→ [3. `JwtAuthenticationFilter.doFilterInternal`](../backend/src/main/java/com/myagent/plugin/auth/JwtAuthenticationFilter.java#L51)
→ [4. `ChatController.sendMessageStream`](../backend/src/main/java/com/myagent/controller/ChatController.java#L111)
→ [4.1 `ChatService.createSession`（新会话时）](../backend/src/main/java/com/myagent/service/ChatService.java#L37) / [4.2 `ChatService.saveMessage`（用户消息）](../backend/src/main/java/com/myagent/service/ChatService.java#L81)
→ [5. `AgentService.processChatStream`](../backend/src/main/java/com/myagent/service/AgentService.java#L207)
→ [5.1 `AgentService.loadHistory`](../backend/src/main/java/com/myagent/service/AgentService.java#L493)
→ [5.2 `ContextManager.buildContext`](../backend/src/main/java/com/myagent/core/context/ContextManager.java#L64)
→ **分支 A / B**

| 分支 | 后续方法（均可点击） | 何时进入 |
| --- | --- | --- |
| A：无工具 | [`OpenAiLlmClient.chatStream`](../backend/src/main/java/com/myagent/core/llm/impl/OpenAiLlmClient.java#L110) → 返回正文 chunk | 没有已启用且可执行的工具 |
| B：工具编排 | [`ToolCallingService.executeWithToolsStream`](../backend/src/main/java/com/myagent/service/ToolCallingService.java#L531) → [`routeTools`](../backend/src/main/java/com/myagent/service/ToolCallingService.java#L977) → [`runToolRound`](../backend/src/main/java/com/myagent/service/ToolCallingService.java#L577) | 存在可用工具 |
| B.1：模型要求工具 | [`ToolRegistry.executeTool`](../backend/src/main/java/com/myagent/plugin/tool/ToolRegistry.java#L97) → 将 `role=tool` 结果追加到本轮 `conversation` → 回到 `runToolRound` | 决策轮返回 `tool_calls` |
| B.2：模型给出回答 | [`finalAnswerFlux`](../backend/src/main/java/com/myagent/service/ToolCallingService.java#L919) → [`OpenAiLlmClient.chatStream`](../backend/src/main/java/com/myagent/core/llm/impl/OpenAiLlmClient.java#L110) | 决策轮无工具调用，或达到工具轮次、执行次数、重复调用、失败、超时或 token 预算限制 |

两条分支汇合后：

[11. `ChatController.sendMessageStream` 的 `contentEvents` 映射](../backend/src/main/java/com/myagent/controller/ChatController.java#L152)
→ SSE `session` / `tool_call` / `status` / `tool_result` / `reasoning` / `content` / `complete`
→ [12. `ChatController.persistStreamedMessage`](../backend/src/main/java/com/myagent/controller/ChatController.java#L274)
→ [`ChatService.saveMessage`](../backend/src/main/java/com/myagent/service/ChatService.java#L81) + [`ChatService.saveToolCallRecords`](../backend/src/main/java/com/myagent/service/ChatService.java#L105)
→ [13. `doSendStream` 的完成回调和消息固化](../frontend/src/composables/useChat.ts#L392)

### 读图要点

1. `ChatController` 在调用 Agent **之前**就创建/校验会话并保存用户消息。因此 `loadHistory` 会移除与当前提问相同的最后一条记录，再由 `buildContext` 以 `latest` 身份放入上下文，避免当前问题重复。
2. 工具模式并不是每个 token 都先经过工具。模型先同步完成一轮“是否调用工具”的决策；只有最终回答轮走 `chatStream`，所以正文仍可按 chunk 推送给前端。
3. `ChatController` 同时是 SSE 协议适配层和持久化边界：它将内部的文本、思考前缀和工具事件转成 JSON SSE，并在完成、错误或客户端取消时保存已积累的 assistant 内容和已完成工具调用。

## 1. 总览：一次流式对话的时间线

```mermaid
sequenceDiagram
    participant FE as 前端 useChat
    participant C as ChatController
    participant A as AgentService
    participant M as MemoryManager
    participant X as ContextManager
    participant T as ToolCallingService
    participant L as OpenAiLlmClient
    participant R as ToolRegistry
    participant K as KbSearchTool
    participant V as RagService / Qdrant

    FE->>C: POST /api/chat/stream {message, model}
    C->>C: 创建/校验会话，保存 user 消息到 chat_message
    C->>A: processChatStream(sessionId, userId, message, model)
    A->>M: loadConversationHistory()（读取 MySQL 会话历史）
    A->>X: buildContext(system, history, latest, model)
    X->>M: loadLongTermMemories(userId)
    A->>T: executeWithToolsStream(...)

    loop 工具决策轮（最多 5 轮）
        T->>L: chatSync(带 tools 的决策请求)
        L-->>T: finish_reason=tool_calls
        T->>FE: SSE tool_call / status
        T->>R: executeTool(kb_search, args)
        R->>K: validate + execute
        K->>V: RagService.search / hybridSearch
        V->>V: embed(query) → 向量检索 → 格式化
        V-->>K: 相关文档片段
        K-->>R: ToolResult
        R-->>T: ToolResult
        T->>FE: SSE tool_result
        T->>T: 将 tool 结果追加进 conversation
    end

    T->>L: chatStream(最终回答轮，不带 tools)
    L-->>T: 推理/正文增量
    T->>FE: SSE reasoning / content
    C->>FE: SSE complete
    C->>C: 保存 assistant 消息 + reasoning/toolCalls 元数据
```

## 2. 入口与预处理

### 2.1 请求进入与认证

前端通过 `fetch('/api/chat/stream')` 发送 SSE 请求，携带 Bearer Token：

- [JwtAuthenticationFilter](../backend/src/main/java/com/myagent/plugin/auth/JwtAuthenticationFilter.java#L51) 校验 JWT，建立 `SecurityContext`。流式响应存在 async dispatch，所以该过滤器特意不跳过异步分发。
- [RequestLoggingFilter](../backend/src/main/java/com/myagent/common/filter/RequestLoggingFilter.java#L32) 记录请求耗时；对 `/chat/stream` 不做响应体缓存，避免破坏 SSE。

### 2.2 会话创建/复用与用户消息落库

[ChatController.sendMessageStream](../backend/src/main/java/com/myagent/controller/ChatController.java#L110)：

1. 如果没有 `sessionId`，调用 [ChatService.createSession](../backend/src/main/java/com/myagent/service/ChatService.java#L31) 新建 `chat_session`；否则校验会话归属。
2. 调用 [ChatService.saveMessage](../backend/src/main/java/com/myagent/service/ChatService.java#L67) 把用户消息写入 `chat_message`。这条记录就是“短期记忆”的事实来源。
3. 进入 [AgentService.processChatStream](../backend/src/main/java/com/myagent/service/AgentService.java#L181)。

## 3. 记忆与上下文组装

### 3.1 读取会话历史（短期记忆）

[AgentService.loadHistory](../backend/src/main/java/com/myagent/service/AgentService.java#L391) 调用 [MemoryManager.loadConversationHistory](../backend/src/main/java/com/myagent/core/memory/MemoryManager.java#L46)，最终由 [ShortTermMemory.recall](../backend/src/main/java/com/myagent/core/memory/impl/ShortTermMemory.java#L48) 从 `chat_message` 倒序取最近消息，按 token 预算截断后反转成正序。

> 注意：ChatController 已经保存了本轮用户消息，`loadHistory` 会把最后一条与当前消息相同的最新行去掉，避免上下文里出现重复用户问题。

### 3.2 组装上下文

[ContextManager.buildContext](../backend/src/main/java/com/myagent/core/context/ContextManager.java#L58) 按以下顺序组装：

| 顺序 | 内容 | 优先级 | 来源 |
| --- | --- | --- | --- |
| 1 | 默认系统提示词 | 100 | `system_prompt` |
| 2 | 长期记忆（按记忆权重排序） | 80 | `memory` |
| 3 | 会话历史 | 50 | `history` |
| 4 | 当前用户消息 | 90 | `latest` |

长期记忆由 [MemoryManager.loadLongTermMemories](../backend/src/main/java/com/myagent/core/memory/MemoryManager.java#L53) 加载，再通过 [MemoryManager.formatAsContext](../backend/src/main/java/com/myagent/core/memory/MemoryManager.java#L134) 格式化为 `## 相关记忆` 文本。

当 Token 占用超过 `compressionThreshold`（默认 0.8）时：

1. [optimizeContext](../backend/src/main/java/com/myagent/core/context/ContextManager.java#L146) 按优先级裁剪并去重；
2. 仍超限则 [compressHistory](../backend/src/main/java/com/myagent/core/context/ContextManager.java#L201) 调用 [ContextCompressor.compress](../backend/src/main/java/com/myagent/core/context/ContextCompressor.java#L46)，用一次额外的 LLM 摘要请求生成压缩摘要。

## 4. LLM 调用与工具编排

### 4.1 两条路径的判定

[AgentService.processChatStream](../backend/src/main/java/com/myagent/service/AgentService.java#L198) 判断 `toolCallingService.hasAvailableTools()`：

- 没有可用工具：直接走 [OpenAiLlmClient.chatStream](../backend/src/main/java/com/myagent/core/llm/impl/OpenAiLlmClient.java#L87) 的真流式普通对话；
- 有可用工具：走 [ToolCallingService.executeWithToolsStream](../backend/src/main/java/com/myagent/service/ToolCallingService.java#L381) 的“决策轮 + 最终回答轮”编排。

同时，[AgentService.processChatStream](../backend/src/main/java/com/myagent/service/AgentService.java#L199) 会把本轮用户消息写入 JVM 级 `InstantMemory`；流式正文结束后在 `doOnComplete` 里写入 assistant 的完整内容到 `InstantMemory`。数据库持久化仍由 ChatController 负责，避免双写不一致。

### 4.2 决策轮 LLM 请求（输入示例）

[ToolCallingService.runToolRound](../backend/src/main/java/com/myagent/service/ToolCallingService.java#L411) 构造 `LlmParam`，[OpenAiLlmClient.buildRequestBody](../backend/src/main/java/com/myagent/core/llm/impl/OpenAiLlmClient.java#L253) 把它转成 OpenAI 兼容请求：

```json
POST /v1/chat/completions
{
  "model": "gpt-4o",
  "temperature": 0.7,
  "max_tokens": 4096,
  "stream": false,
  "messages": [
    {
      "role": "system",
      "content": "你是一个智能助手，可以回答问题、提供建议、帮助用户完成任务。……当需要获取最新信息、执行计算或调用外部服务时，优先使用工具，不要编造答案……"
    },
    {
      "role": "system",
      "content": "## 相关记忆\n- 用户所在部门是研发部\n- 用户关注公司年假与调休政策"
    },
    {
      "role": "user",
      "content": "我们公司年假怎么休？查一下知识库里的制度。"
    }
  ],
  "tools": [
    {
      "type": "function",
      "function": {
        "name": "kb_search",
        "description": "知识库检索工具：从企业私有知识库中搜索相关文档。……",
        "parameters": {
          "type": "object",
          "properties": {
            "query": { "type": "string", "description": "检索查询文本" },
            "topK": { "type": "integer", "description": "返回结果数量，默认5" },
            "mode": { "type": "string", "enum": ["semantic", "hybrid"] },
            "keyword": { "type": "string", "description": "混合检索关键词" }
          },
          "required": ["query"]
        }
      }
    },
    {
      "type": "function",
      "function": {
        "name": "web_search",
        "description": "网络搜索工具：搜索互联网获取最新信息。……",
        "parameters": {
          "type": "object",
          "properties": {
            "query": { "type": "string", "description": "搜索关键词" },
            "count": { "type": "integer", "description": "返回结果数量" }
          },
          "required": ["query"]
        }
      }
    }
  ],
  "tool_choice": "auto"
}
```

实际请求会携带所有已启用且有执行器的工具。工具定义由 [ToolCallingService.toOpenAiToolFormat](../backend/src/main/java/com/myagent/service/ToolCallingService.java#L834) 从 `ToolDefinition` 转换生成，具体 schema 见 [KbSearchTool.getDefinition](../backend/src/main/java/com/myagent/plugin/tool/impl/KbSearchTool.java#L80) 和 [WebSearchTool.getDefinition](../backend/src/main/java/com/myagent/plugin/tool/impl/WebSearchTool.java#L550)。

### 4.3 决策轮 LLM 响应（输出示例）

```json
{
  "choices": [
    {
      "index": 0,
      "message": {
        "role": "assistant",
        "content": null,
        "tool_calls": [
          {
            "id": "call_ab12cd34",
            "type": "function",
            "function": {
              "name": "kb_search",
              "arguments": "{\"query\":\"公司年假制度\",\"topK\":5,\"mode\":\"hybrid\",\"keyword\":\"年假\"}"
            }
          }
        ]
      },
      "finish_reason": "tool_calls"
    }
  ],
  "usage": {
    "prompt_tokens": 842,
    "completion_tokens": 48,
    "total_tokens": 890
  }
}
```

解析逻辑在 [OpenAiLlmClient.parseResponse](../backend/src/main/java/com/myagent/core/llm/impl/OpenAiLlmClient.java#L365)。

### 4.4 工具调用执行

拿到 `tool_calls` 后，[ToolCallingService](../backend/src/main/java/com/myagent/service/ToolCallingService.java#L500)：

1. 先把 assistant 的 `tool_calls` 追加进 `conversation`；
2. 对每个调用发出 SSE 事件 `tool_call` 和 `status`；
3. 通过 [ToolRegistry.executeTool](../backend/src/main/java/com/myagent/plugin/tool/ToolRegistry.java#L97) 执行：
   - [ToolInvocationLogger.tryAcquire](../backend/src/main/java/com/myagent/plugin/tool/ToolInvocationLogger.java#L42) 做限流（默认每工具 100 QPS）；
   - 执行器 `validate` 校验参数；
   - 执行器 `execute` 真正执行；
   - 记录成功/失败统计；
4. 把 `role=tool` 的结果消息追加进 `conversation`（[appendToolResultMessage](../backend/src/main/java/com/myagent/service/ToolCallingService.java#L771)）；
5. 发出 SSE 事件 `tool_result`；
6. 进入下一轮，让 LLM 基于工具结果继续决策或直接回答。

工具编排的安全阀全部在 [ToolCallingService](../backend/src/main/java/com/myagent/service/ToolCallingService.java#L49)：

| 限制 | 默认值 |
| --- | --- |
| 最大工具轮次 | 5 |
| 单请求最大实际执行工具数 | 3 |
| 相同调用序列连续出现上限 | 2 |
| 连续工具失败上限 | 3 |

### 4.5 RAG 动作详解

上面的例子调用 `kb_search`，实际 RAG 链路如下：

1. [KbSearchTool.execute](../backend/src/main/java/com/myagent/plugin/tool/impl/KbSearchTool.java#L31) 读取 `query/topK/mode/keyword/filters`，`validate` 保证 query 非空；
   若开启查询侧优化，先用 [QueryPreprocessor](../backend/src/main/java/com/myagent/plugin/rag/QueryPreprocessor.java) 做 LLM 改写/拆解，
   多子查询结果经 [RrfFusion](../backend/src/main/java/com/myagent/plugin/rag/RrfFusion.java) 融合。
2. [RagService.search](../backend/src/main/java/com/myagent/plugin/rag/RagService.java#L153)（或 [hybridSearch](../backend/src/main/java/com/myagent/plugin/rag/RagService.java#L214)）：
   - 检查 EmbeddingService / VectorStore 是否就绪；
   - 通过 [resolveSimilarityThreshold](../backend/src/main/java/com/myagent/plugin/rag/RagService.java#L242) 取默认相似度阈值（0.7）；
   - [cachedSearch](../backend/src/main/java/com/myagent/plugin/rag/RagService.java#L273) 先查 Redis `ragSearch` 缓存（1 分钟），缓存键包含语料版本、向量库、模型、用户作用域、query hash、阈值；
   - [SpringAiEmbeddingService.embed](../backend/src/main/java/com/myagent/plugin/rag/impl/SpringAiEmbeddingService.java#L72) 把查询文本转成 1536 维向量，`embeddingQuery` 缓存 30 分钟；
   - [QdrantVectorStore.search](../backend/src/main/java/com/myagent/plugin/rag/impl/QdrantVectorStore.java#L90) 调用 `/collections/rag_chunks/points/search`，按余弦相似度过滤阈值并召回 Top-N 候选（默认 20）；
   - 混合检索时用 `0.75 × 向量分 + 0.25 × 关键词分` 融合排序（[QdrantVectorStore.hybridSearch](../backend/src/main/java/com/myagent/plugin/rag/impl/QdrantVectorStore.java#L124)）；
   - [postProcess](../backend/src/main/java/com/myagent/plugin/rag/RagService.java) 对候选执行：元数据过滤（时间范围/版本/权限）→ reranker 精细重排（HTTP cross-encoder 或本地打分兜底）→ 文档时效加权 → CRAG 相关性校验（[RelevanceValidator](../backend/src/main/java/com/myagent/plugin/rag/RelevanceValidator.java)，默认关闭）→ 截取 Top-K；
   - [RagTraceLogger](../backend/src/main/java/com/myagent/plugin/rag/RagTraceLogger.java) 输出一行 `RAG_TRACE` JSON，记录 query、chunk_id、检索/重排分数与来源文档。
3. [RagService.formatResults](../backend/src/main/java/com/myagent/plugin/rag/RagService.java#L425) 去重、按句子边界截断后，把结果格式化成带引用溯源（文档名·章节/页码）与强约束指令的上下文文本。
4. 最终回答轮结束后，用过 `kb_search` 的请求由 [AgentService](../backend/src/main/java/com/myagent/service/AgentService.java) 输出
   `RAG_ANSWER_TRACE`，把最终答案与前面的检索溯源关联，形成完整链路日志。

实际工具输入/输出：

```text
输入参数:
{
  "query": "公司年假制度",
  "topK": 5,
  "mode": "hybrid",
  "keyword": "年假"
}

工具结果:
## 参考资料

[1] 《员工手册》·年假制度（相关度 0.91）
> 员工累计工作满1年不满10年的，年休假5天；满10年不满20年的，年休假10天……

[2] 《考勤管理规定》·年假顺延（相关度 0.85）
> 当年未休完的年假可顺延至次年3月底前使用……

回答约束：
1. 严格仅使用上述参考资料回答用户问题；
2. 参考资料没有的内容，直接回复“知识库未查询到相关信息”，禁止编造；
3. 输出末尾标注引用来源编号，例如【1】；
4. 不要使用知识库之外的内部知识作答。
```

如果这一轮触发的是“上传文档/索引”而不是“检索”，则走 [RagService.indexDocument](../backend/src/main/java/com/myagent/plugin/rag/RagService.java#L98)：分块（默认 500 字符、重叠 50）→ `embedBatch` → 写入向量库 → 提升语料版本使旧检索缓存失效。

### 4.6 最终回答轮 LLM 请求（输出示例）

当 LLM 决策轮不再返回 `tool_calls`，[finalAnswerFlux](../backend/src/main/java/com/myagent/service/ToolCallingService.java#L687) 发起**不带 tools** 的流式请求，系统提示词追加“最终回答阶段”指令，`temperature=0.7`：

```json
POST /v1/chat/completions
{
  "model": "gpt-4o",
  "temperature": 0.7,
  "max_tokens": 4096,
  "stream": true,
  "messages": [
    {
      "role": "system",
      "content": "你是一个智能助手……现在进入最终回答阶段。必须只依据对话中的工具结果回答……"
    },
    {
      "role": "user",
      "content": "我们公司年假怎么休？查一下知识库里的制度。"
    },
    {
      "role": "assistant",
      "content": "",
      "tool_calls": [
        {
          "id": "call_ab12cd34",
          "type": "function",
          "function": {
            "name": "kb_search",
            "arguments": "{\"query\":\"公司年假制度\",\"topK\":5,\"mode\":\"hybrid\",\"keyword\":\"年假\"}"
          }
        }
      ]
    },
    {
      "role": "tool",
      "tool_call_id": "call_ab12cd34",
      "name": "kb_search",
      "content": "## 相关文档片段\n\n**片段1** (相关度: 0.87) [KB:1 Doc:3]\n> 员工累计工作满1年不满10年的，年休假5天……"
    }
  ]
}
```

流式响应（OpenAI SSE 格式）：

```text
data: {"choices":[{"delta":{"content":"根据公司制度"}}]}
data: {"choices":[{"delta":{"content":"，工作满1年不满10年的员工每年有5天年假。"}}]}
data: {"choices":[{"delta":{},"finish_reason":"stop"}]}
data: [DONE]
```

如果模型是 DeepSeek-R1 等推理模型，还会出现 `reasoning_content`，客户端会加 `[思考] ` 前缀转为 `reasoning` SSE 事件（[OpenAiLlmClient](../backend/src/main/java/com/myagent/core/llm/impl/OpenAiLlmClient.java#L138)）。

## 5. SSE 事件与消息持久化

### 5.1 事件映射

[ChatController](../backend/src/main/java/com/myagent/controller/ChatController.java#L145) 对内部 Flux 做映射：

| 内部内容 | SSE 事件 |
| --- | --- |
| `[思考] xxx` | `{"type":"reasoning","content":"xxx"}` |
| `[EVENT]{json}` | 原样透传 `tool_call / tool_result / status` |
| 普通文本块 | `{"type":"content","content":"..."}` |
| 结束 | `{"type":"complete","sessionId":...,"content":"..."}` |
| 异常 | `{"type":"error","sessionId":...,"content":"已累积内容"}` |

每个事件由 [buildSessionEvent](../backend/src/main/java/com/myagent/controller/ChatController.java#L239) 开头的 `session` 事件引导，然后手动 `data:{json}\n\n` 单次 write + flush（[ChatController](../backend/src/main/java/com/myagent/controller/ChatController.java#L210)），避免代理分帧导致客户端丢失事件。

一个典型的事件流示例：

```text
data: {"type":"session","sessionId":123}
data: {"type":"tool_call","round":1,"name":"kb_search","arguments":{"query":"公司年假制度","topK":5,"mode":"hybrid","keyword":"年假"}}
data: {"type":"status","content":"正在调用工具 kb_search ..."}
data: {"type":"tool_result","round":1,"name":"kb_search","success":true,"durationMs":213,"result":"## 相关文档片段..."}
data: {"type":"reasoning","content":"用户要查公司制度，先检索知识库。"}
data: {"type":"content","content":"根据公司制度"}
data: {"type":"content","content":"，工作满1年不满10年的员工每年有5天年假。"}
data: {"type":"complete","sessionId":123,"content":"根据公司制度，工作满1年不满10年的员工每年有5天年假。"}
```

### 5.2 落库

流结束、出错或取消时，[persistStreamedMessage](../backend/src/main/java/com/myagent/controller/ChatController.java#L273)：

1. 把思考过程和已完成工具调用摘要写进 `metadata_json`；
2. 清理 LLM 偶发输出的 XML 工具调用文本；
3. 通过 `ChatService.saveMessage` 保存 assistant 消息到 `chat_message`。

### 5.3 前端处理

[useChat.doSendStream](../frontend/src/composables/useChat.ts#L284) 接收 SSE：

- `reasoning` / `content` 走节流器实时渲染；
- `tool_call / tool_result` 更新工具日志（[handleToolEvent](../frontend/src/composables/useChat.ts#L176)）；
- `complete` 后用完整内容固化流式占位消息；
- 刷新历史时从 `metadataJson` 恢复思考过程和工具调用摘要（[parseReasoningFromMetadata](../frontend/src/composables/useChat.ts#L25)）。

SSE 解析本身在 [frontend/src/api/chat.ts](../frontend/src/api/chat.ts#L165)。

## 6. 同步链路的差异

如果前端使用 `/api/chat/send` 而不是 `/api/chat/stream`，则走 [AgentService.processChat](../backend/src/main/java/com/myagent/service/AgentService.java#L64)：

| 项目 | 同步 `/send` | 流式 `/stream` |
| --- | --- | --- |
| 工具编排 | `executeWithTools` 同步循环 | `executeWithToolsStream` Flux 编排 |
| LLM 最终回答 | 决策轮有工具结果时再同步调用一次“最终总结轮” | 决策轮后 `chatStream` 真流式 |
| 输出 | 返回 JSON `ChatResponse`，含 `toolCalls` | SSE 事件流 |
| Token 统计 | `tokenStatistics.record` | 流式路径当前不做聚合统计 |
| 重试 | `callLlmWithRetry` 指数退避最多 3 次 | 决策轮失败直接返回友好文案 |

## 7. 关键代码索引

| 环节 | 代码位置 | 说明 |
| --- | --- | --- |
| 流式入口 | [ChatController.java:110](../backend/src/main/java/com/myagent/controller/ChatController.java#L110) | 会话创建、消息落库、SSE 写出 |
| Agent 编排 | [AgentService.java:181](../backend/src/main/java/com/myagent/service/AgentService.java#L181) | 历史、上下文、工具/普通路径分发 |
| 上下文组装 | [ContextManager.java:58](../backend/src/main/java/com/myagent/core/context/ContextManager.java#L58) | 系统提示、长期记忆、历史、最新消息 |
| 上下文压缩 | [ContextCompressor.java:46](../backend/src/main/java/com/myagent/core/context/ContextCompressor.java#L46) | 超限时 LLM 摘要 |
| 工具编排 | [ToolCallingService.java:381](../backend/src/main/java/com/myagent/service/ToolCallingService.java#L381) | 决策轮/工具执行/最终回答轮 |
| LLM 请求与响应 | [OpenAiLlmClient.java:72](../backend/src/main/java/com/myagent/core/llm/impl/OpenAiLlmClient.java#L72) | OpenAI 兼容同步/流式调用 |
| 工具注册与执行 | [ToolRegistry.java:97](../backend/src/main/java/com/myagent/plugin/tool/ToolRegistry.java#L97) | 限流、校验、执行、统计 |
| 知识库工具 | [KbSearchTool.java:31](../backend/src/main/java/com/myagent/plugin/tool/impl/KbSearchTool.java#L31) | RAG 检索工具入口 |
| RAG 检索 | [RagService.java:153](../backend/src/main/java/com/myagent/plugin/rag/RagService.java#L153) | 语义/混合检索、缓存、格式化 |
| 向量库 | [QdrantVectorStore.java:90](../backend/src/main/java/com/myagent/plugin/rag/impl/QdrantVectorStore.java#L90) | 向量检索与相似度过滤 |
| Embedding | [SpringAiEmbeddingService.java:72](../backend/src/main/java/com/myagent/plugin/rag/impl/SpringAiEmbeddingService.java#L72) | 查询/分块向量化与缓存 |
| 记忆加载 | [MemoryManager.java:46](../backend/src/main/java/com/myagent/core/memory/MemoryManager.java#L46) | 会话历史、长期记忆 |
| 前端 SSE | [chat.ts:165](../frontend/src/api/chat.ts#L165) | SSE 解析、超时、Token 刷新 |
| 前端对话状态 | [useChat.ts:284](../frontend/src/composables/useChat.ts#L284) | 流式渲染、工具日志、重试 |

> **VS Code 预览使用提示**：内置 Markdown 预览对“代码文件链接”没有独立的返回历史，点击链接跳到代码后按 `Alt+←` 只会回到 MD 源码标签，而不是预览。建议点击代码链接后：
>
> - 用 `Ctrl+1` / `Ctrl+2`（macOS 为 `Cmd+1` / `Cmd+2`）直接切回左侧/右侧的预览编辑组；
> - 或使用命令面板执行 `View: Focus Previous Editor Group` / `Focus Next Editor Group`；
> - 如果需要浏览器式的前进/后退，可安装带内部历史的 Markdown 预览扩展（如 “The Markdown Browser” / “TrailMark”）。
