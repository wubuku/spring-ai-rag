# Building a PostgreSQL 16 + pgvector + pg_jieba Image

> [中文](postgres-pgvector-jieba-zh-CN.md)

The official `pgvector/pgvector:pg16` image includes `vector` and `pg_trgm`, but does not include a Chinese full-text search parser such as `pg_jieba`. Without `pg_jieba`, Spring AI RAG automatically falls back to `pg_trgm` trigram similarity for Chinese full-text queries, which yields near-zero recall on natural-language Chinese questions and degrades hybrid retrieval into pure vector search.

Building `pg_jieba` from source on top of `pgvector/pgvector:pg16` is the most reliable and portable approach across both Apple Silicon (`arm64`) and Linux (`amd64`).

## Why build from source on the host

- **No third-party prebuilt image drift**: `pgvector/pgvector:pg16` already provides `vector` and `pg_trgm`; compiling `pg_jieba` in a multi-stage build adds only `pg_jieba.so`, its extension SQL files, and the jieba dictionaries.
- **Avoids Docker-container GitHub timeouts**: cloning `pg_jieba` (with its `libjieba` and `limonp` submodules) on the host before invoking `docker build` avoids container-side Git/TLS issues and supports offline reuse via `--source-dir`.
- **Clean multi-stage runtime image**: build toolchains (`build-essential`, `cmake`, `postgresql-server-dev-16`) stay in the builder stage and are excluded from the final image.

## One-click build and verification

Run the self-contained build script from the repository root:

```bash
# Build and automatically run a container smoke test (vector + pg_trgm + pg_jieba)
./scripts/build-postgres-pgvector-jieba.sh --verify
```

The default output tag is `spring-ai-rag-postgres-pgvector-jieba:pg16`.

### Common script options

```bash
# Custom image tag and explicit target architecture
./scripts/build-postgres-pgvector-jieba.sh \
  --tag spring-ai-rag-postgres-pgvector-jieba:pg16 \
  --arch arm64 \
  --verify

# Reuse an existing local pg_jieba checkout (offline / air-gapped builds)
./scripts/build-postgres-pgvector-jieba.sh \
  --source-dir /path/to/pg_jieba \
  --verify

# Force pulling the official Docker Hub base image directly
./scripts/build-postgres-pgvector-jieba.sh --official --verify
```

When `--verify` is passed, the script starts an ephemeral container, verifies `pg_available_extensions` contains `vector`, `pg_trgm`, and `pg_jieba`, creates all three extensions, checks `'[1,2,3]'::vector <=> '[4,5,6]'::vector` and `to_tsvector('jiebacfg', ...)`, and removes the temporary container on exit.

## Building behind Docker Hub restrictions (Mainland China)

If Docker Hub or Debian official mirrors time out in your network, use one of the three workflows below. None of them hard-codes regional mirrors into the repository Dockerfile.

### Option A: One-click script with Mainland-China preset (Recommended)

```bash
# Uses docker.m.daocloud.io + Tsinghua Debian APT mirror, with automatic fallback
./scripts/build-postgres-pgvector-jieba.sh --china --retag-base --verify
```

You can override either mirror explicitly:

```bash
./scripts/build-postgres-pgvector-jieba.sh \
  --mirror your.registry.mirror \
  --apt-mirror https://mirrors.aliyun.com/debian \
  --retag-base \
  --verify
```

### Option B: Manual pull from a domestic mirror and retag

If you prefer to control base-image pulling manually (or share `pgvector/pgvector:pg16` across multiple local stacks and Testcontainers), pull from a domestic mirror first and retag it to the canonical name:

```bash
# 1. Pull from a mirror (use linux/amd64 on x86_64 servers, linux/arm64 on Apple Silicon)
docker pull --platform linux/arm64 docker.m.daocloud.io/pgvector/pgvector:pg16

# 2. Retag back to the standard Docker Hub image name
docker tag docker.m.daocloud.io/pgvector/pgvector:pg16 pgvector/pgvector:pg16

# 3. Build using the local cached pgvector/pgvector:pg16 (no Docker Hub pull needed)
./scripts/build-postgres-pgvector-jieba.sh \
  --apt-mirror https://mirrors.tuna.tsinghua.edu.cn/debian \
  --verify
```

The script checks whether `pgvector/pgvector:pg16` is already cached locally for the target architecture and reuses it directly without contacting Docker Hub.

### Option C: GitHub source acceleration and offline reuse

Because `pg_jieba` is cloned on the host rather than inside the container, you can accelerate or bypass GitHub in two ways:

```bash
# Pass a Git mirror URL or internal Git repository
./scripts/build-postgres-pgvector-jieba.sh \
  --china \
  --pg-jieba-repo https://your-git-mirror.example/jaiminpan/pg_jieba.git \
  --verify

# Or clone once on a host with proxy access, then reuse offline via --source-dir
git clone --recursive https://github.com/jaiminpan/pg_jieba.git /tmp/pg_jieba
./scripts/build-postgres-pgvector-jieba.sh \
  --china \
  --source-dir /tmp/pg_jieba \
  --verify
```

For additional Maven, npm, proxy, and Testcontainers settings in restricted networks, see [Mainland-China Network Guide](../docs/china-network-guide.md).

## Manual step-by-step build

If you prefer to run each step manually:

### Step 1: Clone pg_jieba with submodules on the host

```bash
git clone --recursive https://github.com/jaiminpan/pg_jieba.git /tmp/pg_jieba
```

Confirm both submodules are present before building:

- `/tmp/pg_jieba/libjieba/include/`
- `/tmp/pg_jieba/libjieba/deps/limonp/include/`

If you cloned without `--recursive`, initialize the submodules first:

```bash
git -C /tmp/pg_jieba submodule update --init --recursive
```

### Step 2: Build using the repository Dockerfile

```bash
docker build \
  -f docker/Dockerfile.postgres-pgvector-jieba \
  -t spring-ai-rag-postgres-pgvector-jieba:pg16 \
  /tmp/pg_jieba
```

To use a domestic Debian APT mirror during the `builder` stage, add `--build-arg APT_MIRROR=https://mirrors.tuna.tsinghua.edu.cn/debian`.

### Step 3: Verify extensions and Chinese tokenization

```bash
docker run -d \
  --name pg-jieba-smoke \
  -e POSTGRES_PASSWORD=smoke_pass \
  -e POSTGRES_DB=smoke \
  spring-ai-rag-postgres-pgvector-jieba:pg16

docker exec pg-jieba-smoke psql -U postgres -d smoke -c "
  CREATE EXTENSION IF NOT EXISTS vector;
  CREATE EXTENSION IF NOT EXISTS pg_trgm;
  CREATE EXTENSION IF NOT EXISTS pg_jieba;
  SELECT '[1,2,3]'::vector <=> '[4,5,6]'::vector AS cosine_distance;
  SELECT to_tsvector('jiebacfg', '基于Spring AI RAG的中文混合检索与全文分词测试');
"

docker rm -f pg-jieba-smoke
```

Note that the PostgreSQL text search configuration installed by `pg_jieba` is named `jiebacfg` (not `jieba`).

## Using the image with Spring AI RAG

Replace `image: pgvector/pgvector:pg16` with `image: spring-ai-rag-postgres-pgvector-jieba:pg16` in `docker/docker-compose.yml` or `docker/docker-compose.digital-twin.yml` (or pass `PG_IMAGE=spring-ai-rag-postgres-pgvector-jieba:pg16` to local launcher scripts, and `TESTCONTAINERS_PG_IMAGE=spring-ai-rag-postgres-pgvector-jieba:pg16` for gated PostgreSQL integration tests).

When Spring AI RAG starts against a fresh database on this image:

1. Flyway migrations `V1`, `V11`, and `V43` automatically enable `vector`, `pg_trgm`, and `pg_jieba` and create the functional GIN index `idx_rag_document_chunks_search_vector_zh` (`to_tsvector('jiebacfg', chunk_text)`) on `rag_document_chunks`.
2. Startup logs confirm Chinese hybrid full-text search is active:

```text
Extensions detected: vector=true, pg_trgm=true, pg_jieba=true, zhparser=false
Fulltext search capabilities: jieba_fts=true (ext=true, index=true), english_fts=true (index=true), trigram=true (ext=true, index=true)
pg_jieba full-text search provider initialized (Chinese segmentation, indexed)
```

## Troubleshooting

- **Missing `limonp` or `cppjieba` headers during compile**: the `pg_jieba` submodules were not initialized. Run `git submodule update --init --recursive` inside the source directory.
- **Enabling `pg_jieba` on an existing database**: if the database was originally migrated without `pg_jieba`, run `CREATE EXTENSION IF NOT EXISTS pg_jieba;`, create the functional GIN index `CREATE INDEX IF NOT EXISTS idx_rag_document_chunks_search_vector_zh ON rag_document_chunks USING gin (to_tsvector('jiebacfg', chunk_text));`, and restart Spring AI RAG. For development environments, initializing a fresh database is simplest.
- **Custom user dictionaries**: mount a custom `jieba_user.dict` file into `/usr/share/postgresql/16/tsearch_data/` and pass `-c shared_preload_libraries=pg_jieba` if your deployment requires domain-specific segmentation terms.
