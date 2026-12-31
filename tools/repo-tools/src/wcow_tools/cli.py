"""wcow-tools 命令行入口模块。

提供子命令：``check-contracts`` 契约校验、``generate-stubs`` 生成或检查工具存根、
``test-hygiene`` 测试卫生扫描、``smoke-compose`` Compose 冒烟检查、
``ci-watch`` GitHub Actions 运行结果跟踪、``apifox`` 接口上传与同步。
"""

from __future__ import annotations

import argparse
import json
import os
import sys
from pathlib import Path

from wcow_tools import apifox, ci_watch, contracts, hygiene, smoke, stub_gen


def _repo_root() -> Path:
    """解析仓库根目录。

    优先读取环境变量 ``WCOW_REPO_ROOT``，未设置时使用当前工作目录。
    返回：
        解析后的仓库根目录绝对路径。
    """
    override = os.environ.get("WCOW_REPO_ROOT")
    if override:
        return Path(override).resolve()
    return Path.cwd().resolve()


def _contracts_dir(repo_root: Path) -> Path:
    """解析契约根目录。

    优先读取环境变量 ``WCOW_CONTRACTS_DIR``，未设置时使用仓库根目录下的 ``contracts``。
    参数：
        repo_root: 仓库根目录。
    返回：
        解析后的契约根目录绝对路径。
    """
    override = os.environ.get("WCOW_CONTRACTS_DIR")
    if override:
        return Path(override).resolve()
    return repo_root / "contracts"


def _add_apifox_common_args(parser: argparse.ArgumentParser) -> None:
    """为 apifox 子命令添加公共认证与项目参数。"""
    parser.add_argument("--token", default=None)
    parser.add_argument("--project-id", default=None)
    parser.add_argument("--base-url", default=None)
    parser.add_argument("--secret-file", default=None)


def main(argv: list[str] | None = None) -> int:
    """命令行主函数。

    参数：
        argv: 命令行参数列表，默认使用 ``sys.argv``。
    返回：
        进程退出码，0 表示成功，1 表示存在错误或违规项。
    """
    parser = argparse.ArgumentParser(prog="wcow-tools")
    subparsers = parser.add_subparsers(dest="command", required=True)
    subparsers.add_parser("check-contracts")
    generate = subparsers.add_parser("generate-stubs")
    generate.add_argument("--check", action="store_true")
    subparsers.add_parser("test-hygiene")
    smoke_parser = subparsers.add_parser("smoke-compose")
    smoke_parser.add_argument("--gateway-url", default="http://localhost:8080")
    smoke_parser.add_argument("--platform-url", default="http://localhost:8080")
    smoke_parser.add_argument("--web-url", default="http://localhost:3000")
    watch_parser = subparsers.add_parser("ci-watch")
    watch_parser.add_argument("--sha", default=None)
    watch_parser.add_argument("--interval", type=float, default=None)
    watch_parser.add_argument("--timeout", type=float, default=None)
    watch_parser.add_argument("--env-file", default=None)
    apifox_parser = subparsers.add_parser("apifox")
    apifox_subparsers = apifox_parser.add_subparsers(dest="apifox_command", required=True)
    apifox_sync = apifox_subparsers.add_parser("sync")
    apifox_sync.add_argument("--spec", default=None)
    _add_apifox_common_args(apifox_sync)
    apifox_check = apifox_subparsers.add_parser("check")
    _add_apifox_common_args(apifox_check)
    apifox_add = apifox_subparsers.add_parser("add")
    apifox_add.add_argument("--name", required=True)
    apifox_add.add_argument("--method", required=True)
    apifox_add.add_argument("--path", required=True)
    apifox_add.add_argument("--folder", default=None)
    apifox_add.add_argument("--header", action="append", default=[])
    apifox_add.add_argument("--body", default=None)
    apifox_add.add_argument("--pre-script", default=None)
    apifox_add.add_argument("--post-script", default=None)
    apifox_add.add_argument("--description", default="")
    apifox_add.add_argument("--status", default="developing")
    apifox_add.add_argument("--tag", action="append", default=[])
    _add_apifox_common_args(apifox_add)
    args = parser.parse_args(argv)

    repo_root = _repo_root()
    contracts_dir = _contracts_dir(repo_root)

    if args.command == "check-contracts":
        errors = contracts.check_contracts(contracts_dir)
        # 所有错误输出到 stderr，便于 CI 区分正常输出
        for error in errors:
            print(error, file=sys.stderr)
        return 1 if errors else 0
    if args.command == "generate-stubs":
        if args.check:
            errors = stub_gen.check_all(contracts_dir, repo_root)
            for error in errors:
                print(error, file=sys.stderr)
            return 1 if errors else 0
        for path in stub_gen.write_all(contracts_dir, repo_root):
            print(path)
        return 0
    if args.command == "test-hygiene":
        violations = hygiene.scan(repo_root)
        for violation in violations:
            print(f"{violation.rule} {violation.file} {violation.symbol}", file=sys.stderr)
        return 1 if violations else 0
    if args.command == "smoke-compose":
        failures = smoke.run(args.gateway_url, args.platform_url, args.web_url)
        for failure in failures:
            print(failure, file=sys.stderr)
        return 1 if failures else 0
    if args.command == "ci-watch":
        try:
            return ci_watch.watch(args.sha, args.interval, args.timeout, args.env_file)
        except ci_watch.CiWatchError as error:
            print(f"[ci-watch] {error}", file=sys.stderr)
            return 1
    if args.command == "apifox":
        try:
            if args.apifox_command == "sync":
                data = apifox.sync_openapi(
                    repo_root,
                    spec_path=args.spec,
                    token=args.token,
                    project_id=args.project_id,
                    base_url=args.base_url,
                    secret_file=args.secret_file,
                )
                print(json.dumps(data.get("counters", {}), ensure_ascii=False))
                diff = apifox.check_sync(
                    repo_root,
                    spec_path=args.spec,
                    token=args.token,
                    project_id=args.project_id,
                    base_url=args.base_url,
                    secret_file=args.secret_file,
                )
                print(
                    json.dumps(
                        {
                            "missing": diff.missing,
                            "extra": diff.extra,
                            "changed": diff.changed,
                        },
                        ensure_ascii=False,
                    )
                )
                return 0
            if args.apifox_command == "check":
                diff = apifox.check_sync(
                    repo_root,
                    token=args.token,
                    project_id=args.project_id,
                    base_url=args.base_url,
                    secret_file=args.secret_file,
                )
                print(
                    json.dumps(
                        {
                            "missing": diff.missing,
                            "extra": diff.extra,
                            "changed": diff.changed,
                        },
                        ensure_ascii=False,
                    )
                )
                return 1 if (diff.missing or diff.extra or diff.changed) else 0
            created = apifox.add_endpoint(
                repo_root,
                name=args.name,
                method=args.method,
                path=args.path,
                folder=args.folder,
                headers=args.header,
                body=args.body,
                pre_script=args.pre_script,
                post_script=args.post_script,
                description=args.description,
                status=args.status,
                tags=args.tag,
                token=args.token,
                project_id=args.project_id,
                base_url=args.base_url,
                secret_file=args.secret_file,
            )
            print(
                f"{created.get('id')} {created.get('method')} "
                f"{created.get('path')} {created.get('name')}"
            )
            return 0
        except apifox.ApifoxError as error:
            print(f"[apifox] {error}", file=sys.stderr)
            return 1
    return 1


if __name__ == "__main__":
    raise SystemExit(main())
