// Package server 组装 mcp-code 服务的 MCP 实例、HTTP 处理器与健康检查端点。
package server

import (
	"encoding/json"
	"net/http"

	"github.com/modelcontextprotocol/go-sdk/mcp"

	"wcow/mcp-code-go/internal/contract"
	"wcow/mcp-code-go/internal/tools"
)

// protocolVersion 为 mcp-code 服务端唯一支持的 MCP 协议版本。
const protocolVersion = "2025-11-25"

// New 创建并初始化 mcp-code 的 MCP 服务端实例。
// 服务端标识为 mcp-code/0.1.0，仅支持统一协议版本，并注册契约清单中的全部工具。
func New() *mcp.Server {
	server := mcp.NewServer(
		&mcp.Implementation{Name: "mcp-code", Version: "0.1.0"},
		&mcp.ServerOptions{SupportedProtocolVersions: []string{protocolVersion}},
	)
	tools.Register(server, contract.Tools)
	return server
}

// Handler 将 MCP 服务端包装为基于 Streamable HTTP 的 HTTP 处理器。
// 参数 server 为共享的 MCP 服务端实例，所有请求复用同一实例。
func Handler(server *mcp.Server) http.Handler {
	return mcp.NewStreamableHTTPHandler(func(_ *http.Request) *mcp.Server {
		return server
	}, nil)
}

// HealthHandler 返回健康检查端点处理器。
// 响应固定为 JSON：{"status":"ok","service":"mcp-code"}。
func HealthHandler() http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, _ *http.Request) {
		w.Header().Set("Content-Type", "application/json")
		_ = json.NewEncoder(w).Encode(map[string]string{"status": "ok", "service": "mcp-code"})
	})
}
