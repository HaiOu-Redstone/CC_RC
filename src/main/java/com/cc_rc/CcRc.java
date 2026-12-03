package com.cc_rc;

import com.cc_rc.block.Console_lever.ConsoleLever3StageBER;
import com.cc_rc.block.Console_lever.ConsoleLeverBER;
import com.cc_rc.block.Plotter.PlotterBER;
import com.cc_rc.block.console_panel.ConsolePanelBER;
import com.cc_rc.block.digital_display.DigitalDisplayBER;
import com.cc_rc.block.digital_knob.DigitalKnobBER;
import com.cc_rc.network.ModNetwork;
import com.cc_rc.block.digital_display.DigitalDisplayBlockEntity;
import com.cc_rc.block.block_detector.BlockDetectorBlockEntity;
import com.cc_rc.block.block_detector.BlockDetectorPeripheral;
import com.cc_rc.block.data_unit.DataUnitBlockEntity;
import com.cc_rc.block.data_unit.DataUnitPeripheral;
import com.cc_rc.block.digital_display.DigitalDisplayPeripheral;
import com.cc_rc.block.digital_knob.DigitalKnobBlockEntity;
import com.cc_rc.block.digital_knob.DigitalKnobPeripheral;
import com.cc_rc.block.digital_plotter.DigitalPlotterBER;
import com.cc_rc.block.digital_plotter.DigitalPlotterBlockEntity;
import com.cc_rc.block.digital_plotter.DigitalPlotterPeripheral;
import com.cc_rc.block.console.ConsoleBusBlockEntity;
import com.cc_rc.block.console.ConsoleBusPeripheral;
import com.cc_rc.block.extended_relay.ExtendedRelayBusBlockEntity;
import com.cc_rc.block.extended_relay.ExtendedRelayBusPeripheral;
import com.cc_rc.entity.ErrorMob;
import com.cc_rc.entity.ErrorMobJsonRenderer;
import com.cc_rc.entity.EvilGajin;
import com.cc_rc.entity.EvilGajinRenderer;
import com.cc_rc.entity.GajinModel;
import com.cc_rc.entity.GajinRenderer;
import com.cc_rc.entity.GajinSnail;
import dan200.computercraft.api.ForgeComputerCraftAPI;
import dan200.computercraft.api.peripheral.IPeripheral;
import dan200.computercraft.api.peripheral.IPeripheralProvider;
import com.mojang.logging.LogUtils;
import net.minecraft.client.renderer.blockentity.HangingSignRenderer;
import net.minecraft.client.renderer.blockentity.SignRenderer;
import net.minecraft.client.renderer.entity.ThrownItemRenderer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.Level;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.common.util.LazyOptional;
import net.minecraftforge.client.event.EntityRenderersEvent;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.entity.EntityAttributeCreationEvent;
import net.minecraftforge.event.server.ServerStartingEvent;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.config.ModConfig;
import net.minecraft.client.renderer.ItemBlockRenderTypes;
import net.minecraft.client.renderer.RenderType;
import net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent;
import net.minecraftforge.fml.event.lifecycle.FMLCommonSetupEvent;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import org.slf4j.Logger;

// The value here should match an entry in the META-INF/mods.toml file
@Mod(CcRc.MODID)
public class CcRc
{
    public static final String MODID = "cc_rc";
    private static final Logger LOGGER = LogUtils.getLogger();

    public CcRc(FMLJavaModLoadingContext context)
    {
        IEventBus modEventBus = context.getModEventBus();

        // Register DeferredRegisters
        // 注意：实体（ModEntities）必须在物品（ModItems）之前注册——
        // 刷怪蛋等物品的注册/解析依赖实体类型已存在，顺序颠倒会导致
        // "Registry Object not present: cc_rc:error_mob" 崩溃。
        ModBlocks.BLOCKS.register(modEventBus);
        ModEntities.ENTITY_TYPES.register(modEventBus);
        ModItems.ITEMS.register(modEventBus);
        ModSounds.SOUND_EVENTS.register(modEventBus);
        ModBlockEntities.BLOCK_ENTITY_TYPES.register(modEventBus);
        ModCreativeTabs.CREATIVE_TABS.register(modEventBus);
        ModRecipes.RECIPE_SERIALIZERS.register(modEventBus);
        ModRecipes.RECIPE_TYPES.register(modEventBus);
        // 菜单类型（编辑工具的文字编辑 GUI）
        ModMenuTypes.MENU_TYPES.register(modEventBus);

        // 初始化简单网络通道（C2S 投掷包子）
        ModNetwork.init();

        // Register the commonSetup method for modloading
        modEventBus.addListener(this::commonSetup);

        // 注册实体属性（ErrorMob 的攻击/生命/速度等），必须在 EntityType 注册后触发
        modEventBus.addListener(this::registerEntityAttributes);

        // Register ourselves for server and other game events we are interested in
        MinecraftForge.EVENT_BUS.register(this);

        // Register our mod's ForgeConfigSpec so that Forge can create and load the config file for us
        context.registerConfig(ModConfig.Type.COMMON, Config.SPEC);
    }

    /** 实体属性创建：为错误生物（error_mob）注册仿蠹虫属性 */
    private void registerEntityAttributes(final EntityAttributeCreationEvent event) {
        event.put(ModEntities.ERROR_MOB.get(), ErrorMob.createAttributes().build());
        // 变种（null/warn）与主变种行为一致，共用同一套属性
        event.put(ModEntities.ERROR_MOB_NULL.get(), ErrorMob.createAttributes().build());
        event.put(ModEntities.ERROR_MOB_WARN.get(), ErrorMob.createAttributes().build());
        // 盖金蜗牛（gajin）：被动动物，仿原版猪属性（无乘骑）
        event.put(ModEntities.GAJIN.get(), GajinSnail.createAttributes().build());
        // 邪恶盖金（evil_gajin）：敌对生物，僵尸 AI + 生命 100 / 攻击 20 / 速度 0.35
        event.put(ModEntities.EVIL_GAJIN.get(), EvilGajin.createAttributes().build());
    }

    private void commonSetup(final FMLCommonSetupEvent event)
    {
        // 注册数码显示器外设：使 CC: Tweaked 的调制解调器能识别该方块
        ForgeComputerCraftAPI.registerPeripheralProvider(new IPeripheralProvider() {
            @Override
            public LazyOptional<IPeripheral> getPeripheral(Level world, BlockPos pos, Direction side) {
                if (world.getBlockEntity(pos) instanceof DigitalDisplayBlockEntity be) {
                    return LazyOptional.of(() -> new DigitalDisplayPeripheral(be));
                }
                if (world.getBlockEntity(pos) instanceof DigitalKnobBlockEntity knobBE) {
                    return LazyOptional.of(() -> new DigitalKnobPeripheral(knobBE));
                }
                if (world.getBlockEntity(pos) instanceof DigitalPlotterBlockEntity plotterBE) {
                    return LazyOptional.of(() -> new DigitalPlotterPeripheral(plotterBE));
                }
                // 扩展红石继电器总线：沿朝向搜索继电器读写的 CC 外设
                if (world.getBlockEntity(pos) instanceof ExtendedRelayBusBlockEntity relayBusBE) {
                    return LazyOptional.of(() -> new ExtendedRelayBusPeripheral(relayBusBE));
                }
                // 控制柜总线：读写变量与组件值的 CC 外设（Lua 线程 0 tick，主线程批量结算）
                if (world.getBlockEntity(pos) instanceof ConsoleBusBlockEntity consoleBusBE) {
                    return LazyOptional.of(() -> new ConsoleBusPeripheral(consoleBusBE));
                }
                // 数据单元：读写名称 / 整个列表 / 列表某一位的 CC 外设
                if (world.getBlockEntity(pos) instanceof DataUnitBlockEntity unitBE) {
                    return LazyOptional.of(() -> new DataUnitPeripheral(unitBE));
                }
                // 方块探测器：只读探测面向方块信息（坐标/注册名/模组来源/方块实体数据）
                if (world.getBlockEntity(pos) instanceof BlockDetectorBlockEntity detectorBE) {
                    return LazyOptional.of(() -> new BlockDetectorPeripheral(detectorBE));
                }
                return LazyOptional.empty();
            }
        });

        LOGGER.info("CC: 反应堆控制台 加载完成！");
    }

    // You can use SubscribeEvent and let the Event Bus discover methods to call
    @SubscribeEvent
    public void onServerStarting(ServerStartingEvent event)
    {
        LOGGER.info("CC: 反应堆控制台 服务器启动！");
    }

    /**
     * 爆炸保护：完全成型（锁定）状态下的控制台结构方块不会被爆炸破坏。
     * 做法是在爆炸结算前，把锁定成员从受影响方块列表里剔除（总线不受保护，可炸掉以解锁）。
     */
    @SubscribeEvent
    public void onExplosionDetonate(net.minecraftforge.event.level.ExplosionEvent.Detonate event)
    {
        if (event.getLevel().isClientSide()) {
            return;
        }
        java.util.List<BlockPos> protectedPositions = new java.util.ArrayList<>();
        for (BlockPos pos : event.getAffectedBlocks()) {
            if (com.cc_rc.block.console.ConsoleStructureHelper.isConsole(
                    event.getLevel().getBlockState(pos))
                    && com.cc_rc.block.console.ConsoleStructureHelper.isLocked(event.getLevel(), pos)) {
                protectedPositions.add(pos);
            }
        }
        event.getAffectedBlocks().removeAll(protectedPositions);
    }

    @Mod.EventBusSubscriber(modid = MODID, bus = Mod.EventBusSubscriber.Bus.MOD, value = Dist.CLIENT)
    public static class ClientModEvents
    {
        @SubscribeEvent
        public static void onClientSetup(FMLClientSetupEvent event)
        {
            LOGGER.info("CC: 反应堆控制台 客户端启动！");
            // 核弹按钮贴图含透明区域，设置 cutout 渲染类型避免透明部分渲染成黑色（默认 solid 会把 alpha=0 像素写黑）
            ItemBlockRenderTypes.setRenderLayer(ModBlocks.NUKE_BUTTON.get(), RenderType.cutout());
            // 钥匙柜/钥匙分发控制器贴图同样含透明区域
            ItemBlockRenderTypes.setRenderLayer(ModBlocks.KEY_CABINET.get(), RenderType.cutout());
            ItemBlockRenderTypes.setRenderLayer(ModBlocks.KEY_DISTRIBUTOR.get(), RenderType.cutout());
            // 海报（单方块）：贴图由 PosterBER 直接绘制，这里保留 cutout 以让破坏粒子的透明区域正确
            ItemBlockRenderTypes.setRenderLayer(ModBlocks.POSTER.get(), RenderType.cutout());
            // 水循环图（方块模型渲染）：低清图含透明区域，用 cutout 避免 alpha=0 像素变黑
            ItemBlockRenderTypes.setRenderLayer(ModBlocks.WATER_CYCLE_CHART.get(), RenderType.cutout());
            // 涂鸦文字（透明贴墙方块）：文字由 GraffitiBER 绘制，这里让破坏粒子的透明区域正确
            ItemBlockRenderTypes.setRenderLayer(ModBlocks.GRAFFITI.get(), RenderType.cutout());
            // 涂鸦形状（透明贴墙方块）：图案由 GraffitiShapeBER 绘制，同上
            ItemBlockRenderTypes.setRenderLayer(ModBlocks.GRAFFITI_SHAPE.get(), RenderType.cutout());
            // 斜面控制台：模型里既有可见贴图也有透明贴图，solid 会把 alpha=0 像素写黑并挡住斜板，改用 cutout
            ItemBlockRenderTypes.setRenderLayer(ModBlocks.CONTROLLER_SLOPE.get(), RenderType.cutout());
            // 蓝色 / 黑色斜面控制台贴图结构相同，同样需要 cutout
            ItemBlockRenderTypes.setRenderLayer(ModBlocks.CONTROLLER_SLOPE_BLUE.get(), RenderType.cutout());
            ItemBlockRenderTypes.setRenderLayer(ModBlocks.CONTROLLER_SLOPE_BLACK.get(), RenderType.cutout());
            // 注册编辑工具文字编辑屏幕（关联菜单类型 edit_text）
            net.minecraft.client.gui.screens.MenuScreens.register(
                    ModMenuTypes.EDIT_TEXT.get(), com.cc_rc.gui.EditTextScreen::new);
            // 注册海报设置屏幕（关联菜单类型 poster）
            net.minecraft.client.gui.screens.MenuScreens.register(
                    ModMenuTypes.POSTER.get(), com.cc_rc.gui.PosterScreen::new);
            // 注册音频播放器设置屏幕（关联菜单类型 audio_player）
            net.minecraft.client.gui.screens.MenuScreens.register(
                    ModMenuTypes.AUDIO_PLAYER.get(), com.cc_rc.gui.AudioPlayerScreen::new);
            // 注册涂鸦文字编辑屏幕（关联菜单类型 graffiti）
            net.minecraft.client.gui.screens.MenuScreens.register(
                    ModMenuTypes.GRAFFITI.get(), com.cc_rc.gui.GraffitiScreen::new);
            // 注册涂鸦形状设置屏幕（关联菜单类型 graffiti_shape）
            net.minecraft.client.gui.screens.MenuScreens.register(
                    ModMenuTypes.GRAFFITI_SHAPE.get(), com.cc_rc.gui.GraffitiShapeScreen::new);
            // 注册便签文字编辑屏幕（关联菜单类型 note）
            net.minecraft.client.gui.screens.MenuScreens.register(
                    ModMenuTypes.NOTE.get(), com.cc_rc.gui.NoteScreen::new);
            // 注册控制台总线屏幕（关联菜单类型 console）
            net.minecraft.client.gui.screens.MenuScreens.register(
                    ModMenuTypes.CONSOLE.get(), com.cc_rc.gui.ConsoleScreen::new);
            // 注册控制台表面文字专用屏幕（关联菜单类型 console_text）
            net.minecraft.client.gui.screens.MenuScreens.register(
                    ModMenuTypes.CONSOLE_TEXT.get(), com.cc_rc.gui.ConsoleTextScreen::new);
            // 注册控制台表面组件设置屏幕（关联菜单类型 console_comp）
            net.minecraft.client.gui.screens.MenuScreens.register(
                    ModMenuTypes.CONSOLE_COMP.get(), com.cc_rc.gui.ConsoleCompScreen::new);
            // 注册控制柜表面绘图屏幕（关联菜单类型 console_draw）
            net.minecraft.client.gui.screens.MenuScreens.register(
                    ModMenuTypes.CONSOLE_DRAW.get(), com.cc_rc.gui.ConsoleDrawScreen::new);
            // 注册控制柜程序屏幕（关联菜单类型 console_program）
            net.minecraft.client.gui.screens.MenuScreens.register(
                    ModMenuTypes.CONSOLE_PROGRAM.get(), com.cc_rc.gui.ConsoleProgramScreen::new);
        }

        @SubscribeEvent
        public static void onRegisterRenderers(EntityRenderersEvent.RegisterRenderers event)
        {
            event.registerBlockEntityRenderer(ModBlockEntities.CONSOLE_LEVER_BE.get(), ConsoleLeverBER::new);
            event.registerBlockEntityRenderer(ModBlockEntities.CONSOLE_LEVER_3STAGE_BE.get(), ConsoleLever3StageBER::new);
            event.registerBlockEntityRenderer(ModBlockEntities.CONSOLE_PANEL_BE.get(), ConsolePanelBER::new);
            event.registerBlockEntityRenderer(ModBlockEntities.PLOTTER_BE.get(), PlotterBER::new);
            event.registerBlockEntityRenderer(ModBlockEntities.DIGITAL_DISPLAY_BE.get(), DigitalDisplayBER::new);
            event.registerBlockEntityRenderer(ModBlockEntities.DIGITAL_KNOB_BE.get(), DigitalKnobBER::new);
            event.registerBlockEntityRenderer(ModBlockEntities.DIGITAL_PLOTTER_BE.get(), DigitalPlotterBER::new);
            // 海报：自定义渲染器按方块实体参数绘制贴图四边形（不受方块模型坐标限制）
            event.registerBlockEntityRenderer(ModBlockEntities.POSTER_BE.get(), com.cc_rc.block.poster.PosterBER::new);
            // 涂鸦文字：绘制文字 + 手持编辑工具时的幽灵标记
            event.registerBlockEntityRenderer(ModBlockEntities.GRAFFITI_BE.get(),
                    com.cc_rc.block.graffiti.GraffitiBER::new);
            // 涂鸦形状：绘制单个图案 + 手持画图工具时的幽灵标记
            event.registerBlockEntityRenderer(ModBlockEntities.GRAFFITI_SHAPE_BE.get(),
                    com.cc_rc.block.graffiti.GraffitiShapeBER::new);
            // 控制台结构方块：部分成型时在外露表面绘制一像素网格（辅助按像素摆放组件）
            event.registerBlockEntityRenderer(ModBlockEntities.CONSOLE_BLOCK_BE.get(),
                    com.cc_rc.block.console.ConsoleBER::new);
            // 控制台总线：渲染整个结构表面上的全部文字（文字数据存在总线方块实体里）
            event.registerBlockEntityRenderer(ModBlockEntities.CONSOLE_BUS_BE.get(),
                    com.cc_rc.block.console.ConsoleBusBER::new);
            // 斜面控制台：把宿主表面被盖住那一格的组件 / 文字 / 绘图映射到斜面上绘制
            event.registerBlockEntityRenderer(ModBlockEntities.CONSOLE_SLOPE_BE.get(),
                    com.cc_rc.block.console.ConsoleSlopeBER::new);
            // 粗布告示牌：复用原版 SignRenderer / HangingSignRenderer（按 WoodType 渲染）
            event.registerBlockEntityRenderer(ModBlockEntities.CANVAS_SIGN_BE.get(), SignRenderer::new);
            event.registerBlockEntityRenderer(ModBlockEntities.CANVAS_HANGING_SIGN_BE.get(), HangingSignRenderer::new);
            // 包子弹射物：复用原版 ThrownItemRenderer（按 getDefaultItem 显示 bao_zi 物品贴图）
            event.registerEntityRenderer(ModEntities.BAO_ZI.get(), ThrownItemRenderer::new);
            // 错误生物：三个变种共用 ErrorMobJsonRenderer（Blockbench json 直渲，仅模型 json/贴图/缩放不同）
            event.registerEntityRenderer(ModEntities.ERROR_MOB.get(), (ctx) -> new ErrorMobJsonRenderer(ctx,
                    "models/entity/error_mob.json", "textures/entity/error_mob.png", 0.45F));
            event.registerEntityRenderer(ModEntities.ERROR_MOB_NULL.get(), (ctx) -> new ErrorMobJsonRenderer(ctx,
                    "models/entity/error_mob_null.json", "textures/entity/error_mob_null.png", 0.75F));
            event.registerEntityRenderer(ModEntities.ERROR_MOB_WARN.get(), (ctx) -> new ErrorMobJsonRenderer(ctx,
                    "models/entity/error_mob_warn.json", "textures/entity/error_mob_warn.png", 0.45F));
            // 盖金蜗牛：被动动物渲染器（GajinModel）
            event.registerEntityRenderer(ModEntities.GAJIN.get(), GajinRenderer::new);
            // 邪恶盖金：Blockbench json 直渲渲染器（EvilGajinRenderer，模型+贴图见 assets/cc_rc/models/entity）
            event.registerEntityRenderer(ModEntities.EVIL_GAJIN.get(), EvilGajinRenderer::new);
            // 便签：按朝向绘制纸面贴图 + 四行小字
            event.registerEntityRenderer(ModEntities.NOTE.get(),
                    com.cc_rc.entity.NoteRenderer::new);
        }

        @SubscribeEvent
        public static void onRegisterLayerDefinitions(EntityRenderersEvent.RegisterLayerDefinitions event)
        {
            // 错误生物不注册模型层：改用 Blockbench json 直渲（ErrorMobJsonRenderer），无需 bake LayerDefinition
            // 盖金蜗牛模型层定义
            event.registerLayerDefinition(GajinModel.LAYER_LOCATION, GajinModel::createBodyLayer);
            // 邪恶盖金不注册模型层：改用 Blockbench json 直渲（EvilGajinRenderer），无需 bake LayerDefinition
        }

        // 注意：这里**不注册**资源重载监听。
        //
        // 之前注册过一个，负责在资源重载后释放 GFBS 实例与资产缓存。它是错的，已移除：
        //   1. 没有调用 PreparationBarrier.wait(backgroundExecutor) —— 破坏了
        //      PreparableReloadListener 的时序契约，资源管理器会在「准备阶段」就进入应用阶段；
        //   2. 在游戏线程上 close() 所有 GFBS 实例，而 GFBS 的 close() 会触碰 GPU 缓存与
        //      GltfGpuCache 的内部 Map，与主线程正在迭代的 TextureManager 贴图表并发冲突；
        //   3. 实测症状：打开创造模式背包（CreativeModeInventoryScreen.init）时整段挂死
        //      69 分钟，退出时抛 java.util.ConcurrentModificationException
        //      at TextureManager.close(TextureManager.java:178)。
        //
        // GFBS 自己已经注册了 ResourceManagerReloadListener（ClientGltfModels 实现），
        // 资源重载时它会自行处理资产失效与 GPU 数据回收，CC_RC 不需要再插一手。
        // CC_RC 侧只需在世界卸载时释放实例（见 ClientWorldEvents）。
    }

    /**
     * 客户端世界退出时释放 GFBS 实例（GPU 缓冲绑定在世界 / 资源上，退出后必须收回）。
     *
     * 只挂在「世界卸载」这一个时机，因为那时渲染线程已停、不会与任何贴图 / 批次迭代并发。
     * 资源重载不在这里处理（见上面的说明）。
     */
    @Mod.EventBusSubscriber(modid = MODID, bus = Mod.EventBusSubscriber.Bus.FORGE, value = Dist.CLIENT)
    public static class ClientWorldEvents
    {
        @SubscribeEvent
        public static void onLevelUnload(net.minecraftforge.event.level.LevelEvent.Unload event)
        {
            if (event.getLevel().isClientSide()) {
                com.cc_rc.client.GfbsModels.release();
            }
        }
    }
}