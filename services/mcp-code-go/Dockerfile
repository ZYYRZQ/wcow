# 第一阶段：使用 Go 1.25 镜像编译 mcp-code 静态二进制。
FROM golang:1.25 AS build

WORKDIR /src

# 先复制依赖清单并下载模块，充分利用构建缓存。
COPY go.mod go.sum ./
ENV GOPROXY=https://goproxy.cn,direct
RUN go mod download

COPY . .

# 禁用 CGO 并去除路径信息，生成可移植的静态二进制。
RUN CGO_ENABLED=0 go build -trimpath -o /out/mcp-code ./cmd/mcp-code

# 第二阶段：基于 alpine 构建精简运行镜像。
FROM alpine:3.22

# 创建非 root 用户运行服务进程。
RUN adduser -D -u 10001 app

COPY --from=build /out/mcp-code /usr/local/bin/mcp-code

USER app

# 暴露 MCP HTTP 服务默认端口。
EXPOSE 9101

ENTRYPOINT ["/usr/local/bin/mcp-code"]
