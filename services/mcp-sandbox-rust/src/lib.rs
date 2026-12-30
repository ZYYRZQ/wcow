//! wcow 沙箱 MCP 服务库：提供契约定义、MCP 服务端实现与错误桩。

/// 契约模块：包含工具规格定义与生成的工具清单。
pub mod contract;
/// 日志与追踪模块：统一 JSON 日志格式化、追踪上下文与中间件。
pub mod logging;
/// MCP 服务端模块：组装工具列表、工具调用与 HTTP 路由。
pub mod server;
/// 错误桩模块：生成未实现工具的统一错误响应。
pub mod stub;
