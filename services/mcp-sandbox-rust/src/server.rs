use std::borrow::Cow;
use std::sync::Arc;

use axum::{Json, Router, routing::get};
use rmcp::{
    ErrorData as McpError, RoleServer, ServerHandler,
    model::{
        CallToolRequestParams, CallToolResponse, CallToolResult, ContentBlock, Implementation,
        JsonObject, ListToolsResult, PaginatedRequestParams, ProtocolVersion, ServerCapabilities,
        ServerConfig, Tool,
    },
    service::RequestContext,
    transport::streamable_http_server::{
        StreamableHttpServerConfig, StreamableHttpService, session::local::LocalSessionManager,
    },
};
use serde_json::{Value, json};

use crate::contract::spec::ToolSpec;
use crate::contract::tools_gen::TOOLS;
use crate::stub::stub_error;

/// 沙箱 MCP 服务端状态对象，无内部字段，可按请求克隆共享。
#[derive(Clone, Default)]
pub struct SandboxServer;

impl SandboxServer {
    /// 创建新的沙箱服务端实例。
    pub fn new() -> Self {
        Self
    }

    /// 根据生成的契约清单构造 tools/list 响应结果。
    /// 返回包含全部沙箱工具定义的工具列表。
    pub fn list_tools_result(&self) -> ListToolsResult {
        let tools = TOOLS.iter().map(build_tool).collect();
        ListToolsResult::with_all_items(tools)
    }

    /// 构造指定工具的调用结果，当前统一返回未实现错误。
    /// 参数 `name` 为被调用的工具名称，错误内容以文本块形式返回。
    pub fn call_tool_result(&self, name: &str) -> CallToolResult {
        CallToolResult::error(vec![ContentBlock::text(stub_error(name))])
    }
}

/// 将单个工具契约转换为 rmcp 的 Tool 定义。
/// 输入与输出 Schema 需为合法 JSON 对象，否则直接 panic，表示契约数据非法。
fn build_tool(spec: &ToolSpec) -> Tool {
    let input_schema: JsonObject =
        serde_json::from_str(spec.input_schema).expect("tool input schema must be a JSON object");
    let output_schema: JsonObject =
        serde_json::from_str(spec.output_schema).expect("tool output schema must be a JSON object");
    Tool::new(spec.name, spec.description, Arc::new(input_schema))
        .with_raw_output_schema(Arc::new(output_schema))
}

/// 实现 rmcp 的 ServerHandler 协议，对外提供工具列表与工具调用能力。
impl ServerHandler for SandboxServer {
    /// 返回服务端基本信息与能力声明，当前仅启用 tools 能力。
    fn get_info(&self) -> ServerConfig {
        ServerConfig::new(ServerCapabilities::builder().enable_tools().build())
            .with_server_info(Implementation::new(
                "wcow-mcp-sandbox",
                env!("CARGO_PKG_VERSION"),
            ))
            .with_protocol_version(ProtocolVersion::V_2025_11_25)
    }

    /// 返回服务端支持的全部 MCP 协议版本，仅保留统一版本 2025-11-25。
    fn supported_protocol_versions(&self) -> Cow<'static, [ProtocolVersion]> {
        Cow::Owned(vec![ProtocolVersion::V_2025_11_25])
    }

    /// 处理 tools/list 请求，忽略分页参数，返回全部契约工具。
    async fn list_tools(
        &self,
        _request: Option<PaginatedRequestParams>,
        _context: RequestContext<RoleServer>,
    ) -> Result<ListToolsResult, McpError> {
        Ok(self.list_tools_result())
    }

    /// 处理 tools/call 请求，忽略调用参数，按工具名返回未实现错误。
    async fn call_tool(
        &self,
        request: CallToolRequestParams,
        _context: RequestContext<RoleServer>,
    ) -> Result<CallToolResponse, McpError> {
        Ok(self.call_tool_result(request.name.as_ref()).into())
    }
}

/// 健康检查处理函数，固定返回 {"status":"ok","service":"mcp-sandbox"}。
async fn healthz() -> Json<Value> {
    Json(json!({"status": "ok", "service": "mcp-sandbox"}))
}

/// 构建服务的 axum 路由。
/// 挂载 /mcp 的 Streamable HTTP MCP 服务与 /healthz 健康检查端点，
/// 并限制可访问的主机名为本机及服务名，防止 DNS 重绑定。
pub fn router() -> Router {
    let session_manager = Arc::new(LocalSessionManager::default());
    let config = StreamableHttpServerConfig::default().with_allowed_hosts([
        "localhost",
        "127.0.0.1",
        "::1",
        "mcp-sandbox",
    ]);
    let service = StreamableHttpService::new(|| Ok(SandboxServer::new()), session_manager, config);
    Router::new()
        .route_service("/mcp", service)
        .route("/healthz", get(healthz))
}

#[cfg(test)]
mod tests {
    use super::*;

    /// 校验 tools/list 返回 run_test 与 get_coverage 两个工具。
    #[test]
    fn rs_01_list_tools_returns_run_test_and_get_coverage() {
        let server = SandboxServer::new();
        let result = server.list_tools_result();
        let mut names: Vec<&str> = result.tools.iter().map(|tool| tool.name.as_ref()).collect();
        names.sort();
        assert_eq!(names, vec!["get_coverage", "run_test"]);
    }

    /// 校验 run_test 调用返回 isError=true 及标准未实现错误结构。
    #[test]
    fn rs_02_call_tool_run_test_returns_not_implemented_error() {
        let server = SandboxServer::new();
        let result = server.call_tool_result("run_test");
        assert_eq!(result.is_error, Some(true));
        let text = result
            .content
            .first()
            .and_then(|block| block.as_text())
            .expect("text content");
        let body: Value = serde_json::from_str(&text.text).expect("valid error json");
        assert_eq!(body["code"], "NOT_IMPLEMENTED");
        assert_eq!(body["message"], "run_test is not implemented");
        assert_eq!(body["retryable"], false);
        assert!(!body["traceId"].as_str().unwrap_or("").is_empty());
    }

    /// 校验服务端声明的协议版本与支持列表仅包含统一版本 2025-11-25。
    #[test]
    fn rs_05_supported_protocol_versions_only_unified() {
        let server = SandboxServer::new();
        assert_eq!(
            server.get_info().protocol_version,
            ProtocolVersion::V_2025_11_25
        );
        assert_eq!(
            server.supported_protocol_versions().as_ref(),
            [ProtocolVersion::V_2025_11_25]
        );
    }
}
