# 大厂 Agent 流式输出完整方案（OpenAI/字节/阿里/腾讯通用实践）

# 大厂 Agent 流式输出完整方案（OpenAI / 字节 / 阿里 / 腾讯通用实践）

结合你截图里的场景：**Agent 带有思考链 \[思考\]、工具调用、对话文本分片推送**，先讲标准选型、协议规范、消息结构、工程架构，最后对比你当前实现的优缺点。

## 一、协议选型（大厂统一决策标准）

### 1）绝大多数 C 端对话 Agent（豆包、通义千问、ChatGPT 网页版）：**SSE（text/event\-stream）**

✅ 优势

1. **HTTP 原生协议**，Nginx、网关、CDN 天然兼容，不需要升级握手；

2. 浏览器自带 `EventSource`，前端基础成本低；

3. 自带断线自动重连机制；

4. 通信模型完美匹配：**前端发一次请求，后端持续推送分片（一问多推）**，绝大多数 Agent 对话不需要边输出边上传消息。

❌ 局限：单向通道；前端不能在同一个连接内向后端发消息（如需打断、停止对话，需要额外 POST 接口）。

### 2）复杂 Agent 场景采用 WebSocket（企业端、语音双向、可中断执行）

适用场景：

- 需要**中途停止 / 打断 Agent 执行**、实时修改参数；

- 多轮实时双向交互、语音图文混合流式；

- Agent 多步骤工具调用期间，前端随时下发指令。

> 行业惯例：**普通文本对话优先 SSE；带控制指令、双向交互再上 WebSocket**。
> 
> 

## 二、消息格式规范（重中之重，大厂统一参考 OpenAI 兼容格式）

### ❌ 你现在的方案问题（截图可见）

直接裸文本分片推送：

```Plain Text
message: [思考]检索知识库
message: 你
message: 好
```

缺点：

1. 无法标准化区分：思考片段、回答片段、工具调用、结束信号、错误信息；

2. 扩展性极差，后续增加工具调用、token 消耗、异常状态很难兼容；

3. 没有标准结束标记，前端容易判断流终止出错。

### ✅ 行业标准方案（所有大厂大模型 Agent 流式通用）

采用 **SSE \+ JSON 结构化 Chunk（增量 delta 模式）**
遵循 OpenAI SSE 范式：`data: {json}\n\n`，流末尾发送 `data: [DONE]`

#### 标准消息分类（Agent 必备 5 类事件）

```Plain Text
# 1. Agent思考链路（Reasoning/Think）
data: {"type":"think","content":"检索用户需求，开始分析问题"}

# 2. 对话回答增量分片（文本逐块推送）
data: {"type":"answer","content":"你好，很高兴见到你"}

# 3. 工具调用事件（Agent调用函数/联网搜索时推送）
data: {"type":"tool_call","name":"search","params":{"query":"xxx"}}

# 4. 工具返回结果
data: {"type":"tool_result","content":"搜索结果内容"}

# 5. 流结束标记
data: {"type":"complete","usage":{"prompt_tokens":100,"completion_tokens":80}}

# 流最终终止标志（强制）
data: [DONE]
```

> 进阶优化：利用 SSE 原生`event:`区分类型，不再靠 JSON 内 type 字段
> 
> 

```Plain Text
event: think
data: {"content":"思考内容分片"}

event: answer
data: {"content":"回答分片"}

event: tool
data: {"name":"search"}

event: finish
data: {"usage": {...}}
```

前端可以单独监听不同事件，代码更清晰（推荐你后续改造采用这个方案）。

## 三、Agent 完整流式执行链路（大厂后端内部流程）

Agent 不是单纯 LLM 流式输出，会存在**多轮工具调用间断**（LLM 暂停输出、调用工具、拿到结果继续思考），这是普通聊天没有的难点：

1. 前端发起 POST/GET 流式请求；

2. SpringBoot/Go 服务开启 SSE 长连接；

3. 启动异步线程执行 Agent 调度器；

4. Agent 调度流程：

    - 阶段 1：LLM 流式输出 \\*\\* 思考链分片（think）\\*\\* 持续推送到前端；

    - 阶段 2：检测到需要调用工具 → 推送`tool_call`事件；

    - 阶段 3：执行工具（联网 / 数据库查询），**工具执行无 token 输出**，大厂这里会推送「状态提示」`{"type":"status","msg":"正在联网搜索..."}`避免前端空白转圈；

    - 阶段 4：工具结果返回，推送`tool_result`；

    - 阶段 5：LLM 基于工具结果继续生成回答，推送`answer`文本分片；

5. Agent 全部执行完成，推送 complete 事件 \+ `[DONE]`，关闭 SSE 连接；

6. 异常场景：任何步骤报错，推送`{"type":"error","message":"xxx"}`再关闭流。

> 重点：**工具等待静默期必须推送状态消息**，这是普通 LLM 流式和 Agent 流式最大区别！
> 
> 

## 四、前端标准处理逻辑（Vue 通用实现思路）

1. 初始化 EventSource；

2. 维护 3 个独立变量：`thinkText`、`answerText`、`toolLogs`；

3. 根据消息 type，增量拼接对应内容；

4. 收到`complete`或`[DONE]`主动关闭 EventSource；

5. 异常捕获：网络断开、超时，支持手动重连；

6. 渲染区分：思考过程折叠面板、工具调用日志单独展示、正文打字机效果。

## 五、给你的落地改造建议（结合你现有 Java SSE 实现）

### 当前现状

✅ 后端 SSE 通道已经通了（EventStream 正常分片推送）
❌ 裸文本传输，缺少结构化协议，不利于扩展

### 推荐改造步骤

1. 修改 Java SSE 发送逻辑，采用**带 event 名称的结构化 JSON**

```java
// 推送思考片段
emitter.send(SseEmitter.event()
        .name("think")
        .data("{\"content\":\"思考文本分片\"}"));

// 推送回答分片
emitter.send(SseEmitter.event()
        .name("answer")
        .data("{\"content\":\"回答文本分片\"}"));

// 结束事件
emitter.send(SseEmitter.event()
        .name("complete")
        .data("{}"));
emitter.send(SseEmitter.event().data("[DONE]"));
```

2. Vue 前端分开监听事件：

```js
eventSource.addEventListener('think', (e)=>{
    const json = JSON.parse(e.data)
    thinkText.value += json.content
})
eventSource.addEventListener('answer', (e)=>{
    const json = JSON.parse(e.data)
    answerText.value += json.content
})
eventSource.addEventListener('complete', ()=>{
    eventSource.close()
})
```

## 六、补充：什么时候放弃 SSE 改用 WebSocket？

如果你的业务满足下面任意一条，建议升级 WebSocket：

1. 需要前端**随时终止正在运行的 Agent 任务**；

2. Agent 运行中支持用户实时追加提问、修改参数；

3. 需要图文、音频混合流式传输；

4. 大量内网场景、浏览器 EventSource 存在兼容限制。

如果你需要，我可以直接输出一份**改造完成的结构化 SSE Java Controller \+ Vue 完整前端代码**，适配 Agent 思考链 \+ 工具调用场景。

> （注：部分内容可能由 AI 生成）
