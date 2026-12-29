// Package contract 定义 mcp-code 服务的工具契约数据结构，
// 并暴露由 wcow-tools generate-stubs 生成的工具清单。
package contract

import "encoding/json"

// ToolSpec 描述单个 MCP 工具在契约中的静态元信息。
// 各字段直接对应 contracts/mcp/tools 下的 JSON 契约定义。
type ToolSpec struct {
	// Name 为工具名称，需与契约文件中的 name 字段一致。
	Name string
	// Description 为工具描述，需与契约文件中的 description 字段一致。
	Description string
	// InputSchema 为工具的输入 JSON Schema 原始内容，保持 JSON 对象格式。
	InputSchema json.RawMessage
	// OutputSchema 为工具的输出 JSON Schema 原始内容，保持 JSON 对象格式。
	OutputSchema json.RawMessage
}
