use std::fs;
use std::path::PathBuf;

use serde_json::Value;
use wcow_mcp_sandbox::contract::tools_gen::TOOLS;

/// 定位仓库根目录下的 contracts 目录。
///
/// 优先使用环境变量 WCOW_CONTRACTS_DIR；否则从 CARGO_MANIFEST_DIR 与当前工作目录
/// 分别逐级向上查找包含 mcp/tools 子目录的 contracts 目录；未找到时 panic。
fn find_contracts_dir() -> PathBuf {
    if let Ok(dir) = std::env::var("WCOW_CONTRACTS_DIR") {
        return PathBuf::from(dir);
    }
    let mut starts: Vec<PathBuf> = Vec::new();
    if let Ok(manifest) = std::env::var("CARGO_MANIFEST_DIR") {
        starts.push(PathBuf::from(manifest));
    }
    if let Ok(cwd) = std::env::current_dir() {
        starts.push(cwd);
    }
    for start in starts {
        let mut current = Some(start.as_path());
        while let Some(dir) = current {
            let candidate = dir.join("contracts");
            // 通过存在 mcp/tools 目录判断候选路径是否为有效契约目录。
            if candidate.join("mcp").join("tools").is_dir() {
                return candidate;
            }
            current = dir.parent();
        }
    }
    panic!("contracts directory not found");
}

/// 校验生成的 TOOLS 清单与 mcp-sandbox 契约文件完全一致。
/// 比对项包括工具数量、名称、描述、输入 Schema 与输出 Schema。
#[test]
fn rs_03_tools_gen_matches_contracts() {
    let tools_dir = find_contracts_dir().join("mcp").join("tools");
    let mut contract_tools: Vec<Value> = Vec::new();
    for entry in fs::read_dir(&tools_dir).expect("read tools dir") {
        let path = entry.expect("dir entry").path();
        // 仅收集工具目录下的 JSON 契约文件，忽略其他扩展名文件。
        if path.extension().and_then(|ext| ext.to_str()) != Some("json") {
            continue;
        }
        let content = fs::read_to_string(&path).expect("read contract");
        let value: Value = serde_json::from_str(&content).expect("parse contract");
        // 仅保留归属 mcp-sandbox 服务的工具契约参与比对。
        if value["service"] == "mcp-sandbox" {
            contract_tools.push(value);
        }
    }
    // 按工具名排序，保证生成清单与契约文件可逐项对齐比较。
    contract_tools.sort_by(|a, b| a["name"].as_str().cmp(&b["name"].as_str()));

    let mut generated: Vec<_> = TOOLS.iter().collect();
    generated.sort_by_key(|spec| spec.name);
    assert_eq!(generated.len(), contract_tools.len());
    for (spec, contract) in generated.iter().zip(contract_tools.iter()) {
        assert_eq!(spec.name, contract["name"].as_str().expect("contract name"));
        assert_eq!(
            spec.description,
            contract["description"]
                .as_str()
                .expect("contract description")
        );
        let input: Value = serde_json::from_str(spec.input_schema).expect("parse input schema");
        assert_eq!(input, contract["inputSchema"]);
        let output: Value = serde_json::from_str(spec.output_schema).expect("parse output schema");
        assert_eq!(output, contract["outputSchema"]);
    }
}
