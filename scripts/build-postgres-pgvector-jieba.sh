#!/usr/bin/env bash
# One-click source build (and optional smoke test) for a self-contained
# PostgreSQL 16 + pgvector + pg_jieba Docker image.
#
# Usage:
#   ./scripts/build-postgres-pgvector-jieba.sh --verify
#   ./scripts/build-postgres-pgvector-jieba.sh --china --verify
#   ./scripts/build-postgres-pgvector-jieba.sh --tag spring-ai-rag-postgres-pgvector-jieba:pg16 --arch arm64 --verify
#   ./scripts/build-postgres-pgvector-jieba.sh --source-dir /path/to/pg_jieba --verify
set -euo pipefail

REPO_ROOT="$(cd "$(dirname "$0")/.." && pwd -P)"
DOCKERFILE="${REPO_ROOT}/docker/Dockerfile.postgres-pgvector-jieba"

IMAGE_TAG="${IMAGE_TAG:-spring-ai-rag-postgres-pgvector-jieba:pg16}"
BASE_IMAGE="${BASE_IMAGE:-pgvector/pgvector:pg16}"
PG_MAJOR="${PG_MAJOR:-16}"
MIRROR_BASE_URL="${MIRROR_BASE_URL:-}"
APT_MIRROR="${APT_MIRROR:-}"
PG_JIEBA_REPO="${PG_JIEBA_REPO:-https://github.com/jaiminpan/pg_jieba.git}"
PG_JIEBA_REF="${PG_JIEBA_REF:-}"
SOURCE_DIR="${PG_JIEBA_SOURCE_DIR:-}"
ARCH="${DOCKER_ARCH:-$(uname -m)}"
NO_CACHE=0
USE_OFFICIAL=0
USE_CHINA=0
RETAG_BASE=0
RUN_VERIFY=0

case "$ARCH" in
  x86_64) ARCH=amd64 ;;
  aarch64) ARCH=arm64 ;;
esac

usage() {
  cat <<'EOF'
Usage: ./scripts/build-postgres-pgvector-jieba.sh [options]

Options:
  -t, --tag IMAGE:TAG        Output image tag (default: spring-ai-rag-postgres-pgvector-jieba:pg16)
  -a, --arch ARCH            Target architecture: amd64 or arm64 (default: current machine)
      --base-image IMAGE     Base PostgreSQL+pgvector image (default: pgvector/pgvector:pg16)
      --pg-major VERSION     PostgreSQL major version (default: 16)
      --source-dir DIR       Use an existing local pg_jieba source directory (with submodules)
      --pg-jieba-repo URL    Git repository URL for pg_jieba (default: https://github.com/jaiminpan/pg_jieba.git)
      --pg-jieba-ref REF     Optional branch, tag, or commit to checkout after cloning
      --china                Mainland-China preset (docker.m.daocloud.io + Tsinghua Debian APT mirror, with fallback)
      --mirror PREFIX        Registry mirror prefix for base image (e.g. docker.m.daocloud.io)
      --retag-base           Also `docker tag` the mirrored base image as --base-image locally
      --apt-mirror URL       Optional Debian APT mirror URL inside builder stage
      --official             Pull base image directly from Docker Hub (ignores --china / --mirror)
      --no-cache             Disable Docker build cache
      --verify               Run an ephemeral container smoke test after building
  -h, --help                 Show this help message

Environment overrides:
  IMAGE_TAG, BASE_IMAGE, PG_MAJOR, DOCKER_ARCH, MIRROR_BASE_URL,
  APT_MIRROR, PG_JIEBA_REPO, PG_JIEBA_REF, PG_JIEBA_SOURCE_DIR
EOF
}

while [[ $# -gt 0 ]]; do
  case "$1" in
    -t|--tag)
      IMAGE_TAG="${2:?--tag requires IMAGE:TAG}"
      shift 2
      ;;
    -a|--arch)
      ARCH="${2:?--arch requires amd64 or arm64}"
      shift 2
      ;;
    --base-image)
      BASE_IMAGE="${2:?--base-image requires IMAGE}"
      shift 2
      ;;
    --pg-major)
      PG_MAJOR="${2:?--pg-major requires VERSION}"
      shift 2
      ;;
    --source-dir)
      SOURCE_DIR="${2:?--source-dir requires DIR}"
      shift 2
      ;;
    --pg-jieba-repo)
      PG_JIEBA_REPO="${2:?--pg-jieba-repo requires URL}"
      shift 2
      ;;
    --pg-jieba-ref)
      PG_JIEBA_REF="${2:?--pg-jieba-ref requires REF}"
      shift 2
      ;;
    --china)
      USE_CHINA=1
      shift
      ;;
    --mirror)
      MIRROR_BASE_URL="${2:?--mirror requires PREFIX}"
      shift 2
      ;;
    --retag-base)
      RETAG_BASE=1
      shift
      ;;
    --apt-mirror)
      APT_MIRROR="${2:?--apt-mirror requires URL}"
      shift 2
      ;;
    --official)
      USE_OFFICIAL=1
      shift
      ;;
    --no-cache)
      NO_CACHE=1
      shift
      ;;
    --verify)
      RUN_VERIFY=1
      shift
      ;;
    -h|--help)
      usage
      exit 0
      ;;
    *)
      echo "Unknown option: $1" >&2
      usage >&2
      exit 2
      ;;
  esac
done

if [[ "$ARCH" != "amd64" && "$ARCH" != "arm64" ]]; then
  echo "Unsupported architecture: $ARCH (expected amd64 or arm64)" >&2
  exit 2
fi

if [[ "$USE_CHINA" == "1" && "$USE_OFFICIAL" != "1" ]]; then
  if [[ -z "$MIRROR_BASE_URL" ]]; then
    MIRROR_BASE_URL="docker.m.daocloud.io"
  fi
  if [[ -z "$APT_MIRROR" ]]; then
    APT_MIRROR="https://mirrors.tuna.tsinghua.edu.cn/debian"
  fi
fi

for cmd in docker git; do
  if ! command -v "$cmd" >/dev/null 2>&1; then
    echo "Missing required command: $cmd" >&2
    exit 1
  fi
done

if [[ ! -f "$DOCKERFILE" ]]; then
  echo "Dockerfile not found: $DOCKERFILE" >&2
  exit 1
fi

PLATFORM="linux/${ARCH}"
TMP_DIR=""
VERIFY_CONTAINER=""

cleanup() {
  if [[ -n "$VERIFY_CONTAINER" ]]; then
    docker rm -f "$VERIFY_CONTAINER" >/dev/null 2>&1 || true
  fi
  if [[ -n "$TMP_DIR" && -d "$TMP_DIR" ]]; then
    rm -rf "$TMP_DIR"
  fi
}
trap cleanup EXIT

prepare_source() {
  if [[ -n "$SOURCE_DIR" ]]; then
    if [[ ! -d "$SOURCE_DIR" ]]; then
      echo "Provided --source-dir does not exist: $SOURCE_DIR" >&2
      exit 1
    fi
    BUILD_CONTEXT="$(cd "$SOURCE_DIR" && pwd -P)"
    echo "[source] Using local pg_jieba directory: $BUILD_CONTEXT"
  else
    TMP_DIR="$(mktemp -d "/tmp/pg-jieba-src.XXXXXX")"
    BUILD_CONTEXT="${TMP_DIR}/pg_jieba"
    echo "[source] Cloning pg_jieba (with submodules) on host: $PG_JIEBA_REPO"
    git clone --recursive --depth 1 "$PG_JIEBA_REPO" "$BUILD_CONTEXT"
    if [[ -n "$PG_JIEBA_REF" ]]; then
      echo "[source] Checking out ref: $PG_JIEBA_REF"
      git -C "$BUILD_CONTEXT" fetch --depth 1 origin "$PG_JIEBA_REF"
      git -C "$BUILD_CONTEXT" checkout FETCH_HEAD
      git -C "$BUILD_CONTEXT" submodule update --init --recursive --depth 1
    fi
  fi

  if [[ ! -f "${BUILD_CONTEXT}/CMakeLists.txt" ]]; then
    echo "Invalid pg_jieba source directory (missing CMakeLists.txt): $BUILD_CONTEXT" >&2
    exit 1
  fi
  if [[ ! -d "${BUILD_CONTEXT}/libjieba/include" || ! -d "${BUILD_CONTEXT}/libjieba/deps/limonp/include" ]]; then
    echo "Submodules are missing in $BUILD_CONTEXT (expected libjieba/ and libjieba/deps/limonp/)." >&2
    echo "Run: git -C \"$BUILD_CONTEXT\" submodule update --init --recursive" >&2
    exit 1
  fi
}

RESOLVED_BASE_IMAGE="$BASE_IMAGE"
pull_base_image() {
  if docker image inspect "$BASE_IMAGE" >/dev/null 2>&1; then
    local local_arch
    local_arch="$(docker image inspect "$BASE_IMAGE" --format '{{.Architecture}}' 2>/dev/null || true)"
    if [[ "$local_arch" == "$ARCH" ]]; then
      echo "[base] Reusing local cached base image: $BASE_IMAGE (arch=$local_arch)"
      RESOLVED_BASE_IMAGE="$BASE_IMAGE"
      return
    fi
  fi

  if [[ "$USE_OFFICIAL" != "1" && -n "$MIRROR_BASE_URL" ]]; then
    local mirror_image="${MIRROR_BASE_URL%/}/${BASE_IMAGE}"
    echo "[base] Pulling from mirror: $mirror_image ($PLATFORM)"
    if docker pull --platform "$PLATFORM" "$mirror_image"; then
      if [[ "$RETAG_BASE" == "1" ]]; then
        echo "[base] Retagging $mirror_image -> $BASE_IMAGE"
        docker tag "$mirror_image" "$BASE_IMAGE"
        RESOLVED_BASE_IMAGE="$BASE_IMAGE"
      else
        RESOLVED_BASE_IMAGE="$mirror_image"
      fi
      return
    fi
    echo "[base] WARNING: mirror pull failed; falling back to official $BASE_IMAGE" >&2
  fi

  echo "[base] Pulling base image: $BASE_IMAGE ($PLATFORM)"
  docker pull --platform "$PLATFORM" "$BASE_IMAGE"
  RESOLVED_BASE_IMAGE="$BASE_IMAGE"
}

verify_image() {
  VERIFY_CONTAINER="pg-jieba-verify-$$"
  echo "[verify] Starting ephemeral container: $VERIFY_CONTAINER"
  docker run -d \
    --name "$VERIFY_CONTAINER" \
    --platform "$PLATFORM" \
    -e POSTGRES_PASSWORD=verify_only_local_pass \
    -e POSTGRES_DB=jieba_verify \
    "$IMAGE_TAG" >/dev/null

  local ready=0
  for _ in $(seq 1 30); do
    if docker exec "$VERIFY_CONTAINER" pg_isready -U postgres -d jieba_verify >/dev/null 2>&1; then
      ready=1
      break
    fi
    sleep 1
  done
  if [[ "$ready" != "1" ]]; then
    echo "[verify] PostgreSQL failed to become ready within 30s" >&2
    docker logs --tail 40 "$VERIFY_CONTAINER" >&2 || true
    exit 1
  fi

  echo "[verify] Checking available extensions (vector, pg_trgm, pg_jieba)..."
  docker exec "$VERIFY_CONTAINER" psql -U postgres -d jieba_verify -v ON_ERROR_STOP=1 -c "
    SELECT name, default_version
    FROM pg_available_extensions
    WHERE name IN ('vector', 'pg_trgm', 'pg_jieba')
    ORDER BY name;
  "

  echo "[verify] Enabling extensions and testing vector distance + jiebacfg Chinese segmentation..."
  local vec_out jieba_out
  vec_out="$(docker exec "$VERIFY_CONTAINER" psql -U postgres -d jieba_verify -At -v ON_ERROR_STOP=1 -c "
    CREATE EXTENSION IF NOT EXISTS vector;
    CREATE EXTENSION IF NOT EXISTS pg_trgm;
    CREATE EXTENSION IF NOT EXISTS pg_jieba;
    SELECT round(('[1,2,3]'::vector <=> '[4,5,6]'::vector)::numeric, 6);
  " | tail -n 1)"
  jieba_out="$(docker exec "$VERIFY_CONTAINER" psql -U postgres -d jieba_verify -At -v ON_ERROR_STOP=1 -c "
    SELECT to_tsvector('jiebacfg', '基于Spring AI RAG的中文混合检索与全文分词测试');
  ")"

  echo "[verify] vector cosine distance: $vec_out"
  echo "[verify] jiebacfg tsvector:      $jieba_out"

  if [[ -z "$vec_out" ]]; then
    echo "[verify] pgvector smoke check failed (empty distance)" >&2
    exit 1
  fi
  if [[ "$jieba_out" != *"中文"* || "$jieba_out" != *"检索"* ]]; then
    echo "[verify] pg_jieba segmentation check failed: $jieba_out" >&2
    exit 1
  fi
  echo "[verify] PASS: vector + pg_trgm + pg_jieba verified."
}

prepare_source
pull_base_image

echo "[build] Configuration:"
echo "  platform:   $PLATFORM"
echo "  base_image: $RESOLVED_BASE_IMAGE"
echo "  pg_major:   $PG_MAJOR"
echo "  apt_mirror: ${APT_MIRROR:-default Debian}"
echo "  context:    $BUILD_CONTEXT"
echo "  dockerfile: $DOCKERFILE"
echo "  output_tag: $IMAGE_TAG"

BUILD_ARGS=(
  --file "$DOCKERFILE"
  --platform "$PLATFORM"
  --build-arg "BASE_IMAGE=${RESOLVED_BASE_IMAGE}"
  --build-arg "PG_MAJOR=${PG_MAJOR}"
  --tag "$IMAGE_TAG"
)
if [[ -n "$APT_MIRROR" ]]; then
  BUILD_ARGS+=(--build-arg "APT_MIRROR=${APT_MIRROR}")
fi
if [[ "$NO_CACHE" == "1" ]]; then
  BUILD_ARGS+=(--no-cache)
fi

docker build "${BUILD_ARGS[@]}" "$BUILD_CONTEXT"
docker image inspect "$IMAGE_TAG" \
  --format '[done] image={{.RepoTags}} arch={{.Architecture}} size={{.Size}}'

if [[ "$RUN_VERIFY" == "1" ]]; then
  verify_image
fi
