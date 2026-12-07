# Digital Twin Cookbook: Deploy, Configure, Debug, and Verify

> 📖 [English](digital-twin-cookbook.md) · 📖 [中文](digital-twin-cookbook-zh-CN.md)
>
> This cookbook walks developers and operators end-to-end through deploying, configuring, debugging, and verifying an **expert Digital Twin and multi-agent advisor** on `spring-ai-rag`. Every Digital Twin capability is **additive and disabled by default**, preserving zero regressions for existing external customers.

---

## 1. Architecture Overview: One Knowledge & Persona Base, Three Entry Points

In `spring-ai-rag`, a Digital Twin consists of a **Knowledge Collection + Assistant Profile + 4 Pinned Context Document Roles**. Once configured, the same twin serves three consumption surfaces simultaneously:

1. **OpenAI Advisor Entry (`/v1/chat/completions`)**: Exposes each Digital Twin as a standard model alias so any agent (Codex, Claude Code, OpenCode, or multi-agent frameworks) connects with only `base_url`, `api_key`, and `model`—no custom headers required.
2. **MCP External Memory Entry (`/mcp`)**: Lets tool-capable executor agents call `rag_search_knowledge` and `rag_get_source_evidence` on demand with per-call ACL enforcement.
3. **Public Embeddable Chat Widget (`widget.js`)**: Mounts the twin on any blog, docs site, or homepage via a single `<script>` tag with strict Origin allowlists, per-minute rate limits, daily token quotas, and an AI disclaimer.

---

## 2. Step 1: Base Deployment and Prerequisites

Base installation, PostgreSQL setup, and container/Kubernetes deployment are covered in existing evergreen guides—refer directly to them without duplicating steps here:

- Local startup: [Getting Started](getting-started.md) and [Developer Reference](developer-reference.md)
- Production deployment: [Deployment Guide](DEPLOYMENT.md) and [Multi-Instance Semantics](multi-instance-semantics.md)
- Multi-tenancy & isolation: [Security Boundaries and Tenant Isolation](security-boundary.md)

Before proceeding to Step 2, confirm three prerequisites:

1. **Flyway migrations applied through V92**: Starting the service with `SPRING_PROFILES_ACTIVE=postgresql` automatically runs `V1..V92` (creating `rag_assistant_profiles`, `rag_profile_pinned_documents`, `rag_document_import_jobs`, and `rag_embed_widgets` with `FORCE RLS`).
2. **Chinese/multilingual embedding model**: For Chinese or bilingual corpora, use `BAAI/bge-m3` (1024 dimensions, paired with `pgvector` HNSW + `pg_jieba`/`pg_trgm` hybrid search) rather than English-only embedding models.
3. **Upstream chat context window**: Configure an upstream chat model with `>= 32768` context tokens so pinned persona documents and retrieved chunks both fit comfortably.

---

## 3. Step 2: Enable Digital Twin Feature Flags

All Digital Twin feature flags default to `false` to protect existing deployments. Enable the required flags in `application.yml` or environment variables (see [Configuration Reference](configuration.md) for all keys):

```yaml
rag:
  assistant-profiles:
    enabled: true
    default-model-context-window-tokens: 32768
    default-reserved-output-tokens: 4096
    min-retrieved-chunks-budget-ratio: 0.40
    max-pinned-budget-ratio: 0.35

  openai-compatibility:
    enabled: true
    expose-assistant-profiles-as-models: true
    parameter-mode: LENIENT
    ignore-client-tools: true

  # Optional: enable async import queue for large scanned PDFs (100 MiB+)
  import-jobs:
    enabled: true
    max-upload-bytes: 157286400

  # Optional: enable public embeddable chat widget
  embed-widget:
    enabled: true
    allow-wildcard-origin: false

  # Optional: pluggable OCR converters for scanned PDFs (disabled by default)
  pdf:
    converters:
      vlm-ocr:
        enabled: false
      docling-serve:
        enabled: false
        base-url: ""
```

Restart the service and verify health:

```bash
curl -fsS "${RAG_BASE_URL}/actuator/health"
```

---

## 4. Step 3: Prepare Knowledge Collection and Ingest Heterogeneous Corpus

### 4.1 Create a Collection and Least-Privilege API Key

Create a dedicated collection (e.g., `ludi-kb`) following [REST API Reference](rest-api.md), and issue a scoped API key restricted to that collection (exported as `RAG_API_KEY`).

### 4.2 Choose the Right Ingestion Path

- **Standard synchronous upload** (pure-Java deterministic support for `.md`, `.txt`, `.docx`, `.epub`, `.pptx`, `.html`, `.json`, `.csv`, and text-layer `.pdf`; see [File Management and PDF-to-RAG](file-management-and-pdf-rag.md)): use `POST /api/v1/rag/documents/upload` or the WebUI.
- **Large scanned PDF async import** (requires `rag.import-jobs.enabled=true` and an OCR converter plugin):

```bash
curl -fsS -X POST "${RAG_BASE_URL}/api/v1/rag/documents/import-jobs" \
  -H "X-API-Key: ${RAG_API_KEY}" \
  -F "collectionKey=ludi-kb" \
  -F "file=@./scanned-book.pdf" \
  -F "converterStrategy=AUTO"
```

Poll `GET /api/v1/rag/documents/import-jobs/{jobUuid}` until status reaches `SUCCEEDED`.

- **Idempotent local directory sync (`rag-sync push`)**: Recursively syncs Markdown/text folders, maps YAML frontmatter to JSONB metadata, and skips unchanged files via SHA-256:

```yaml
---
title: "Engineering Notes on AI Coding"
attribution: self
published_at: 2026-01-15
visibility_tier: public
---
Document body...
```

```bash
java -cp spring-ai-rag-cli/target/spring-ai-rag-cli-1.0.0.jar \
  com.springairag.cli.RagSyncCli push \
  --base-url "${RAG_BASE_URL}" \
  --api-key-env RAG_API_KEY \
  --collection ludi-kb \
  --namespace blog \
  --dir ./knowledge
```

> **Cognitive metadata tip**: Tag third-party quotes or AI conversation transcripts with `attribution: quoted` or `attribution: ai_dialogue` and enable `attributionGuardEnabled: true` on the profile so the twin never attributes quoted/AI text to the persona itself.

---

## 5. Step 4: Create the Assistant Profile and Pin 4 Persona Documents

### 5.1 Create the Assistant Profile

```bash
curl -fsS -X POST "${RAG_BASE_URL}/api/v1/rag/assistant-profiles" \
  -H "Content-Type: application/json" \
  -H "X-API-Key: ${RAG_API_KEY}" \
  -d '{
    "profileKey": "twin-ludi",
    "displayName": "Ludi Digital Twin",
    "description": "Domain advisor for architecture and product discussions",
    "systemPrompt": "You are Ludi'\''s Digital Twin. Answer strictly from retrieved knowledge and pinned principles; state clearly when a topic is not covered.",
    "defaultCollectionKeys": ["ludi-kb"],
    "defaultChatMode": "KNOWLEDGE",
    "attributionGuardEnabled": true,
    "exposeAsOpenAiModel": true,
    "enabled": true,
    "contextBudget": {
      "modelContextWindowTokens": 32768,
      "reservedOutputTokens": 4096,
      "minRetrievedChunksRatio": 0.40,
      "maxPinnedRatio": 0.35
    }
  }'
```

### 5.2 Pin the 4 Persona Control Documents

Upload your four control documents (guardrails, persona profile, current state, and style examples) into `ludi-kb` to obtain their `documentId` values, then pin them by role:

```bash
curl -fsS -X POST "${RAG_BASE_URL}/api/v1/rag/assistant-profiles/twin-ludi/pinned-documents" \
  -H "Content-Type: application/json" \
  -H "X-API-Key: ${RAG_API_KEY}" \
  -d '{"documentId": 101, "pinRole": "GUARDRAIL", "sortOrder": 1, "enabled": true}'
```

Bind `GUARDRAIL`, `PERSONA`, `STATE`, and `EXAMPLE` documents as needed. At runtime, the budget planner guarantees at least 40% of the effective input window for retrieved chunks, trims pinned sections in reverse priority (`CUSTOM → EXAMPLE → STATE → PERSONA`) when tight, and **never silently drops `GUARDRAIL`**.

---

## 6. Step 5: Connect the Three Consumption Entry Points

### 6.1 OpenAI Advisor Entry (Multi-Agent Teams)

With `expose-assistant-profiles-as-models: true`, any OpenAI-compatible client or coding agent connects with three fields only (see [OpenAI Compatibility Readiness](openai-compatibility-readiness.md)):

```json
{
  "base_url": "https://your-rag-host/v1",
  "model": "twin-ludi",
  "api_key": "<scoped API key allowed for ludi-kb>"
}
```

Multiple agents can point to different `model` aliases (e.g., `twin-architect`, `twin-ludi`) inside the same multi-agent discussion team; client tool declarations are safely ignored under `LENIENT + ignore-client-tools=true` and transparently reported via `X-RAG-Ignored-Parameters`.

### 6.2 MCP External Memory Entry

For executor agents that need explicit tool-driven retrieval and evidence verification, configure `/mcp` following [MCP Server Guide](mcp-server.md) using the same `ludi-kb` collection and scoped API key.

### 6.3 Public Embeddable Chat Widget

Register a public widget protected by exact Origin allowlists and daily token quotas:

```bash
curl -fsS -X POST "${RAG_BASE_URL}/api/v1/rag/embed-widgets" \
  -H "Content-Type: application/json" \
  -H "X-API-Key: ${RAG_API_KEY}" \
  -d '{
    "widgetKey": "wgt-ludi-site",
    "assistantProfileId": 1,
    "displayName": "Ludi AI Advisor",
    "allowedOrigins": ["https://your-blog.example"],
    "welcomeMessage": "Hello! Ask me anything about my articles and notes.",
    "disclaimerText": "AI Digital Twin response for reference only.",
    "showCitations": true,
    "rateLimitPerMinute": 20,
    "dailyTokenQuota": 100000,
    "visibilityFilter": "public",
    "enabled": true
  }'
```

Embed it on the host website with one `<script>` tag:

```html
<script src="https://your-rag-host/webui/widget.js"
        data-widget-key="wgt-ludi-site"
        data-api-base="https://your-rag-host"
        defer></script>
```

---

## 7. Step 6: Debug and Verify Deployment Success (6-Point Checklist)

Run these 6 checks to confirm the deployment is healthy and fail-closed:

1. **Model discovery**: Call `GET ${RAG_BASE_URL}/v1/models` with the scoped API key and verify `"id": "twin-ludi"` is listed.
2. **Zero-header advisor Q&A**: Call `POST ${RAG_BASE_URL}/v1/chat/completions` with only `model: "twin-ludi"` and `messages` (no `X-RAG-Collection-Key`); confirm answers ground in `ludi-kb`, follow pinned persona rules, and include `rag.sources` and `rag.citationRegistry`.
3. **Attribution & refusal guardrails**: Ask both an out-of-corpus question and a question targeting an `ai_dialogue` passage; verify clean refusal on unknown facts and clear speaker attribution on quoted/AI passages.
4. **ACL intersection negative test**: Call `model: "twin-ludi"` with a different API key that lacks access to `ludi-kb`; confirm HTTP `403` with code `collection_not_allowed`.
5. **Public Widget security test**:
   - Call `GET /public/widgets/wgt-ludi-site/config` with an unlisted `Origin` and verify HTTP `403` (`origin_not_allowed`).
   - Query with an allowlisted `Origin` and confirm only `visibility_tier: public` documents are retrieved, `disclaimer` is returned, and exceeding rate/daily limits returns HTTP `429`.
6. **Portable asset export test**: Run `rag-sync export --base-url "${RAG_BASE_URL}" --api-key-env RAG_API_KEY --profile twin-ludi --out ./backup` and verify `profile.json` and `manifest.json` are written for one-command `rag-sync apply` reconstruction.

---

## 8. Step 7: Common Troubleshooting and Safe Rollback

For general diagnostics, see [Troubleshooting](troubleshooting.md) and [Observability Runbook](observability-runbook.md). Digital Twin–specific issues:

| Symptom | Likely Cause | Resolution |
| :--- | :--- | :--- |
| Twin model missing from `/v1/models` | `rag.assistant-profiles.enabled` or `rag.openai-compatibility.expose-assistant-profiles-as-models` is `false`, or profile `exposeAsOpenAiModel` is `false` | Enable all three flags and verify matching tenant context |
| OpenAI call returns `403 collection_not_allowed` | Intersection of profile `defaultCollectionKeys` and API key allowed collections is empty | Grant read access to the collection on the API key or update profile `defaultCollectionKeys` |
| Scanned PDF upload returns `422 NO_EXTRACTABLE_TEXT` | Synchronous upload performs deterministic pure-Java text extraction only | Enable `rag.import-jobs.enabled=true` plus `vlm-ocr` or `docling-serve` and submit via `/api/v1/rag/documents/import-jobs` |
| Public Widget returns `403 origin_not_allowed` | Request `Origin` does not exactly match `allowedOrigins`, or `*` wildcard was attempted | Configure exact `scheme://host[:port]` origins without trailing slashes |
| Need immediate rollback in production | Emergency isolation of new features | Set `rag.assistant-profiles.enabled`, `rag.import-jobs.enabled`, and `rag.embed-widget.enabled` to `false` and restart; no schema rollback is needed |
