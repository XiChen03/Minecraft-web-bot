package com.xingyuebot.bridge;

import com.xingyuebot.Config;
import com.xingyuebot.XingyueBot;
import com.xingyuebot.bot.BotEvent;
import com.xingyuebot.bot.QQBotClient;
import com.xingyuebot.web.WebServer;
import com.xingyuebot.web.ImageHostStore;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.ServerChatEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.entity.living.LivingDeathEvent;
import net.neoforged.neoforge.server.ServerLifecycleHooks;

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

        // 记录本次消息上下文：官方模式下所有回复都要带 msg_id 走被动回复
        CUR_MSG_ID.set(event.msgId == null ? "" : event.msgId);
        CUR_EVT_ID.set(event.eventId == null ? "" : event.eventId);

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
        // 自定义指令（后台可配置）：匹配后回复文字 / 图片
        if (Config.customCommands != null) {
            for (Config.CustomCommand cc : Config.customCommands) {
                if (cc == null || cc.cmd == null || cc.cmd.isBlank()) continue;
                if (!command.equals(cc.cmd.trim().toLowerCase())) continue;
                boolean imgSent = false;
                // 官方模式现在也支持图片（公网 URL 上传，失败时自动退回 base64 直传）
                if (cc.image != null && !cc.image.isBlank()) {
                    byte[] img = loadCmdImage(cc.image);
                    if (img != null && img.length > 0 && XingyueBot.botClient != null && XingyueBot.botClient.isConnected()) {
                        XingyueBot.botClient.sendGroupImage(groupOpenId, img, cc.text == null ? "" : cc.text);
                        imgSent = true;
                    }
                }
                if (!imgSent) {
                    String text = cc.text == null ? "" : cc.text;
                    if (cc.image != null && !cc.image.isBlank()) {
                        String imgUrl = cc.image;
                        if (imgUrl.startsWith("/")) {
                            String domain = Config.publicDomain;
                            if (domain != null && !domain.isBlank()) {
                                if (!domain.startsWith("http")) domain = "https://" + domain;
                                imgUrl = domain.replaceAll("/+$", "") + imgUrl;
                            }
                        }
                        text = text.isBlank() ? imgUrl : (text + "\n" + imgUrl);
                    }
                    if (!text.isBlank()) reply(groupOpenId, text);
                }
                return;
            }
        }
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
                            existingPlayer.sendSystemMessage(Component.literal(
                                    BindPrompts.codeGame(existingCode, args)));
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
                player.sendSystemMessage(Component.literal(BindPrompts.codeGame(code, args)));
                reply(groupOpenId, BindPrompts.askQQ(args, memberOpenId));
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
                    reply(groupOpenId, BindPrompts.successQQ(player, memberOpenId));
                } else {
                    reply(groupOpenId, "§a✅ 绑定成功！");
                }
            }
            case "unbind", "解绑" -> {
                String result = bm.unbindByPrimary(memberOpenId);
                reply(groupOpenId, result);
            }
            case "赞我" -> {
                if (!"napcatqq".equals(Config.botMode)) {
                    // 官方开放平台没有点赞接口，不是开关问题
                    reply(groupOpenId, "§c点赞功能仅支持自部署Bot模式（QQ官方接口无此能力）");
                    return;
                }
                if (!Config.likeEnabled) {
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
                String motdAddress;
                if (args.isEmpty()) {
                    // 不填地址就用后台配置的默认地址，不再回落到写死的第三方服务器
                    motdAddress = Config.resolveMotdAddress();
                    if (motdAddress.isEmpty()) {
                        reply(groupOpenId, "§c还没有设置默认查询地址\n§7请管理员在后台「杂类整合 → MOTD 默认地址」填写，或直接发送 §e" + Config.commandPrefix + "查服 <地址>");
                        return;
                    }
                } else {
                    motdAddress = args;
                }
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
                            // 只有查的地址就是本服时才显示 TPS：查别人服时 TPS 没有意义
                            if (server != null && isSelfAddress(motdAddress)) {
                                json.addProperty("tps", getTPS(server));
                            }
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
                                + "                         - 扣除金币\n"
                                + p + "bot reload    - 重新连接机器人\n"
                                + p + "bot status    - 机器人连接状态\n" : "")
                        + "§7消息前加" + p + "即可使用指令"
                        + (Config.aiEnabled && Config.aiPrefix != null && !Config.aiPrefix.isEmpty() ? "\n§7消息前加 " + Config.aiPrefix + " 可触发 AI 对话" : "");
                if (Config.customCommands != null && !Config.customCommands.isEmpty()) {
                    help += "\n§a=== 自定义指令 ===\n";
                    for (Config.CustomCommand cc : Config.customCommands) {
                        if (cc == null || cc.cmd == null || cc.cmd.isBlank()) continue;
                        String line = (cc.desc == null || cc.desc.isBlank()) ? (Config.commandPrefix + cc.cmd) : cc.desc;
                        help += "§7" + line + "\n";
                    }
                }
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
                                + "                   - 扣除金币\n"
                                + p + "机器人 reload - 重新连接机器人\n"
                                + p + "机器人 status - 机器人连接状态\n" : "")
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
            case "bot", "机器人" -> {
                if (!isAdmin) {
                    reply(groupOpenId, "§c你没有权限执行此指令");
                    return;
                }
                if (args.isEmpty() || "help".equalsIgnoreCase(args)) {
                    reply(groupOpenId, "§a=== 机器人管理 ===\n"
                            + "§7" + Config.commandPrefix + "bot reload - 重新连接机器人\n"
                            + "§7" + Config.commandPrefix + "bot status - 查看连接状态");
                    return;
                }
                String sub = args.trim().toLowerCase();
                if ("status".equals(sub) || "状态".equals(sub)) {
                    reply(groupOpenId, botStatusText());
                    return;
                }
                if (!"reload".equals(sub) && !"reconnect".equals(sub) && !"重连".equals(sub) && !"重启".equals(sub)) {
                    reply(groupOpenId, "§c未知子命令: " + args + "\n§7用法: " + Config.commandPrefix + "bot reload");
                    return;
                }
                reply(groupOpenId, "§e正在重新连接机器人...");
                final String gid = groupOpenId;
                new Thread(() -> {
                    String result;
                    try {
                        XingyueBot.restartBot();
                        for (int i = 0; i < 20; i++) {
                            if (XingyueBot.botClient != null && XingyueBot.botClient.isConnected()) break;
                            try { Thread.sleep(250); } catch (InterruptedException ie) { Thread.currentThread().interrupt(); break; }
                        }
                        result = botStatusText();
                    } catch (Exception e) {
                        XingyueBot.LOGGER.warn("bot reload failed: {}", e.getMessage());
                        result = "§c重连失败: " + e.getMessage();
                    }
                    reply(gid, result);
                }, "bot-reload").start();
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
                    // 执行指令并把控制台反馈收集起来回传群聊，
                    // 否则群里只能看到"指令已执行"，出没出错、有没有输出完全不知道
                    java.util.List<String> output = runCommandCaptured(server, withSlash);
                    StringBuilder sb = new StringBuilder("§a✔ 已执行 §f" + withSlash);
                    if (output.isEmpty()) {
                        sb.append("\n§7（该指令没有产生控制台输出）");
                    } else {
                        sb.append("\n§7控制台反馈:");
                        int shown = 0;
                        for (String line : output) {
                            if (shown >= 12) {
                                sb.append("\n§7…（共 ").append(output.size()).append(" 行，已省略）");
                                break;
                            }
                            sb.append("\n§f").append(line);
                            shown++;
                        }
                    }
                    reply(groupOpenId, sb.toString());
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
                    // 官方模式：用 QQ 号反查 member_openid 后调用 DELETE /v2/groups/{gid}/members/{openid}
                    String kickQQ = args.trim().replaceAll("\\[CQ:at,qq=(\\d+)\\]", "$1").replaceAll("@", "").trim();
                    java.util.regex.Matcher atQQ = java.util.regex.Pattern.compile("(\\d+)").matcher(kickQQ);
                    if (atQQ.find()) kickQQ = atQQ.group(1);
                    if (!kickQQ.matches("\\d+")) {
                        reply(groupOpenId, "§c请输入有效的QQ号");
                        return;
                    }
                    String openId = com.xingyuebot.bot.MemberCache.getOpenIdByQQ(kickQQ);
                    if (openId.isEmpty()) {
                        reply(groupOpenId, "§c没有找到该 QQ 对应的 openid，请先让对方在群里发一条消息");
                        return;
                    }
                    if (XingyueBot.botClient != null && XingyueBot.botClient.isConnected()) {
                        XingyueBot.botClient.kickMember(groupOpenId, openId);
                        reply(groupOpenId, "§a已尝试踢出QQ: " + kickQQ);
                    } else {
                        reply(groupOpenId, "§c机器人未连接");
                    }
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

    /**
     * 查询的地址是否就是本服。
     *
     * 只有查自己服时 TPS 才有意义；查别人服还显示本服 TPS 会误导。
     * 判断依据：主机名是否等于「MOTD 默认地址 / motd 地址 / 公网域名」，
     * 或者是否为本机回环地址。端口与协议会被忽略。
     */
    private static boolean isSelfAddress(String address) {
        String host = hostOf(address);
        if (host.isEmpty()) return false;
        if (host.equals("localhost") || host.equals("127.0.0.1") || host.equals("::1")) return true;
        String[] candidates = {Config.motdDefaultAddress, Config.motdAddress, Config.publicDomain};
        for (String cand : candidates) {
            String h = hostOf(cand);
            if (!h.isEmpty() && h.equalsIgnoreCase(host)) return true;
        }
        return false;
    }

    /** 从 "host:port" / "https://host/path" / "[::1]:25565" 中取出小写主机名 */
    private static String hostOf(String raw) {
        if (raw == null) return "";
        String s = raw.trim().toLowerCase(java.util.Locale.ROOT);
        if (s.isEmpty()) return "";
        int scheme = s.indexOf("://");
        if (scheme >= 0) s = s.substring(scheme + 3);
        int slash = s.indexOf('/');
        if (slash >= 0) s = s.substring(0, slash);
        if (s.startsWith("[")) {
            int end = s.indexOf(']');
            return end > 0 ? s.substring(1, end) : s;
        }
        int colon = s.lastIndexOf(':');
        if (colon > 0 && s.indexOf(':') == colon) s = s.substring(0, colon);
        return s;
    }

    private double getTPS(MinecraftServer server) {
        try {
            float avgMs = server.getAverageTickTimeNanos() / 1_000_000f;
            if (avgMs <= 0) return 20.0;
            double tps = 1000.0 / avgMs;
            return Math.min(20.0, Math.round(tps * 100.0) / 100.0);
        } catch (Exception e) {
            return 20.0;
        }
    }

    /** 当前机器人连接状态文本。 */
    private String botStatusText() {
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
                sendPrivate(player, "§7正在思考...");
                MinecraftServer server = ServerLifecycleHooks.getCurrentServer();
                XingyueBot.aiManager.chatAsync(aiContent, "mc:" + playerName,
                    resp -> {
                        if (server == null) return;
                        server.execute(() -> {
                            ServerPlayer to = server.getPlayerList().getPlayerByName(playerName);
                            // 回答只私信给提问者（/msg 式），不进公屏、不推 QQ
                            if (to != null) sendPrivate(to, formatAiPrivate(resp));
                        });
                    },
                    err -> {
                        if (server == null) { sendPrivate(player, "§c" + err); return; }
                        server.execute(() -> {
                            ServerPlayer to = server.getPlayerList().getPlayerByName(playerName);
                            if (to != null) sendPrivate(to, "§c" + err);
                        });
                    }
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
        notifyPlayerEvent(name, "加入了游戏", "§e" + name + " 加入了游戏");
    }

    @SubscribeEvent
    public void onPlayerLeave(PlayerEvent.PlayerLoggedOutEvent event) {
        if (!Config.notifyLeave) return;
        String name = event.getEntity().getName().getString();
        notifyPlayerEvent(name, "离开了游戏", "§e" + name + " 离开了游戏");
    }

    @SubscribeEvent
    public void onPlayerDeath(LivingDeathEvent event) {
        if (!Config.notifyDeath) return;
        if (!(event.getEntity() instanceof Player)) return;
        Component deathMsg = event.getEntity().getCombatTracker().getDeathMessage();
        String raw = deathMsg.getString();
        notifyPlayerEvent(event.getEntity().getName().getString(), "死亡", "§c" + raw);
    }

    /**
     * 进出服 / 死亡通知：走「游戏内」「QQ」两条独立通道，各自套用后台的模板。
     *
     * @param playerName 玩家名
     * @param eventText  事件短语（加入了游戏 / 离开了游戏 / 死亡）
     * @param rawMessage 完整原始消息（已带颜色，作为 {message} 使用）
     */
    private void notifyPlayerEvent(String playerName, String eventText, String rawMessage) {
        String qq = applyNotifyFormat(Config.notifyFormatQQ, playerName, eventText, rawMessage);
        if (qq != null && !qq.isBlank()) sendToQQ(qq);

        if (!Config.notifyGameEnabled) return;
        MinecraftServer server = ServerLifecycleHooks.getCurrentServer();
        if (server == null) return;
        String inGame = applyNotifyFormat(Config.notifyFormatGame, playerName, eventText, rawMessage);
        if (inGame == null || inGame.isBlank()) return;
        server.getPlayerList().broadcastSystemMessage(Component.literal(inGame), false);
    }

    /** 替换通知模板占位符 */
    private String applyNotifyFormat(String tpl, String playerName, String eventText, String rawMessage) {
        if (tpl == null) return null;
        return tpl
                .replace("{player}", playerName == null ? "" : playerName)
                .replace("{event}", eventText == null ? "" : eventText)
                .replace("{message}", rawMessage == null ? "" : rawMessage)
                .replace("{server}", Config.serverName == null ? "" : Config.serverName);
    }

    /** 游戏内 AI 私信内容：套用「AI 私信格式」模板 */
    private String formatAiPrivate(String reply) {
        String tpl = Config.aiPrivateFormat;
        if (tpl == null || tpl.isBlank()) tpl = "§d{name} §7私信你: §f{reply}";
        return tpl.replace("{name}", Config.aiResponseName == null ? "AI" : Config.aiResponseName)
                  .replace("{reply}", reply == null ? "" : reply);
    }

    /**
     * 私信式发送：只有该玩家能看到，等价于点对点 /msg，不进公屏也不推 QQ。
     * 用 sendSystemMessage 而不是 broadcastSystemMessage，是这里「不公开」的关键。
     */
    private void sendPrivate(ServerPlayer player, String text) {
        if (player == null || text == null || text.isEmpty()) return;
        player.sendSystemMessage(Component.literal(text));
    }

    private void sendToQQ(String message) {
        if (XingyueBot.botClient == null || !XingyueBot.botClient.isConnected()) return;
        String clean = message.replaceAll("§[0-9a-fklmnor]", "").trim();
        if (!clean.isEmpty()) {
            XingyueBot.messageBuffer.add("server", "服务器", clean);
        }
        for (String groupId : Config.qqBotGroupIds) {
            // 有最近的入站消息时走被动回复，避开官方"主动消息需权限"的限制
            XingyueBot.botClient.sendGroupMessageSmart(groupId, message);
        }
    }

    /** 当前正在处理的入站消息上下文（官方模式被动回复需要 msg_id / event_id） */
    private static final ThreadLocal<String> CUR_MSG_ID = new ThreadLocal<>();
    private static final ThreadLocal<String> CUR_EVT_ID = new ThreadLocal<>();

    private void reply(String groupOpenId, String message) {
        String mid = CUR_MSG_ID.get();
        String eid = CUR_EVT_ID.get();
        if ((mid != null && !mid.isEmpty()) || (eid != null && !eid.isEmpty())) {
            reply(groupOpenId, message, mid == null ? "" : mid, eid == null ? "" : eid);
            return;
        }
        // 不在入站消息上下文里（异步任务等）：交给智能通道，尽量走被动回复
        if (!"napcatqq".equals(Config.botMode) && !Config.qqBotGroupIds.contains(groupOpenId)) return;
        if (XingyueBot.botClient != null && XingyueBot.botClient.isConnected()) {
            String clean = message.replaceAll("§[0-9a-fklmnor]", "").trim();
            if (!clean.isEmpty()) XingyueBot.messageBuffer.add("qq", "机器人", clean);
            XingyueBot.botClient.sendGroupMessageSmart(groupOpenId, message);
        }
    }

    /**
     * 执行一条服务器指令，并把指令的反馈文本收集起来（用于回传 QQ 群）。
     *
     * 原理：用一个只收集 sendSystemMessage 的 CommandSource 包一层 CommandSourceStack，
     * 指令的所有成功/失败提示都会流到这个 source 上，而不是只写进服务器控制台。
     */
    private static java.util.List<String> runCommandCaptured(MinecraftServer server, String command) {
        java.util.List<String> out = new java.util.ArrayList<>();
        net.minecraft.commands.CommandSourceStack base = server.createCommandSourceStack();

        net.minecraft.commands.CommandSource capture = new net.minecraft.commands.CommandSource() {
            @Override
            public void sendSystemMessage(Component component) {
                if (component == null) return;
                String s = component.getString();
                if (s == null) return;
                s = s.replaceAll("§[0-9a-fk-orx]", "").trim();
                if (!s.isEmpty()) out.add(s);
            }

            @Override
            public boolean acceptsSuccess() { return true; }

            @Override
            public boolean acceptsFailure() { return true; }

            @Override
            public boolean shouldInformAdmins() { return false; }
        };

        net.minecraft.commands.CommandSourceStack stack = new net.minecraft.commands.CommandSourceStack(
                capture,
                base.getPosition(),
                base.getRotation(),
                base.getLevel(),
                4,
                "QQ-Console",
                Component.literal("QQ-Console"),
                server,
                null);

        server.getCommands().performPrefixedCommand(stack, command);
        return out;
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

    /** 读取自定义指令配置的图片：支持 /image-host/file/<id> 与 http(s) 链接 */
    private byte[] loadCmdImage(String image) {
        try {
            if (image == null) return null;
            String url = image.trim();
            if (url.isEmpty()) return null;
            java.util.regex.Matcher m = java.util.regex.Pattern.compile("/image-host/file/([A-Za-z0-9_-]+)").matcher(url);
            if (m.find()) {
                ImageHostStore.ImageEntry entry = ImageHostStore.getById(m.group(1));
                if (entry != null) {
                    byte[] local = ImageHostStore.readContent(entry);
                    if (local != null && local.length > 0) return local;
                    if (entry.tgId != null) {
                        String tg = ImageHostStore.getTgFileUrl(entry.tgId);
                        if (tg != null) return httpGetBytes(tg);
                    }
                }
            }
            if (url.startsWith("http://") || url.startsWith("https://")) return httpGetBytes(url);
            if (url.startsWith("/")) {
                int port = Config.webPort > 0 ? Config.webPort : 8080;
                return httpGetBytes("http://127.0.0.1:" + port + url);
            }
        } catch (Exception e) {
            XingyueBot.LOGGER.warn("loadCmdImage failed: {}", e.getMessage());
        }
        return null;
    }

    private byte[] httpGetBytes(String url) {
        try {
            java.net.HttpURLConnection conn = (java.net.HttpURLConnection) java.net.URI.create(url).toURL().openConnection();
            conn.setConnectTimeout(5000);
            conn.setReadTimeout(10000);
            conn.setRequestProperty("User-Agent", "XingyueBot/1.4");
            if (conn.getResponseCode() != 200) return null;
            try (java.io.InputStream in = conn.getInputStream()) {
                return in.readAllBytes();
            }
        } catch (Exception e) {
            return null;
        }
    }
}
