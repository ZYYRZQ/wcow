"""日志采集与基础设施配置测试。

解析 Vector 配置、三份 compose 覆盖文件与三份环境变量文件，
校验 OpenObserve 采集链路、服务白名单、日志轮转、存储绑定与密钥隔离。
"""

from __future__ import annotations

import json
import re
from pathlib import Path
from typing import Any

import yaml

REPO_ROOT = Path(__file__).resolve().parents[3]
COMPOSE_DIR = REPO_ROOT / "infra" / "compose"
VECTOR_CONFIG = REPO_ROOT / "infra" / "vector" / "vector.yaml"
LOG_SCHEMA = REPO_ROOT / "contracts" / "common" / "log.schema.json"
BUSINESS_SERVICES = (
    "platform-app",
    "orchestrator",
    "mcp-code",
    "mcp-intel",
    "mcp-sandbox",
    "web",
)


class ComposeLoader(yaml.SafeLoader):
    """支持 compose 自定义 !reset 标签的 YAML 加载器。"""


ComposeLoader.add_constructor("!reset", lambda loader, node: None)


def _load_yaml(path: Path) -> dict[str, Any]:
    """加载 YAML 文件并断言顶层为字典。"""
    document = yaml.load(path.read_text(encoding="utf-8"), Loader=ComposeLoader)
    assert isinstance(document, dict)
    return document


def _load_env(path: Path) -> dict[str, str]:
    """解析 KEY=VALUE 形式的环境变量文件。"""
    values: dict[str, str] = {}
    for line in path.read_text(encoding="utf-8").splitlines():
        stripped = line.strip()
        if not stripped or stripped.startswith("#") or "=" not in stripped:
            continue
        key, value = stripped.split("=", 1)
        values[key.strip()] = value.strip()
    return values


def test_i01_vector_config_pipeline() -> None:
    """I-01：校验 Vector 源、转换、sink、认证、缓冲与服务白名单。"""
    config = _load_yaml(VECTOR_CONFIG)
    sources = config["sources"]
    assert sources["docker_logs"]["type"] == "docker_logs"
    assert "wcow.service" in sources["docker_logs"]["include_labels"]

    transform = config["transforms"]["parse_wcow_logs"]
    assert transform["type"] == "remap"
    assert "docker_logs" in transform["inputs"]
    source = transform["source"]
    assert "parse_json" in source
    assert "parseError" in source
    assert '"env"' not in source
    match = re.search(r"allowed\s*=\s*\[(.*?)\]", source, re.DOTALL)
    assert match is not None
    whitelist = set(re.findall(r'"([^"]+)"', match.group(1)))
    schema = json.loads(LOG_SCHEMA.read_text(encoding="utf-8"))
    assert whitelist == set(schema["properties"]["service"]["enum"])
    assert whitelist == set(BUSINESS_SERVICES)
    assert "platform-gateway" not in whitelist

    sink = config["sinks"]["openobserve_logs"]
    assert sink["type"] == "http"
    assert sink["uri"] == "http://openobserve:5080/api/default/wcow-logs/_multi"
    assert sink["method"] == "post"
    assert sink["encoding"]["codec"] == "json"
    assert sink["framing"]["method"] == "newline_delimited"
    assert sink["auth"]["strategy"] == "basic"
    assert "ZO_ROOT_USER_EMAIL" in sink["auth"]["user"]
    assert "ZO_ROOT_USER_PASSWORD" in sink["auth"]["password"]
    assert sink["buffer"]["type"] == "disk"
    assert sink["buffer"]["max_size"] == 268435488
    assert sink["buffer"]["when_full"] == "drop_newest"


def test_i02_compose_services_network_and_logging() -> None:
    """I-02：校验 11 个服务、网络归属、端口、标签、凭据挂载、日志轮转与时区。"""
    base = _load_yaml(COMPOSE_DIR / "docker-compose.yml")
    services = base["services"]
    assert len(services) == 11
    assert "platform-gateway" not in services
    assert {"openobserve", "vector"}.issubset(services)
    assert services["openobserve"]["networks"] == ["wcow-internal"]
    assert services["vector"]["networks"] == ["wcow-internal"]

    for name in BUSINESS_SERVICES:
        labels = services[name]["labels"]
        assert labels["wcow.service"] == name
        assert "wcow.env" not in labels

    for name in ("openobserve", "vector"):
        env_file = services[name]["env_file"]
        env_files = [env_file] if isinstance(env_file, str) else env_file
        assert "../secrets/openobserve.env" in env_files

    for name, service in services.items():
        logging_config = service["logging"]
        assert logging_config["driver"] == "json-file", name
        assert logging_config["options"]["max-size"] == "10m", name
        assert logging_config["options"]["max-file"] == "3", name
        assert service["environment"]["TZ"] == "Asia/Shanghai", name

    dev = _load_yaml(COMPOSE_DIR / "docker-compose.dev.yml")
    assert dev["services"]["openobserve"]["ports"] == ["5080:5080"]
    assert "vector" not in dev["services"]

    test = _load_yaml(COMPOSE_DIR / "docker-compose.test.yml")
    assert test["name"] == "wcow-test"
    assert "ports" not in test["services"].get("openobserve", {})
    assert "ports" not in test["services"].get("vector", {})

    prod = _load_yaml(COMPOSE_DIR / "docker-compose.prod.yml")
    assert "x-logging" not in prod
    assert prod["services"]["openobserve"]["restart"] == "always"
    assert prod["services"]["vector"]["restart"] == "always"
    for name, service in prod["services"].items():
        assert "logging" not in service, name


def test_i03_storage_retention_and_compression() -> None:
    """I-03：校验绑定目录、保留天数、zstd 压缩与无 zip/tar 归档。"""
    base = _load_yaml(COMPOSE_DIR / "docker-compose.yml")
    assert "volumes" not in base
    services = base["services"]

    openobserve = services["openobserve"]
    assert openobserve["image"] == "openobserve/openobserve:v1.3.0"
    assert "${WCOW_LOG_DIR}/openobserve:/data" in openobserve["volumes"]
    assert openobserve["environment"]["ZO_COMPACT_DATA_RETENTION_DAYS"] == "7"
    assert openobserve["environment"]["ZO_COMPACT_PARQUET_COMPRESSION"] == "zstd"
    assert openobserve["environment"]["ZO_TELEMETRY"] == "false"

    vector = services["vector"]
    assert vector["image"] == "timberio/vector:0.64.0-alpine"
    assert "${WCOW_LOG_DIR}/vector:/var/lib/vector" in vector["volumes"]
    assert "../vector/vector.yaml:/etc/vector/vector.yaml:ro" in vector["volumes"]
    assert "/var/run/docker.sock:/var/run/docker.sock:ro" in vector["volumes"]

    vector_config = _load_yaml(VECTOR_CONFIG)
    buffer = vector_config["sinks"]["openobserve_logs"]["buffer"]
    assert buffer["type"] == "disk"
    assert buffer["max_size"] == 268435488
    assert buffer["when_full"] == "drop_newest"

    compose_texts = "\n".join(
        path.read_text(encoding="utf-8")
        for path in (
            COMPOSE_DIR / "docker-compose.yml",
            COMPOSE_DIR / "docker-compose.dev.yml",
            COMPOSE_DIR / "docker-compose.test.yml",
            COMPOSE_DIR / "docker-compose.prod.yml",
            VECTOR_CONFIG,
        )
    )
    assert re.search(r"\b(zip|tar|gzip)\b", compose_texts, re.IGNORECASE) is None
    for service_name in services:
        assert "zip" not in service_name.lower()
        assert "tar" not in service_name.lower()


def test_i04_env_files_log_dir_and_secret_isolation() -> None:
    """I-04：校验三份 env 文件的 WCOW_LOG_DIR 取值且不含 OpenObserve 凭据。"""
    expected = {
        ".env-dev": r"D:\project\wcow\logs",
        ".env-test": "../../logs",
        ".env-prod": "/var/log/wcow",
    }
    for filename, log_dir in expected.items():
        path = COMPOSE_DIR / filename
        text = path.read_text(encoding="utf-8")
        values = _load_env(path)
        assert values.get("WCOW_LOG_DIR") == log_dir, filename
        assert "ZO_ROOT_USER_EMAIL" not in text
        assert "ZO_ROOT_USER_PASSWORD" not in text
