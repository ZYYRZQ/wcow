/// 单个 MCP 工具在契约中的静态元信息。
/// 各字段直接对应 contracts/mcp/tools 下的 JSON 契约定义。
pub struct ToolSpec {
    /// 工具名称，需与契约文件中的 name 字段一致。
    pub name: &'static str,
    /// 工具描述，需与契约文件中的 description 字段一致。
    pub description: &'static str,
    /// 输入 JSON Schema 文本，需与契约文件中的 inputSchema 一致。
    pub input_schema: &'static str,
    /// 输出 JSON Schema 文本，需与契约文件中的 outputSchema 一致。
    pub output_schema: &'static str,
}
