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
import com.xingyuebot.bridge.ChatBridge;
import com.xingyuebot.bridge.BindManager;
import com.xingyuebot.bridge.BindEnforcer;
import com.xingyuebot.bridge.SignInManager;
import com.xingyuebot.bridge.AiManager;
import com.xingyuebot.command.ModCommands;
import net.minecraftforge.common.MinecraftForge;

/**
 * XingyueBot 鏈嶅姟瀹瑰櫒锛團orge 妯＄粍褰㈡€侊級銆? * 鐢?{@link ForgeBootstrap} 鍦?mod 鍒濆鍖栨椂鍚姩銆? */
public class XingyueBot {
    public static final Logger LOGGER = LoggerFactory.getLogger(XingyueBot.class);

    public static QQBotClient qqBotClient;
    public static NapCatClient napCatClient;
    public static java.util.concurrent.ConcurrentHashMap<String, String> napCatLiked = new java.util.concurrent.ConcurrentHashMap<>();
    /** Points to whichever client is currently active (qqBotClient or napCatClient). */
    public static QQBotClient botClient;
    public static WebServer webServer;
    public static ChatBridge chatBridge;
    public static BindManager bindManager;
    public static AuthManager authManager;
    public static MessageBuffer messageBuffer;
    public static SignInManager signInManager;
    public static AiManager aiManager;

    public static void startServices() {
        try {
            com.xingyuebot.bot.WebhookHandler.warmup();
            AiProvidersStore.load();
            MemberCache.load();
            authManager = new AuthManager();
            BlogStore.load();
            messageBuffer = new MessageBuffer();
            bindManager = new BindManager();
            signInManager = new SignInManager();
            aiManager = new AiManager();
            MinecraftForge.EVENT_BUS.register(signInManager);
            MinecraftForge.EVENT_BUS.register(ModCommands.class);
            initBotClient();
            webServer = new WebServer();
            webServer.start();
            chatBridge = new ChatBridge();
            MinecraftForge.EVENT_BUS.register(chatBridge);
            MinecraftForge.EVENT_BUS.register(new BindEnforcer());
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
        if (chatBridge != null) {
            if (qqBotClient != null) qqBotClient.setOnGroupMessage(chatBridge::onQQGroupMessage);
            if (qqBotClient != null) qqBotClient.setOnC2CMessage(chatBridge::onQQC2CMessage);
            if (napCatClient != null) napCatClient.setOnGroupMessage(chatBridge::onQQGroupMessage);
            if (napCatClient != null) napCatClient.setOnC2CMessage(chatBridge::onQQC2CMessage);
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
        if (chatBridge != null) {
            MinecraftForge.EVENT_BUS.unregister(chatBridge);
        }
    }


}
