# SuperBizAgent

> 基于 Spring Boot + AI Agent 的智能问答与运维系统

## 📖 项目简介

企业级智能业务代理系统，包含两大核心模块：

### 1. RAG 智能问答
集成 Milvus 向量数据库、PostgreSQL 关键词检索和阿里云 DashScope，提供基于混合检索增强生成的智能问答能力，支持多轮对话和流式输出。

### 2. AIOps 智能运维
基于 AI Agent 的自动化运维系统，采用 Planner-Executor-Replanner 架构，实现告警分析、日志查询、智能诊断和报告生成。

## 🚀 核心特性

- ✅ **RAG 问答**: 混合检索（Milvus + PostgreSQL）+ 多轮对话 + 流式输出
- ✅ **AIOps 运维**: 智能诊断 + 多 Agent 协作 + 自动报告
- ✅ **工具集成**: 文档检索、告警查询、日志分析、时间工具
- ✅ **会话管理**: 上下文维护、历史管理、自动清理
- ✅ **Web 界面**: 提供测试界面和 RESTful API


## 🛠️ 技术栈

| 技术 | 版本 | 说明 |
|------|------|------|
| Java | 24 | 开发语言 |
| Spring Boot | 3.5.0 | 应用框架 |
| Spring AI | - | AI Agent 框架 |
| DashScope | 2.17.0 | 阿里云 AI 服务 |
| Milvus | 2.6.10 | 向量数据库 |
| PostgreSQL | 16 | 关键词检索与持久化存储 |

## 📦 核心模块

```
SuperBizAgent/
├── src/main/java/org/example/
│   ├── controller/
│   │   └── ChatController.java        # 统一接口控制器 ⭐
│   ├── service/
│   │   ├── ChatService.java           # 对话服务 ⭐
│   │   ├── AiOpsService.java          # AIOps 服务 ⭐
│   │   ├── RagService.java            # RAG 服务
│   │   └── Vector*.java               # 向量服务
│   ├── agent/tool/                    # Agent 工具集
│   │   ├── DateTimeTools.java         # 时间工具
│   │   ├── InternalDocsTools.java     # 文档检索
│   │   ├── QueryMetricsTools.java     # 告警查询
│   │   └── QueryLogsTools.java        # 日志查询
│   └── config/                        # 配置类
├── src/main/resources/
│   ├── static/                        # Web 界面
│   └── application.yml                # 应用配置
├── aiops-docs/                        # 运维文档库
└── vector-database.yml                # PostgreSQL + Milvus 基础设施
```


## 📡 核心接口

### 1. 智能问答接口

**流式对话（推荐）**
```bash
POST /api/chat_stream
Content-Type: application/json

{
  "Id": "session-123",
  "Question": "什么是向量数据库？"
}
```
支持 SSE 流式输出、自动工具调用、多轮对话。

**普通对话**
```bash
POST /api/chat
Content-Type: application/json

{
  "Id": "session-123",
  "Question": "什么是向量数据库？"
}
```
一次性返回完整结果，支持工具调用和多轮对话。

### 2. AIOps 智能运维接口

```bash
POST /api/ai_ops
```
自动执行告警分析流程，生成运维报告（SSE 流式输出）。

### 3. 会话管理

- `POST /api/chat/clear` - 清空会话历史
- `GET /api/chat/session/{sessionId}` - 获取会话信息

### 4. 文件管理

- `POST /api/upload` - 上传文件并自动向量化
- `GET /milvus/health` - Milvus 健康检查


## ⚙️ 核心配置

### application.yml

```yaml
server:
  port: 9900

# Milvus 向量数据库
milvus:
  host: localhost
  port: 19530

# PostgreSQL
spring:
  datasource:
    url: jdbc:postgresql://localhost:5432/superbizagent
    username: superbiz
    password: superbiz

# 阿里云 DashScope
spring:
  ai:
    dashscope:
      api-key: "${DASHSCOPE_API_KEY}" // 环境变量

# RAG 配置
rag:
  top-k: 3
  model: "qwen3-max"
  hybrid:
    vector-top-k: 10
    keyword-top-k: 10
    rrf-k: 60

# 文档分片
document:
  chunk:
    max-size: 800
    overlap: 100
```

### 环境变量

```bash
export DASHSCOPE_API_KEY=your-api-key
```

可选环境变量：

```bash
export SPRING_DATASOURCE_URL=jdbc:postgresql://localhost:5432/superbizagent
export SPRING_DATASOURCE_USERNAME=superbiz
export SPRING_DATASOURCE_PASSWORD=superbiz
```


## 🚀 快速开始

### 1. 环境准备

```bash
# 设置 API Key
export DASHSCOPE_API_KEY=your-api-key
```

### 2. 启动应用

方法一：一键启动（推荐）
```bash
make init
```

方法二：手动启动
```bash
# 1. 启动基础设施（PostgreSQL + Milvus）
docker compose -f vector-database.yml up -d

# 2. 打包应用
mvn -DskipTests package

# 3. 启动应用（禁用外部 MCP，启用本地 mock）
java -jar target/super-biz-agent-1.0-SNAPSHOT.jar \
  --spring.ai.mcp.client.enabled=false \
  --prometheus.mock-enabled=true \
  --cls.mock-enabled=true

# 4. 初始化知识库
make upload
```

说明：

- `make init` 会自动执行 `make up -> make start -> make wait -> make upload`
- `make start` 会先打包，再以 `java -jar` 方式后台启动应用
- `vector-database.yml` 当前同时包含 `PostgreSQL`、`Milvus`、`MinIO`、`etcd`、`Attu`

### 2.1 模拟业务系统并接入真实 Prometheus

项目内置了一个可切换异常场景的模拟系统，暴露在以下接口：

```bash
GET  /mock-system/status
POST /mock-system/scenario/{normal|cpu_high|memory_high|slow_response|service_down}
GET  /mock-system/api/orders
GET  /actuator/prometheus
```

应用同时内置了“自动压测触发器”，默认会在启动 15 秒后开始：

- 每 3 秒发起一批模拟请求
- 每批默认 4 个请求
- 每 45 秒自动轮换一次场景
- 场景序列为 `normal -> cpu_high -> normal -> memory_high -> normal -> slow_response -> normal -> service_down`

启动方式：

```bash
# 1. 启动应用，关闭 Prometheus mock
java -jar target/super-biz-agent-1.0-SNAPSHOT.jar \
  --spring.ai.mcp.client.enabled=false \
  --prometheus.mock-enabled=false \
  --cls.mock-enabled=true

# 2. 启动 Prometheus
docker compose -f monitoring-compose.yml up -d

# 3. 切换到高 CPU 场景
curl -X POST http://localhost:9900/mock-system/scenario/cpu_high

# 4. 查看模拟业务状态
curl http://localhost:9900/mock-system/status

# 5. 等待约 10 秒后查看 Prometheus 告警
curl http://localhost:9090/api/v1/alerts
```

说明：

- `monitoring/prometheus.yml` 抓取本机 `http://localhost:9900/actuator/prometheus`
- `monitoring/alert_rules.yml` 预置了 `HighCPUUsage`、`HighMemoryUsage`、`SlowResponse`、`ServiceUnavailable`
- 如果在 macOS 上运行 Docker Desktop，`host.docker.internal:9900` 可直接访问宿主机应用
- 如需关闭自动压测，可追加 `--mock-system.load-generator.enabled=false`
- 如需调节强度，可覆盖 `--mock-system.load-generator.requests-per-tick=10`


### 3. 使用示例

**Web 界面**
```
http://localhost:9900
```

**Attu**
```
http://localhost:8000
```

**命令行**
```bash
# 上传文档
curl -X POST http://localhost:9900/api/upload \
  -F "file=@document.txt"

# 智能问答
curl -X POST http://localhost:9900/api/chat \
  -H "Content-Type: application/json" \
  -d '{"Id":"test","Question":"什么是向量数据库？"}'

# 混合检索示例
curl -X POST http://localhost:9900/api/chat \
  -H "Content-Type: application/json" \
  -d '{"Id":"hybrid-test","Question":"service_unavailable 的处理步骤是什么？请基于内部文档回答。"}'

# 健康检查
curl http://localhost:9900/milvus/health
```


**版本**: v1.0.0  
**作者**: chief  
**许可证**: MIT
