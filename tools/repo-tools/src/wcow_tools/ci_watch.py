"""GitHub Actions CI 监测模块。

按提交 sha 轮询 GitHub Actions 运行结果，拉取 job 状态、任务步骤、annotations 与失败日志，
并把一次性摘要与日志写入仓库根目录下的 ``temp/ci/<run_id>/``。
认证使用 GitHub App：读取 ``infra/secrets/`` 下的私钥文件签发 JWT，换取 installation token，
token 仅缓存在当前进程内存中。配置优先读进程环境变量，其次读 ``infra/compose/.env-dev``。
"""

from __future__ import annotations

import base64
import io
import json
import os
import re
import ssl
import subprocess
import sys
import time
import urllib.error
import urllib.request
import zipfile
from dataclasses import dataclass
from datetime import datetime
from pathlib import Path
from typing import Any, cast

from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import padding
from cryptography.hazmat.primitives.asymmetric.rsa import RSAPrivateKey

API_ROOT = "https://api.github.com"
API_VERSION = "2022-11-28"
USER_AGENT = "wcow-ci-watch"
DEFAULT_ENV_FILE = "infra/compose/.env-dev"
DEFAULT_KEY_FILE = "infra/secrets/github-app.pem"
DEFAULT_REPO = "ZYYRZQ/wcow"
DEFAULT_INTERVAL = 10.0
DEFAULT_TIMEOUT = 1800.0
MAX_RETRIES = 5
REQUEST_TIMEOUT = 30
FAILED_CONCLUSIONS = {"failure", "timed_out", "startup_failure"}


class CiWatchError(RuntimeError):
    """CI 监测过程中的配置或 API 错误。"""


@dataclass(frozen=True)
class Config:
    """CI 监测运行配置。"""

    app_id: str
    installation_id: str
    private_key_file: Path
    repo: str
    interval: float
    timeout: float
    output_dir: Path


def _parse_env_file(path: Path) -> dict[str, str]:
    """解析 KEY=VALUE 形式的 env 文件，忽略空行与注释。"""
    values: dict[str, str] = {}
    if not path.exists():
        return values
    for raw_line in path.read_text(encoding="utf-8").splitlines():
        line = raw_line.strip()
        if not line or line.startswith("#") or "=" not in line:
            continue
        key, value = line.split("=", 1)
        value = value.strip()
        if len(value) >= 2 and value[0] == value[-1] and value[0] in {'"', "'"}:
            value = value[1:-1]
        values[key.strip()] = value
    return values


def _setting(key: str, file_values: dict[str, str], default: str = "") -> str:
    """读取配置项，进程环境变量优先于 env 文件。"""
    env_value = os.environ.get(key)
    if env_value is not None and env_value.strip() != "":
        return env_value.strip()
    file_value = file_values.get(key, "")
    if file_value.strip() != "":
        return file_value.strip()
    return default


def _resolve_private_key(repo_root: Path, raw_path: str) -> Path:
    """解析并校验私钥路径必须位于 infra/secrets 目录内。"""
    candidate = Path(raw_path)
    if not candidate.is_absolute():
        candidate = repo_root / candidate
    resolved = candidate.resolve()
    secrets_dir = (repo_root / "infra" / "secrets").resolve()
    if not resolved.is_relative_to(secrets_dir):
        raise CiWatchError(f"私钥路径必须位于 infra/secrets 目录内: {resolved}")
    if not resolved.is_file():
        raise CiWatchError(f"私钥文件不存在: {resolved}")
    return resolved


def _resolve_output_dir(repo_root: Path) -> Path:
    """解析输出目录并校验其位于仓库 temp 目录内。"""
    output_dir = (repo_root / "temp" / "ci").resolve()
    temp_dir = (repo_root / "temp").resolve()
    if not output_dir.is_relative_to(temp_dir):
        raise CiWatchError(f"输出目录必须位于 temp 目录内: {output_dir}")
    output_dir.mkdir(parents=True, exist_ok=True)
    return output_dir


def load_config(
    repo_root: Path,
    env_file: str | Path | None = None,
    interval: float | None = None,
    timeout: float | None = None,
) -> Config:
    """加载并校验 CI 监测配置。"""
    env_path = Path(env_file) if env_file else repo_root / DEFAULT_ENV_FILE
    if not env_path.is_absolute():
        env_path = repo_root / env_path
    file_values = _parse_env_file(env_path.resolve())

    app_id = _setting("WCOW_GH_APP_ID", file_values)
    if not app_id:
        raise CiWatchError("缺少配置 WCOW_GH_APP_ID")
    installation_id = _setting("WCOW_GH_INSTALLATION_ID", file_values)
    key_raw = _setting("WCOW_GH_PRIVATE_KEY_FILE", file_values, DEFAULT_KEY_FILE)
    private_key_file = _resolve_private_key(repo_root, key_raw)
    repo = _setting("WCOW_GH_REPO", file_values, DEFAULT_REPO)
    if interval is None:
        interval = float(_setting("WCOW_GH_INTERVAL", file_values, str(DEFAULT_INTERVAL)))
    if timeout is None:
        timeout = float(_setting("WCOW_GH_TIMEOUT", file_values, str(DEFAULT_TIMEOUT)))
    return Config(
        app_id=app_id,
        installation_id=installation_id,
        private_key_file=private_key_file,
        repo=repo,
        interval=interval,
        timeout=timeout,
        output_dir=_resolve_output_dir(repo_root),
    )


def _b64url(data: bytes) -> str:
    """把字节串编码为无填充的 base64url 字符串。"""
    return base64.urlsafe_b64encode(data).rstrip(b"=").decode("ascii")


def _create_app_jwt(app_id: str, private_key_file: Path) -> str:
    """使用 App 私钥签发 RS256 JWT，有效期 10 分钟以内。"""
    key = cast(
        RSAPrivateKey,
        serialization.load_pem_private_key(private_key_file.read_bytes(), password=None),
    )
    header = _b64url(json.dumps({"alg": "RS256", "typ": "JWT"}, separators=(",", ":")).encode())
    now = int(time.time())
    payload = _b64url(
        json.dumps(
            {"iat": now - 60, "exp": now + 540, "iss": app_id}, separators=(",", ":")
        ).encode()
    )
    signing_input = f"{header}.{payload}".encode("ascii")
    signature = key.sign(signing_input, padding.PKCS1v15(), hashes.SHA256())
    return f"{header}.{payload}.{_b64url(signature)}"


class _NoRedirectHandler(urllib.request.HTTPRedirectHandler):
    """禁用自动重定向，便于日志下载时手动处理跨主机跳转并去掉鉴权头。"""

    def redirect_request(self, req, fp, code, msg, headers, newurl):  # type: ignore[no-untyped-def]
        """禁用 urllib 自动重定向。

        调用方在 ``_request`` 中手动处理 3xx 跳转，并在跨主机跳转时去掉 ``Authorization`` 头，
        避免 GitHub 鉴权凭据泄露给日志下载的签名地址。
        参数 ``req/fp/code/msg/headers/newurl`` 为 urllib 标准签名；恒返回 ``None`` 表示不自动跟随。
        """
        return None


_NO_REDIRECT_OPENER = urllib.request.build_opener(
    _NoRedirectHandler(),
    urllib.request.HTTPSHandler(context=ssl.create_default_context()),
)


def _request(
    url: str,
    token: str | None = None,
    *,
    method: str = "GET",
    body: bytes | None = None,
    accept: str = "application/vnd.github+json",
    follow_redirects: bool = True,
) -> bytes:
    """发送 GitHub API 请求，对网络错误、限流与 5xx 进行有限次退避重试。"""
    last_error: Exception | None = None
    for attempt in range(1, MAX_RETRIES + 1):
        headers = {
            "Accept": accept,
            "X-GitHub-Api-Version": API_VERSION,
            "User-Agent": USER_AGENT,
        }
        if token:
            headers["Authorization"] = f"Bearer {token}"
        request = urllib.request.Request(url, headers=headers, method=method, data=body)
        try:
            with _NO_REDIRECT_OPENER.open(request, timeout=REQUEST_TIMEOUT) as response:
                return response.read()
        except urllib.error.HTTPError as error:
            status = error.code
            if status in {301, 302, 303, 307, 308}:
                location = error.headers.get("Location")
                if location and follow_redirects:
                    # 跳转目标为签名下载地址，不再携带 GitHub 鉴权头
                    return _request(location, None, method="GET", accept="*/*")
            detail = error.read().decode("utf-8", errors="replace")[:300]
            rate_limited = status == 403 and (
                error.headers.get("Retry-After") is not None
                or error.headers.get("X-RateLimit-Remaining") == "0"
            )
            if (status == 429 or rate_limited or status in {500, 502, 503, 504}) and (
                attempt < MAX_RETRIES
            ):
                wait = _retry_delay(error.headers.get("Retry-After"), attempt)
                print(
                    f"[ci-watch] GitHub API {status}，{wait:.1f}s 后重试 "
                    f"({attempt}/{MAX_RETRIES}): {url}",
                    file=sys.stderr,
                    flush=True,
                )
                time.sleep(wait)
                last_error = CiWatchError(f"HTTP {status}: {detail}")
                continue
            raise CiWatchError(f"GitHub API 请求失败 {status}: {url} -> {detail}") from error
        except (urllib.error.URLError, ssl.SSLError, TimeoutError, OSError) as error:
            last_error = error
            if attempt < MAX_RETRIES:
                time.sleep(2.0 * attempt)
                continue
            raise CiWatchError(f"GitHub API 网络错误: {url} -> {error}") from error
    raise CiWatchError(f"GitHub API 请求失败: {url} -> {last_error}")


def _retry_delay(retry_after: str | None, attempt: int) -> float:
    """计算重试等待秒数，优先遵守 Retry-After。"""
    if retry_after:
        try:
            return min(float(retry_after), 60.0)
        except ValueError:
            pass
    return min(2.0 * attempt, 30.0)


class GitHubClient:
    """带 installation token 内存缓存的 GitHub API 客户端。"""

    def __init__(self, config: Config) -> None:
        self._config = config
        self._token: str | None = None
        self._token_expires_at: float = 0.0

    def _jwt(self) -> str:
        # 每次换 token 重新签发短期 JWT，避免长期跟踪时 JWT 过期
        return _create_app_jwt(self._config.app_id, self._config.private_key_file)

    def _resolve_installation_id(self) -> str:
        """未配置 Installation ID 时自动查询 App 安装列表。"""
        owner = self._config.repo.split("/", 1)[0].lower()
        raw = _request(f"{API_ROOT}/app/installations", self._jwt())
        installations = json.loads(raw)
        if not installations:
            raise CiWatchError(
                "App 尚未安装到任何仓库，请先在 GitHub 安装 GitHub App 到 "
                f"{self._config.repo}"
            )
        for item in installations:
            account = (item.get("account") or {}).get("login", "")
            if account.lower() == owner:
                return str(item["id"])
        if len(installations) == 1:
            return str(installations[0]["id"])
        raise CiWatchError(
            "无法确定 Installation ID，请在 WCOW_GH_INSTALLATION_ID 中显式配置"
        )

    def token(self) -> str:
        """返回有效的 installation token，过期前自动刷新。"""
        now = time.time()
        if self._token and now < self._token_expires_at - 120:
            return self._token
        installation_id = self._config.installation_id or self._resolve_installation_id()
        raw = _request(
            f"{API_ROOT}/app/installations/{installation_id}/access_tokens",
            self._jwt(),
            method="POST",
            body=b"",
        )
        payload = json.loads(raw)
        self._token = str(payload["token"])
        expires_at = str(payload.get("expires_at", ""))
        self._token_expires_at = _parse_iso_time(expires_at) or (now + 3000)
        return self._token

    def get_json(self, path_or_url: str) -> Any:
        """GET 请求并解析 JSON。"""
        url = path_or_url if path_or_url.startswith("http") else f"{API_ROOT}{path_or_url}"
        return json.loads(_request(url, self.token()))

    def get_bytes(self, path_or_url: str) -> bytes:
        """GET 请求返回原始字节，用于日志下载。"""
        url = path_or_url if path_or_url.startswith("http") else f"{API_ROOT}{path_or_url}"
        return _request(url, self.token(), accept="application/vnd.github+json")


def _parse_iso_time(value: str) -> float:
    """解析 RFC3339 时间字符串为 Unix 秒，解析失败返回 0。"""
    if not value:
        return 0.0
    try:
        return datetime.fromisoformat(value.replace("Z", "+00:00")).timestamp()
    except ValueError:
        return 0.0


def _find_run(client: GitHubClient, sha: str) -> dict[str, Any] | None:
    """按 head_sha 查找对应的 workflow run。"""
    data = client.get_json(
        f"/repos/{client._config.repo}/actions/runs?head_sha={sha}&per_page=20"
    )
    for run in data.get("workflow_runs", []):
        if run.get("head_sha") == sha:
            return run
    return None


def _fetch_jobs(client: GitHubClient, run_id: int) -> list[dict[str, Any]]:
    """分页拉取某个 run 的全部 job，并补充每个 job 的 annotations。"""
    jobs: list[dict[str, Any]] = []
    page = 1
    while True:
        data = client.get_json(
            f"/repos/{client._config.repo}/actions/runs/{run_id}/jobs?per_page=100&page={page}"
        )
        batch = data.get("jobs", [])
        jobs.extend(batch)
        if len(batch) < 100:
            break
        page += 1
    for job in jobs:
        job["annotations"] = _fetch_annotations(client, job)
    return jobs


def _fetch_annotations(client: GitHubClient, job: dict[str, Any]) -> list[dict[str, Any]]:
    """读取 job 的 check run annotations，失败时返回空列表。"""
    check_run_url = job.get("check_run_url")
    if not check_run_url:
        return []
    try:
        data = client.get_json(f"{check_run_url}/annotations?per_page=100")
        return data if isinstance(data, list) else []
    except CiWatchError:
        return []


def _decode_logs(data: bytes) -> str:
    """把日志响应（zip 或纯文本）解码为单个文本。"""
    if data[:4] == b"PK\x03\x04":
        try:
            with zipfile.ZipFile(io.BytesIO(data)) as archive:
                parts: list[str] = []
                for name in sorted(archive.namelist()):
                    text = archive.read(name).decode("utf-8", errors="replace")
                    parts.append(f"===== {name} =====\n{text}")
                return "\n".join(parts)
        except zipfile.BadZipFile:
            pass
    return data.decode("utf-8", errors="replace")


def _safe_filename(name: str) -> str:
    """把 job 名称转换为安全的日志文件名。"""
    cleaned = re.sub(r"[^A-Za-z0-9._-]+", "_", name).strip("._")
    return cleaned or "job"


def _summarize_run(run: dict[str, Any], jobs: list[dict[str, Any]]) -> dict[str, Any]:
    """构造落盘的 JSON 摘要结构。"""
    return {
        "run_id": run.get("id"),
        "run_url": run.get("html_url"),
        "name": run.get("name"),
        "head_branch": run.get("head_branch"),
        "head_sha": run.get("head_sha"),
        "display_title": run.get("display_title"),
        "event": run.get("event"),
        "status": run.get("status"),
        "conclusion": run.get("conclusion"),
        "created_at": run.get("created_at"),
        "updated_at": run.get("updated_at"),
        "jobs": [
            {
                "id": job.get("id"),
                "name": job.get("name"),
                "status": job.get("status"),
                "conclusion": job.get("conclusion"),
                "started_at": job.get("started_at"),
                "completed_at": job.get("completed_at"),
                "html_url": job.get("html_url"),
                "steps": job.get("steps", []),
                "annotations": job.get("annotations", []),
                "log_file": job.get("log_file"),
            }
            for job in jobs
        ],
    }


def _render_markdown(summary: dict[str, Any]) -> str:
    """渲染人类可读的 Markdown 摘要。"""
    lines = [
        f"# CI Run {summary.get('run_id')}",
        "",
        f"- 仓库提交: `{summary.get('head_sha')}`（分支 `{summary.get('head_branch')}`）",
        f"- 标题: {summary.get('display_title')}",
        f"- 状态: {summary.get('status')} / 结论: {summary.get('conclusion')}",
        f"- 链接: {summary.get('run_url')}",
        "",
        "| job | conclusion | 失败步骤 | 日志 |",
        "| --- | --- | --- | --- |",
    ]
    for job in summary.get("jobs", []):
        failed_steps = [
            step.get("name")
            for step in job.get("steps", [])
            if step.get("conclusion") in FAILED_CONCLUSIONS
        ]
        lines.append(
            f"| {job.get('name')} | {job.get('conclusion')} | "
            f"{', '.join(str(item) for item in failed_steps) or '-'} | "
            f"{job.get('log_file') or '-'} |"
        )
    annotations = [
        annotation
        for job in summary.get("jobs", [])
        for annotation in job.get("annotations", [])
        if annotation.get("annotation_level") == "failure"
    ]
    if annotations:
        lines.extend(["", "## 失败注解", ""])
        for annotation in annotations:
            lines.append(f"- {annotation.get('message')}")
    return "\n".join(lines) + "\n"


def _write_summary(
    client: GitHubClient,
    config: Config,
    run: dict[str, Any],
    jobs: list[dict[str, Any]],
) -> Path:
    """拉取失败 job 日志并落盘摘要与日志文件。"""
    run_dir = config.output_dir / str(int(run["id"]))
    run_dir.mkdir(parents=True, exist_ok=True)
    for job in jobs:
        if job.get("conclusion") not in FAILED_CONCLUSIONS:
            continue
        log_name = f"{_safe_filename(str(job.get('name') or 'job'))}.log"
        try:
            raw = client.get_bytes(
                f"/repos/{config.repo}/actions/jobs/{job['id']}/logs"
            )
            text = _decode_logs(raw)
            (run_dir / log_name).write_text(text, encoding="utf-8")
            job["log_file"] = log_name
        except CiWatchError as error:
            print(f"[ci-watch] 下载日志失败 {job.get('name')}: {error}", file=sys.stderr)
    summary = _summarize_run(run, jobs)
    (run_dir / "summary.json").write_text(
        json.dumps(summary, ensure_ascii=False, indent=2), encoding="utf-8"
    )
    (run_dir / "summary.md").write_text(_render_markdown(summary), encoding="utf-8")
    return run_dir


def _current_head_sha(repo_root: Path) -> str:
    """读取当前仓库 HEAD 的提交 sha。"""
    result = subprocess.run(
        ["git", "rev-parse", "HEAD"],
        cwd=repo_root,
        capture_output=True,
        text=True,
        check=False,
    )
    if result.returncode != 0:
        raise CiWatchError(f"读取当前 HEAD 失败: {result.stderr.strip()}")
    return result.stdout.strip()


def watch(
    sha: str | None = None,
    interval: float | None = None,
    timeout: float | None = None,
    env_file: str | Path | None = None,
) -> int:
    """跟踪指定提交的 CI 运行，完成后返回退出码（存在失败 job 返回 1）。"""
    repo_root = Path(os.environ.get("WCOW_REPO_ROOT") or Path.cwd()).resolve()
    config = load_config(repo_root, env_file=env_file, interval=interval, timeout=timeout)
    target_sha = sha or _current_head_sha(repo_root)
    client = GitHubClient(config)
    deadline = time.monotonic() + config.timeout

    print(
        f"[ci-watch] 开始跟踪 {config.repo} 提交 {target_sha}，"
        f"轮询间隔 {config.interval:g}s，超时 {config.timeout:g}s",
        flush=True,
    )
    run = _find_run(client, target_sha)
    while run is None and time.monotonic() < deadline:
        time.sleep(config.interval)
        run = _find_run(client, target_sha)
    if run is None:
        print(
            f"[ci-watch] 超时未找到提交 {target_sha} 对应的 workflow run",
            file=sys.stderr,
            flush=True,
        )
        return 1

    run_id = int(run["id"])
    print(f"[ci-watch] 已找到 run #{run_id}: {run.get('html_url')}", flush=True)
    last_status = run.get("status")
    while run.get("status") != "completed" and time.monotonic() < deadline:
        time.sleep(config.interval)
        run = client.get_json(f"/repos/{config.repo}/actions/runs/{run_id}")
        current_status = run.get("status")
        if current_status != last_status:
            print(f"[ci-watch] run #{run_id} 状态: {current_status}", flush=True)
            last_status = current_status

    if run.get("status") != "completed":
        print(f"[ci-watch] 跟踪 run #{run_id} 超时，当前状态 {run.get('status')}", file=sys.stderr)
        return 1

    jobs = _fetch_jobs(client, run_id)
    run_dir = _write_summary(client, config, run, jobs)
    summary = json.loads((run_dir / "summary.json").read_text(encoding="utf-8"))
    failed = [job for job in jobs if job.get("conclusion") in FAILED_CONCLUSIONS]
    print(f"[ci-watch] run #{run_id} 结论: {summary.get('conclusion')}", flush=True)
    for job in summary.get("jobs", []):
        suffix = f" 日志: {run_dir / job['log_file']}" if job.get("log_file") else ""
        print(f"[ci-watch]   {job.get('name')}: {job.get('conclusion')}{suffix}", flush=True)
    print(f"[ci-watch] 摘要已保存: {run_dir / 'summary.md'}", flush=True)
    return 1 if failed else 0
