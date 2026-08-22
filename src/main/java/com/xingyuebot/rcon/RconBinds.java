package com.xingyuebot.rcon;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.xingyuebot.XingyueBot;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 轻量 QQ ↔ 游戏ID 绑定（用于 RCON 互通的“检测绑定状态 / 发金币 / 签到关联”）。
 * 持久化到 config/xingyuebot/rconbinds.json。
 */
public class RconBinds {
    private static final Path DATA_DIR = Path.of("config", "xingyuebot");
    private static final Path DATA_FILE = DATA_DIR.resolve("rconbinds.json");
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    /** 主标识(openId 或 QQ号) → 游戏ID(小写) */
    private static final Map<String, String> binds = new ConcurrentHashMap<>();
    /** 游戏ID(小写) → 主标识 */
    private static final Map<String, String> byPlayer = new ConcurrentHashMap<>();

    public static synchronized void load() {
        try {
            if (!Files.exists(DATA_FILE)) return;
            JsonObject root = JsonParser.parseString(Files.readString(DATA_FILE, StandardCharsets.UTF_8)).getAsJsonObject();
            if (root.has("binds")) {
                JsonArray arr = root.getAsJsonArray("binds");
                binds.clear(); byPlayer.clear();
                for (int i = 0; i < arr.size(); i++) {
                    JsonObject o = arr.get(i).getAsJsonObject();
                    if (!o.has("id") || !o.has("player")) continue;
                    String id = o.get("id").getAsString();
                    String player = o.get("player").getAsString();
                    binds.put(id, player);
                    byPlayer.put(player.toLowerCase(), id);
                }
            }
        } catch (Exception e) {
            XingyueBot.LOGGER.error("Failed to load rconbinds", e);
        }
    }

    public static synchronized void save() {
        try {
            Files.createDirectories(DATA_DIR);
            JsonObject root = new JsonObject();
            JsonArray arr = new JsonArray();
            for (var e : binds.entrySet()) {
                JsonObject o = new JsonObject();
                o.addProperty("id", e.getKey());
                o.addProperty("player", e.getValue());
                arr.add(o);
            }
            root.add("binds", arr);
            Files.writeString(DATA_FILE, GSON.toJson(root), StandardCharsets.UTF_8);
        } catch (Exception e) {
            XingyueBot.LOGGER.error("Failed to save rconbinds", e);
        }
    }

    /** 绑定；返回 null 表示成功，否则返回错误信息。 */
    public static synchronized String bind(String primaryId, String playerName) {
        String name = playerName == null ? "" : playerName.trim();
        if (name.isEmpty()) return "游戏ID不能为空";
        String lower = name.toLowerCase();
        String existing = byPlayer.get(lower);
        if (existing != null && !existing.equals(primaryId)) return "该游戏ID已被其他QQ绑定";
        if (binds.containsKey(primaryId) && binds.get(primaryId).equalsIgnoreCase(name)) {
            return "已绑定该游戏ID";
        }
        binds.put(primaryId, name);
        byPlayer.put(lower, primaryId);
        save();
        return null;
    }

    /** 根据主标识取绑定的游戏ID（原样大小写）。 */
    public static String getPlayer(String primaryId) {
        return primaryId == null ? null : binds.get(primaryId);
    }

    /** 该主标识是否已绑定。 */
    public static boolean isBound(String primaryId) {
        return primaryId != null && binds.containsKey(primaryId);
    }

    /** 给定主标识的游戏ID是否在线（需传入在线玩家列表）。 */
    public static boolean isPlayerOnline(String primaryId, Iterable<String> online) {
        String bound = getPlayer(primaryId);
        if (bound == null || online == null) return false;
        for (String p : online) {
            if (p != null && p.equalsIgnoreCase(bound)) return true;
        }
        return false;
    }
}
