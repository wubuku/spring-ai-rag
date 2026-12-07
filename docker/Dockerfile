# ============================================
# Spring AI RAG - Dockerfile
# Target: reproducible Java 21 image with a non-root runtime
# 支持 amd64/arm64 多架构
# ============================================

# Base images are overridable for mainland-China mirrors and private registries.
# Official defaults keep CI and third-party builds portable.
#
# 基线约束：只允许显式版本标签（禁止 `latest`），需要完全确定的发布时通过
# 构建参数传入带 digest 的引用，例如
# `--build-arg RUNTIME_IMAGE=eclipse-temurin:21-jre-alpine@sha256:<digest>`。
# 不要把临时镜像站或单架构 digest 写死在这里。
ARG MAVEN_IMAGE=maven:3.9-eclipse-temurin-21
ARG RUNTIME_IMAGE=eclipse-temurin:21-jre-alpine
ARG NODE_IMAGE=node:22-alpine
ARG MAVEN_MIRROR_URL=""

# ---- Stage 0: WebUI 构建（设计 token 门禁 + Vite 产物） ----
# 镜像内的 WebUI / widget.js 每次都由源码现构建，杜绝仓库里过期的静态快照与 404。
FROM ${NODE_IMAGE} AS webui-builder

WORKDIR /build

# design-system 不依赖 node_modules（tokens 脚本是纯 Node）；先复制它与 WebUI 的
# lockfile，让 `npm ci` 层在仅前端依赖变化时仍可命中缓存。
COPY design-system/ design-system/
COPY spring-ai-rag-webui/package*.json spring-ai-rag-webui/
RUN npm --prefix spring-ai-rag-webui ci --no-audit --no-fund

COPY spring-ai-rag-webui/ spring-ai-rag-webui/
# tokens:check 校验已提交的生成物与 tokens.json 一致；build 生成 dist/ 与 widget.js。
RUN npm --prefix design-system run tokens:check && \
    npm --prefix spring-ai-rag-webui run build

# ---- Stage 1: Maven 构建 ----
FROM ${MAVEN_IMAGE} AS builder

ARG MAVEN_MIRROR_URL
WORKDIR /build

# 复制 POM 文件
COPY pom.xml .
COPY spring-ai-rag-api/pom.xml spring-ai-rag-api/
COPY spring-ai-rag-core/pom.xml spring-ai-rag-core/
COPY spring-ai-rag-starter/pom.xml spring-ai-rag-starter/
COPY spring-ai-rag-documents/pom.xml spring-ai-rag-documents/
COPY spring-ai-rag-converter-docling/pom.xml spring-ai-rag-converter-docling/
COPY spring-ai-rag-cli/pom.xml spring-ai-rag-cli/
COPY demos/demo-basic-rag/pom.xml demos/demo-basic-rag/

# Optional Maven Central mirror for constrained regional networks.
RUN if [ -n "${MAVEN_MIRROR_URL}" ]; then \
      mkdir -p /root/.m2 && \
      printf '%s\n' \
        '<settings xmlns="http://maven.apache.org/SETTINGS/1.2.0">' \
        '  <mirrors>' \
        '    <mirror>' \
        '      <id>regional-central</id>' \
        '      <name>Regional Maven Central mirror</name>' \
        "      <url>${MAVEN_MIRROR_URL}</url>" \
        '      <mirrorOf>central</mirrorOf>' \
        '    </mirror>' \
        '  </mirrors>' \
        '</settings>' \
        > /root/.m2/settings.xml; \
    fi

# 复制源码
COPY . .

# 仓库里 static/webui 是历史快照：先清空，再放入 Stage 0 现构建的产物。
# 这样镜像内 WebUI 与 widget.js 永远和源码一致，不会出现静态资源 404。
RUN rm -rf spring-ai-rag-core/src/main/resources/static/webui && \
    mkdir -p spring-ai-rag-core/src/main/resources/static/webui
COPY --from=webui-builder /build/spring-ai-rag-webui/dist/ \
    spring-ai-rag-core/src/main/resources/static/webui/

# Install release artifacts, then package the standalone distribution app.
RUN mvn clean install -DskipTests -B && \
    mvn -f demos/demo-basic-rag/pom.xml clean package -DskipTests -B

# ---- Stage 2: non-root runtime ----
FROM ${RUNTIME_IMAGE} AS runtime

WORKDIR /app

RUN addgroup -S springairag && adduser -S -G springairag springairag

COPY --from=builder --chown=springairag:springairag \
    /build/demos/demo-basic-rag/target/demo-basic-rag-*.jar /app/app.jar

ENV JAVA_TOOL_OPTIONS="-XX:+UseG1GC \
  -XX:+UseContainerSupport \
  -XX:MaxRAMPercentage=75.0 \
  -XX:InitialRAMPercentage=50.0 \
  -XX:+ExitOnOutOfMemoryError \
  -Djava.security.egd=file:/dev/./urandom \
  --add-opens=java.base/java.lang=ALL-UNNAMED \
  --add-opens=java.base/java.lang.reflect=ALL-UNNAMED \
  --add-opens=java.base/java.util=ALL-UNNAMED \
  --add-opens=java.base/java.io=ALL-UNNAMED \
  --add-opens=java.base/java.net=ALL-UNNAMED \
  --add-opens=java.base/java.nio=ALL-UNNAMED \
  --add-opens=java.base/sun.nio.ch=ALL-UNNAMED \
  --add-opens=java.base/java.lang.invoke=ALL-UNNAMED"

EXPOSE 8081

USER springairag

# 运行时自检：只依赖 Alpine busybox 自带的 wget，镜像里不装 curl。
# 编排器可用同一端点做 liveness/readiness；`--start-period` 覆盖首次 Flyway 迁移。
HEALTHCHECK --interval=30s --timeout=5s --start-period=90s --retries=3 \
  CMD wget -q -O - http://127.0.0.1:8081/actuator/health >/dev/null 2>&1 || exit 1

ENTRYPOINT ["java", "-jar", "/app/app.jar"]
