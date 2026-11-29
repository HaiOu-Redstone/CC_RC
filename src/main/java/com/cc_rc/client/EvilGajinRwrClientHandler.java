package com.cc_rc.client;

import com.cc_rc.CcRc;
import com.cc_rc.ModSounds;
import com.cc_rc.network.EvilGajinRwrPacket;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.client.Minecraft;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.ClientPlayerNetworkEvent;
import net.minecraftforge.event.level.LevelEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

/**
 * 邪恶盖金追击循环音（RWR）客户端管理器：
 * 接收 EvilGajinRwrPacket 后在对应实体上创建/停止 EvilGajinRwrSound 循环实例。
 * 实体 ID → 正在播放的循环音实例映射，同一实体不会重复创建实例。
 */
@Mod.EventBusSubscriber(modid = CcRc.MODID, value = Dist.CLIENT, bus = Mod.EventBusSubscriber.Bus.FORGE)
public class EvilGajinRwrClientHandler {

    /**
     * 正在播放的追击循环音（按邪恶盖金实体 ID 索引）。
     *
     * 使用并发容器：虽然本类的方法都在客户端主线程调用，但声音引擎线程会读取
     * 实例状态，普通 HashMap 在并发遍历/修改时可能破坏桶链。
     */
    private static final Map<Integer, EvilGajinRwrSound> ACTIVE = new ConcurrentHashMap<>();

    /** 开始：为指定邪恶盖金实体创建并播放循环音（已存在则忽略，防止重复叠加）。 */
    public static void startRwr(int entityId) {
        if (ACTIVE.containsKey(entityId)) {
            return;
        }
        EvilGajinRwrSound sound = new EvilGajinRwrSound(ModSounds.EVIL_GAJIN_RWR.get(), entityId);
        // 先登记再播放：若 play 抛异常，登记项仍能被后来的 stop 包清理，
        // 否则会留下一个永远无法停止的“幽灵”条目
        ACTIVE.put(entityId, sound);
        Minecraft.getInstance().getSoundManager().play(sound);
    }

    /** 停止：停止并移除指定实体的循环音（不存在则忽略）。 */
    public static void stopRwr(int entityId) {
        EvilGajinRwrSound sound = ACTIVE.remove(entityId);
        if (sound != null) {
            sound.requestStop();
        }
    }

    /** 停止全部循环音并清空登记（登出 / 切换维度 / 世界卸载时调用）。 */
    public static void stopAll() {
        for (EvilGajinRwrSound sound : ACTIVE.values()) {
            sound.requestStop();
        }
        ACTIVE.clear();
    }

    /** 登出：清空全部实例，避免静态表把上一局的实体 ID 占住。 */
    @SubscribeEvent
    public static void onLoggingOut(ClientPlayerNetworkEvent.LoggingOut event) {
        stopAll();
    }

    /** 世界卸载（含切换维度）：旧世界的实体 ID 全部失效。 */
    @SubscribeEvent
    public static void onLevelUnload(LevelEvent.Unload event) {
        if (event.getLevel().isClientSide()) {
            stopAll();
        }
    }

    /** 从 EvilGajinRwrPacket 取包并执行（由客户端主线程通过方法引用调用，服务端不会加载本类）。 */
    public static void dispatchPending() {
        EvilGajinRwrPacket msg = EvilGajinRwrPacket.consumePending();
        if (msg == null) {
            return;
        }
        if (msg.isStart()) {
            startRwr(msg.getEntityId());
        } else {
            stopRwr(msg.getEntityId());
        }
    }
}
