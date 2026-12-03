# SPEC — CC_RC 控制柜组件模型由 GFBS:glTF 接管

环境：Windows + Minecraft 1.20.1 + Forge 47.4.20 + Java 17 + GFBS:glTF 1.6.2
工程：`F:\ccrc-work\CC_RC_work`（HaiOu-Redstone/CC_RC @ a9491dc）
验收依据：本文件 + `cards/`。卡片是唯一可执行判据，`cards/` 里没有的条目不作为验收项。

## 背景与目标

CC_RC 的控制柜表面组件（仪表 / 指示灯 / 按键 / 开关 / 屏幕 …）目前由内置渲染器
`com.cc_rc.client.ConsoleCompModels` 自己解析 41 个 `assets/cc_rc/models/console_parts/*_surface.obj`
并逐顶点提交。目标是把这条渲染路径交给 GFBS: glTF 运行时：
模型解析、贴图绑定、批次提交、节点变换全部由 GFBS 承担，CC_RC 只负责
「选哪个模型 / 摆在哪 / 什么颜色 / 什么动画」。

保留内置路径作为回退：GFBS 缺失、资产未就绪、任何异常时不得崩服 / 崩端，
必须退回现有逐顶点渲染。

## 非目标

- 不改组件的数据模型、NBT、网络包、程序系统、交互逻辑。
- 不改 `ConsoleCompModels` 的解析结果（它仍是回退路径与包围盒来源）。
- 不要求像素级还原内置路径的重着色算法（见 F-005 的显式取舍）。
- 不引入 GLFW/OpenGL 直接调用；只用 GFBS 公开 API 与 Minecraft 渲染 API。
- 不打包 GFBS 进 CC_RC jar（`compileOnly` + 运行时 `ModList` 探测）。

## F-001 资源依赖补齐（MTL + 贴图可被 GFBS 解析）

GFBS 的 `ObjAssetImporter` 用 `mtllib` 找 MTL、用 MTL 的 `map_Kd` 找贴图，
路径相对 OBJ 所在目录，且**拒绝 `..` 与绝对路径**（`resolveSibling` 会抛
`GltfLoadException: Unsafe OBJ resource reference`）。

因此必须：

- `src/main/resources/assets/cc_rc/models/console_parts/` 下每个被 OBJ 引用的 `mtllib`
  都存在同名 `.mtl`。
- 每个 `.mtl` 的每个 `newmtl` 断电的 `map_Kd` 指向**同目录**的真实 `.png` 文件
  （同名 PNG 复制/软链到该目录，不允许 `../`）。
- 同一 OBJ 内不同材质可指向不同 PNG（`prop` → `<model>.png`，
  `glass` → `<model>_glass.png`，`tint` → `<model>.png`）。
- 没有 `mtllib` 行的 OBJ（16 个）补上指向自己 MTL 的 `mtllib`。

判据：
- 对 41 个 OBJ 全量扫描：`mtllib` 目标全部存在；每个 `map_Kd` 目标全部存在且不含 `..`。
- 无 `usemtl` 却没有 `mtllib` 的 OBJ。

## F-002 GFBS 资产加载成功

- 每个组件类型的每个模型变体（`""` / `_1` / `_2` / `_3` / `_4` / `_5` / `_close`）
  都能通过 `ClientGltfApi.models().load(ResourceLocation)` 加载成功。
- 加载失败必须**记录一条 WARN 并回退内置路径**，不得抛到渲染线程。
- 资产与实例的缓存 key 必须区分「类型 + 变体」与「组件 id + 变体」——
  同类型多组件各自有独立动画状态（指针角度 / 按钮按下），
  按类型共享实例会导致「所有指针指同一个值」。

判据：
- 客户端日志里 41 个 `_surface.obj` 对应的 `ResourceLocation` 无
  `GltfLoadException` / `Unable to load model`。
- 场景卡 F-002 在同屏放置同类型两个仪表并写不同值，两者指针角度不同。

## F-003 位置 / 朝向 / 缩放与内置路径一致

组件模型原始坐标约定：`x` = 面板外法线，`y` = 向上，`z` = 横向，1.0 = 1 格。

- 表面锚点：`ConsoleFrame.toWorld(comp.u, comp.v, COMP_OUTSET)` /
  `toLocal(...)`（与内置路径同一个函数，不得另算一套）。
- 模型对齐：`minX` 贴到表面，`centerY/centerZ` 对齐锚点
  （`ConsoleCompModels.ObjMesh` 的 `minX/maxX/centerY/centerZ`）。
- 旋转：`+X → N`、`+Y → V`、`+Z → -U`，用
  `poseStack.pushPose(); translate; mulPose(quat); scale(s); render; popPose()`，
  与 GFBS 文档「Basic rendering」写法一致。
- 背面剔除：`dot(N, cam - anchor) <= 0` 时不画（与内置一致；这不是距离剔除）。

判据：
- 截图：同一控制柜分别用内置路径与接管路径渲染，组件落点肉眼一致（同一格、同一面）。
- 旋转开关 4 个面各放一个，四个方向都正立、不镜像、不内外翻转。

## F-004 节点动画由实例状态驱动

GFBS 侧通过 `GltfNodeState` 施加，节点名形如 `组名/材质名`（有材质时）或 `组名`：

| 组名 | 条件 | GFBS 施加方式 |
|---|---|---|
| `Needle` | 仪表类 | `localMatrix(绕模型 +X 轴旋转, 枢轴见下)` |
| `Button` | 按键按下 | `translation(-0.03, 0, 0)` |
| `Rotate` | 旋转按钮弹起 | `localMatrix(绕 +X 轴 π/2)` |
| `Pen` | 圆盘记录仪 | `translation(0, penOffset, 0)` |
| 其它 | — | 不设覆盖 |

枢轴常量必须与内置路径逐位一致（`GAUGE_PIVOT_Y=0.4375`、`GAUGE_PIVOT_Z=-0.125`、
`GAUGE_F`=0.5/0.5、`ARC`=0.4344/0.5、`SYNCHRO`=0.5/0.5、`BUTTON_X`=0.5/0.5）。
角度公式必须复用内置同一套（`gaugeAngle` / `gaugeFAngle` / `arcAngle` / `synchroAngle`）。

判据：
- 场景卡：写仪表变量 10 与 90，两次截图指针角度明显不同，且与内置路径同值同角。
- 三个模型共享同一实例的场景（同类型相邻两组件）必须各自独立。

## F-005 染色（tint）

`usemtl tint` 面表示「可染色面」。GFBS 侧用 `GltfNodeState.colorMultiplier(r,g,b)`
施加（节点名以 `/tint` 结尾）。

**显式取舍**：内置路径是逐像素重算贴图（只染亮部 / 带彩度像素，保留深色外壳与刻度），
GFBS 路径是整体颜色相乘。两者在「深色区域被压暗」上有可见差异，
本 SPEC 接受该差异，但要求：

- 设置颜色后 `tint` 节点颜色确实变化（截图可见色相跟随所选颜色）。
- 未设颜色（`NO_COLOR`）时 `tint` 节点 `colorMultiplier(1,1,1)`，外观与原贴图一致。
- 颜色只作用于 `tint` 节点，`prop` / `glass` 节点不得被染色。
- `INDICATOR` 灭灯（`state==0` 且有颜色）用 `dim(color, 0.38)`，与内置一致。

判据：
- 场景卡：同一仪表，颜色 `0xFF0000` 与 `NO_COLOR` 两次截图，tint 区域色相不同，
  外壳/刻度区域一致。

## F-006 玻璃罩半透明

安全按钮 `button_s_*_surface.obj` 含 `usemtl glass` 面，内置路径用另一个
`RenderType` + `<model>_glass.png` 单独一遍绘制。

GFBS 侧：用 `GltfRenderOptions.nodeRenderType("Cover/glass", RenderType.translucent())`
或等价的 `renderTypeFactory`，把玻璃面导到半透明批次。

判据：
- 场景卡：安全按钮开盖截图里能透过玻璃看到按钮本体，玻璃不自发光、不遮死后面组件。
- 玻璃批次不得把同实例其它节点也变成半透明。

## F-007 回退与稳定性

- GFBS 未安装（`ModList` 不含 `gfbs_gltf`）时：不触发 GFBS 类加载
  （用 `ModList.get().isLoaded(...)` 判断，不得静态 import 后直接调用），
  静默走内置路径。
- 资源重载（F3+T）后：实例与资产缓存必须失效重建，不得引用已释放的 GPU 数据。
- 世界退出：`close()` 所有实例，清空缓存。
- 任何 GFBS 调用抛异常：捕获 → 记 WARN 一次（同 key 不刷屏）→ 本帧回退内置路径。

判据：
- 场景卡/日志：把 `run/mods/gfbs_gltf-1.6.2.jar` 移走后启动，客户端正常进游戏、
  组件仍可见、无 `NoClassDefFoundError`。
- 日志里 F3+T 之后有重新加载记录且无 `IllegalStateException`。

## 完成定义

1. `mcdev_build` exit 0（`gradlew build --offline` BUILD SUCCESSFUL，无新增编译错误）。
2. F-001..F-007 卡片全部 live 通过（`mcdev_scenario card=... ` 返回 `ok=true`，warnings=[]）。
3. F-003 / F-004 / F-005 / F-006 各有一张客户端截图存到 `evidence/shots/`。
4. 接管路径与内置路径各跑一次同场景，截图对比记录在 `evidence/REPORT.md`。
5. 回退验证：移除 GFBS jar 后能正常进游戏（截图或日志证据）。
6. `evidence/REPORT.md` 含「卡片 × 检查项」矩阵与最终结论。
