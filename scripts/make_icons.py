#!/usr/bin/env python3
"""由图标母版生成 Android 全套图标资源。

用法（在仓库根目录执行）：

    python scripts/make_icons.py

输入：app/assets/icon/yuki_vault_icon_master.png（正方形母版，主体居中）
输出：app/android/app/src/main/res/ 下的
      - mipmap-*/ic_launcher.png            旧版方形图标
      - mipmap-*/ic_launcher_background.png 自适应图标背景层
      - mipmap-*/ic_launcher_foreground.png 自适应图标前景层
      - mipmap-anydpi-v26/ic_launcher.xml   自适应图标声明

自适应图标画布为 108dp，桌面只显示中间 72dp，并且可能被裁成圆形，
因此主体必须落在以画布中心为圆心、直径 66dp 的安全区内。
脚本按主体包围盒自动计算留白，背景向外延展补齐，不拉伸主体。
"""

from __future__ import annotations

import math
import sys
from pathlib import Path

from PIL import Image, ImageFilter

ROOT = Path(__file__).resolve().parent.parent
MASTER = ROOT / "app/assets/icon/yuki_vault_icon_master.png"
RES = ROOT / "app/android/app/src/main/res"

# 主体包围盒，按 2048 母版坐标标注；实际使用时按母版边长等比换算
SUBJECT_BOX_2048 = (240, 450, 1800, 1750)

# 密度 -> (旧版图标边长, 自适应图层边长)，自适应图层 = 108dp
DENSITIES = {
    "mdpi": (48, 108),
    "hdpi": (72, 162),
    "xhdpi": (96, 216),
    "xxhdpi": (144, 324),
    "xxxhdpi": (192, 432),
}

SAFE_RATIO = 66 / 108  # 安全区直径占画布比例
LEGACY_FILL = 0.84  # 旧版图标里主体宽度占比


def subject_box(master: Image.Image) -> tuple[int, int, int, int]:
    scale = master.width / 2048
    return tuple(int(round(v * scale)) for v in SUBJECT_BOX_2048)  # type: ignore[return-value]


def build_full_canvas(master: Image.Image, canvas: int, box: tuple[int, int, int, int]) -> Image.Image:
    """把母版放到 canvas x canvas 画布中央，四周用边缘像素延展 + 模糊补齐。"""
    left, top, right, bottom = box
    ox = int(round(canvas / 2 - (left + right) / 2))
    oy = int(round(canvas / 2 - (top + bottom) / 2))
    w, h = master.size

    padded = Image.new("RGB", (canvas, canvas))
    padded.paste(master, (ox, oy))

    # 四条边：把母版边缘一条像素拉伸成补边
    if ox > 0:
        strip = master.crop((0, 0, 1, h)).resize((ox, h))
        padded.paste(strip, (0, oy))
    if canvas - w - ox > 0:
        strip = master.crop((w - 1, 0, w, h)).resize((canvas - w - ox, h))
        padded.paste(strip, (ox + w, oy))
    if oy > 0:
        strip = padded.crop((0, oy, canvas, oy + 1)).resize((canvas, oy))
        padded.paste(strip, (0, 0))
    if canvas - h - oy > 0:
        strip = padded.crop((0, oy + h - 1, canvas, oy + h)).resize((canvas, canvas - h - oy))
        padded.paste(strip, (0, oy + h))

    # 延展区单独模糊，避免出现重复的雪花等硬边图案；交界处渐变过渡
    blurred = padded.filter(ImageFilter.GaussianBlur(radius=max(8, canvas // 70)))
    mask = Image.new("L", (canvas, canvas), 255)
    mask.paste(Image.new("L", (w, h), 0), (ox, oy))
    mask = mask.filter(ImageFilter.GaussianBlur(radius=max(3, canvas // 280)))
    return Image.composite(blurred, padded, mask)


def main() -> int:
    if not MASTER.exists():
        print(f"缺少图标母版：{MASTER}")
        return 1

    master = Image.open(MASTER).convert("RGB")
    box = subject_box(master)
    left, top, right, bottom = box
    sub_w, sub_h = right - left, bottom - top

    # 主体外接矩形必须整体落在安全圆内（圆形遮罩最严格）
    half_diag = math.hypot(sub_w, sub_h) / 2
    canvas = int(math.ceil(half_diag / (SAFE_RATIO / 2) / 2)) * 2
    full = build_full_canvas(master, canvas, box)

    # 旧版图标：主体放大到接近满幅，仍在母版范围内裁剪
    legacy_side = int(round(sub_w / LEGACY_FILL))
    cx = int(round((left + right) / 2))
    cy = int(round((top + bottom) / 2))
    x0 = max(0, cx - legacy_side // 2)
    y0 = max(0, cy - legacy_side // 2)
    legacy = master.crop((x0, y0, x0 + legacy_side, y0 + legacy_side))

    for density, (legacy_px, layer_px) in DENSITIES.items():
        out_dir = RES / f"mipmap-{density}"
        out_dir.mkdir(parents=True, exist_ok=True)
        legacy.resize((legacy_px, legacy_px), Image.LANCZOS).save(
            out_dir / "ic_launcher.png", optimize=True
        )
        layer = full.resize((layer_px, layer_px), Image.LANCZOS)
        layer.save(out_dir / "ic_launcher_background.png", optimize=True)
        layer.save(out_dir / "ic_launcher_foreground.png", optimize=True)

    anydpi = RES / "mipmap-anydpi-v26"
    anydpi.mkdir(parents=True, exist_ok=True)
    (anydpi / "ic_launcher.xml").write_text(
        '<?xml version="1.0" encoding="utf-8"?>\n'
        '<adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android">\n'
        '    <background android:drawable="@mipmap/ic_launcher_background" />\n'
        '    <foreground android:drawable="@mipmap/ic_launcher_foreground" />\n'
        "</adaptive-icon>\n",
        encoding="utf-8",
    )

    print(f"母版 {master.size}，主体包围盒 {box}")
    print(f"自适应画布 {canvas}px，主体宽占 {sub_w / canvas:.1%}")
    print(f"旧版裁剪边长 {legacy_side}px")
    print("已写入", RES)
    return 0


if __name__ == "__main__":
    sys.exit(main())
