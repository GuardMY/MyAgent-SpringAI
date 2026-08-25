# RAG 生产实践落地

本文对照 [RAG优秀生产实践.md](./RAG优秀生产实践.md) 的七大模块，说明当前仓库已落地的能力、
配置方式、调用方式，以及明确不做/留待后续的部分。原则：先跑通最小端到端，再按需增强，
不做预防性抽象，不留兼容层。

## 一、已落地的能力

| 实践模块 | 落地内容 | 主要代码 |
| --- | --- | --- |
| 知识库预处理 | 文档清洗（页眉页脚/重复片段/目录/页码/水印式行）；递归分块（标题→段落→句子）；FAQ 问答对分块；**语义分块**（相邻句子 embedding 相似度切分）；知识库级分块策略；chunk 元数据（文档名/来源/版本/时间/权限标签） | [DocumentCleaner](../backend/src/main/java/com/myagent/plugin/rag/DocumentCleaner.java)、[TextChunker](../backend/src/main/java/com/myagent/plugin/rag/TextChunker.java)、[SemanticChunker](../backend/src/main/java/com/myagent/plugin/rag/SemanticChunker.java)、[KnowledgeDocumentService](../backend/src/main/java/com/myagent/service/KnowledgeDocumentService.java) |
| 检索链路 | 向量 + 关键词混合召回（已有）；召回 Top-N 候选 → cross-encoder 精细重排 → 截取 Top-K；本地打分重排兜底；元数据过滤（时间范围/文档类型/版本/权限标签）；文档时效加权（旧文档降权） | [Reranker](../backend/src/main/java/com/myagent/plugin/rag/Reranker.java)、[HttpReranker](../backend/src/main/java/com/myagent/plugin/rag/impl/HttpReranker.java)、[ScoreReranker](../backend/src/main/java/com/myagent/plugin/rag/impl/ScoreReranker.java)、[RagService](../backend/src/main/java/com/myagent/plugin/rag/RagService.java) |
| 查询侧 | LLM 查询改写（口语化/指代问题 → 独立检索查询）；复杂问题拆解为多个子查询，分别检索后 RRF 融合；失败自动回退原查询 | [QueryPreprocessor](../backend/src/main/java/com/myagent/plugin/rag/QueryPreprocessor.java)、[RrfFusion](../backend/src/main/java/com/myagent/plugin/rag/RrfFusion.java) |
| 生成阶段 | 去重 + 句子边界截断；引用溯源【文档名·章节/页码】；强约束 Prompt（仅用资料、无内容拒答、禁止编造、末尾标注引用）；**CRAG 相关性校验**（LLM 批量判定候选片段相关性，过滤伪相关片段） | [RagService.formatResults](../backend/src/main/java/com/myagent/plugin/rag/RagService.java)、[RelevanceValidator](../backend/src/main/java/com/myagent/plugin/rag/RelevanceValidator.java) |
| 工程与架构 | 模块化组件（解析/清洗/分块/嵌入/向量存储/重排独立）；Redis 缓存（embedding + 检索结果 + 语料版本失效）；增量更新（reprocess/delete 已支持） | [CacheConfig](../backend/src/main/java/com/myagent/config/CacheConfig.java)、[RagCacheVersionService](../backend/src/main/java/com/myagent/plugin/rag/RagCacheVersionService.java) |
| 评测闭环 | 业务评测集（classpath:rag-eval/eval-set.json）+ `/api/rag/evaluate` 自动评测（命中率 + 短语覆盖度）；`/api/rag/evaluate/answer` 用 LLM-as-judge 评估**忠实度与答案相关性**；**badcase 飞轮**：`/api/rag/feedback` 收集有用/没用反馈与命中的 chunk；结构化的 `RAG_TRACE` / `RAG_ANSWER_TRACE` 溯源日志（query、chunk_id、检索/重排分数、来源文档、最终答案） | [RagEvaluator](../backend/src/main/java/com/myagent/plugin/rag/RagEvaluator.java)、[RagAnswerEvaluator](../backend/src/main/java/com/myagent/plugin/rag/RagAnswerEvaluator.java)、[RagTraceLogger](../backend/src/main/java/com/myagent/plugin/rag/RagTraceLogger.java)、[RagFeedbackService](../backend/src/main/java/com/myagent/service/RagFeedbackService.java) |

## 二、配置

`backend/src/main/resources/application.yml`（docker 环境见 `application-docker.yml`）：

```yaml
myagent:
  rag:
    chunk:
      strategy: recursive   # recursive | fixed | markdown | sentence | paragraph | faq | semantic
      default-size: 500
      default-overlap: 50
    retrieval:
      default-top-k: 5
      max-top-k: 20
      similarity-threshold: 0.7
      rerank:
        enabled: false      # 开启后请求 HTTP cross-encoder API
        base-url: ""        # 例如 https://api.siliconflow.cn
        api-key: ""
        model: BAAI/bge-reranker-v2-m3
        candidate-k: 20     # 先召回多少条再重排
      time-decay:
        enabled: false      # 按 doc_time 给新文档加分
        half-life-days: 365
        max-boost: 0.1
    query:
      rewrite-enabled: false   # LLM 查询改写（默认关闭）
      decompose-enabled: false # 复杂问题拆解 + RRF 融合（默认关闭）
      model: ""
      timeout-ms: 30000
    generation:
      relevance-check:
        enabled: false         # CRAG 相关性校验（默认关闭）
        max-candidates: 5
        model: ""
```

环境变量：`RAG_CHUNK_STRATEGY`、`RAG_RERANK_ENABLED`、`RAG_RERANK_BASE_URL`、
`RAG_RERANK_API_KEY`、`RAG_RERANK_MODEL`、`RAG_TIME_DECAY_ENABLED`、
`RAG_QUERY_REWRITE_ENABLED`、`RAG_QUERY_DECOMPOSE_ENABLED`、`RAG_RELEVANCE_CHECK_ENABLED`。

reranker 兼容 SiliconFlow / Jina / Cohere 风格的 `/rerank` 接口：

```text
POST {base-url}/v1/rerank
{ "model": "...", "query": "...", "documents": ["..."] }
→ { "results": [ { "index": 0, "relevance_score": 0.92 } ] }
```

未配置或调用失败时自动回退本地打分重排，检索不中断。

## 三、检索 API 与元数据过滤

`POST /api/rag/search` 与 `POST /api/knowledge-base/{kbId}/search` 新增 `metadataFilter`：

```json
{
  "query": "年假制度",
  "topK": 5,
  "metadataFilter": {
    "doc_time_from": "2025-01-01",
    "doc_time_to": "2026-12-31",
    "doc_type": "policy",
    "version": "v2",
    "permission": "public"
  }
}
```

`doc_time_from/doc_time_to` 在应用层后过滤（ISO 日期）；其余键按精确匹配下推到向量库。
`kb_search` 工具同样支持 `filters` 参数，供 Agent 按时间/权限/版本过滤；
支持 `rewrite` / `decompose` 参数（默认取全局配置），开启后先改写/拆解再检索。

`POST /api/rag/preview-chunks` 新增 `strategy` 参数，可预览不同分块策略效果。

用户反馈（badcase 飞轮）：

```json
POST /api/rag/feedback
{ "sessionId": "1", "query": "年假怎么休", "useful": false,
  "comment": "回答过时", "chunkIds": ["doc-1-chunk-0", "doc-1-chunk-1"] }
```

落库到 `rag_feedback`，配合评测集一起反哺分块、检索与 prompt。

## 四、评测闭环

1. 在 `backend/src/main/resources/rag-eval/eval-set.json` 维护真实业务 query、
   期望命中的关键短语（如法条编号、专有名词、关键数字）。
2. 执行 `POST /api/rag/evaluate`（可选 `topK`），得到：
   - `hitRate`：期望短语全部命中的用例占比；
   - `avgCoverage`：平均短语覆盖度；
   - 每条用例的命中/缺失短语与 top chunk id，用于 badcase 复盘。
3. 自动化指标只做参考，仍须人工评审；badcase 反哺方向：分块策略、清洗规则、
   reranker 模型、embedding 模型、知识库内容补录。

单条问答的忠实度/答案相关性评估：

```json
POST /api/rag/evaluate/answer
{ "query": "年假怎么休", "answer": "满1年休5天。",
  "chunks": ["员工满1年不满10年的，年休假5天。"] }
→ { "faithfulness": 0.85, "answerRelevance": 0.9, "reason": "..." }
```

分数为 0~1；LLM 评估失败时返回 -1，避免把异常当作低分误判。

## 五、溯源日志

每次检索输出一行 `RAG_TRACE` JSON：

```text
INFO ... RAG_TRACE {"query":"年假制度","mode":"hybrid","kbId":1,"filter":{...},
"topK":5,"reranker":"BAAI/bge-reranker-v2-m3","latencyMs":120,
"hits":[{"chunkId":"doc-3-chunk-2","docId":"3","docTitle":"员工手册","score":0.91}]}
```

配合 `tool_result` 中的格式化上下文，可定位是召回、重排还是生成阶段的问题。
使用 `kb_search` 的请求还会输出 `RAG_ANSWER_TRACE`，把最终答案与检索溯源串起来。

## 六、明确未做（按需引入）

以下能力在文档中属于“按需”或高成本模块，当前场景先不做，避免为未完成的复杂度拆掉能跑的系统：

- **GraphRAG**：当前是单轮/少量文档问答，跨文档实体关系与全局总结需求不明确，构建图谱成本高。
- **Agent-RAG / Adaptive-RAG 路由**：Agent 已经通过工具编排自主决定是否检索、检索几次，
  无需再加一层 LLM 路由；若后续出现固定“知识问答 vs 闲聊”分流需求再加。
- **HyDE**：不适合事实严谨场景且多一次 LLM 调用，暂不引入；口语化查询已由 LLM 改写覆盖。
- **权限自动打通**：检索阶段支持 `permission` 精确过滤，但尚未自动注入用户权限标签；
  接入统一权限模型后，在 RagService 入口把用户权限合并进 filter 即可。
- **多模态 RAG**：当前知识库以文本/表格文本为主，图片、图表多模态 embedding 按需再引入。
