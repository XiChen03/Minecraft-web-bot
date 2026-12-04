package com.xingyuebot;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

public class ConfigStore {
    private static final Path DATA_DIR = Path.of("config", "xingyuebot");
    private static final Path DATA_FILE = DATA_DIR.resolve("config.json");
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    /** 以 UTF-8 读取文件；若文件不是合法 UTF-8（旧版本用 GBK 写入），自动按 GBK 读取以便迁移。 */
    public static String readFileAuto(Path file) {
        try {
            byte[] bytes = Files.readAllBytes(file);
            CharsetDecoder utf8 = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT);
            try {
                return utf8.decode(ByteBuffer.wrap(bytes)).toString();
            } catch (CharacterCodingException e) {
                // 旧文件为 GBK 编码，回退读取（Windows 默认 ANSI 代码页即 GBK）
                String text = new String(bytes, java.nio.charset.Charset.forName("GBK"));
                XingyueBot.LOGGER.warn("{} 非 UTF-8 编码，已按 GBK 读取（旧版本遗留），下次保存会自动迁移为 UTF-8", file.getFileName());
                return text;
            }
        } catch (Exception e) {
            XingyueBot.LOGGER.error("Failed to read {}: {}", file.getFileName(), e.getMessage());
            return null;
        }
    }

    public static JsonObject load() {
        try {
            Files.createDirectories(DATA_DIR);
            if (DATA_FILE.toFile().exists()) {
                String text = readFileAuto(DATA_FILE);
                if (text != null) {
                    return JsonParser.parseString(text).getAsJsonObject();
                }
            }
        } catch (Exception e) {
            XingyueBot.LOGGER.error("Failed to load config.json: {}", e.getMessage());
        }
        return createDefault();
    }

    private static JsonObject createDefault() {
        JsonObject json = new JsonObject();
        json.addProperty("webPort", 8080);
        json.addProperty("qqBotAppId", "");
        json.addProperty("qqBotAppSecret", "");
        json.addProperty("qqBotToken", "");
        com.google.gson.JsonArray groups = new com.google.gson.JsonArray();
        groups.add("CCBADFC2349E64B87CFFE18A6422B279");
        json.add("qqBotGroupIds", groups);
        json.addProperty("mcToQQFormat", "[MC] {player}: {message}");
        json.addProperty("qqToMCFormat", "\u00a7b[QQ] \u00a7f{sender}\u00a77: {message}");
        json.addProperty("notifyPlayerJoin", true);
        json.addProperty("notifyPlayerLeave", true);
        json.addProperty("notifyPlayerDeath", true);
        json.addProperty("notifyFormatGame", "\u00a77[\u00a7b{server}\u00a77] \u00a7f{message}");
        json.addProperty("notifyFormatQQ", "{message}");
        json.addProperty("notifyGameEnabled", false);
        json.addProperty("aiPrivateFormat", "\u00a7d{name} \u00a77\u79c1\u4fe1\u4f60: \u00a7f{reply}");
        json.addProperty("bindCodeGame", "\u00a7e=== \u7ed1\u5b9a\u8bf7\u6c42 ===\n\u00a77\u4f60\u7684QQ\u53f7\u6b63\u5728\u53d1\u8d77\u7ed1\u5b9a\n\u00a77\u9a8c\u8bc1\u7801: \u00a76{code}\n\u00a77\u8bf7\u8f93\u5165 \u00a76{confirm} {code} \u00a77\u5b8c\u6210\u7ed1\u5b9a");
        json.addProperty("bindAskQQ", "\u00a7a\u5df2\u53d1\u8d77\u7ed1\u5b9a\u8bf7\u6c42\uff01\u9a8c\u8bc1\u7801\u5df2\u79c1\u4fe1\u53d1\u9001\u7ed9 \u00a7e{player}");
        json.addProperty("bindCodeQQ", "{at} [{player}] \u5411\u4f60\u53d1\u8d77\u7ed1\u5b9a\uff0c\u9a8c\u8bc1\u7801: {code}\uff0c\u540c\u610f\u5219\u8f93\u5165 {confirm} {code}");
        json.addProperty("bindAskGame", "\u00a7a\u5df2\u53d1\u8d77\u7ed1\u5b9a\u8bf7\u6c42\uff01\u9a8c\u8bc1\u7801: \u00a76{code}");
        json.addProperty("bindSuccessGame", "\u00a7a\u2705 \u7ed1\u5b9a\u6210\u529f\uff01QQ\u5df2\u5173\u8054\u6e38\u620fID \u00a7e{player}");
        json.addProperty("bindSuccessQQ", "\u00a7a\u7ed1\u5b9a\u6210\u529f\uff01QQ \u00a7e{qq} \u00a7a\u2194 \u00a7e{player}");
        json.addProperty("bindTutorialGame", "\u00a7e=== QQ\u7ed1\u5b9a\u6559\u7a0b ===\n\u00a77\u65b9\u5f0f\u4e00: \u00a7f\u5728QQ\u7fa4\u53d1\u9001 {prefix}bind \u4f60\u7684\u6e38\u620fID\n\u00a77\u65b9\u5f0f\u4e8c: \u00a7f\u5728\u6e38\u620f\u5185\u8f93\u5165 /xingyue bind \u4f60\u7684QQ\u53f7\n\u00a77\u7136\u540e\u6309\u63d0\u793a\u5728\u53e6\u4e00\u4e2a\u7aef\u786e\u8ba4\u5373\u53ef\u5b8c\u6210\u7ed1\u5b9a\n\u00a7c\u7ed1\u5b9a\u540e\u624d\u80fd\u6b63\u5e38\u6e38\u620f\uff01");
        json.addProperty("bindActionbarGame", "\u00a7c\u26a0 \u8bf7\u8fdb\u884cQQ\u7ed1\u5b9a\u540e\u6e38\u73a9\uff01 \u00a7e/xingyue bind <QQ\u53f7>");
        json.addProperty("serverName", "Xingyue Server");
        json.addProperty("commandPrefix", "/");
        json.add("qqAdmins", new com.google.gson.JsonArray());
        json.addProperty("signInEnabled", true);
        json.addProperty("signInMinCoins", 50);
        json.addProperty("signInMaxCoins", 200);
        json.addProperty("signInBonusMinCoins", 100);
        json.addProperty("signInBonusMaxCoins", 500);
        json.addProperty("signInCycleDays", 5);
        json.addProperty("aiEnabled", true);
        json.addProperty("aiEndpoint", "https://api.siliconflow.cn/v1/chat/completions");
        json.addProperty("aiModel", "Pro/deepseek-ai/DeepSeek-V3.2-Exp");
        json.addProperty("aiApiKey", "");
        json.addProperty("aiSystemPrompt", "\u4f60\u662f\u4e00\u4e2a\u53cb\u597d\u3001\u4e50\u4e8e\u52a9\u4eba\u7684 Minecraft \u670d\u52a1\u5668\u52a9\u624b\u3002");
        json.addProperty("aiTemperature", 0.7);
        json.addProperty("aiMaxTokens", 1024);
        json.addProperty("aiPrefix", "#");
        json.addProperty("aiResponseName", "AI");
        json.addProperty("aiProvider", "custom");
        json.addProperty("aiWebSearch", false);
        json.addProperty("aiSearchMode", "bing");
        json.addProperty("aiSearchEngine", "https://www.googleapis.com/customsearch/v1");
        json.addProperty("aiSearchApiKey", "");
        json.addProperty("aiSearchEngineId", "");
        json.addProperty("qqBotMemberId", "");
        json.addProperty("qqBotSavedConnections", "[]");
        json.addProperty("smtpEmail", "");
        json.addProperty("smtpAuthCode", "");
        json.addProperty("publicDomain", "");
        json.addProperty("motdEnabled", false);
        json.addProperty("motdAddress", "");
        json.addProperty("btnNameServer", "🖥");
        json.addProperty("btnNameMsg", "💬");
        json.addProperty("btnNameQuick", "🔗 快捷链接");
        json.addProperty("btnTitleServer", "服务器状态");
        json.addProperty("btnTitleMsg", "实时消息日志");
        json.addProperty("btnTitleNav", "快速链接");
        json.addProperty("btnTitleGuide", "教程");
        json.addProperty("serverIp", "play.xingyueserver.com");
        json.addProperty("btnNameOwner", "👑");
        json.addProperty("btnTitleOwner", "服主");
        json.addProperty("ownerLink", "");
        json.addProperty("btnShowServer", true);
        json.addProperty("btnShowMsg", true);
        json.addProperty("btnShowNav", true);
        json.addProperty("btnShowOwner", true);
        json.addProperty("btnShowGuide", true);
        json.addProperty("motdQueryEnabled", true);
        json.addProperty("motdDefaultAddress", "");
        json.addProperty("kickEnabled", true);
        json.addProperty("likeEnabled", true);
        json.addProperty("forceBindEnabled", false);
        json.addProperty("cfTunnelToken", "");
        json.addProperty("cfTunnelEnabled", false);
        json.addProperty("btnShowGuestServer", false);
        json.addProperty("btnShowGuestMsg", false);
        json.addProperty("btnShowGuestNav", true);
        json.addProperty("btnShowGuestOwner", true);
        json.addProperty("btnShowGuestGuide", false);
        json.addProperty("btnShowAdminServer", true);
        json.addProperty("btnShowAdminMsg", true);
        json.addProperty("btnShowAdminNav", true);
        json.addProperty("btnShowAdminOwner", true);
        json.addProperty("btnShowAdminGuide", true);
        save(json);
        XingyueBot.LOGGER.info("Generated default config.json");
        return json;
    }

    public static void save(JsonObject json) {
        try {
            Files.createDirectories(DATA_DIR);
            Files.writeString(DATA_FILE, GSON.toJson(json), StandardCharsets.UTF_8);
        } catch (Exception e) {
            XingyueBot.LOGGER.error("Failed to save config.json: {}", e.getMessage());
        }
    }
}
