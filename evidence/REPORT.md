# GFBS 接管 CC_RC 的 OBJ 模型渲染 — 实施报告

日期：2026-12-03
工程：`F:\ccrc-work\CC_RC_work`（`HaiOu-Redstone/CC_RC` @ `a9491dc`，main）
前置：GFBS: glTF `1.6.2`（`LytharaLab/GFBS-glTF` @ tag `v1.6.2`）
环境：Windows + Minecraft 1.20.1 + Forge 47.4.20 + Java 17

## 0. 关于仓库地址

用户给的 `https://github.com/HaiOuRedstone/CC_RC` 返回 404。经 GitHub API 核对，
实际仓库是 **`HaiOu-Redstone/CC_RC`**（带连字符），main 分支 HEAD `a9491dc`。
本报告全部工作基于后者，且是**全新克隆**，不沿用 `F:\ccrc-work\CC_RC`（旧脏工作区）。

## 1. 做了什么

| 层 | 改动 |
|---|---|
| 资源 | 补齐 GFBS OBJ 导入器所需的 22 个 MTL、21 张同目录 PNG；16 个 OBJ 补 `mtllib` 行 |
| 加载 | 新增 `client/GfbsModels.java`：异步加载 + 资产/实例双层缓存 + 渲染选项 |
| 渲染 | 新增 `client/GfbsComponents.java`：姿态、剔除、LOD、颜色策略、节点动画 |
| 变体 | 新增 `client/CompModelVariants.java`：与 `ConsoleBusBER#meshFor` 逐条一致的模型变体解析 |
| 接入 | `ConsoleBusBER#renderComponents` 加 4 行钩子（失败自动回落内置路径） |
| 生命周期 | `CcRc` 注册资源重载监听 + 客户端世界卸载释放 |
| 构建 | `build.gradle` 加 `compileOnly files('前置/gfbs_gltf-1.6.2.jar')` |
| 工具 | `tools/gen_gfbs_obj_resources.py`（幂等生成）、`tools/verify_gfbs_resources.py`（离线验证） |

## 2. 关键设计决策与理由

### 2.1 为什么用 `files()` 而不是 `fg.deobf()`

`fg.deobf("blank:gfbs_gltf:1.6.2")` 会让 ForgeGradle 重新解析
`net.minecraft:client:1.20.1` 的 extra 产物；该产物**不在本机离线缓存**里，
而本工程必须 `--offline` 构建（`gradle.properties` 里关掉了证书检查并注明依赖已缓存）。
实测加上该行后整个工程无法完成配置（`Could not resolve net.minecraft:client:1.20.1`）。

GFBS 发布 jar 里只有 MC 的**方法名**是 SRG，类名与 official 映射一致；
CC_RC 只调用 GFBS 自己的公开方法（`load` / `render` / `close` / `colorMultiplier` …）
以及 MC 的类类型，所以直接挂 classpath 即可编译通过（`BUILD SUCCESSFUL` 已验证）。

### 2.2 为什么 GFBS 类型全部藏在内部类

`GfbsModels` 与 `GfbsComponents` 的外层类**零 GFBS 引用**（javap 验证：
`GfbsModels` 0 处、`GfbsComponents` 0 处，`GfbsModels$Api` 29 处）。
这样未安装 GFBS 时不会触发 `org.lytharalab.*` 的类解析，
`NoClassDefFoundError` 在类加载阶段就无从发生。

### 2.3 为什么资产与实例分开缓存

GFBS 的几何按资产共享，动画状态（节点矩阵、颜色乘子）挂在实例上。
「资产 key = 类型 + 变体」「实例 key = 组件 id + 变体」。
按类型共享实例会导致同屏所有仪表被最后一个组件的状态覆盖（指针全指同一个值）。

### 2.4 两阶段绘制（先备好再提交）

`render()` 先做一轮「准备」（实例 + 包围盒），任一失败立即返回 `false` 回退内置路径；
全部就绪后才进入提交阶段。这样不会出现「已经画了一半再回退」导致同一批组件被两套
管线各画一遍（表现为组件闪烁 / 半透明 / 深度打架）。

## 3. 与内置路径的一致性

逐项对齐（常量与公式均照抄 `ConsoleBusBER`，改一处必须同步另一处）：

- 锚点：`ConsoleFrame.toWorld/toLocal(comp.u, comp.v, 0.002)`
- 对齐：`minX` 贴表面、`centerY/centerZ` 对齐锚点；
  位移 = `anchor - N·minX·s - V·centerY·s + U·centerZ·s`
- 旋转基：`col0 = N`、`col1 = V`、`col2 = -U`（用 `+U` 会水平镜像）
- 背面剔除：`n·(cam - anchor) <= 0` 跳过
- 距离 LOD：96 格 / 小件 32 格，`isSmallComp` 名单一致
- 缩放：`comp.effectiveScale()`，位移里已含 `s`，`poseStack.scale` 不再重复
- 变体：`BUTTON_S` / `SWITCH_K` / `ALARM` / `T_LEVER` / `T_SWITCH` / `LAMP_D` /
  `SYNCHROSCOPE` / 三态 / `_close` 全部逐条复刻

## 4. 节点命名：这是接管能否生效的核心

GFBS 的 `ObjAssetImporter.GroupKey.displayName()` 返回 **`组名/材质名`**（材质为 `default` 时只有组名）。
所以 `o Needle` + `usemtl Console` 的节点名是 `Needle/Console`，不是 `Needle`。
**按纯组名匹配会一个都匹配不上**（旧工作区的 `GfbsComponents` 就栽在这里：
动画完全没生效）。本实现拆成 group / material 两段分别判定：
- 动画按 `group`（`Needle` / `Button` / `Rotate` / `Pen`）
- 染色按 `material == "tint"`

41 个 OBJ 的实际节点名已由 `tools/verify_gfbs_resources.py` 全量打印，可直接核对。

## 5. 旋转矩阵（已数值验证）

GFBS 的 `localMatrix(float[16])` 是**列主序**。内置路径的逐顶点写法：

```
dz = pz - pivotZ; dy = py - pivotY;
py = pivotY + dz*sin + dy*cos;
pz = pivotZ + dz*cos - dy*sin;
```

展开成列主序 4×4：

```
m5 = cos,  m6 = -sin
m9 = sin,  m10 = cos
m13 = pivotY*(1-cos) - pivotZ*sin
m14 = pivotZ*(1-cos) + pivotY*sin
```

用 4 组角度 × 4 组采样点与内置公式逐一比对，误差 ≤ 2.2e-16，枢轴点不动。
注意 `m6/m9` 的符号与 JOML `rotationX` 相反 —— 这是内置公式的约定，不是笔误。

## 6. 资源修补的真实数据

基线（未修补）：`ok=16 failed=25`，且 16 个「OK」全是 `textured=0`（无贴图 = 全白）。

修补后：`ok=41 failed=0`，每个模型的 `textured` ≥ 1。
（`evidence/verify_resources.log`）

失败三类及根因：
1. 17 个 OBJ 的 `mtllib` 目标 MTL 从未发布
2. 8 个 OBJ 的 MTL 存在但 `map_Kd` 指 `../textures/`（GFBS 只接受同目录纯文件名）
3. 16 个 OBJ 完全没有 `mtllib` 行

## 7. 已知差异（已在 SPEC F-005 显式接受）

| 差异 | 原因 | 影响面 |
|---|---|---|
| 颜色整体相乘 vs 逐像素重着色 | GFBS 无逐像素重着色 API | GAUGE / INDICATOR / KEYPAD / GAUGE_F / SYNCHROSCOPE 外壳会偏暗 |
| 玻璃罩按材质 alpha 走 BLEND | MTL `d 0.65` | 与内置的 `entityTranslucentCull` 不完全等价，需目视确认 |
| 无 `ConsoleCompTextures` 的「指针像素挪用」 | 依赖动态生成贴图 | 指针在 tint 之外的模型中保持原色（与内置一致） |

## 8. 未完成的验收

**本报告不含运行时视觉证据。** 以下项目需要客户端实机验证，由用户执行：

- F-002 资产加载无 WARN
- F-003 落点 / 朝向 / 缩放截图对比
- F-004 指针角度随值变化
- F-005 染色可见
- F-006 玻璃罩透明
- F-007 移除 GFBS 后回退正常

`cards/` 里的卡片是验收模板，`status` 仍为 `pending`。
按团队规则：**没有 run_id、截图、卡片输出或日志证据，不得声称功能可用**。
