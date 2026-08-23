package com.xingyuebot.bridge;

import com.xingyuebot.Config;
import com.xingyuebot.XingyueBot;
import com.xingyuebot.bot.BotEvent;
import com.xingyuebot.bot.QQBotClient;
import com.xingyuebot.web.WebServer;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.event.ServerChatEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.event.entity.living.LivingDeathEvent;
import net.minecraftforge.server.ServerLifecycleHooks;

import java.util.List;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

public class ChatBridge {

    public ChatBridge() {
        if (XingyueBot.botClient != null) {
            XingyueBot.botClient.setOnGroupMessage(this::onQQGroupMessage);
            XingyueBot.botClient.setOnC2CMessage(this::onQQC2CMessage);
        }
    }

    public void onQQGroupMessage(QQBotClient.GroupMessageEvent event) {
        // NapCat mode: auto-accept any group (IDs are QQ numbers, not openIDs)
        if (!"napcatqq".equals(Config.botMode) && !Config.qqBotGroupIds.contains(event.groupOpenId)) return;

        String prefix = Config.commandPrefix;
        String fullWidthPrefix = prefix.isEmpty() ? "" : String.valueOf((char)(prefix.charAt(0) + 65248));
        // Validate it's a full-width ASCII equivalent
        if (!fullWidthPrefix.isEmpty() && (fullWidthPrefix.charAt(0) < 0xFF00 || fullWidthPrefix.charAt(0) > 0xFF5E)) fullWidthPrefix = "";
        String content = event.content.trim();

        String stripped = content.replaceAll("<@[A-Za-z0-9]+>", "").replaceAll("@\\S+", "").trim();

        boolean cmdMatch = content.startsWith(prefix) || (!fullWidthPrefix.isEmpty() && content.startsWith(fullWidthPrefix));
        boolean strippedCmdMatch = stripped.startsWith(prefix) || (!fullWidthPrefix.isEmpty() && stripped.startsWith(fullWidthPrefix));
        if (cmdMatch || strippedCmdMatch) {
            String cmdText = cmdMatch ? content : stripped;
            String usedPrefix = cmdText.startsWith(prefix) ? prefix : fullWidthPrefix;
            handleCommand(cmdText.substring(usedPrefix.length()).trim(), event.nickname, event.memberOpenId, event.groupOpenId);
            return;
        }

        if (Config.aiEnabled && XingyueBot.aiManager != null) {
            String aiContent = null;

            // 仅通过前缀触发 AI 对话，不再支持 @ 识别
            if (Config.aiPrefix != null && !Config.aiPrefix.isEmpty()) {
                boolean prefixMatch = content.startsWith(Config.aiPrefix);
                boolean fwMatch = "#".equals(Config.aiPrefix) && content.startsWith("＃");
                if (prefixMatch || fwMatch) {
                    String usedPrefix = prefixMatch ? Config.aiPrefix : "＃";
                    aiContent = content.substring(usedPrefix.length()).trim();
                }
            }

            if (aiContent != null && !aiContent.isEmpty()) {
                XingyueBot.LOGGER.debug("AI triggering chatAsync with: '{}'", aiContent);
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
            } else {
                XingyueBot.LOGGER.debug("AI not triggered: aiContent={}", aiContent);
            }
        } else {
            XingyueBot.LOGGER.debug("AI skipped: aiEnabled={}, aiManager={}", Config.aiEnabled, XingyueBot.aiManager);
        }

        XingyueBot.messageBuffer.add("qq", event.nickname, content.replaceAll("§[0-9a-fklmnor]", ""));

        String formatted = Config.qqToMCFormat
                .replace("{sender}", event.nickname)
                .replace("{message}", content);

        var server = ServerLifecycleHooks.getCurrentServer();
        if (server != null) {
            server.getPlayerList().broadcastSystemMessage(Component.literal(formatted), false);
        }
    }

    private void handleCommand(String cmd, String senderName, String memberOpenId, String groupOpenId) {
        String[] parts = cmd.split("\\s+", 2);
        String command = parts[0].toLowerCase();
        String args = parts.length > 1 ? parts[1] : "";
        boolean isAdmin = Config.qqAdmins.contains(memberOpenId);
        MinecraftServer server = ServerLifecycleHooks.getCurrentServer();
        if (server == null) return;

        BindManager bm = XingyueBot.bindManager;

        switch (command) {
            case "bind", "绑定" -> {
                if (args.isEmpty()) {
                    reply(groupOpenId, "§c用法: " + Config.commandPrefix + "bind <游戏ID>");
                    return;
                }
                // NapCat mode: memberOpenId is QQ number, also use it as qqNumber
                String qqNumber = "napcatqq".equals(Config.botMode) ? memberOpenId : null;
                if (bm.isQQBound(memberOpenId)) {
                    String boundPlayer = bm.getPlayerByQQ(memberOpenId);
                    if (boundPlayer == null) boundPlayer = bm.getPlayerByOpenId(memberOpenId);
                    reply(groupOpenId, "§c你的QQ已绑定游戏ID: " + (boundPlayer != null ? boundPlayer : ""));
                    return;
                }
                String code = bm.startQQBind(memberOpenId, qqNumber, senderName, args);
                if (code == null) {
                    reply(groupOpenId, "§c绑定失败，请重试");
                    return;
                }
                if (code.length() != 6 || !code.matches("\\d{6}")) {
                    if (code.startsWith("已有")) {
                        int idx = code.lastIndexOf(": ");
                        String existingCode = idx > 0 ? code.substring(idx + 2) : "";
                        ServerPlayer existingPlayer = server.getPlayerList().getPlayerByName(args);
                        if (existingPlayer != null) {
                            existingPlayer.sendSystemMessage(Component.literal("§e绑定请求\n§7验证码: §6" + existingCode + "\n§7输入 §6/xingyue confirm " + existingCode + " §7完成绑定"));
                        }
                        reply(groupOpenId, "§e已有待验证的绑定请求，已私信告知");
                    } else {
                        reply(groupOpenId, "§c" + code);
                    }
                    return;
                }
                ServerPlayer player = server.getPlayerList().getPlayerByName(args);
                if (player == null) {
                    reply(groupOpenId, "§c玩家 §e" + args + " §c不在线，请让该玩家上线后重试");
                    return;
                }
                player.sendSystemMessage(Component.literal("§e=== 绑定请求 ===\n§7你的QQ号正在发起绑定\n§7验证码: §6" + code + "\n§7请输入 §6/xingyue confirm " + code + " §7完成绑定"));
                reply(groupOpenId, "§a已发起绑定请求！验证码已私信发送给 §e" + args);
            }
            case "confirm", "确认" -> {
                if (args.isEmpty()) {
                    reply(groupOpenId, "§c用法: " + Config.commandPrefix + "confirm <验证码>");
                    return;
                }
                String err = bm.confirmFromQQ(memberOpenId, args);
                if (err != null) {
                    reply(groupOpenId, "§c" + err);
                    return;
                }
                String player = bm.getPlayerByPrimary(memberOpenId);
                // 绑定成功后实时解绑强制绑定状态
                if (player != null) BindEnforcer.onBound(player);
                if (player != null) {
                    reply(groupOpenId, "§a绑定成功！QQ §e" + memberOpenId + " §a↔ §e" + player);
                } else {
                    reply(groupOpenId, "§a✅ 绑定成功！");
                }
            }
            case "unbind", "解绑" -> {
                String result = bm.unbindByPrimary(memberOpenId);
                reply(groupOpenId, result);
            }
            case "赞我" -> {
                if (!Config.likeEnabled || !"napcatqq".equals(Config.botMode)) {
                    reply(groupOpenId, "§c点赞功能未开启");
                    return;
                }
                try {
                    long qq = Long.parseLong(memberOpenId);
                    // Check daily like limit
                    String today = java.time.LocalDate.now().toString();
                    String likeKey = "like_" + qq;
                    String lastLikeDay = (String) XingyueBot.napCatLiked.get(likeKey);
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
            case "whois", "查询" -> {
                if (args.isEmpty()) {
                    reply(groupOpenId, "§c用法: " + Config.commandPrefix + "whois <游戏ID>");
                    return;
                }
                String qq = bm.getQQByPlayer(args);
                if (qq != null) {
                    String displayQq = qq;
                    String qqNumDisplay = "";
                    if (XingyueBot.botClient != null) {
                        String qqNum = XingyueBot.botClient.fetchQQNumber(groupOpenId, qq);
                        if (!qqNum.isEmpty()) {
                            displayQq = qqNum;
                            qqNumDisplay = qqNum;
                        } else {
                            String nick = XingyueBot.botClient.fetchNickname(groupOpenId, qq);
                            if (!nick.isEmpty()) displayQq = nick;
                        }
                    }
                    String whoisReply = "§a游戏ID：§e" + args + "\n§a绑定QQ：§e" + displayQq;
                    if (!qqNumDisplay.isEmpty()) whoisReply += "\n§a绑定QQ号码：§e" + qqNumDisplay;
                    reply(groupOpenId, whoisReply);
                } else {
                    reply(groupOpenId, "§e" + args + " §c未绑定QQ");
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
                                    // 按换行符拆分，逐行显示
                                    String[] lines = clean.get(i).getAsString().split("\\n");
                                    for (String line : lines) {
                                        sb.append(line).append("§r\n");
                                    }
                                }
                            }
                        }
                        sb.append("§aIP: §f").append(motdAddress).append("§r");
                        // 优先渲染 MOTD 卡片图片发送，失败则回退文本
                        try {
                            byte[] card = MotdCardRenderer.render(json, motdAddress);
                            // 动态暴露最新卡片供 /motd-card.png 公网访问
                            WebServer.setMotdCard(card);
                            if (XingyueBot.botClient != null && XingyueBot.botClient.isConnected()
                                    && XingyueBot.botClient.sendGroupImage(groupOpenId, card, "", "", "")) {
                                return;
                            }
                        } catch (Exception imageError) {
                            XingyueBot.LOGGER.warn("渲染 MOTD 卡片失败，回退文本: {}", imageError.getMessage());
                        }
                        reply(groupOpenId, sb.toString());
                    } else {
                        String err = json.has("error") ? json.get("error").getAsString() : "未知错误";
                        reply(groupOpenId, "§c服务器离线或无法连接: " + err);
                    }
                } catch (Exception e) {
                    reply(groupOpenId, "§c查询失败: " + e.getMessage());
                }
            }
            case "me", "我的", "我的信息" -> {
                String player = bm.getPlayerByPrimary(memberOpenId);
                if (player != null) {
                    reply(groupOpenId, "§a你的QQ已绑定游戏ID: §e" + player);
                } else {
                    reply(groupOpenId, "§e你尚未绑定游戏ID\n§7使用 " + Config.commandPrefix + "bind <游戏ID> §7发起绑定");
                }
            }
            case "官网", "web", "网站" -> {
                String domain = Config.publicDomain;
                if (domain != null && !domain.isBlank()) {
                    reply(groupOpenId, "§a官方网站: §ehttp://" + domain);
                } else {
                    reply(groupOpenId, "§c未设置公网地址，请在后台「主页布局设置」中配置");
                }
            }
            case "help" -> {
                String p = Config.commandPrefix;
                String help = "§a=== Xingyue Bot 指令 ===\n"
                        + p + "help              - 显示此帮助\n"
                        + p + "list              - 在线玩家\n"
                        + p + "status          - 服务器状态\n"
                        + p + "sign              - 每日签到\n"
                        + p + "signinfo        - 签到状态\n"
                        + p + "motd [ip]     - 查询服务器\n"
                        + p + "whois [id]     - 查询绑定\n"
                        + p + "me                 - 我的绑定信息\n"
                        + p + "web              - 查看官方网站\n"
                        + ("napcatqq".equals(Config.botMode) ? p + "赞我              - 机器人点赞（自部署Bot）\n" : "")
                        + p + "bind [id]       - 绑定游戏ID\n"
                        + p + "unbind          - 解绑QQ\n"
                        + p + "confirm [验证码]\n"
                        + "                         - 确认绑定\n"
                        + (isAdmin ? "§e§l\uD83D\uDD12 QQ 管理员§r\n"
                                + p + "say [消息]     - 发送公告\n"
                                + p + "cmd [指令]   - 执行指令\n"
                                + ("napcatqq".equals(Config.botMode) ? p + "kick [QQ号] - 踢出群成员\n" : "")
                                + p + "givecoins [id] [数量]\n"
                                + "                         - 给予金币\n"
                                + p + "takecoins [id] [数量]\n"
                                + "                         - 扣除金币\n" : "")
                        + "§7消息前加" + p + "即可使用指令"
                        + (Config.aiEnabled && Config.aiPrefix != null && !Config.aiPrefix.isEmpty() ? "\n§7消息前加 " + Config.aiPrefix + " 可触发 AI 对话" : "");
                reply(groupOpenId, help);
            }
            case "帮助" -> {
                String p = Config.commandPrefix;
                String help = "§a=== Xingyue Bot 指令 ===\n"
                        + p + "帮助            - 显示此帮助\n"
                        + p + "在线            - 在线玩家\n"
                        + p + "状态            - 服务器状态\n"
                        + p + "查询 [id]      - 查询绑定\n"
                        + p + "签到             - 每日签到\n"
                        + p + "签到信息      - 签到状态\n"
                        + p + "查服 [ip]      - 查询服务器\n"
                        + p + "我的信息      - 我的绑定信息\n"
                        + p + "官网              - 查看官方网站\n"
                        + ("napcatqq".equals(Config.botMode) ? p + "赞我              - 机器人点赞（自部署Bot）\n" : "")
                        + p + "绑定 [id]      - 绑定游戏id\n"
                        + p + "解绑             - 解绑QQ\n"
                        + p + "确认 [验证码]\n"
                        + "                    - 确认绑定\n"
                        + (isAdmin ? "§e§l\uD83D\uDD12 QQ 管理员§r\n"
                                + p + "说 [消息]      - 发送公告\n"
                                + p + "指令 [指令]   - 执行指令\n"
                                + ("napcatqq".equals(Config.botMode) ? p + "踢 [QQ号]   - 踢出群成员\n" : "")
                                + p + "给钱 [id] [数量]\n"
                                + "                   - 给予金币\n"
                                + p + "扣钱 [id] [数量]\n"
                                + "                   - 扣除金币\n" : "")
                        + "消息前加" + p + "即可使用指令"
                        + (Config.aiEnabled && Config.aiPrefix != null && !Config.aiPrefix.isEmpty() ? "\n§7消息前加 " + Config.aiPrefix + " 可触发 AI 对话" : "");
                reply(groupOpenId, help);
            }
            case "list", "在线" -> {
                List<ServerPlayer> players = server.getPlayerList().getPlayers();
                if (players.isEmpty()) {
                    reply(groupOpenId, "§e当前没有玩家在线");
                } else {
                    StringBuilder sb = new StringBuilder("§a在线玩家 (§e" + players.size() + "§a):\n");
                    for (ServerPlayer p : players) {
                        sb.append("§7- §f").append(p.getName().getString()).append("\n");
                    }
                    reply(groupOpenId, sb.toString().trim());
                }
            }
            case "status", "状态" -> {
                int maxPlayers = server.getMaxPlayers();
                int online = server.getPlayerCount();
                long freeMem = Runtime.getRuntime().freeMemory() / 1024 / 1024;
                long totalMem = Runtime.getRuntime().totalMemory() / 1024 / 1024;
                reply(groupOpenId, String.format(
                        "§a=== 服务器状态 ===\n§7名称: §f%s\n§7在线: §e%d§7/§e%d\n§7内存: §e%d§7/§e%d MB\n§7TPS: §e%.1f",
                        Config.serverName, online, maxPlayers, totalMem - freeMem, totalMem,
                        getTPS(server)));
            }
            case "say", "说" -> {
                if (!isAdmin) {
                    reply(groupOpenId, "§c你没有权限执行此指令");
                    return;
                }
                if (args.isEmpty()) {
                    reply(groupOpenId, "§c用法: " + Config.commandPrefix + "say <消息>");
                    return;
                }
                server.getPlayerList().broadcastSystemMessage(
                        Component.literal("§6[QQ公告] §f" + senderName + "§7: " + args), false);
                reply(groupOpenId, "§a公告已发送");
            }
            case "cmd", "指令" -> {
                if (!isAdmin) {
                    reply(groupOpenId, "§c你没有权限执行此指令");
                    return;
                }
                if (args.isEmpty()) {
                    reply(groupOpenId, "§c用法: " + Config.commandPrefix + "cmd <指令>");
                    return;
                }
                server.execute(() -> {
                    String withSlash = args.startsWith("/") ? args : "/" + args;
                    server.getCommands().performPrefixedCommand(server.createCommandSourceStack(), withSlash);
                    reply(groupOpenId, "§a指令已执行: " + withSlash);
                });
            }
            case "givecoins", "给钱" -> {
                if (!isAdmin) {
                    reply(groupOpenId, "§c你没有权限执行此指令");
                    return;
                }
                String[] gp = args.split("\\s+", 2);
                if (gp.length < 2) {
                    reply(groupOpenId, "§c用法: " + Config.commandPrefix + "givecoins <玩家> <数量>");
                    return;
                }
                int amount;
                try {
                    amount = Integer.parseInt(gp[1]);
                } catch (NumberFormatException e) {
                    reply(groupOpenId, "§c数量必须为整数");
                    return;
                }
                if (amount <= 0) {
                    reply(groupOpenId, "§c数量必须大于0");
                    return;
                }
                String gTarget = gp[0].replaceAll("^[@＠@]+", "");
                int gAmount = amount;
                server.execute(() -> {
                    String result = XingyueBot.signInManager.addCoins(gTarget, gAmount);
                    reply(groupOpenId, result);
                });
            }
            case "takecoins", "扣钱" -> {
                if (!isAdmin) {
                    reply(groupOpenId, "§c你没有权限执行此指令");
                    return;
                }
                String[] tp = args.split("\\s+", 2);
                if (tp.length < 2) {
                    reply(groupOpenId, "§c用法: " + Config.commandPrefix + "takecoins <玩家> <数量>");
                    return;
                }
                int amount;
                try {
                    amount = Integer.parseInt(tp[1]);
                } catch (NumberFormatException e) {
                    reply(groupOpenId, "§c数量必须为整数");
                    return;
                }
                if (amount <= 0) {
                    reply(groupOpenId, "§c数量必须大于0");
                    return;
                }
                String tTarget = tp[0].replaceAll("^[@＠]+", "");
                int tAmount = amount;
                server.execute(() -> {
                    String result = XingyueBot.signInManager.deductCoins(tTarget, tAmount);
                    reply(groupOpenId, result);
                });
            }
            case "kick", "踢" -> {
                if (!Config.kickEnabled) {
                    reply(groupOpenId, "§c踢人功能已关闭");
                    return;
                }
                if (!isAdmin) {
                    reply(groupOpenId, "§c你没有权限执行此指令");
                    return;
                }
                if (args.isEmpty()) {
                    reply(groupOpenId, "§c用法: " + Config.commandPrefix + "kick <QQ号> 或 " + Config.commandPrefix + "踢 <QQ号>");
                    return;
                }
                // NapCat mode: use QQ number directly; QQ official mode: use openID
                if ("napcatqq".equals(Config.botMode)) {
                    String kickQQ = args.trim();
                    // Support @mention format: [CQ:at,qq=xxx] or @xxx
                    java.util.regex.Matcher atQQ = java.util.regex.Pattern.compile("(\\d+)").matcher(kickQQ.replaceAll("\\[CQ:at,qq=(\\d+)\\]", "$1").replaceAll("@", ""));
                    if (atQQ.find()) {
                        kickQQ = atQQ.group(1);
                    }
                    if (!kickQQ.matches("\\d+")) {
                        reply(groupOpenId, "§c请输入有效的QQ号");
                        return;
                    }
                    if (XingyueBot.napCatClient != null) {
                        XingyueBot.napCatClient.kickMember(groupOpenId, kickQQ);
                        reply(groupOpenId, "§a已尝试踢出QQ: " + kickQQ);
                    } else {
                        reply(groupOpenId, "§c机器人未连接");
                    }
                } else {
                    // QQ official API mode - not supported
                    reply(groupOpenId, "§c踢人功能仅支持自部署Bot模式");
                }
            }
            case "sign", "签到" -> {
                String player = bm.getPlayerByPrimary(memberOpenId);
                if (player == null) {
                    reply(groupOpenId, "§c你还没有绑定游戏ID\n§7使用 " + Config.commandPrefix + "bind <游戏ID> §7绑定后再签到");
                    return;
                }
                String result = XingyueBot.signInManager.doSignIn(memberOpenId, player);
                reply(groupOpenId, result);
                // If player is online in-game, send a private message about coin reward
                if (result.contains("金币") && server != null) {
                    java.util.regex.Matcher coinMatcher = java.util.regex.Pattern.compile("获得：§6(\\d+)").matcher(result);
                    if (coinMatcher.find()) {
                        String coinMsg = "§e[签到] §a签到获得 §6" + coinMatcher.group(1) + " §a金币！";
                        server.getPlayerList().getPlayers().stream()
                            .filter(p -> p.getName().getString().equalsIgnoreCase(player))
                            .findFirst().ifPresent(p -> p.sendSystemMessage(Component.literal(coinMsg)));
                    }
                }
            }
            case "signinfo", "签到信息" -> {
                String player = bm.getPlayerByQQ(memberOpenId);
                if (player == null) {
                    reply(groupOpenId, "§c你还没有绑定游戏ID\n§7使用 " + Config.commandPrefix + "bind <游戏ID> §7绑定后再查看");
                    return;
                }
                String info = XingyueBot.signInManager.getSignInInfo(memberOpenId, player);
                reply(groupOpenId, info);
            }
            default -> {
                reply(groupOpenId, "§c未知指令: " + Config.commandPrefix + command + "\n§7输入 " + Config.commandPrefix + "help 查看可用指令");
            }
        }
    }

    private double getTPS(MinecraftServer server) {
        try {
            float avgMs = server.getAverageTickTime();
            if (avgMs <= 0) return 20.0;
            double tps = 1000.0 / avgMs;
            return Math.min(20.0, Math.round(tps * 100.0) / 100.0);
        } catch (Exception e) {
            return 20.0;
        }
    }

    @SubscribeEvent
    public void onServerChat(ServerChatEvent event) {
        ServerPlayer player = event.getPlayer();
        String message = event.getMessage().getString();
        String playerName = player.getName().getString();

        boolean inGamePrefixMatch = message.startsWith(Config.aiPrefix);
        boolean inGameFwMatch = "#".equals(Config.aiPrefix) && message.startsWith("＃");
        if (Config.aiEnabled && XingyueBot.aiManager != null && Config.aiPrefix != null && !Config.aiPrefix.isEmpty() && (inGamePrefixMatch || inGameFwMatch)) {
            String usedPrefix = inGamePrefixMatch ? Config.aiPrefix : "＃";
            String aiContent = message.substring(usedPrefix.length()).trim();
            if (!aiContent.isEmpty()) {
                event.setCanceled(true);
                player.sendSystemMessage(Component.literal("§7正在思考..."));
                MinecraftServer server = ServerLifecycleHooks.getCurrentServer();
                XingyueBot.aiManager.chatAsync(aiContent, "mc:" + playerName,
                    resp -> {
                        if (server != null) {
                            server.getPlayerList().broadcastSystemMessage(
                                Component.literal("§b[" + Config.aiResponseName + "]§7: " + resp), false);
                        }
                    },
                    err -> player.sendSystemMessage(Component.literal("§c" + err))
                );
                return;
            }
        }

        sendToQQ(Config.mcToQQFormat
                .replace("{player}", playerName)
                .replace("{message}", message));
    }

    @SubscribeEvent
    public void onPlayerJoin(PlayerEvent.PlayerLoggedInEvent event) {
        if (!Config.notifyJoin) return;
        String name = event.getEntity().getName().getString();
        sendToQQ("§e" + name + " 加入了游戏");
    }

    @SubscribeEvent
    public void onPlayerLeave(PlayerEvent.PlayerLoggedOutEvent event) {
        if (!Config.notifyLeave) return;
        String name = event.getEntity().getName().getString();
        sendToQQ("§e" + name + " 离开了游戏");
    }

    @SubscribeEvent
    public void onPlayerDeath(LivingDeathEvent event) {
        if (!Config.notifyDeath) return;
        if (!(event.getEntity() instanceof Player)) return;
        Component deathMsg = event.getEntity().getCombatTracker().getDeathMessage();
        sendToQQ("§c" + deathMsg.getString());
    }

    private void sendToQQ(String message) {
        if (XingyueBot.botClient == null || !XingyueBot.botClient.isConnected()) return;
        String clean = message.replaceAll("§[0-9a-fklmnor]", "").trim();
        if (!clean.isEmpty()) {
            XingyueBot.messageBuffer.add("server", "服务器", clean);
        }
        for (String groupId : Config.qqBotGroupIds) {
            XingyueBot.botClient.sendGroupMessage(groupId, message);
        }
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
        // Do NOT add C2C replies to messageBuffer to keep them out of real-time logs
        if (XingyueBot.botClient != null) {
            XingyueBot.botClient.sendC2CMessage(userOpenId, message);
        }
    }

        private String stripBotMention(String content) {
        return content.replaceAll("^@[A-Fa-f0-9]+\\s*", "")
                      .replaceAll("^<@!?[A-Za-z0-9]+>\\s*", "")
                      .replaceAll("^@[\\u4e00-\\u9fa5\\w]+\\s*", "")
                      .trim();
    }
}
