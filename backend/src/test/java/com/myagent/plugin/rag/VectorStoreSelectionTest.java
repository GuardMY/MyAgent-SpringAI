package com.myagent.plugin.rag;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.myagent.config.RagConfig;
import com.myagent.plugin.rag.impl.MilvusVectorStore;
import com.myagent.plugin.rag.impl.QdrantVectorStore;
import com.myagent.plugin.rag.impl.WeaviateVectorStore;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.web.client.RestClient;

import static org.assertj.core.api.Assertions.assertThat;

class VectorStoreSelectionTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of())
            .withUserConfiguration(VectorStoreTestConfiguration.class);

    @Test
    void createsOnlyQdrantWhenItIsSelected() {
        contextRunner.withPropertyValues("myagent.rag.vector-store=qdrant")
                .run(context -> {
                    assertThat(context).hasSingleBean(VectorStore.class);
                    assertThat(context).hasSingleBean(QdrantVectorStore.class);
                    assertThat(context).doesNotHaveBean(MilvusVectorStore.class);
                    assertThat(context).doesNotHaveBean(WeaviateVectorStore.class);
                });
    }

    @Test
    void createsOnlyWeaviateWhenItIsSelected() {
        contextRunner.withPropertyValues("myagent.rag.vector-store=weaviate")
                .run(context -> {
                    assertThat(context).hasSingleBean(VectorStore.class);
                    assertThat(context).hasSingleBean(WeaviateVectorStore.class);
                    assertThat(context).doesNotHaveBean(QdrantVectorStore.class);
                    assertThat(context).doesNotHaveBean(MilvusVectorStore.class);
                });
    }

    @Test
    void createsOnlyMilvusWhenItIsSelected() {
        contextRunner.withPropertyValues("myagent.rag.vector-store=milvus")
                .run(context -> {
                    assertThat(context).hasSingleBean(VectorStore.class);
                    assertThat(context).hasSingleBean(MilvusVectorStore.class);
                    assertThat(context).doesNotHaveBean(QdrantVectorStore.class);
                    assertThat(context).doesNotHaveBean(WeaviateVectorStore.class);
                });
    }

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(RagConfig.class)
    @Import({QdrantVectorStore.class, MilvusVectorStore.class, WeaviateVectorStore.class})
    static class VectorStoreTestConfiguration {

        @Bean
        ObjectMapper objectMapper() {
            return new ObjectMapper();
        }

        @Bean
        RestClient.Builder restClientBuilder() {
            return RestClient.builder();
        }
    }
}
