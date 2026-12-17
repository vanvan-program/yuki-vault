#!/usr/bin/env python3
"""版本号管理工具。

版本号规则：<主版本>.<次版本>.<修订号>+<构建号>
构建号 = 主 * 10000 + 次 * 100 + 修订，保证语义版本递增时
Android versionCode 一定递增，可以覆盖升级。

用法（在仓库根目录执行）：

    python scripts/bump_version.py patch     # 1.0.0 -> 1.0.1   修复缺陷
    python scripts/bump_version.py minor     # 1.0.0 -> 1.1.0   新增功能
    python scripts/bump_version.py major     # 1.0.0 -> 2.0.0   不兼容改动
    python scripts/bump_version.py 1.2.3     # 直接指定版本
    python scripts/bump_version.py show      # 只显示当前版本

脚本会同步更新：
    app/pubspec.yaml          version:
    app/lib/app_info.dart     appVersion / appBuild
    CHANGELOG.md              在顶部插入新版本小节（若尚未存在）

发版流程见 README 的「发布」一节。
"""

from __future__ import annotations

import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
PUBSPEC = ROOT / "app" / "pubspec.yaml"
APP_INFO = ROOT / "app" / "lib" / "app_info.dart"
CHANGELOG = ROOT / "CHANGELOG.md"

SEMVER_RE = re.compile(r"^(\d+)\.(\d+)\.(\d+)$")
PUBSPEC_RE = re.compile(r"^version:\s*(\d+\.\d+\.\d+)\+(\d+)\s*$", re.MULTILINE)
APP_VERSION_RE = re.compile(r"^const String appVersion = '(\d+\.\d+\.\d+)';\s*$", re.MULTILINE)
APP_BUILD_RE = re.compile(r"^const int appBuild = (\d+);\s*$", re.MULTILINE)

# 次版本与修订号各自最多 99，否则构建号会串位
MAX_PART = 99


def build_code(major: int, minor: int, patch: int) -> int:
    return major * 10000 + minor * 100 + patch


def read_current() -> tuple[int, int, int]:
    text = PUBSPEC.read_text(encoding="utf-8")
    m = PUBSPEC_RE.search(text)
    if not m:
        raise SystemExit(f"在 {PUBSPEC} 里找不到形如 version: 1.0.0+10000 的版本号")
    major, minor, patch = (int(x) for x in m.group(1).split("."))
    expected = build_code(major, minor, patch)
    if int(m.group(2)) != expected:
        raise SystemExit(
            f"{PUBSPEC} 的构建号 {m.group(2)} 与版本号 {m.group(1)} 不匹配，"
            f"按规则应为 {expected}。请先手动修正。"
        )
    return major, minor, patch


def next_version(current: tuple[int, int, int], part: str) -> tuple[int, int, int]:
    major, minor, patch = current
    if part == "major":
        return major + 1, 0, 0
    if part == "minor":
        return major, minor + 1, 0
    if part == "patch":
        return major, minor, patch + 1
    raise SystemExit(f"未知增量类型：{part}")


def write_version(major: int, minor: int, patch: int) -> None:
    version = f"{major}.{minor}.{patch}"
    code = build_code(major, minor, patch)

    pubspec = PUBSPEC.read_text(encoding="utf-8")
    pubspec, n = PUBSPEC_RE.subn(f"version: {version}+{code}", pubspec)
    if n != 1:
        raise SystemExit(f"{PUBSPEC} 的 version 行替换失败（替换了 {n} 处）")
    PUBSPEC.write_text(pubspec, encoding="utf-8")

    info = APP_INFO.read_text(encoding="utf-8")
    info, n1 = APP_VERSION_RE.subn(f"const String appVersion = '{version}';", info)
    info, n2 = APP_BUILD_RE.subn(f"const int appBuild = {code};", info)
    if n1 != 1 or n2 != 1:
        raise SystemExit(f"{APP_INFO} 的版本常量替换失败（appVersion {n1} 处，appBuild {n2} 处）")
    APP_INFO.write_text(info, encoding="utf-8")


def touch_changelog(version: str) -> bool:
    """在 CHANGELOG 顶部插入新版本小节；已存在则不动。返回是否插入。"""
    if not CHANGELOG.exists():
        return False
    text = CHANGELOG.read_text(encoding="utf-8")
    if f"## [{version}]" in text:
        return False
    marker = "## ["
    idx = text.find(marker)
    if idx == -1:
        return False
    today = __import__("datetime").date.today().isoformat()
    section = (
        f"## [{version}] - {today}\n\n"
        "### 新增\n\n- \n\n"
        "### 变更\n\n- \n\n"
        "### 修复\n\n- \n\n"
    )
    CHANGELOG.write_text(text[:idx] + section + text[idx:], encoding="utf-8")
    return True


def main(argv: list[str]) -> int:
    if len(argv) != 2:
        print(__doc__)
        return 2

    arg = argv[1].lower()
    current = read_current()

    if arg == "show":
        major, minor, patch = current
        print(f"{major}.{minor}.{patch}+{build_code(major, minor, patch)}")
        return 0

    if arg in {"major", "minor", "patch"}:
        target = next_version(current, arg)
    else:
        m = SEMVER_RE.match(arg)
        if not m:
            print(f"无法识别的参数：{arg}\n")
            print(__doc__)
            return 2
        target = tuple(int(x) for x in m.groups())  # type: ignore[assignment]

    if target <= current:
        raise SystemExit(f"新版本 {target} 不高于当前版本 {current}，版本号只能递增")

    if target[1] > MAX_PART or target[2] > MAX_PART:
        raise SystemExit(f"次版本与修订号各自不能超过 {MAX_PART}，否则构建号会串位")

    write_version(*target)
    version = "{}.{}.{}".format(*target)
    print(f"版本已更新：{current[0]}.{current[1]}.{current[2]} -> {version}+{build_code(*target)}")
    if touch_changelog(version):
        print(f"已在 CHANGELOG.md 顶部插入 [{version}] 小节，请填写变更内容")
    print("接下来：flutter test 通过后，提交并推送 tag v" + version)
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
