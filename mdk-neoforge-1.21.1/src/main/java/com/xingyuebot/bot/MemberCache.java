package com.xingyuebot.bot;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.reflect.TypeToken;
import com.xingyuebot.XingyueBot;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.lang.reflect.Type;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Persists QQ group member info (openid → nickname + QQ number) to disk.
 * Used as a local cache so @mention resolving doesn't always need API calls.
 */
public class MemberCache {
    private static final Path DATA_DIR = Path.of("config", "xingyuebot");
    private static final Path DATA_FILE = DATA_DIR.resolve("member_cache.json");
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    /** memberOpenid → { "nickname": "...", "qq": "...", "lastSeen": 1234567890 } */
    private static final ConcurrentHashMap<String, MemberInfo> cache = new ConcurrentHashMap<>();

    private static boolean dirty = false;
    private static long lastSave = 0;

    public static void load() {
        try {
            if (DATA_FILE.toFile().exists()) {
                try (Reader reader = Files.newBufferedReader(DATA_FILE)) {
                    Type type = new TypeToken<Map<String, MemberInfo>>() {}.getType();
                    Map<String, MemberInfo> loaded = GSON.fromJson(reader, type);
                    if (loaded != null) {
                        cache.putAll(loaded);
                        XingyueBot.LOGGER.info("Loaded {} member records from cache", cache.size());
                    }
                }
            }
        } catch (Exception e) {
            XingyueBot.LOGGER.warn("Failed to load member cache: {}", e.getMessage());
        }
    }

    public static synchronized void save() {
        if (!dirty) return;
        try {
            Files.createDirectories(DATA_DIR);
            try (Writer writer = Files.newBufferedWriter(DATA_FILE)) {
                GSON.toJson(cache, writer);
            }
            dirty = false;
            lastSave = System.currentTimeMillis();
        } catch (IOException e) {
            XingyueBot.LOGGER.warn("Failed to save member cache: {}", e.getMessage());
        }
    }

    /** Call periodically (e.g. every 60s) to persist changes. */
    public static void flushIfDirty() {
        if (dirty && System.currentTimeMillis() - lastSave > 60_000) {
            save();
        }
    }

    /** Update or insert a member record. */
    public static void update(String memberOpenid, String nickname, String qqNumber) {
        if (memberOpenid == null || memberOpenid.isEmpty()) return;
        MemberInfo info = cache.get(memberOpenid);
        if (info == null) {
            info = new MemberInfo();
            cache.put(memberOpenid, info);
        }
        if (nickname != null && !nickname.isEmpty() && !nickname.equals("未知")) {
            if (!nickname.equals(info.nickname)) {
                info.nickname = nickname;
                dirty = true;
            }
        }
        if (qqNumber != null && !qqNumber.isEmpty()) {
            if (!qqNumber.equals(info.qq)) {
                info.qq = qqNumber;
                dirty = true;
            }
        }
        info.lastSeen = System.currentTimeMillis();
    }

    /** Update nickname only. */
    public static void updateNickname(String memberOpenid, String nickname) {
        update(memberOpenid, nickname, null);
    }

    /** Get cached nickname. */
    public static String getNickname(String memberOpenid) {
        MemberInfo info = cache.get(memberOpenid);
        return info != null && info.nickname != null ? info.nickname : "";
    }

    /** Get cached QQ number. */
    public static String getQQNumber(String memberOpenid) {
        MemberInfo info = cache.get(memberOpenid);
        return info != null && info.qq != null ? info.qq : "";
    }

    /** 反查：QQ 号 → member_openid（官方模式踢人/管理需要 openid） */
    public static String getOpenIdByQQ(String qqNumber) {
        if (qqNumber == null || qqNumber.isEmpty()) return "";
        for (Map.Entry<String, MemberInfo> e : cache.entrySet()) {
            String qq = e.getValue() != null ? e.getValue().qq : null;
            if (qq != null && qq.equals(qqNumber)) return e.getKey();
        }
        return "";
    }

    /** Save on shutdown. */
    public static void shutdown() {
        save();
        XingyueBot.LOGGER.info("Saved {} member records before shutdown", cache.size());
    }

    // ---- inner class ----

    private static class MemberInfo {
        String nickname = "";
        String qq = "";
        long lastSeen = 0;
    }
}
