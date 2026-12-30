# 测试维护与淘汰规范

## 1. 门禁

- 每次执行测试后运行 `wcow-tools test-hygiene`。
- 扫描五类语言测试文件，存在违规即失败，退出码 1。
- CI 的 `hygiene` job 与 `contracts` job 均执行该门禁。

## 2. 静态规则

| 规则 | 判定 |
| --- | --- |
| `A1 DISABLED_EXPIRED` | Java `@Disabled` 值以 `yyyy-MM-dd` 开头且日期早于执行日；Rust `#[ignore = "yyyy-MM-dd ..."]` 同理 |
| `A2 EMPTY_SMOKE` | 测试方法或函数体去掉注释与空白后为空 |
| `A3 NO_ASSERTION` | 方法体内无断言识别词 |
| `HY1 DISABLED_WITHOUT_DATE` | `@Disabled`、`t.Skip`、`#[ignore]` 缺少 `yyyy-MM-dd` 前缀 |

- 断言识别词：`assert`、`verify`、`andExpect`、`expect`、`expectThrows`、`fail(`、`t.Fatal`、`t.Error`、`t.Fail`、`assert_eq!`、`panic!`。
- 设计约束：禁止 mock 抛异常固化不可达兜底分支；测试必须断言可观测结果。
- 豁免：Java `@Tag("manual")`、Python `@pytest.mark.manual` 标注的类或方法跳过全部规则。
- 同一测试方法可同时命中 A2 与 A3。
- 输出 `Violation(rule, file, symbol)`，按文件路径与符号排序。

## 3. 五语言识别方式

| 语言 | 测试文件 | 测试单元 | 禁用/跳过标记 |
| --- | --- | --- | --- |
| Java | `src/test/java/**/*.java` | `@Test` 方法 | `@Disabled` |
| Python | 测试目录下 `test_*.py`、`*_test.py` | `def test_*` | `@pytest.mark.manual` 豁免 |
| Go | `*_test.go` | `func TestXxx(t *testing.T)` | `t.Skip` |
| Rust | `tests/**/*.rs` 与含 `#[test]` 的 `.rs` | `#[test]`、`#[tokio::test]` 函数 | `#[ignore]` |
| TS | `*.test.ts(x)`、`*.spec.ts(x)` | `it(...)`、`test(...)` 回调 | 无 |

## 4. 命令

```bash
uv run --package wcow-repo-tools wcow-tools test-hygiene
uv run --package wcow-repo-tools pytest tools/repo-tools/tests
```

## 5. 处理流程

1. 执行 `wcow-tools test-hygiene`，查看违规列表。
2. 删除或补齐空测试、无断言测试、超期禁用测试。
3. 确需保留的手工调试方法标注豁免标记。
4. 重新执行门禁，退出码 0 后提交。
