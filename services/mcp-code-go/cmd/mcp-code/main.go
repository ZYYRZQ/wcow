// mcp-code 服务入口：启动 MCP Streamable HTTP 服务并暴露健康检查端点。
package main

import (
	"log"
	"log/slog"
	"net/http"
	"os"

	"wcow/mcp-code-go/internal/logging"
	"wcow/mcp-code-go/internal/server"
)

// main 初始化统一 JSON 日志、读取监听地址并启动带追踪中间件的 HTTP 服务。
// 监听地址由环境变量 WCOW_MCP_CODE_ADDR 控制，默认 ":9101"。
// 服务启动失败时记录错误并以退出码 1 结束进程。
func main() {
	rawLevel := os.Getenv(logging.LevelEnvKey)
	_, levelName, invalid := logging.ResolveLevel(rawLevel)
	logger := logging.New("mcp-code")
	slog.SetDefault(logger)
	log.SetOutput(logging.StdLogWriter(logger))
	// 启动时输出当前生效级别，非法配置先输出 WARN 提示已回退 INFO
	if invalid {
		logger.Warn("WCOW_LOG_LEVEL 非法，回退 INFO", "raw", rawLevel)
	}
	logger.Info("日志级别已生效", "effectiveLevel", levelName)
	addr := os.Getenv("WCOW_MCP_CODE_ADDR")
	if addr == "" {
		addr = ":9101"
	}
	mux := http.NewServeMux()
	// 注册 MCP 协议端点与健康检查端点。
	mux.Handle("/mcp", server.Handler(server.New()))
	mux.Handle("/healthz", server.HealthHandler())
	slog.Info("mcp-code listening", "addr", addr)
	// 使用 http.Server 显式指定 ErrorLog，使 HTTP 内部错误与处理器 panic 栈输出为 JSON
	httpServer := &http.Server{
		Addr:     addr,
		Handler:  server.TraceMiddleware(mux),
		ErrorLog: log.New(logging.StdLogWriter(logger), "", 0),
	}
	if err := httpServer.ListenAndServe(); err != nil {
		slog.Error("mcp-code stopped", "error", err)
		os.Exit(1)
	}
}
