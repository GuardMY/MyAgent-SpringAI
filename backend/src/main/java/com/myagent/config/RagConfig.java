package com.myagent.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * RAG (Retrieval-Augmented Generation) 配置属性
 *
 * 控制文档摄入和语义检索的核心参数：
 * - Embedding 模型选择
 * - 分块策略
 * - 检索参数
 * - 可选向量数据库连接配置
 */
@Data
@Component
@ConfigurationProperties(prefix = "myagent.rag")
public class RagConfig {

    private Embedding embedding = new Embedding();
    private Chunk chunk = new Chunk();
    private Retrieval retrieval = new Retrieval();
    /** 查询侧前置优化（改写/拆解） */
    private Query query = new Query();
    /** 生成阶段控制（CRAG 相关性校验等） */
    private Generation generation = new Generation();
    /** Active vector store: qdrant | milvus | weaviate. */
    private String vectorStore = "qdrant";
    private Qdrant qdrant = new Qdrant();
    private Milvus milvus = new Milvus();
    private Weaviate weaviate = new Weaviate();

    @Data
    public static class Embedding {
        /** 嵌入服务提供商: openai | dashscope */
        private String provider = "openai";
        /** 嵌入模型名称 */
        private String model = "text-embedding-3-small";
        /** 向量维度 (text-embedding-3-small = 1536, text-embedding-v2 = 1536) */
        private int dimension = 1536;
        /** Maximum inputs sent to the embedding endpoint in one request. */
        private int batchSize = 10;
    }

    @Data
    public static class Chunk {
        /** 默认分块策略: recursive | fixed | markdown | sentence | paragraph | faq | semantic */
        private String strategy = "recursive";
        /** 默认分块大小 (字符数) */
        private int defaultSize = 500;
        /** 默认分块重叠 (字符数) */
        private int defaultOverlap = 50;
        /** 最大分块大小 */
        private int maxSize = 4096;
    }

    @Data
    public static class Retrieval {
        /** 默认返回 Top-K 结果数 */
        private int defaultTopK = 5;
        /** 最大返回结果数 */
        private int maxTopK = 20;
        /** 相似度阈值 (低于此分数的结果将被过滤) */
        private double similarityThreshold = 0.7;
        /** 精细重排 (cross-encoder reranker) 配置 */
        private Rerank rerank = new Rerank();
        /** 文档时效加权配置 */
        private TimeDecay timeDecay = new TimeDecay();
    }

    @Data
    public static class Rerank {
        /** 是否启用 HTTP cross-encoder reranker */
        private boolean enabled = false;
        /** rerank 服务提供商名称，仅用于日志/缓存键 */
        private String provider = "http";
        /** rerank 服务 base URL，例如 https://api.siliconflow.cn */
        private String baseUrl = "";
        /** rerank API 路径，兼容 SiliconFlow / Jina / Cohere 风格 */
        private String path = "/v1/rerank";
        /** API Key */
        private String apiKey = "";
        /** 重排模型，例如 BAAI/bge-reranker-v2-m3 */
        private String model = "BAAI/bge-reranker-v2-m3";
        /** 召回候选数（向量/混合检索先取这么多条再重排） */
        private int candidateK = 20;
        /** 单个候选文本送入重排模型的最大字符数 */
        private int maxDocumentChars = 1024;
        /** HTTP 超时（毫秒） */
        private int timeoutMs = 10000;
    }

    @Data
    public static class TimeDecay {
        /** 是否按文档时间做分数加权（旧文档降权） */
        private boolean enabled = false;
        /** 半衰期（天）：超过该天数新鲜度降到 0.5 */
        private int halfLifeDays = 365;
        /** 新鲜度分数最大权重（0~1，建议 0.1 左右） */
        private double maxBoost = 0.1;
    }

    @Data
    public static class Query {
        /** 检索前用 LLM 把口语化/指代问题改写为独立查询 */
        private boolean rewriteEnabled = false;
        /** 复杂问题拆分为多个子查询，分别检索后 RRF 融合 */
        private boolean decomposeEnabled = false;
        /** 使用的模型，留空使用默认 LLM */
        private String model = "";
        /** 单次改写/拆解调用超时（毫秒） */
        private int timeoutMs = 30000;
    }

    @Data
    public static class Generation {
        /** CRAG：生成前用 LLM 校验检索片段与问题的相关性，过滤伪相关片段 */
        private RelevanceCheck relevanceCheck = new RelevanceCheck();
    }

    @Data
    public static class RelevanceCheck {
        private boolean enabled = false;
        /** 最多送入校验的候选条数（控制延迟与成本） */
        private int maxCandidates = 5;
        /** 使用的模型，留空使用默认 LLM */
        private String model = "";
    }

    @Data
    public static class Qdrant {
        /** Qdrant REST endpoint, for example http://qdrant:6333. */
        private String url = "http://localhost:6333";
        /** Qdrant collection name. */
        private String collectionName = "rag_chunks";
        /** Optional API key for managed/secured Qdrant deployments. */
        private String apiKey = "";
    }

    @Data
    public static class Milvus {
        /** Milvus REST endpoint, for example http://milvus:19530. */
        private String url = "http://localhost:19530";
        /** Milvus collection name. */
        private String collectionName = "rag_chunks";
        /** Optional bearer token for secured Milvus deployments. */
        private String token = "";
    }

    @Data
    public static class Weaviate {
        /** Weaviate REST endpoint, for example http://weaviate:8080. */
        private String url = "http://localhost:8080";
        /** Weaviate collection/class name. */
        private String collectionName = "RagChunk";
        /** Optional API key for secured Weaviate deployments. */
        private String apiKey = "";
    }
}
