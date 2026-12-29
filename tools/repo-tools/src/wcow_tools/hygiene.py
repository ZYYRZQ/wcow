"""测试卫生扫描模块。

扫描 Java、Python、Go、Rust、TypeScript 五类测试文件，检查以下规则：
A1：禁止已过期日期的 ``@Disabled``、``pytest.mark.manual``、``t.Skip``、``#[ignore]``；
A2：测试函数体不得为空（去除注释后无有效内容）；
A3：测试函数体必须包含可观测断言。
扫描结果按文件、符号、规则排序返回。
"""

from __future__ import annotations

import os
import re
from dataclasses import dataclass
from datetime import date
from pathlib import Path

# 判定测试包含断言的关键字集合
ASSERTION_TOKENS = (
    "assert",
    "verify",
    "andExpect",
    "expect",
    "expectThrows",
    "fail(",
    "t.Fatal",
    "t.Error",
    "t.Fail",
    "assert_eq!",
    "panic!",
)

# 扫描时跳过的目录名
SKIP_DIRS = {
    ".git",
    "node_modules",
    ".venv",
    "venv",
    "build",
    "target",
    "dist",
    ".next",
    "__pycache__",
    ".gradle",
    "vendor",
    "temp",
    ".trae",
    ".claude",
    ".idea",
    ".vscode",
    ".pytest_cache",
    ".ruff_cache",
    ".mypy_cache",
    ".turbo",
    "coverage",
    ".cargo",
}

# 匹配字符串开头的 ISO 日期（YYYY-MM-DD）
DATE_PREFIX = re.compile(r"^(\d{4}-\d{2}-\d{2})")


@dataclass(frozen=True)
class Violation:
    """单条测试卫生违规记录。

    属性：
        rule: 规则编号（A1、A2 或 A3）。
        file: 违规文件相对仓库根目录的 POSIX 路径。
        symbol: 违规的测试函数或方法名。
    """

    rule: str
    file: str
    symbol: str


def _strip_c_comments(text: str) -> str:
    """移除类 C 语法中的行注释与块注释，保留字符串字面量内容。

    参数：
        text: 源码文本。
    返回：
        去除 ``//`` 与 ``/* */`` 注释后的文本。
    """
    result: list[str] = []
    i = 0
    n = len(text)
    while i < n:
        ch = text[i]
        # 进入字符串字面量后原样复制，避免把字符串里的 // 或 /* 当注释
        if ch in ('"', "'", "`"):
            quote = ch
            result.append(ch)
            i += 1
            while i < n:
                c = text[i]
                result.append(c)
                if c == "\\" and quote != "`" and i + 1 < n:
                    # 处理转义字符，跳过被转义的下一个字符
                    result.append(text[i + 1])
                    i += 2
                    continue
                i += 1
                if c == quote:
                    break
            continue
        if ch == "/" and i + 1 < n and text[i + 1] == "/":
            # 行注释：跳过直到行尾换行符
            while i < n and text[i] != "\n":
                i += 1
            continue
        if ch == "/" and i + 1 < n and text[i + 1] == "*":
            # 块注释：跳过直到匹配的 */
            i += 2
            while i + 1 < n and not (text[i] == "*" and text[i + 1] == "/"):
                i += 1
            i += 2
            continue
        result.append(ch)
        i += 1
    return "".join(result)


def _strip_hash_comments(text: str) -> str:
    """移除 Python 风格的行注释，保留字符串字面量内容。

    参数：
        text: 源码文本。
    返回：
        去除 ``#`` 注释后的文本。
    """
    result: list[str] = []
    i = 0
    n = len(text)
    while i < n:
        ch = text[i]
        # 字符串内的 # 不属于注释，原样复制
        if ch in ('"', "'"):
            quote = ch
            result.append(ch)
            i += 1
            while i < n:
                c = text[i]
                result.append(c)
                if c == "\\" and i + 1 < n:
                    result.append(text[i + 1])
                    i += 2
                    continue
                i += 1
                if c == quote:
                    break
            continue
        if ch == "#":
            while i < n and text[i] != "\n":
                i += 1
            continue
        result.append(ch)
        i += 1
    return "".join(result)


def _find_matching_brace(text: str, open_index: int) -> int:
    """查找与指定左花括号匹配的右花括号位置。

    解析过程中会跳过字符串字面量与注释，避免误判括号。
    参数：
        text: 源码文本。
        open_index: 左花括号 ``{`` 在文本中的下标。
    返回：
        匹配的右花括号下标；未找到时返回 -1。
    """
    depth = 0
    i = open_index
    n = len(text)
    while i < n:
        ch = text[i]
        if ch in ('"', "'", "`"):
            quote = ch
            i += 1
            while i < n:
                if text[i] == "\\" and quote != "`":
                    i += 2
                    continue
                if text[i] == quote:
                    i += 1
                    break
                i += 1
            continue
        if ch == "/" and i + 1 < n and text[i + 1] == "/":
            while i < n and text[i] != "\n":
                i += 1
            continue
        if ch == "/" and i + 1 < n and text[i + 1] == "*":
            i += 2
            while i + 1 < n and not (text[i] == "*" and text[i + 1] == "/"):
                i += 1
            i += 2
            continue
        if ch == "{":
            depth += 1
        elif ch == "}":
            depth -= 1
            if depth == 0:
                return i
        i += 1
    return -1


def _date_violation(value: str | None, today: date) -> str | None:
    """根据跳过原因中的日期判断是否违反 A1 或 HY1 规则。

    参数：
        value: 跳过原因文本，约定以 YYYY-MM-DD 日期开头。
        today: 当前日期。
    返回：
        原因为空或日期非法返回 ``HY1``；日期早于今天返回 ``A1``；否则返回 None。
    """
    if value is None:
        return "HY1"
    match = DATE_PREFIX.match(value)
    if not match:
        return "HY1"
    try:
        parsed = date.fromisoformat(match.group(1))
    except ValueError:
        return "HY1"
    if parsed < today:
        return "A1"
    return None


def _has_assertion(body: str) -> bool:
    """判断测试函数体是否包含任一断言关键字。

    参数：
        body: 已去除注释的测试函数体文本。
    返回：
        命中 ``ASSERTION_TOKENS`` 中任一项时返回 True。
    """
    return any(token in body for token in ASSERTION_TOKENS)


def _check_body(rule_a2_a3: list[str], body: str) -> None:
    """对测试函数体执行 A2（非空）与 A3（含断言）检查。

    参数：
        rule_a2_a3: 用于收集违规规则编号的列表，命中后追加。
        body: 已去除注释的测试函数体文本。
    """
    # 去掉全部空白字符后判断是否为空体
    normalized = re.sub(r"\s+", "", body)
    if not normalized:
        rule_a2_a3.append("A2")
    if not _has_assertion(body):
        rule_a2_a3.append("A3")


def _scan_java(rel: str, text: str, today: date) -> list[Violation]:
    """扫描单个 Java 测试文件。

    参数：
        rel: 文件相对路径，用于记录违规位置。
        text: 文件内容。
        today: 当前日期，用于判断禁用日期是否过期。
    返回：
        该文件内的测试卫生违规列表。
    """
    violations: list[Violation] = []
    class_match = re.search(r"\bclass\s+\w+", text)
    if class_match:
        class_body = text.find("{", class_match.end())
        # 类级别标注 @Tag("manual") 时跳过整个文件的检查
        if class_body != -1 and re.search(r'@Tag\(\s*"manual"\s*\)', text[:class_body]):
            return violations
    prev_end = 0
    for match in re.finditer(r"@Test\b", text):
        after = match.end()
        pos = after
        # 跳过 @Test 之后的连续注解，定位到方法签名
        while True:
            ann = re.match(r"\s*(@\w+(?:\([^)]*\))?)", text[pos:])
            if not ann:
                break
            pos += ann.end()
        sig = re.match(
            r"\s*(?:(?:public|protected|private|static|final|synchronized|abstract)\s+)*"
            r"[\w<>\[\],.?]+\s+(\w+)\s*\(",
            text[pos:],
        )
        if not sig:
            continue
        name = sig.group(1)
        open_paren = pos + sig.end() - 1
        depth = 0
        close_paren = -1
        # 找到方法参数列表的右括号，支持嵌套括号
        for idx in range(open_paren, len(text)):
            if text[idx] == "(":
                depth += 1
            elif text[idx] == ")":
                depth -= 1
                if depth == 0:
                    close_paren = idx
                    break
        if close_paren == -1:
            continue
        brace = text.find("{", close_paren)
        semicolon = text.find(";", close_paren)
        # 分号在花括号之前说明是抽象方法或接口声明，没有方法体
        if brace == -1 or (semicolon != -1 and semicolon < brace):
            continue
        body_end = _find_matching_brace(text, brace)
        if body_end == -1:
            continue
        # 收集上一个测试结束到当前 @Test 之间及 @Test 到签名之间的注解文本
        annotations = text[prev_end : match.start()] + text[after:pos]
        prev_end = body_end + 1
        if re.search(r'@Tag\(\s*"manual"\s*\)', annotations):
            continue
        disabled = re.search(r"@Disabled\b(?:\s*\(([^)]*)\))?", annotations)
        if disabled:
            raw_arg = disabled.group(1)
            value: str | None = None
            if raw_arg is not None:
                # 优先取字符串字面量中的日期，否则取去空白后的原始参数
                quoted = re.search(r'"([^"]*)"', raw_arg)
                value = quoted.group(1) if quoted else raw_arg.strip()
            rule = _date_violation(value, today)
            if rule:
                violations.append(Violation(rule, rel, name))
        body = text[brace + 1 : body_end]
        rules: list[str] = []
        _check_body(rules, _strip_c_comments(body))
        for rule in rules:
            violations.append(Violation(rule, rel, name))
    return violations


def _scan_python(rel: str, text: str, today: date) -> list[Violation]:
    """扫描单个 Python 测试文件。

    参数：
        rel: 文件相对路径，用于记录违规位置。
        text: 文件内容。
        today: 当前日期（当前 Python 扫描未使用日期判断，保留参数以统一签名）。
    返回：
        该文件内的测试卫生违规列表。
    """
    violations: list[Violation] = []
    # 模块级 pytestmark 含 manual 时跳过整个文件的检查
    if any("pytestmark" in line and "manual" in line for line in text.splitlines()):
        return violations
    lines = text.splitlines()
    index = 0
    while index < len(lines):
        line = lines[index]
        match = re.match(r"^(\s*)(?:async\s+)?def\s+(test_\w+)\s*\(", line)
        if not match:
            index += 1
            continue
        indent = len(match.group(1))
        name = match.group(2)
        decorators: list[str] = []
        cursor = index - 1
        # 向上收集紧邻的装饰器行，允许中间存在空行
        while cursor >= 0:
            stripped = lines[cursor].strip()
            if stripped.startswith("@"):
                decorators.append(stripped)
                cursor -= 1
                continue
            if stripped == "":
                cursor -= 1
                continue
            break
        manual = any("pytest.mark.manual" in decorator for decorator in decorators)
        if not manual:
            # 兼容类级别或模块级装饰器：检查函数前最近一行非空内容是否缩进更浅
            for prior in reversed(lines[:index]):
                stripped = prior.strip()
                if not stripped:
                    continue
                if stripped.startswith("@") and len(prior) - len(prior.lstrip()) < indent:
                    if "pytest.mark.manual" in stripped:
                        manual = True
                break
        sig_end = index
        balance = 0
        seen_open = False
        # 处理多行函数签名，直到括号配平且出现冒号
        while sig_end < len(lines):
            for ch in lines[sig_end]:
                if ch == "(":
                    balance += 1
                    seen_open = True
                elif ch == ")":
                    balance -= 1
            if seen_open and balance <= 0 and ":" in lines[sig_end]:
                break
            sig_end += 1
        if sig_end >= len(lines):
            index += 1
            continue
        sig_line = lines[sig_end]
        close_paren = sig_line.rfind(")")
        colon_index = sig_line.find(":", close_paren + 1) if close_paren != -1 else -1
        if colon_index == -1:
            colon_index = sig_line.find(":")
        remainder = sig_line[colon_index + 1 :] if colon_index != -1 else ""
        body_lines: list[str] = []
        # 单行函数体（冒号后直接跟语句）也需要纳入检查
        if remainder.strip():
            body_lines.append(remainder)
        cursor = sig_end + 1
        while cursor < len(lines):
            current = lines[cursor]
            if current.strip() == "":
                body_lines.append(current)
                cursor += 1
                continue
            current_indent = len(current) - len(current.lstrip())
            # 缩进不大于函数定义的缩进时，说明函数体结束
            if current_indent <= indent:
                break
            body_lines.append(current)
            cursor += 1
        index = cursor
        if manual:
            continue
        body = _strip_hash_comments("\n".join(body_lines))
        rules: list[str] = []
        _check_body(rules, body)
        for rule in rules:
            violations.append(Violation(rule, rel, name))
    return violations


def _scan_go(rel: str, text: str, today: date) -> list[Violation]:
    """扫描单个 Go 测试文件。

    参数：
        rel: 文件相对路径，用于记录违规位置。
        text: 文件内容。
        today: 当前日期，用于判断 ``t.Skip`` 日期是否过期。
    返回：
        该文件内的测试卫生违规列表。
    """
    violations: list[Violation] = []
    pattern = re.compile(r"func\s+(Test\w+)\s*\(\s*(\w+)\s+\*testing\.T\s*\)\s*\{")
    for match in pattern.finditer(text):
        name = match.group(1)
        receiver = match.group(2)
        brace = match.end() - 1
        body_end = _find_matching_brace(text, brace)
        if body_end == -1:
            continue
        body = text[brace + 1 : body_end]
        cleaned = _strip_c_comments(body)
        skip = re.search(rf"{re.escape(receiver)}\.Skip\s*\(([^)]*)\)", cleaned)
        if skip:
            quoted = re.search(r'"([^"]*)"', skip.group(1))
            value = quoted.group(1) if quoted else None
            rule = _date_violation(value, today)
            if rule:
                violations.append(Violation(rule, rel, name))
        rules: list[str] = []
        normalized = re.sub(r"\s+", "", cleaned)
        if not normalized:
            rules.append("A2")
        # Go 测试除通用断言外，还接受接收者上的 Fatal/Error/Fail 调用
        tokens = list(ASSERTION_TOKENS) + [
            f"{receiver}.Fatal",
            f"{receiver}.Error",
            f"{receiver}.Fail",
        ]
        if not any(token in cleaned for token in tokens):
            rules.append("A3")
        for rule in rules:
            violations.append(Violation(rule, rel, name))
    return violations


def _rust_attrs_before(text: str, fn_start: int) -> list[str]:
    """收集 Rust 函数定义之前连续排列的属性标注。

    参数：
        text: 源码文本。
        fn_start: ``fn`` 关键字在文本中的起始下标。
    返回：
        按源码顺序排列的属性字符串列表，例如 ``#[test]``。
    """
    attrs: list[str] = []
    pos = fn_start
    while True:
        end = pos
        # 跳过属性与函数之间的空白
        while end > 0 and text[end - 1].isspace():
            end -= 1
        if end == 0 or text[end - 1] != "]":
            break
        depth = 0
        start = end - 1
        # 从右方括号向左匹配对应的左方括号，支持属性内嵌套括号
        while start >= 0:
            if text[start] == "]":
                depth += 1
            elif text[start] == "[":
                depth -= 1
                if depth == 0:
                    break
            start -= 1
        if start <= 0 or text[start - 1] != "#":
            break
        attrs.append(text[start - 1 : end])
        pos = start - 1
    attrs.reverse()
    return attrs


def _scan_rust(rel: str, text: str, today: date) -> list[Violation]:
    """扫描单个 Rust 源文件中的测试函数。

    参数：
        rel: 文件相对路径，用于记录违规位置。
        text: 文件内容。
        today: 当前日期，用于判断 ``#[ignore]`` 日期是否过期。
    返回：
        该文件内的测试卫生违规列表。
    """
    violations: list[Violation] = []
    for match in re.finditer(r"\bfn\s+(\w+)\s*\(", text):
        name = match.group(1)
        attrs = _rust_attrs_before(text, match.start())
        is_test = any(
            re.match(r"#\[(?:[\w:]+::)?test\b", attr) for attr in attrs
        )
        if not is_test:
            continue
        ignore_attr = next(
            (re.match(r'#\[ignore(?:\s*=\s*"([^"]*)")?\]', attr) for attr in attrs
            if re.match(r"#\[ignore\b", attr)),
            None,
        )
        if ignore_attr:
            rule = _date_violation(ignore_attr.group(1), today)
            if rule:
                violations.append(Violation(rule, rel, name))
        open_paren = match.end() - 1
        depth = 0
        close_paren = -1
        # 找到函数参数列表的右括号
        for idx in range(open_paren, len(text)):
            if text[idx] == "(":
                depth += 1
            elif text[idx] == ")":
                depth -= 1
                if depth == 0:
                    close_paren = idx
                    break
        if close_paren == -1:
            continue
        brace = text.find("{", close_paren)
        if brace == -1:
            continue
        body_end = _find_matching_brace(text, brace)
        if body_end == -1:
            continue
        body = _strip_c_comments(text[brace + 1 : body_end])
        rules: list[str] = []
        _check_body(rules, body)
        for rule in rules:
            violations.append(Violation(rule, rel, name))
    return violations


def _scan_ts(rel: str, text: str, today: date) -> list[Violation]:
    """扫描单个 TypeScript 测试文件。

    参数：
        rel: 文件相对路径，用于记录违规位置。
        text: 文件内容。
        today: 当前日期（当前 TS 扫描未使用日期判断，保留参数以统一签名）。
    返回：
        该文件内的测试卫生违规列表。
    """
    violations: list[Violation] = []
    # 匹配 it("name", () => { 或 test('name', async () => { 两种写法
    pattern = re.compile(
        r"\b(?:it|test)\s*\(\s*([\"'`])(?P<name>.*?)\1\s*,\s*(?:async\s*)?"
        r"(?:\(\s*\)|function\s*\(\s*\))\s*=>?\s*\{"
    )
    for match in pattern.finditer(text):
        name = match.group("name")
        brace = match.end() - 1
        body_end = _find_matching_brace(text, brace)
        if body_end == -1:
            continue
        body = _strip_c_comments(text[brace + 1 : body_end])
        rules: list[str] = []
        _check_body(rules, body)
        for rule in rules:
            violations.append(Violation(rule, rel, name))
    return violations


def scan(repo_root: Path) -> list[Violation]:
    """扫描整个仓库的测试文件并汇总违规项。

    参数：
        repo_root: 仓库根目录。
    返回：
        按文件、符号、规则排序后的违规列表。
    """
    repo_root = Path(repo_root)
    today = date.today()
    violations: list[Violation] = []
    for dirpath, dirnames, filenames in os.walk(repo_root):
        # 原地过滤跳过目录并排序，保证遍历顺序稳定
        dirnames[:] = sorted(name for name in dirnames if name not in SKIP_DIRS)
        for filename in sorted(filenames):
            path = Path(dirpath) / filename
            rel = path.relative_to(repo_root).as_posix()
            try:
                if path.suffix == ".java" and "/src/test/java/" in f"/{rel}":
                    text = path.read_text(encoding="utf-8")
                    violations.extend(_scan_java(rel, text, today))
                elif path.suffix == ".py" and (
                    filename.startswith("test_") or filename.endswith("_test.py")
                ):
                    text = path.read_text(encoding="utf-8")
                    violations.extend(_scan_python(rel, text, today))
                elif filename.endswith("_test.go"):
                    text = path.read_text(encoding="utf-8")
                    violations.extend(_scan_go(rel, text, today))
                elif path.suffix == ".rs":
                    text = path.read_text(encoding="utf-8")
                    # Rust 测试可能位于 tests 目录或文件内联 #[test] 标注
                    if "/tests/" in f"/{rel}" or "#[test]" in text or "#[tokio::test]" in text:
                        violations.extend(_scan_rust(rel, text, today))
                elif re.search(r"\.(test|spec)\.(ts|tsx)$", filename):
                    text = path.read_text(encoding="utf-8")
                    violations.extend(_scan_ts(rel, text, today))
            except UnicodeDecodeError:
                # 非 UTF-8 文件直接跳过，不视为违规
                continue
    return sorted(violations, key=lambda item: (item.file, item.symbol, item.rule))
