package contract

import (
	"encoding/json"
	"os"
	"path/filepath"
	"reflect"
	"sort"
	"testing"
)

// findContractsDir 定位仓库根目录下的 contracts 目录绝对路径。
// 优先使用环境变量 WCOW_CONTRACTS_DIR；否则从当前工作目录逐级向上查找，
// 并兜底检查相对路径 ../../../../contracts；未找到时终止当前测试。
func findContractsDir(t *testing.T) string {
	t.Helper()
	if override := os.Getenv("WCOW_CONTRACTS_DIR"); override != "" {
		return override
	}
	candidates := []string{}
	if cwd, err := os.Getwd(); err == nil {
		current := cwd
		// 最多向上回溯 6 层目录，覆盖从服务子目录运行测试的场景。
		for i := 0; i < 6; i++ {
			candidates = append(candidates, filepath.Join(current, "contracts"))
			current = filepath.Dir(current)
		}
	}
	candidates = append(candidates, filepath.Join("..", "..", "..", "..", "contracts"))
	for _, candidate := range candidates {
		// 通过存在 mcp/tools 子目录判断是否为有效契约目录。
		if info, err := os.Stat(filepath.Join(candidate, "mcp", "tools")); err == nil && info.IsDir() {
			absolute, err := filepath.Abs(candidate)
			if err == nil {
				return absolute
			}
		}
	}
	t.Fatalf("contracts directory not found")
	return ""
}

// TestGeneratedToolsMatchContracts 校验生成的 Tools 清单与 mcp-code 契约文件完全一致。
// 比对项包括工具数量、名称、描述、输入 Schema 与输出 Schema。
func TestGeneratedToolsMatchContracts(t *testing.T) {
	contractsDir := findContractsDir(t)
	entries, err := os.ReadDir(filepath.Join(contractsDir, "mcp", "tools"))
	if err != nil {
		t.Fatalf("read tools dir failed: %v", err)
	}
	names := []string{}
	for _, entry := range entries {
		// 仅收集工具目录下的 JSON 契约文件，忽略子目录与其他文件。
		if entry.IsDir() || filepath.Ext(entry.Name()) != ".json" {
			continue
		}
		names = append(names, entry.Name())
	}
	sort.Strings(names)
	// contractTool 为契约文件的反序列化载体，仅提取校验所需字段。
	type contractTool struct {
		Name         string          `json:"name"`
		Description  string          `json:"description"`
		Service      string          `json:"service"`
		InputSchema  json.RawMessage `json:"inputSchema"`
		OutputSchema json.RawMessage `json:"outputSchema"`
	}
	expected := map[string]contractTool{}
	for _, name := range names {
		data, err := os.ReadFile(filepath.Join(contractsDir, "mcp", "tools", name))
		if err != nil {
			t.Fatalf("read tool %s failed: %v", name, err)
		}
		var tool contractTool
		if err := json.Unmarshal(data, &tool); err != nil {
			t.Fatalf("parse tool %s failed: %v", name, err)
		}
		// 仅保留归属 mcp-code 服务的工具契约参与比对。
		if tool.Service == "mcp-code" {
			expected[tool.Name] = tool
		}
	}
	if len(Tools) != len(expected) {
		t.Fatalf("expected %d tools, got %d", len(expected), len(Tools))
	}
	for _, spec := range Tools {
		tool, ok := expected[spec.Name]
		if !ok {
			t.Errorf("unexpected tool %s", spec.Name)
			continue
		}
		if spec.Description != tool.Description {
			t.Errorf("description mismatch for %s", spec.Name)
		}
		// Schema 以解析后的结构做深度比较，避免受 JSON 空白与键顺序影响。
		if !reflect.DeepEqual(unmarshal(t, spec.InputSchema), unmarshal(t, tool.InputSchema)) {
			t.Errorf("inputSchema mismatch for %s", spec.Name)
		}
		if !reflect.DeepEqual(unmarshal(t, spec.OutputSchema), unmarshal(t, tool.OutputSchema)) {
			t.Errorf("outputSchema mismatch for %s", spec.Name)
		}
	}
}

// unmarshal 将原始 JSON 解析为通用结构，用于 Schema 的语义比较。
// 解析失败时终止当前测试。
func unmarshal(t *testing.T, raw json.RawMessage) any {
	t.Helper()
	var value any
	if err := json.Unmarshal(raw, &value); err != nil {
		t.Fatalf("invalid schema json: %v", err)
	}
	return value
}
