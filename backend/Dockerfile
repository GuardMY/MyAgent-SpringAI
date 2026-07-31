# ===========================================
# MyAgent 后端 Dockerfile (多阶段构建)
# 构建上下文: backend/
# ===========================================

# ---- Stage 1: 构建 ----
FROM maven:3.9-eclipse-temurin-17-alpine AS builder
WORKDIR /build

# 复制 Maven 配置：并行下载 + 镜像加速
COPY settings-docker.xml /root/.m2/settings.xml

# 先复制 pom.xml，利用 Docker 缓存层加速依赖下载
COPY pom.xml .
# BuildKit 缓存挂载：~/.m2 在多次构建间持久化，pom 不变时跳过下载
RUN --mount=type=cache,target=/root/.m2 \
    mvn dependency:resolve -DincludeScope=runtime -B \
    && mvn dependency:resolve-plugins -B

# 复制源码并构建
COPY src ./src
RUN --mount=type=cache,target=/root/.m2 \
    mvn clean package -DskipTests -B

# ---- Stage 2: 运行 ----
FROM eclipse-temurin:17-jre-alpine
WORKDIR /app

# 创建非 root 用户
RUN addgroup -S appgroup && adduser -S appuser -G appgroup

# 复制构建产物
COPY --from=builder /build/target/*.jar app.jar

USER appuser
EXPOSE 8080

ENTRYPOINT ["java", \
  "-XX:+UseG1GC", \
  "-XX:MaxRAMPercentage=75.0", \
  "-Djava.security.egd=file:/dev/./urandom", \
  "-jar", "app.jar"]
