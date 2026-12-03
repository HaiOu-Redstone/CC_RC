#!/usr/bin/env python3
"""用 GFBS 自己的 OBJ 导入器离线验证 CC_RC 的组件模型资源是否自洽。

为什么要这个脚本：GFBS 的 OBJ 导入器是**严格**的 —— `mtllib` 找不到就抛异常，
`map_Kd` 找不到就抛异常，`resolveSibling` 还会拒绝 `..` 与绝对路径。
这些问题在游戏里表现为「组件模型全部消失」，只能靠翻客户端日志才能看出来。
把 GFBS 的 `ObjAssetImporter` 直接拉出来跑一遍，可以在启动 Minecraft 之前就定位。

做法：
  1. `tools/gfbs_obj_probe/src/net/minecraft/resources/ResourceLocation.java`
     是一个最小的 ResourceLocation 桩（只保留 GFBS 字节码里用到的方法）。
  2. `tools/gfbs_obj_probe/src/GfbsObjProbe.java` 用反射之外的正常方式调用导入器。
  3. 本脚本负责编译探针、跑完 41 个 OBJ、把结果按 OK / FAIL 汇总。

退出码：0 = 全部可解析；1 = 有失败（并把失败原因打出来）。

用法：
    python tools/verify_gfbs_resources.py
"""
import os
import subprocess
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
PROBE = os.path.join(ROOT, "tools", "gfbs_obj_probe")
SRC = os.path.join(PROBE, "src")
OUT = os.path.join(PROBE, "out")
MODELS = os.path.join(ROOT, "src", "main", "resources", "assets", "cc_rc", "models", "console_parts")
GFBS_JAR = os.path.join(ROOT, "前置", "gfbs_gltf-1.6.2.jar")

JAVA_HOME = os.environ.get("JAVA_HOME", r"F:\mcdev\jdk17\jdk-17.0.20.1+1")
JAVAC = os.path.join(JAVA_HOME, "bin", "javac")
JAVA = os.path.join(JAVA_HOME, "bin", "java")


def run(cmd, **kwargs):
    print("+", " ".join(cmd))
    return subprocess.run(cmd, check=False, **kwargs)


def main():
    for path, label in ((SRC, "探针源码"), (MODELS, "模型目录"), (GFBS_JAR, "GFBS jar")):
        if not os.path.exists(path):
            print(f"[FAIL] 缺少{label}：{path}")
            return 1
    os.makedirs(OUT, exist_ok=True)

    sources = [
        os.path.join(SRC, "net", "minecraft", "resources", "ResourceLocation.java"),
        os.path.join(SRC, "GfbsObjProbe.java"),
    ]
    compiled = run([JAVAC, "-encoding", "UTF-8", "-d", OUT, "-cp", GFBS_JAR] + sources)
    if compiled.returncode != 0:
        print("[FAIL] 探针编译失败")
        return 1

    probe = run([
        JAVA,
        f"-Dgfbs.jar={GFBS_JAR}",
        "-cp", os.pathsep.join([OUT, GFBS_JAR]),
        "GfbsObjProbe",
        MODELS,
    ], capture_output=True, text=True, encoding="utf-8", errors="replace")
    text = (probe.stdout or "") + (probe.stderr or "")
    print(text)

    ok = fail = 0
    for line in text.splitlines():
        if line.startswith("OK "):
            ok += 1
        elif line.startswith("FAIL "):
            fail += 1

    print("=" * 70)
    print(f"可解析 {ok} / 失败 {fail}")
    if fail:
        print("失败条目（GFBS 侧的真实报错）：")
        for line in text.splitlines():
            if line.startswith("FAIL ") or line.strip().startswith("caused by:"):
                print("  " + line.strip())
        return 1
    print("[OK] 全部 OBJ 均可被 GFBS 导入器解析（mtllib / map_Kd / 组名全部自洽）")
    return 0


if __name__ == "__main__":
    sys.exit(main())
