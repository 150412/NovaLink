#!/usr/bin/env python3
"""
NovaLink Tri-Platform UI Audit & Version Sync Tool
--------------------------------------------------
1. 扫描剩余 6 个 UI 文件中的旧蓝/旧灰/旧主题硬编码，输出行号、源码片段与替换建议（支持导出报告）。
2. 一键同步升级 Windows / Android / iOS 三端共 9 处配置文件的版本号与构建号（支持 --dry-run 预览）。

示例:
  python scripts/novalink_release_helper.py --scan
  python scripts/novalink_release_helper.py --scan --export ui_audit_report.md
  python scripts/novalink_release_helper.py --bump-version 1.0.4 --dry-run
  python scripts/novalink_release_helper.py --bump-version 1.1.0
"""

from __future__ import annotations

import argparse
import re
import sys
from dataclasses import dataclass
from pathlib import Path
from typing import Callable, List, Pattern, Tuple

# ==================== 1. 待审计的 6 个剩余 UI 文件 ====================

TARGET_UI_FILES: List[str] = [
    "android/src/com/moonshinelink/app/MainActivity.java",
    "android/src/com/moonshinelink/app/StreamActivity.java",
    "android/src/com/moonshinelink/app/ui/VirtualControlsOverlay.java",
    "ios/NovaLink/UI/StreamSessionView.swift",
    "ios/NovaLink/UI/VirtualControlsUIView.swift",
    "UI/RemoteViewerWindow.xaml.cs",
]

# (分类标签, 匹配正则, 推荐替换提示)
LEGACY_PATTERNS: List[Tuple[str, Pattern[str], str]] = [
    (
        "Apple/Tailwind 旧主蓝",
        re.compile(
            r"(?:0x[0-9A-Fa-f]{2}|#)(?:0A84FF|007AFF|409CFF|2593FF|3B82F6|2563EB|60A5FA|93C5FD|1D4ED8)\b",
            re.IGNORECASE,
        ),
        "改用香槟金/古铜金: Dark #E8C684 / Light #B8862E (NovaTheme.accent / champagneGold)",
    ),
    (
        "旧天蓝/青蓝强调色",
        re.compile(
            r"(?:0x[0-9A-Fa-f]{2}|#)(?:38BDF8|0EA5E9|7DD3FC|BAE6FD|06B6D4|14B8A6)\b",
            re.IGNORECASE,
        ),
        "改用流光青绿/深玉绿: Dark #3FE3C5 / Light #0D9488 (NovaTheme.secondaryAccent / kineticCyan)",
    ),
    (
        "旧系统绿状态色",
        re.compile(
            r"(?:0x[0-9A-Fa-f]{2}|#)(?:30D158|34C759|86EFAC)\b",
            re.IGNORECASE,
        ),
        "改用青绿流光 #3FE3C5 或 Emerald #34D399",
    ),
    (
        "Apple HIG 旧浅灰/暗灰底色",
        re.compile(
            r"(?:0x[0-9A-Fa-f]{2}|#)(?:F2F2F7|E5E5EA|2C2C2E|1C1C1E|39393D|06080E|0F172A|111622|121723|101521|081020|1A2D46|1E3A5F)\b",
            re.IGNORECASE,
        ),
        "改用 Obsidian/Porcelain 表面色: canvas(#0A0C11/#F5F3EE), surface(#121621/#FFFFFF), subSurface(#0E121B/#F0ECE4)",
    ),
    (
        "旧主题符号/常量引用",
        re.compile(
            r"\b(?:NovaTheme\.sky|NovaTheme\.blue|NovaTheme\.accentBlue|COL_ACCENT_BLUE|COL_ACCENT_TEAL|Color\.blue|Color\.cyan|\.systemBlue|\.systemTeal|Colors\.DeepSkyBlue|Colors\.DodgerBlue)\b"
        ),
        "替换为 NovaTheme.champagneGold / kineticCyan 或双主题语义色",
    ),
]


@dataclass
class ScanHit:
    rel_path: str
    line_no: int
    category: str
    matched: str
    suggestion: str
    line_text: str


def read_text_preserve_bom(path: Path) -> Tuple[str, bool]:
    raw = path.read_bytes()
    has_bom = raw.startswith(b"\xef\xbb\xbf")
    text = raw.decode("utf-8-sig" if has_bom else "utf-8")
    return text, has_bom


def write_text_preserve_bom(path: Path, text: str, has_bom: bool) -> None:
    encoding = "utf-8-sig" if has_bom else "utf-8"
    path.write_bytes(text.encode(encoding))


def scan_legacy_colors(repo_root: Path, export_path: Path | None = None) -> int:
    all_hits: List[ScanHit] = []
    missing_files: List[str] = []

    print("=" * 72)
    print("NovaLink 剩余 6 个 UI 文件旧主题色值扫描")
    print("=" * 72)

    for rel in TARGET_UI_FILES:
        file_path = repo_root / rel
        if not file_path.exists():
            missing_files.append(rel)
            print(f"[跳过] 未找到文件: {rel}")
            continue

        text, _ = read_text_preserve_bom(file_path)
        file_hits: List[ScanHit] = []

        for idx, line in enumerate(text.splitlines(), start=1):
            seen_tokens = set()
            for category, pattern, suggestion in LEGACY_PATTERNS:
                for m in pattern.finditer(line):
                    token = m.group(0)
                    key = (idx, token.lower())
                    if key in seen_tokens:
                        continue
                    seen_tokens.add(key)
                    file_hits.append(
                        ScanHit(
                            rel_path=rel,
                            line_no=idx,
                            category=category,
                            matched=token,
                            suggestion=suggestion,
                            line_text=line.strip(),
                        )
                    )

        all_hits.extend(file_hits)
        print(f"\n📄 {rel}  ({len(file_hits)} 处命中)")
        print("-" * 72)
        if not file_hits:
            print("  ✓ 未检测到旧蓝色/旧主题硬编码")
        else:
            for h in file_hits:
                snippet = h.line_text if len(h.line_text) <= 110 else h.line_text[:107] + "..."
                print(f"  L{h.line_no:<5} [{h.matched}] ({h.category})")
                print(f"         {snippet}")

    print("\n" + "=" * 72)
    print(f"扫描完成: 共检测 {len(TARGET_UI_FILES) - len(missing_files)} 个文件，发现 {len(all_hits)} 处旧主题硬编码。")
    if missing_files:
        print(f"缺失文件 ({len(missing_files)}): {', '.join(missing_files)}")

    if export_path is not None:
        lines: List[str] = [
            "# NovaLink 残留旧主题色值审计报告\n",
            f"总计命中：**{len(all_hits)} 处**\n",
        ]
        by_file: dict[str, List[ScanHit]] = {}
        for h in all_hits:
            by_file.setdefault(h.rel_path, []).append(h)
        for rel in TARGET_UI_FILES:
            hits = by_file.get(rel, [])
            lines.append(f"\n## `{rel}` ({len(hits)} 处)\n")
            if not hits:
                lines.append("- 无命中\n")
                continue
            lines.append("| 行号 | 命中值 | 分类 | 建议替换 | 代码片段 |\n")
            lines.append("|---:|---|---|---|---|\n")
            for h in hits:
                safe_code = h.line_text.replace("|", "\\|").replace("`", "'")
                if len(safe_code) > 90:
                    safe_code = safe_code[:87] + "..."
                lines.append(
                    f"| L{h.line_no} | `{h.matched}` | {h.category} | {h.suggestion} | `{safe_code}` |\n"
                )
        export_path.write_text("".join(lines), encoding="utf-8")
        print(f"已导出详细报告至: {export_path}")

    return len(all_hits)


# ==================== 2. 三端 9 处配置文件版本号同步 ====================

@dataclass
class VersionRule:
    rel_path: str
    desc: str
    pattern: Pattern[str]
    repl_fn: Callable[[re.Match[str], str, int], str]
    expected_count: int = 1


def build_version_rules() -> List[VersionRule]:
    return [
        # 1. Windows: MoonShineLink.csproj (4 处标签)
        VersionRule(
            "MoonShineLink.csproj",
            "VersionPrefix / InformationalVersion",
            re.compile(r"(<(?:VersionPrefix|InformationalVersion)>)(\d+\.\d+\.\d+)(</(?:VersionPrefix|InformationalVersion)>)"),
            lambda m, ver, code: f"{m.group(1)}{ver}{m.group(3)}",
            expected_count=2,
        ),
        VersionRule(
            "MoonShineLink.csproj",
            "AssemblyVersion / FileVersion",
            re.compile(r"(<(?:AssemblyVersion|FileVersion)>)(\d+\.\d+\.\d+\.\d+)(</(?:AssemblyVersion|FileVersion)>)"),
            lambda m, ver, code: f"{m.group(1)}{ver}.0{m.group(3)}",
            expected_count=2,
        ),
        # 2. Windows: Config/AppSettings.cs
        VersionRule(
            "Config/AppSettings.cs",
            "AppVersionString",
            re.compile(r'(public\s+const\s+string\s+AppVersionString\s*=\s*")(\d+\.\d+\.\d+)(";)'),
            lambda m, ver, code: f"{m.group(1)}{ver}{m.group(3)}",
            expected_count=1,
        ),
        # 3. Windows: installer/NovaLinkSetup.iss (2 处宏定义)
        VersionRule(
            "installer/NovaLinkSetup.iss",
            "MyAppVersion",
            re.compile(r'(#define\s+MyAppVersion\s+")(\d+\.\d+\.\d+)(")'),
            lambda m, ver, code: f"{m.group(1)}{ver}{m.group(3)}",
            expected_count=1,
        ),
        VersionRule(
            "installer/NovaLinkSetup.iss",
            "MyAppVersionNumeric",
            re.compile(r'(#define\s+MyAppVersionNumeric\s+")(\d+\.\d+\.\d+\.\d+)(")'),
            lambda m, ver, code: f"{m.group(1)}{ver}.0{m.group(3)}",
            expected_count=1,
        ),
        # 4. Windows: UI/MainWindow.xaml (侧栏 & 关于页 2 处)
        VersionRule(
            "UI/MainWindow.xaml",
            "TxtSidebarVersion",
            re.compile(r'(x:Name="TxtSidebarVersion"\s+Text="v)(\d+\.\d+\.\d+)(")'),
            lambda m, ver, code: f"{m.group(1)}{ver}{m.group(3)}",
            expected_count=1,
        ),
        VersionRule(
            "UI/MainWindow.xaml",
            "TxtAboutVersion",
            re.compile(r'(x:Name="TxtAboutVersion"\s+Text="NovaLink v)(\d+\.\d+\.\d+)(")'),
            lambda m, ver, code: f"{m.group(1)}{ver}{m.group(3)}",
            expected_count=1,
        ),
        # 5. Android: android/AndroidManifest.xml
        VersionRule(
            "android/AndroidManifest.xml",
            "android:versionCode",
            re.compile(r'(android:versionCode=")(\d+)(")'),
            lambda m, ver, code: f"{m.group(1)}{code}{m.group(3)}",
            expected_count=1,
        ),
        VersionRule(
            "android/AndroidManifest.xml",
            "android:versionName",
            re.compile(r'(android:versionName=")(\d+\.\d+\.\d+)(")'),
            lambda m, ver, code: f"{m.group(1)}{ver}{m.group(3)}",
            expected_count=1,
        ),
        # 6. Android: ClientIdentity.java
        VersionRule(
            "android/src/com/moonshinelink/app/net/ClientIdentity.java",
            "APP_VERSION",
            re.compile(r'(public\s+static\s+final\s+String\s+APP_VERSION\s*=\s*")(\d+\.\d+\.\d+)(";)'),
            lambda m, ver, code: f"{m.group(1)}{ver}{m.group(3)}",
            expected_count=1,
        ),
        # 7. iOS: ios/project.yml
        VersionRule(
            "ios/project.yml",
            "MARKETING_VERSION",
            re.compile(r'(MARKETING_VERSION:\s*")(\d+\.\d+\.\d+)(")'),
            lambda m, ver, code: f"{m.group(1)}{ver}{m.group(3)}",
            expected_count=1,
        ),
        VersionRule(
            "ios/project.yml",
            "CURRENT_PROJECT_VERSION",
            re.compile(r'(CURRENT_PROJECT_VERSION:\s*")(\d+)(")'),
            lambda m, ver, code: f"{m.group(1)}{code}{m.group(3)}",
            expected_count=1,
        ),
        # 8. iOS: ios/NovaLink/Info.plist
        VersionRule(
            "ios/NovaLink/Info.plist",
            "CFBundleShortVersionString",
            re.compile(r"(<key>CFBundleShortVersionString</key>\s*<string>)(\d+\.\d+\.\d+)(</string>)"),
            lambda m, ver, code: f"{m.group(1)}{ver}{m.group(3)}",
            expected_count=1,
        ),
        VersionRule(
            "ios/NovaLink/Info.plist",
            "CFBundleVersion",
            re.compile(r"(<key>CFBundleVersion</key>\s*<string>)(\d+)(</string>)"),
            lambda m, ver, code: f"{m.group(1)}{code}{m.group(3)}",
            expected_count=1,
        ),
        # 9. iOS: ios/NovaLink/App/Models.swift
        VersionRule(
            "ios/NovaLink/App/Models.swift",
            "AppConstants.appVersion",
            re.compile(r'(public\s+static\s+let\s+appVersion\s*=\s*")(\d+\.\d+\.\d+)(")'),
            lambda m, ver, code: f"{m.group(1)}{ver}{m.group(3)}",
            expected_count=1,
        ),
    ]


def compute_default_build_code(version: str) -> int:
    major, minor, patch = (int(x) for x in version.split("."))
    # 统一采用 strictly monotonic 编码 (MAJOR*10000 + MINOR*100 + PATCH)，
    # 避免 1.0.10 (10010) -> 1.1.0 (110) 版本码倒退导致升级失败
    if minor >= 100 or patch >= 100:
        raise ValueError(f"minor/patch 超出两位数范围，请显式传入 --build-code: {version}")
    return major * 10000 + minor * 100 + patch


def bump_versions(repo_root: Path, new_version: str, build_code: int | None, dry_run: bool) -> bool:
    if not re.fullmatch(r"\d+\.\d+\.\d+", new_version):
        print(f"[错误] 版本号必须是 MAJOR.MINOR.PATCH 格式（例如 1.0.4 或 1.1.0），收到: {new_version}")
        return False

    code = build_code if build_code is not None else compute_default_build_code(new_version)
    rules = build_version_rules()

    grouped: dict[str, List[VersionRule]] = {}
    for rule in rules:
        grouped.setdefault(rule.rel_path, []).append(rule)

    mode_tag = "[DRY-RUN 预览]" if dry_run else "[写入模式]"
    print("=" * 72)
    print(f"NovaLink 三端 9 处版本号同步 {mode_tag}: -> v{new_version} (buildCode={code})")
    print("=" * 72)

    all_ok = True
    updated_files = 0

    for rel_path, file_rules in grouped.items():
        fpath = repo_root / rel_path
        if not fpath.exists():
            print(f"✗ [缺失] {rel_path}")
            all_ok = False
            continue

        orig_text, has_bom = read_text_preserve_bom(fpath)
        new_text = orig_text
        changes_desc: List[str] = []

        for r in file_rules:
            matches = list(r.pattern.finditer(new_text))
            if len(matches) != r.expected_count:
                print(
                    f"⚠ [警告] {rel_path} ({r.desc}): 预期匹配 {r.expected_count} 处，实际匹配 {len(matches)} 处"
                )
                all_ok = False
                continue

            old_vals = [m.group(2) for m in matches]
            new_text = r.pattern.sub(lambda m: r.repl_fn(m, new_version, code), new_text)
            changes_desc.append(f"{r.desc}: {'/'.join(old_vals)} -> {new_version if '.' in old_vals[0] else code}")

        if new_text != orig_text:
            updated_files += 1
            if not dry_run:
                write_text_preserve_bom(fpath, new_text, has_bom)
            print(f"✓ {rel_path}")
            for d in changes_desc:
                print(f"    - {d}")
        else:
            print(f"• {rel_path} (已是目标版本，无变化)")

    print("-" * 72)
    if dry_run:
        print(f"预览完成：预计更新 {updated_files} / {len(grouped)} 个文件。去掉 --dry-run 即可实际写入。")
    else:
        print(f"同步完成：已更新 {updated_files} / {len(grouped)} 个文件。")
        if all_ok:
            print(f"\n后续发版参考命令:")
            print(f'  git add -A && git commit -m "chore: bump version to {new_version} across Windows, Android, and iOS"')
            print(f"  git tag v{new_version} && git push origin main v{new_version}")
    return all_ok


def main() -> int:
    parser = argparse.ArgumentParser(
        description="NovaLink 旧主题色值扫描 & 三端 9 处版本号同步脚本"
    )
    parser.add_argument(
        "--root",
        type=Path,
        default=Path.cwd(),
        help="NovaLink 仓库根目录路径（默认当前目录）",
    )
    parser.add_argument(
        "--scan",
        action="store_true",
        help="扫描剩余 6 个 UI 文件中的旧蓝色/旧主题硬编码",
    )
    parser.add_argument(
        "--export",
        type=Path,
        default=None,
        help="将扫描结果导出为 Markdown 审计报告（例如 ui_audit_report.md）",
    )
    parser.add_argument(
        "--bump-version",
        type=str,
        default=None,
        metavar="X.Y.Z",
        help="一键同步三端 9 处配置文件的版本号（例如 1.0.4 或 1.1.0）",
    )
    parser.add_argument(
        "--build-code",
        type=int,
        default=None,
        help="手动指定 Android versionCode / iOS CFBundleVersion（默认按 1.0.4->104, 1.1.0->110 自动换算）",
    )
    parser.add_argument(
        "--dry-run",
        action="store_true",
        help="仅预览版本号变更，不写入磁盘",
    )

    args = parser.parse_args()
    repo_root = args.root.resolve()

    if not (repo_root / "MoonShineLink.csproj").exists():
        print(f"[提示] 当前目录 ({repo_root}) 未找到 MoonShineLink.csproj，请确认是否在 NovaLink 仓库根目录运行或通过 --root 指定。")

    run_scan = args.scan or (args.bump_version is None)
    exit_code = 0

    if run_scan:
        scan_legacy_colors(repo_root, export_path=args.export)

    if args.bump_version:
        ok = bump_versions(repo_root, args.bump_version, args.build_code, args.dry_run)
        if not ok:
            exit_code = 1

    return exit_code


if __name__ == "__main__":
    sys.exit(main())