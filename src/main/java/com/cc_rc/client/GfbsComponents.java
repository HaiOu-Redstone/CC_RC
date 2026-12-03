package com.cc_rc.client;

import com.cc_rc.block.console.ConsoleBusBlockEntity;
import com.cc_rc.block.console.ConsoleBusBlockEntity.CompEntry;
import com.cc_rc.block.console.ConsoleCompType;
import com.cc_rc.block.console.ConsoleFrame;
import com.mojang.blaze3d.vertex.PoseStack;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Quaternionf;

/**
 * 用 GFBS: glTF 接管控制柜组件的模型渲染。
 *
 * <h2>与内置路径的关系</h2>
 * 内置路径（{@code ConsoleBusBER#renderComponents}）逐顶点自己算矩阵、自己提交顶点。
 * 这里换成：位置 / 朝向 / 缩放仍由本类按同一套公式算，几何与贴图交给 GFBS。
 * 两者必须给出**同一个落点**，所以锚点、包围盒对齐、旋转基向量、缩放、
 * 背面剔除、距离 LOD 全部照抄内置路径（常量与公式逐位一致）。
 *
 * <h2>整帧回退而不是逐个回退</h2>
 * 只要有一个可见组件的资产还没加载完，本帧就整体返回 false 让内置路径接手。
 * 混画两套管线的后果是同一面板上部分组件用 GFBS 的 entity 批次、
 * 部分用内置的 cutout 批次，深度与批次顺序互相干扰，看起来像「组件闪烁 / 半透明」。
 *
 * <h2>坐标约定</h2>
 * 组件模型的原始坐标：{@code x} = 面板外法线、{@code y} = 向上、{@code z} = 横向，
 * 1.0 = 1 格。模型 +X→N、+Y→V、+Z→-U 构成右手系；用 +U 会让模型水平镜像。
 */
public final class GfbsComponents {

    private GfbsComponents() {
    }

    // ---- 与 ConsoleBusBER 逐位一致的常量（改一处必须同步另一处）----
    /** 组件锚点沿外法线外推距离（避免与方块表面共面）。 */
    private static final double COMP_OUTSET = 0.002D;
    /** 超出该距离的组件不再绘制。 */
    private static final double LOD_MODEL_DISTANCE = 96.0D;
    /** 小件组件超出该距离不再绘制。 */
    private static final double LOD_SMALL_DISTANCE = 32.0D;

    private static final float KEYPAD_PRESS_DEPTH = 0.03F;

    private static final float BUTTON_X_PIVOT_Y = 0.5F;
    private static final float BUTTON_X_PIVOT_Z = 0.5F;

    private static final float ARC_BAKED_VALUE = 35.0F;
    private static final float ARC_DEG_PER_PERCENT = 1.2F;
    private static final float ARC_PIVOT_Y = 0.4344F;
    private static final float ARC_PIVOT_Z = 0.5F;

    private static final float GAUGE_PIVOT_Y = 0.4375F;
    private static final float GAUGE_PIVOT_Z = -0.125F;
    private static final float GAUGE_DEG_PER_PERCENT = 0.9F;
    private static final float GAUGE_START_DEG = -90.0F;
    private static final float GAUGE_V_HALF_TRAVEL = 0.32F;

    private static final float GAUGE_F_PIVOT_Y = 0.5F;
    private static final float GAUGE_F_PIVOT_Z = 0.5F;
    private static final float GAUGE_F_BAKED_DEG = -17.0F;
    private static final float GAUGE_F_START_DEG = -30.0F;
    private static final float GAUGE_F_DEG_PER_PERCENT = 2.4F;

    private static final float SYNCHRO_PIVOT_Y = 0.5F;
    private static final float SYNCHRO_PIVOT_Z = 0.5F;
    private static final float SYNCHRO_BAKED_DEG = -107.0F;

    private static final float DISPLAY_MIN = -5.0F;
    private static final float DISPLAY_MAX = 105.0F;

    private static final float INDICATOR_OFF_FACTOR = 0.38F;

    private static final float PLOT_VALUE_MAX = 100.0F;
    private static final float PEN_Y_AT_ZERO = 2.836F;
    private static final float PEN_Y_PER_VALUE = 0.07276F;
    private static final float PEN_Y_BAKED = 6.4743F;

    /** 复用的四元数与矩阵，避免每个组件每帧分配。 */
    private static final Quaternionf QUAT = new Quaternionf();
    private static final Matrix4f AXES = new Matrix4f();
    private static final Matrix3f ROT = new Matrix3f();

    // ===================== 诊断统计（可通过配置开关） =====================

    /**
     * 是否输出接管统计。
     *
     * 接管成功时本模块**不打印任何日志**，导致「到底有没有接管」无法从日志判断
     * （这正是用户提出「他真的接管了么」的直接原因）。打开这个开关后，
     * 每 {@link #DIAG_INTERVAL} 次渲染输出一行，给出：
     * <ul>
     *   <li>{@code took}：本帧由 GFBS 完整绘制的次数（接管生效）</li>
     *   <li>{@code fall}：本帧回退内置路径的次数（资产未就绪 / 实例失败）</li>
     *   <li>{@code comp}：实际提交的组件数（含被剔除后跳过的）</li>
     *   <li>{@code drawn}：真正调用了 GFBS 渲染的组件数</li>
     *   <li>{@code back}：被背面剔除跳过的组件数</li>
     *   <li>{@code lod}：被距离 LOD 跳过的组件数</li>
     * </ul>
     * 判读方法：{@code drawn > 0} 且 {@code took > 0} 才是接管真的在画东西。
     */
    private static final boolean DIAG = Boolean.getBoolean("cc_rc.gfbsDiag");

    private static final int DIAG_INTERVAL = 300;

    private static long diagTook;
    private static long diagFall;
    private static long diagComp;
    private static long diagDrawn;
    private static long diagBack;
    private static long diagLod;
    private static long diagCalls;

    /**
     * 渲染全部组件。
     *
     * @return true 表示本帧由 GFBS 完整绘制；false 表示调用方应继续走内置路径
     */
    public static boolean render(ConsoleBusBlockEntity be,
                                 List<CompEntry> comps,
                                 ConsoleFrame fixedFrame,
                                 PoseStack poseStack,
                                 MultiBufferSource buffers,
                                 Vec3 cam,
                                 long gameTime) {
        if (!GfbsModels.available()) {
            return false;
        }
        if (comps == null || comps.isEmpty()) {
            return false;
        }
        // 两阶段：先全部「备好」（实例 + 包围盒），再统一提交。
        // 任何一项准备失败都在这里返回 false —— 此时还没提交顶点，内置路径接手是安全的；
        // 一旦开始提交就不能再回退，否则同一批组件会被两套管线各画一遍。
        //
        // 注意这里**只遍历一次** comps：变体后缀、实例、包围盒在一次循环里全部算出。
        // 之前是「预检一遍 + 准备一遍」，suffixFor 与 GFBS 内部的资产查询都跑了两遍，
        // 纯属浪费。
        java.util.List<Draw> ready = new java.util.ArrayList<>(comps.size());
        for (CompEntry comp : comps) {
            if (isHidden(comp)) {
                continue;
            }
            String suffix = CompModelVariants.suffixFor(comp, gameTime);
            if (!GfbsModels.assetReady(comp.type, suffix)) {
                GfbsModels.requestAsset(comp.type, suffix);
                diagFall++;
                diagCalls++;
                logDiag();
                return false;
            }
            Object instance = GfbsModels.instanceFor(be, comp.type, suffix, comp.id);
            // 渲染异常被拉黑的实例不能再画（GFBS 侧已提交过半帧坏顶点），
            // 这里和「资产未就绪」一样整帧回退内置路径，避免该组件直接消失。
            if (instance == null || GfbsModels.isBlacklisted(instance)) {
                GfbsModels.requestAsset(comp.type, suffix);
                diagFall++;
                diagCalls++;
                logDiag();
                return false;
            }
            ConsoleCompModels.ObjMesh mesh = CompModelVariants.meshOf(comp, suffix);
            if (mesh == null) {
                diagFall++;
                diagCalls++;
                logDiag();
                return false;
            }
            ready.add(new Draw(comp, instance, mesh, suffix));
        }
        // 全部就绪，开始提交。Policy 按实例复用（见 Policy 的签名缓存），
        // 组件数值 / 状态不变时三角函数与数组分配都是零。
        for (Draw draw : ready) {
            diagComp++;
            int skipped = drawComp(be, draw, fixedFrame, poseStack, buffers, cam, gameTime);
            if (skipped == SKIP_BACK) {
                diagBack++;
            } else if (skipped == SKIP_LOD) {
                diagLod++;
            } else {
                diagDrawn++;
            }
        }
        diagTook++;
        diagCalls++;
        logDiag();
        return true;
    }

    /** 绘制结果：正常提交 / 被背面剔除 / 被距离 LOD 跳过。 */
    private static final int SKIP_NONE = 0;
    private static final int SKIP_BACK = 1;
    private static final int SKIP_LOD = 2;

    /**
     * 每 {@link #DIAG_INTERVAL} 次调用输出一行接管统计。
     *
     * 用 INFO 级别而不是 DEBUG：客户端的 debug 级别日志在正式启动时通常不落到
     * latest.log，用户拿不到证据；INFO 一定会出现，便于自测时直接 grep {@code CCRC-GFBS}。
     */
    private static void logDiag() {
        if (!DIAG || diagCalls < DIAG_INTERVAL) {
            return;
        }
        double inv = 1.0D / diagCalls;
        com.mojang.logging.LogUtils.getLogger().info(String.format(java.util.Locale.ROOT,
                "[CCRC-GFBS] 接管统计 calls=%d took=%.1f%% fall=%.1f%% comp=%.1f "
                        + "drawn=%.1f back=%.1f lod=%.1f assets=%d instances=%d",
                diagCalls, diagTook * 100.0D * inv, diagFall * 100.0D * inv,
                diagComp * inv, diagDrawn * inv, diagBack * inv, diagLod * inv,
                GfbsModels.assetCount(), GfbsModels.instanceCount()));
        diagCalls = 0;
        diagTook = 0;
        diagFall = 0;
        diagComp = 0;
        diagDrawn = 0;
        diagBack = 0;
        diagLod = 0;
    }

    /** 一个已备好的绘制项（组件 + 实例 + 包围盒 + 变体后缀）。 */
    private record Draw(CompEntry comp, Object instance,
                        ConsoleCompModels.ObjMesh mesh, String suffix) {
    }

    /** RGB 颜色控制器带附带文字时隐藏模型（与内置路径一致）。 */
    private static boolean isHidden(CompEntry comp) {
        return comp.type == ConsoleCompType.RGB_COLOR && !comp.text.isEmpty();
    }

    private static int drawComp(ConsoleBusBlockEntity be,
                                Draw draw,
                                ConsoleFrame fixedFrame,
                                PoseStack poseStack,
                                MultiBufferSource buffers,
                                Vec3 cam,
                                long gameTime) {
        CompEntry comp = draw.comp();
        Object instance = draw.instance();
        ConsoleCompModels.ObjMesh mesh = draw.mesh();
        ConsoleFrame frame = fixedFrame != null ? fixedFrame
                : ConsoleFrame.ofFace(be.getBlockPos(), be.getOrigin(),
                        be.getSizeX(), be.getSizeY(), be.getSizeZ(),
                        comp.face, be.getBusFacing());

        Vec3 anchorWorld = frame.toWorld(comp.u, comp.v, COMP_OUTSET);
        Vec3 nAxis = frame.n();
        // 背面剔除（与内置一致；不是距离剔除）
        if (nAxis.dot(cam.subtract(anchorWorld)) <= 0.0D) {
            return SKIP_BACK;
        }
        // 距离 LOD（与内置一致）
        double distance = cam.distanceTo(anchorWorld);
        if (distance > LOD_MODEL_DISTANCE
                || (distance > LOD_SMALL_DISTANCE && isSmallComp(comp.type))) {
            return SKIP_LOD;
        }

        Vec3 anchorLocal = frame.toLocal(comp.u, comp.v, COMP_OUTSET);
        Vec3 uAxis = frame.u();
        Vec3 vAxis = frame.v();
        float s = comp.effectiveScale();

        // 位移 = anchor - N·minX·s - V·centerY·s + U·centerZ·s
        // （矩阵第 2 列取 -U，所以 centerZ 这一项在位移里是 +U，见内置注释）
        double transX = anchorLocal.x - nAxis.x() * mesh.minX * s
                - vAxis.x() * mesh.centerY * s + uAxis.x() * mesh.centerZ * s;
        double transY = anchorLocal.y - nAxis.y() * mesh.minX * s
                - vAxis.y() * mesh.centerY * s + uAxis.y() * mesh.centerZ * s;
        double transZ = anchorLocal.z - nAxis.z() * mesh.minX * s
                - vAxis.z() * mesh.centerY * s + uAxis.z() * mesh.centerZ * s;

        // 纯旋转：col0 = N、col1 = V、col2 = -U
        AXES.set(
                (float) nAxis.x(), (float) nAxis.y(), (float) nAxis.z(), 0.0F,
                (float) vAxis.x(), (float) vAxis.y(), (float) vAxis.z(), 0.0F,
                (float) -uAxis.x(), (float) -uAxis.y(), (float) -uAxis.z(), 0.0F,
                0.0F, 0.0F, 0.0F, 1.0F);
        ROT.set(AXES);
        QUAT.setFromNormalized(ROT);

        int light = lightAt(be, anchorWorld, nAxis);
        poseStack.pushPose();
        try {
            poseStack.translate(transX, transY, transZ);
            poseStack.mulPose(QUAT);
            poseStack.scale(s, s, s);
            GfbsModels.render(instance, poseStack, buffers, light,
                    OverlayTexture.NO_OVERLAY, policyFor(instance, comp, draw.suffix(), gameTime));
        } finally {
            poseStack.popPose();
        }
        return SKIP_NONE;
    }

    // ===================== Policy 缓存 =====================

    /**
     * 每个实例复用一份 {@link Policy}：字段只取决于组件状态签名，签名不变直接返回。
     *
     * key = 实例句柄（Policy 只被该实例的渲染使用，且实例已按控制柜隔离）。
     * 用 IdentityHashMap + 只在渲染线程访问，与 COLOR_STATE 等表一致。
     */
    private static final java.util.Map<Object, Policy> POLICIES =
            new java.util.IdentityHashMap<>();

    /** 清空实例级缓存；由 {@link GfbsModels#release()} 在世界卸载时调用。 */
    static void clearCaches() {
        POLICIES.clear();
    }

    private static Policy policyFor(Object instance, CompEntry comp,
                                    String suffix, long gameTime) {
        long signature = Policy.signature(comp, gameTime) * 31L + suffix.hashCode();
        Policy cached = POLICIES.get(instance);
        if (cached == null || cached.signature != signature) {
            cached = new Policy(comp, gameTime);
            cached.signature = signature;
            POLICIES.put(instance, cached);
        }
        return cached;
    }

    /** 表面位置的光照（沿外法线外推 0.05 格取样，与内置一致）。 */
    private static int lightAt(ConsoleBusBlockEntity be, Vec3 worldPoint, Vec3 normal) {
        Level level = be.getLevel();
        if (level == null) {
            return 0xF000F0;
        }
        BlockPos pos = BlockPos.containing(worldPoint.add(normal.scale(0.05D)));
        return LevelRenderer.getLightColor(level, pos);
    }

    /** 小尺寸组件：远处直接不画（与内置同一份名单）。 */
    private static boolean isSmallComp(ConsoleCompType type) {
        return switch (type) {
            case INDICATOR, KEYPAD, BUTTON_X, BUTTON_S, SWITCH_K, KNOB_SWITCH,
                 LEVER_SWITCH, LEVER_F, T_SWITCH, T_LEVER, LAMP_D, ALARM, NUMPAD -> true;
            default -> false;
        };
    }

    /**
     * 该类型的模型里是否存在 {@code usemtl tint} 面。
     *
     * 这份名单来自 41 个 OBJ 的全量扫描（见 tools/verify_gfbs_resources.py 的输出）：
     * 只有下列 modelId 的 OBJ **没有** tint 材质，其余都有。
     * 新增组件类型时如果引入了没有 tint 面的模型，必须同步这里，否则颜色会被静默丢弃。
     */
    private static boolean hasTintMaterial(ConsoleCompType type) {
        return switch (type.modelId) {
            case "gauge", "gauge_f", "indicator", "keypad", "numitron",
                 "numpad", "plotter_l", "synchroscope", "terminal" -> false;
            default -> true;
        };
    }

    /**
     * 单帧节点策略：把「颜色 / 动画」翻译成 GFBS 节点的覆盖值。
     *
     * <h2>复用而不是每帧新建</h2>
     * 一个组件一帧一次 {@code new Policy(...)}、每次染色/位移调用再 {@code new float[3]}
     * —— 300 个组件 × 60 帧就是每秒数万次短命分配，纯 GC 压力。
     * {@code Policy} 的全部字段只取决于「组件 + 状态签名」，所以缓存到实例表里，
     * 签名（颜色 / 数值 / state / 按压 / 变体）没变就直接复用上一次的结果。
     * 三角函数只在签名变化时才算一次。
     */
    private static final class Policy implements GfbsModels.NodePolicy {

        /** 参与字段计算的输入签名：任何一项变化都必须重算。 */
        private static long signature(CompEntry comp, long gameTime) {
            long sig = comp.color;
            sig = sig * 31L + Float.floatToIntBits(comp.value);
            sig = sig * 31L + comp.state;
            sig = sig * 31L + Float.floatToIntBits(comp.maxRange);
            sig = sig * 31L + (comp.isKeypadPressed(gameTime) ? 1L : 0L);
            sig = sig * 31L + (comp.type == ConsoleCompType.RGB_COLOR && comp.showOriginal
                    ? 1L : 0L);
            sig = sig * 31L + (comp.history != null && comp.history.length > 0
                    ? Float.floatToIntBits(comp.history[0]) : Float.floatToIntBits(comp.value));
            return sig;
        }

        private final float colorR;
        private final float colorG;
        private final float colorB;
        private final boolean tinted;
        /**
         * 该类型的 OBJ 里没有 {@code usemtl tint} 面，颜色只能靠整模型相乘近似。
         *
         * 内置路径对这类模型（GAUGE / INDICATOR / KEYPAD / GAUGE_F / SYNCHROSCOPE）用的是
         * 逐像素重算贴图：只染「亮部或带彩度」的像素，深色外壳与黑色刻度保持原样。
         * GFBS 没有逐像素重着色，整体相乘会把外壳一起压暗，属于已知且已接受的差异
         * （见 SPEC.md F-005）。
         */
        private final boolean recolorWholeModel;

        /** Needle 的旋转矩阵（null = 不转）；GAUGE_V 用 needleOffsetY 平移。 */
        private final float[] needleMatrix;
        private final float needleOffsetY;
        /** 按钮按下位移。 */
        private final boolean buttonPressed;
        /** 旋转按钮复位矩阵。 */
        private final float[] rotateMatrix;
        /** 圆盘记录仪的笔平移。 */
        private final float penOffsetY;

        /** 染色节点的颜色复用缓冲（避免每次调用返回新数组）。 */
        private final float[] tintColor = new float[3];
        /** 按下位移 / 立式指针 / 记录笔的平移复用缓冲。 */
        private final float[] pressTranslation = new float[]{-KEYPAD_PRESS_DEPTH, 0.0F, 0.0F};
        private final float[] needleTranslation = new float[3];
        private final float[] penTranslation = new float[3];

        /** 上次计算时的输入签名；不一致就需要重算。 */
        private long signature;

        Policy(CompEntry comp, long gameTime) {
            int effective = effectiveColor(comp);
            this.tinted = effective != CompEntry.NO_COLOR;
            if (this.tinted) {
                this.colorR = ((effective >> 16) & 0xFF) / 255.0F;
                this.colorG = ((effective >> 8) & 0xFF) / 255.0F;
                this.colorB = (effective & 0xFF) / 255.0F;
            } else {
                this.colorR = 1.0F;
                this.colorG = 1.0F;
                this.colorB = 1.0F;
            }
            // 只有 recolorable 类型允许被染色（与内置 effectiveColor 的使用范围一致）；
            // 其中「模型里没有 tint 面」的类型退回整模型相乘。
            this.recolorWholeModel = this.tinted
                    && comp.type.recolorable
                    && !hasTintMaterial(comp.type);

            boolean pressed = comp.isKeypadPressed(gameTime);
            this.buttonPressed = pressed && comp.type != ConsoleCompType.BUTTON_S;
            this.rotateMatrix = comp.type == ConsoleCompType.BUTTON_X && !pressed
                    ? rotationX((float) (Math.PI / 2.0D), BUTTON_X_PIVOT_Y, BUTTON_X_PIVOT_Z)
                    : null;

            float[] matrix = null;
            float offsetY = 0.0F;
            switch (comp.type) {
                case GAUGE -> matrix = rotationX(
                        (float) Math.toRadians(GAUGE_START_DEG
                                + GAUGE_DEG_PER_PERCENT * clampDisplay(comp.value)),
                        GAUGE_PIVOT_Y, GAUGE_PIVOT_Z);
                case GAUGE_F -> matrix = rotationX(
                        (float) Math.toRadians(GAUGE_F_START_DEG
                                + GAUGE_F_DEG_PER_PERCENT
                                * clampDisplay(comp.value / comp.maxRange * 100.0F)
                                - GAUGE_F_BAKED_DEG),
                        GAUGE_F_PIVOT_Y, GAUGE_F_PIVOT_Z);
                case GAUGE_ARC -> matrix = rotationX(
                        (float) Math.toRadians(ARC_DEG_PER_PERCENT * (comp.state - ARC_BAKED_VALUE)),
                        ARC_PIVOT_Y, ARC_PIVOT_Z);
                case SYNCHROSCOPE -> matrix = rotationX(
                        (float) Math.toRadians(wrapAngle180(comp.value) - SYNCHRO_BAKED_DEG),
                        SYNCHRO_PIVOT_Y, SYNCHRO_PIVOT_Z);
                case GAUGE_V -> offsetY = (clampDisplay(comp.value / comp.maxRange * 100.0F) / 100.0F
                        - 0.5F) * GAUGE_V_HALF_TRAVEL * 2.0F;
                default -> {
                    // 其它类型没有指针
                }
            }
            // 角度恰为 0 时不必写覆盖（GFBS 侧省掉一次矩阵合成）
            this.needleMatrix = isIdentityAngle(matrix) ? null : matrix;
            this.needleOffsetY = offsetY;

            this.penOffsetY = comp.type == ConsoleCompType.GRAPH_L ? penTravel(comp) : 0.0F;
        }

        /** 与内置一致：RGB 控制器停用显示原色；指示灯熄灯压暗。 */
        private static int effectiveColor(CompEntry comp) {
            int effective = comp.color;
            if (comp.type == ConsoleCompType.RGB_COLOR && comp.showOriginal) {
                effective = CompEntry.NO_COLOR;
            }
            if (comp.type == ConsoleCompType.INDICATOR && comp.state == 0L
                    && comp.color != CompEntry.NO_COLOR) {
                effective = dimColor(comp.color, INDICATOR_OFF_FACTOR);
            }
            return effective;
        }

        @Override
        public float[] colorMultiplier(String group, String material) {
            if (!this.tinted) {
                return null;
            }
            // 1) OBJ 用 usemtl tint 标出的「可染色面」：直接乘所选颜色。
            //    tint 材质的 map_Kd 与原贴图相同（见 gen_gfbs_obj_resources.py），
            //    相乘后底座区域（贴图里本就是白/灰）呈现所选色。
            if ("tint".equals(material)) {
                this.tintColor[0] = this.colorR;
                this.tintColor[1] = this.colorG;
                this.tintColor[2] = this.colorB;
                return this.tintColor;
            }
            // 2) 没有 tint 面的可着色类型（GAUGE / INDICATOR / KEYPAD / GAUGE_F /
            //    SYNCHROSCOPE）：内置路径是靠**整图重新着色**实现的（只染亮部，
            //    深色外壳与刻度原样保留）。GFBS 侧没有逐像素重算，只能用整体相乘近似，
            //    因此这里对除指针以外的节点都乘颜色 —— 指针保持原色（内置也是特意保留红色指针）。
            if (this.recolorWholeModel && !"Needle".equals(group)) {
                this.tintColor[0] = this.colorR;
                this.tintColor[1] = this.colorG;
                this.tintColor[2] = this.colorB;
                return this.tintColor;
            }
            return null;
        }

        @Override
        public float[] localMatrix(String group, String material) {
            if ("Needle".equals(group)) {
                return this.needleMatrix;
            }
            if ("Rotate".equals(group)) {
                return this.rotateMatrix;
            }
            return null;
        }

        @Override
        public float[] translation(String group, String material) {
            if ("Button".equals(group) && this.buttonPressed) {
                // 沿外法线（模型 +X）向内按入；缓冲在构造时已填好固定值
                return this.pressTranslation;
            }
            if ("Needle".equals(group) && this.needleOffsetY != 0.0F) {
                // 立式仪表：指针沿模型 y 轴平移（不是旋转）
                this.needleTranslation[1] = this.needleOffsetY;
                return this.needleTranslation;
            }
            if ("Pen".equals(group) && this.penOffsetY != 0.0F) {
                this.penTranslation[1] = this.penOffsetY;
                return this.penTranslation;
            }
            return null;
        }
    }

    // ---------------- 数学 ----------------

    /**
     * 绕模型 +X 轴旋转的局部矩阵（<b>列主序</b>，索引 0..15，平移在 12/13/14）。
     *
     * 与内置 {@code ConsoleBusBER} 的逐顶点写法等价：
     * <pre>
     *   dz = pz - pivotZ; dy = py - pivotY;
     *   py = pivotY + dz*sin + dy*cos;
     *   pz = pivotZ + dz*cos - dy*sin;
     * </pre>
     * 展开成 4×4 后：
     * <pre>
     *   m5 = cos,  m6 = -sin
     *   m9 = sin,  m10 = cos
     *   m13 = pivotY*(1-cos) - pivotZ*sin
     *   m14 = pivotZ*(1-cos) + pivotY*sin
     * </pre>
     * 注意 m6/m9 的符号与 JOML 的 {@code rotationX} 相反，这是内置公式的约定，不能「修正」。
     * 自检：把 (0, pivotY, pivotZ) 代进去恒等于自身。
     */
    private static float[] rotationX(float angle, float pivotY, float pivotZ) {
        float cos = (float) Math.cos(angle);
        float sin = (float) Math.sin(angle);
        float[] matrix = new float[16];
        matrix[0] = 1.0F;
        matrix[5] = cos;
        matrix[6] = -sin;
        matrix[9] = sin;
        matrix[10] = cos;
        matrix[13] = pivotY * (1.0F - cos) - pivotZ * sin;
        matrix[14] = pivotZ * (1.0F - cos) + pivotY * sin;
        matrix[15] = 1.0F;
        return matrix;
    }

    private static boolean isIdentityAngle(float[] matrix) {
        if (matrix == null) {
            return true;
        }
        return Math.abs(matrix[5] - 1.0F) < 1.0e-6F && Math.abs(matrix[6]) < 1.0e-6F
                && Math.abs(matrix[9]) < 1.0e-6F && Math.abs(matrix[10] - 1.0F) < 1.0e-6F;
    }

    private static float clampDisplay(float value) {
        if (Float.isNaN(value)) {
            return 0.0F;
        }
        return Math.max(DISPLAY_MIN, Math.min(DISPLAY_MAX, value));
    }

    private static float wrapAngle180(float degrees) {
        if (!Float.isFinite(degrees)) {
            return 0.0F;
        }
        float value = degrees % 360.0F;
        if (value > 180.0F) {
            value -= 360.0F;
        } else if (value < -180.0F) {
            value += 360.0F;
        }
        return value;
    }

    private static int dimColor(int rgb, float factor) {
        int r = Math.min(255, Math.round(((rgb >> 16) & 0xFF) * factor));
        int g = Math.min(255, Math.round(((rgb >> 8) & 0xFF) * factor));
        int b = Math.min(255, Math.round((rgb & 0xFF) * factor));
        return (r << 16) | (g << 8) | b;
    }

    /** 圆盘记录仪的笔：只按最新采样值平移（与内置 penTravel 同一套常量）。 */
    private static float penTravel(CompEntry comp) {
        float value = comp.history != null && comp.history.length > 0
                ? comp.history[0] : comp.value;
        if (!Float.isFinite(value)) {
            value = 0.0F;
        }
        value = Math.max(0.0F, Math.min(PLOT_VALUE_MAX, value));
        float design = PEN_Y_AT_ZERO + PEN_Y_PER_VALUE * value - PEN_Y_BAKED;
        return (float) (design / 16.0D);
    }

    /** 主摄像机位置（与内置路径同一个来源）。 */
    public static Vec3 camera() {
        return Minecraft.getInstance().gameRenderer.getMainCamera().getPosition();
    }
}
