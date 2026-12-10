# spring-ai-rag

[![CI](https://github.com/wubuku/spring-ai-rag/actions/workflows/ci.yml/badge.svg?branch=main)](https://github.com/wubuku/spring-ai-rag/actions/workflows/ci.yml) [![Nightly](https://github.com/wubuku/spring-ai-rag/actions/workflows/nightly.yml/badge.svg?branch=main)](https://github.com/wubuku/spring-ai-rag/actions/workflows/nightly.yml) ![Java 21](https://img.shields.io/badge/Java-21-007396?logo=openjdk&logoColor=white) ![Spring Boot 3.5](https://img.shields.io/badge/Spring%20Boot-3.5-6DB33F?logo=springboot&logoColor=white) ![Spring AI 1.1](https://img.shields.io/badge/Spring%20AI-1.1-6DB33F?logo=spring&logoColor=white) ![PostgreSQL pgvector + pg_jieba](https://img.shields.io/badge/PostgreSQL-pgvector%20%2B%20pg_jieba-336791?logo=postgresql&logoColor=white) [![License: Apache 2.0](https://img.shields.io/badge/License-Apache%202.0-blue.svg)](https://www.apache.org/licenses/LICENSE-2.0)

> 📖 [English](README.md) · [简体中文](README-zh-CN.md) — jump to [Digital Twin](#build-an-ai-digital-twin-in-3-minutes), [Why](#why-spring-ai-rag), [Capabilities](#core-capabilities), [Quick Start](#quick-start), [Architecture](#architecture--modules), [API](#key-api-endpoints), [Integration](#integration-modes), [Docs](#documentation)

A production-grade **AI Digital Twin and general-purpose RAG** service framework built on [Spring AI](https://docs.spring.io/spring-ai/reference/) and PostgreSQL (`pgvector` + `pg_jieba`) — one knowledge and persona base exposed through an **OpenAI-compatible model service** (`/v1/chat/completions`), **Streamable HTTP MCP external memory** (`/mcp`), and a **public embeddable widget** (`widget.js`), with `[cN]` citation traceability, four-level pinned persona guardrails, multi-tenant RLS, and clean reasoning-chain stripping. Model-agnostic · domain-decoupled · componentized.

---

## Build an AI Digital Twin in 3 Minutes

### One Base, Three Entry Points

An AI Digital Twin in `spring-ai-rag` is a **Knowledge Collection + Assistant Profile + four pinned persona documents**. Configure it once; the same twin serves three consumption surfaces at the same time:

```text
                  Knowledge Collection + Assistant Profile
                    + GUARDRAIL / PERSONA / STATE / EXAMPLE
                                     │
              ┌──────────────────────┼──────────────────────┐
              ▼                      ▼                      ▼
   OpenAI-compatible model     Streamable HTTP MCP    Public widget.js
   /v1/chat/completions        /mcp external memory   <script> embed
   Codex · Claude Code ·       rag_search_knowledge   Origin allowlist
   OpenAI SDK · multi-agent    rag_get_source_evidence rate limit · quota
   (zero custom headers)       (per-call ACL)
```

### Three-Step Quickstart

```bash
# 1. Fill in LLM_API_KEY and EMBEDDING_API_KEY in the copied template
cp .env.digital-twin.example .env.digital-twin

# 2. One command: generates the root key, starts the stack, waits for health
./scripts/start-digital-twin.sh --env-file .env.digital-twin

# 3. Open the four-in-one Digital Twin Workbench (macOS; or visit the URL in your browser)
open http://127.0.0.1:8081/webui/digital-twins
```

The workbench combines twin creation, material upload, live chat, and integration code in one page — no hand-written `curl`, no document IDs to remember. Full walkthrough: [Digital Twin Cookbook](docs/digital-twin-cookbook.md).

### OpenAI-Compatible Call, Zero Custom Headers

Any OpenAI-compatible client needs only `base_url`, `api_key`, and `model`. No `X-RAG-*` header is required; Collection ACL is enforced from the scoped key and the profile:

```bash
curl -sS http://127.0.0.1:8081/v1/chat/completions \
  -H "Content-Type: application/json" \
  -H "Authorization: Bearer ${RAG_API_KEY}" \
  -d '{
    "model": "twin-ludi",
    "messages": [{"role": "user", "content": "Summarize your view on RAG architecture"}]
  }'
```

The answer carries `[cN]` citations backed by `rag.sources` / `rag.citationRegistry`; reasoning-model `<think>` chains are stripped server-side, empty `content` deltas are not mistaken for a truncated final answer, and a key without access to the profile Collection receives `403 collection_not_allowed`.

### Go Deeper

- [Digital Twin Cookbook](docs/digital-twin-cookbook.md) — deploy, configure, debug, verify, and roll back a twin end to end.
- [OpenAI Compatibility Readiness](docs/openai-compatibility-readiness.md) — protocol matrix, `STRICT` / `LENIENT`, evidence, and known gaps.
- [MCP Server](docs/mcp-server.md) — Streamable HTTP tools, per-call ACL, and configuration.
- [PostgreSQL + pgvector + pg_jieba Guide](docker/postgres-pgvector-jieba.md) — self-contained image build, including Mainland-China mirrors.

---

## Why spring-ai-rag?

| Pain point | spring-ai-rag answer |
|------------|----------------------|
| A twin cannot be plugged into Codex, Claude Code, or OpenAI SDKs without glue code | Each twin is exposed as a standard OpenAI model alias on `/v1/chat/completions` and `/v1/models`; three fields are enough, zero custom headers |
| Reasoning models leak `<think>` chains or emit empty `content` that looks like a truncated answer | Server-side reasoning-chain stripping and null/truncation-safe streaming keep the OpenAI wire contract clean |
| Chinese full-text search needs an external search service and custom images | `pg_jieba` + `pgvector` hybrid retrieval with RRF fusion, plus a [self-contained Docker image](docker/postgres-pgvector-jieba.md) and one-command build |
| API keys can read every knowledge base | Least-privilege Collection ACL plus `FORCE RLS` multi-tenancy, with per-call authorization on OpenAI, MCP, Widget, and async paths |
| Persona prompts get dropped when the context window is tight | Four pinned roles (`GUARDRAIL`, `PERSONA`, `STATE`, `EXAMPLE`); `GUARDRAIL` is never silently discarded, and an attribution guard prevents quoting third-party text as the persona's own words |
| Integration locks you to one model vendor or one monolithic bundle | Model-agnostic providers and `DomainRagExtension`; Advisors and services can be consumed independently from the Starter |

## Core Capabilities

### Digital Twins, OpenAI & MCP

- Assistant Profiles with four pinned control documents and a token-budget planner that reserves at least 40% of the input window for retrieved chunks.
- OpenAI-compatible `/v1/models` and `/v1/chat/completions` with `STRICT` / `LENIENT` parameter modes, live token-by-token SSE, usage chunks, idempotency fingerprints, and `X-RAG-Ignored-Parameters` transparency.
- Streamable HTTP `/mcp` external memory with read-only tools, per-call ACL reauthorization, and source evidence.
- Public `widget.js` embedding with exact Origin allowlists, per-minute rate limits, daily token quotas, visibility filters, and AI disclaimers.

### Hybrid Search & Chinese Tokenization

- pgvector HNSW vector search fused with `pg_jieba` / `pg_trgm` full-text search via Reciprocal Rank Fusion (RRF).
- Configurable full-text strategy: `auto`, `pg_jieba`, `pg_trgm`, or `none`.
- Query rewriting, reranking, and `[cN]` citation registry with source snapshots.

### Multi-Tenant Security & Governance

- `SINGLE` / `STRICT` tenancy with PostgreSQL RLS, GUC propagation, and `FORCE RLS` on tenant tables.
- Restricted API keys, Collection allow-lists, idempotency keys, credential rotation, and expiry alerts.
- Durable embedding jobs with leases, bounded retries, cancellation, and coalescing; JSONB structured records with containment filters.

### Heterogeneous Ingestion, WebUI & CLI

- Pure-Java deterministic ingestion for Markdown, text, DOCX, EPUB, PPTX, HTML, JSON, CSV, and text-layer PDF; optional Docling / VLM OCR converters and async import jobs for large scanned PDFs.
- React WebUI with the four-in-one Digital Twin Workbench and an independent operator console.
- `rag-sync` CLI (`push` / `export` / `apply`) for idempotent directory sync and portable profile export.

## Quick Start

### Option A: Digital Twin in 3 Minutes

See the [three-step quickstart](#three-step-quickstart) above and the [Digital Twin Cookbook](docs/digital-twin-cookbook.md). Enable the feature flags described there (`rag.assistant-profiles.enabled`, `rag.openai-compatibility.expose-assistant-profiles-as-models`, and optionally `rag.embed-widget.enabled`); all Digital Twin capabilities are additive and disabled by default.

### Option B: PostgreSQL + Spring Boot Starter

#### 1. Build the Database Image

```bash
# Self-contained pgvector + pg_jieba image, with an ephemeral smoke verification
./scripts/build-postgres-pgvector-jieba.sh --verify

# Mainland China: Mainland mirror base image and Aliyun Debian APT source, then verify
./scripts/build-postgres-pgvector-jieba.sh --china --verify
```

See the [PostgreSQL + pgvector + pg_jieba guide](docker/postgres-pgvector-jieba.md) and its [Chinese version](docker/postgres-pgvector-jieba-zh-CN.md) for tags, architectures, source builds, and network notes.

#### 2. Create Extensions with psql

```bash
createdb spring_ai_rag_dev
psql spring_ai_rag_dev -c "CREATE EXTENSION IF NOT EXISTS vector;"
psql spring_ai_rag_dev -c "CREATE EXTENSION IF NOT EXISTS pg_trgm;"
psql spring_ai_rag_dev -c "CREATE EXTENSION IF NOT EXISTS pg_jieba;"
```

Flyway then runs migrations automatically from V1 to the latest version on startup — tables, embedding profiles, fixed-dimension HNSW indexes, full-text GIN indexes, JSONB records, external-document synchronization, and tenant-scoped chat history. Check the actual range in `spring-ai-rag-core/src/main/resources/db/migration/` rather than hard-coding a version.

#### 3. Add the Starter Dependency

```xml
<dependency>
    <groupId>com.springairag</groupId>
    <artifactId>spring-ai-rag-starter</artifactId>
    <version>1.0.0</version>
</dependency>
```

#### 4. Configure the Application

```yaml
spring:
  datasource:
    url: jdbc:postgresql://localhost:5432/spring_ai_rag_dev
    username: postgres
    password: ${DB_PASSWORD}
  ai:
    openai:
      api-key: ${DEEPSEEK_API_KEY}
      base-url: https://api.deepseek.com   # NEVER append /v1; Spring AI adds it
      chat:
        enabled: false
        options:
          model: deepseek-chat

rag:
  embedding:
    api-key: ${RAG_EMBEDDING_API_KEY}
    base-url: https://api.siliconflow.cn
    model: BAAI/bge-m3
    dimensions: 1024
  retrieval:
    fulltext-enabled: true
    fulltext-strategy: auto   # auto | pg_jieba | pg_trgm | none
```

**Do not put `/v1` on any OpenAI / Embedding `base-url`**: Spring AI appends `/v1/chat/completions` or `/v1/embeddings`, so a trailing `/v1` becomes `/v1/v1/...` and fails with 401/404. Use `SPRING_PROFILES_ACTIVE=postgresql` locally.

#### 5. Call the API

```bash
# RAG Q&A
curl -X POST http://localhost:8081/api/v1/rag/chat/ask \
  -H "Content-Type: application/json" \
  -H "X-API-Key: ${RAG_API_KEY}" \
  -d '{"message": "What is RAG?"}'

# Hybrid search without an LLM
curl "http://localhost:8081/api/v1/rag/search?query=RAG&limit=5"
```

The full API reference is available at `http://localhost:8081/swagger-ui.html`.

## Architecture & Modules

### Retrieval Pipeline

```text
Request → QueryRewriteAdvisor (+10) → HybridSearchAdvisor (+20)
        → pgvector HNSW + pg_jieba / pg_trgm full-text (GIN)
        → RerankAdvisor (+30) → ChatClient.call() → MessageChatMemoryAdvisor → Response
```

### Module Tree

```text
spring-ai-rag/
├── spring-ai-rag-api/                 # API interfaces and DTOs
├── spring-ai-rag-core/                # Core implementation (RAG, OpenAI, MCP, tenant, web)
├── spring-ai-rag-starter/             # Spring Boot auto-configuration
├── spring-ai-rag-documents/           # Pure-Java document parsing and chunking
├── spring-ai-rag-converter-docling/   # Optional Docling OCR converter
├── spring-ai-rag-cli/                 # rag-sync CLI (push / export / apply)
├── spring-ai-rag-webui/               # React WebUI, Digital Twin Workbench, widget.js
├── spring-ai-rag-operator-console/    # Multi-tenant operator console
├── demos/                             # Integration demos
├── docker/                            # Digital Twin compose, all-in-one and pg_jieba images
├── docs/                              # Evergreen documentation hub
└── k8s/                               # Kubernetes manifests
```

## Key API Endpoints

| Area | Endpoint | Purpose |
|------|----------|---------|
| Digital Twin | `GET /v1/models` | Discover twin model aliases |
| Digital Twin | `POST /v1/chat/completions` | Standard OpenAI chat over a twin, zero custom headers |
| External memory | `POST /mcp` | Streamable HTTP MCP tools with per-call ACL |
| Profiles | `/api/v1/rag/assistant-profiles` | Create and manage twins and pinned persona documents |
| Widgets | `/api/v1/rag/embed-widgets` | Register public embeddable widgets and Origin allowlists |
| Chat | `POST /api/v1/rag/chat/ask` / `POST /api/v1/rag/chat/stream` | Native RAG Q&A and SSE streaming |
| Search | `GET /api/v1/rag/search` | Hybrid vector + full-text retrieval |
| Documents | `/api/v1/rag/documents` | Upload, embed, and version documents |
| Collections | `/api/v1/rag/collections` | Knowledge base and ACL management |
| Files | `POST /api/v1/rag/files/pdf` | PDF upload and Markdown conversion |
| Health | `GET /actuator/health` | Actuator health check |

Full contract: [REST API Reference](docs/rest-api.md) · [SSE Protocol](docs/SSE-PROTOCOL.md).

## Integration Modes

See `demos/README.md` for in-process integration; start with the business-service guide when an independent backend connects over HTTP.

| Mode | Entry point | Use case |
|------|-------------|----------|
| Full Starter | `demo-basic-rag` | Quick integration with one dependency |
| Component-level | `demo-component-level` | Existing Spring AI project, selective Advisors |
| Backend HTTP API | [Business Service Integration Guide](docs/business-client-integration.md) | Independent service using restricted keys, Collection ACLs, shared collections, and the JSON Record data plane |
| AI agent / MCP client | [MCP Server](docs/mcp-server.md) | Tool-driven external memory with evidence |
| Public website | [Digital Twin Cookbook](docs/digital-twin-cookbook.md) | One `<script>` tag embeds a twin with Origin and quota controls |

## Build & Test

```bash
# Install all modules first (demos consume the starter from the local repository)
mvn -B -DskipTests install

# Test against a real database; `clean` removes ghost test classes from target/
set -a; source .env; set +a
mvn clean test

# Package and run a demo
mvn clean package -DskipTests
cd demos/demo-basic-rag && mvn test

# Documentation gate (24 checks)
./scripts/verify-project-docs.sh
```

See [Testing Guide](docs/testing-guide.md) and [Developer Reference](docs/developer-reference.md) for E2E, real-LLM smoke, and release verification.

## Documentation

### Start Here

- [Documentation Index](docs/index.md) — progressive navigation map
- [Getting Started](docs/getting-started.md) — first RAG Q&A from zero
- [Digital Twin Cookbook](docs/digital-twin-cookbook.md) — flagship three-minute path

### Digital Twin & Retrieval

- [OpenAI Compatibility Readiness](docs/openai-compatibility-readiness.md)
- [MCP Server](docs/mcp-server.md)
- [Business Service Integration Guide](docs/business-client-integration.md)
- [Architecture](docs/architecture.md) · [Domain Extension](docs/extension-guide.md)
- [PostgreSQL + pgvector + pg_jieba](docker/postgres-pgvector-jieba.md) · [PostgreSQL Extensions](docs/postgresql-extensions.md)

### Configuration, API & Data

- [Configuration Reference](docs/configuration.md) · [REST API Reference](docs/rest-api.md)
- [SSE Protocol](docs/SSE-PROTOCOL.md) · [China Network Guide](docs/china-network-guide.md)
- [File Management and PDF-to-RAG](docs/file-management-and-pdf-rag.md)

### Quality, Operations & Troubleshooting

- [Verification Baseline](docs/verification-baseline.md) · [Testing Guide](docs/testing-guide.md)
- [Quality Defaults](docs/quality-defaults.md) · [Release Checklist](docs/release-checklist.md)
- [Deployment](docs/DEPLOYMENT.md) · [Troubleshooting](docs/troubleshooting.md)

### Agent & Project Collaboration

- [AGENTS.md](AGENTS.md) · [CLAUDE.md](CLAUDE.md) · [Project Context](docs/project-context.md)
- [Developer Reference](docs/developer-reference.md) · [Delivery Workflow](docs/delivery-workflow.md)
- [WebUI Design Language](docs/webui-design-language.md) · [Contributing](CONTRIBUTING.md) · [CHANGELOG](CHANGELOG.md)

## License

Apache License 2.0 — see <https://www.apache.org/licenses/LICENSE-2.0>.
