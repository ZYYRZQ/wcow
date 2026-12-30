package server

import (
	"context"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"sort"
	"testing"

	"github.com/modelcontextprotocol/go-sdk/mcp"
)

// newTestServer 启动带 /mcp 与 /healthz 路由的临时 HTTP 测试服务。
// 测试结束时通过 t.Cleanup 自动关闭服务。
func newTestServer(t *testing.T) *httptest.Server {
	t.Helper()
	mux := http.NewServeMux()
	mux.Handle("/mcp", Handler(New()))
	mux.Handle("/healthz", HealthHandler())
	testServer := httptest.NewServer(mux)
	t.Cleanup(testServer.Close)
	return testServer
}

// newSession 使用 MCP Streamable HTTP 客户端连接指定端点并返回会话。
// 连接失败时终止测试，测试结束时自动关闭会话。
func newSession(t *testing.T, endpoint string) *mcp.ClientSession {
	t.Helper()
	client := mcp.NewClient(&mcp.Implementation{Name: "wcow-test", Version: "0.1.0"}, nil)
	session, err := client.Connect(
		context.Background(),
		&mcp.StreamableClientTransport{Endpoint: endpoint, DisableStandaloneSSE: true},
		nil,
	)
	if err != nil {
		t.Fatalf("connect failed: %v", err)
	}
	t.Cleanup(func() {
		_ = session.Close()
	})
	return session
}

// TestListToolsReturnsSixContractTools 验证 tools/list 返回的六个工具名称与契约一致。
func TestListToolsReturnsSixContractTools(t *testing.T) {
	testServer := newTestServer(t)
	session := newSession(t, testServer.URL+"/mcp")
	result, err := session.ListTools(context.Background(), nil)
	if err != nil {
		t.Fatalf("list tools failed: %v", err)
	}
	names := make([]string, 0, len(result.Tools))
	for _, tool := range result.Tools {
		names = append(names, tool.Name)
	}
	sort.Strings(names)
	expected := []string{"chunk_code", "list_tree", "parse_diff", "read_file", "search_code", "write_file"}
	if len(names) != len(expected) {
		t.Fatalf("expected %d tools, got %d: %v", len(expected), len(names), names)
	}
	for index := range expected {
		if names[index] != expected[index] {
			t.Errorf("expected tool %q at %d, got %q", expected[index], index, names[index])
		}
	}
}

// TestCallToolReturnsNotImplemented 验证工具调用桩返回 isError=true 及标准错误结构。
// 断言错误码为 NOT_IMPLEMENTED、message 与 traceId 非空、retryable 为 false。
func TestCallToolReturnsNotImplemented(t *testing.T) {
	testServer := newTestServer(t)
	session := newSession(t, testServer.URL+"/mcp")
	result, err := session.CallTool(
		context.Background(),
		&mcp.CallToolParams{
			Name:      "read_file",
			Arguments: map[string]any{"project_id": "p1", "path": "a.go"},
		},
	)
	if err != nil {
		t.Fatalf("call tool failed: %v", err)
	}
	if !result.IsError {
		t.Fatalf("expected isError=true")
	}
	if len(result.Content) == 0 {
		t.Fatalf("expected text content")
	}
	text, ok := result.Content[0].(*mcp.TextContent)
	if !ok {
		t.Fatalf("expected text content, got %T", result.Content[0])
	}
	var payload map[string]any
	if err := json.Unmarshal([]byte(text.Text), &payload); err != nil {
		t.Fatalf("invalid error json: %v", err)
	}
	if payload["code"] != "NOT_IMPLEMENTED" {
		t.Errorf("expected NOT_IMPLEMENTED, got %v", payload["code"])
	}
	if payload["message"] == "" || payload["traceId"] == "" {
		t.Errorf("expected non-empty message and traceId: %v", payload)
	}
	if payload["retryable"] != false {
		t.Errorf("expected retryable=false, got %v", payload["retryable"])
	}
}

// TestInitializeNegotiatesUnifiedProtocolVersion 验证 initialize 协商结果为统一协议版本。
func TestInitializeNegotiatesUnifiedProtocolVersion(t *testing.T) {
	testServer := newTestServer(t)
	session := newSession(t, testServer.URL+"/mcp")
	if got := session.InitializeResult().ProtocolVersion; got != "2025-11-25" {
		t.Errorf("expected protocol version 2025-11-25, got %q", got)
	}
}

// TestHealthzReturnsOk 验证健康检查端点返回 200 及预期 JSON 内容。
func TestHealthzReturnsOk(t *testing.T) {
	request := httptest.NewRequest(http.MethodGet, "/healthz", nil)
	recorder := httptest.NewRecorder()
	HealthHandler().ServeHTTP(recorder, request)
	if recorder.Code != http.StatusOK {
		t.Fatalf("expected 200, got %d", recorder.Code)
	}
	var payload map[string]string
	if err := json.Unmarshal(recorder.Body.Bytes(), &payload); err != nil {
		t.Fatalf("invalid health json: %v", err)
	}
	if payload["status"] != "ok" || payload["service"] != "mcp-code" {
		t.Errorf("unexpected health payload: %v", payload)
	}
}
