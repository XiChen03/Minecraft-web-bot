package com.xingyuebot;

import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.List;

public class Config {
    public static int webPort = 8080;
    public static String qqBotAppId = "";
    public static String qqBotAppSecret = "";
    public static String qqBotToken = "";
    public static List<String> qqBotGroupIds = List.of("CCBADFC2349E64B87CFFE18A6422B279");
    public static String mcToQQFormat = "[MC] {player}: {message}";
    public static String qqToMCFormat = "搂b[QQ] 搂f{sender}搂7: {message}";
    public static boolean notifyJoin = true;
    public static boolean notifyLeave = true;
    public static boolean notifyDeath = true;
    public static String serverName = "Xingyue Server";
    /** MOTD 卡片标题（可在 Web 后台修改） */
    public static String motdCardTitle = "鏄熺帴鏈湢鏌ユ湇绯荤粺";
    public static String commandPrefix = "/";
    public static List<String> qqAdmins = List.of();
    public static boolean signInEnabled = true;
    public static int signInMinCoins = 50;
    public static int signInMaxCoins = 200;
    public static int signInBonusMinCoins = 100;
    public static int signInBonusMaxCoins = 500;
    public static int signInCycleDays = 5;
    public static boolean aiEnabled = false;
    public static String aiEndpoint = "https://api.siliconflow.cn/v1/chat/completions";
    public static String aiModel = "Pro/deepseek-ai/DeepSeek-V3.2-Exp";
    public static String aiApiKey = "";
    public static String aiSystemPrompt = "你是一个友好、乐于助人的 Minecraft 服务器助手。";
    public static double aiTemperature = 0.7;
    public static int aiMaxTokens = 1024;
    public static String aiPrefix = "#";
    public static String aiResponseName = "AI";
    public static String aiProvider = "custom";
    public static boolean aiWebSearch = false;
    public static String aiSearchMode = "bing";
    public static String aiSearchEngine = "https://www.googleapis.com/customsearch/v1";
    public static String aiSearchApiKey = "";
    public static String aiSearchEngineId = "";
    public static String qqBotMemberId = "";
    public static String qqBotSavedConnections = "[]";
    public static String smtpProvider = "qq";   // qq / 163 / outlook
    public static String smtpEmail = "";
    public static String smtpAuthCode = "";
    public static String smtpSenderName = "";
    public static String smtpSubject = "";
    public static boolean sslEnabled = false;
    public static String sslCertPem = "";   // PEM 璇佷功鍐呭
    public static String sslKeyPem = "";    // PEM 绉侀挜鍐呭
    public static String publicDomain = "";
    public static boolean motdEnabled = false;
    public static String motdAddress = "";
    public static boolean motdQueryEnabled = true;
    public static String motdDefaultAddress = "";
    public static boolean kickEnabled = true;
    public static boolean likeEnabled = true;

    // ===== RCON 浜掗€?=====
    public static boolean rconEnabled = false;
    public static String rconHost = "127.0.0.1";
    public static int rconPort = 25575;
    public static String rconPassword = "";
    /** 目标服务器的日志路径（相对或绝对），用于"游戏→QQ"事件监听 */
    public static String rconLogPath = "logs/latest.log";
    /** 加币指令模板，{player}/{amount} 占位。例如："/sellbox add {player} {amount}" */
    public static String rconCoinAddCmd = "";
    /** 是否把游戏内聊天/进出/死亡事件推送给 QQ？ */
    public static boolean rconEventToQQ = true;
    /** 目标 QQ 群（逗号分隔 openId/群号）。为空则使用 qqBotGroupIds */
    public static String rconTargetGroups = "";
    public static boolean forceBindEnabled = false;
    public static String botMode = "qqbot";
    /** 是否接受 QQ 开放平台新的 HTTP 事件回调（Webhook）？ */
    public static boolean qbotWebhookEnabled = false;
    /** Webhook 回调地址路径（需配到 QQ 开放平台，公网 HTTPS） */
    public static String qbotCallbackPath = "/qbot/callback";
    public static String napcatqqWsUrl = "";
    public static String napcatqqHttpUrl = "";
    public static String napcatqqToken = "";
    public static String napcatqqHttpToken = "";
    public static String btnNameServer = "馃枼";
    public static String videoPageLogo = "瑙嗛鎾斁";
    public static String videoBtnLabel = "馃幀 瑙嗛";
    public static String btnNameMsg = "馃挰";
    public static String btnNameQuick = "馃敆 蹇嵎閾炬帴";
    public static String btnTitleServer = "服务器状态";
    public static String btnTitleMsg = "瀹炴椂娑堟伅鏃ュ織";
    public static String btnTitleNav = "快速链接";
    public static String btnTitleGuide = "鏁欑▼";
    public static String btnNameOwner = "馃憫";
    public static String btnTitleOwner = "鏈嶄富";
    public static boolean btnShowServer = true;
    public static boolean btnShowMsg = true;
    public static boolean btnShowOwner = true;
    public static boolean btnShowNav = true;
    public static boolean btnShowGuide = true;
    public static String ownerLink = "";
    public static boolean btnShowGuestServer = false;
    public static boolean btnShowGuestMsg = false;
    public static boolean btnShowGuestNav = false;
    public static boolean btnShowGuestOwner = false;
    public static boolean btnShowGuestGuide = false;
    public static boolean btnShowAdminServer = true;
    public static boolean btnShowAdminMsg = true;
    public static boolean btnShowAdminNav = true;
    public static boolean btnShowAdminOwner = true;
    public static boolean btnShowAdminGuide = true;
    public static String serverIp = "play.xingyueserver.com";

    public static void load() {
        JsonObject json = ConfigStore.load();
        webPort = getInt(json, "webPort", 8080);
        qqBotAppId = getString(json, "qqBotAppId", "");
        qqBotAppSecret = getString(json, "qqBotAppSecret", "");
        qqBotToken = getString(json, "qqBotToken", "");
        qqBotGroupIds = getStringList(json, "qqBotGroupIds", List.of("CCBADFC2349E64B87CFFE18A6422B279"));
        mcToQQFormat = getString(json, "mcToQQFormat", "[MC] {player}: {message}");
        qqToMCFormat = getString(json, "qqToMCFormat", "搂b[QQ] 搂f{sender}搂7: {message}");
        notifyJoin = getBool(json, "notifyPlayerJoin", true);
        notifyLeave = getBool(json, "notifyPlayerLeave", true);
        notifyDeath = getBool(json, "notifyPlayerDeath", true);
        serverName = getString(json, "serverName", "Xingyue Server");
        motdCardTitle = getString(json, "motdCardTitle", "鏄熺帴鏈湢鏌ユ湇绯荤粺");
        commandPrefix = getString(json, "commandPrefix", "/");
        qqAdmins = getStringList(json, "qqAdmins", List.of());
        signInEnabled = getBool(json, "signInEnabled", true);
        signInMinCoins = getInt(json, "signInMinCoins", 50);
        signInMaxCoins = getInt(json, "signInMaxCoins", 200);
        signInBonusMinCoins = getInt(json, "signInBonusMinCoins", 100);
        signInBonusMaxCoins = getInt(json, "signInBonusMaxCoins", 500);
        signInCycleDays = getInt(json, "signInCycleDays", 5);
        aiEnabled = getBool(json, "aiEnabled", false);
        aiEndpoint = getString(json, "aiEndpoint", "https://api.siliconflow.cn/v1/chat/completions");
        aiModel = getString(json, "aiModel", "Pro/deepseek-ai/DeepSeek-V3.2-Exp");
        aiApiKey = getString(json, "aiApiKey", "");
        aiSystemPrompt = getString(json, "aiSystemPrompt", "你是一个友好、乐于助人的 Minecraft 服务器助手。");
        aiTemperature = getDouble(json, "aiTemperature", 0.7);
        aiMaxTokens = getInt(json, "aiMaxTokens", 1024);
        aiPrefix = getString(json, "aiPrefix", "#");
        aiResponseName = getString(json, "aiResponseName", "AI");
        aiProvider = getString(json, "aiProvider", "custom");
        aiWebSearch = getBool(json, "aiWebSearch", false);
        aiSearchMode = getString(json, "aiSearchMode", "bing");
        aiSearchEngine = getString(json, "aiSearchEngine", "https://www.googleapis.com/customsearch/v1");
        aiSearchApiKey = getString(json, "aiSearchApiKey", "");
        aiSearchEngineId = getString(json, "aiSearchEngineId", "");
        qqBotMemberId = getString(json, "qqBotMemberId", "");
        qqBotSavedConnections = getString(json, "qqBotSavedConnections", "[]");
        smtpProvider = getString(json, "smtpProvider", "qq");
        smtpEmail = getString(json, "smtpEmail", "");
        smtpAuthCode = getString(json, "smtpAuthCode", "");
        smtpSenderName = getString(json, "smtpSenderName", "");
        smtpSubject = getString(json, "smtpSubject", "");
        sslEnabled = getBool(json, "sslEnabled", false);
        sslCertPem = getString(json, "sslCertPem", "");
        sslKeyPem = getString(json, "sslKeyPem", "");
        publicDomain = getString(json, "publicDomain", "");
        motdEnabled = getBool(json, "motdEnabled", false);
        motdAddress = getString(json, "motdAddress", "");
        motdQueryEnabled = getBool(json, "motdQueryEnabled", true);
        motdDefaultAddress = getString(json, "motdDefaultAddress", "");
        kickEnabled = getBool(json, "kickEnabled", true);
        likeEnabled = getBool(json, "likeEnabled", true);
        rconEnabled = getBool(json, "rconEnabled", false);
        rconHost = getString(json, "rconHost", "127.0.0.1");
        rconPort = getInt(json, "rconPort", 25575);
        rconPassword = getString(json, "rconPassword", "");
        rconLogPath = getString(json, "rconLogPath", "logs/latest.log");
        rconCoinAddCmd = getString(json, "rconCoinAddCmd", "");
        rconEventToQQ = getBool(json, "rconEventToQQ", true);
        rconTargetGroups = getString(json, "rconTargetGroups", "");
        botMode = getString(json, "botMode", "qqbot");
        // 鍏煎鏃х増 "qqofficial" 鍊?        if ("qqofficial".equals(botMode)) botMode = "qqbot";
        qbotWebhookEnabled = getBool(json, "qbotWebhookEnabled", false);
        qbotCallbackPath = getString(json, "qbotCallbackPath", "/qbot/callback");
        napcatqqWsUrl = getString(json, "napcatqqWsUrl", "");
        napcatqqHttpUrl = getString(json, "napcatqqHttpUrl", "");
        napcatqqToken = getString(json, "napcatqqToken", "");
        napcatqqHttpToken = getString(json, "napcatqqHttpToken", "");
        btnNameServer = getString(json, "btnNameServer", "馃枼");
        videoPageLogo = getString(json, "videoPageLogo", "瑙嗛鎾斁");
        videoBtnLabel = getString(json, "videoBtnLabel", "馃幀 瑙嗛");
        btnNameMsg = getString(json, "btnNameMsg", "馃挰");
        btnNameQuick = getString(json, "btnNameQuick", "馃敆 蹇嵎閾炬帴");
        btnTitleServer = getString(json, "btnTitleServer", "服务器状态");
        btnTitleMsg = getString(json, "btnTitleMsg", "瀹炴椂娑堟伅鏃ュ織");
        btnTitleNav = getString(json, "btnTitleNav", "快速链接");
        btnTitleGuide = getString(json, "btnTitleGuide", "鏁欑▼");
        btnNameOwner = getString(json, "btnNameOwner", "馃憫");
        btnTitleOwner = getString(json, "btnTitleOwner", "鏈嶄富");
        btnShowServer = getBool(json, "btnShowServer", true);
        btnShowMsg = getBool(json, "btnShowMsg", true);
        btnShowOwner = getBool(json, "btnShowOwner", true);
        btnShowNav = getBool(json, "btnShowNav", true);
        btnShowGuide = getBool(json, "btnShowGuide", true);
        ownerLink = getString(json, "ownerLink", "");
        forceBindEnabled = getBool(json, "forceBindEnabled", false);
        btnShowGuestServer = getBool(json, "btnShowGuestServer", false);
        btnShowGuestMsg = getBool(json, "btnShowGuestMsg", false);
        btnShowGuestNav = getBool(json, "btnShowGuestNav", false);
        btnShowGuestOwner = getBool(json, "btnShowGuestOwner", false);
        btnShowGuestGuide = getBool(json, "btnShowGuestGuide", false);
        btnShowAdminServer = getBool(json, "btnShowAdminServer", true);
        btnShowAdminMsg = getBool(json, "btnShowAdminMsg", true);
        btnShowAdminNav = getBool(json, "btnShowAdminNav", true);
        btnShowAdminOwner = getBool(json, "btnShowAdminOwner", true);
        btnShowAdminGuide = getBool(json, "btnShowAdminGuide", true);
        serverIp = getString(json, "serverIp", "play.xingyueserver.com");
    }

    public static void save() {
        JsonObject json = new JsonObject();
        json.addProperty("webPort", webPort);
        json.addProperty("qqBotAppId", qqBotAppId);
        json.addProperty("qqBotAppSecret", qqBotAppSecret);
        json.addProperty("qqBotToken", qqBotToken);
        json.add("qqBotGroupIds", listToJsonArray(qqBotGroupIds));
        json.addProperty("mcToQQFormat", mcToQQFormat);
        json.addProperty("qqToMCFormat", qqToMCFormat);
        json.addProperty("notifyPlayerJoin", notifyJoin);
        json.addProperty("notifyPlayerLeave", notifyLeave);
        json.addProperty("notifyPlayerDeath", notifyDeath);
        json.addProperty("serverName", serverName);
        json.addProperty("motdCardTitle", motdCardTitle);
        json.addProperty("commandPrefix", commandPrefix);
        json.add("qqAdmins", listToJsonArray(qqAdmins));
        json.addProperty("signInEnabled", signInEnabled);
        json.addProperty("signInMinCoins", signInMinCoins);
        json.addProperty("signInMaxCoins", signInMaxCoins);
        json.addProperty("signInBonusMinCoins", signInBonusMinCoins);
        json.addProperty("signInBonusMaxCoins", signInBonusMaxCoins);
        json.addProperty("signInCycleDays", signInCycleDays);
        json.addProperty("aiEnabled", aiEnabled);
        json.addProperty("aiEndpoint", aiEndpoint);
        json.addProperty("aiModel", aiModel);
        json.addProperty("aiApiKey", aiApiKey);
        json.addProperty("aiSystemPrompt", aiSystemPrompt);
        json.addProperty("aiTemperature", aiTemperature);
        json.addProperty("aiMaxTokens", aiMaxTokens);
        json.addProperty("aiPrefix", aiPrefix);
        json.addProperty("aiResponseName", aiResponseName);
        json.addProperty("aiProvider", aiProvider);
        json.addProperty("aiWebSearch", aiWebSearch);
        json.addProperty("aiSearchMode", aiSearchMode);
        json.addProperty("aiSearchEngine", aiSearchEngine);
        json.addProperty("aiSearchApiKey", aiSearchApiKey);
        json.addProperty("aiSearchEngineId", aiSearchEngineId);
        json.addProperty("qqBotMemberId", qqBotMemberId);
        json.addProperty("qqBotSavedConnections", qqBotSavedConnections);
        json.addProperty("smtpProvider", smtpProvider);
        json.addProperty("smtpEmail", smtpEmail);
        json.addProperty("smtpAuthCode", smtpAuthCode);
        json.addProperty("smtpSenderName", smtpSenderName);
        json.addProperty("smtpSubject", smtpSubject);
        json.addProperty("sslEnabled", sslEnabled);
        json.addProperty("sslCertPem", sslCertPem);
        json.addProperty("sslKeyPem", sslKeyPem);
        json.addProperty("botMode", botMode);
        json.addProperty("qbotWebhookEnabled", qbotWebhookEnabled);
        json.addProperty("qbotCallbackPath", qbotCallbackPath);
        json.addProperty("napcatqqWsUrl", napcatqqWsUrl);
        json.addProperty("napcatqqHttpUrl", napcatqqHttpUrl);
        json.addProperty("napcatqqToken", napcatqqToken);
        json.addProperty("napcatqqHttpToken", napcatqqHttpToken);
        json.addProperty("publicDomain", publicDomain);
        json.addProperty("motdEnabled", motdEnabled);
        json.addProperty("motdAddress", motdAddress);
        json.addProperty("motdQueryEnabled", motdQueryEnabled);
        json.addProperty("motdDefaultAddress", motdDefaultAddress);
        json.addProperty("kickEnabled", kickEnabled);
        json.addProperty("likeEnabled", likeEnabled);
        json.addProperty("rconEnabled", rconEnabled);
        json.addProperty("rconHost", rconHost);
        json.addProperty("rconPort", rconPort);
        json.addProperty("rconPassword", rconPassword);
        json.addProperty("rconLogPath", rconLogPath);
        json.addProperty("rconCoinAddCmd", rconCoinAddCmd);
        json.addProperty("rconEventToQQ", rconEventToQQ);
        json.addProperty("rconTargetGroups", rconTargetGroups);
        json.addProperty("btnNameServer", btnNameServer);
        json.addProperty("videoPageLogo", videoPageLogo);
        json.addProperty("videoBtnLabel", videoBtnLabel);
        json.addProperty("btnNameMsg", btnNameMsg);
        json.addProperty("btnNameQuick", btnNameQuick);
        json.addProperty("btnTitleServer", btnTitleServer);
        json.addProperty("btnTitleMsg", btnTitleMsg);
        json.addProperty("btnTitleNav", btnTitleNav);
        json.addProperty("btnTitleGuide", btnTitleGuide);
        json.addProperty("btnNameOwner", btnNameOwner);
        json.addProperty("btnTitleOwner", btnTitleOwner);
        json.addProperty("btnShowServer", btnShowServer);
        json.addProperty("btnShowMsg", btnShowMsg);
        json.addProperty("btnShowOwner", btnShowOwner);
        json.addProperty("btnShowNav", btnShowNav);
        json.addProperty("btnShowGuide", btnShowGuide);
        json.addProperty("ownerLink", ownerLink);
        json.addProperty("forceBindEnabled", forceBindEnabled);
        json.addProperty("btnShowGuestServer", btnShowGuestServer);
        json.addProperty("btnShowGuestMsg", btnShowGuestMsg);
        json.addProperty("btnShowGuestNav", btnShowGuestNav);
        json.addProperty("btnShowGuestOwner", btnShowGuestOwner);
        json.addProperty("btnShowGuestGuide", btnShowGuestGuide);
        json.addProperty("btnShowAdminServer", btnShowAdminServer);
        json.addProperty("btnShowAdminMsg", btnShowAdminMsg);
        json.addProperty("btnShowAdminNav", btnShowAdminNav);
        json.addProperty("btnShowAdminOwner", btnShowAdminOwner);
        json.addProperty("btnShowAdminGuide", btnShowAdminGuide);
        json.addProperty("serverIp", serverIp);
        ConfigStore.save(json);
    }

    private static String getString(JsonObject json, String key, String def) {
        return json.has(key) ? json.get(key).getAsString() : def;
    }

    private static int getInt(JsonObject json, String key, int def) {
        return json.has(key) ? json.get(key).getAsInt() : def;
    }

    private static double getDouble(JsonObject json, String key, double def) {
        return json.has(key) ? json.get(key).getAsDouble() : def;
    }

    private static boolean getBool(JsonObject json, String key, boolean def) {
        return json.has(key) ? json.get(key).getAsBoolean() : def;
    }

    private static List<String> getStringList(JsonObject json, String key, List<String> def) {
        if (!json.has(key)) return def;
        var arr = json.getAsJsonArray(key);
        List<String> list = new ArrayList<>();
        arr.forEach(e -> list.add(e.getAsString()));
        return list;
    }

    private static com.google.gson.JsonArray listToJsonArray(List<String> list) {
        com.google.gson.JsonArray arr = new com.google.gson.JsonArray();
        list.forEach(arr::add);
        return arr;
    }
}
