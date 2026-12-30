use std::process::Command;

use serde_json::Value;

/// R-02：监听地址非法时二进制输出单行 ERROR JSON 并以退出码 1 结束。
#[test]
fn rs_07_bind_error_emits_single_json_line() {
    let output = Command::new(env!("CARGO_BIN_EXE_wcow-mcp-sandbox"))
        .env("WCOW_MCP_SANDBOX_ADDR", "invalid")
        .output()
        .expect("run binary");
    assert_eq!(output.status.code(), Some(1));
    let stdout = String::from_utf8(output.stdout).expect("utf8 stdout");
    let lines: Vec<&str> = stdout
        .lines()
        .filter(|line| !line.trim().is_empty())
        .collect();
    assert_eq!(lines.len(), 1, "unexpected stdout: {stdout}");
    let entry: Value = serde_json::from_str(lines[0]).expect("valid json log");
    assert_eq!(entry["level"], "ERROR");
    assert_eq!(entry["service"], "mcp-sandbox");
    assert_eq!(entry["message"], "mcp-sandbox failed");
    assert!(
        !entry["error"]["message"]
            .as_str()
            .expect("error message")
            .is_empty()
    );
    let stderr = String::from_utf8(output.stderr).expect("utf8 stderr");
    assert!(!stderr.contains("Error:"), "unexpected stderr: {stderr}");
}
