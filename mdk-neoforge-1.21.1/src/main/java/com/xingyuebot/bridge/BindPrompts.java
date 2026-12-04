package com.xingyuebot.bridge;

import com.xingyuebot.Config;

/**
 * 绑定验证提示的统一渲染。
 *
 * 为什么单独抽一个类：同一批文案要同时被 QQ 侧（ChatBridge）和游戏内（ModCommands）用到，
 * 两边各拼一份字符串的话，后台改了模板但某一侧没生效，排查起来非常费劲。
 * 这里把占位符替换收在一处，两边只传参数。
 *
 * 占位符：
 *   {code}    验证码
 *   {player}  游戏ID
 *   {qq}      QQ 号 / openid
 *   {confirm} 确认指令（游戏内是 /xingyue confirm，QQ 是 <前缀>confirm）
 *   {prefix}  指令前缀
 *   {at}      @提醒（QQ 侧才有意义）
 */
public final class BindPrompts {

    private BindPrompts() {}

    /** 游戏内确认指令：/xingyue confirm */
    private static final String GAME_CONFIRM_CMD = "/xingyue confirm";

    private static String render(String tpl, String code, String player, String qq, String at, boolean gameSide) {
        if (tpl == null || tpl.isEmpty()) return "";
        String prefix = Config.commandPrefix == null ? "/" : Config.commandPrefix;
        String confirm = gameSide ? GAME_CONFIRM_CMD : prefix + "confirm";
        return tpl
                .replace("{code}", code == null ? "" : code)
                .replace("{player}", player == null ? "" : player)
                .replace("{qq}", qq == null ? "" : qq)
                .replace("{confirm}", confirm)
                .replace("{prefix}", prefix)
                .replace("{at}", at == null ? "" : at);
    }

    /** 游戏内：QQ 发起绑定后，发给被绑定玩家的验证码提示 */
    public static String codeGame(String code, String player) {
        return render(Config.bindCodeGame, code, player, null, null, true);
    }

    /** 游戏内：玩家自己发起绑定后的回复 */
    public static String askGame(String code, String player) {
        return render(Config.bindAskGame, code, player, null, null, true);
    }

    /** 游戏内：绑定成功 */
    public static String successGame(String player, String qq) {
        return render(Config.bindSuccessGame, null, player, qq, null, true);
    }

    /** QQ：发起绑定后回复「验证码已私信给玩家」 */
    public static String askQQ(String player, String qq) {
        return render(Config.bindAskQQ, null, player, qq, null, false);
    }

    /**
     * QQ：游戏内发起绑定后，发到群里的带验证码提示。
     * at 由调用方按当前机器人模式生成（NapCat 用 CQ 码 @，官方 API 用 &lt;@!openid&gt;）。
     */
    public static String codeQQ(String code, String player, String at) {
        return render(Config.bindCodeQQ, code, player, null, at, false);
    }

    /** QQ：绑定成功 */
    public static String successQQ(String player, String qq) {
        return render(Config.bindSuccessQQ, null, player, qq, null, false);
    }

    /** 游戏内：登录时推送的绑定教程（多行，留空则不显示） */
    public static String tutorialGame(String player) {
        return render(Config.bindTutorialGame, null, player, null, null, true);
    }

    /** 游戏内：左下角（动作栏）常驻提示（留空则不显示） */
    public static String actionbarGame(String player) {
        return render(Config.bindActionbarGame, null, player, null, null, true);
    }
}
