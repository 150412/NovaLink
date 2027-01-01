git pull origin main
cat << 'EOF' > scripts/fix_build_errors.py
#!/usr/bin/env python3
"""Fix WPF MC4111 ScaleTransform Setter errors and iOS SwiftUI ShapeStyle compile errors."""
from __future__ import annotations

import re
import sys
from pathlib import Path


def read_preserve_bom(p: Path) -> tuple[str, bool]:
    raw = p.read_bytes()
    bom = raw.startswith(b"\xef\xbb\xbf")
    return raw.decode("utf-8-sig" if bom else "utf-8"), bom


def write_preserve_bom(p: Path, text: str, bom: bool) -> None:
    p.write_bytes(text.encode("utf-8-sig" if bom else "utf-8"))


def fix_wpf_scale_setters(path: Path) -> int:
    if not path.exists():
        print(f"[跳过] 未找到 {path}")
        return 0

    text, bom = read_preserve_bom(path)
    eol = "\r\n" if "\r\n" in text else "\n"
    fixed_count = 0

    trigger_re = re.compile(r"<Trigger\b[^>]*>.*?</Trigger>", re.DOTALL)
    sx_re = re.compile(
        r'^[ \t]*<Setter\s+TargetName="([^"]+)"\s+Property="ScaleX"\s+Value="([^"]+)"\s*/>[ \t]*\r?\n?',
        re.MULTILINE,
    )
    sy_re = re.compile(
        r'^[ \t]*<Setter\s+TargetName="([^"]+)"\s+Property="ScaleY"\s+Value="([^"]+)"\s*/>[ \t]*\r?\n?',
        re.MULTILINE,
    )

    def repl_trigger(m: re.Match[str]) -> str:
        nonlocal fixed_count
        block = m.group(0)
        mx = sx_re.search(block)
        my = sy_re.search(block)
        if not mx and not my:
            return block

        target = (mx or my).group(1)
        vx = mx.group(2) if mx else "0.96"
        vy = my.group(2) if my else vx

        # Determine indentation of </Trigger>
        close_m = re.search(r"([ \t]*)</Trigger>$", block)
        ind = close_m.group(1) if close_m else "                            "
        i1 = ind + "    "
        i2 = ind + "        "
        i3 = ind + "            "
        i4 = ind + "                "

        new_block = sx_re.sub("", block)
        new_block = sy_re.sub("", new_block)

        actions = (
            f'{i1}<Trigger.EnterActions>{eol}'
            f'{i2}<BeginStoryboard>{eol}'
            f'{i3}<Storyboard>{eol}'
            f'{i4}<DoubleAnimation Storyboard.TargetName="{target}" Storyboard.TargetProperty="ScaleX" To="{vx}" Duration="0:0:0.06"/>{eol}'
            f'{i4}<DoubleAnimation Storyboard.TargetName="{target}" Storyboard.TargetProperty="ScaleY" To="{vy}" Duration="0:0:0.06"/>{eol}'
            f'{i3}</Storyboard>{eol}'
            f'{i2}</BeginStoryboard>{eol}'
            f'{i1}</Trigger.EnterActions>{eol}'
            f'{i1}<Trigger.ExitActions>{eol}'
            f'{i2}<BeginStoryboard>{eol}'
            f'{i3}<Storyboard>{eol}'
            f'{i4}<DoubleAnimation Storyboard.TargetName="{target}" Storyboard.TargetProperty="ScaleX" To="1" Duration="0:0:0.12"/>{eol}'
            f'{i4}<DoubleAnimation Storyboard.TargetName="{target}" Storyboard.TargetProperty="ScaleY" To="1" Duration="0:0:0.12"/>{eol}'
            f'{i3}</Storyboard>{eol}'
            f'{i2}</BeginStoryboard>{eol}'
            f'{i1}</Trigger.ExitActions>{eol}'
        )

        new_block = re.sub(r"([ \t]*)</Trigger>$", actions + r"\1</Trigger>", new_block)
        fixed_count += 1
        return new_block

    new_text = trigger_re.sub(repl_trigger, text)
    if new_text != text:
        write_preserve_bom(path, new_text, bom)
    print(f"✓ {path}: 修复 {fixed_count} 处 ScaleTransform Trigger")
    return fixed_count


def fix_ios_swift(root: Path) -> int:
    total = 0

    dev_path = root / "ios/NovaLink/UI/DevicesTabView.swift"
    if dev_path.exists():
        text, bom = read_preserve_bom(dev_path)
        old = ".strokeBorder(NovaTheme.kineticAuraGradient(dark: true).opacity(0.55), lineWidth: 1.0)"
        new = ".strokeBorder(NovaTheme.kineticAuraGradient(dark: true), lineWidth: 1.0)\n                                .opacity(0.55)"
        if old in text:
            write_preserve_bom(dev_path, text.replace(old, new), bom)
            total += 1
            print(f"✓ {dev_path}: 修复 LinearGradient.opacity ShapeStyle 编译错误")
        else:
            print(f"• {dev_path}: 无需修改或已修复")

    theme_path = root / "ios/NovaLink/UI/Theme.swift"
    if theme_path.exists():
        text, bom = read_preserve_bom(theme_path)
        old = "shape.fill(dark ? .ultraThinMaterial : .regularMaterial)"
        new = "shape.fill(dark ? Material.ultraThinMaterial : Material.regularMaterial)"
        if old in text:
            write_preserve_bom(theme_path, text.replace(old, new), bom)
            total += 1
            print(f"✓ {theme_path}: 补全 Material 显式类型")
        else:
            print(f"• {theme_path}: 无需修改或已修复")

    return total


def main() -> int:
    root = Path.cwd()
    w1 = fix_wpf_scale_setters(root / "UI/MainWindow.xaml")
    w2 = fix_wpf_scale_setters(root / "UI/RemoteViewerWindow.xaml")
    i1 = fix_ios_swift(root)
    print(f"\n修复完成：Windows 共 {w1 + w2} 处，iOS 共 {i1} 处。")
    return 0


if __name__ == "__main__":
    sys.exit(main())
EOF
python3 scripts/fix_build_errors.py
