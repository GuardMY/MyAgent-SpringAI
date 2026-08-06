# 向量数据库

RAG 默认使用 Qdrant。会话上下文和长期记忆均使用 MySQL，不依赖 Redis。部署时可通过
`RAG_VECTOR_STORE` 选择知识库检索的向量数据库：

| 值 | 本机镜像 | 启动 profile |
| --- | --- | --- |
| `qdrant` | `qdrant/qdrant:v1.18` | 无，默认 |
| `weaviate` | `semitechnologies/weaviate:1.27.0` | `weaviate` |
| `milvus` | `milvusdb/milvus:v2.6.0` | `milvus` |

所有服务均使用 Docker named volume 持久化数据，默认只在 Compose 网络内暴露端口。

## 启动方式

将以下变量写入 `.env`，或在命令前临时设置：

```bash
docker compose up -d --build
RAG_VECTOR_STORE=weaviate docker compose --profile weaviate up -d --build
RAG_VECTOR_STORE=milvus docker compose --profile milvus up -d --build
```

不设置 `RAG_VECTOR_STORE` 时，正常执行 `docker compose up -d --build` 即使用 Qdrant。

可选连接参数在 `.env.example` 中列出：`RAG_QDRANT_*`、`RAG_WEAVIATE_*` 和
`RAG_MILVUS_*`。它们可用于连接外部托管实例，而不必启用本地 profile。

## 切换存储

向量数据不会在不同数据库之间自动迁移。首次选定后端后再录入文档即可；若切换一个
已有数据的部署，需要对已有文档执行“重新处理”，以在新后端重新生成向量。MySQL 中的
文档和分块元数据不会受此操作影响。

所有后端将检索分数统一为“越高越相关”的 `0` 到 `1` 范围。未在前端填写检索阈值时，
服务端使用 `RAG_SIMILARITY_THRESHOLD`，默认值为 `0.7`。
