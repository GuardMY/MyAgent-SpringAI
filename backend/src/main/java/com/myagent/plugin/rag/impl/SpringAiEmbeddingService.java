package com.myagent.plugin.rag.impl;

import com.myagent.config.RagConfig;
import com.myagent.plugin.rag.EmbeddingService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.embedding.EmbeddingRequest;
import org.springframework.ai.openai.OpenAiEmbeddingOptions;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.stream.Collectors;

/**
 * Spring AI Embedding 服务实现
 *
 * 通过 Spring AI 的 EmbeddingModel 接口调用 OpenAI 兼容的 Embedding API。
 * 支持切换不同提供商（通过 RagConfig.embedding.provider 配置）。
 *
 * 模型参考:
 * - OpenAI text-embedding-3-small: 1536维, $0.02/1M tokens
 * - OpenAI text-embedding-3-large: 3072维, $0.13/1M tokens
 * - DashScope text-embedding-v2: 1536维
 */
@Slf4j
@Component
@ConditionalOnProperty(name = "myagent.rag.embedding.provider")
public class SpringAiEmbeddingService implements EmbeddingService {

    private final EmbeddingModel embeddingModel;
    private final RagConfig ragConfig;

    public SpringAiEmbeddingService(EmbeddingModel embeddingModel, RagConfig ragConfig) {
        this.embeddingModel = embeddingModel;
        this.ragConfig = ragConfig;
        log.info("SpringAiEmbeddingService: initialized with model={}, dimension={}",
                getModelName(), getDimension());
    }

    @Override
    public float[] embed(String text) {
        if (text == null || text.isBlank()) {
            return new float[getDimension()];
        }
        try {
            var request = new EmbeddingRequest(
                    List.of(text),
                    OpenAiEmbeddingOptions.builder()
                            .withModel(getModelName())
                            .build());
            var response = embeddingModel.call(request);
            var embedding = response.getResult().getOutput();
            float[] result = new float[embedding.length];
            int i = 0;
            for (double v : embedding) {
                result[i++] = (float) v;
            }
            return result;
        } catch (Exception e) {
            log.error("SpringAiEmbeddingService: embed failed: {}", e.getMessage(), e);
            throw new RuntimeException("Embedding 失败: " + e.getMessage(), e);
        }
    }

    @Override
    public List<float[]> embedBatch(List<String> texts) {
        if (texts == null || texts.isEmpty()) {
            return List.of();
        }
        try {
            var request = new EmbeddingRequest(
                    texts,
                    OpenAiEmbeddingOptions.builder()
                            .withModel(getModelName())
                            .build());
            var response = embeddingModel.call(request);
            return response.getResults().stream()
                    .map(r -> {
                        var embedding = r.getOutput();
                        float[] result = new float[embedding.length];
                        int i = 0;
                        for (double v : embedding) {
                            result[i++] = (float) v;
                        }
                        return result;
                    })
                    .collect(Collectors.toList());
        } catch (Exception e) {
            log.error("SpringAiEmbeddingService: batch embed failed: {}", e.getMessage(), e);
            throw new RuntimeException("批量 Embedding 失败: " + e.getMessage(), e);
        }
    }

    @Override
    public int getDimension() {
        return ragConfig.getEmbedding().getDimension();
    }

    @Override
    public String getModelName() {
        return ragConfig.getEmbedding().getModel();
    }
}
