// Package tools 负责将契约工具注册到 MCP 服务端，并生成统一的错误响应。
package tools

import (
	"crypto/rand"
	"encoding/hex"
)

// ErrorDto 为 MCP 工具调用失败时返回的统一错误结构，
// 字段与 ErrorCode 契约及 Go 服务错误规范保持一致。
type ErrorDto struct {
	// Code 为错误码，桩实现固定返回 NOT_IMPLEMENTED。
	Code string `json:"code"`
	// Message 为面向调用方的错误描述信息。
	Message string `json:"message"`
	// TraceID 为本次调用生成的链路追踪标识。
	TraceID string `json:"traceId"`
	// Retryable 表示该错误是否可重试，桩实现固定为 false。
	Retryable bool `json:"retryable"`
}

// stubError 构造指定工具的未实现错误响应。
// 参数 tool 为工具名称，用于拼接错误消息；返回值包含新生成的 TraceID。
func stubError(tool string) ErrorDto {
	return ErrorDto{
		Code:      "NOT_IMPLEMENTED",
		Message:   tool + " is not implemented",
		TraceID:   newTraceID(),
		Retryable: false,
	}
}

// newTraceID 生成 32 位十六进制随机追踪标识。
// 当系统随机源读取失败时返回固定占位值 trace-unavailable，保证错误响应仍可输出。
func newTraceID() string {
	buffer := make([]byte, 16)
	if _, err := rand.Read(buffer); err != nil {
		return "trace-unavailable"
	}
	return hex.EncodeToString(buffer)
}
