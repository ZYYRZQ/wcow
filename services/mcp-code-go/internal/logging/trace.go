// Package logging 提供 mcp-code 的统一 JSON 日志与链路追踪上下文工具。
package logging

import (
	"context"
	"crypto/rand"
	"fmt"
	"strconv"
	"strings"
)

// TraceContext 表示单条请求链路内的追踪标识与业务步骤序号。
type TraceContext struct {
	// TraceID 为跨服务透传的链路追踪标识。
	TraceID string
	// Step 为当前服务在单条 trace 内的业务步骤序号。
	Step int64
}

// traceKey 为 context 中存放 TraceContext 的私有键类型。
type traceKey struct{}

// WithTrace 将追踪上下文写入 context 并返回新的 context。
func WithTrace(ctx context.Context, trace TraceContext) context.Context {
	return context.WithValue(ctx, traceKey{}, trace)
}

// TraceFromContext 从 context 中读取追踪上下文，不存在时返回 false。
func TraceFromContext(ctx context.Context) (TraceContext, bool) {
	trace, ok := ctx.Value(traceKey{}).(TraceContext)
	return trace, ok
}

// ResolveTrace 根据请求头解析追踪上下文。
// traceId 去除首尾空白后为空时生成去除连字符的 UUID v4；stepHeader 解析失败或小于等于 0 时取 1。
func ResolveTrace(traceID string, stepHeader string) TraceContext {
	traceID = strings.TrimSpace(traceID)
	if traceID == "" {
		traceID = NewTraceID()
	}
	step := int64(1)
	if parsed, err := strconv.ParseInt(strings.TrimSpace(stepHeader), 10, 64); err == nil && parsed > 0 {
		step = parsed
	}
	return TraceContext{TraceID: traceID, Step: step}
}

// NewTraceID 使用 crypto/rand 生成去除连字符的 UUID v4 格式追踪标识。
func NewTraceID() string {
	var b [16]byte
	if _, err := rand.Read(b[:]); err != nil {
		// 随机源异常时返回固定 UUID 结构，保证日志字段格式合法
		return "00000000000040008000000000000000"
	}
	b[6] = (b[6] & 0x0f) | 0x40
	b[8] = (b[8] & 0x3f) | 0x80
	return fmt.Sprintf("%x", b)
}
