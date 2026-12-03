package com.cc_rc.client;

import com.cc_rc.block.console.ConsoleCompType;
import com.mojang.blaze3d.vertex.PoseStack;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.resources.ResourceLocation;
import net.minecraftforge.fml.ModList;

/**
 * GFBS: glTF 模型加载与实例管理。
 *
 * <h2>为什么全部 GFBS 类型都藏在内部类 {@link Api} 里</h2>
 * 本模组在 GFBS 缺失时必须能正常运行。如果 {@code GfbsModels} 自己的常量池里出现
 * {@code org.lytharalab.gfbs.*}，那么类加载 / 字节码校验阶段就可能触发对这些类的解析，
 * 在没装 GFBS 的客户端上直接 {@code NoClassDefFoundError}。
 * 因此：<b>本类（含 {@link GfbsComponents}）不出现任何 GFBS 类型</b>，
 * 实例一律用 {@code Object} 句柄持有；所有 GFBS 调用都在 {@link Api} 内，
 * 且只在 {@link #available()} 返回 true 之后才会被首次访问（内部类的初始化是惰性的）。
 *
 * <h2>为什么资产与实例要分开缓存</h2>
 * GFBS 的几何按资产共享（vertex/index 缓冲只有一份），而动画状态（节点矩阵、
 * 颜色乘子）挂在实例上。所以「资产 key = 类型 + 变体」「实例 key = 组件 id + 变体」：
 * 同类型的多个仪表各自有独立指针角度，又不会重复上传顶点。
 * 若按类型共享实例，同屏所有仪表会被最后一个组件的状态覆盖（指针全指同一个值）。
 */
public final class GfbsModels {

    private GfbsModels() {
    }

    private static final String MOD_ID = "gfbs_gltf";

    /** 资源是否可用（只查 ModList，不触发 GFBS 类加载）。 */
    public static boolean available() {
        try {
            return ModList.get() != null && ModList.get().isLoaded(MOD_ID);
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * 资产：类型 + 变体 → GltfAsset 句柄。
     *
     * <b>必须用并发容器</b>：加载走的 GFBS 后台执行器，{@code put} 发生在后台线程；
     * 而 {@code containsKey} / {@code get} 在渲染线程每帧调用。普通 HashMap 在这种
     * 「一边写一边读」下会出现结构性损坏（读到 null 指针、扩容期间丢条目，
     * 极端情况退化成链表死循环）—— 这是 Java HashMap 的已知行为，不是理论风险。
     */
    private static final Map<String, Object> ASSETS = new java.util.concurrent.ConcurrentHashMap<>();
    /** 进行中的加载（只在渲染线程读写，但保持一致使用并发容器）。 */
    private static final Map<String, CompletableFuture<?>> PENDING =
            new java.util.concurrent.ConcurrentHashMap<>();
    /**
     * 组件实例：所属总线方块实体 → (组件 id + 变体 → GltfInstance 句柄)。
     *
     * <b>必须按方块实体分表</b>：组件 id 在每个控制柜里各自从 1 编号，
     * 同一面墙上多个控制柜会有大量同 id 组件。GFBS 的实例上挂着节点矩阵与颜色乘子，
     * 共用实例会让不同控制柜的同 id 组件互相覆盖状态。
     *
     * 用 {@link java.util.WeakHashMap}：方块实体被卸载 / 区块卸载后条目可被回收，
     * 不必等世界退出才释放（旧的扁平 Map 用 compId 做 key，卸载后条目会一直留着）。
     * 只在渲染线程访问，因此不需要 ConcurrentHashMap。
     */
    private static final Map<Object, Map<String, Object>> INSTANCES =
            java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>());
    /** 已把「不剔除 / 不投阴影」等选项写进实例的集合（每实例只写一次）。 */
    private static final Set<Object> OPTIONED =
            java.util.Collections.newSetFromMap(new java.util.concurrent.ConcurrentHashMap<>());
    /** 已 WARN 过的 key，避免每帧刷屏。 */
    private static final Set<String> WARNED =
            java.util.Collections.newSetFromMap(new java.util.concurrent.ConcurrentHashMap<>());
    /**
     * 渲染时抛过异常的实例：拉黑后不再渲染，避免每帧重复提交半帧坏几何。
     * 用 IdentityHashMap，且只在渲染线程访问。
     */
    private static final Set<Object> BLACKLIST =
            java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());

    /**
     * 每个实例上一次写入 GFBS 的节点覆盖值，用于「值没变就不调 setter」。
     *
     * key = 实例句柄，value = (节点序号 → {r,g,b} / 矩阵 / 平移)。
     * 用 IdentityHashMap：实例是同一个对象引用，不需要 equals 语义，且避免 hashCode 开销。
     */
    private static final Map<Object, Map<Integer, float[]>> COLOR_STATE =
            new java.util.IdentityHashMap<>();
    private static final Map<Object, Map<Integer, float[]>> MATRIX_STATE =
            new java.util.IdentityHashMap<>();
    private static final Map<Object, Map<Integer, float[]>> TRANSLATION_STATE =
            new java.util.IdentityHashMap<>();

    /** 节点策略：由 {@link GfbsComponents} 提供，按「组名 / 材质名」决定每个节点的覆盖值。 */
    public interface NodePolicy {
        /** 颜色乘子 {r,g,b}；返回 null 表示不改。 */
        float[] colorMultiplier(String group, String material);

        /** 局部矩阵（列主序 16 元）；返回 null 表示清除矩阵覆盖。 */
        float[] localMatrix(String group, String material);

        /** 平移覆盖 {x,y,z}；返回 null 表示清除平移覆盖。 */
        float[] translation(String group, String material);
    }

    public static String assetKey(ConsoleCompType type, String suffix) {
        return type.name() + suffix;
    }

    /**
     * 组件实例在「所属方块实体的实例表」里的 key。
     *
     * 只需要组件 id + 变体：<b>所属方块实体的身份由外层表承担</b>（见 {@link #INSTANCES}）。
     * 组件 id 在每个控制柜里各自从 1 编号，同一面墙上多个控制柜会有大量同 id 组件，
     * 所以这个 key 单独看并不全局唯一 —— 必须与 owner 分表配合使用。
     */
    public static String instanceKey(int compId, String suffix) {
        return compId + ":" + suffix;
    }

    /** 资产是否已加载完成。 */
    public static boolean assetReady(ConsoleCompType type, String suffix) {
        return available() && ASSETS.containsKey(assetKey(type, suffix));
    }

    /**
     * 触发一次异步加载（已加载或已在加载则跳过）。
     *
     * 失败时只 WARN 一次并保留「未就绪」状态：调用方会一直走内置回退路径，
     * 不会因为某个模型坏了就整块面板消失。
     */
    public static void requestAsset(ConsoleCompType type, String suffix) {
        if (!available()) {
            return;
        }
        String key = assetKey(type, suffix);
        if (ASSETS.containsKey(key)) {
            return;
        }
        try {
            ResourceLocation location = ResourceLocation.tryBuild("cc_rc",
                    "models/console_parts/" + type.modelId + suffix + "_surface.obj");
            if (location == null) {
                warnOnce(key, "模型资源路径非法：" + type.modelId + suffix);
                return;
            }
            // 用 putIfAbsent 占位做「只发一次」的原子检查：多个方块实体在同一帧
            // 首次渲染同一个模型时会同时进到这里，先检查后放入不是原子操作，
            // 会重复发起同一份加载（GFBS 内部虽有去重，但这里也应当只登记一次）。
            CompletableFuture<?>[] holder = new CompletableFuture<?>[1];
            PENDING.computeIfAbsent(key, ignored -> {
                holder[0] = Api.loadAsset(location,
                        asset -> ASSETS.put(key, asset),
                        error -> warnOnce(key, "GFBS 加载模型失败 " + location + "：" + error));
                return holder[0] == null ? CompletableFuture.completedFuture(null) : holder[0];
            });
        } catch (Throwable error) {
            warnOnce(key, "GFBS 加载模型异常 " + key + "：" + error);
        }
    }

    /**
     * 取（必要时创建）组件实例；资产未就绪返回 null。
     *
     * @param owner 组件所属的总线方块实体 —— 实例必须按它隔离，
     *              否则不同控制柜里 id 相同的组件会共用同一个实例（见 {@link #instanceKey}）
     */
    public static Object instanceFor(Object owner, ConsoleCompType type, String suffix, int compId) {
        if (!available() || owner == null) {
            return null;
        }
        String key = instanceKey(compId, suffix);
        // 外层 computeIfAbsent 原子（synchronizedMap）；内层 HashMap **只在渲染线程**读写
        // —— 渲染路径全部在 Render thread 上（BER.render），后台线程只碰 ASSETS。
        // 这个约定必须维持：若未来在非渲染线程调用 instanceFor，内层表必须换成并发容器。
        Map<String, Object> table = INSTANCES.computeIfAbsent(owner,
                ignored -> new java.util.HashMap<>());
        Object ready = table.get(key);
        if (ready != null) {
            return ready;
        }
        Object asset = ASSETS.get(assetKey(type, suffix));
        if (asset == null) {
            requestAsset(type, suffix);
            return null;
        }
        try {
            Object instance = Api.newInstance(asset);
            if (instance != null) {
                table.put(key, instance);
            }
            return instance;
        } catch (Throwable error) {
            warnOnce(owner.getClass().getSimpleName() + "#" + System.identityHashCode(owner)
                    + "/" + key, "GFBS 创建实例失败 " + type.name() + suffix + "：" + error);
            return null;
        }
    }

    /**
     * 渲染一个实例：先按策略把节点覆盖值写进实例，再走文档规定的 5 参 render。
     *
     * 文档推荐转发调用方自己的 MultiBufferSource（保留渲染器的批次归属），这里同样转发。
     *
     * <b>渲染异常会把实例拉黑</b>：GFBS 抛异常时可能已经往批次提交了部分顶点
     * （变换状态是错的），继续用同一个实例每帧都会重复提交半帧坏几何
     * —— 表现为「组件上叠着一团错乱的黑影」。拉黑后由调用方在下一次准备阶段
     * 通过 {@link #isBlacklisted} 感知并整帧回退内置路径，避免组件直接消失。
     */
    public static void render(Object instance, PoseStack poseStack, MultiBufferSource buffers,
                             int packedLight, int packedOverlay, NodePolicy policy) {
        if (instance == null || BLACKLIST.contains(instance)) {
            return;
        }
        try {
            applyOptions(instance);
            Api.applyPolicy(instance, policy);
            Api.render(instance, poseStack, buffers, packedLight, packedOverlay);
        } catch (Throwable error) {
            BLACKLIST.add(instance);
            warnOnce("instance@" + System.identityHashCode(instance),
                    "GFBS 渲染异常（该实例已拉黑，下一帧起整帧回退内置路径）：" + error);
        }
    }

    /** 该实例是否已被拉黑（渲染异常）。调用方在准备阶段据此回退内置路径。 */
    public static boolean isBlacklisted(Object instance) {
        return instance != null && BLACKLIST.contains(instance);
    }

    /**
     * 把「不做视锥/遮挡剔除、不投阴影、强制双面」写进实例（每实例只写一次）。
     *
     * 这几项是接管路径的必需项：默认的 CullMode.AUTO 会按材质推断背面剔除，
     * 而控制台组件是一堆薄壳，斜视角下会被整块判成背面剔掉（表现为「仪表全部消失」）。
     */
    private static void applyOptions(Object instance) {
        if (!OPTIONED.add(instance)) {
            return;
        }
        try {
            Api.applyRenderOptions(instance);
        } catch (Throwable ignored) {
            // 选项写失败不影响渲染（只是剔除行为退回默认）
        }
    }

    private static void warnOnce(String key, String message) {
        if (WARNED.add(key)) {
            com.mojang.logging.LogUtils.getLogger().warn("[CCRC-GFBS] {}", message);
        }
    }

    /** 已删除 instanceKeyOf 的线性扫描：渲染异常的日志 key 改用实例身份哈希，O(1)。 */

    /**
     * 释放全部实例与资产（<b>只允许在渲染线程或世界卸载时调用</b>）。
     *
     * 先把引用取出来再清空容器，避免「遍历中容器被后台加载线程改动」。
     * 后台加载完成的回调仍可能往已清空的 ASSETS 里写一条，那只会留下一个
     * 无人引用的资产（下次 requestAsset 会重新加载），不会造成悬空实例 —— 
     * 因为实例表已经清空，旧资产不会被任何 GltfInstance 引用。
     */
    public static void release() {
        java.util.List<Object> instances = new java.util.ArrayList<>();
        synchronized (INSTANCES) {
            for (Map<String, Object> table : INSTANCES.values()) {
                instances.addAll(table.values());
            }
            INSTANCES.clear();
        }
        ASSETS.clear();
        PENDING.clear();
        OPTIONED.clear();
        WARNED.clear();
        BLACKLIST.clear();
        COLOR_STATE.clear();
        MATRIX_STATE.clear();
        TRANSLATION_STATE.clear();
        // 组件侧的实例级缓存（Policy）按实例身份强引用，必须一并清掉，
        // 否则跨世界重载会一直持有旧 GltfInstance。
        GfbsComponents.clearCaches();
        for (Object instance : instances) {
            try {
                Api.close(instance);
            } catch (Throwable ignored) {
                // 单个失败不影响其它
            }
        }
    }

    /** 资源重载后资产缓存必须失效（GFBS 在资源重载时会让旧资产与 GPU 数据失效）。 */
    public static void reload() {
        release();
    }

    /** 已加载资产数（诊断）。 */
    public static int assetCount() {
        return ASSETS.size();
    }

    /** 已创建实例数（诊断）。 */
    public static int instanceCount() {
        int total = 0;
        synchronized (INSTANCES) {
            for (Map<String, Object> table : INSTANCES.values()) {
                total += table.size();
            }
        }
        return total;
    }

    // 已删除 loadedAsset / supports：没有任何调用方（审查确认），纯死代码。
    // 保留会让「哪些方法是对外契约」变得模糊。

    /**
     * 唯一直接接触 GFBS 类型的内部类。
     *
     * 只有 {@link #available()} 为 true 时才会被首次访问，因此本类缺失依赖时
     * 不会被解析；所有方法都假定调用方已完成守卫。
     */
    private static final class Api {

        private static CompletableFuture<?> loadAsset(ResourceLocation location,
                                                      java.util.function.Consumer<Object> onSuccess,
                                                      java.util.function.Consumer<Throwable> onError) {
            CompletableFuture<?> future = org.lytharalab.gfbs.gltf.api.client.ClientGltfApi.models()
                    .load(location);
            return future.whenComplete((asset, error) -> {
                if (error != null) {
                    onError.accept(error);
                } else if (asset != null) {
                    onSuccess.accept(asset);
                }
            });
        }

        private static Object newInstance(Object asset) {
            return new org.lytharalab.gfbs.gltf.api.client.GltfInstance(
                    (org.lytharalab.gfbs.gltf.api.model.GltfAsset) asset);
        }

        private static void close(Object instance) {
            if (instance instanceof org.lytharalab.gfbs.gltf.api.client.GltfInstance gltf) {
                gltf.close();
            }
        }

        private static void applyRenderOptions(Object instance) {
            org.lytharalab.gfbs.gltf.api.client.GltfRenderOptions options =
                    ((org.lytharalab.gfbs.gltf.api.client.GltfInstance) instance).renderOptions();
            options.frustumCulling(false);
            options.occlusionCulling(false);
            options.castShadows(false);
            options.maxRenderDistance(Double.MAX_VALUE);
            options.cull(org.lytharalab.gfbs.gltf.api.client.GltfRenderOptions.CullMode.FORCE_NO_CULL);
        }

        /**
         * 把节点覆盖值写进实例，<b>只在值真的变化时调用 setter</b>。
         *
         * <h2>为什么必须做「变化检测」而不是无条件写</h2>
         * GFBS 的 {@code colorMultiplier()} / {@code translation()} / {@code localMatrix()}
         * 三个 setter **每次调用都无条件**执行 {@code changed()} / {@code transformChanged()}，
         * 把节点 revision 加一；而 {@code GltfNodeManager.computeWorldMatricesView()} 用
         * revision 做缓存键（源码 {@code cachedWorldNodeRevision != transformRevision} 就重算）。
         * 无条件写的后果：每帧、每个组件都会让整棵节点树的世界矩阵缓存失效，
         * 于是每帧对每个组件重算全部节点的矩阵 —— 这正是接管后帧率没有改善的根因。
         *
         * 图像上的「指针不动」也会因此被掩盖：矩阵照样算对，只是白算。
         *
         * 所以这里记录每个节点上一次写入的值，只有与目标值不同才调 setter。
         * 稳态下（组件数值不变）一次 setter 都不会调，世界矩阵走 GFBS 自己的缓存。
         */
        private static void applyPolicy(Object instance, NodePolicy policy) {
            org.lytharalab.gfbs.gltf.api.client.GltfInstance gltf =
                    (org.lytharalab.gfbs.gltf.api.client.GltfInstance) instance;
            java.util.Map<Integer, float[]> colors = COLOR_STATE.computeIfAbsent(
                    instance, key -> new HashMap<>());
            java.util.Map<Integer, float[]> matrices = MATRIX_STATE.computeIfAbsent(
                    instance, key -> new HashMap<>());
            java.util.Map<Integer, float[]> translations = TRANSLATION_STATE.computeIfAbsent(
                    instance, key -> new HashMap<>());

            for (org.lytharalab.gfbs.gltf.api.client.node.GltfNodeState node
                    : gltf.nodes().all()) {
                String name = node.name() == null ? "" : node.name();
                int slash = name.indexOf('/');
                String group = slash < 0 ? name : name.substring(0, slash);
                String material = slash < 0 ? "default" : name.substring(slash + 1);
                int index = node.index();

                // ---- 颜色 ----
                float[] color = policy == null ? null : policy.colorMultiplier(group, material);
                float[] targetColor = color == null ? WHITE : color;
                float[] previousColor = colors.get(index);
                if (!same(previousColor, targetColor)) {
                    node.colorMultiplier(targetColor[0], targetColor[1], targetColor[2]);
                    colors.put(index, targetColor.clone());
                }

                // ---- 局部矩阵 ----
                float[] matrix = policy == null ? null : policy.localMatrix(group, material);
                if (matrices.containsKey(index) || matrix != null) {
                    if (!same(matrices.get(index), matrix)) {
                        node.localMatrix(matrix == null ? null : matrix.clone());
                        if (matrix == null) {
                            matrices.remove(index);
                        } else {
                            matrices.put(index, matrix.clone());
                        }
                    }
                }

                // ---- 平移 ----
                float[] translation = policy == null ? null : policy.translation(group, material);
                if (translations.containsKey(index) || translation != null) {
                    if (!same(translations.get(index), translation)) {
                        if (translation == null) {
                            node.clearTranslationOverride();
                            translations.remove(index);
                        } else {
                            node.translation(translation[0], translation[1], translation[2]);
                            translations.put(index, translation.clone());
                        }
                    }
                }
            }
        }

        private static final float[] WHITE = {1.0F, 1.0F, 1.0F};

        /** 两个覆盖值是否等价（null 与 null 等价）。 */
        private static boolean same(float[] a, float[] b) {
            if (a == null || b == null) {
                return a == b;
            }
            if (a.length != b.length) {
                return false;
            }
            for (int i = 0; i < a.length; i++) {
                if (Math.abs(a[i] - b[i]) > 1.0e-6F) {
                    return false;
                }
            }
            return true;
        }

        private static void render(Object instance, PoseStack poseStack, MultiBufferSource buffers,
                                   int packedLight, int packedOverlay) {
            org.lytharalab.gfbs.gltf.api.client.GltfRenderer.render(
                    (org.lytharalab.gfbs.gltf.api.client.GltfInstance) instance,
                    poseStack, buffers, packedLight, packedOverlay);
        }
    }
}
