package com.cc_rc.block.graffiti;

import com.cc_rc.ModItems;
import com.cc_rc.block.console.ConsoleDrawRenderer;
import com.cc_rc.block.console.draw.ConsoleShape;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
import net.minecraft.client.renderer.blockentity.BlockEntityRendererProvider;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.core.Direction;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.block.state.BlockState;
import org.joml.Matrix4f;

/**
 * 涂鸦形状渲染器：把方块实体里的单个图案直接绘制到支撑面上。
 *
 * 用一组正交基描述绘制平面（U = 观者向右、V = 观者向上、N = 指向观者的法线），
 * 支持 6 个朝向 + 地面 / 天花板的面内旋转：
 *  - 墙面：U 水平、V 竖直向上；
 *  - 地面（UP）：U 向东、V 向北；天花板（DOWN）：U 向西、V 向北；
 *  - ROTATION（0~3）让 U / V 绕 N 再旋转 0°/90°/180°/270°。
 *
 * 像素坐标系 1 像素 = 1/16 格：
 *  - dx 沿观者向右偏移、dy 沿向上偏移（单位格）；
 *  - rotation 在像素平面内绕图案中心旋转（单位度），对所有图形类型生效。
 *
 * 图形本身的绘制直接复用控制柜表面画图的 {@link ConsoleDrawRenderer}，
 * 因此预设图案的染色 / 旋转以及矩形 / 线段的顶点生成逻辑与画图工具完全一致。
 *
 * 手持画图工具时，在方块本体所在的 1x1 面上绘制半透明物品图标作为幽灵标记。
 */
public class GraffitiShapeBER implements BlockEntityRenderer<GraffitiShapeBlockEntity> {

    /** 图案离支撑面的距离（格）：1 像素，避免与支撑方块表面 z-fighting。 */
    private static final float WALL_GAP = 1.0F / 16.0F;
    /** 图案沿外法线的额外外推（格），避免与幽灵标记共面。 */
    private static final float SHAPE_OUTSET = 0.01F;
    /** 全亮光照：暗处图案也应保持所选颜色。 */
    private static final int PACKED_LIGHT = 0xF000F0;
    /** 幽灵标记贴图：本方块物品图标。 */
    private static final ResourceLocation GHOST_TEXTURE =
            new ResourceLocation("cc_rc", "textures/item/graffiti_shape.png");

    public GraffitiShapeBER(BlockEntityRendererProvider.Context context) {
    }

    @Override
    public void render(GraffitiShapeBlockEntity be, float partialTick, PoseStack poseStack,
                       MultiBufferSource bufferSource, int packedLight, int packedOverlay) {
        BlockState state = be.getBlockState();
        if (!(state.getBlock() instanceof GraffitiShapeBlock)) {
            return;
        }
        Direction facing = state.getValue(GraffitiShapeBlock.FACING);
        int rotation = state.getValue(GraffitiShapeBlock.ROTATION);

        // 基准正交基（旋转前）：U = 观者向右，V = 观者向上，N = 指向观者
        float ux;
        float uy;
        float uz;
        float vx;
        float vy;
        float vz;
        float nx;
        float ny;
        float nz;
        switch (facing) {
            case NORTH -> {
                ux = -1.0F; uy = 0.0F; uz = 0.0F;
                vx = 0.0F; vy = 1.0F; vz = 0.0F;
                nx = 0.0F; ny = 0.0F; nz = -1.0F;
            }
            case SOUTH -> {
                ux = 1.0F; uy = 0.0F; uz = 0.0F;
                vx = 0.0F; vy = 1.0F; vz = 0.0F;
                nx = 0.0F; ny = 0.0F; nz = 1.0F;
            }
            case EAST -> {
                ux = 0.0F; uy = 0.0F; uz = -1.0F;
                vx = 0.0F; vy = 1.0F; vz = 0.0F;
                nx = 1.0F; ny = 0.0F; nz = 0.0F;
            }
            case WEST -> {
                ux = 0.0F; uy = 0.0F; uz = 1.0F;
                vx = 0.0F; vy = 1.0F; vz = 0.0F;
                nx = -1.0F; ny = 0.0F; nz = 0.0F;
            }
            case UP -> {
                ux = 1.0F; uy = 0.0F; uz = 0.0F;
                vx = 0.0F; vy = 0.0F; vz = -1.0F;
                nx = 0.0F; ny = 1.0F; nz = 0.0F;
            }
            default -> {   // DOWN
                ux = -1.0F; uy = 0.0F; uz = 0.0F;
                vx = 0.0F; vy = 0.0F; vz = -1.0F;
                nx = 0.0F; ny = -1.0F; nz = 0.0F;
            }
        }
        // 面内旋转：U' = U*cos + V*sin，V' = V*cos - U*sin（保持 U'×V' = N）
        float theta = rotation * (float) (Math.PI / 2.0D);
        float cos = (float) Math.cos(theta);
        float sin = (float) Math.sin(theta);
        float urx = ux * cos + vx * sin;
        float ury = uy * cos + vy * sin;
        float urz = uz * cos + vz * sin;
        float vrx = vx * cos - ux * sin;
        float vry = vy * cos - uy * sin;
        float vrz = vz * cos - uz * sin;

        // 绘制平面中心：方块中心沿法线向外移 (WALL_GAP - 0.5)，即距支撑面 1 像素
        float cx = 0.5F + nx * (WALL_GAP - 0.5F);
        float cy = 0.5F + ny * (WALL_GAP - 0.5F);
        float cz = 0.5F + nz * (WALL_GAP - 0.5F);

        ConsoleShape shape = be.toShape();
        drawShape(be, shape, poseStack, bufferSource, cx, cy, cz,
                urx, ury, urz, vrx, vry, vrz, nx, ny, nz);

        // 手持画图工具时，用半透明物品图标标记方块本体所在的 1x1 面
        if (isHoldingDrawTool()) {
            drawGhost(bufferSource.getBuffer(RenderType.entityTranslucent(GHOST_TEXTURE)),
                    poseStack.last().pose(), cx, cy, cz,
                    urx, ury, urz, vrx, vry, vrz, nx, ny, nz);
        }
    }

    /** 构造像素坐标系并绘制单个图形。 */
    private static void drawShape(GraffitiShapeBlockEntity be, ConsoleShape shape,
                                  PoseStack poseStack, MultiBufferSource bufferSource,
                                  float cx, float cy, float cz,
                                  float ux, float uy, float uz, float vx, float vy, float vz,
                                  float nx, float ny, float nz) {
        float radians = (float) Math.toRadians(be.getRotation());
        float cos = (float) Math.cos(radians);
        float sin = (float) Math.sin(radians);

        // 像素原点 = 平面中心 + dx（向右）+ dy（向上），再沿法线外推
        float ox = cx + ux * be.getDx() + vx * be.getDy() + nx * SHAPE_OUTSET;
        float oy = cy + uy * be.getDx() + vy * be.getDy() + ny * SHAPE_OUTSET;
        float oz = cz + uz * be.getDx() + vz * be.getDy() + nz * SHAPE_OUTSET;

        // 第 1 列：像素 U 轴（面内旋转后再绕中心旋转）；第 2 列：像素 V 轴；第 3 列：法线
        Matrix4f local = new Matrix4f(
                (ux * cos + vx * sin) / 16.0F, (uy * cos + vy * sin) / 16.0F,
                (uz * cos + vz * sin) / 16.0F, 0.0F,
                (vx * cos - ux * sin) / 16.0F, (vy * cos - uy * sin) / 16.0F,
                (vz * cos - uz * sin) / 16.0F, 0.0F,
                nx / 16.0F, ny / 16.0F, nz / 16.0F, 0.0F,
                ox, oy, oz, 1.0F);
        Matrix4f matrix = new Matrix4f(poseStack.last().pose()).mul(local);
        ConsoleDrawRenderer.renderShape(shape, matrix, bufferSource);
    }

    /** 本地玩家主手/副手是否拿着画图工具（决定是否绘制方块本体标记）。 */
    private static boolean isHoldingDrawTool() {
        Player player = Minecraft.getInstance().player;
        if (player == null) {
            return false;
        }
        return player.getMainHandItem().is(ModItems.DRAW_TOOL.get())
                || player.getOffhandItem().is(ModItems.DRAW_TOOL.get());
    }

    /** 在绘制平面上画一个 1x1 的半透明物品图标，标记透明方块本体的位置（全亮，暗处也可见）。 */
    private static void drawGhost(VertexConsumer vc, Matrix4f mat,
                                  float cx, float cy, float cz,
                                  float ux, float uy, float uz, float vx, float vy, float vz,
                                  float nx, float ny, float nz) {
        // 四角：左上、左下、右下、右上（从观者侧看逆时针）
        float tlx = cx - ux * 0.5F + vx * 0.5F;
        float tly = cy - uy * 0.5F + vy * 0.5F;
        float tlz = cz - uz * 0.5F + vz * 0.5F;
        float blx = cx - ux * 0.5F - vx * 0.5F;
        float bly = cy - uy * 0.5F - vy * 0.5F;
        float blz = cz - uz * 0.5F - vz * 0.5F;
        float brx = cx + ux * 0.5F - vx * 0.5F;
        float bry = cy + uy * 0.5F - vy * 0.5F;
        float brz = cz + uz * 0.5F - vz * 0.5F;
        float trx = cx + ux * 0.5F + vx * 0.5F;
        float try_ = cy + uy * 0.5F + vy * 0.5F;
        float trz = cz + uz * 0.5F + vz * 0.5F;
        int alpha = 110;
        vc.vertex(mat, tlx, tly, tlz).color(255, 255, 255, alpha).uv(0.0F, 0.0F)
                .overlayCoords(OverlayTexture.NO_OVERLAY).uv2(PACKED_LIGHT)
                .normal(nx, ny, nz).endVertex();
        vc.vertex(mat, blx, bly, blz).color(255, 255, 255, alpha).uv(0.0F, 1.0F)
                .overlayCoords(OverlayTexture.NO_OVERLAY).uv2(PACKED_LIGHT)
                .normal(nx, ny, nz).endVertex();
        vc.vertex(mat, brx, bry, brz).color(255, 255, 255, alpha).uv(1.0F, 1.0F)
                .overlayCoords(OverlayTexture.NO_OVERLAY).uv2(PACKED_LIGHT)
                .normal(nx, ny, nz).endVertex();
        vc.vertex(mat, trx, try_, trz).color(255, 255, 255, alpha).uv(1.0F, 0.0F)
                .overlayCoords(OverlayTexture.NO_OVERLAY).uv2(PACKED_LIGHT)
                .normal(nx, ny, nz).endVertex();
    }
}
