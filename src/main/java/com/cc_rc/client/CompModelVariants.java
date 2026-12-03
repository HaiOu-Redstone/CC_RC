package com.cc_rc.client;

import com.cc_rc.block.console.ConsoleBusBlockEntity.CompEntry;
import com.cc_rc.block.console.ConsoleCompType;

/**
 * 组件「模型变体」解析：把组件状态翻译成 OBJ 资源后缀。
 *
 * <b>与内置渲染器的映射必须逐条一致。</b>内置路径的同一个映射写在
 * {@code ConsoleBusBER#meshFor(CompEntry, long)} 里，两处任何一处改动都必须同步另一处，
 * 否则接管路径与回退路径会在同一状态下取到不同的模型（表现为开关「档位错乱」）。
 *
 * 后缀语义（与 {@code ConsoleCompModels.get(type, ...)} 的重载一一对应）：
 * <ul>
 *   <li>{@code ""}　　　基础模型 {@code <modelId>_surface.obj}</li>
 *   <li>{@code "_close"} 关状态模型 {@code <modelId>_close_surface.obj}</li>
 *   <li>{@code "_1"}… 　数值变体 {@code <modelId>_<n>_surface.obj}</li>
 * </ul>
 */
public final class CompModelVariants {

    private CompModelVariants() {
    }

    /** 组件当前应使用的变体后缀（空串表示基础模型）。 */
    public static String suffixFor(CompEntry comp, long gameTime) {
        ConsoleCompType type = comp.type;

        if (type == ConsoleCompType.BUTTON_S) {
            // 0 = 合盖、1 = 开盖、2 = 开盖且按钮按下（按下状态已烘焙在模型里）
            int variant = comp.state == CompEntry.OPEN_COVER ? 1
                    : (comp.isKeypadPressed(gameTime) ? 2 : 0);
            return variant == 0 ? "" : "_" + variant;
        }
        if (type == ConsoleCompType.SWITCH_K) {
            // 钥匙开关：无钥匙=0、有钥匙=2；开状态再 +1
            int variant = (comp.hasKey ? 2 : 0) + (comp.state != 0L ? 1 : 0);
            return variant == 0 ? "" : "_" + variant;
        }
        if (type == ConsoleCompType.ALARM) {
            // 0/1 = 灯灭/灯亮，+2 = 静音按钮按下，+4 = 重置按钮按下；
            // 报警中未静音时灯闪烁（每 10 tick 切换一次）
            boolean active = comp.state != 0L;
            boolean lampOn = active && (comp.muted || (gameTime / 10L) % 2L == 0L);
            boolean pressedA = comp.pressButton == 1 && gameTime < comp.pressUntil;
            boolean pressedB = comp.pressButton == 2 && gameTime < comp.pressUntil;
            int variant = (lampOn ? 1 : 0) + (pressedA ? 2 : 0) + (pressedB ? 4 : 0);
            return variant == 0 ? "" : "_" + variant;
        }
        if (type == ConsoleCompType.T_LEVER || type == ConsoleCompType.T_SWITCH) {
            // 三状态组件的模型档位与逻辑档位相反（模型 0 档是左 + 绿灯）
            long variant = 2L - Math.max(0L, Math.min(2L, comp.state));
            return variant == 0L ? "" : "_" + variant;
        }
        if (type.isThreeState()) {
            long variant = Math.max(0L, Math.min(2L, comp.state));
            return variant == 0L ? "" : "_" + variant;
        }
        if (type == ConsoleCompType.LAMP_D) {
            return comp.state != 0L ? "_1" : "";
        }
        if (type == ConsoleCompType.SYNCHROSCOPE) {
            // state 1 = 灯亮（基础模型），0 = 灯灭（变体 1）
            return comp.state != 0L ? "" : "_1";
        }
        boolean closed = comp.state == 0L
                && (type == ConsoleCompType.KNOB_SWITCH
                || type == ConsoleCompType.LEVER_SWITCH
                || type == ConsoleCompType.LEVER_F);
        return closed ? "_close" : "";
    }

    /**
     * 按变体后缀取内置解析结果（只用于拿包围盒 minX/centerY/centerZ 做对齐，
     * 几何本身由 GFBS 渲染）。与 {@code ConsoleBusBER#meshFor} 取到的是同一份 ObjMesh。
     */
    public static ConsoleCompModels.ObjMesh meshOf(CompEntry comp, String suffix) {
        if (suffix == null || suffix.isEmpty()) {
            return ConsoleCompModels.get(comp.type);
        }
        if ("_close".equals(suffix)) {
            return ConsoleCompModels.get(comp.type, true);
        }
        if (suffix.charAt(0) == '_') {
            try {
                return ConsoleCompModels.get(comp.type, Integer.parseInt(suffix.substring(1)));
            } catch (NumberFormatException ignored) {
                return ConsoleCompModels.get(comp.type);
            }
        }
        return ConsoleCompModels.get(comp.type);
    }
}
