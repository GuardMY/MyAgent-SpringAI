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
 * - Redis 向量索引配置
 */
@Data
@Component
@ConfigurationProperties(prefix = "myagent.rag")
public class RagConfig {

    private Embedding embedding = new Embedding();
    private Chunk chunk = new Chunk();
    private Retrieval retrieval = new Retrieval();
    private Redis redis = new Redis();

    @Data
    public static class Embedding {
        /** 嵌入服务提供商: openai | dashscope */
        private String provider = "openai";
        /** 嵌入模型名称 */
        private String model = "text-embedding-3-small";
        /** 向量维度 (text-embedding-3-small = 1536, text-embedding-v2 = 1536) */
        private int dimension = 1536;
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
    public static class Redis {
        /** RediSearch 索引名称 */
        private String indexName = "idx:rag_chunks";
        /** Redis Key 前缀 */
        private String keyPrefix = "rag:chunk:";
    }
}
