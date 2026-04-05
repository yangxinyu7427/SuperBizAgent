# AGENT.md

This file tells coding agents how to work in this repository.

## Purpose

`SuperBizAgent` is a Spring Boot application for two closely related flows:

- RAG chat with hybrid retrieval
- AIOps analysis with multi-agent orchestration

The repo is not just a library. Most changes affect runtime wiring, HTTP contracts, tool registration, or infrastructure startup. Optimize for keeping the whole app runnable end-to-end.

## Stack

- Java 24
- Maven
- Spring Boot 3.5.x
- Spring AI + DashScope
- Milvus
- Elasticsearch
- Redis
- Static frontend served from Spring Boot

## Repo Map

### Backend entrypoints

- `src/main/java/org/example/controller/ChatController.java`
  Main API controller for `/api/chat`, `/api/chat_stream`, `/api/ai_ops`, session clear, session lookup.
- `src/main/java/org/example/controller/FileUploadController.java`
  Handles `/api/upload` and triggers indexing after upload.
- `src/main/java/org/example/controller/MilvusCheckController.java`
  Health check endpoint at `/milvus/health`.

### Core services

- `src/main/java/org/example/service/ChatService.java`
  Builds the standard ReactAgent, system prompt, tool wiring, and DashScope chat model.
- `src/main/java/org/example/service/AiOpsService.java`
  Builds Planner / Executor / Supervisor multi-agent orchestration and extracts the final report.
- `src/main/java/org/example/service/IntentRoutingService.java`
  Decides whether a question should route to normal chat or AIOps.
- `src/main/java/org/example/service/HybridSearchService.java`
  Main retrieval composition for vector + keyword search.
- `src/main/java/org/example/service/VectorIndexService.java`
  Upload indexing entrypoint.
- `src/main/java/org/example/service/VectorSearchService.java`
- `src/main/java/org/example/service/KeywordSearchService.java`
- `src/main/java/org/example/service/QueryRewriteService.java`
- `src/main/java/org/example/service/ConversationSummaryService.java`
- `src/main/java/org/example/service/ShortTermMemoryService.java`
- `src/main/java/org/example/service/LongTermMemoryService.java`
- `src/main/java/org/example/service/DocumentChunkService.java`
- `src/main/java/org/example/service/KnowledgeChunkStoreService.java`
- `src/main/java/org/example/service/VectorEmbeddingService.java`

### Tooling and integration

- `src/main/java/org/example/agent/tool/DateTimeTools.java`
- `src/main/java/org/example/agent/tool/InternalDocsTools.java`
- `src/main/java/org/example/agent/tool/QueryMetricsTools.java`
- `src/main/java/org/example/agent/tool/QueryLogsTools.java`
- `src/main/java/org/example/client/MilvusClientFactory.java`
- `src/main/java/org/example/config/*.java`

### Frontend and content

- `src/main/resources/static/index.html`
- `src/main/resources/static/app.js`
- `src/main/resources/static/styles.css`
- `src/main/resources/application.yml`
- `aiops-docs/*.md`
- `vector-database.yml`
- `Makefile`

## Runtime Model

There are several coupled subsystems:

1. Chat flow
   `ChatController` -> intent routing -> memory lookup / rewrite -> `ChatService` -> ReactAgent -> tool calls -> memory writeback
2. AIOps flow
   `ChatController` or `/api/ai_ops` -> `AiOpsService` -> Planner / Executor / Supervisor -> Markdown report
3. Upload and indexing flow
   `/api/upload` -> local file write -> `VectorIndexService` -> chunking / embedding / storage
4. Retrieval flow
   Hybrid search combines Milvus vector retrieval with Elasticsearch keyword retrieval

When you change one of these flows, check adjacent services. This codebase has meaningful cross-file coupling.

## How To Run

### Required local services

The app expects these dependencies in local development:

- Milvus
- Elasticsearch
- Redis

The repo uses `vector-database.yml` for infrastructure startup. Read it before changing container names, ports, or health assumptions.

### Preferred startup

```bash
make init
```

### Manual startup

```bash
docker compose -f vector-database.yml up -d
```

```bash
mvn -DskipTests package
```

```bash
java -jar target/super-biz-agent-1.0-SNAPSHOT.jar \
  --spring.ai.mcp.client.enabled=false \
  --prometheus.mock-enabled=true \
  --cls.mock-enabled=true
```

Open:

- App: `http://localhost:9900`
- Milvus health: `http://localhost:9900/milvus/health`
- Elasticsearch: `http://localhost:9200`
- Attu: `http://localhost:8000`

## Makefile Workflow

The `Makefile` is part of the developer contract, not a convenience script only.

Important targets:

- `make init`
- `make up`
- `make start`
- `make wait`
- `make upload`
- `make stop`
- `make down`
- `make check`

If you change startup arguments, jar name, health checks, or dependency assumptions, update `Makefile` too.

## Required Validation

For most backend changes:

```bash
mvn -DskipTests package
```

For runtime wiring changes:

```bash
curl http://localhost:9900/milvus/health
```

For upload or indexing changes:

```bash
curl -X POST http://localhost:9900/api/upload \
  -F "file=@aiops-docs/cpu_high_usage.md" \
  -H "Accept: application/json"
```

For chat response contract changes:

```bash
curl -X POST http://localhost:9900/api/chat \
  -H "Content-Type: application/json" \
  -d '{"Id":"test","Question":"什么是向量数据库？"}'
```

For streaming or AIOps changes, verify in browser or with an SSE client against:

- `/api/chat_stream`
- `/api/ai_ops`

If frontend behavior depends on changed response fields, manually verify `http://localhost:9900`.

## Editing Rules For This Repo

### 1. Do not casually change API shapes

The static frontend is tightly coupled to current response formats.

If you change any of these endpoints, inspect and usually update `src/main/resources/static/app.js`:

- `/api/chat`
- `/api/chat_stream`
- `/api/ai_ops`
- `/api/upload`
- session-related APIs
- SSE event names or payloads

### 2. Treat `ChatController` as high risk

It currently owns:

- request validation
- intent routing
- chat / AIOps split
- SSE streaming behavior
- session and memory wiring
- response DTO nesting

Prefer extracting logic to services instead of increasing controller complexity.

### 3. Memory features are cross-cutting

Normal chat depends on:

- short-term history
- conversation summary
- long-term memory lookup
- query rewriting for memory retrieval

If you change memory DTOs, summary generation, or history persistence, validate both sync and streaming chat paths.

### 4. Retrieval changes have product-level impact

Hybrid search currently spans vector and keyword retrieval.

If you change any of these, validate actual answer quality and upload/index behavior:

- chunking
- embedding model or vector dimensions
- Milvus collection schema
- Elasticsearch index schema or query strategy
- hybrid ranking logic

### 5. Tool registration affects both chat and AIOps

Changes in these files have broad behavioral impact:

- `src/main/java/org/example/service/ChatService.java`
- `src/main/java/org/example/service/AiOpsService.java`
- `src/main/java/org/example/agent/tool/*`
- `src/main/java/org/example/config/ToolConfig.java`

Be careful with:

- method tools vs MCP tools
- mock mode vs real MCP mode
- tool names referenced by prompts
- region / parameter formatting assumptions in prompts

### 6. AIOps output format is contractual

`AiOpsService` instructs the planner to emit a final Markdown report in a fixed structure.

If you change prompts, agent names, output keys, or report extraction logic, verify that:

- the supervisor still completes
- `extractFinalReport` still finds the final text
- the final response is Markdown, not JSON

### 7. Upload behavior is overwrite-based

`FileUploadController` writes using the original filename and overwrites existing files before re-indexing.

If you change upload semantics, inspect for consequences in:

- duplicate handling
- incremental indexing assumptions
- local file paths under `uploads/`

### 8. Keep config externalized

Do not introduce new hard-coded secrets.

Use environment-variable-backed config for:

- DashScope API credentials
- Redis credentials
- Elasticsearch connection details
- MCP endpoints and tokens
- any new third-party service credentials

### 9. Keep docs in sync with workflow changes

If you materially change developer workflow or infrastructure assumptions, update:

- `README.md`
- `Makefile`
- `vector-database.yml`
- this `AGENT.md`

## Preferred Implementation Patterns

### Backend

- Keep controllers thin
- Put business logic in `service/`
- Prefer stable DTOs over ad-hoc maps for durable contracts
- Use config properties for tunables

### Frontend

- Keep `app.js` aligned with backend contracts
- Avoid introducing new frontend build tooling unless explicitly requested
- Preserve static-file simplicity unless there is a strong reason not to

### Infra and config

- Keep local-dev defaults runnable
- Avoid changing ports casually
- Preserve `make init` as the easiest happy path

## Common Pitfalls

- Updating backend response fields without updating `static/app.js`
- Changing tool prompts or names and breaking agent behavior indirectly
- Modifying Milvus or embedding settings without rechecking indexing
- Breaking `Makefile` health assumptions
- Returning JSON where the AIOps flow expects final Markdown
- Forgetting that sync chat and streaming chat share logic but not identical control flow

## When In Doubt

- Read the controller and adjacent services before editing
- Prefer small coherent changes over broad prompt or architecture churn
- Validate with real runtime commands, not compile-only confidence
