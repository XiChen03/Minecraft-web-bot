package com.xingyuebot.command;

import com.mojang.brigadier.Command;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.xingyuebot.Config;
import com.xingyuebot.XingyueBot;
import com.xingyuebot.bridge.BindEnforcer;
import com.xingyuebot.bridge.BindManager;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.event.RegisterCommandsEvent;

public class ModCommands {

    @SubscribeEvent
    public static void onRegisterCommands(RegisterCommandsEvent event) {
        var dispatcher = event.getDispatcher();

        dispatcher.register(Commands.literal("xingyue")
                .then(Commands.literal("bind")
                        .then(Commands.argument("memberId", StringArgumentType.word())
                                .executes(ctx -> handleBind(ctx.getSource(), StringArgumentType.getString(ctx, "memberId")))))
                .then(Commands.literal("confirm")
                        .then(Commands.argument("code", StringArgumentType.word())
                                .executes(ctx -> handleConfirm(ctx.getSource(), StringArgumentType.getString(ctx, "code")))))
                .then(Commands.literal("unbind")
                        .executes(ctx -> handleUnbind(ctx.getSource())))
                .then(Commands.literal("info")
                        .executes(ctx -> handleInfo(ctx.getSource())))
        );
    }

    private static int handleBind(CommandSourceStack source, String memberId) {
        try {
            String playerName = source.getPlayerOrException().getName().getString();
            // NapCat mode requires QQ number for CQ:at,qq= format
            if ("napcatqq".equals(Config.botMode) && !memberId.matches("\\d+")) {
                source.sendFailure(Component.literal("自部署Bot模式下请输入纯数字 QQ 号"));
                return 0;
            }
            BindManager bm = XingyueBot.bindManager;
            if (bm.isPlayerBound(playerName)) {
                source.sendFailure(Component.literal("你的游戏ID已绑定，不能重复绑定"));
                return 0;
            }
            String code = bm.startMCBind(memberId, playerName);
            if (code == null) {
                source.sendFailure(Component.literal("绑定失败"));
                return 0;
            }
            if (code.length() != 6 || !code.matches("\\d{6}")) {
                source.sendFailure(Component.literal(code));
                return 0;
            }
            source.sendSuccess(() -> Component.literal("§a已发起绑定请求！验证码: §6" + code), false);
            // Format depends on mode: NapCat uses @QQ, QQ official uses <@!openId>
            String bindMsg;
            if ("napcatqq".equals(Config.botMode)) {
                bindMsg = "[CQ:at,qq=" + memberId + "] [" + playerName + "] 向你发起绑定，验证码: " + code + "，同意则输入 " + Config.commandPrefix + "确认 " + code;
            } else {
                bindMsg = "<@!" + memberId + "> 验证码: " + code + " (由 " + playerName + " 发起绑定)";
            }
            sendToQQ(bindMsg);
        } catch (CommandSyntaxException e) {
            source.sendFailure(Component.literal("该指令只能由玩家执行"));
        }
        return Command.SINGLE_SUCCESS;
    }

    private static int handleConfirm(CommandSourceStack source, String code) {
        try {
            String playerName = source.getPlayerOrException().getName().getString();
            BindManager bm = XingyueBot.bindManager;
            String err = bm.confirmFromMC(code, playerName);
            if (err != null) {
                source.sendFailure(Component.literal(err));
                return 0;
            }
            source.sendSuccess(() -> Component.literal("§a✅ 绑定成功！QQ已关联游戏ID §e" + playerName), false);
            BindEnforcer.onBound(playerName);
            // In-game player gets the success message, no need to notify QQ again
        } catch (CommandSyntaxException e) {
            source.sendFailure(Component.literal("该指令只能由玩家执行"));
        }
        return Command.SINGLE_SUCCESS;
    }

    private static int handleUnbind(CommandSourceStack source) {
        try {
            String playerName = source.getPlayerOrException().getName().getString();
            BindManager bm = XingyueBot.bindManager;
            String result = bm.unbindByPlayer(playerName);
            source.sendSuccess(() -> Component.literal(result), false);
            BindEnforcer.onUnbound(playerName);
        } catch (CommandSyntaxException e) {
            source.sendFailure(Component.literal("该指令只能由玩家执行"));
        }
        return Command.SINGLE_SUCCESS;
    }

    private static int handleInfo(CommandSourceStack source) {
        try {
            String playerName = source.getPlayerOrException().getName().getString();
            BindManager bm = XingyueBot.bindManager;
            String qq = bm.getQQByPlayer(playerName);
            if (qq != null) {
                source.sendSuccess(() -> Component.literal("§a游戏ID: §e" + playerName + "\n§a绑定QQ: §e" + qq), false);
            } else {
                source.sendSuccess(() -> Component.literal("§e游戏ID: §7" + playerName + " §e尚未绑定QQ\n§7在QQ群发送 §6" + Config.commandPrefix + "bind <游戏ID> §7发起绑定"), false);
            }
        } catch (CommandSyntaxException e) {
            source.sendFailure(Component.literal("该指令只能由玩家执行"));
        }
        return Command.SINGLE_SUCCESS;
    }

    private static void sendToQQ(String message) {
        if (XingyueBot.botClient == null || !XingyueBot.botClient.isConnected()) return;
        String clean = message.replaceAll("§[0-9a-fklmnor]", "").trim();
        if (!clean.isEmpty()) {
            XingyueBot.messageBuffer.add("server", "服务器", clean);
        }
        for (String groupId : Config.qqBotGroupIds) {
            XingyueBot.botClient.sendGroupMessage(groupId, message);
        }
    }
}
