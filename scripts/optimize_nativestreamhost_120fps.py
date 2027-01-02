#!/usr/bin/env python3
"""
NovaLink NativeStreamHost 2K/4K 120fps Safe Patcher
---------------------------------------------------
针对 Services/NativeStreamHost.cs 应用 5 项经代码核实的 2K/4K 120fps 核心性能优化：
  1. MFT 编码速度档位按像素吞吐率动态分级（4K120 -> 0u 极速档，2K120 -> 15u Speed 档，<=1080p120 -> 40u 锐利文字 RDO）
  2. 2K/4K 120fps 放宽 VBV 缓冲区与峰值码率容限，并在 >300 Mpix/s 的 H.264 场景关闭串行 CABAC 避免核显吞吐受限
  3. NV12 异步输入环形缓冲槽位由 5 增至 8（消除 120fps GPU 渲染与硬编引擎回绕停顿）
  4. DXGI AcquireNextFrame 改为防过冲超时切片（remMs<=1.4ms 改用 0ms 非阻塞轮询+短自旋，并将 minFrameGapMs 调至 0.72×）
  5. 调整 UDP 发包限速（Pacer）阈值与 120fps maxSpanMs 上限，避免 2K/4K P 帧被误限速和 Thread.Sleep(1) 睡过头

特性：
  - 严格精确匹配校验：若任何一处代码块未命中（且非已打补丁状态），立即中止且绝不写入磁盘
  - 幂等可重入：已应用的补丁会自动识别并跳过
  - 完整保留原文件 UTF-8 BOM 与换行符风格（CRLF / LF）

用法：
  python scripts/optimize_nativestreamhost_120fps.py --dry-run
  python scripts/optimize_nativestreamhost_120fps.py
  python scripts/optimize_nativestreamhost_120fps.py --bump-version 1.0.6
"""

from __future__ import annotations

import argparse
import difflib
import subprocess
import sys
from dataclasses import dataclass
from pathlib import Path
from typing import List, Tuple


@dataclass(frozen=True)
class PatchHunk:
    id: str
    title: str
    old_block: str
    new_block: str


PATCH_HUNKS: List[PatchHunk] = [
    PatchHunk(
        id="1/6",
        title="放宽 2K/4K 120fps VBV 缓冲区与峰值码率上限（避免 QSV/AMF 二次重编码）",
        old_block=(
            "                            uint peakBitrate = (uint)Math.Min(320_000_000UL, (ulong)bitrate * (isWan ? 120UL : 135UL) / 100UL);\n"
            "                            uint vbvBufBytes = isWan\n"
            "                                ? (uint)Math.Clamp((ulong)bitrate / 80UL, 250_000UL, 1_500_000UL)\n"
            "                                : (uint)Math.Clamp((ulong)bitrate / 64UL, 450_000UL, 3_000_000UL);"
        ),
        new_block=(
            "                            bool highRate120 = ((ulong)w * h * Math.Max(30u, fps)) > 300_000_000UL;\n"
            "                            uint peakBitrate = (uint)Math.Min(320_000_000UL, (ulong)bitrate * (isWan ? 125UL : (highRate120 ? 150UL : 135UL)) / 100UL);\n"
            "                            uint vbvBufBytes = isWan\n"
            "                                ? (uint)Math.Clamp((ulong)bitrate / (highRate120 ? 40UL : 80UL), 350_000UL, 2_500_000UL)\n"
            "                                : (uint)Math.Clamp((ulong)bitrate / (highRate120 ? 24UL : 48UL), 600_000UL, 5_000_000UL);"
        ),
    ),
    PatchHunk(
        id="2/6",
        title="MFT QualityVsSpeed 按像素吞吐率动态分级（4K120=0u, 2K120=15u, <=1080p120=40u）",
        old_block=(
            "                            SetVal(CODECAPI_AVEncCommonQualityVsSpeed, isAux ? 35u : 45u); // Balanced-sharp text RDO (eliminates TU7 4K font ringing!)"
        ),
        new_block=(
            "                            ulong encPixelRate = (ulong)w * h * Math.Max(30u, fps);\n"
            "                            uint qVsSpeed = isAux\n"
            "                                ? (encPixelRate > 300_000_000UL ? 0u : 25u)\n"
            "                                : (encPixelRate > 600_000_000UL ? 0u : (encPixelRate > 300_000_000UL ? 15u : 40u));\n"
            "                            SetVal(CODECAPI_AVEncCommonQualityVsSpeed, qVsSpeed); // Adaptive speed tier: TU7/P1 for 4K120, TU6/Speed for 2K120, sharp RDO <=1080p120"
        ),
    ),
    PatchHunk(
        id="3/6",
        title="H.264 在 >300 Mpix/s（2K/4K 120fps）自动关闭串行 CABAC 提升硬编吞吐",
        old_block=(
            "                                SetVal(CODECAPI_AVEncH264CABACEnable, true);"
        ),
        new_block=(
            "                                SetVal(CODECAPI_AVEncH264CABACEnable, ((ulong)w * h * Math.Max(30u, fps)) <= 300_000_000UL);"
        ),
    ),
    PatchHunk(
        id="4/6",
        title="NV12 异步输入环形缓冲槽位 5 -> 8（消除 120fps GPU 队列回绕停顿）",
        old_block=(
            "                const int nv12Slots = 5;"
        ),
        new_block=(
            "                const int nv12Slots = 8;"
        ),
    ),
    PatchHunk(
        id="5/6",
        title="AcquireNextFrame 防过冲切片 + 0ms 短自旋精准卡点 + minFrameGapMs 0.80 -> 0.72",
        old_block=(
            "                    double minFrameGapMs = frameIntervalMs * 0.80;"
        ),
        new_block=(
            "                    double minFrameGapMs = frameIntervalMs * 0.72;"
        ),
    ),
    PatchHunk(
        id="5b/6",
        title="AcquireNextFrame 超时由 Ceiling 改为 Floor 防调度过冲",
        old_block=(
            "                            uint maxWaitSlice = recentMouse ? 2u : (isStaticIdle ? 16u : 8u);\n"
            "                            uint acqTimeout = (uint)Math.Clamp((int)Math.Ceiling(remMs), 1, (int)maxWaitSlice);\n"
            "                            var hrWait = dup.AcquireNextFrame(acqTimeout, out OutduplFrameInfo fiW, out IDXGIResource? resW);"
        ),
        new_block=(
            "                            uint maxWaitSlice = recentMouse ? 2u : (isStaticIdle ? 16u : (frameIntervalMs <= 9.0 ? 4u : 8u));\n"
            "                            uint acqTimeout = remMs <= 1.4\n"
            "                                ? 0u\n"
            "                                : (uint)Math.Clamp((int)Math.Floor(remMs - 1.0), 1, (int)maxWaitSlice);\n"
            "                            if (acqTimeout == 0u)\n"
            "                            {\n"
            "                                if (remMs > 0.7) Thread.Yield();\n"
            "                                else Thread.SpinWait(64);\n"
            "                            }\n"
            "                            var hrWait = dup.AcquireNextFrame(acqTimeout, out OutduplFrameInfo fiW, out IDXGIResource? resW);"
        ),
    ),
    PatchHunk(
        id="6/6",
        title="放宽局域网 2K/4K 120fps UDP Pacer 阈值并收紧 maxSpanMs 与 Thread.Sleep(1) 门槛",
        old_block=(
            "            double frameMs = 1000.0 / Math.Max(30, _fps);\n"
            "            bool pace = (_isWan && pktTotal >= 8) || (!_isWan && (isKeyFrame ? pktTotal >= 20 : pktTotal >= 28));\n"
            "            double maxSpanMs = _isWan\n"
            "                ? (isKeyFrame ? Math.Min(22.0, Math.Max(10.0, pktTotal * 0.05)) : Math.Min(6.5, frameMs * 0.58))\n"
            "                : (isKeyFrame ? Math.Min(12.0, Math.Max(4.0, pktTotal * 0.025)) : Math.Min(4.5, frameMs * 0.55));"
        ),
        new_block=(
            "            double frameMs = 1000.0 / Math.Max(30, _fps);\n"
            "            bool highFps = frameMs <= 9.0;\n"
            "            bool pace = (_isWan && pktTotal >= 12) || (!_isWan && (isKeyFrame ? pktTotal >= 40 : pktTotal >= (highFps ? 88 : 48)));\n"
            "            double maxSpanMs = _isWan\n"
            "                ? (isKeyFrame ? Math.Min(highFps ? 10.0 : 22.0, Math.Max(6.0, pktTotal * 0.035)) : Math.Min(highFps ? 3.8 : 6.5, frameMs * 0.48))\n"
            "                : (isKeyFrame ? Math.Min(highFps ? 5.5 : 12.0, Math.Max(2.5, pktTotal * 0.018)) : Math.Min(highFps ? 2.5 : 4.5, frameMs * 0.36));"
        ),
    ),
    PatchHunk(
        id="6b/6",
        title="Pacer Thread.Sleep(1) 门槛由 1.5ms 提至 2.5ms（避免 Windows 定时抖动过睡）",
        old_block=(
            "                    double gapMs = targetMs - elapsedMs;\n"
            "                    if (gapMs >= 1.5) Thread.Sleep(1);"
        ),
        new_block=(
            "                    double gapMs = targetMs - elapsedMs;\n"
            "                    if (gapMs >= 2.5) Thread.Sleep(1);"
        ),
    ),
]


def read_text_preserve_format(path: Path) -> Tuple[str, bool, str]:
    raw = path.read_bytes()
    has_bom = raw.startswith(b"\xef\xbb\xbf")
    text = raw.decode("utf-8-sig" if has_bom else "utf-8")
    eol = "\r\n" if "\r\n" in text else "\n"
    normalized = text.replace("\r\n", "\n")
    return normalized, has_bom, eol


def write_text_preserve_format(path: Path, normalized_text: str, has_bom: bool, eol: str) -> None:
    final_text = normalized_text.replace("\n", eol) if eol != "\n" else normalized_text
    encoding = "utf-8-sig" if has_bom else "utf-8"
    path.write_bytes(final_text.encode(encoding))


def line_number_of(text: str, needle: str) -> int:
    idx = text.find(needle)
    if idx < 0:
        return -1
    return text.count("\n", 0, idx) + 1


def apply_patches(target: Path, dry_run: bool, check_only: bool) -> int:
    if not target.exists():
        print(f"[错误] 未找到目标文件: {target}", file=sys.stderr)
        return 2

    orig, has_bom, eol = read_text_preserve_format(target)
    updated = orig

    applied = 0
    already = 0
    failed = 0

    mode_label = "[CHECK 校验]" if check_only else ("[DRY-RUN 预览]" if dry_run else "[APPLY 写入]")
    print("=" * 76)
    print(f"NovaLink NativeStreamHost 2K/4K 120fps 补丁 {mode_label}")
    print(f"目标文件: {target} (EOL={'CRLF' if eol == chr(13)+chr(10) else 'LF'}, BOM={has_bom})")
    print("=" * 76)

    for h in PATCH_HUNKS:
        old_cnt = updated.count(h.old_block)
        new_cnt = updated.count(h.new_block)
        if old_cnt == 1:
            ln = line_number_of(updated, h.old_block)
            updated = updated.replace(h.old_block, h.new_block, 1)
            applied += 1
            print(f"✓ [{h.id}] L{ln:<5} 待应用 -> {h.title}")
        elif old_cnt == 0 and new_cnt == 1:
            ln = line_number_of(updated, h.new_block)
            already += 1
            print(f"• [{h.id}] L{ln:<5} 已应用 -> {h.title}")
        else:
            failed += 1
            print(
                f"✗ [{h.id}] 匹配异常 (old={old_cnt}, new={new_cnt}) -> {h.title}",
                file=sys.stderr,
            )

    print("-" * 76)
    if failed > 0:
        print(f"[中止] 有 {failed} 处补丁未精确匹配，未修改任何文件。", file=sys.stderr)
        return 1

    if applied == 0:
        print(f"全部 {already}/{len(PATCH_HUNKS)} 项优化均已就位，无需重复修改。")
        return 0

    if dry_run or check_only:
        diff = difflib.unified_diff(
            orig.splitlines(keepends=True),
            updated.splitlines(keepends=True),
            fromfile="a/Services/NativeStreamHost.cs",
            tofile="b/Services/NativeStreamHost.cs",
            n=2,
        )
        print("".join(diff))
        print(f"预览完成：预计应用 {applied} 项，已存在 {already} 项。去掉 --dry-run 即可写入。")
        return 0

    write_text_preserve_format(target, updated, has_bom, eol)
    print(f"成功写入：新应用 {applied} 项，跳过已存在 {already} 项。")
    return 0


def main() -> int:
    parser = argparse.ArgumentParser(
        description="安全为 Services/NativeStreamHost.cs 应用 2K/4K 120fps 性能优化补丁"
    )
    parser.add_argument(
        "--root",
        type=Path,
        default=Path(__file__).resolve().parent.parent,
        help="NovaLink 仓库根目录（默认自动定位脚本上级目录）",
    )
    parser.add_argument("--dry-run", action="store_true", help="仅预览 unified diff，不写入文件")
    parser.add_argument("--check", action="store_true", help="仅校验匹配状态，不写入文件")
    parser.add_argument(
        "--bump-version",
        type=str,
        default=None,
        metavar="X.Y.Z",
        help="可选：打完补丁后顺便调用 novalink_release_helper.py 同步三端版本号（如 1.0.6）",
    )
    args = parser.parse_args()

    repo_root = args.root.resolve()
    target = repo_root / "Services" / "NativeStreamHost.cs"
    rc = apply_patches(target, dry_run=args.dry_run, check_only=args.check)
    if rc != 0:
        return rc

    if args.bump_version:
        helper = repo_root / "scripts" / "novalink_release_helper.py"
        if not helper.exists():
            print(f"[警告] 未找到版本号同步脚本: {helper}", file=sys.stderr)
            return 1
        cmd = [sys.executable, str(helper), "--root", str(repo_root), "--bump-version", args.bump_version]
        if args.dry_run or args.check:
            cmd.append("--dry-run")
        print()
        res = subprocess.run(cmd)
        return res.returncode

    return 0


if __name__ == "__main__":
    sys.exit(main())
