package com.cc_rc.block.graffiti;

import com.cc_rc.ModItems;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
import net.minecraft.client.renderer.blockentity.BlockEntityRendererProvider;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.block.state.BlockState;
import org.joml.Matrix4f;

/**
 * 涂鸦文字渲染器：把方块实体里的文字直接绘制到支撑面上。
 *
 * 用一组正交基描述绘制平面（U = 观者向右、V = 观者向上、N = 指向观者的法线），
 * 支持 6 个朝向 + 地面 / 天花板的面内旋转：
 *  - 墙面：U 水平、V 竖直向上，文字保持直立；
 *  - 地面（UP）：U 向东、V 向北，文字平铺在地面上；
 *  - 天花板（DOWN）：U 向西、V 向北，文字平铺在天花板下方（从下往上看可正常阅读）；
 *  - ROTATION（0~3）让 U / V 绕 N 再旋转 0°/90°/180°/270°。
 *
 * 文字自锚点（观者视角左上角）向右、向下排列：
 *  - 每字体像素对应的世界长度 = scale / font.lineHeight（scale = 行高，单位格）；
 *  - dx 沿观者向右偏移、dy 沿向上偏移（单位格，可负）。
 *
 * 手持编辑工具时，在未偏移的平面上绘制 1x1 半透明物品图标，
 * 标记这个透明方块本体的位置（与海报手持物品时的幽灵标记一致）。
 */
public class GraffitiBER implements BlockEntityRenderer<GraffitiBlockEntity> {

    /** 文字 / 幽灵标记离支撑面的距离（格）：1 像素，避免与支撑方块表面 z-fighting。 */
    private static final float WALL_GAP = 1.0F / 16.0F;
    /** 文字沿外法线的额外外推（格），避免与幽灵标记共面。 */
    private static final float TEXT_OUTSET = 0.01F;
    /** 全亮光照：暗处文字也应保持所选颜色（与海报/控制台做法一致）。 */
    private static final int PACKED_LIGHT = 0xF000F0;
    /** 幽灵标记贴图：本方块物品图标。 */
    private static final ResourceLocation GHOST_TEXTURE =
            new ResourceLocation("cc_rc", "textures/item/graffiti.png");

    public GraffitiBER(BlockEntityRendererProvider.Context context) {
    }

    @Override
    public void render(GraffitiBlockEntity be, float partialTick, PoseStack poseStack,
                       MultiBufferSource bufferSource, int packedLight, int packedOverlay) {
        BlockState state = be.getBlockState();
        if (!(state.getBlock() instanceof GraffitiBlock)) {
            return;
        }
        Direction facing = state.getValue(GraffitiBlock.FACING);
        int rotation = state.getValue(GraffitiBlock.ROTATION);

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

        // 观者视角左上角锚点 = 中心 - U/2 + V/2
        float ax = cx - urx * 0.5F + vrx * 0.5F;
        float ay = cy - ury * 0.5F + vry * 0.5F;
        float az = cz - urz * 0.5F + vrz * 0.5F;

        Component text = be.toComponent();
        if (!text.getString().isEmpty()) {
            drawText(be, text, poseStack, bufferSource, ax, ay, az,
                    urx, ury, urz, vrx, vry, vrz, nx, ny, nz);
        }

        // 手持编辑工具时，用半透明物品图标标记方块本体所在的 1x1 面
        if (isHoldingEditTool()) {
            drawGhost(bufferSource.getBuffer(RenderType.entityTranslucent(GHOST_TEXTURE)),
                    poseStack.last().pose(), cx, cy, cz,
                    urx, ury, urz, vrx, vry, vrz, nx, ny, nz);
        }
    }

    /**
     * 在绘制平面上绘制文字：用仿射矩阵把「字体像素」映射到世界（与 ConsoleBusBER 的方式一致）。
     * 字体坐标 y 轴向下，因此竖直基向量取负。
     */
    private static void drawText(GraffitiBlockEntity be, Component text, PoseStack poseStack,
                                 MultiBufferSource bufferSource, float ax, float ay, float az,
                                 float ux, float uy, float uz, float vx, float vy, float vz,
                                 float nx, float ny, float nz) {
        Font font = Minecraft.getInstance().font;
        // 每字体像素对应的世界长度：行高（格）/ 字体行高（像素）
        float perFontPixel = be.getScale() / Math.max(1, font.lineHeight);

        // 起点 = 锚点 + dx（沿观者向右）+ dy（向上），再沿法线外推避免深度冲突
        float startX = ax + ux * be.getDx() + vx * be.getDy() + nx * TEXT_OUTSET;
        float startY = ay + uy * be.getDx() + vy * be.getDy() + ny * TEXT_OUTSET;
        float startZ = az + uz * be.getDx() + vz * be.getDy() + nz * TEXT_OUTSET;

        Matrix4f local = new Matrix4f(
                ux * perFontPixel, uy * perFontPixel, uz * perFontPixel, 0.0F,   // 第 1 列：向右
                -vx * perFontPixel, -vy * perFontPixel, -vz * perFontPixel, 0.0F, // 第 2 列：向下
                nx * perFontPixel, ny * perFontPixel, nz * perFontPixel, 0.0F,   // 第 3 列：法线
                startX, startY, startZ, 1.0F);                                   // 第 4 列：平移
        Matrix4f matrix = new Matrix4f(poseStack.last().pose()).mul(local);

        // 颜色补上不透明 alpha（Font 顶点色为 ARGB）
        int color = 0xFF000000 | (be.getColor() & 0xFFFFFF);
        font.drawInBatch(text, 0.0F, 0.0F, color, false, matrix, bufferSource,
                Font.DisplayMode.POLYGON_OFFSET, 0, PACKED_LIGHT);
    }

    /** 本地玩家主手/副手是否拿着编辑工具（决定是否绘制方块本体标记）。 */
    private static boolean isHoldingEditTool() {
        Player player = Minecraft.getInstance().player;
        if (player == null) {
            return false;
        }
        return player.getMainHandItem().is(ModItems.EDIT_TOOL.get())
                || player.getOffhandItem().is(ModItems.EDIT_TOOL.get());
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
