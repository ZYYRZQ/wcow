# 第一阶段：使用稳定版 Rust 镜像构建发布二进制。
FROM public.ecr.aws/docker/library/rust:latest AS builder
WORKDIR /app
COPY Cargo.toml Cargo.lock rust-toolchain.toml ./
COPY src ./src
# 使用锁定依赖构建 release 产物，保证构建可复现。
RUN cargo build --release --locked

# 第二阶段：基于精简 Debian 镜像运行服务。
FROM debian:bookworm-slim
# 安装 CA 证书与 curl，供健康检查与 HTTPS 请求使用。
RUN apt-get update \
    && apt-get install -y --no-install-recommends ca-certificates curl \
    && rm -rf /var/lib/apt/lists/*
COPY --from=builder /app/target/release/wcow-mcp-sandbox /usr/local/bin/wcow-mcp-sandbox
# 暴露 MCP HTTP 服务默认端口。
EXPOSE 9103
CMD ["wcow-mcp-sandbox"]
