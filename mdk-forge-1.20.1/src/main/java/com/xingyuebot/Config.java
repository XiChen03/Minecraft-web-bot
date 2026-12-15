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
    public static String qqToMCFormat = "§b[QQ] §f{sender}§7: {message}";
    public static boolean notifyJoin = true;
    public static boolean notifyLeave = true;
    public static boolean notifyDeath = true;
    /**
     * 进出服/死亡通知：游戏内公告格式。
     * 占位符：{player} 玩家名 / {event} 事件 / {message} 完整消息 / {server} 服务器名
     */
    public static String notifyFormatGame = "§7[§b{server}§7] §f{message}";
    /** 进出服/死亡通知：QQ 群格式（占位符同上）。默认 {message}，与旧版输出一致 */
    public static String notifyFormatQQ = "{message}";
    /**
     * 是否在游戏内也公告进出服/死亡。
     * 原版本身就会提示进服与死亡，默认关闭以免刷屏；需要自定义时再打开。
     */
    public static boolean notifyGameEnabled = false;
    /**
     * 游戏内 AI 回答的私信格式（/msg 式，仅提问者可见）。
     * 占位符：{name} 回复名称 / {reply} 回答内容
     */
    public static String aiPrivateFormat = "§d{name} §7私信你: §f{reply}";

    // ===== 绑定验证提示（QQ 发起 → 游戏内确认 / 游戏内发起 → QQ 确认） =====
    // 占位符：{code} 验证码 / {player} 游戏ID / {qq} QQ号 / {confirm} 确认指令 / {prefix} 指令前缀 / {at} @提醒
    /** 游戏内：收到「QQ 发起绑定」的验证码提示 */
    public static String bindCodeGame = "§e=== 绑定请求 ===\n§7你的QQ号正在发起绑定\n§7验证码: §6{code}\n§7请输入 §6{confirm} {code} §7完成绑定";
    /** QQ：发起绑定后回复「验证码已私信给玩家」 */
    public static String bindAskQQ = "§a已发起绑定请求！验证码已私信发送给 §e{player}";
    /** QQ：游戏内发起绑定后，发到群里的带验证码提示 */
    public static String bindCodeQQ = "{at} [{player}] 向你发起绑定，验证码: {code}，同意则输入 {confirm} {code}";
    /** 游戏内：发起绑定后回复「已发起，验证码」 */
    public static String bindAskGame = "§a已发起绑定请求！验证码: §6{code}";
    /** 游戏内：绑定成功 */
    public static String bindSuccessGame = "§a✅ 绑定成功！QQ已关联游戏ID §e{player}";
    /** QQ：绑定成功 */
    public static String bindSuccessQQ = "§a绑定成功！QQ §e{qq} §a↔ §e{player}";

    // ===== 未绑定玩家提示（强制绑定开启时发给还没绑定的玩家） =====
    // 留空 = 不显示这一条
    /** 登录时推送的绑定教程（支持多行） */
    public static String bindTutorialGame = "§e=== QQ绑定教程 ===\n"
            + "§7方式一: §f在QQ群发送 {prefix}bind 你的游戏ID\n"
            + "§7方式二: §f在游戏内输入 /xingyue bind 你的QQ号\n"
            + "§7然后按提示在另一个端确认即可完成绑定\n"
            + "§c绑定后才能正常游戏！";
    /** 左下角（动作栏）常驻提示 */
    public static String bindActionbarGame = "§c⚠ 请进行QQ绑定后游玩！ §e/xingyue bind <QQ号>";
    public static String serverName = "Xingyue Server";
    /** MOTD 卡片标题（可在 Web 后台修改） */
    public static String motdCardTitle = "星玥未眠查服系统";
    /** 查服卡片是否在「在线」徽标左侧显示 TPS */
    public static boolean motdCardShowTps = true;

    // ===== 定时备份（config/xingyuebot 网页配置与用户数据） =====
    public static boolean backupEnabled = false;
    /** 备份间隔（小时）：24 = 每天一次，72 = 每 3 天一次 */
    public static int backupIntervalHours = 24;
    /** 最多保留多少份备份 */
    public static int backupKeep = 10;
    public static String commandPrefix = "/";
    public static List<String> qqAdmins = List.of();

    /** 自定义 QQ 指令（后台「自定义指令」卡片维护） */
    public static List<CustomCommand> customCommands = new ArrayList<>();

    /** 一条自定义指令：指令 / 帮助介绍 / 回复文字 / 回复图片 */
    public static class CustomCommand {
        public String cmd = "";
        public String desc = "";
        public String text = "";
        public String image = "";

        public CustomCommand() {}

        public CustomCommand(String cmd, String desc, String text, String image) {
            this.cmd = cmd;
            this.desc = desc;
            this.text = text;
            this.image = image;
        }
    }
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
    public static String sslCertPem = "";   // PEM 证书内容
    public static String sslKeyPem = "";    // PEM 私钥内容
    public static String publicDomain = "";
    public static boolean motdEnabled = false;
    public static String motdAddress = "";
    public static boolean motdQueryEnabled = true;
    public static String motdDefaultAddress = "";

    /**
     * 解析「查服」默认地址：MOTD 默认地址 → 旧版 motdAddress → 公网域名。
     * 三者都没配时返回空串，由调用方提示用户去后台配置，不再回落到写死的第三方地址。
     */
    public static String resolveMotdAddress() {
        if (motdDefaultAddress != null && !motdDefaultAddress.isBlank()) return motdDefaultAddress.trim();
        if (motdAddress != null && !motdAddress.isBlank()) return motdAddress.trim();
        if (publicDomain != null && !publicDomain.isBlank()) return publicDomain.trim();
        return "";
    }
    public static boolean kickEnabled = true;
    public static boolean likeEnabled = true;
    /** 皮肤站 Yggdrasil 登录 token 有效期（天），0 = 永久 */
    public static int mcskinTokenDays = 30;

    // ===== 访问防护（按 IP 限流 + 登录失败锁定） =====
    public static boolean rateLimitEnabled = true;
    /**
     * 是否信任 X-Forwarded-For / CF-Connecting-IP。
     * 只有前面确实挂了自己的反代（Cloudflare Tunnel、Nginx 等）才可打开；
     * 直连暴露时开着它等于把限流键交给攻击者随意伪造。
     * 即便打开，也只有来自本机/内网的连接才会采用转发头。
     */
    public static boolean trustProxy = false;
    public static int rateLimitLogin = 10;          // 登录尝试次数 / 分钟 / IP
    public static int rateLimitLoginFail = 5;       // 连续失败次数上限
    public static int rateLimitLoginFailMinutes = 10; // 失败锁定分钟数
    public static int rateLimitSendCode = 5;        // 验证码次数 / 5 分钟
    public static int rateLimitRegister = 10;       // 注册/重置次数 / 小时
    public static int rateLimitUpload = 60;         // 上传次数 / 分钟
    public static int rateLimitApi = 300;           // 其他 API / 分钟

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
    /** 自部署 Bot 定时重连开关 */
    public static boolean napcatReconnectEnabled = false;
    /** 定时重连时间点，24 小时制 HH:mm，逗号分隔，例如 "06:00,12:00" */
    public static String napcatReconnectTimes = "06:00,12:00";
    public static String btnNameServer = "🖥";
    public static String videoPageLogo = "视频播放";
    public static String videoBtnLabel = "🎬 视频";
    public static String btnNameMsg = "💬";
    public static String btnNameQuick = "🔗 快捷链接";
    public static String btnTitleServer = "服务器状态";
    public static String btnTitleMsg = "实时消息日志";
    public static String btnTitleNav = "快速链接";
    public static String btnTitleGuide = "教程";
    public static String btnNameOwner = "👑";
    public static String btnTitleOwner = "服主";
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
        qqToMCFormat = getString(json, "qqToMCFormat", "§b[QQ] §f{sender}§7: {message}");
        notifyJoin = getBool(json, "notifyPlayerJoin", true);
        notifyLeave = getBool(json, "notifyPlayerLeave", true);
        notifyDeath = getBool(json, "notifyPlayerDeath", true);
        notifyFormatGame = getString(json, "notifyFormatGame", "§7[§b{server}§7] §f{message}");
        notifyFormatQQ = getString(json, "notifyFormatQQ", "{message}");
        notifyGameEnabled = getBool(json, "notifyGameEnabled", false);
        aiPrivateFormat = getString(json, "aiPrivateFormat", "§d{name} §7私信你: §f{reply}");
        bindCodeGame = getString(json, "bindCodeGame", "§e=== 绑定请求 ===\n§7你的QQ号正在发起绑定\n§7验证码: §6{code}\n§7请输入 §6{confirm} {code} §7完成绑定");
        bindAskQQ = getString(json, "bindAskQQ", "§a已发起绑定请求！验证码已私信发送给 §e{player}");
        bindCodeQQ = getString(json, "bindCodeQQ", "{at} [{player}] 向你发起绑定，验证码: {code}，同意则输入 {confirm} {code}");
        bindAskGame = getString(json, "bindAskGame", "§a已发起绑定请求！验证码: §6{code}");
        bindSuccessGame = getString(json, "bindSuccessGame", "§a✅ 绑定成功！QQ已关联游戏ID §e{player}");
        bindSuccessQQ = getString(json, "bindSuccessQQ", "§a绑定成功！QQ §e{qq} §a↔ §e{player}");
        bindTutorialGame = getString(json, "bindTutorialGame", "§e=== QQ绑定教程 ===\n"
                + "§7方式一: §f在QQ群发送 {prefix}bind 你的游戏ID\n"
                + "§7方式二: §f在游戏内输入 /xingyue bind 你的QQ号\n"
                + "§7然后按提示在另一个端确认即可完成绑定\n"
                + "§c绑定后才能正常游戏！");
        bindActionbarGame = getString(json, "bindActionbarGame", "§c⚠ 请进行QQ绑定后游玩！ §e/xingyue bind <QQ号>");
        serverName = getString(json, "serverName", "Xingyue Server");
        motdCardTitle = getString(json, "motdCardTitle", "星玥未眠查服系统");
        motdCardShowTps = getBool(json, "motdCardShowTps", true);
        backupEnabled = getBool(json, "backupEnabled", false);
        backupIntervalHours = getInt(json, "backupIntervalHours", 24);
        backupKeep = getInt(json, "backupKeep", 10);
        commandPrefix = getString(json, "commandPrefix", "/");
        qqAdmins = getStringList(json, "qqAdmins", List.of());
        customCommands = new ArrayList<>();
        if (json.has("customCommands") && json.get("customCommands").isJsonArray()) {
            for (var el : json.getAsJsonArray("customCommands")) {
                if (!el.isJsonObject()) continue;
                var o = el.getAsJsonObject();
                CustomCommand cc = new CustomCommand(
                        getString(o, "cmd", ""),
                        getString(o, "desc", ""),
                        getString(o, "text", ""),
                        getString(o, "image", ""));
                if (!cc.cmd.isBlank()) customCommands.add(cc);
            }
        }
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
        mcskinTokenDays = getInt(json, "mcskinTokenDays", 30);
        rateLimitEnabled = getBool(json, "rateLimitEnabled", true);
        trustProxy = getBool(json, "trustProxy", false);
        rateLimitLogin = getInt(json, "rateLimitLogin", 10);
        rateLimitLoginFail = getInt(json, "rateLimitLoginFail", 5);
        rateLimitLoginFailMinutes = getInt(json, "rateLimitLoginFailMinutes", 10);
        rateLimitSendCode = getInt(json, "rateLimitSendCode", 5);
        rateLimitRegister = getInt(json, "rateLimitRegister", 10);
        rateLimitUpload = getInt(json, "rateLimitUpload", 60);
        rateLimitApi = getInt(json, "rateLimitApi", 300);
        rconEnabled = getBool(json, "rconEnabled", false);
        rconHost = getString(json, "rconHost", "127.0.0.1");
        rconPort = getInt(json, "rconPort", 25575);
        rconPassword = getString(json, "rconPassword", "");
        rconLogPath = getString(json, "rconLogPath", "logs/latest.log");
        rconCoinAddCmd = getString(json, "rconCoinAddCmd", "");
        rconEventToQQ = getBool(json, "rconEventToQQ", true);
        rconTargetGroups = getString(json, "rconTargetGroups", "");
        botMode = getString(json, "botMode", "qqbot");
        // 兼容旧版 "qqofficial" 模式
        if ("qqofficial".equals(botMode)) botMode = "qqbot";
        qbotWebhookEnabled = getBool(json, "qbotWebhookEnabled", false);
        qbotCallbackPath = getString(json, "qbotCallbackPath", "/qbot/callback");
        napcatqqWsUrl = getString(json, "napcatqqWsUrl", "");
        napcatReconnectEnabled = getBool(json, "napcatReconnectEnabled", false);
        napcatReconnectTimes = getString(json, "napcatReconnectTimes", "06:00,12:00");
        napcatqqHttpUrl = getString(json, "napcatqqHttpUrl", "");
        napcatqqToken = getString(json, "napcatqqToken", "");
        napcatqqHttpToken = getString(json, "napcatqqHttpToken", "");
        btnNameServer = getString(json, "btnNameServer", "🖥");
        videoPageLogo = getString(json, "videoPageLogo", "视频播放");
        videoBtnLabel = getString(json, "videoBtnLabel", "🎬 视频");
        btnNameMsg = getString(json, "btnNameMsg", "💬");
        btnNameQuick = getString(json, "btnNameQuick", "🔗 快捷链接");
        btnTitleServer = getString(json, "btnTitleServer", "服务器状态");
        btnTitleMsg = getString(json, "btnTitleMsg", "实时消息日志");
        btnTitleNav = getString(json, "btnTitleNav", "快速链接");
        btnTitleGuide = getString(json, "btnTitleGuide", "教程");
        btnNameOwner = getString(json, "btnNameOwner", "👑");
        btnTitleOwner = getString(json, "btnTitleOwner", "服主");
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
        json.addProperty("notifyFormatGame", notifyFormatGame);
        json.addProperty("notifyFormatQQ", notifyFormatQQ);
        json.addProperty("notifyGameEnabled", notifyGameEnabled);
        json.addProperty("aiPrivateFormat", aiPrivateFormat);
        json.addProperty("bindCodeGame", bindCodeGame);
        json.addProperty("bindAskQQ", bindAskQQ);
        json.addProperty("bindCodeQQ", bindCodeQQ);
        json.addProperty("bindAskGame", bindAskGame);
        json.addProperty("bindSuccessGame", bindSuccessGame);
        json.addProperty("bindSuccessQQ", bindSuccessQQ);
        json.addProperty("bindTutorialGame", bindTutorialGame);
        json.addProperty("bindActionbarGame", bindActionbarGame);
        json.addProperty("serverName", serverName);
        json.addProperty("motdCardTitle", motdCardTitle);
        json.addProperty("motdCardShowTps", motdCardShowTps);
        json.addProperty("backupEnabled", backupEnabled);
        json.addProperty("backupIntervalHours", backupIntervalHours);
        json.addProperty("backupKeep", backupKeep);
        json.addProperty("commandPrefix", commandPrefix);
        json.add("qqAdmins", listToJsonArray(qqAdmins));
        com.google.gson.JsonArray ccArr = new com.google.gson.JsonArray();
        if (customCommands != null) {
            for (CustomCommand cc : customCommands) {
                if (cc == null) continue;
                com.google.gson.JsonObject o = new com.google.gson.JsonObject();
                o.addProperty("cmd", cc.cmd == null ? "" : cc.cmd);
                o.addProperty("desc", cc.desc == null ? "" : cc.desc);
                o.addProperty("text", cc.text == null ? "" : cc.text);
                o.addProperty("image", cc.image == null ? "" : cc.image);
                ccArr.add(o);
            }
        }
        json.add("customCommands", ccArr);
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
        json.addProperty("napcatReconnectEnabled", napcatReconnectEnabled);
        json.addProperty("napcatReconnectTimes", napcatReconnectTimes);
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
        json.addProperty("mcskinTokenDays", mcskinTokenDays);
        json.addProperty("rateLimitEnabled", rateLimitEnabled);
        json.addProperty("trustProxy", trustProxy);
        json.addProperty("rateLimitLogin", rateLimitLogin);
        json.addProperty("rateLimitLoginFail", rateLimitLoginFail);
        json.addProperty("rateLimitLoginFailMinutes", rateLimitLoginFailMinutes);
        json.addProperty("rateLimitSendCode", rateLimitSendCode);
        json.addProperty("rateLimitRegister", rateLimitRegister);
        json.addProperty("rateLimitUpload", rateLimitUpload);
        json.addProperty("rateLimitApi", rateLimitApi);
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
