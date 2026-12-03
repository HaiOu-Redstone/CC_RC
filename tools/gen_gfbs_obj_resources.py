#!/usr/bin/env python3
"""为 GFBS 的 OBJ 导入器补齐 CC_RC 组件模型的资源依赖（幂等，可重复执行）。

## 为什么需要这个脚本

CC_RC 内置的 OBJ 渲染器自己解析顶点，贴图由代码按 `ConsoleCompType.textureId()`
绑到 `textures/block/console_parts/<id>.png`，所以随包发布的 OBJ/MTL 只保证
「顶点 + UV + 组名 + usemtl」是对的：

- 17 个 OBJ 的 `mtllib` 指向从未发布的 MTL（例：`gauge_surface.obj -> rbmk_gauge_surface.mtl`）；
- 16 个 OBJ 连 `mtllib` 行都没有；
- 部分 MTL 的 `map_Kd` 指向的 PNG 只在 `textures/block/console_parts/`。

GFBS 的 `ObjAssetImporter` 是严格的：`mtllib` 找不到抛异常、`map_Kd` 找不到抛异常，
而 `resolveSibling()` 只接受**相对 OBJ 目录的纯文件名**（含 `/` 或 `..` 会被拒）。
不补这些依赖，GFBS 侧要么加载失败（模型消失），要么无贴图（模型全白）。

## 本脚本做的事

1. 对每个 `*_surface.obj`：补上指向自身 MTL 的 `mtllib` 行（已有则不动）。
2. 生成/覆盖 OBJ 引用的每个 MTL：为 OBJ 里实际出现的每个 `usemtl` 材质写一个 `newmtl`，
   `map_Kd` 指向**同目录**的 PNG：
   - `tint`  → `gfbs_tint.png`（复制 `white.png`：1×1 纯白不透明，
               让 `GltfNodeState.colorMultiplier` 直接得到所选颜色）
   - `glass` → `<model>_glass.png`（复制 `button_s_glass.png`，MTL 里写 `d 0.65` 走 BLEND）
   - 其它   → `<textureId>.png`（复制 `textures/block/console_parts/` 下的原图）
3. 把上述 PNG 复制到 MTL 同目录（不改动 `textures/block/console_parts/` 的原件，
   内置路径仍在用）。
4. 自检：所有 `mtllib` / `map_Kd` 目标存在且是纯文件名；不满足则退出码 1。

## 用法

    python tools/gen_gfbs_obj_resources.py
    python tools/verify_gfbs_resources.py     # 用 GFBS 自己的导入器跑一遍

## 约定：OBJ → modelId → textureId

`modelId` 是 `ConsoleCompType.modelId`（OBJ 文件名去掉变体后缀与 `_surface`）；
`textureId` 默认等于 `modelId`，例外只有 `LAMP_D` / `RGB_COLOR` 共用 `t_switch`。
下面的 MODEL_TEXTURE 必须与 `ConsoleCompType.textureId()` 保持同步。
"""
from __future__ import annotations

import os
import re
import shutil
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
MODELS = os.path.join(ROOT, "src", "main", "resources", "assets", "cc_rc", "models", "console_parts")
TEXDIR = os.path.join(ROOT, "src", "main", "resources", "assets", "cc_rc", "textures", "block", "console_parts")

# modelId -> textureId（与 ConsoleCompType.textureId() 同步；LAMP_D / RGB_COLOR 用 t_switch）
MODEL_TEXTURE = {
    "gauge": "gauge",
    "numitron": "numitron",
    "indicator": "indicator",
    "keypad": "keypad",
    "terminal": "terminal",
    "knob_switch": "knob_switch",
    "lever_switch": "lever_switch",
    "gauge_v": "gauge_v",
    "gauge_arc": "gauge_arc",
    "rgb_color": "t_switch",
    "lever_f": "lever_f",
    "button_x": "button_x",
    "t_switch": "t_switch",
    "t_lever": "t_lever",
    "lamp_d": "t_switch",
    "gauge_f": "gauge_f",
    "synchroscope": "synchroscope",
    "button_s": "button_s",
    "switch_k": "switch_k",
    "plotter_l": "plotter_l",
    "alarm": "alarm",
    "numpad": "numpad",
}

# 模型名 -> 若 OBJ 缺少 mtllib 时补的 MTL 名（与历史文件保持一致，避免制造同名副本）
MTL_NAME_OVERRIDE = {
    "gauge": "rbmk_gauge_surface.mtl",
    "indicator": "rbmk_indicator_surface.mtl",
    "keypad": "rbmk_key_pad_surface.mtl",
    "numitron": "rbmk_numitron_surface.mtl",
    "terminal": "rbmk_terminal_surface.mtl",
}

GLASS_ALPHA = 0.65

MTL_HEADER = (
    "# 由 tools/gen_gfbs_obj_resources.py 生成，供 GFBS:glTF 的 OBJ 导入器使用。\n"
    "# CC_RC 内置渲染器按代码绑定贴图，随包 OBJ 原本没有可用的 MTL；\n"
    "# GFBS 需要 map_Kd 才能拿到贴图，map_Kd 只能是相对 OBJ 目录的纯文件名。\n"
)


def strip_variant(file_name: str | None = None, stem: str | None = None) -> str | None:
    """alarm_1_surface.obj -> alarm；button_s_2_surface.obj -> button_s；
    knob_switch_close_surface.obj -> knob_switch（_close 是「关」状态的模型变体，
    与基础模型共用同一套贴图 / MTL 命名）。

    先去掉 .obj 扩展名，再去掉 _surface，最后去掉数值变体与 _close 后缀。
    """
    text = file_name if file_name is not None else stem
    if text is None:
        return None
    text = re.sub(r"\.obj$", "", text, flags=re.IGNORECASE)
    text = re.sub(r"_surface$", "", text)
    text = re.sub(r"_\d+$", "", text)
    text = re.sub(r"_close$", "", text)
    return text or None


def scan_obj(path: str) -> dict:
    """返回 {mtllibs, materials_in_order}（materials 按 usemtl 首次出现排序）。"""
    mtllibs, materials = [], []
    with open(path, encoding="utf-8", errors="ignore") as handle:
        for line in handle:
            parts = line.split()
            if not parts:
                continue
            if parts[0] == "mtllib" and len(parts) > 1:
                mtllibs.append(parts[1])
            elif parts[0] == "usemtl" and len(parts) > 1 and parts[1] not in materials:
                materials.append(parts[1])
    return {"mtllibs": mtllibs, "materials": materials}


def ensure_mtllib(path: str, mtl_name: str) -> bool:
    """OBJ 没有 mtllib 时，在第一个 o/g/v 之前插入一行。返回是否改动。"""
    with open(path, encoding="utf-8", errors="ignore") as handle:
        lines = handle.readlines()
    if any(line.split()[:1] == ["mtllib"] for line in lines):
        return False
    insert_at = 0
    for index, line in enumerate(lines):
        key = line.split()[:1]
        if key and key[0] in ("o", "g", "v"):
            insert_at = index
            break
    lines.insert(insert_at, f"mtllib {mtl_name}\n")
    with open(path, "w", encoding="utf-8", newline="\n") as handle:
        handle.writelines(lines)
    return True


def write_mtl(path: str, materials: list[str], model: str) -> None:
    """生成 OBJ 引用的 MTL。

    map_Kd 规则必须与内置渲染器的贴图语义一致（ConsoleBusBER 第 880-886 行）：

    - ``prop`` / ``Console`` / ``material_0`` / ``tint`` → 原贴图。
      内置路径只在「设置了颜色」时才把 tint 面的 UV 换到纯白采样块
      （``useTintUv = tinted && mesh.tintU >= 0``）；未染色时 tint 面用原 UV
      采样原贴图。GFBS 没有「按帧换 UV」的能力，所以 tint 统一用原贴图 +
      节点 colorMultiplier：未染色（乘子 1,1,1）显示原贴图，染色时被乘上所选色。
      之前把 tint 指到 1×1 纯白是错的 —— 未染色时整块变白，表现为「底座贴图没了」。
    - ``glass`` → ``<model>_glass.png``，``d 0.65`` 走 BLEND（内置用它做半透明批次）。
    """
    texture = MODEL_TEXTURE.get(model)
    if texture is None:
        raise SystemExit(f"[FAIL] {model} 没有登记 textureId，请先补 MODEL_TEXTURE")
    blocks = [MTL_HEADER]
    for material in materials:
        if material == "glass":
            map_kd, alpha = f"{model}_glass.png", GLASS_ALPHA
        else:
            # prop / Console / material_0 / tint 全部指向原贴图
            map_kd, alpha = f"{texture}.png", 1.0
        blocks.append(
            f"newmtl {material}\n"
            f"Ka 1.000000 1.000000 1.000000\n"
            f"Kd 1.000000 1.000000 1.000000\n"
            f"Ks 0.000000 0.000000 0.000000\n"
            f"d {alpha:.2f}\n"
            f"illum 0\n"
            f"map_Kd {map_kd}\n"
        )
    with open(path, "w", encoding="utf-8", newline="\n") as handle:
        handle.write("\n".join(blocks))


def copy_png(name: str, source: str) -> bool:
    target = os.path.join(MODELS, name)
    if os.path.isfile(target) and os.path.getsize(target) == os.path.getsize(source):
        return False
    shutil.copyfile(source, target)
    return True


def main() -> int:
    if not os.path.isdir(MODELS):
        print(f"[FAIL] 模型目录不存在：{MODELS}")
        return 1

    objs = sorted(f for f in os.listdir(MODELS) if f.endswith(".obj"))
    if not objs:
        print(f"[FAIL] {MODELS} 下没有 OBJ")
        return 1

    glass = os.path.join(TEXDIR, "button_s_glass.png")
    for path in (glass,):
        if not os.path.isfile(path):
            print(f"[FAIL] 缺少源贴图：{path}")
            return 1

    added_mtllib = 0
    written_mtl: set[str] = set()
    copied_png: set[str] = set()

    for name in objs:
        obj_path = os.path.join(MODELS, name)
        model = strip_variant(name)
        if model is None or model not in MODEL_TEXTURE:
            print(f"[WARN] 无法识别模型名：{name}（跳过）")
            continue
        info = scan_obj(obj_path)
        materials = info["materials"] or ["material_0"]

        # 1) 补 mtllib
        if not info["mtllibs"]:
            mtl_name = MTL_NAME_OVERRIDE.get(model, f"{model}.mtl")
            if ensure_mtllib(obj_path, mtl_name):
                added_mtllib += 1
            info["mtllibs"] = [mtl_name]

        # 2) 写 MTL（每个 OBJ 引用的每个 MTL 都写；同名 MTL 合并材质集）
        merged: dict[str, set[str]] = {}
        for mtl in info["mtllibs"]:
            merged.setdefault(mtl, set()).update(materials)
        for mtl, mats in merged.items():
            write_mtl(os.path.join(MODELS, mtl), sorted(mats), model)
            written_mtl.add(mtl)

        # 3) 复制本模型需要的 PNG
        texture = MODEL_TEXTURE[model]
        if copy_png(f"{texture}.png", os.path.join(TEXDIR, f"{texture}.png")):
            copied_png.add(f"{texture}.png")
        if "glass" in materials and copy_png(f"{model}_glass.png", glass):
            copied_png.add(f"{model}_glass.png")

    # 4) 自检
    problems = []
    for name in objs:
        obj_path = os.path.join(MODELS, name)
        info = scan_obj(obj_path)
        if not info["mtllibs"]:
            problems.append(f"{name}: 仍然没有 mtllib")
            continue
        for mtl in info["mtllibs"]:
            mtl_path = os.path.join(MODELS, mtl)
            if not os.path.isfile(mtl_path):
                problems.append(f"{name}: mtllib 目标不存在 {mtl}")
                continue
            with open(mtl_path, encoding="utf-8", errors="ignore") as handle:
                for line in handle:
                    parts = line.split()
                    if parts[:1] == ["map_Kd"] and len(parts) > 1:
                        target = parts[1]
                        if "/" in target or "\\" in target or target == "..":
                            problems.append(f"{mtl}: map_Kd 不是纯文件名 -> {target}")
                        elif not os.path.isfile(os.path.join(MODELS, target)):
                            problems.append(f"{mtl}: map_Kd 目标不存在 -> {target}")

    print(f"OBJ {len(objs)} 个；补 mtllib {added_mtllib} 个；写 MTL {len(written_mtl)} 个；"
          f"新复制 PNG {len(copied_png)} 个")
    if problems:
        print("自检失败：")
        for problem in problems:
            print("  " + problem)
        return 1
    print("[OK] 所有 mtllib / map_Kd 目标自洽（纯文件名 + 文件存在）")
    return 0


if __name__ == "__main__":
    sys.exit(main())
