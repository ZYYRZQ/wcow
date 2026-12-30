// Package logging 提供 mcp-code 的统一 JSON 日志构造与标准库日志适配。
package logging

import (
	"context"
	"io"
	"log/slog"
	"os"
	"strings"
	"time"
)

// 东八区固定时区，日志时间统一按 +08:00 输出。
var cstZone = time.FixedZone("CST", 8*3600)

// LevelEnvKey 为控制日志级别阈值的环境变量名。
const LevelEnvKey = "WCOW_LOG_LEVEL"

// ResolveLevel 解析日志级别名称，大小写不敏感，仅允许 DEBUG/INFO/WARN/ERROR。
// 未设置或空白时默认 INFO；非法值回退 INFO 并通过第三个返回值标记为 true。
func ResolveLevel(raw string) (slog.Level, string, bool) {
	switch strings.ToUpper(strings.TrimSpace(raw)) {
	case "":
		return slog.LevelInfo, "INFO", false
	case "DEBUG":
		return slog.LevelDebug, "DEBUG", false
	case "INFO":
		return slog.LevelInfo, "INFO", false
	case "WARN":
		return slog.LevelWarn, "WARN", false
	case "ERROR":
		return slog.LevelError, "ERROR", false
	default:
		return slog.LevelInfo, "INFO", true
	}
}

// New 创建输出到标准输出的统一 JSON 日志器。
// 日志字段固定包含 timestamp、level、service、message，并在 context 带追踪上下文时追加 traceId 与 step。
// 级别阈值由环境变量 WCOW_LOG_LEVEL 控制，默认 INFO，非法值回退 INFO。
func New(service string) *slog.Logger {
	levelVar := new(slog.LevelVar)
	level, _, _ := ResolveLevel(os.Getenv(LevelEnvKey))
	levelVar.Set(level)
	handler := slog.NewJSONHandler(os.Stdout, &slog.HandlerOptions{
		Level:       levelVar,
		ReplaceAttr: replaceAttr,
	})
	return slog.New(&traceHandler{
		next:    handler,
		service: service,
	})
}

// replaceAttr 将 slog 默认字段名与格式改写为统一日志契约格式。
func replaceAttr(groups []string, attr slog.Attr) slog.Attr {
	// 仅改写顶层字段，嵌套分组字段保持原样
	if len(groups) > 0 {
		return attr
	}
	switch attr.Key {
	case slog.TimeKey:
		attr.Key = "timestamp"
		attr.Value = slog.StringValue(attr.Value.Time().In(cstZone).Format("2006-01-02T15:04:05.000-07:00"))
	case slog.LevelKey:
		attr.Key = "level"
		level := attr.Value.Any().(slog.Level)
		attr.Value = slog.StringValue(strings.ToUpper(level.String()))
	case slog.MessageKey:
		attr.Key = "message"
	}
	return attr
}

// traceHandler 在日志事件携带追踪上下文时追加 traceId 与 step 字段。
type traceHandler struct {
	next    slog.Handler
	service string
}

// Enabled 转发底层处理器的级别判断。
func (h *traceHandler) Enabled(ctx context.Context, level slog.Level) bool {
	return h.next.Enabled(ctx, level)
}

// Handle 为日志记录追加 service 字段，并在 context 带追踪上下文时追加 traceId 与 step。
func (h *traceHandler) Handle(ctx context.Context, record slog.Record) error {
	record = record.Clone()
	record.AddAttrs(slog.String("service", h.service))
	if trace, ok := TraceFromContext(ctx); ok {
		record.AddAttrs(
			slog.String("traceId", trace.TraceID),
			slog.Int64("step", trace.Step),
		)
	}
	return h.next.Handle(ctx, record)
}

// WithAttrs 返回携带附加属性的新处理器。
func (h *traceHandler) WithAttrs(attrs []slog.Attr) slog.Handler {
	return &traceHandler{next: h.next.WithAttrs(attrs), service: h.service}
}

// WithGroup 返回携带日志分组的新处理器。
func (h *traceHandler) WithGroup(name string) slog.Handler {
	return &traceHandler{next: h.next.WithGroup(name), service: h.service}
}

// StdLogWriter 将标准库 log 的输出包装为 INFO 级别 JSON 日志。
func StdLogWriter(logger *slog.Logger) io.Writer {
	return &stdLogWriter{logger: logger}
}

// stdLogWriter 实现 io.Writer，将写入的每行文本转换为一条 INFO 日志。
type stdLogWriter struct {
	logger *slog.Logger
}

// Write 将每次写入合并为一条 JSON 日志，panic 栈记 ERROR，其余记 INFO。
func (w *stdLogWriter) Write(p []byte) (int, error) {
	text := strings.TrimRight(string(p), "\r\n")
	if strings.TrimSpace(text) == "" {
		return len(p), nil
	}
	if strings.HasPrefix(text, "http: panic serving") {
		w.logger.Error(text)
	} else {
		w.logger.Info(text)
	}
	return len(p), nil
}
