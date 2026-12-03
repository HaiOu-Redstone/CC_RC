package com.cc_rc.block.graffiti;

import com.cc_rc.gui.GraffitiMenu;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.EntityBlock;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.DirectionProperty;
import net.minecraft.world.level.block.state.properties.IntegerProperty;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.VoxelShape;

/**
 * 涂鸦文字方块：贴附在支撑面上的透明方块，本身不渲染，文字由 {@link GraffitiBER} 绘制。
 *
 * 放置方式：
 *  - 手持编辑工具（edit_tool）右键任意实心面 → 在该面外侧放置本方块并立即打开编辑界面；
 *  - 也可以直接放置本方块的物品，再右键打开编辑界面。
 *
 * 12 个可放置方向：
 *  - FACING 为四个水平方向时贴在墙面上（占 4 个方向）；
 *  - FACING=UP 时贴在地面上方（文字朝上），FACING=DOWN 时贴在天花板下方（文字朝下），
 *    这两种情况再用 ROTATION（0~3）绕法线旋转 0°/90°/180°/270°，各占 4 个方向。
 *
 * 几何与海报一致：方块空间内只有贴附面 1 像素厚，碰撞箱只提供选中轮廓，
 * 支撑面被破坏时自动掉落。
 */
public class GraffitiBlock extends Block implements EntityBlock {
    /** 支撑面方向（即涂鸦正面朝向）：水平四向为墙面，UP 为地面，DOWN 为天花板。 */
    public static final DirectionProperty FACING = BlockStateProperties.FACING;
    /** 面内旋转（仅 UP / DOWN 使用）：0~3 分别对应 0°/90°/180°/270°。 */
    public static final IntegerProperty ROTATION = IntegerProperty.create("rotation", 0, 3);

    // 16x16x1 贴附盒：四面墙与海报 / 涂鸦形状一致；地面在上、天花板在下
    private static final VoxelShape SHAPE_NORTH = Block.box(0, 0, 15, 16, 16, 16);
    private static final VoxelShape SHAPE_SOUTH = Block.box(0, 0, 0, 16, 16, 1);
    private static final VoxelShape SHAPE_EAST = Block.box(0, 0, 0, 1, 16, 16);
    private static final VoxelShape SHAPE_WEST = Block.box(15, 0, 0, 16, 16, 16);
    private static final VoxelShape SHAPE_UP = Block.box(0, 0, 0, 16, 1, 16);
    private static final VoxelShape SHAPE_DOWN = Block.box(0, 15, 0, 16, 16, 16);

    public GraffitiBlock(Properties properties) {
        super(properties);
        this.registerDefaultState(this.stateDefinition.any()
                .setValue(FACING, Direction.NORTH)
                .setValue(ROTATION, 0));
    }

    @Override
    protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
        builder.add(FACING, ROTATION);
    }

    @Override
    public BlockState getStateForPlacement(BlockPlaceContext context) {
        // 任意面都可以放置：FACING = 点击面方向；地面 / 天花板再按玩家朝向决定面内旋转
        Direction dir = context.getClickedFace();
        return this.defaultBlockState()
                .setValue(FACING, dir)
                .setValue(ROTATION, placementRotation(context.getPlayer(), dir));
    }

    /**
     * 计算地面 / 天花板上的面内旋转（0~3）。
     *
     * 旋转 0 时基准方向为「向上 = 北」；这里把玩家的阅读方向作为期望的「向上」：
     *  - 地面：玩家低头看，画面上方 = 玩家视线方向；
     *  - 天花板：玩家抬头看，画面上方 = 玩家视线的反方向（朝自己这一侧）。
     * 换算成最近的 90° 整数倍后返回，保证放置后文字正对玩家、无需再调整。
     * 墙面不需要面内旋转，恒为 0。
     */
    public static int placementRotation(Player player, Direction face) {
        if (face.getAxis() != Direction.Axis.Y || player == null) {
            return 0;
        }
        // 面内基准轴（旋转 0）：
        //  - 地面（UP）：观者向右 = 东(+X)，向上 = 北(-Z)；
        //  - 天花板（DOWN）：观者从下抬头看，向右 = 西(-X)，向上 = 北(-Z)。
        float ux = face == Direction.UP ? 1.0F : -1.0F;
        float uz = 0.0F;
        float vx = 0.0F;
        float vz = -1.0F;

        Direction look = player.getDirection();
        float dx = look.getStepX();
        float dz = look.getStepZ();
        // 天花板：期望「向上」朝向玩家自己（与视线相反），否则抬头看会上下颠倒
        if (face == Direction.DOWN) {
            dx = -dx;
            dz = -dz;
        }
        // 解 V' = -U*sin + V*cos ≈ 期望的向上方向
        float cos = vx * dx + vz * dz;
        float sin = -(ux * dx + uz * dz);
        double theta = Math.atan2(sin, cos);
        int k = (int) Math.round(theta / (Math.PI / 2.0D));
        return ((k % 4) + 4) % 4;
    }

    @Override
    public boolean canSurvive(BlockState state, LevelReader level, BlockPos pos) {
        // 支撑面位于 FACING 反方向
        return level.getBlockState(pos.relative(state.getValue(FACING).getOpposite())).isSolid();
    }

    @Override
    public BlockState updateShape(BlockState state, Direction facing, BlockState facingState,
                                  LevelAccessor level, BlockPos pos, BlockPos facingPos) {
        // 支撑面消失 → 涂鸦方块一并掉落
        return facing.getOpposite() == state.getValue(FACING) && !state.canSurvive(level, pos)
                ? Blocks.AIR.defaultBlockState()
                : super.updateShape(state, facing, facingState, level, pos, facingPos);
    }

    @Override
    public VoxelShape getShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext context) {
        return switch (state.getValue(FACING)) {
            case NORTH -> SHAPE_NORTH;
            case SOUTH -> SHAPE_SOUTH;
            case EAST -> SHAPE_EAST;
            case WEST -> SHAPE_WEST;
            case UP -> SHAPE_UP;
            case DOWN -> SHAPE_DOWN;
        };
    }

    /** 方块本身不渲染（文字完全由 GraffitiBER 绘制）。 */
    @Override
    public RenderShape getRenderShape(BlockState state) {
        return RenderShape.INVISIBLE;
    }

    @Override
    public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
        return new GraffitiBlockEntity(pos, state);
    }

    /**
     * 右键打开文字编辑界面。
     * 编辑工具右键时 EditToolItem 对非 ITextDisplay 方块返回 PASS，
     * 因此也会走到这里，两种右键方式都能编辑。
     */
    @Override
    public InteractionResult use(BlockState state, Level level, BlockPos pos, Player player,
                                 InteractionHand hand, BlockHitResult hit) {
        if (player.isShiftKeyDown()) {
            return InteractionResult.PASS;
        }
        if (!level.isClientSide && player instanceof ServerPlayer serverPlayer
                && level.getBlockEntity(pos) instanceof GraffitiBlockEntity be) {
            GraffitiMenu.open(serverPlayer, be);
        }
        return InteractionResult.sidedSuccess(level.isClientSide);
    }
}
