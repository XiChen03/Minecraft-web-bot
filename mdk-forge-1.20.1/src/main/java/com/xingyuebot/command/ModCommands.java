package com.xingyuebot.command;

import com.mojang.brigadier.Command;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.xingyuebot.Config;
import com.xingyuebot.XingyueBot;
import com.xingyuebot.bridge.BindEnforcer;
import com.xingyuebot.bridge.BindManager;
import com.xingyuebot.bridge.BindPrompts;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.Component;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.event.RegisterCommandsEvent;

public class ModCommands {

    @SubscribeEvent
    public static void onRegisterCommands(RegisterCommandsEvent event) {
        var dispatcher = event.getDispatcher();

        dispatcher.register(
            LiteralArgumentBuilder.<CommandSourceStack>literal("xingyue")
                .then(
                    LiteralArgumentBuilder.<CommandSourceStack>literal("bind")
                        .then(
                            RequiredArgumentBuilder.<CommandSourceStack, String>argument("memberId", StringArgumentType.word())
                                .executes(ctx -> handleBind(ctx.getSource(), StringArgumentType.getString(ctx, "memberId")))
                        )
                )
                .then(
                    LiteralArgumentBuilder.<CommandSourceStack>literal("confirm")
                        .then(
                            RequiredArgumentBuilder.<CommandSourceStack, String>argument("code", StringArgumentType.word())
                                .executes(ctx -> handleConfirm(ctx.getSource(), StringArgumentType.getString(ctx, "code")))
                        )
                )
                .then(
                    LiteralArgumentBuilder.<CommandSourceStack>literal("unbind")
                        .executes(ctx -> handleUnbind(ctx.getSource()))
                )
                .then(
                    LiteralArgumentBuilder.<CommandSourceStack>literal("info")
                        .executes(ctx -> handleInfo(ctx.getSource()))
                )
        );

        // /bot reload —— 重新连接机器人（仅 OP，权限等级 2）
        dispatcher.register(
            LiteralArgumentBuilder.<CommandSourceStack>literal("bot")
                .then(
                    LiteralArgumentBuilder.<CommandSourceStack>literal("reload")
                        .requires(src -> src.hasPermission(2))
                        .executes(ctx -> handleBotReload(ctx.getSource()))
                )
                .then(
                    LiteralArgumentBuilder.<CommandSourceStack>literal("status")
                        .requires(src -> src.hasPermission(2))
                        .executes(ctx -> handleBotStatus(ctx.getSource()))
                )
        );
    }

    private static int handleBotReload(CommandSourceStack source) {
        source.sendSuccess(() -> Component.literal("§e正在重新连接机器人..."), false);
        new Thread(() -> {
            try {
                XingyueBot.restartBot();
                for (int i = 0; i < 20; i++) {
                    if (XingyueBot.botClient != null && XingyueBot.botClient.isConnected()) break;
                    try { Thread.sleep(250); } catch (InterruptedException ie) { Thread.currentThread().interrupt(); break; }
                }
                source.sendSuccess(() -> Component.literal(botStatusText()), false);
            } catch (Exception e) {
                XingyueBot.LOGGER.warn("bot reload failed: {}", e.getMessage());
                source.sendFailure(Component.literal("§c重连失败: " + e.getMessage()));
            }
        }, "bot-reload").start();
        return Command.SINGLE_SUCCESS;
    }

    private static int handleBotStatus(CommandSourceStack source) {
        source.sendSuccess(() -> Component.literal(botStatusText()), false);
        return Command.SINGLE_SUCCESS;
    }

    private static String botStatusText() {
        StringBuilder sb = new StringBuilder("§a=== 机器人状态 ===\n");
        sb.append("§7模式: §f").append(Config.botMode).append("\n");
        boolean connected = XingyueBot.botClient != null && XingyueBot.botClient.isConnected();
        sb.append("§7连接: ").append(connected ? "§a已连接" : "§c未连接").append("\n");
        if ("napcatqq".equals(Config.botMode)) {
            String url = Config.napcatqqWsUrl;
            sb.append("§7地址: §f").append(url == null || url.isEmpty() ? "ws://127.0.0.1:3001" : url);
        } else {
            sb.append("§7AppID: §f").append(Config.qqBotAppId.isEmpty() ? "(未配置)" : Config.qqBotAppId);
        }
        return sb.toString();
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
            source.sendSuccess(() -> Component.literal(BindPrompts.askGame(code, playerName)), false);
            // @ 提醒按机器人模式生成，其余文案走后台可配的模板
            String at = "napcatqq".equals(Config.botMode)
                    ? "[CQ:at,qq=" + memberId + "]"
                    : "<@!" + memberId + ">";
            sendToQQ(BindPrompts.codeQQ(code, playerName, at));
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
            source.sendSuccess(() -> Component.literal(BindPrompts.successGame(playerName, bm.getQQByPlayer(playerName))), false);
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
