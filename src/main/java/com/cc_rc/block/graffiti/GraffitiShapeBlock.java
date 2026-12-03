package com.cc_rc.block.graffiti;

import com.cc_rc.gui.GraffitiShapeMenu;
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
 * 涂鸦形状方块：贴附在支撑面上的透明方块，本身不渲染，图案由 {@link GraffitiShapeBER} 绘制。
 *
 * 放置方式：
 *  - 手持画图工具（draw_tool）右键任意实心面 → 在该面外侧放置本方块并立即打开图案设置界面；
 *  - 也可以直接放置本方块的物品，再右键打开设置界面。
 *
 * 12 个可放置方向与涂鸦文字一致：
 *  - FACING 为四个水平方向时贴在墙面上（4 个方向）；
 *  - FACING=UP / DOWN 时分别贴在地面上方 / 天花板下方，再用 ROTATION（0~3）
 *    绕法线旋转 0°/90°/180°/270°，各 4 个方向。
 *
 * 几何与海报 / 涂鸦文字一致：方块空间内只有贴附面 1 像素厚，无碰撞，
 * 仅提供选中轮廓，支撑面被破坏时自动掉落。
 */
public class GraffitiShapeBlock extends Block implements EntityBlock {
    /** 支撑面方向（即图案正面朝向）：水平四向为墙面，UP 为地面，DOWN 为天花板。 */
    public static final DirectionProperty FACING = BlockStateProperties.FACING;
    /** 面内旋转（仅 UP / DOWN 使用）：0~3 分别对应 0°/90°/180°/270°。 */
    public static final IntegerProperty ROTATION = IntegerProperty.create("rotation", 0, 3);

    // 与海报 / 涂鸦文字相同的 16x16x1 贴附盒；地面在上、天花板在下
    private static final VoxelShape SHAPE_NORTH = Block.box(0, 0, 15, 16, 16, 16);
    private static final VoxelShape SHAPE_SOUTH = Block.box(0, 0, 0, 16, 16, 1);
    private static final VoxelShape SHAPE_EAST = Block.box(0, 0, 0, 1, 16, 16);
    private static final VoxelShape SHAPE_WEST = Block.box(15, 0, 0, 16, 16, 16);
    private static final VoxelShape SHAPE_UP = Block.box(0, 0, 0, 16, 1, 16);
    private static final VoxelShape SHAPE_DOWN = Block.box(0, 15, 0, 16, 16, 16);

    public GraffitiShapeBlock(Properties properties) {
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
                .setValue(ROTATION, GraffitiBlock.placementRotation(context.getPlayer(), dir));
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

    /** 方块本身不渲染（图案完全由 GraffitiShapeBER 绘制）。 */
    @Override
    public RenderShape getRenderShape(BlockState state) {
        return RenderShape.INVISIBLE;
    }

    @Override
    public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
        return new GraffitiShapeBlockEntity(pos, state);
    }

    /** 右键打开图案设置界面（画图工具右键同样会走到这里）。 */
    @Override
    public InteractionResult use(BlockState state, Level level, BlockPos pos, Player player,
                                 InteractionHand hand, BlockHitResult hit) {
        if (player.isShiftKeyDown()) {
            return InteractionResult.PASS;
        }
        if (!level.isClientSide && player instanceof ServerPlayer serverPlayer
                && level.getBlockEntity(pos) instanceof GraffitiShapeBlockEntity be) {
            GraffitiShapeMenu.open(serverPlayer, be);
        }
        return InteractionResult.sidedSuccess(level.isClientSide);
    }
}
