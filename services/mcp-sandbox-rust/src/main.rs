use std::env;

use wcow_mcp_sandbox::logging::init_logging;
use wcow_mcp_sandbox::server;

/// 服务入口：初始化统一 JSON 日志、读取监听地址并启动基于 axum 的 MCP HTTP 服务。
/// 监听地址由环境变量 WCOW_MCP_SANDBOX_ADDR 控制，默认 0.0.0.0:9103。
#[tokio::main]
async fn main() -> Result<(), Box<dyn std::error::Error>> {
    init_logging("mcp-sandbox");
    let addr = env::var("WCOW_MCP_SANDBOX_ADDR").unwrap_or_else(|_| "0.0.0.0:9103".to_string());
    let listener = tokio::net::TcpListener::bind(&addr).await?;
    tracing::info!(addr = %addr, "mcp-sandbox listening");
    axum::serve(listener, server::router()).await?;
    Ok(())
}
