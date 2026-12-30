package server

import (
	"log/slog"
	"net/http"
	"strconv"
	"time"

	"wcow/mcp-code-go/internal/logging"
)

// statusRecorder 包装 http.ResponseWriter，记录真实响应状态码与响应字节数。
type statusRecorder struct {
	http.ResponseWriter
	status int
	bytes  int
}

// WriteHeader 记录状态码并转发给底层 ResponseWriter。
func (r *statusRecorder) WriteHeader(code int) {
	r.status = code
	r.ResponseWriter.WriteHeader(code)
}

// Write 记录响应字节数；未显式调用 WriteHeader 时默认状态码为 200。
func (r *statusRecorder) Write(p []byte) (int, error) {
	if r.status == 0 {
		r.status = http.StatusOK
	}
	n, err := r.ResponseWriter.Write(p)
	r.bytes += n
	return n, err
}

// TraceMiddleware 为请求解析或生成追踪上下文，回写响应头并在响应完成后记录访问日志。
func TraceMiddleware(next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		trace := logging.ResolveTrace(
			r.Header.Get("X-Trace-Id"),
			r.Header.Get("X-Trace-Step"),
		)
		w.Header().Set("X-Trace-Id", trace.TraceID)
		w.Header().Set("X-Trace-Step", strconv.FormatInt(trace.Step, 10))
		ctx := logging.WithTrace(r.Context(), trace)
		recorder := &statusRecorder{ResponseWriter: w}
		start := time.Now()
		next.ServeHTTP(recorder, r.WithContext(ctx))
		status := recorder.status
		if status == 0 {
			status = http.StatusOK
		}
		// 健康检查成功请求不记录访问日志，避免容器探针产生日志噪声
		if r.URL.Path == "/healthz" && status < 400 {
			return
		}
		durationMs := time.Since(start).Milliseconds()
		level := slog.LevelInfo
		if status >= 500 {
			level = slog.LevelError
		} else if status >= 400 {
			level = slog.LevelWarn
		}
		slog.Log(
			ctx,
			level,
			"request completed",
			"method", r.Method,
			"path", r.URL.Path,
			"status", status,
			"durationMs", durationMs,
		)
	})
}
