package server

import (
	"encoding/json"
	"io"
	"log/slog"
	"net/http"
	"net/http/httptest"
	"os"
	"regexp"
	"strings"
	"testing"

	"wcow/mcp-code-go/internal/logging"
)

// timestampPattern 校验访问日志时间戳格式。
var timestampPattern = regexp.MustCompile(`^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}\.\d{3}\+08:00$`)

// uuidPattern 校验生成的 traceId 为无连字符 UUID 格式。
var uuidPattern = regexp.MustCompile(`^[0-9a-f]{32}$`)

// captureStdout 在测试期间重定向标准输出并返回写入内容。
func captureStdout(t *testing.T, fn func()) string {
	t.Helper()
	original := os.Stdout
	reader, writer, err := os.Pipe()
	if err != nil {
		t.Fatalf("create pipe failed: %v", err)
	}
	os.Stdout = writer
	fn()
	if err := writer.Close(); err != nil {
		t.Fatalf("close writer failed: %v", err)
	}
	os.Stdout = original
	data, err := io.ReadAll(reader)
	if err != nil {
		t.Fatalf("read stdout failed: %v", err)
	}
	_ = reader.Close()
	return string(data)
}

// parseLogs 解析捕获的 JSON 日志行。
func parseLogs(t *testing.T, output string) []map[string]any {
	t.Helper()
	trimmed := strings.TrimSpace(output)
	if trimmed == "" {
		t.Fatalf("expected logs, got empty")
	}
	lines := strings.Split(trimmed, "\n")
	result := make([]map[string]any, 0, len(lines))
	for _, line := range lines {
		var entry map[string]any
		if err := json.Unmarshal([]byte(line), &entry); err != nil {
			t.Fatalf("invalid json line %q: %v", line, err)
		}
		result = append(result, entry)
	}
	return result
}

// get 发送 GET 请求并返回响应与响应体文本。
func get(t *testing.T, url string, headers map[string]string) (*http.Response, string) {
	t.Helper()
	request, err := http.NewRequest(http.MethodGet, url, nil)
	if err != nil {
		t.Fatalf("create request failed: %v", err)
	}
	for key, value := range headers {
		request.Header.Set(key, value)
	}
	response, err := http.DefaultClient.Do(request)
	if err != nil {
		t.Fatalf("request failed: %v", err)
	}
	defer func() {
		if closeErr := response.Body.Close(); closeErr != nil {
			t.Errorf("close body failed: %v", closeErr)
		}
	}()
	body, err := io.ReadAll(response.Body)
	if err != nil {
		t.Fatalf("read body failed: %v", err)
	}
	return response, string(body)
}

// TestTraceMiddlewareInjectsContext 验证无头与合法头请求的响应头及处理器日志追踪字段。
func TestTraceMiddlewareInjectsContext(t *testing.T) {
	handler := http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		slog.InfoContext(r.Context(), "handler log")
		_, _ = w.Write([]byte("ok"))
	})
	server := httptest.NewServer(TraceMiddleware(handler))
	defer server.Close()

	var firstResponse, secondResponse *http.Response
	var firstBody, secondBody string
	output := captureStdout(t, func() {
		previous := slog.Default()
		slog.SetDefault(logging.New("mcp-code"))
		defer slog.SetDefault(previous)
		firstResponse, firstBody = get(t, server.URL, nil)
		secondResponse, secondBody = get(t, server.URL, map[string]string{
			"X-Trace-Id":   "t-go-4",
			"X-Trace-Step": "3",
		})
	})

	if firstBody != "ok" || secondBody != "ok" {
		t.Errorf("unexpected bodies: %q %q", firstBody, secondBody)
	}
	firstTraceID := firstResponse.Header.Get("X-Trace-Id")
	if !uuidPattern.MatchString(firstTraceID) {
		t.Errorf("expected uuid trace id, got %q", firstTraceID)
	}
	if firstResponse.Header.Get("X-Trace-Step") != "1" {
		t.Errorf("expected step 1, got %q", firstResponse.Header.Get("X-Trace-Step"))
	}
	if secondResponse.Header.Get("X-Trace-Id") != "t-go-4" {
		t.Errorf("expected t-go-4, got %q", secondResponse.Header.Get("X-Trace-Id"))
	}
	if secondResponse.Header.Get("X-Trace-Step") != "3" {
		t.Errorf("expected step 3, got %q", secondResponse.Header.Get("X-Trace-Step"))
	}

	handlerLogs := make([]map[string]any, 0)
	for _, entry := range parseLogs(t, output) {
		if entry["message"] == "handler log" {
			handlerLogs = append(handlerLogs, entry)
		}
	}
	if len(handlerLogs) != 2 {
		t.Fatalf("expected 2 handler logs, got %d", len(handlerLogs))
	}
	if handlerLogs[0]["traceId"] != firstTraceID || handlerLogs[0]["step"] != float64(1) {
		t.Errorf("unexpected first handler log: %v", handlerLogs[0])
	}
	if handlerLogs[1]["traceId"] != "t-go-4" || handlerLogs[1]["step"] != float64(3) {
		t.Errorf("unexpected second handler log: %v", handlerLogs[1])
	}
}

// TestTraceMiddlewareInvalidStep 验证非法步骤头归一为 1。
func TestTraceMiddlewareInvalidStep(t *testing.T) {
	handler := http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		_, _ = w.Write([]byte("ok"))
	})
	server := httptest.NewServer(TraceMiddleware(handler))
	defer server.Close()

	var response *http.Response
	output := captureStdout(t, func() {
		previous := slog.Default()
		slog.SetDefault(logging.New("mcp-code"))
		defer slog.SetDefault(previous)
		response, _ = get(t, server.URL, map[string]string{
			"X-Trace-Id":   "t-go-5",
			"X-Trace-Step": "x",
		})
	})
	if response.Header.Get("X-Trace-Step") != "1" {
		t.Errorf("expected step 1, got %q", response.Header.Get("X-Trace-Step"))
	}
	logs := parseLogs(t, output)
	var access map[string]any
	for _, entry := range logs {
		if entry["message"] == "request completed" {
			access = entry
		}
	}
	if access == nil {
		t.Fatalf("expected access log, got %v", logs)
	}
	if access["traceId"] != "t-go-5" || access["step"] != float64(1) {
		t.Errorf("unexpected access log: %v", access)
	}
}

// TestTraceMiddlewareStatusLevels 验证状态码保留、响应体不变与访问日志级别映射。
func TestTraceMiddlewareStatusLevels(t *testing.T) {
	handler := http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		status := http.StatusOK
		switch r.URL.Path {
		case "/404":
			status = http.StatusNotFound
		case "/500":
			status = http.StatusInternalServerError
		}
		w.Header().Set("X-Custom", "value")
		w.WriteHeader(status)
		_, _ = w.Write([]byte("body"))
	})
	server := httptest.NewServer(TraceMiddleware(handler))
	defer server.Close()

	var responses []*http.Response
	var bodies []string
	output := captureStdout(t, func() {
		previous := slog.Default()
		slog.SetDefault(logging.New("mcp-code"))
		defer slog.SetDefault(previous)
		for _, path := range []string{"/200", "/404", "/500"} {
			response, body := get(t, server.URL+path, nil)
			responses = append(responses, response)
			bodies = append(bodies, body)
		}
	})
	expectedStatuses := []int{200, 404, 500}
	for index, response := range responses {
		if response.StatusCode != expectedStatuses[index] {
			t.Errorf("expected status %d, got %d", expectedStatuses[index], response.StatusCode)
		}
		if bodies[index] != "body" {
			t.Errorf("expected body preserved, got %q", bodies[index])
		}
		if response.Header.Get("X-Trace-Id") == "" {
			t.Errorf("expected trace header on response")
		}
	}
	expectedLevels := []string{"INFO", "WARN", "ERROR"}
	accessLogs := make([]map[string]any, 0)
	for _, entry := range parseLogs(t, output) {
		if entry["message"] == "request completed" {
			accessLogs = append(accessLogs, entry)
		}
	}
	if len(accessLogs) != 3 {
		t.Fatalf("expected 3 access logs, got %d", len(accessLogs))
	}
	for index, entry := range accessLogs {
		if entry["level"] != expectedLevels[index] {
			t.Errorf("expected level %s, got %v", expectedLevels[index], entry["level"])
		}
		if entry["status"] != float64(expectedStatuses[index]) {
			t.Errorf("expected status %d, got %v", expectedStatuses[index], entry["status"])
		}
		duration, ok := entry["durationMs"].(float64)
		if !ok || duration < 0 {
			t.Errorf("expected non-negative durationMs, got %v", entry["durationMs"])
		}
		timestamp, _ := entry["timestamp"].(string)
		if !timestampPattern.MatchString(timestamp) {
			t.Errorf("unexpected timestamp %q", timestamp)
		}
	}
}
