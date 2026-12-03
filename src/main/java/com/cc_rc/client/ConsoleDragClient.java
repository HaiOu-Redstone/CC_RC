package com.cc_rc.client;

import com.cc_rc.CcRc;
import com.cc_rc.ModBlocks;
import com.cc_rc.block.console.ConsoleBusBlockEntity;
import com.cc_rc.block.console.ConsoleSlopeBlock;
import com.cc_rc.block.console.ConsoleSlopeBlockEntity;
import com.cc_rc.block.console.ConsoleSlopeGeometry;
import com.cc_rc.block.console.ConsoleStructureHelper;
import com.cc_rc.block.console.ConsoleSurface;
import com.cc_rc.block.console.draw.ConsoleShape;
import com.cc_rc.network.ConsoleCompPacket;
import com.cc_rc.network.ConsoleDrawPacket;
import com.cc_rc.network.ConsoleTextMovePacket;
import com.cc_rc.network.ModNetwork;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

/**
 * 客户端：多功能工具拖动控制台表面组件 / 文字 / 绘图图案。
 *
 * 交互方式：按住右键拖动。
 *  - 右键按下时（{@link #begin}）先做一次命中检测，抓住点击点下的组件（优先）、
 *    文字或图案，并记录「目标锚点 - 点击点」的偏移；
 *  - 之后每个客户端 tick 用准星命中的方块表面点重新换算 (u, v)，加上偏移得到新锚点，
 *    有变化时发包给服务端（组件走 {@link ConsoleCompPacket}，文字走
 *    {@link ConsoleTextMovePacket}，图案走 {@link ConsoleDrawPacket}）；
 *  - 松开右键、打开界面、准星离开该表面或结构变化时结束拖动。
 *
 * 只做「抓取 / 跟随 / 发包」，位置合法性（成型状态、范围夹紧、重叠）仍由服务端校验。
 * 因为按住右键会周期性重复触发 useOn，{@link #begin} 在拖动期间重复进入时直接忽略。
 */
@Mod.EventBusSubscriber(modid = CcRc.MODID, value = Dist.CLIENT, bus = Mod.EventBusSubscriber.Bus.FORGE)
public final class ConsoleDragClient {

    /** 未在拖动。 */
    private static final int KIND_NONE = 0;
    /** 正在拖动组件。 */
    private static final int KIND_COMP = 1;
    /** 正在拖动表面文字。 */
    private static final int KIND_TEXT = 2;
    /** 正在拖动绘图图案。 */
    private static final int KIND_SHAPE = 3;

    /** 位置变化超过该像素值才发包，避免每 tick 都发。 */
    private static final float SEND_THRESHOLD = 0.25F;

    private static boolean active = false;
    /** 被拖动目标所属的总线坐标。 */
    private static BlockPos busPos;
    /** 拖动起始的斜面控制台坐标（普通表面为 null）。 */
    private static BlockPos slopePos;
    /** 被抓取时点击的表面（拖动过程中必须保持不变）。 */
    private static Direction face;
    private static int kind = KIND_NONE;
    /** 被拖动目标的 id（组件 id 或文字 id）。 */
    private static int targetId = -1;
    /** 抓取偏移：目标锚点坐标 - 抓取时点击点坐标（像素）。 */
    private static float grabOffsetU;
    private static float grabOffsetV;
    /** 上一次发送给服务端的位置，用于去抖。 */
    private static float sentU;
    private static float sentV;

    private ConsoleDragClient() {
    }

    /**
     * 多功能工具右键控制台方块时调用：尝试抓起点击点下的组件或文字。
     *
     * @return 抓住目标返回 {@link InteractionResult#SUCCESS}；
     *         没抓住 / 方块不属于成型结构时返回 {@link InteractionResult#PASS}（不拦截其它交互）
     */
    public static InteractionResult begin(UseOnContext context) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) {
            return InteractionResult.PASS;
        }
        // 按住右键会重复进入：已经在拖动就保持原抓取状态
        if (active) {
            return InteractionResult.SUCCESS;
        }

        Level level = context.getLevel();
        BlockPos clickedPos = context.getClickedPos();
        Direction clickedFace = context.getClickedFace();

        // 斜面控制台：用「眼睛 → 命中点」视线与坡面求交，换算出宿主表面上的等效坐标
        ConsoleSlopeGeometry.Target slopeTarget =
                ConsoleSlopeGeometry.resolve(level, clickedPos,
                        mc.player.getEyePosition(), context.getClickLocation());
        double u;
        double v;
        BlockPos foundBus;
        if (slopeTarget != null) {
            foundBus = slopeTarget.busPos();
            clickedFace = slopeTarget.face();
            u = slopeTarget.u();
            v = slopeTarget.v();
        } else {
            // 斜面未登记（未成型 / 朝向不符）时不能拖动；
            // 命中点不在坡面工作面上时（碰撞箱台阶导致），改用视线与坡面求交再试一次
            if (level.getBlockState(clickedPos).getBlock() instanceof ConsoleSlopeBlock) {
                slopeTarget = ConsoleSlopeGeometry.project(level, clickedPos,
                        mc.player.getEyePosition(),
                        context.getClickLocation().subtract(mc.player.getEyePosition()));
                if (slopeTarget == null) {
                    hint("message.cc_rc.console.need_form");
                    return InteractionResult.SUCCESS;
                }
                foundBus = slopeTarget.busPos();
                clickedFace = slopeTarget.face();
                u = slopeTarget.u();
                v = slopeTarget.v();
            } else {
                u = 0.0D;
                v = 0.0D;
                foundBus = ConsoleStructureHelper.findBus(level, clickedPos);
            }
        }

        // 1. 找所属总线并校验成型状态
        if (foundBus == null || !(level.getBlockEntity(foundBus) instanceof ConsoleBusBlockEntity bus)) {
            return InteractionResult.PASS;
        }
        if (bus.getFormState() == ConsoleBusBlockEntity.State.UNFORMED || bus.getOrigin() == null) {
            hint("message.cc_rc.console.need_form");
            return InteractionResult.SUCCESS;
        }
        if (bus.getFormState() == ConsoleBusBlockEntity.State.FULL) {
            hint("message.cc_rc.console.comp_locked");
            return InteractionResult.SUCCESS;
        }

        // 2. 普通表面：点击点 → 表面像素坐标（斜面的坐标已由 resolve 给出）
        Vec3 hit = context.getClickLocation();
        if (slopeTarget == null) {
            u = ConsoleSurface.pixelU(bus.getOrigin(), bus.getSizeX(), bus.getSizeY(),
                    bus.getSizeZ(), clickedFace, bus.getBusFacing(), hit);
            v = ConsoleSurface.pixelV(bus.getOrigin(), bus.getSizeX(), bus.getSizeY(),
                    bus.getSizeZ(), clickedFace, bus.getBusFacing(), hit);
            if (!ConsoleSurface.contains(clickedFace, bus.getBusFacing(), bus.getSizeX(),
                    bus.getSizeY(), bus.getSizeZ(), u, v)) {
                return InteractionResult.PASS;
            }
        }

        // 3. 先抓组件（与编辑工具一致：组件优先于表面文字）
        ConsoleBusBlockEntity.CompEntry comp = bus.findCompAt(clickedFace, (float) u, (float) v);
        if (comp != null) {
            kind = KIND_COMP;
            targetId = comp.id;
            grabOffsetU = comp.u - (float) u;
            grabOffsetV = comp.v - (float) v;
        } else {
            ConsoleBusBlockEntity.TextEntry text =
                    ConsoleTextClient.findTextAt(bus, clickedFace, (float) u, (float) v);
            if (text != null) {
                kind = KIND_TEXT;
                targetId = text.id;
                grabOffsetU = text.u - (float) u;
                grabOffsetV = text.v - (float) v;
            } else {
                // 最后尝试图案：以图形第一点（左下角 / 起点）作为拖动锚点
                ConsoleShape shape = bus.findDrawShapeAt(clickedFace, (float) u, (float) v);
                if (shape == null) {
                    // 没抓到东西：不消费交互
                    return InteractionResult.PASS;
                }
                kind = KIND_SHAPE;
                targetId = shape.id;
                grabOffsetU = shape.u1 - (float) u;
                grabOffsetV = shape.v1 - (float) v;
            }
        }

        active = true;
        busPos = foundBus;
        slopePos = slopeTarget == null ? null : clickedPos.immutable();
        face = clickedFace;
        // 记录目标当前锚点作为「上一次已发送位置」：吸附取整后位置有变化才会发包
        if (kind == KIND_COMP) {
            ConsoleBusBlockEntity.CompEntry grabbed = bus.findComp(targetId);
            sentU = grabbed != null ? grabbed.u : (float) u;
            sentV = grabbed != null ? grabbed.v : (float) v;
        } else if (kind == KIND_TEXT) {
            ConsoleBusBlockEntity.TextEntry grabbed = bus.findText(targetId);
            sentU = grabbed != null ? grabbed.u : (float) u;
            sentV = grabbed != null ? grabbed.v : (float) v;
        } else {
            ConsoleShape grabbed = bus.findDrawShape(targetId);
            sentU = grabbed != null ? grabbed.u1 : (float) u;
            sentV = grabbed != null ? grabbed.v1 : (float) v;
        }
        return InteractionResult.SUCCESS;
    }

    /** 每 tick 跟随准星位置并发送更新（松手 / 离开表面时结束拖动）。 */
    @SubscribeEvent
    public static void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END || !active) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        // 松开右键 / 打开界面 / 离开世界 → 结束
        if (mc.player == null || mc.level == null || mc.screen != null
                || !mc.options.keyUse.isDown()) {
            stop();
            return;
        }
        if (!(mc.hitResult instanceof BlockHitResult blockHit)) {
            stop();
            return;
        }
        double u;
        double v;
        ConsoleBusBlockEntity bus;
        if (slopePos != null) {
            // 斜面拖动：始终用准星视线与坡面平面求交换算宿主坐标。
            // 不再依赖 blockHit 落在同一块斜面 / 坡面工作面上——斜面的碰撞箱是台阶近似，
            // 鼠标稍微移动命中点就会离开坡面或落在台阶立面上，导致拖动频繁中断（表现为挪不动）。
            if (!(mc.level.getBlockEntity(busPos) instanceof ConsoleBusBlockEntity slopeBus)
                    || slopeBus.getOrigin() == null) {
                stop();
                return;
            }
            // 斜面是逐宿主方块登记的：准星移到相邻方块时必须跟着切换基准斜面，
            // 否则下面只会把锚点夹在起始方块覆盖的 16×16 格子内（表现为拖不过方块边界）。
            ConsoleSlopeBlockEntity slopeBe = findSlopeUnderCursor(mc, slopeBus, face, slopePos);
            if (slopeBe == null) {
                stop();
                return;
            }
            ConsoleSlopeGeometry.Target target = ConsoleSlopeGeometry.project(
                    mc.level, slopeBe.getBlockPos(), mc.player.getEyePosition(),
                    mc.player.getViewVector(1.0F));
            if (target == null || !target.busPos().equals(busPos)) {
                stop();
                return;
            }
            bus = slopeBus;
            u = target.u();
            v = target.v();
            // 基准切到当前格子的斜面，下一次 tick 及下面的 clampToCell 都以它为准
            slopePos = slopeBe.getBlockPos().immutable();
        } else {
            // 准星必须仍停留在同一表面：同一朝向、同一结构（可跨方块，方便大结构上拖动）
            if (blockHit.getDirection() != face
                    || !ConsoleStructureHelper.isConsole(
                            mc.level.getBlockState(blockHit.getBlockPos()))
                    || !busPos.equals(ConsoleStructureHelper.findBus(mc.level, blockHit.getBlockPos()))
                    || !(mc.level.getBlockEntity(busPos) instanceof ConsoleBusBlockEntity normalBus)
                    || normalBus.getOrigin() == null) {
                stop();
                return;
            }
            bus = normalBus;
            // 当前准星点 → 表面像素坐标，加上抓取偏移得到目标新锚点
            Vec3 hit = blockHit.getLocation();
            u = ConsoleSurface.pixelU(bus.getOrigin(), bus.getSizeX(), bus.getSizeY(),
                    bus.getSizeZ(), face, bus.getBusFacing(), hit);
            v = ConsoleSurface.pixelV(bus.getOrigin(), bus.getSizeX(), bus.getSizeY(),
                    bus.getSizeZ(), face, bus.getBusFacing(), hit);
        }
        float nu = (float) u + grabOffsetU;
        float nv = (float) v + grabOffsetV;

        // 组件拖动吸附到完整像素：只会落在整数坐标上，精细调节改在组件设置界面改坐标
        if (kind == KIND_COMP || kind == KIND_SHAPE) {
            nu = Math.round(nu);
            nv = Math.round(nv);
        }

        // 夹在表面范围内，避免拖出结构；斜面只允许在该斜面覆盖的 16×16 格子里移动
        if (slopePos != null
                && mc.level.getBlockEntity(slopePos) instanceof ConsoleSlopeBlockEntity slopeBe
                && slopeBe.getHostPos() != null && slopeBe.getHostFace() != null) {
            float[] cell = ConsoleSlopeGeometry.clampToCell(bus,
                    slopeBe.getHostPos(), slopeBe.getHostFace(), nu, nv);
            nu = cell[0];
            nv = cell[1];
            if (kind == KIND_COMP || kind == KIND_SHAPE) {
                // 取整后再夹一次，保证贴边长仍落在格子内
                nu = Math.round(nu);
                nv = Math.round(nv);
                cell = ConsoleSlopeGeometry.clampToCell(bus,
                        slopeBe.getHostPos(), slopeBe.getHostFace(), nu, nv);
                nu = Math.round(cell[0]);
                nv = Math.round(cell[1]);
            }
        } else {
            double halfW = ConsoleSurface.halfWidthPx(face, bus.getBusFacing(),
                    bus.getSizeX(), bus.getSizeY(), bus.getSizeZ());
            double halfH = ConsoleSurface.halfHeightPx(face, bus.getBusFacing(),
                    bus.getSizeX(), bus.getSizeY(), bus.getSizeZ());
            if (kind == KIND_COMP || kind == KIND_SHAPE) {
                // 组件已取整，边界也按整像素收缩，避免夹取后又变回小数
                nu = (float) Math.max(Math.ceil(-halfW), Math.min(Math.floor(halfW), nu));
                nv = (float) Math.max(Math.ceil(-halfH), Math.min(Math.floor(halfH), nv));
            } else {
                nu = (float) Math.max(-halfW, Math.min(halfW, nu));
                nv = (float) Math.max(-halfH, Math.min(halfH, nv));
            }
        }

        // 位置几乎没变就不发包
        if (Math.abs(nu - sentU) < SEND_THRESHOLD && Math.abs(nv - sentV) < SEND_THRESHOLD) {
            return;
        }

        if (kind == KIND_COMP) {
            ConsoleBusBlockEntity.CompEntry comp = bus.findComp(targetId);
            if (comp == null) {
                // 组件已被删除
                stop();
                return;
            }
            // 客户端预判重叠：重叠时不发包，避免服务端每次都回「位置重叠」提示刷屏
            if (overlapsOtherComp(bus, comp, nu, nv)) {
                return;
            }
            ModNetwork.CHANNEL.sendToServer(new ConsoleCompPacket(
                    busPos, comp.id, comp.code, comp.code2, nu, nv, comp.color,
                    comp.decimals, comp.unit, comp.holdTicks, comp.scale,
                    comp.links, comp.rgbR, comp.rgbG, comp.rgbB, comp.showOriginal,
                    comp.speedVar, comp.lampVar, comp.coverTicks, comp.keyMode,
                    comp.muteVar, comp.alarmSound, comp.maxRange, false));
        } else if (kind == KIND_TEXT) {
            if (bus.findText(targetId) == null) {
                stop();
                return;
            }
            ModNetwork.CHANNEL.sendToServer(new ConsoleTextMovePacket(busPos, targetId, nu, nv));
        } else if (kind == KIND_SHAPE) {
            if (bus.findDrawShape(targetId) == null) {
                stop();
                return;
            }
            ModNetwork.CHANNEL.sendToServer(
                    ConsoleDrawPacket.move(busPos, face, targetId, nu, nv));
        } else {
            stop();
            return;
        }
        sentU = nu;
        sentV = nv;
    }

    /** 目标组件新位置是否与同表面其它组件重叠（与服务端判定规则一致）。 */
    private static boolean overlapsOtherComp(ConsoleBusBlockEntity bus,
                                             ConsoleBusBlockEntity.CompEntry moving,
                                             float u, float v) {
        for (ConsoleBusBlockEntity.CompEntry entry : bus.getComps()) {
            if (entry.id == moving.id || entry.face != moving.face) {
                continue;
            }
            boolean overlapU = Math.abs(u - entry.u) < moving.halfWidthPx() + entry.halfWidthPx();
            boolean overlapV = Math.abs(v - entry.v) < moving.halfHeightPx() + entry.halfHeightPx();
            if (overlapU && overlapV) {
                return true;
            }
        }
        return false;
    }

    /** 结束当前拖动并清理状态。 */
    private static void stop() {
        active = false;
        busPos = null;
        slopePos = null;
        face = null;
        kind = KIND_NONE;
        targetId = -1;
    }

    /**
     * 找出拖动时应作为基准的斜面方块（同一总线、同一宿主面）。
     *
     * 优先级：
     *  1. 准星直接命中某块已登记的斜面 → 用该块（最常见，跨到相邻方块时立即切换）；
     *  2. 斜面碰撞箱是台阶近似，准星可能从坡面上方掠过而命中别的方块 ——
     *     此时用当前斜面的「视线与坡面求交」结果，看投影落在哪个宿主格子里，
     *     换成那一格的斜面；同一排斜面的坡面共面，所以横向跨格时这一步能兜住。
     *  3. 都不满足时保持当前斜面不变（随后由 clampToCell 夹回本格）。
     *
     * @param current 当前拖动基准斜面坐标（不会返回 null 以外的非斜面）
     */
    private static ConsoleSlopeBlockEntity findSlopeUnderCursor(Minecraft mc,
                                                                ConsoleBusBlockEntity bus,
                                                                Direction face,
                                                                BlockPos current) {
        // 1) 准星直接命中斜面
        if (mc.hitResult instanceof BlockHitResult hit
                && mc.level.getBlockEntity(hit.getBlockPos()) instanceof ConsoleSlopeBlockEntity hitSlope
                && isLinkedTo(hitSlope, bus, face)) {
            return hitSlope;
        }
        if (!(mc.level.getBlockEntity(current) instanceof ConsoleSlopeBlockEntity currentSlope)
                || !isLinkedTo(currentSlope, bus, face)) {
            return null;
        }
        // 2) 用当前斜面求交，投影落点属于哪个宿主格就用哪个格子
        ConsoleSlopeGeometry.Target projected = ConsoleSlopeGeometry.project(mc.level,
                currentSlope.getBlockPos(), mc.player.getEyePosition(),
                mc.player.getViewVector(1.0F));
        if (projected != null && projected.busPos().equals(bus.getBlockPos())) {
            for (ConsoleBusBlockEntity.SlopeLink link : bus.getSlopeLinks()) {
                if (link.hostFace != face) {
                    continue;
                }
                if (ConsoleSlopeGeometry.inCell(bus, link.hostPos, link.hostFace,
                        projected.u(), projected.v())
                        && mc.level.getBlockEntity(link.slopePos) instanceof ConsoleSlopeBlockEntity be
                        && isLinkedTo(be, bus, face)) {
                    return be;
                }
            }
        }
        // 3) 保持当前格
        return currentSlope;
    }

    /** 该斜面方块是否已登记到指定总线、且覆盖的是同一个宿主面。 */
    private static boolean isLinkedTo(ConsoleSlopeBlockEntity slope, ConsoleBusBlockEntity bus,
                                      Direction face) {
        return slope.getHostPos() != null && slope.getHostFace() == face
                && bus.getBlockPos().equals(slope.getBusPos());
    }

    /** 动作栏提示。 */
    private static void hint(String key) {
        if (Minecraft.getInstance().player != null) {
            Minecraft.getInstance().player.displayClientMessage(Component.translatable(key), true);
        }
    }
}
