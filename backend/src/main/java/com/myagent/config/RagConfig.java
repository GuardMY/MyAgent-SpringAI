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
