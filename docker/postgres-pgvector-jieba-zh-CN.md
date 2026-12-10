# 构建 PostgreSQL 16 + pgvector + pg_jieba 镜像

> [English](postgres-pgvector-jieba.md)

官方镜像 `pgvector/pgvector:pg16` 默认包含 `vector` 与 `pg_trgm`，但不包含中文分词扩展 `pg_jieba`。缺少 `pg_jieba` 时，Spring AI RAG 的中文全文检索会自动回退到 `pg_trgm` 三元组相似度，对自然语言中文长问句几乎零命中，混合检索实际退化为纯向量检索。

基于 `pgvector/pgvector:pg16` 从源码编译 `pg_jieba` 是目前最稳妥、可复现的方案，同时兼容 Apple Silicon（`arm64`）与 Linux（`amd64`）。

## 为什么推荐在宿主机拉源码并多阶段构建

- **不依赖第三方预构建镜像**：`pgvector/pgvector:pg16` 已内置 `vector` 与 `pg_trgm`，多阶段编译只拷贝 `pg_jieba.so`、扩展定义与结巴词典文件，最终镜像增量极小。
- **避开容器内访问 GitHub 超时**：在宿主机先完成 `pg_jieba`（含 `libjieba` 与 `limonp` 子模块）的克隆，再送入 `docker build`，无需在容器内拉取外网代码，并支持通过 `--source-dir` 离线复用本地源码。
- **运行镜像干净精简**：编译依赖（`build-essential`、`cmake`、`postgresql-server-dev-16`）仅停留在 `builder` 阶段，不会进入最终运行镜像。

## 一键构建与自动验证

在仓库根目录执行自包含的一键脚本：

```bash
# 从源码构建镜像，并自动拉起临时容器验证 vector + pg_trgm + pg_jieba
./scripts/build-postgres-pgvector-jieba.sh --verify
```

默认产出镜像标签为 `spring-ai-rag-postgres-pgvector-jieba:pg16`。

### 常用脚本参数

```bash
# 指定镜像标签与目标架构
./scripts/build-postgres-pgvector-jieba.sh \
  --tag spring-ai-rag-postgres-pgvector-jieba:pg16 \
  --arch arm64 \
  --verify

# 复用宿主机已有 pg_jieba 源码目录（适合离线或重复构建）
./scripts/build-postgres-pgvector-jieba.sh \
  --source-dir /path/to/pg_jieba \
  --verify

# 显式强制直连 Docker Hub 官方源拉取基础镜像
./scripts/build-postgres-pgvector-jieba.sh --official --verify
```

传入 `--verify` 后，脚本会启动临时容器，依次检查 `pg_available_extensions` 是否包含 `vector`、`pg_trgm`、`pg_jieba`，创建三个扩展并实测 `'[1,2,3]'::vector <=> '[4,5,6]'::vector` 与 `to_tsvector('jiebacfg', ...)` 分词结果，退出时自动清理临时容器。

## 中国境内绕过 DockerHub 限制构建指南

若当前网络直连 Docker Hub 或 Debian 官方软件源超时，可按以下三种方式之一完成构建。仓库内置 Dockerfile 不写死任何区域镜像地址，所有镜像源均通过参数或本地标签注入。

### 方案 A：一键脚本启用境内预设（推荐）

```bash
# 自动使用 docker.m.daocloud.io + 清华 Debian APT 源，拉取失败自动回退官方源
./scripts/build-postgres-pgvector-jieba.sh --china --retag-base --verify
```

也可显式指定自建或团队认可的镜像站：

```bash
./scripts/build-postgres-pgvector-jieba.sh \
  --mirror your.registry.mirror \
  --apt-mirror https://mirrors.aliyun.com/debian \
  --retag-base \
  --verify
```

### 方案 B：手动从国内镜像源拉取并 `docker tag` 改名

若希望手工控制基础镜像来源（或让本机多个 compose 栈与 Testcontainers 共用同一个 `pgvector/pgvector:pg16` 标签），可先从国内镜像站拉取，再用 `docker tag` 改回标准名：

```bash
# 1. 从国内镜像站拉取（Apple Silicon 用 linux/arm64，x86_64 服务器用 linux/amd64）
docker pull --platform linux/arm64 docker.m.daocloud.io/pgvector/pgvector:pg16

# 2. 改 tag 为标准基础镜像名
docker tag docker.m.daocloud.io/pgvector/pgvector:pg16 pgvector/pgvector:pg16

# 3. 直接构建（脚本会自动复用本机已有且架构匹配的 pgvector/pgvector:pg16，不再访问 Docker Hub）
./scripts/build-postgres-pgvector-jieba.sh \
  --apt-mirror https://mirrors.tuna.tsinghua.edu.cn/debian \
  --verify
```

脚本在拉取基础镜像前会优先检查本机缓存中是否存在同架构的 `pgvector/pgvector:pg16`，命中即直接复用，不会再次触发外网拉取。

### 方案 C：GitHub 源码拉取加速与离线复用

由于 `pg_jieba` 源码在宿主机而非容器内拉取，可通过以下两种方式规避 GitHub 访问受限：

```bash
# 指定 Git 镜像或内网仓库地址
./scripts/build-postgres-pgvector-jieba.sh \
  --china \
  --pg-jieba-repo https://your-git-mirror.example/jaiminpan/pg_jieba.git \
  --verify

# 或在有代理的终端预先克隆一次（带子模块），后续全程离线复用 --source-dir
git clone --recursive https://github.com/jaiminpan/pg_jieba.git /tmp/pg_jieba
./scripts/build-postgres-pgvector-jieba.sh \
  --china \
  --source-dir /tmp/pg_jieba \
  --verify
```

更多境内网络下的 Maven、npm、代理与 Testcontainers 配置见 [中国境内开发网络避坑指南](../docs/china-network-guide-zh-CN.md)。

## 手动分步从源码构建

如需手工分步执行，可按以下三步操作：

### 第 1 步：在宿主机克隆 pg_jieba 源码（含子模块）

```bash
git clone --recursive https://github.com/jaiminpan/pg_jieba.git /tmp/pg_jieba
```

构建前确认子模块目录存在且非空：

- `/tmp/pg_jieba/libjieba/include/`
- `/tmp/pg_jieba/libjieba/deps/limonp/include/`

若此前克隆未带 `--recursive`，先补齐子模块：

```bash
git -C /tmp/pg_jieba submodule update --init --recursive
```

### 第 2 步：使用仓库内置 Dockerfile 构建

```bash
docker build \
  -f docker/Dockerfile.postgres-pgvector-jieba \
  -t spring-ai-rag-postgres-pgvector-jieba:pg16 \
  /tmp/pg_jieba
```

境内环境在 `builder` 阶段安装编译工具时，可追加 `--build-arg APT_MIRROR=https://mirrors.tuna.tsinghua.edu.cn/debian`。

### 第 3 步：验证扩展与中文分词效果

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

注意：`pg_jieba` 创建的 PostgreSQL 全文检索配置名为 `jiebacfg`（不是 `jieba`）。

## 在 Spring AI RAG 中启用该镜像

将 `docker/docker-compose.yml` 或 `docker/docker-compose.digital-twin.yml` 中的 `image: pgvector/pgvector:pg16` 替换为 `image: spring-ai-rag-postgres-pgvector-jieba:pg16`（本地启动脚本可通过环境变量 `PG_IMAGE=spring-ai-rag-postgres-pgvector-jieba:pg16` 覆盖；运行 PostgreSQL 集成测试时可通过 `TESTCONTAINERS_PG_IMAGE=spring-ai-rag-postgres-pgvector-jieba:pg16` 复用）。

使用该镜像初始化全新数据库并启动 Spring AI RAG 后：

1. Flyway 迁移 `V1`、`V11`、`V43` 会自动启用 `vector`、`pg_trgm`、`pg_jieba`，并在 `rag_document_chunks` 上建立函数 GIN 索引 `idx_rag_document_chunks_search_vector_zh`（`to_tsvector('jiebacfg', chunk_text)`）。
2. 启动日志会出现以下特征行，表示中文混合全文检索已正式激活：

```text
Extensions detected: vector=true, pg_trgm=true, pg_jieba=true, zhparser=false
Fulltext search capabilities: jieba_fts=true (ext=true, index=true), english_fts=true (index=true), trigram=true (ext=true, index=true)
pg_jieba full-text search provider initialized (Chinese segmentation, indexed)
```

## 常见问题与排错

- **编译报缺少 `limonp` 或 `cppjieba` 头文件**：源码子模块未初始化。请在源码目录执行 `git submodule update --init --recursive`。
- **在已有数据库上后补启用 `pg_jieba`**：若库在未安装 `pg_jieba` 时已完成迁移，需手动执行 `CREATE EXTENSION IF NOT EXISTS pg_jieba;` 与 `CREATE INDEX IF NOT EXISTS idx_rag_document_chunks_search_vector_zh ON rag_document_chunks USING gin (to_tsvector('jiebacfg', chunk_text));` 后重启服务；开发测试环境建议直接新建干净数据库让 Flyway 自动完成建表与建索引。
- **挂载领域自定义词典**：如需针对专业术语优化切词，可将自定义词典挂载到 `/usr/share/postgresql/16/tsearch_data/` 并在启动参数中配置 `-c shared_preload_libraries=pg_jieba`。
