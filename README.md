# SuperBizAgent

基于 Spring Boot 3.5 + Spring AI Alibaba 的智能问答与 AIOps 演示系统。

当前代码主路径已经切换到 Elasticsearch：知识分片、向量检索、长期记忆都默认存储在 Elasticsearch 中；Redis 用于短期会话记忆。仓库中仍保留了 Milvus 相关 compose 服务，但默认配置下并不是主检索链路。

## 项目概览

项目包含两条核心能力：

- RAG 智能问答：支持文档上传、自动分片、向量化、混合检索、多轮对话、SSE 流式输出。
- AIOps 智能运维：支持意图路由、工具调用、多 Agent 告警分析、诊断报告生成。

## 当前技术栈

| 组件 | 当前实现 |
| --- | --- |
| 语言 / 构建 | Java 21, Maven |
| Web 框架 | Spring Boot 3.5.0 |
| AI 框架 | Spring AI 1.1.2, Spring AI Alibaba 1.1.2.x |
| 模型服务 | DashScope |
| 知识检索 | Elasticsearch 8.x |
| 会话存储 | Redis 7 |
| 监控 | Spring Actuator + Micrometer + Prometheus |
| 前端 | 原生 HTML / CSS / JS |

## 核心能力

### 1. 智能问答

- 支持上传 `.md` / `.txt` 文档并自动构建检索索引
- 支持关键词检索、向量检索、混合检索
- 混合检索支持查询改写与 RRF 融合
- 支持普通回复和 SSE 流式回复
- 支持短期上下文记忆与长期画像记忆

### 2. AIOps 分析

- 支持将普通问答与 AIOps 分析做意图路由
- 基于 `Supervisor + Planner + Executor` 执行多 Agent 编排
- 内置时间、内部文档、指标、日志等工具
- 支持输出结构化 Markdown 告警分析报告

### 3. 评测与演示

- 提供独立检索评测接口，不依赖生成模型回答
- 提供 mock 监控系统与场景切换接口
- 支持 Prometheus 接入与自动负载生成

## 代码结构

```text
src/main/java/org/example/
├── controller/
│   ├── ChatController.java              # 对话、流式输出、AIOps 入口
│   ├── FileUploadController.java        # 文件上传与索引触发
│   ├── RetrievalEvalController.java     # 检索评测接口
│   └── MockMonitoringController.java    # 模拟监控系统
├── service/
│   ├── ChatService.java
│   ├── RagService.java
│   ├── AiOpsService.java
│   ├── HybridSearchService.java
│   ├── ElasticsearchHybridSearchService.java
│   ├── KeywordSearchService.java
│   ├── VectorSearchService.java
│   ├── VectorIndexService.java
│   ├── KnowledgeChunkStoreService.java
│   ├── ShortTermMemoryService.java
│   └── LongTermMemoryService.java
├── agent/tool/
│   ├── DateTimeTools.java
│   ├── InternalDocsTools.java
│   ├── QueryMetricsTools.java
│   └── QueryLogsTools.java
└── config/
    ├── ElasticsearchProperties.java
    ├── FileUploadConfig.java
    └── ToolConfig.java
```

## 默认架构

### 问答链路

1. 用户调用 `/api/chat` 或 `/api/chat_stream`
2. 系统读取 Redis 中的短期历史摘要与长期记忆
3. 查询经改写后进入混合检索
4. Elasticsearch 执行词法检索、向量检索，并在应用层做 RRF 融合
5. ReactAgent 结合工具调用生成答案
6. 对话结果写回 Redis 短期记忆与 Elasticsearch 长期记忆

### AIOps 链路

1. 用户调用 `/api/ai_ops` 或在 `/api/chat` 中触发 AIOps 意图
2. `IntentRoutingService` 判断是否进入完整运维分析流程
3. `AiOpsService` 构建 Supervisor / Planner / Executor 多 Agent
4. Agent 调用监控、日志、内部文档工具收集证据
5. Planner 输出最终 Markdown 告警分析报告

## 运行依赖

默认启动最少需要：

- Java 21
- Maven 3.9+
- Elasticsearch 8.x
- Redis 7
- DashScope API Key

如果需要演示真实监控链路，还需要：

- Prometheus

## 配置说明

主要配置位于 `src/main/resources/application.yml`。

关键项如下：

```yaml
server.port: 9900

spring.data.redis.host: localhost
spring.data.redis.port: 6379

elasticsearch.url: http://localhost:9200
elasticsearch.index: knowledge_chunk
elasticsearch.memory-index: user_memory
elasticsearch.vector-dimensions: 1024

rag.top-k: 3
rag.hybrid.engine: legacy
rag.hybrid.vector-top-k: 10
rag.hybrid.keyword-top-k: 10

memory.short-term.max-window-size: 6
memory.short-term.ttl-hours: 24
memory.long-term.top-k: 3
```

注意：

- 当前 `application.yml` 中存在默认 API Key 示例值，不适合生产使用。
- 更稳妥的做法是通过环境变量或外部配置覆盖敏感信息。
- `spring.ai.mcp.client.enabled` 默认关闭，仓库以本地 mock / 本地工具演示为主。

## 快速启动

### 1. 启动基础依赖

```bash
docker compose -f vector-database.yml up -d redis elasticsearch
```

如果要启用 Prometheus：

```bash
docker compose -f monitoring-compose.yml up -d
```

### 2. 启动应用

```bash
mvn -DskipTests package
java -jar target/super-biz-agent-1.0-SNAPSHOT.jar \
  --spring.ai.mcp.client.enabled=false \
  --prometheus.mock-enabled=true \
  --cls.mock-enabled=true
```

也可以直接使用 Makefile：

```bash
make init
```

`make init` 会执行：

1. 启动 Docker 依赖
2. 打包并启动服务
3. 等待健康检查通过
4. 上传 `aiops-docs/` 下的文档并建立索引

## 核心接口

### 对话接口

普通对话：

```http
POST /api/chat
Content-Type: application/json
```

请求体：

```json
{
  "Id": "session-123",
  "Question": "解释一下混合检索的工作方式"
}
```

流式对话：

```http
POST /api/chat_stream
Content-Type: application/json
```

### AIOps 接口

自动触发完整分析流程：

```http
POST /api/ai_ops
```

如果通过 `/api/chat` 提问的内容被识别为完整运维分析诉求，也会自动路由到 AIOps 流程。

### 会话接口

- `POST /api/chat/clear`
- `GET /api/chat/session/{sessionId}`

### 文件上传接口

```http
POST /api/upload
Content-Type: multipart/form-data
```

上传成功后会自动：

1. 保存文件到 `uploads/`
2. 对文档分片
3. 调用嵌入模型生成向量
4. 写入 Elasticsearch 检索索引

### 检索评测接口

```http
POST /api/retrieval/search
Content-Type: application/json
```

请求示例：

```json
{
  "query": "CPU 高使用率排查",
  "mode": "hybrid",
  "topK": 10,
  "rewrite": true
}
```

`mode` 支持：

- `keyword`
- `vector`
- `hybrid`

### Mock 监控接口

- `GET /mock-system/status`
- `POST /mock-system/scenario/{scenario}`
- `GET /mock-system/api/orders`

可切换场景包括：

- `normal`
- `cpu_high`
- `memory_high`
- `slow_response`
- `service_down`

## 前端入口

启动后可直接访问：

- `http://localhost:9900/`

页面提供：

- 新建会话
- 普通 / 流式问答切换
- 文件上传
- AIOps 分析入口

## 评测脚本

Makefile 中提供两个常用命令：

```bash
make rebuild-internal-index
make ragbench-eval SUBSET=hotpotqa MAX_SAMPLES=100
```

用途分别是：

- 重建内部文档索引
- 对检索召回效果做批量评测

## 关于 Milvus

仓库中仍保留以下内容：

- `vector-database.yml` 中的 Milvus / MinIO / etcd / Attu 服务
- `application.yml` 中的 `milvus.*` 配置项

但按当前代码实现：

- 默认知识索引不再写入 Milvus
- 默认向量检索走 Elasticsearch `dense_vector`
- Milvus 更像是历史方案或迁移残留

如果后续要完全移除 Milvus，可以继续清理 compose、配置项和文档描述。

## 已知说明

- 仓库当前处于检索存储从 Milvus 向 Elasticsearch 迁移后的阶段，部分文件名和 compose 命名仍保留旧痕迹。
- README 以当前主分支代码行为为准，而不是以历史设计为准。
- 如果你要把这个项目用于简历或答辩，建议重点描述 Elasticsearch 混合检索、会话记忆和多 Agent AIOps，而不要再写“Milvus + PostgreSQL 主链路”。
