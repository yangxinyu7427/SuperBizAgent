# AGENT.md

This file tells coding agents how to work in this repository.

## Purpose

`SuperBizAgent` is a Spring Boot application that combines:

- RAG chat based on DashScope + Milvus
- AIOps multi-agent analysis flows
- A simple static web UI under `src/main/resources/static`

The main goal when editing this repo is to keep the application runnable end-to-end, not just locally compile isolated classes.

## Stack

- Java 24
- Maven
- Spring Boot 3.5.x
- Spring AI / DashScope
- Milvus
- Static frontend served by Spring Boot

## Repo Map

Core backend paths:

- `src/main/java/org/example/controller/ChatController.java`
  Main API entry for `/api/chat`, `/api/chat_stream`, `/api/ai_ops`, session APIs.
- `src/main/java/org/example/service/ChatService.java`
  Builds chat model, system prompt, tool wiring, ReactAgent setup.
- `src/main/java/org/example/service/AiOpsService.java`
  Planner / Executor / Supervisor multi-agent orchestration.
- `src/main/java/org/example/service/VectorIndexService.java`
  Indexes uploaded files into Milvus.
- `src/main/java/org/example/service/VectorSearchService.java`
  Vector retrieval path.
- `src/main/java/org/example/service/RagService.java`
  RAG generation flow.
- `src/main/java/org/example/client/MilvusClientFactory.java`
  Milvus connection and collection bootstrap.
- `src/main/java/org/example/agent/tool/*`
  Agent tool implementations.

Core config and assets:

- `src/main/resources/application.yml`
  Main runtime configuration.
- `vector-database.yml`
  Docker Compose file for Milvus-related services.
- `src/main/resources/static/app.js`
  Frontend logic. If API contracts change, this file usually needs to change too.
- `src/main/resources/static/index.html`
- `src/main/resources/static/styles.css`
- `Makefile`
  Local dev shortcuts.

Knowledge base content:

- `aiops-docs/*.md`

## How To Run

Assume the app runs on port `9900`.

### Local dependencies

At minimum, Milvus must be running before the Spring Boot app starts, because the app creates the Milvus client eagerly during startup.

Start Milvus stack:

```bash
docker compose -f vector-database.yml up -d
```

Build:

```bash
mvn -DskipTests package
```

Run:

```bash
mvn spring-boot:run
```

Open:

- App: `http://localhost:9900`
- Milvus health: `http://localhost:9900/milvus/health`
- Attu: `http://localhost:8000`

### Makefile shortcuts

- `make up`
- `make start`
- `make wait`
- `make upload`
- `make init`

Read the `Makefile` before changing startup behavior. If you change ports or health checks, update `Makefile` too.

## Required Validation

For backend changes, run:

```bash
mvn -DskipTests package
```

If the change affects runtime wiring, also validate:

```bash
curl http://localhost:9900/milvus/health
```

If the change affects chat or upload flows, also test one of:

```bash
curl -X POST http://localhost:9900/api/chat \
  -H "Content-Type: application/json" \
  -d '{"Id":"test","Question":"什么是向量数据库？"}'
```

```bash
curl -X POST http://localhost:9900/api/upload \
  -F "file=@aiops-docs/cpu_high_usage.md"
```

If frontend behavior depends on the API response shape, manually verify the page at `http://localhost:9900`.

## Editing Rules For This Repo

### 1. Do not break the API shape casually

The frontend is tightly coupled to the current REST/SSE response formats.

If you change:

- `/api/chat`
- `/api/chat_stream`
- `/api/ai_ops`
- `/api/upload`
- session response JSON

then inspect and update:

- `src/main/resources/static/app.js`

### 2. Treat `ChatController` as a high-risk file

`ChatController` currently mixes:

- request validation
- session handling
- streaming behavior
- API response models

When making substantial changes, prefer extracting logic into services instead of adding more state into the controller.

### 3. Milvus is startup-critical

The app constructs the Milvus client at startup. If Milvus is down, startup can fail.

If you change:

- `MilvusConfig`
- `MilvusClientFactory`
- collection schema
- vector dimensions

then validate both startup and upload/index flows.

### 4. Prompt/tool changes affect behavior broadly

Changes in these files can alter both normal chat and AIOps behavior:

- `src/main/java/org/example/service/ChatService.java`
- `src/main/java/org/example/service/AiOpsService.java`
- `src/main/java/org/example/agent/tool/*`

Do not change prompts or tool registration casually without checking both:

- regular chat
- AIOps flow

### 5. Keep config externalized

Do not commit real secrets in `application.yml`.

Use environment variables for:

- `DASHSCOPE_API_KEY`
- database credentials
- Redis credentials
- any MCP endpoint or token that should not be public

If you add new sensitive config, wire it through `${ENV_VAR:default}` style placeholders.

### 6. Keep changes coherent across startup files

If you change ports, hostnames, or infrastructure dependencies, update all affected places:

- `src/main/resources/application.yml`
- `vector-database.yml`
- `Makefile`
- `README.md`
- this `AGENT.md` if the developer workflow changed materially

## Preferred Implementation Patterns

### For new backend features

- Put business logic in `service/`
- Keep controllers thin
- Use config classes or `application.yml` properties for tunables
- Prefer adding DTOs/entities over ad-hoc `Map<String, Object>` if the model is stable

### For state or memory features

- Do not store long-lived session state only in controller fields
- Prefer dedicated services for memory/session persistence
- Separate short-term session context from long-term historical knowledge

### For frontend changes

- Preserve the current single-page static app approach unless explicitly changing architecture
- If backend messages or event types change, update `app.js` in the same change

## Known Caveats

- `application.yml` may contain environment-specific values. Clean that up instead of relying on local secrets being committed.
- MCP configuration may cause startup or runtime behavior to depend on external services. If you need a stable local run, make MCP optional via config.
- The current app has no full automated test suite. Runtime validation matters.
- This workspace may not be a Git repository in the current environment. Do not assume `git status` is available.

## Good First Places To Look

For chat/session work:

- `src/main/java/org/example/controller/ChatController.java`
- `src/main/java/org/example/service/ChatService.java`

For AIOps behavior:

- `src/main/java/org/example/service/AiOpsService.java`
- `src/main/java/org/example/agent/tool/QueryMetricsTools.java`
- `src/main/java/org/example/agent/tool/QueryLogsTools.java`

For RAG/indexing:

- `src/main/java/org/example/service/VectorIndexService.java`
- `src/main/java/org/example/service/VectorSearchService.java`
- `src/main/java/org/example/service/VectorEmbeddingService.java`
- `src/main/java/org/example/service/RagService.java`

## Definition Of Done

A change is not done unless all of the following are true:

- The code builds with `mvn -DskipTests package`
- Startup instructions still match reality
- Any changed API contract is reflected in the static frontend
- Any changed infra dependency is reflected in compose/config/docs
- No real secret was introduced into committed config
