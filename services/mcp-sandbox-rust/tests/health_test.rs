use std::time::Duration;

use serde_json::{Value, json};
use tokio::io::{AsyncReadExt, AsyncWriteExt};
use tokio::net::TcpStream;

/// 启动真实 HTTP 服务并请求 /healthz，校验返回 200 与预期 JSON 内容。
#[tokio::test]
async fn rs_04_healthz_returns_ok() {
    // 绑定随机端口启动服务，避免与本地其他进程端口冲突。
    let listener = tokio::net::TcpListener::bind("127.0.0.1:0")
        .await
        .expect("bind listener");
    let addr = listener.local_addr().expect("listener addr");
    let handle = tokio::spawn(async move {
        axum::serve(listener, wcow_mcp_sandbox::server::router())
            .await
            .expect("serve router");
    });

    // 以原始 TCP 发送 HTTP/1.1 请求，验证完整响应报文。
    let mut stream = TcpStream::connect(addr).await.expect("connect");
    stream
        .write_all(b"GET /healthz HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\n\r\n")
        .await
        .expect("write request");
    let mut response = Vec::new();
    // 设置读取超时，防止服务异常时测试永久阻塞。
    tokio::time::timeout(Duration::from_secs(5), stream.read_to_end(&mut response))
        .await
        .expect("response timeout")
        .expect("read response");
    handle.abort();

    let response = String::from_utf8(response).expect("utf8 response");
    let (head, body) = response.split_once("\r\n\r\n").expect("http response");
    assert!(
        head.starts_with("HTTP/1.1 200"),
        "unexpected status line: {head}"
    );
    let body: Value = serde_json::from_str(body).expect("json body");
    assert_eq!(body, json!({"status": "ok", "service": "mcp-sandbox"}));
}
