// mcp-code 服务入口：启动 MCP Streamable HTTP 服务并暴露健康检查端点。
package main

import (
	"log/slog"
	"net/http"
	"os"

	"wcow/mcp-code-go/internal/server"
)

// main 初始化结构化日志、读取监听地址并启动 HTTP 服务。
// 监听地址由环境变量 WCOW_MCP_CODE_ADDR 控制，默认 ":9101"。
// 服务启动失败时记录错误并以退出码 1 结束进程。
func main() {
	// 日志统一以 JSON 格式输出到标准输出，符合容器内日志规范。
	slog.SetDefault(slog.New(slog.NewJSONHandler(os.Stdout, nil)))
	addr := os.Getenv("WCOW_MCP_CODE_ADDR")
	if addr == "" {
		addr = ":9101"
	}
	mux := http.NewServeMux()
	// 注册 MCP 协议端点与健康检查端点。
	mux.Handle("/mcp", server.Handler(server.New()))
	mux.Handle("/healthz", server.HealthHandler())
	slog.Info("mcp-code listening", "addr", addr)
	if err := http.ListenAndServe(addr, mux); err != nil {
		slog.Error("mcp-code stopped", "error", err)
		os.Exit(1)
	}
}
