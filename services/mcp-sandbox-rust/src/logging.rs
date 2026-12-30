//! mcp-sandbox 统一 JSON 日志与链路追踪模块。
//!
//! 提供任务局部追踪上下文、请求追踪中间件、追踪头解析以及自定义 tracing JSON 格式化器。

use std::fmt;
use std::time::Instant;

use axum::extract::Request;
use axum::http::{HeaderName, HeaderValue};
use axum::middleware::Next;
use axum::response::Response;
use chrono::{FixedOffset, Utc};
use serde_json::{Map, Value};
use tracing::{Event, Level, Subscriber, field::Field, field::Visit};
use tracing_subscriber::fmt::format::Writer;
use tracing_subscriber::fmt::{FmtContext, FormatEvent, FormatFields};
use tracing_subscriber::registry::LookupSpan;
use uuid::Uuid;

/// 链路追踪上下文。
#[derive(Clone, Debug)]
pub struct TraceContext {
    /// 跨服务透传的链路追踪标识。
    pub trace_id: String,
    /// 当前服务在单条 trace 内的业务步骤序号。
    pub step: u64,
}

tokio::task_local! {
    /// 当前异步任务绑定的追踪上下文。
    pub static TRACE: TraceContext;
}

/// 解析追踪请求头。
///
/// `trace_id` 去除首尾空白后为空时生成去除连字符的 UUID v4；
/// `step_header` 解析为 u64，失败或为 0 时取 1。
pub fn resolve_trace(trace_id: Option<&str>, step_header: Option<&str>) -> TraceContext {
    let normalized = trace_id.map(str::trim).unwrap_or("");
    let trace_id = if normalized.is_empty() {
        Uuid::new_v4().simple().to_string()
    } else {
        normalized.to_string()
    };
    let step = step_header
        .map(str::trim)
        .and_then(|value| value.parse::<u64>().ok())
        .filter(|value| *value > 0)
        .unwrap_or(1);
    TraceContext { trace_id, step }
}

/// 解析后的日志级别过滤配置。
pub struct ResolvedLogFilter {
    /// 传给 EnvFilter 的过滤指令。
    pub directive: String,
    /// 规范化后的生效级别名，用于启动日志输出。
    pub level_name: &'static str,
    /// WCOW_LOG_LEVEL 是否为非法值并已回退 INFO。
    pub invalid: bool,
}

/// 解析日志级别过滤配置。
///
/// 优先级：`WCOW_LOG_LEVEL` > `RUST_LOG` > `info`。`WCOW_LOG_LEVEL` 大小写不敏感，
/// 仅允许 DEBUG/INFO/WARN/ERROR，非法值回退 INFO 并标记 `invalid`；空白视为未设置。
pub fn resolve_log_filter_from(
    wcow_log_level: Option<&str>,
    rust_log: Option<&str>,
) -> ResolvedLogFilter {
    if let Some(raw) = wcow_log_level
        .map(str::trim)
        .filter(|value| !value.is_empty())
    {
        return match raw.to_ascii_uppercase().as_str() {
            "DEBUG" => ResolvedLogFilter {
                directive: "debug".to_string(),
                level_name: "DEBUG",
                invalid: false,
            },
            "INFO" => ResolvedLogFilter {
                directive: "info".to_string(),
                level_name: "INFO",
                invalid: false,
            },
            "WARN" => ResolvedLogFilter {
                directive: "warn".to_string(),
                level_name: "WARN",
                invalid: false,
            },
            "ERROR" => ResolvedLogFilter {
                directive: "error".to_string(),
                level_name: "ERROR",
                invalid: false,
            },
            _ => ResolvedLogFilter {
                directive: "info".to_string(),
                level_name: "INFO",
                invalid: true,
            },
        };
    }
    if let Some(raw) = rust_log.map(str::trim).filter(|value| !value.is_empty()) {
        let level_name = match raw.to_ascii_lowercase().as_str() {
            "debug" => "DEBUG",
            "info" => "INFO",
            "warn" => "WARN",
            "error" => "ERROR",
            _ => "INFO",
        };
        return ResolvedLogFilter {
            directive: raw.to_string(),
            level_name,
            invalid: false,
        };
    }
    ResolvedLogFilter {
        directive: "info".to_string(),
        level_name: "INFO",
        invalid: false,
    }
}

/// 读取环境变量解析日志级别过滤配置。
pub fn resolve_log_filter() -> ResolvedLogFilter {
    let wcow_log_level = std::env::var("WCOW_LOG_LEVEL").ok();
    let rust_log = std::env::var("RUST_LOG").ok();
    resolve_log_filter_from(wcow_log_level.as_deref(), rust_log.as_deref())
}

/// 初始化输出到标准输出的统一 JSON 日志订阅器，并替换默认 panic 输出为 JSON 日志。
/// 级别过滤优先读 WCOW_LOG_LEVEL，未设置回退 RUST_LOG，再回退 info；启动时输出生效级别。
pub fn init_logging(service: &'static str) {
    let resolved = resolve_log_filter();
    let filter = tracing_subscriber::EnvFilter::new(resolved.directive);
    tracing_subscriber::fmt()
        .with_writer(std::io::stdout)
        .with_env_filter(filter)
        .event_format(JsonLogFormatter::new(service))
        .init();
    install_panic_hook();
    if resolved.invalid {
        tracing::warn!(
            raw = %std::env::var("WCOW_LOG_LEVEL").unwrap_or_default(),
            "WCOW_LOG_LEVEL 非法，回退 INFO"
        );
    }
    tracing::info!(effectiveLevel = resolved.level_name, "日志级别已生效");
}

/// 记录带 error 对象的 ERROR 日志，供服务入口与请求处理统一调用。
pub fn log_error(message: &str, error: &dyn fmt::Display) {
    tracing::error!(error = %error, message = message);
}

/// 安装 panic hook，将 panic 信息通过 tracing 输出为 JSON 错误日志。
fn install_panic_hook() {
    std::panic::set_hook(Box::new(|info| {
        tracing::error!(error = %info, panic = %info, "panic");
    }));
}

/// 请求追踪中间件：解析或生成追踪上下文，回写响应头并记录访问日志。
pub async fn trace_middleware(req: Request, next: Next) -> Response {
    let trace = resolve_trace(
        req.headers()
            .get("X-Trace-Id")
            .and_then(|value| value.to_str().ok()),
        req.headers()
            .get("X-Trace-Step")
            .and_then(|value| value.to_str().ok()),
    );
    let start = Instant::now();
    let method = req.method().as_str().to_string();
    let path = req.uri().path().to_string();
    let trace_for_scope = trace.clone();
    TRACE
        .scope(trace_for_scope, async move {
            let mut response = next.run(req).await;
            if let Ok(value) = HeaderValue::from_str(&trace.trace_id) {
                response
                    .headers_mut()
                    .insert(HeaderName::from_static("x-trace-id"), value);
            }
            if let Ok(value) = HeaderValue::from_str(&trace.step.to_string()) {
                response
                    .headers_mut()
                    .insert(HeaderName::from_static("x-trace-step"), value);
            }
            let status = response.status().as_u16();
            // 健康检查成功请求不记录访问日志，避免容器探针产生日志噪声
            if path == "/healthz" && status < 400 {
                return response;
            }
            let duration_ms = start.elapsed().as_millis() as u64;
            // 按响应状态码映射访问日志级别
            if status >= 500 {
                tracing::error!(
                    method = method.as_str(),
                    path = path.as_str(),
                    status = status as u64,
                    durationMs = duration_ms,
                    "request completed"
                );
            } else if status >= 400 {
                tracing::warn!(
                    method = method.as_str(),
                    path = path.as_str(),
                    status = status as u64,
                    durationMs = duration_ms,
                    "request completed"
                );
            } else {
                tracing::info!(
                    method = method.as_str(),
                    path = path.as_str(),
                    status = status as u64,
                    durationMs = duration_ms,
                    "request completed"
                );
            }
            response
        })
        .await
}

/// 自定义 tracing JSON 事件格式化器。
pub struct JsonLogFormatter {
    /// 日志中的 service 字段固定值。
    service: &'static str,
}

impl JsonLogFormatter {
    /// 创建指定服务标识的格式化器。
    pub fn new(service: &'static str) -> Self {
        Self { service }
    }
}

impl<S, N> FormatEvent<S, N> for JsonLogFormatter
where
    S: Subscriber + for<'a> LookupSpan<'a>,
    N: for<'a> FormatFields<'a> + 'static,
{
    /// 将 tracing 事件格式化为单行 JSON 写入输出。
    fn format_event(
        &self,
        _ctx: &FmtContext<'_, S, N>,
        mut writer: Writer<'_>,
        event: &Event<'_>,
    ) -> fmt::Result {
        let mut visitor = FieldVisitor::default();
        event.record(&mut visitor);

        let offset = FixedOffset::east_opt(8 * 3600).expect("valid offset");
        let timestamp = Utc::now()
            .with_timezone(&offset)
            .format("%Y-%m-%dT%H:%M:%S%.3f+08:00")
            .to_string();

        let mut map = Map::new();
        map.insert("timestamp".to_string(), Value::String(timestamp));
        map.insert(
            "level".to_string(),
            Value::String(normalize_level(*event.metadata().level()).to_string()),
        );
        map.insert(
            "service".to_string(),
            Value::String(self.service.to_string()),
        );
        if let Ok(trace) = TRACE.try_with(|trace| trace.clone()) {
            map.insert("traceId".to_string(), Value::String(trace.trace_id));
            map.insert("step".to_string(), Value::Number(trace.step.into()));
        }
        map.insert(
            "logger".to_string(),
            Value::String(event.metadata().target().to_string()),
        );
        map.insert(
            "message".to_string(),
            Value::String(visitor.message.unwrap_or_default()),
        );
        if let Some(error) = visitor.error {
            let mut error_map = Map::new();
            error_map.insert("type".to_string(), Value::String("Error".to_string()));
            error_map.insert("message".to_string(), Value::String(error));
            map.insert("error".to_string(), Value::Object(error_map));
        }
        for (key, value) in visitor.extra {
            map.insert(key, value);
        }
        let line = serde_json::to_string(&Value::Object(map)).map_err(|_| fmt::Error)?;
        writeln!(writer, "{line}")
    }
}

/// 将 tracing 级别归一为日志契约允许的级别名称。
fn normalize_level(level: Level) -> &'static str {
    match level {
        Level::TRACE => "DEBUG",
        Level::DEBUG => "DEBUG",
        Level::INFO => "INFO",
        Level::WARN => "WARN",
        Level::ERROR => "ERROR",
    }
}

/// 收集 tracing 事件字段的访问器。
#[derive(Default)]
struct FieldVisitor {
    /// 事件消息文本。
    message: Option<String>,
    /// error 字段文本。
    error: Option<String>,
    /// 其余附加业务字段。
    extra: Map<String, Value>,
}

impl FieldVisitor {
    /// 按字段名写入字符串值。
    fn record_text(&mut self, field: &Field, value: String) {
        match field.name() {
            "message" => self.message = Some(value),
            "error" => self.error = Some(value),
            name => {
                self.extra.insert(name.to_string(), Value::String(value));
            }
        }
    }
}

impl Visit for FieldVisitor {
    /// 记录 Debug 格式化字段，统一转换为字符串。
    fn record_debug(&mut self, field: &Field, value: &dyn fmt::Debug) {
        self.record_text(field, format!("{value:?}"));
    }

    /// 记录字符串字段。
    fn record_str(&mut self, field: &Field, value: &str) {
        self.record_text(field, value.to_string());
    }

    /// 记录布尔字段。
    fn record_bool(&mut self, field: &Field, value: bool) {
        let name = field.name();
        if name == "message" {
            self.message = Some(value.to_string());
        } else {
            self.extra.insert(name.to_string(), Value::Bool(value));
        }
    }

    /// 记录有符号整数字段。
    fn record_i64(&mut self, field: &Field, value: i64) {
        let name = field.name();
        if name == "message" {
            self.message = Some(value.to_string());
        } else {
            self.extra
                .insert(name.to_string(), Value::Number(value.into()));
        }
    }

    /// 记录无符号整数字段。
    fn record_u64(&mut self, field: &Field, value: u64) {
        let name = field.name();
        if name == "message" {
            self.message = Some(value.to_string());
        } else {
            self.extra
                .insert(name.to_string(), Value::Number(value.into()));
        }
    }

    /// 记录浮点字段。
    fn record_f64(&mut self, field: &Field, value: f64) {
        let name = field.name();
        if name == "message" {
            self.message = Some(value.to_string());
        } else if let Some(number) = serde_json::Number::from_f64(value) {
            self.extra.insert(name.to_string(), Value::Number(number));
        }
    }
}

#[cfg(test)]
mod tests {
    use std::io::{self, Write};
    use std::sync::{Arc, Mutex};

    use tracing_subscriber::fmt::MakeWriter;

    use super::*;

    /// 测试用共享缓冲写入器。
    #[derive(Clone)]
    struct BufferWriter(Arc<Mutex<Vec<u8>>>);

    impl Write for BufferWriter {
        fn write(&mut self, buf: &[u8]) -> io::Result<usize> {
            self.0.lock().expect("lock buffer").extend_from_slice(buf);
            Ok(buf.len())
        }

        fn flush(&mut self) -> io::Result<()> {
            Ok(())
        }
    }

    impl<'a> MakeWriter<'a> for BufferWriter {
        type Writer = BufferWriter;

        fn make_writer(&'a self) -> Self::Writer {
            self.clone()
        }
    }

    /// 在测试订阅器下执行闭包并返回捕获的日志文本。
    fn capture_logs<F: FnOnce()>(closure: F) -> String {
        let buffer = Arc::new(Mutex::new(Vec::<u8>::new()));
        let subscriber = tracing_subscriber::fmt()
            .with_writer(BufferWriter(buffer.clone()))
            .with_max_level(Level::TRACE)
            .event_format(JsonLogFormatter::new("mcp-sandbox"))
            .finish();
        tracing::subscriber::with_default(subscriber, closure);
        let bytes = buffer.lock().expect("lock buffer").clone();
        String::from_utf8(bytes).expect("utf8 logs")
    }

    /// 将日志文本解析为 JSON 对象列表。
    fn parse_logs(text: &str) -> Vec<Value> {
        text.lines()
            .filter(|line| !line.trim().is_empty())
            .map(|line| serde_json::from_str::<Value>(line).expect("valid json log"))
            .collect()
    }

    /// 校验时间戳符合 +08:00 毫秒格式。
    fn assert_timestamp(value: &Value) {
        let timestamp = value["timestamp"].as_str().expect("timestamp string");
        let bytes = timestamp.as_bytes();
        assert_eq!(bytes.len(), 29, "unexpected timestamp {timestamp}");
        assert!(timestamp.ends_with("+08:00"));
        assert_eq!(&timestamp[10..11], "T");
        assert_eq!(&timestamp[19..20], ".");
    }

    /// R-01：TRACE 作用域内日志输出追踪字段与附加业务字段。
    #[tokio::test]
    async fn r_01_log_in_trace_scope() {
        let text = TRACE
            .scope(
                TraceContext {
                    trace_id: "t-rs-1".to_string(),
                    step: 2,
                },
                async {
                    let buffer = Arc::new(Mutex::new(Vec::<u8>::new()));
                    let subscriber = tracing_subscriber::fmt()
                        .with_writer(BufferWriter(buffer.clone()))
                        .with_max_level(Level::TRACE)
                        .event_format(JsonLogFormatter::new("mcp-sandbox"))
                        .finish();
                    tracing::subscriber::with_default(subscriber, || {
                        tracing::info!(method = "GET", status = 200, "request completed");
                    });
                    let bytes = buffer.lock().expect("lock buffer").clone();
                    String::from_utf8(bytes).expect("utf8 logs")
                },
            )
            .await;
        let logs = parse_logs(&text);
        assert_eq!(logs.len(), 1);
        let entry = &logs[0];
        assert_timestamp(entry);
        assert_eq!(entry["level"], "INFO");
        assert_eq!(entry["service"], "mcp-sandbox");
        assert!(entry.get("env").is_none());
        assert!(
            entry["logger"]
                .as_str()
                .expect("logger string")
                .starts_with("wcow_mcp_sandbox")
        );
        assert_eq!(entry["message"], "request completed");
        assert_eq!(entry["traceId"], "t-rs-1");
        assert_eq!(entry["step"], 2);
        assert_eq!(entry["method"], "GET");
        assert_eq!(entry["status"], 200);
    }

    /// R-02：无追踪上下文时错误对象格式与 TRACE 级别归一。
    #[test]
    fn r_02_log_without_trace_and_error_field() {
        let text = capture_logs(|| {
            tracing::warn!(error = "boom", "failed");
            tracing::trace!("noise");
        });
        let logs = parse_logs(&text);
        assert_eq!(logs.len(), 2);
        let warn = &logs[0];
        assert_eq!(warn["level"], "WARN");
        assert!(warn.get("traceId").is_none());
        assert!(warn.get("step").is_none());
        assert_eq!(warn["error"]["type"], "Error");
        assert_eq!(warn["error"]["message"], "boom");
        let trace = &logs[1];
        assert_eq!(trace["level"], "DEBUG");
    }

    /// R-06：panic hook 输出单行 JSON 错误日志且不输出默认明文 panic 行。
    #[test]
    fn r_06_panic_hook_outputs_json() {
        let buffer = Arc::new(Mutex::new(Vec::<u8>::new()));
        let subscriber = tracing_subscriber::fmt()
            .with_writer(BufferWriter(buffer.clone()))
            .with_max_level(Level::TRACE)
            .event_format(JsonLogFormatter::new("mcp-sandbox"))
            .finish();
        let result = tracing::subscriber::with_default(subscriber, || {
            install_panic_hook();
            std::panic::catch_unwind(|| panic!("boom"))
        });
        assert!(result.is_err());
        let bytes = buffer.lock().expect("lock buffer").clone();
        let text = String::from_utf8(bytes).expect("utf8 logs");
        let logs = parse_logs(&text);
        assert_eq!(logs.len(), 1);
        let entry = &logs[0];
        assert_eq!(entry["level"], "ERROR");
        assert_eq!(entry["service"], "mcp-sandbox");
        assert_eq!(entry["message"], "panic");
        assert!(
            entry["error"]["message"]
                .as_str()
                .expect("error message")
                .contains("boom")
        );
        assert!(
            entry["panic"]
                .as_str()
                .expect("panic field")
                .contains("boom")
        );
    }

    /// R-02：log_error 输出单行 ERROR JSON 日志。
    #[test]
    fn r_07_log_error_outputs_single_json_line() {
        let text = capture_logs(|| {
            log_error("bind failed", &"address in use");
        });
        let logs = parse_logs(&text);
        assert_eq!(logs.len(), 1);
        let entry = &logs[0];
        assert_eq!(entry["level"], "ERROR");
        assert_eq!(entry["service"], "mcp-sandbox");
        assert_eq!(entry["message"], "bind failed");
        assert_eq!(entry["error"]["message"], "address in use");
    }

    /// R-03：resolve_trace 生成与复用规则。
    #[test]
    fn r_03_resolve_trace_rules() {
        let empty = resolve_trace(None, None);
        assert_eq!(empty.trace_id.len(), 32);
        assert!(!empty.trace_id.contains('-'));
        assert_eq!(empty.step, 1);
        let blank = resolve_trace(Some("   "), None);
        assert_eq!(blank.trace_id.len(), 32);
        assert!(!blank.trace_id.contains('-'));
        for header in [
            None,
            Some(""),
            Some("abc"),
            Some("0"),
            Some("-1"),
            Some("18446744073709551616"),
        ] {
            let trace = resolve_trace(Some("t-rs-3"), header);
            assert_eq!(trace.trace_id, "t-rs-3");
            assert_eq!(trace.step, 1);
        }
        let valid = resolve_trace(Some("t-rs-3"), Some("9"));
        assert_eq!(valid.trace_id, "t-rs-3");
        assert_eq!(valid.step, 9);
    }

    /// R-08：日志级别解析优先级 WCOW_LOG_LEVEL > RUST_LOG > info 与非法值回退。
    #[test]
    fn r_08_resolve_log_filter_priority_and_fallback() {
        let from_wcow = resolve_log_filter_from(Some("debug"), Some("warn"));
        assert_eq!(from_wcow.directive, "debug");
        assert_eq!(from_wcow.level_name, "DEBUG");
        assert!(!from_wcow.invalid);

        let from_rust = resolve_log_filter_from(None, Some("warn"));
        assert_eq!(from_rust.directive, "warn");
        assert_eq!(from_rust.level_name, "WARN");
        assert!(!from_rust.invalid);

        let blank_wcow = resolve_log_filter_from(Some("  "), Some("error"));
        assert_eq!(blank_wcow.directive, "error");
        assert_eq!(blank_wcow.level_name, "ERROR");

        let default_filter = resolve_log_filter_from(None, None);
        assert_eq!(default_filter.directive, "info");
        assert_eq!(default_filter.level_name, "INFO");
        assert!(!default_filter.invalid);

        let invalid = resolve_log_filter_from(Some("verbose"), None);
        assert_eq!(invalid.directive, "info");
        assert_eq!(invalid.level_name, "INFO");
        assert!(invalid.invalid);
    }

    /// R-09：EnvFilter 按解析出的级别阈值过滤低级别日志。
    #[test]
    fn r_09_log_level_threshold_filters_info() {
        let resolved = resolve_log_filter_from(Some("WARN"), None);
        let buffer = Arc::new(Mutex::new(Vec::<u8>::new()));
        let subscriber = tracing_subscriber::fmt()
            .with_writer(BufferWriter(buffer.clone()))
            .with_env_filter(tracing_subscriber::EnvFilter::new(resolved.directive))
            .event_format(JsonLogFormatter::new("mcp-sandbox"))
            .finish();
        tracing::subscriber::with_default(subscriber, || {
            tracing::info!("info-hidden");
            tracing::warn!("warn-visible");
        });
        let bytes = buffer.lock().expect("lock buffer").clone();
        let text = String::from_utf8(bytes).expect("utf8 logs");
        let logs = parse_logs(&text);
        assert_eq!(logs.len(), 1);
        assert_eq!(logs[0]["level"], "WARN");
        assert_eq!(logs[0]["message"], "warn-visible");
    }
}
