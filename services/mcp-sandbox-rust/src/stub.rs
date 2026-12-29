use std::sync::atomic::{AtomicU64, Ordering};
use std::time::{SystemTime, UNIX_EPOCH};

use serde_json::json;

/// 进程内单调递增的追踪序号，用于保证 traceId 在纳秒相同时仍唯一。
static TRACE_COUNTER: AtomicU64 = AtomicU64::new(1);

/// 生成指定工具的未实现错误 JSON 字符串。
///
/// 参数 `tool` 为工具名称，用于拼接错误消息。
/// 返回值为包含 code、message、traceId、retryable 四个字段的 JSON 文本，
/// 其中 traceId 由当前纳秒时间戳与自增序号拼接而成。
pub fn stub_error(tool: &str) -> String {
    // 读取当前 Unix 纳秒时间戳；若系统时间早于纪元则回退为 0。
    let nanos = SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_nanos())
        .unwrap_or_default();
    // 以宽松内存序自增序号，仅用于标识唯一性，不承担同步语义。
    let seq = TRACE_COUNTER.fetch_add(1, Ordering::Relaxed);
    let trace_id = format!("{nanos:x}-{seq:x}");
    json!({
        "code": "NOT_IMPLEMENTED",
        "message": format!("{tool} is not implemented"),
        "traceId": trace_id,
        "retryable": false
    })
    .to_string()
}
