package logging

import (
	"context"
	"encoding/json"
	"io"
	"log"
	"log/slog"
	"os"
	"regexp"
	"strings"
	"testing"
)

// timestampPattern 校验日志时间戳为 +08:00 毫秒精度格式。
var timestampPattern = regexp.MustCompile(`^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}\.\d{3}\+08:00$`)

// uuidPattern 校验 traceId 为 32 位无连字符 UUID 格式。
var uuidPattern = regexp.MustCompile(`^[0-9a-f]{32}$`)

// captureStdout 在测试期间将标准输出重定向到管道并返回写入内容。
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

// parseLines 将捕获的多行 JSON 输出解析为映射列表。
func parseLines(t *testing.T, output string) []map[string]any {
	t.Helper()
	trimmed := strings.TrimSpace(output)
	if trimmed == "" {
		t.Fatalf("expected log output, got empty")
	}
	lines := strings.Split(trimmed, "\n")
	parsed := make([]map[string]any, 0, len(lines))
	for _, line := range lines {
		var item map[string]any
		if err := json.Unmarshal([]byte(line), &item); err != nil {
			t.Fatalf("invalid json line %q: %v", line, err)
		}
		parsed = append(parsed, item)
	}
	return parsed
}

// TestLoggingWithTraceAndLevels 验证带追踪上下文与不同级别日志的字段格式。
func TestLoggingWithTraceAndLevels(t *testing.T) {
	output := captureStdout(t, func() {
		logger := New("mcp-code")
		ctx := WithTrace(context.Background(), TraceContext{TraceID: "t-go-1", Step: 2})
		logger.InfoContext(ctx, "request completed")
		logger.Warn("warn message")
	})
	logs := parseLines(t, output)
	if len(logs) != 2 {
		t.Fatalf("expected 2 logs, got %d", len(logs))
	}
	info := logs[0]
	if info["level"] != "INFO" || info["service"] != "mcp-code" {
		t.Errorf("unexpected info log: %v", info)
	}
	if info["traceId"] != "t-go-1" || info["step"] != float64(2) {
		t.Errorf("expected trace fields, got %v", info)
	}
	if info["message"] != "request completed" {
		t.Errorf("unexpected message: %v", info["message"])
	}
	if _, ok := info["env"]; ok {
		t.Errorf("env field should not exist: %v", info)
	}
	if _, ok := info["time"]; ok {
		t.Errorf("time key should be renamed: %v", info)
	}
	if _, ok := info["msg"]; ok {
		t.Errorf("msg key should be renamed: %v", info)
	}
	timestamp, _ := info["timestamp"].(string)
	if !timestampPattern.MatchString(timestamp) {
		t.Errorf("unexpected timestamp: %q", timestamp)
	}
	warn := logs[1]
	if warn["level"] != "WARN" {
		t.Errorf("expected WARN level, got %v", warn["level"])
	}
	if _, ok := warn["traceId"]; ok {
		t.Errorf("warn without context should not have traceId: %v", warn)
	}
}

// TestLoggingWithoutTrace 验证无追踪上下文时仅输出公共字段与消息。
func TestLoggingWithoutTrace(t *testing.T) {
	output := captureStdout(t, func() {
		logger := New("mcp-code")
		logger.Info("startup")
	})
	logs := parseLines(t, output)
	if len(logs) != 1 {
		t.Fatalf("expected 1 log, got %d", len(logs))
	}
	entry := logs[0]
	if entry["message"] != "startup" || entry["service"] != "mcp-code" {
		t.Errorf("unexpected log: %v", entry)
	}
	if _, ok := entry["traceId"]; ok {
		t.Errorf("startup log should not have traceId: %v", entry)
	}
	if _, ok := entry["step"]; ok {
		t.Errorf("startup log should not have step: %v", entry)
	}
	if len(entry) != 4 {
		t.Errorf("expected only common fields, got %v", entry)
	}
}

// TestResolveTraceRules 验证追踪头解析与非法值归一规则。
func TestResolveTraceRules(t *testing.T) {
	emptyTrace := ResolveTrace("", "")
	if !uuidPattern.MatchString(emptyTrace.TraceID) {
		t.Errorf("expected generated uuid, got %q", emptyTrace.TraceID)
	}
	if emptyTrace.Step != 1 {
		t.Errorf("expected default step 1, got %d", emptyTrace.Step)
	}
	blankTrace := ResolveTrace("   ", "")
	if !uuidPattern.MatchString(blankTrace.TraceID) {
		t.Errorf("expected generated uuid for blank trace, got %q", blankTrace.TraceID)
	}
	for _, header := range []string{"", "abc", "0", "-1", "99999999999999999999"} {
		trace := ResolveTrace("t-go-3", header)
		if trace.TraceID != "t-go-3" {
			t.Errorf("expected trace id reused for step %q, got %q", header, trace.TraceID)
		}
		if trace.Step != 1 {
			t.Errorf("expected step 1 for header %q, got %d", header, trace.Step)
		}
	}
	valid := ResolveTrace("t-go-3", "7")
	if valid.TraceID != "t-go-3" || valid.Step != 7 {
		t.Errorf("expected reused trace and step 7, got %+v", valid)
	}
}

// TestStdLogWriterOutputsJson 验证标准库 log 输出被包装为单行 JSON 日志。
func TestStdLogWriterOutputsJson(t *testing.T) {
	output := captureStdout(t, func() {
		logger := New("mcp-code")
		stdLogger := log.New(StdLogWriter(logger), "", 0)
		stdLogger.Println("sdk message")
	})
	logs := parseLines(t, output)
	if len(logs) != 1 {
		t.Fatalf("expected 1 log, got %d", len(logs))
	}
	entry := logs[0]
	if entry["level"] != "INFO" || entry["service"] != "mcp-code" {
		t.Errorf("unexpected log: %v", entry)
	}
	if entry["message"] != "sdk message" {
		t.Errorf("unexpected message: %v", entry["message"])
	}
	if _, ok := entry["env"]; ok {
		t.Errorf("env field should not exist: %v", entry)
	}
	timestamp, _ := entry["timestamp"].(string)
	if !timestampPattern.MatchString(timestamp) {
		t.Errorf("unexpected timestamp: %q", timestamp)
	}
	var _ = slog.LevelInfo
}

// TestStdLogWriterKeepsMultilineAsSingleRecord 验证一次写入的多行文本合并为单条 INFO JSON。
func TestStdLogWriterKeepsMultilineAsSingleRecord(t *testing.T) {
	output := captureStdout(t, func() {
		logger := New("mcp-code")
		_, err := StdLogWriter(logger).Write([]byte("line1\nline2\n"))
		if err != nil {
			t.Fatalf("write failed: %v", err)
		}
	})
	logs := parseLines(t, output)
	if len(logs) != 1 {
		t.Fatalf("expected 1 log, got %d", len(logs))
	}
	entry := logs[0]
	if entry["level"] != "INFO" || entry["service"] != "mcp-code" {
		t.Errorf("unexpected log: %v", entry)
	}
	message, _ := entry["message"].(string)
	if !strings.Contains(message, "line1") || !strings.Contains(message, "line2") {
		t.Errorf("expected message kept both lines, got %q", message)
	}
}

// TestStdLogWriterMapsPanicToError 验证 http panic 栈输出为单条 ERROR JSON。
func TestStdLogWriterMapsPanicToError(t *testing.T) {
	output := captureStdout(t, func() {
		logger := New("mcp-code")
		stack := "http: panic serving 127.0.0.1:1234: boom\ngoroutine 1 [running]:\nmain.main()\n"
		_, err := StdLogWriter(logger).Write([]byte(stack))
		if err != nil {
			t.Fatalf("write failed: %v", err)
		}
	})
	logs := parseLines(t, output)
	if len(logs) != 1 {
		t.Fatalf("expected 1 log, got %d", len(logs))
	}
	entry := logs[0]
	if entry["level"] != "ERROR" || entry["service"] != "mcp-code" {
		t.Errorf("unexpected log: %v", entry)
	}
	message, _ := entry["message"].(string)
	if !strings.Contains(message, "http: panic serving") || !strings.Contains(message, "goroutine 1") {
		t.Errorf("expected panic message kept, got %q", message)
	}
}

// TestStdLogWriterSkipsBlankInput 验证空白输入不产生日志。
func TestStdLogWriterSkipsBlankInput(t *testing.T) {
	output := captureStdout(t, func() {
		logger := New("mcp-code")
		_, err := StdLogWriter(logger).Write([]byte("\n  \n"))
		if err != nil {
			t.Fatalf("write failed: %v", err)
		}
	})
	if strings.TrimSpace(output) != "" {
		t.Errorf("expected empty output, got %q", output)
	}
}

// TestResolveLevelRules 验证级别解析的大小写不敏感、默认值与非法回退规则。
func TestResolveLevelRules(t *testing.T) {
	cases := []struct {
		raw     string
		level   slog.Level
		name    string
		invalid bool
	}{
		{"", slog.LevelInfo, "INFO", false},
		{"  ", slog.LevelInfo, "INFO", false},
		{"debug", slog.LevelDebug, "DEBUG", false},
		{"Warn", slog.LevelWarn, "WARN", false},
		{"ERROR", slog.LevelError, "ERROR", false},
		{"verbose", slog.LevelInfo, "INFO", true},
	}
	for _, tc := range cases {
		level, name, invalid := ResolveLevel(tc.raw)
		if level != tc.level || name != tc.name || invalid != tc.invalid {
			t.Errorf(
				"ResolveLevel(%q) = (%v, %q, %v), want (%v, %q, %v)",
				tc.raw,
				level,
				name,
				invalid,
				tc.level,
				tc.name,
				tc.invalid,
			)
		}
	}
}

// TestLogLevelThresholdFiltersByEnv 验证 WCOW_LOG_LEVEL 阈值过滤与非法值回退 INFO。
func TestLogLevelThresholdFiltersByEnv(t *testing.T) {
	t.Setenv(LevelEnvKey, "")
	output := captureStdout(t, func() {
		logger := New("mcp-code")
		logger.Debug("debug-hidden")
		logger.Info("info-visible")
	})
	logs := parseLines(t, output)
	if len(logs) != 1 || logs[0]["message"] != "info-visible" {
		t.Errorf("default INFO should filter debug, got %v", logs)
	}

	t.Setenv(LevelEnvKey, "debug")
	output = captureStdout(t, func() {
		logger := New("mcp-code")
		logger.Debug("debug-visible")
	})
	logs = parseLines(t, output)
	if len(logs) != 1 || logs[0]["level"] != "DEBUG" {
		t.Errorf("DEBUG env should emit debug log, got %v", logs)
	}

	t.Setenv(LevelEnvKey, "verbose")
	output = captureStdout(t, func() {
		logger := New("mcp-code")
		logger.Debug("debug-hidden")
		logger.Warn("warn-visible")
	})
	logs = parseLines(t, output)
	if len(logs) != 1 || logs[0]["level"] != "WARN" {
		t.Errorf("invalid env should fall back to INFO, got %v", logs)
	}
}
