# ===========================================
# MyAgent 前端 Dockerfile (Nginx 静态服务)
# 构建上下文: frontend/
# ===========================================

# ---- Stage 1: 构建 Vue 应用 ----
FROM node:22-alpine3.23 AS builder
WORKDIR /build

# 代理配置（通过 build-arg 传入）
ARG HTTP_PROXY
ARG HTTPS_PROXY
ARG NO_PROXY
ENV HTTP_PROXY=${HTTP_PROXY} \
    HTTPS_PROXY=${HTTPS_PROXY} \
    NO_PROXY=${NO_PROXY}

# 使用国内 npm 镜像加速
RUN npm config set registry https://registry.npmmirror.com

# 先复制依赖配置，利用缓存
COPY package.json package-lock.json* ./
RUN npm ci --silent

# 复制源码并构建
COPY . ./
RUN npm run build

# ---- Stage 2: Nginx 运行 ----
FROM nginx:1.29.4-alpine3.23

# 复制构建产物
COPY --from=builder /build/dist /usr/share/nginx/html

# 复制 nginx 配置
COPY nginx.conf /etc/nginx/conf.d/default.conf

# 健康检查
HEALTHCHECK --interval=30s --timeout=3s --start-period=5s --retries=3 \
  CMD wget -qO- http://127.0.0.1:80/ 2>/dev/null || exit 1

EXPOSE 80

CMD ["nginx", "-g", "daemon off;"]
