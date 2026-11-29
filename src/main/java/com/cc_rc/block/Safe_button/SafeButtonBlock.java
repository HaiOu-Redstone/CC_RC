package com.cc_rc.block.Safe_button;

import com.cc_rc.Config;
import com.cc_rc.block.console_panel.ConsolePanelBlock;
import com.cc_rc.block.console_panel.ConsolePanelBlockEntity;
import com.cc_rc.block.console_panel.TimerExpiredHandler;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.RandomSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.IntegerProperty;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.server.level.ServerLevel;

/**
 * 安全按钮方块
 * 继承 ConsolePanelBlock 复用放置逻辑、碰撞箱和文字显示
 * 实现 TimerExpiredHandler：倒计时归零由本方块自身的 tick() 心跳链触发并回调 onTimerExpired()
 * 3个状态：
 *   状态1（初始）：无信号，潜行+右键→状态2（活板门开）
 *   状态2：无信号，右键→状态3（按钮按下），潜行+右键→状态1（活板门关）
 *         200tick无操作→自动变回状态1（活板门关）
 *   状态3：信号15，20tick后→状态2（按钮弹起），重新计时200tick
 */
public class SafeButtonBlock extends ConsolePanelBlock implements TimerExpiredHandler {
    public static final IntegerProperty STAGE = IntegerProperty.create("stage", 1, 3);

    public SafeButtonBlock(Properties properties) {
        super(properties);
        this.registerDefaultState(this.defaultBlockState().setValue(STAGE, 1));
    }

    @Override
    protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
        builder.add(FACING, FACE, STAGE);
    }

    @Override
    public InteractionResult use(BlockState state, Level level, BlockPos pos, Player player, InteractionHand hand, BlockHitResult hit) {
        // 手持染料右键 → 优先染色面板文字（不影响安全按钮状态机功能）
        if (ConsolePanelBlock.handleDyeInteraction(level, pos, player, hand)) {
            return InteractionResult.sidedSuccess(level.isClientSide);
        }
        if (level.isClientSide) return InteractionResult.SUCCESS;

        int stage = state.getValue(STAGE);
        boolean sneaking = player.isShiftKeyDown();

        if (sneaking) {
            if (stage == 1) {
                transitionToStage2(state, level, pos);
            } else if (stage == 2) {
                transitionToStage1(state, level, pos);
            }
        } else {
            if (stage == 2) {
                transitionToStage3(state, level, pos);
            }
        }
        return InteractionResult.CONSUME;
    }

    private void transitionToStage1(BlockState state, Level level, BlockPos pos) {
        BlockState next = state.setValue(STAGE, 1);
        level.setBlock(pos, next, 3);
        level.playSound(null, pos, SoundEvents.WOODEN_TRAPDOOR_CLOSE, SoundSource.BLOCKS, 0.3F, 0.7F);
        updateNeighbours(next, level, pos);
        if (level.getBlockEntity(pos) instanceof ConsolePanelBlockEntity be) {
            // 取消计时（同时清掉旧的 ticksRemaining，避免读档后残留）
            be.setTicksRemaining(0);
            be.setTimerDeadline(0L);
        }
    }

    private void transitionToStage2(BlockState state, Level level, BlockPos pos) {
        BlockState next = state.setValue(STAGE, 2);
        level.setBlock(pos, next, 3);
        level.playSound(null, pos, SoundEvents.WOODEN_TRAPDOOR_OPEN, SoundSource.BLOCKS, 0.3F, 0.7F);
        updateNeighbours(next, level, pos);
        setTimer(level, pos, Config.getTimeoutTicks());
    }

    private void transitionToStage3(BlockState state, Level level, BlockPos pos) {
        BlockState next = state.setValue(STAGE, 3);
        level.setBlock(pos, next, 3);
        level.playSound(null, pos, SoundEvents.STONE_BUTTON_CLICK_ON, SoundSource.BLOCKS, 0.3F, 0.6F);
        updateNeighbours(next, level, pos);
        setTimer(level, pos, Config.getSignalTicks());
    }

    /**
     * 设置倒计时：记录「绝对到点时间」并安排一次 tick。
     *
     * 不能再用 1-tick 自调度链递减：scheduled tick 不随区块保存，倒计时中途
     * 卸载区块会让状态机永久卡在 stage 2/3。绝对时间由方块实体持久化，
     * 重载后由 ConsolePanelBlockEntity#setLevel 重新排 tick 继续。
     */
    private void setTimer(Level level, BlockPos pos, int ticks) {
        if (level.getBlockEntity(pos) instanceof ConsolePanelBlockEntity be) {
            be.setTimerDeadline(level.getGameTime() + ticks);
        }
        level.scheduleTick(pos, this, ticks);
    }

    @Override
    public void tick(BlockState state, ServerLevel level, BlockPos pos, RandomSource random) {
        // 参数已是 ServerLevel，无需再判断 isClientSide
        if (!(level.getBlockEntity(pos) instanceof ConsolePanelBlockEntity be)) return;

        long deadline = be.getTimerDeadline();
        if (deadline <= 0L) return;
        long remaining = deadline - level.getGameTime();
        if (remaining > 0L) {
            // 区块中途重载后走到这里：按剩余时间重新排期
            level.scheduleTick(pos, this, (int) Math.min(Integer.MAX_VALUE, remaining));
            return;
        }
        be.setTimerDeadline(0L);
        onTimerExpired(state, level, pos);
    }

    @Override
    public void onTimerExpired(BlockState state, Level level, BlockPos pos) {
        int stage = state.getValue(STAGE);
        if (stage == 2) {
            transitionToStage1(state, level, pos);
        } else if (stage == 3) {
            BlockState next = state.setValue(STAGE, 2);
            level.setBlock(pos, next, 3);
            level.playSound(null, pos, SoundEvents.STONE_BUTTON_CLICK_OFF, SoundSource.BLOCKS, 0.3F, 0.5F);
            updateNeighbours(next, level, pos);
            setTimer(level, pos, Config.getTimeoutTicks());
        }
    }

    private void updateNeighbours(BlockState state, Level level, BlockPos pos) {
        // LeverBlock字节码金标准：第二次刷新 pos.relative(getConnectedDirection(state).getOpposite())
        Direction dir = getConnectedDirection(state);
        level.updateNeighborsAt(pos, this);
        level.updateNeighborsAt(pos.relative(dir.getOpposite()), this);
    }

    /**
     * 原版 FaceAttachedHorizontalDirectionalBlock#getConnectedDirection 字节级真值表：
     * FLOOR   → UP
     * CEILING → DOWN
     * WALL    → FACING 本身
     */
    public static Direction getConnectedDirection(BlockState state) {
        return switch (state.getValue(FACE)) {
            case FLOOR -> Direction.UP;
            case CEILING -> Direction.DOWN;
            case WALL -> state.getValue(FACING);
        };
    }

    @Override
    public int getSignal(BlockState state, BlockGetter level, BlockPos pos, Direction direction) {
        // 原版ButtonBlock：弱信号全方向=15（侧邻红石线直接亮）
        return state.getValue(STAGE) == 3 ? 15 : 0;
    }

    @Override
    public int getDirectSignal(BlockState state, BlockGetter level, BlockPos pos, Direction direction) {
        return state.getValue(STAGE) == 3 && getConnectedDirection(state) == direction ? 15 : 0;
    }

    @Override
    public boolean isSignalSource(BlockState state) {
        return true;
    }

    @Override
    public void onRemove(BlockState state, Level level, BlockPos pos, BlockState newState, boolean isMoving) {
        if (!isMoving && !state.is(newState.getBlock())) {
            if (state.getValue(STAGE) == 3) {
                updateNeighbours(state, level, pos);
            }
            super.onRemove(state, level, pos, newState, isMoving);
        }
    }
}
