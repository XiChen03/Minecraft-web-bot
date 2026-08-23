package com.xingyuebot.bridge;

import com.xingyuebot.Config;
import com.xingyuebot.XingyueBot;

import com.xingyuebot.bot.QQBotClient;
import com.xingyuebot.web.WebServer;
import com.xingyuebot.rcon.RconBinds;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.time.LocalDate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 独立运行版消息路由。
 * 负责接收 QQ 群消息 / 私聊消息，处理：
 *  - AI 问答触发（前缀）
 *  - 指令路由（help / 赞我 / 查服 / 签到 / 签到信息）
 * 不再包含任何与 Minecraft 服务器互通、玩家绑定相关的逻辑。
 */
public class MessageRouter {

    public MessageRouter() {
        if (XingyueBot.botClient != null) {
            XingyueBot.botClient.setOnGroupMessage(this::onQQGroupMessage);
            XingyueBot.botClient.setOnC2CMessage(this::onQQC2CMessage);
        }
    }

    public void onQQGroupMessage(QQBotClient.GroupMessageEvent event) {
        // NapCat mode: auto-accept any group (IDs are QQ numbers, not openIDs)
        if (!"napcatqq".equals(Config.botMode) && !Config.qqBotGroupIds.contains(event.groupOpenId)) return;

        String prefix = Config.commandPrefix;
        String fullWidthPrefix = prefix.isEmpty() ? "" : String.valueOf((char) (prefix.charAt(0) + 65248));
        if (!fullWidthPrefix.isEmpty() && (fullWidthPrefix.charAt(0) < 0xFF00 || fullWidthPrefix.charAt(0) > 0xFF5E)) fullWidthPrefix = "";
        String content = event.content.trim();
        String stripped = content.replaceAll("<@[A-Za-z0-9]+>", "").replaceAll("@\\S+", "").trim();

        boolean cmdMatch = content.startsWith(prefix) || (!fullWidthPrefix.isEmpty() && content.startsWith(fullWidthPrefix));
        boolean strippedCmdMatch = stripped.startsWith(prefix) || (!fullWidthPrefix.isEmpty() && stripped.startsWith(fullWidthPrefix));
        if (cmdMatch || strippedCmdMatch) {
            String cmdText = cmdMatch ? content : stripped;
            String usedPrefix = cmdText.startsWith(prefix) ? prefix : fullWidthPrefix;
            handleCommand(cmdText.substring(usedPrefix.length()).trim(), event.nickname, event.memberOpenId, event.groupOpenId, event.msgId, event.eventId);
            return;
        }

        // AI 对话触发（仅前缀）
        if (Config.aiEnabled && XingyueBot.aiManager != null) {
            String aiContent = null;
            if (Config.aiPrefix != null && !Config.aiPrefix.isEmpty()) {
                boolean prefixMatch = content.startsWith(Config.aiPrefix);
                boolean fwMatch = "#".equals(Config.aiPrefix) && content.startsWith("＃");
                if (prefixMatch || fwMatch) {
                    String usedPrefix = prefixMatch ? Config.aiPrefix : "＃";
                    aiContent = content.substring(usedPrefix.length()).trim();
                }
            }
            if (aiContent != null && !aiContent.isEmpty()) {
                if (event.attachments != null && !event.attachments.isEmpty()) {
                    aiContent = "附件: " + String.join(" ", event.attachments) + "\n" + aiContent;
                }
                if (!event.replyMsgId.isEmpty() && XingyueBot.botClient != null) {
                    String ref = XingyueBot.botClient.fetchMessageContent(event.groupOpenId, event.replyMsgId);
                    if (!ref.isEmpty()) aiContent = "引用: " + ref + "\n" + aiContent;
                }
                String mention = " @" + event.nickname;
                reply(event.groupOpenId, "§7正在思考...");
                XingyueBot.aiManager.chatAsync(aiContent, event.groupOpenId,
                    resp -> reply(event.groupOpenId, "§b[" + Config.aiResponseName + "]§7: " + resp + mention, event.msgId, event.eventId),
                    err -> reply(event.groupOpenId, "§c" + err + mention, event.msgId, event.eventId)
                );
                return;
            }
        }

        // 记录到实时消息日志
        XingyueBot.messageBuffer.add("qq", event.nickname, content.replaceAll("§[0-9a-fklmnor]", ""));

        // QQ → MC 互通（仅当 RCON 启用且已连接）
        if (Config.rconEnabled && XingyueBot.rconLink != null && XingyueBot.rconLink.isReady()) {
            String fmt = Config.qqToMCFormat
                    .replace("{sender}", event.nickname)
                    .replace("{message}", content);
            XingyueBot.rconLink.sayToGame(fmt);
        }
    }

    private void handleCommand(String cmd, String senderName, String memberOpenId, String groupOpenId, String msgId, String eventId) {
        String[] parts = cmd.split("\\s+", 2);
        String command = parts[0].toLowerCase();
        String args = parts.length > 1 ? parts[1] : "";
        boolean isAdmin = Config.qqAdmins.contains(memberOpenId);

        switch (command) {
            case "help", "帮助" -> {
                String p = Config.commandPrefix;
                String help = "§a=== XingyueBot 指令 ===\n"
                        + "§7" + p + "help - 帮助\n"
                        + "§7" + p + "motd [地址] - 查询服务器状态\n"
                        + "§7" + p + "官网 - 查看官方网站\n"
                        + "§7" + p + "sign - 签到\n"
                        + "§7" + p + "signinfo - 签到信息\n";
                if ("napcatqq".equals(Config.botMode)) {
                    help += "§7" + p + "赞我 - 机器人点赞（自部署Bot）\n";
                }
                if (Config.rconEnabled) {
                    help += "§7" + p + "在线 - 查看游戏在线玩家\n"
                            + "§7" + p + "bind <游戏ID> - 绑定游戏ID\n"
                            + "§7" + p + "谁 - 查看绑定状态\n";
                }
                if (Config.aiEnabled && Config.aiPrefix != null && !Config.aiPrefix.isEmpty()) {
                    help += "\n§7消息前加 " + Config.aiPrefix + " 对话 AI 助手";
                }
                reply(groupOpenId, help);
            }
            case "官网", "web", "网站" -> {
                String domain = Config.publicDomain;
                if (domain != null && !domain.isBlank()) {
                    reply(groupOpenId, "§a官方网站: §ehttp://" + domain);
                } else {
                    reply(groupOpenId, "§c未设置公网地址，请在后台「主页布局设置」中配置");
                }
            }
            case "赞我" -> {
                if (!Config.likeEnabled || !"napcatqq".equals(Config.botMode)) {
                    reply(groupOpenId, "§c点赞功能未开启");
                    return;
                }
                try {
                    long qq = Long.parseLong(memberOpenId);
                    String today = LocalDate.now().toString();
                    String likeKey = "like_" + qq;
                    String lastLikeDay = XingyueBot.napCatLiked.get(likeKey);
                    if (today.equals(lastLikeDay)) {
                        reply(groupOpenId, "§e今天已经给你点赞过了！明天再来吧 🎉");
                        return;
                    }
                    if (XingyueBot.napCatClient != null) {
                        XingyueBot.napCatClient.sendLike(qq, 10);
                        XingyueBot.napCatLiked.put(likeKey, today);
                        reply(groupOpenId, "§a已为你点赞10次 ❤️");
                    } else {
                        reply(groupOpenId, "§c机器人未连接");
                    }
                } catch (NumberFormatException e) {
                    reply(groupOpenId, "§c获取你的QQ号失败");
                }
            }
            case "motd", "查服" -> {
                if (!Config.motdQueryEnabled) { reply(groupOpenId, "§c查服功能已关闭"); return; }
                String motdAddress = args.isEmpty() ? (Config.motdDefaultAddress.isEmpty() ? "nop.mc6.cn:33982" : Config.motdDefaultAddress) : args;
                String motdResult = WebServer.pingMotdServer(motdAddress);
                try {
                    JsonObject json = JsonParser.parseString(motdResult).getAsJsonObject();
                    if (json.get("online").getAsBoolean()) {
                        StringBuilder sb = new StringBuilder();
                        sb.append("§a状态: §e正常§r\n");
                        if (json.has("version")) sb.append("§6版本: §f").append(json.get("version").getAsString()).append("§r\n");
                        if (json.has("players")) {
                            JsonObject p = json.getAsJsonObject("players");
                            sb.append("§6在线: §a").append(p.get("online").getAsInt()).append("§7/§a").append(p.get("max").getAsInt()).append("§r\n");
                            if (p.has("list") && p.getAsJsonArray("list").size() > 0) {
                                sb.append("§6在线玩家:§r\n");
                                JsonArray list = p.getAsJsonArray("list");
                                for (int i = 0; i < Math.min(list.size(), 10); i++) {
                                    sb.append("§7").append(i + 1).append(".§f").append(list.get(i).getAsJsonObject().get("name").getAsString()).append("§r\n");
                                }
                                if (list.size() > 10) sb.append("§7...");
                            }
                        }
                        if (json.has("motd")) {
                            JsonObject m = json.getAsJsonObject("motd");
                            if (m.has("clean")) {
                                JsonArray clean = m.getAsJsonArray("clean");
                                sb.append("§6MOTD:§r\n");
                                for (int i = 0; i < clean.size(); i++) {
                                    String[] lines = clean.get(i).getAsString().split("\\n");
                                    for (String line : lines) {
                                        sb.append(line).append("§r\n");
                                    }
                                }
                            }
                        }
                        sb.append("§aIP: §f").append(motdAddress).append("§r");
                        try {
                            byte[] card = MotdCardRenderer.render(json, motdAddress);
                            // 供官方上传的 url 拉取：动态暴露 /motd-card.png
                            WebServer.setMotdCard(card);
                            if (XingyueBot.botClient != null && XingyueBot.botClient.isConnected()) {
                                XingyueBot.botClient.sendGroupImage(groupOpenId, card, "", msgId, eventId);
                            } else {
                                reply(groupOpenId, sb.toString());
                            }
                        } catch (Exception imageError) {
                            XingyueBot.LOGGER.warn("Failed to render MOTD card, falling back to text: {}", imageError.getMessage());
                            reply(groupOpenId, sb.toString());
                        }
                    } else {
                        String err = json.has("error") ? json.get("error").getAsString() : "未知错误";
                        reply(groupOpenId, "§c服务器离线或无法连接: " + err);
                    }
                } catch (Exception e) {
                    reply(groupOpenId, "§c查询失败: " + e.getMessage());
                }
            }
            case "sign", "签到" -> {
                String result = XingyueBot.signInManager.doSignIn(memberOpenId, senderName);
                reply(groupOpenId, result);
            }
            case "signinfo", "签到信息" -> {
                String info = XingyueBot.signInManager.getSignInInfo(memberOpenId, senderName);
                reply(groupOpenId, info);
            }
            case "在线" -> {
                if (!rcReady()) { reply(groupOpenId, "§cRCON 互通未启用或未连接"); return; }
                java.util.List<String> online = XingyueBot.rconLink.refreshOnlinePlayers();
                if (online.isEmpty()) { reply(groupOpenId, "§e当前没有玩家在线"); return; }
                reply(groupOpenId, "§a在线玩家(" + online.size() + "):\n" + String.join("\n", online));
            }
            case "bind", "绑定" -> {
                if (!rcReady()) { reply(groupOpenId, "§cRCON 互通未启用"); return; }
                if (args.isEmpty()) { reply(groupOpenId, "§c用法: " + Config.commandPrefix + "bind <游戏ID>"); return; }
                String err = RconBinds.bind(memberOpenId, args);
                reply(groupOpenId, err == null ? ("§a已绑定: QQ " + memberOpenId + " ↔ " + args) : ("§c" + err));
            }
            case "谁" -> {
                if (!rcReady()) { reply(groupOpenId, "§cRCON 互通未启用"); return; }
                String bound = RconBinds.getPlayer(memberOpenId);
                if (bound == null) { reply(groupOpenId, "§e你还没有绑定游戏ID，用 " + Config.commandPrefix + "bind <游戏ID> 绑定"); return; }
                boolean online = RconBinds.isPlayerOnline(memberOpenId, XingyueBot.rconLink.getOnlinePlayers());
                reply(groupOpenId, "§a绑定游戏ID: §e" + bound + "\n§a当前在线: " + (online ? "§a是" : "§c否"));
            }
            case "say", "说" -> {
                if (!isAdmin) { reply(groupOpenId, "§c无权限"); return; }
                if (!rcReady()) { reply(groupOpenId, "§cRCON 未连接"); return; }
                if (args.isEmpty()) { reply(groupOpenId, "§c用法: " + Config.commandPrefix + "say <消息>"); return; }
                boolean ok = XingyueBot.rconLink.sayToGame("[QQ] " + senderName + ": " + args);
                reply(groupOpenId, ok ? "§a已广播到游戏" : "§c发送失败");
            }
            case "给钱", "givecoins" -> {
                if (!isAdmin) { reply(groupOpenId, "§c无权限"); return; }
                if (!rcReady()) { reply(groupOpenId, "§cRCON 未连接"); return; }
                String[] gp = args.split("\\s+", 2);
                if (gp.length < 2) { reply(groupOpenId, "§c用法: " + Config.commandPrefix + "给钱 <游戏ID> <数量>"); return; }
                int amt;
                try { amt = Integer.parseInt(gp[1]); } catch (NumberFormatException e) { reply(groupOpenId, "§c数量必须为整数"); return; }
                reply(groupOpenId, XingyueBot.rconLink.giveCoins(gp[0], amt));
            }
            case "rcon" -> {
                if (!isAdmin) { reply(groupOpenId, "§c无权限"); return; }
                if (!rcReady()) { reply(groupOpenId, "§cRCON 未连接"); return; }
                if (args.isEmpty()) { reply(groupOpenId, "§c用法: " + Config.commandPrefix + "rcon <命令>"); return; }
                reply(groupOpenId, XingyueBot.rconLink.execute(args));
            }
            default -> {
                reply(groupOpenId, "§c未知指令: " + Config.commandPrefix + command + "\n§7输入 " + Config.commandPrefix + "help 查看可用指令");
            }
        }
    }

    private boolean rcReady() {
        return XingyueBot.rconLink != null && XingyueBot.rconLink.isReady();
    }

    private void reply(String groupOpenId, String message) {
        reply(groupOpenId, message, "", "");
    }

    private void reply(String groupOpenId, String message, String msgId, String eventId) {
        // Only send to bound groups (NapCat mode auto-accepts all groups)
        if (!"napcatqq".equals(Config.botMode) && !Config.qqBotGroupIds.contains(groupOpenId)) return;
        if (XingyueBot.botClient != null && XingyueBot.botClient.isConnected()) {
            String clean = message.replaceAll("§[0-9a-fklmnor]", "").trim();
            if (!clean.isEmpty()) {
                XingyueBot.messageBuffer.add("qq", "机器人", clean);
            }
            XingyueBot.botClient.sendGroupMessage(groupOpenId, message, msgId, eventId);
        }
    }

    public void onQQC2CMessage(QQBotClient.C2CMessageEvent event) {
        if (!Config.aiEnabled || XingyueBot.aiManager == null) return;

        String aiContent = event.content;
        if (aiContent.isEmpty()) return;

        if (event.attachments != null && !event.attachments.isEmpty()) {
            aiContent = "附件: " + String.join(" ", event.attachments) + "\n" + aiContent;
        }

        XingyueBot.LOGGER.info("AI C2C chat with '{}': '{}'", event.nickname, aiContent);
        replyToUser(event.userOpenId, "§7正在思考...");
        XingyueBot.aiManager.chatAsync(aiContent, event.userOpenId,
            resp -> replyToUser(event.userOpenId, "§b[" + Config.aiResponseName + "]§7: " + resp),
            err -> replyToUser(event.userOpenId, "§c" + err)
        );
    }

    private void replyToUser(String userOpenId, String message) {
        if (XingyueBot.botClient != null) {
            XingyueBot.botClient.sendC2CMessage(userOpenId, message);
        }
    }
}
