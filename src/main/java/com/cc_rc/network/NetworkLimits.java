package com.cc_rc.network;

/**
 * 网络包服务端校验用的距离与长度阈值常量。
 *
 * 集中管理各数据包 handle 中的距离平方阈值，避免散落的魔法数字；
 * 仅为常量抽取，不改变任何既有校验语义。
 */
public final class NetworkLimits {

    /** 8 格：组件/变量/文字/程序等界面写入的距离平方阈值。 */
    public static final double INTERACT_DISTANCE_SQ = 64.0D;

    /** 10 格：绘图图形编辑的距离平方阈值。 */
    public static final double DRAW_DISTANCE_SQ = 100.0D;

    /** 16 格：整柜配置上传的距离平方阈值。 */
    public static final double STRUCTURE_DISTANCE_SQ = 256.0D;

    /** 表面文字最大字符数（与界面输入框限制一致）。 */
    public static final int MAX_SURFACE_TEXT = 128;

    /** 工具类，禁止实例化。 */
    private NetworkLimits() {
    }
}
