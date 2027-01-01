#!/usr/bin/env python3
"""
NovaLink Obsidian Kinetic & Porcelain Silk Automated UI Theme Migrator
----------------------------------------------------------------------
安全升级剩余 6 个 UI 文件到双主题配色体系（仅更新语义调色板、常量和硬编码色值，
不改动业务逻辑与方法签名，确保 Windows / Android / iOS 100% 可编译）。

用法:
  python scripts/apply_kinetic_theme.py --dry-run
  python scripts/apply_kinetic_theme.py --summary ui_migration_summary.md
"""

from __future__ import annotations

import argparse
import re
import sys
from dataclasses import dataclass, field
from pathlib import Path
from typing import Dict, List, Tuple


@dataclass
class FileChangeReport:
    rel_path: str
    replacements: int = 0
    samples: List[Tuple[int, str, str]] = field(default_factory=list)


def read_preserve_bom(path: Path) -> Tuple[str, bool]:
    raw = path.read_bytes()
    has_bom = raw.startswith(b"\xef\xbb\xbf")
    return raw.decode("utf-8-sig" if has_bom else "utf-8"), has_bom


def write_preserve_bom(path: Path, text: str, has_bom: bool) -> None:
    path.write_bytes(text.encode("utf-8-sig" if has_bom else "utf-8"))


# 通用 ARGB 十六进制 RGB 尾段映射（保留原有前两位 Alpha 通道）
DARK_HEX_RGB_MAP: Dict[str, str] = {
    # 旧主蓝 -> 香槟金 (#E8C684) / 亮香槟金 (#F5DAA2)
    "0A84FF": "E8C684",
    "3B82F6": "E8C684",
    "2563EB": "D4A553",
    "1D4ED8": "D4A553",
    "409CFF": "F5DAA2",
    "2593FF": "F5DAA2",
    "60A5FA": "F5DAA2",
    "93C5FD": "F5DAA2",
    # 旧天蓝 / 青蓝 -> 流光青绿 (#3FE3C5)
    "38BDF8": "3FE3C5",
    "0EA5E9": "3FE3C5",
    "06B6D4": "3FE3C5",
    "14B8A6": "3FE3C5",
    "7DD3FC": "7CF3DE",
    "BAE6FD": "7CF3DE",
    # 旧系统绿 -> 流光青绿
    "30D158": "3FE3C5",
    "34C759": "0D9488",
    "86EFAC": "7CF3DE",
    # 旧浅蓝 -> 古铜金 (浅色态)
    "007AFF": "B8862E",
    # 旧深蓝灰底 -> 暗曜石墨黑
    "06080E": "0A0C11",
    "0F172A": "0D1017",
    "111622": "121621",
    "121723": "121621",
    "101521": "0E121B",
    "081020": "0A0C11",
    "1A2D46": "1E2231",
    "1E3A5F": "1E2231",
}

# Android MainActivity 语义调色板（1:1 对齐 NovaTheme.java）
MAIN_DARK_PALETTE: Dict[str, str] = {
    "cBg": "0xFF0A0C11",
    "cCard": "0xFF121621",
    "cSubCard": "0xFF0E121B",
    "cPillBg": "0x1AFFFFFF",
    "cBorder": "0x30E8C684",
    "cText": "0xFFF4F5F8",
    "cSubText": "0xFF8E96A4",
    "cAccent": "0xFFE8C684",
    "cAccentDark": "0xFFF5DAA2",
    "cAccentSoft": "0x26E8C684",
    "cInput": "0xFF0E121B",
    "cNavBg": "0xE6141824",
}

MAIN_LIGHT_PALETTE: Dict[str, str] = {
    "cBg": "0xFFF5F3EE",
    "cCard": "0xFFFFFFFF",
    "cSubCard": "0xFFF0ECE4",
    "cPillBg": "0x121E2028",
    "cBorder": "0x2CB8862E",
    "cText": "0xFF161A22",
    "cSubText": "0xFF5E6472",
    "cAccent": "0xFFB8862E",
    "cAccentDark": "0xFF986B20",
    "cAccentSoft": "0x1DB8862E",
    "cInput": "0xFFF1EDE5",
    "cNavBg": "0xF0FCFBF8",
}

HEX_0X_RE = re.compile(r"0x([0-9A-Fa-f]{2})([0-9A-Fa-f]{6})\b")
HEX_HASH_RE = re.compile(r"#([0-9A-Fa-f]{2})?([0-9A-Fa-f]{6})\b")


def replace_0x_colors(line: str, rgb_map: Dict[str, str]) -> str:
    def _sub(m: re.Match[str]) -> str:
        alpha = m.group(1).upper()
        rgb = m.group(2).upper()
        new_rgb = rgb_map.get(rgb)
        if not new_rgb:
            return m.group(0)
        return f"0x{alpha}{new_rgb}"

    return HEX_0X_RE.sub(_sub, line)


def replace_hash_colors(line: str, rgb_map: Dict[str, str]) -> str:
    def _sub(m: re.Match[str]) -> str:
        alpha = (m.group(1) or "").upper()
        rgb = m.group(2).upper()
        new_rgb = rgb_map.get(rgb)
        if not new_rgb:
            return m.group(0)
        return f"#{alpha}{new_rgb}"

    return HEX_HASH_RE.sub(_sub, line)


def migrate_android_main_activity(text: str) -> Tuple[str, int, List[Tuple[int, str, str]]]:
    lines = text.splitlines(keepends=True)
    out: List[str] = []
    changes = 0
    samples: List[Tuple[int, str, str]] = []

    palette_assign_re = re.compile(
        r"^(\s*)(cBg|cCard|cSubCard|cPillBg|cBorder|cText|cSubText|cAccent|cAccentDark|cAccentSoft|cInput|cNavBg)(\s*=\s*)(0x[0-9A-Fa-f]{8})(\s*;.*)$"
    )

    # 识别深色/浅色主调色板初始化块
    palette_mode: str | None = None
    in_palette_block = False

    for idx, line in enumerate(lines, start=1):
        new_line = line
        stripped = line.strip()

        if "if (darkTheme)" in stripped and "{" in stripped:
            # 往前探测 15 行内是否包含 cBg = / cAccent =，确认是调色板初始化块
            lookahead = "".join(lines[idx - 1 : min(len(lines), idx + 18)])
            if "cBg =" in lookahead and "cAccent =" in lookahead:
                in_palette_block = True
                palette_mode = "dark"
        elif in_palette_block and re.match(r"^\}\s*else\s*\{", stripped):
            palette_mode = "light"
        elif in_palette_block and stripped == "}":
            in_palette_block = False
            palette_mode = None

        if in_palette_block and palette_mode is not None:
            m = palette_assign_re.match(line.rstrip("\r\n"))
            if m:
                var_name = m.group(2)
                target_map = MAIN_DARK_PALETTE if palette_mode == "dark" else MAIN_LIGHT_PALETTE
                target_val = target_map.get(var_name)
                if target_val and m.group(4).upper() != target_val.upper():
                    eol = line[len(line.rstrip("\r\n")) :]
                    new_line = f"{m.group(1)}{var_name}{m.group(3)}{target_val}{m.group(5)}{eol}"
        else:
            # 块外残留的旧蓝/旧青绿/Apple HIG 灰底替换
            extra_map = dict(DARK_HEX_RGB_MAP)
            extra_map.update(
                {
                    "F2F2F7": "F5F3EE",
                    "E5E5EA": "ECE7DE",
                    "2C2C2E": "141822",
                    "1C1C1E": "121621",
                    "39393D": "1D2230",
                }
            )
            new_line = replace_0x_colors(new_line, extra_map)

        if new_line != line:
            changes += 1
            if len(samples) < 12:
                samples.append((idx, line.strip(), new_line.strip()))
        out.append(new_line)

    return "".join(out), changes, samples


def migrate_android_stream_activity(text: str) -> Tuple[str, int, List[Tuple[int, str, str]]]:
    lines = text.splitlines(keepends=True)
    out: List[str] = []
    changes = 0
    samples: List[Tuple[int, str, str]] = []

    const_overrides = {
        "COL_CARD_STROKE": "0x36E8C684",
        "COL_ACCENT_BLUE": "0xFFE8C684",
        "COL_ACCENT_TEAL": "0xFF3FE3C5",
    }
    const_re = re.compile(
        r"^(\s*private\s+static\s+final\s+int\s+)(COL_CARD_STROKE|COL_ACCENT_BLUE|COL_ACCENT_TEAL)(\s*=\s*)(0x[0-9A-Fa-f]{8})(\s*;.*)$"
    )

    for idx, line in enumerate(lines, start=1):
        new_line = line
        m = const_re.match(line.rstrip("\r\n"))
        if m:
            target_val = const_overrides[m.group(2)]
            if m.group(4).upper() != target_val.upper():
                eol = line[len(line.rstrip("\r\n")) :]
                new_line = f"{m.group(1)}{m.group(2)}{m.group(3)}{target_val}{m.group(5)}{eol}"
        else:
            new_line = replace_0x_colors(new_line, DARK_HEX_RGB_MAP)

        if new_line != line:
            changes += 1
            if len(samples) < 12:
                samples.append((idx, line.strip(), new_line.strip()))
        out.append(new_line)

    return "".join(out), changes, samples


def migrate_hex_file(
    text: str,
    extra_exact: Dict[str, str] | None = None,
    rgb_override: Dict[str, str] | None = None,
) -> Tuple[str, int, List[Tuple[int, str, str]]]:
    rgb_map = dict(DARK_HEX_RGB_MAP)
    if rgb_override:
        rgb_map.update(rgb_override)

    lines = text.splitlines(keepends=True)
    out: List[str] = []
    changes = 0
    samples: List[Tuple[int, str, str]] = []

    for idx, line in enumerate(lines, start=1):
        new_line = line
        if extra_exact:
            for old_s, new_s in extra_exact.items():
                if old_s in new_line:
                    new_line = new_line.replace(old_s, new_s)
        new_line = replace_0x_colors(new_line, rgb_map)
        if new_line != line:
            changes += 1
            if len(samples) < 12:
                samples.append((idx, line.strip(), new_line.strip()))
        out.append(new_line)

    return "".join(out), changes, samples


def migrate_windows_remote_viewer_cs(text: str) -> Tuple[str, int, List[Tuple[int, str, str]]]:
    lines = text.splitlines(keepends=True)
    out: List[str] = []
    changes = 0
    samples: List[Tuple[int, str, str]] = []

    # Color.FromArgb(alpha, 0x0A, 0x84, 0xFF) 或 (alpha, 10, 132, 255) -> Champagne Gold
    argb_blue_re = re.compile(
        r"Color\.FromArgb\(\s*([^,]+),\s*(?:0x0A|10)\s*,\s*(?:0x84|132)\s*,\s*(?:0xFF|255)\s*\)",
        re.IGNORECASE,
    )
    # Color.FromRgb(48, 209, 88) -> Kinetic Cyan (0x3F, 0xE3, 0xC5)
    rgb_green_re = re.compile(
        r"Color\.FromRgb\(\s*(?:0x30|48)\s*,\s*(?:0xD1|209)\s*,\s*(?:0x58|88)\s*\)",
        re.IGNORECASE,
    )
    # Color.FromRgb(10, 132, 255) / (59, 130, 246) -> Champagne Gold
    rgb_blue_re = re.compile(
        r"Color\.FromRgb\(\s*(?:(?:0x0A|10)\s*,\s*(?:0x84|132)\s*,\s*(?:0xFF|255)|(?:0x3B|59)\s*,\s*(?:0x82|130)\s*,\s*(?:0xF6|246))\s*\)",
        re.IGNORECASE,
    )
    # Color.FromRgb(56, 189, 248) -> Kinetic Cyan
    rgb_sky_re = re.compile(
        r"Color\.FromRgb\(\s*(?:0x38|56)\s*,\s*(?:0xBD|189)\s*,\s*(?:0xF8|248)\s*\)",
        re.IGNORECASE,
    )

    for idx, line in enumerate(lines, start=1):
        new_line = line
        new_line = argb_blue_re.sub(r"Color.FromArgb(\1, 0xE8, 0xC6, 0x84)", new_line)
        new_line = rgb_green_re.sub("Color.FromRgb(0x3F, 0xE3, 0xC5)", new_line)
        new_line = rgb_blue_re.sub("Color.FromRgb(0xE8, 0xC6, 0x84)", new_line)
        new_line = rgb_sky_re.sub("Color.FromRgb(0x3F, 0xE3, 0xC5)", new_line)
        new_line = replace_hash_colors(new_line, DARK_HEX_RGB_MAP)

        if new_line != line:
            changes += 1
            if len(samples) < 12:
                samples.append((idx, line.strip(), new_line.strip()))
        out.append(new_line)

    return "".join(out), changes, samples


def main() -> int:
    parser = argparse.ArgumentParser(
        description="将 NovaLink 剩余 6 个 UI 文件升级至 Obsidian Kinetic & Porcelain Silk 双主题"
    )
    parser.add_argument("--root", type=Path, default=Path.cwd(), help="仓库根目录")
    parser.add_argument("--dry-run", action="store_true", help="仅预览变更，不写入磁盘")
    parser.add_argument("--summary", type=Path, default=None, help="导出 Markdown 变更摘要")
    args = parser.parse_args()

    root = args.root.resolve()
    jobs = [
        ("android/src/com/moonshinelink/app/MainActivity.java", migrate_android_main_activity),
        ("android/src/com/moonshinelink/app/StreamActivity.java", migrate_android_stream_activity),
        (
            "android/src/com/moonshinelink/app/ui/VirtualControlsOverlay.java",
            lambda t: migrate_hex_file(t, rgb_override={"38BDF8": "E8C684"}),
        ),
        (
            "ios/NovaLink/UI/StreamSessionView.swift",
            lambda t: migrate_hex_file(t, extra_exact={"NovaTheme.sky": "NovaTheme.champagneGold"}),
        ),
        (
            "ios/NovaLink/UI/VirtualControlsUIView.swift",
            lambda t: migrate_hex_file(
                t,
                extra_exact={"0xFF38BDF8": "0xFFE8C684", "0xEE3B82F6": "0xEED4A553"},
                rgb_override={"38BDF8": "E8C684"},
            ),
        ),
        ("UI/RemoteViewerWindow.xaml.cs", migrate_windows_remote_viewer_cs),
    ]

    mode_str = "[DRY-RUN 预览]" if args.dry_run else "[写入模式]"
    print("=" * 72)
    print(f"NovaLink 双主题 UI 自动迁移 {mode_str}")
    print("=" * 72)

    reports: List[FileChangeReport] = []
    total_changes = 0

    for rel_path, fn in jobs:
        fpath = root / rel_path
        if not fpath.exists():
            print(f"⚠ [跳过] 未找到文件: {rel_path}")
            continue

        orig_text, has_bom = read_preserve_bom(fpath)
        new_text, count, samples = fn(orig_text)
        reports.append(FileChangeReport(rel_path, count, samples))
        total_changes += count

        if count > 0 and not args.dry_run:
            write_preserve_bom(fpath, new_text, has_bom)

        status = f"更新 {count} 行" if count > 0 else "无变更"
        print(f"✓ {rel_path} -> {status}")
        for ln, old_l, new_l in samples[:5]:
            print(f"    L{ln}:")
            print(f"      - {old_l[:100]}")
            print(f"      + {new_l[:100]}")

    print("-" * 72)
    print(f"总计处理 {len(reports)} 个文件，共 {total_changes} 行变更。")

    if args.summary is not None:
        md = [
            f"# NovaLink 双主题 UI 迁移摘要 ({'预览' if args.dry_run else '已写入'})\n",
            f"共更新 **{total_changes} 行**（覆盖 {len(reports)} 个文件）。\n",
            "\n| 文件 | 变更行数 |\n|---|---:|\n",
        ]
        for r in reports:
            md.append(f"| `{r.rel_path}` | {r.replacements} |\n")
        for r in reports:
            if not r.samples:
                continue
            md.append(f"\n### `{r.rel_path}` 变更示例\n```diff\n")
            for ln, old_l, new_l in r.samples:
                md.append(f"@@ L{ln} @@\n- {old_l}\n+ {new_l}\n")
            md.append("```\n")
        args.summary.write_text("".join(md), encoding="utf-8")
        print(f"已导出变更摘要至: {args.summary}")

    return 0


if __name__ == "__main__":
    sys.exit(main())
