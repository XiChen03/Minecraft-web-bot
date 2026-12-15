package com.xingyuebot;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import com.xingyuebot.web.WebServer;
import com.xingyuebot.web.AuthManager;
import com.xingyuebot.web.BlogStore;
import com.xingyuebot.web.MessageBuffer;
import com.xingyuebot.bot.QQBotClient;
import com.xingyuebot.bot.MemberCache;
import com.xingyuebot.bot.BotClient;
import com.xingyuebot.bot.NapCatClient;
import com.xingyuebot.bridge.MessageRouter;
import com.xingyuebot.bridge.SignInManager;
import com.xingyuebot.bridge.AiManager;
import com.xingyuebot.rcon.RconLink;

/**
 * XingyueBot 独立运行容器。
 * 不再依赖 Minecraft/Forge，作为普通 Java 应用由 {@link Main} 启动。
 */
public class XingyueBot {
    public static final Logger LOGGER = LoggerFactory.getLogger(XingyueBot.class);

    public static QQBotClient qqBotClient;
    public static NapCatClient napCatClient;
    public static java.util.concurrent.ConcurrentHashMap<String, String> napCatLiked = new java.util.concurrent.ConcurrentHashMap<>();
    /** Points to whichever client is currently active (qqBotClient or napCatClient). */
    public static QQBotClient botClient;
    public static WebServer webServer;
    public static MessageRouter messageRouter;
    public static AuthManager authManager;
    public static MessageBuffer messageBuffer;
    public static SignInManager signInManager;
    public static AiManager aiManager;
    public static RconLink rconLink;

    public static void startServices() {
        try {
            com.xingyuebot.bot.WebhookHandler.warmup();
            AiProvidersStore.load();
            MemberCache.load();
            authManager = new AuthManager();
            BlogStore.load();
            com.xingyuebot.rcon.RconBinds.load();
            messageBuffer = new MessageBuffer();
            signInManager = new SignInManager();
            aiManager = new AiManager();
            initBotClient();
            webServer = new WebServer();
            webServer.start();
            messageRouter = new MessageRouter();
            // RCON 互通（如需）
            rconLink = new RconLink((groups, msg) -> {
                var bc = botClient;
                if (bc != null && bc.isConnected()) {
                    var sendList = groups.isEmpty() ? Config.qqBotGroupIds : groups;
                    for (String g : sendList) {
                        bc.sendGroupMessage(g, msg);
                    }
                }
            });
            rconLink.start();
            if (qqBotClient != null && Config.qbotWebhookEnabled) {
                qqBotClient.initForWebhook();
            } else {
                if (qqBotClient != null) qqBotClient.connect();
            }
            if (napCatClient != null) napCatClient.connect();
            com.xingyuebot.bridge.BotScheduler.start();
            com.xingyuebot.web.BackupManager.start();
            LOGGER.info("XingyueBot services started successfully");
        } catch (Exception e) {
            LOGGER.error("Failed to start XingyueBot services", e);
        }
    }

    public static void restartBot() {
        stopBotClient();
        initBotClient();
        if (messageRouter != null) {
            if (qqBotClient != null) qqBotClient.setOnGroupMessage(messageRouter::onQQGroupMessage);
            if (qqBotClient != null) qqBotClient.setOnC2CMessage(messageRouter::onQQC2CMessage);
            if (napCatClient != null) napCatClient.setOnGroupMessage(messageRouter::onQQGroupMessage);
            if (napCatClient != null) napCatClient.setOnC2CMessage(messageRouter::onQQC2CMessage);
        }
        if (qqBotClient != null && Config.qbotWebhookEnabled) qqBotClient.initForWebhook();
        else if (qqBotClient != null) qqBotClient.connect();
        if (napCatClient != null) napCatClient.connect();
    }

    private static void initBotClient() {
        if ("napcatqq".equals(Config.botMode)) {
            qqBotClient = null;
            napCatClient = new NapCatClient();
            botClient = napCatClient;
        } else {
            qqBotClient = new QQBotClient();
            napCatClient = null;
            botClient = qqBotClient;
        }
    }

    private static void stopBotClient() {
        if (qqBotClient != null) { qqBotClient.stop(); qqBotClient = null; }
        if (napCatClient != null) { napCatClient.stop(); napCatClient = null; }
    }

    public static void stopServices() {
        com.xingyuebot.bridge.BotScheduler.stop();
        com.xingyuebot.web.BackupManager.stop();
        stopBotClient();
        if (aiManager != null) aiManager.shutdown();
        if (webServer != null) webServer.stop();
        if (rconLink != null) rconLink.stop();
    }


}
