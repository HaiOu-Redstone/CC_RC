# 测试脚手架说明（Lead 维护）

本目录是验收脚手架，不是模组源码的一部分。所有判据以 `../SPEC.md` + `../cards/` 为准。

## 离线资源验证器（不需要启动游戏）

GFBS 的 OBJ 导入器很严格：`mtllib` 找不到、`map_Kd` 找不到都会直接抛异常，
在游戏里只表现为「组件模型全部消失」，只能翻客户端日志。为了在启动前就发现问题，
这里直接调用 GFBS 的 `ObjAssetImporter` 跑一遍全部 41 个组件模型。

```
python tools/verify_gfbs_resources.py
```

- 退出码 0 = 全部可解析；1 = 有失败（会打印 GFBS 的真实报错）。
- `gfbs_obj_probe/src/net/minecraft/resources/ResourceLocation.java` 是最小桩，
  只为让导入器能在没有 Minecraft 运行时的环境里跑起来（GFBS 字节码里用的是
  SRG 名 `m_135815_` = `getPath()`、`m_135827_` = `getNamespace()`）。
- 判定「贴图接上了」的字段是 OK 行里的 `textured=N`（有 `map_Kd` 的材质数）。
  `textured=0` 表示该模型会被渲染成全白。

## 基线（未修补资源时）

`ok=16 failed=25`。失败三类，详见 `../evidence/`：
1. 17 个 OBJ 的 `mtllib` 目标 MTL 文件不存在。
2. 8 个 OBJ 的 MTL 存在但 `map_Kd` 指向的 PNG 不在 `models/console_parts/`。
3. 16 个 OBJ 完全没有 `mtllib` 行 → 能解析但 `textured=0`（全白）。
