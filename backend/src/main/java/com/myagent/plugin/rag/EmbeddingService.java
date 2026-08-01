package com.myagent.plugin.rag;

import java.util.List;

/**
 * 向量嵌入服务接口 — 预留扩展
 *
 * 文本转向量(Embedding)，支持不同模型提供商：
 * - OpenAI text-embedding-3-small/large
 * - DashScope text-embedding-v2
 * - 本地嵌入模型 (如 BGE, M3E)
 */
public interface EmbeddingService {

    /**
     * 将单条文本转为向量
     * @param text 输入文本
     * @return 向量 (float数组)
     */
    float[] embed(String text);

    /**
     * 批量文本转向量
     * @param texts 输入文本列表
     * @return 向量列表
     */
    List<float[]> embedBatch(List<String> texts);

    /**
     * 获取向量维度
     * @return 向量维度数
     */
    int getDimension();

    /**
     * 获取嵌入模型名称
     */
    String getModelName();

    /**
     * 计算两条文本的余弦相似度
     * @param text1 文本1
     * @param text2 文本2
     * @return 相似度 [-1, 1]
     */
    default double cosineSimilarity(String text1, String text2) {
        float[] v1 = embed(text1);
        float[] v2 = embed(text2);
        return cosineSimilarity(v1, v2);
    }

    /**
     * 计算两个向量的余弦相似度
     */
    static double cosineSimilarity(float[] v1, float[] v2) {
        if (v1.length != v2.length) {
            throw new IllegalArgumentException("向量维度不匹配");
        }
        double dot = 0, norm1 = 0, norm2 = 0;
        for (int i = 0; i < v1.length; i++) {
            dot += v1[i] * v2[i];
            norm1 += v1[i] * v1[i];
            norm2 += v2[i] * v2[i];
        }
        return dot / (Math.sqrt(norm1) * Math.sqrt(norm2));
    }
}
