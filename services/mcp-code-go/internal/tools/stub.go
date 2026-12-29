package tools

import (
	"context"
	"encoding/json"

	"github.com/modelcontextprotocol/go-sdk/mcp"

	"wcow/mcp-code-go/internal/contract"
)

// Register 将契约清单中的全部工具注册到 MCP 服务端。
// 每个工具当前以桩实现响应：调用时返回 isError=true 及 NOT_IMPLEMENTED 错误 JSON。
// 参数 server 为目标 MCP 服务端，specs 为待注册的工具契约列表。
func Register(server *mcp.Server, specs []contract.ToolSpec) {
	for _, spec := range specs {
		// 复制工具名到局部变量，供闭包捕获，避免循环变量被后续迭代覆盖。
		name := spec.Name
		tool := &mcp.Tool{
			Name:         spec.Name,
			Description:  spec.Description,
			InputSchema:  spec.InputSchema,
			OutputSchema: spec.OutputSchema,
		}
		// 注册工具处理函数：忽略请求参数，统一返回未实现错误。
		server.AddTool(tool, func(_ context.Context, _ *mcp.CallToolRequest) (*mcp.CallToolResult, error) {
			// 将错误结构序列化为 JSON 文本，作为错误内容返回给调用方。
			payload, err := json.Marshal(stubError(name))
			if err != nil {
				return nil, err
			}
			return &mcp.CallToolResult{
				IsError: true,
				Content: []mcp.Content{&mcp.TextContent{Text: string(payload)}},
			}, nil
		})
	}
}
