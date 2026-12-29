from __future__ import annotations

from pathlib import Path

from wcow_tools.hygiene import scan

FIXTURES = Path(__file__).resolve().parent / "fixtures" / "hygiene"


def _scan_fixture(tmp_path: Path, fixture: str, target: str) -> list[str]:
    path = tmp_path / target
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text((FIXTURES / fixture).read_text(encoding="utf-8"), encoding="utf-8")
    return [violation.rule for violation in scan(tmp_path)]


def test_hy01_java_empty_method(tmp_path: Path) -> None:
    rules = _scan_fixture(tmp_path, "java_empty_test.txt", "src/test/java/DemoTest.java")
    assert "A2" in rules


def test_hy02_java_disabled_expired(tmp_path: Path) -> None:
    rules = _scan_fixture(tmp_path, "java_disabled_expired.txt", "src/test/java/DemoTest.java")
    assert "A1" in rules


def test_hy03_java_disabled_without_date(tmp_path: Path) -> None:
    rules = _scan_fixture(tmp_path, "java_disabled_no_date.txt", "src/test/java/DemoTest.java")
    assert "HY1" in rules


def test_hy04_python_no_assert(tmp_path: Path) -> None:
    rules = _scan_fixture(tmp_path, "python_no_assert.txt", "tests/test_demo.py")
    assert "A3" in rules


def test_hy05_go_empty_test(tmp_path: Path) -> None:
    rules = _scan_fixture(tmp_path, "go_empty_test.txt", "demo_test.go")
    assert "A2" in rules


def test_hy06_rust_no_assert(tmp_path: Path) -> None:
    rules = _scan_fixture(tmp_path, "rust_no_assert.txt", "tests/demo.rs")
    assert "A3" in rules


def test_hy07_ts_empty_test(tmp_path: Path) -> None:
    rules = _scan_fixture(tmp_path, "ts_empty_test.txt", "src/demo.test.ts")
    assert "A2" in rules


def test_hy08_java_manual_exempt(tmp_path: Path) -> None:
    rules = _scan_fixture(tmp_path, "java_manual_empty.txt", "src/test/java/DemoTest.java")
    assert rules == []
