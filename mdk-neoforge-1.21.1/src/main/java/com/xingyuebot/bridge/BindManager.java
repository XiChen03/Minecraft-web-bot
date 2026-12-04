package com.xingyuebot.bridge;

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
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

public class BindManager {
    private static final Path DATA_DIR = Path.of("config", "xingyuebot");
    private static final Path DATA_FILE = DATA_DIR.resolve("bindings.json");
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final long CODE_TIMEOUT_MS = 300_000;
    private static final Random RANDOM = new Random();

    /** openid → BindEntry (QQ official API mode) */
    private final Map<String, BindEntry> openIdToPlayer = new ConcurrentHashMap<>();
    /** qqNumber → BindEntry (NapCatQQ mode) */
    private final Map<String, BindEntry> qqToPlayer = new ConcurrentHashMap<>();
    /** playerName(lower) → BindEntry */
    private final Map<String, BindEntry> playerToEntry = new ConcurrentHashMap<>();
    private final Map<String, PendingBind> pendingByCode = new ConcurrentHashMap<>();
    private final Map<String, PendingBind> pendingByQQ = new ConcurrentHashMap<>();

    public BindManager() { load(); }

    // ---- Lookup (auto-detect mode) ----

    public synchronized String getPlayerByPrimary(String primaryId) {
        BindEntry e = openIdToPlayer.get(primaryId);
        if (e == null) e = qqToPlayer.get(primaryId);
        return e != null ? e.displayName : null;
    }

    public synchronized String getPlayerByOpenId(String openId) {
        BindEntry e = openIdToPlayer.get(openId);
        return e != null ? e.displayName : null;
    }

    public synchronized String getPlayerByQQ(String qq) {
        BindEntry e = qqToPlayer.get(qq);
        return e != null ? e.displayName : null;
    }

    public synchronized BindEntry getEntryByOpenId(String openId) { return openIdToPlayer.get(openId); }
    public synchronized BindEntry getEntryByQQ(String qq) { return qqToPlayer.get(qq); }
    public synchronized BindEntry getEntryByPlayer(String playerName) { return playerToEntry.get(playerName.toLowerCase()); }

    public synchronized String getPrimaryByPlayer(String playerName) {
        BindEntry e = playerToEntry.get(playerName.toLowerCase());
        if (e == null) return null;
        // NapCat 模式下返回 QQ 号作为主标识
        if ("napcatqq".equals(com.xingyuebot.Config.botMode) && e.qqNumber != null && !e.qqNumber.isEmpty())
            return e.qqNumber;
        return e.openId;
    }

    public synchronized String getQQByPlayer(String playerName) {
        BindEntry e = playerToEntry.get(playerName.toLowerCase());
        if (e == null) return null;
        if (e.qqNumber != null && !e.qqNumber.isEmpty()) return e.qqNumber;
        // 后备：没有独立 QQ 号时，NapCat 模式下 directId 就是 QQ 号
        if ("napcatqq".equals(com.xingyuebot.Config.botMode)) return e.openId;
        return null;
    }

    /** Get the openId by player name (alias for backward compat). */
    public synchronized String getOpenIdByPlayer(String playerName) {
        BindEntry e = playerToEntry.get(playerName.toLowerCase());
        return e != null ? e.openId : null;
    }

    public synchronized boolean isQQBound(String qqId) {
        return qqToPlayer.containsKey(qqId);
    }

    public synchronized boolean isPlayerBound(String playerName) {
        return playerToEntry.containsKey(playerName.toLowerCase());
    }

    // ---- Binding flow ----

    public synchronized String startQQBind(String openId, String qqNumber, String nickname, String playerName) {
        String lowerName = playerName.toLowerCase();
        if (playerToEntry.containsKey(lowerName)) return "该游戏ID已被绑定";
        if (qqNumber != null && !qqNumber.isEmpty() && qqToPlayer.containsKey(qqNumber)) return "该QQ号已绑定游戏ID: " + qqToPlayer.get(qqNumber).displayName;
        cleanExpired();
        PendingBind existing = pendingByQQ.get(openId);
        if (existing != null && !isExpired(existing)) return "已有待验证的绑定请求，验证码: " + existing.code;
        String code = String.format("%06d", RANDOM.nextInt(1000000));
        PendingBind pb = new PendingBind(openId, qqNumber, nickname, lowerName, playerName, code, System.currentTimeMillis() + CODE_TIMEOUT_MS, "qq");
        pendingByCode.put(code, pb);
        pendingByQQ.put(openId, pb);
        return code;
    }

    public synchronized String startMCBind(String openId, String playerName) {
        String lowerName = playerName.toLowerCase();
        if (playerToEntry.containsKey(lowerName)) return "你的游戏ID已被绑定";
        cleanExpired();
        String code;
        do { code = String.format("%06d", RANDOM.nextInt(1000000)); } while (pendingByCode.containsKey(code));
        PendingBind pb = new PendingBind(openId, openId, "", lowerName, playerName, code, System.currentTimeMillis() + CODE_TIMEOUT_MS, "mc");
        pendingByCode.put(code, pb);
        pendingByQQ.put(openId, pb);
        return code;
    }

    public synchronized String confirmFromQQ(String openId, String code) {
        cleanExpired();
        PendingBind pb = pendingByCode.get(code);
        if (pb == null || !pb.openId.equals(openId)) return "验证码无效或已过期";
        if (!"mc".equals(pb.initiatedBy)) return "该验证码不适用于此方式";
        return finalizeBind(pb);
    }

    public synchronized String confirmFromMC(String code, String playerName) {
        cleanExpired();
        PendingBind pb = pendingByCode.get(code);
        if (pb == null) return "验证码无效或已过期";
        if (!"qq".equals(pb.initiatedBy)) return "该验证码不适用于此方式";
        if (!pb.playerName.equalsIgnoreCase(playerName)) return "验证码与游戏ID不匹配";
        return finalizeBind(pb);
    }

    public synchronized String unbindByPrimary(String primaryId) {
        // NapCat 模式下优先按 QQ 号查找
        BindEntry e = "napcatqq".equals(com.xingyuebot.Config.botMode) ? qqToPlayer.remove(primaryId) : null;
        if (e == null) e = openIdToPlayer.remove(primaryId);
        if (e == null) e = qqToPlayer.remove(primaryId);
        if (e != null) {
            playerToEntry.remove(e.playerName);
            if (e.qqNumber != null && !e.qqNumber.isEmpty()) qqToPlayer.remove(e.qqNumber);
            save();
            return "已解绑";
        }
        return "该QQ号未绑定任何游戏ID";
    }

    public synchronized String unbindByPlayer(String playerName) {
        String lower = playerName.toLowerCase();
        BindEntry e = playerToEntry.remove(lower);
        if (e != null) {
            openIdToPlayer.remove(e.openId);
            if (e.qqNumber != null && !e.qqNumber.isEmpty()) qqToPlayer.remove(e.qqNumber);
            save();
            return "已解绑";
        }
        return "该游戏ID未绑定QQ号";
    }

    public synchronized List<BindEntry> getAllBindings() {
        java.util.HashSet<String> dedup = new java.util.HashSet<>();
        java.util.ArrayList<BindEntry> all = new java.util.ArrayList<>();
        for (BindEntry e : qqToPlayer.values()) {
            if (dedup.add(e.displayName)) all.add(e);
        }
        for (BindEntry e : openIdToPlayer.values()) {
            if (dedup.add(e.displayName)) all.add(e);
        }
        return java.util.Collections.unmodifiableList(all);
    }

    // ---- Internal ----

    private String finalizeBind(PendingBind pb) {
        pendingByCode.remove(pb.code);
        pendingByQQ.remove(pb.openId);
        String lower = pb.playerName;
        if (playerToEntry.containsKey(lower)) return "绑定冲突，请重试";
        BindEntry entry = new BindEntry(pb.openId, pb.qqNumber, pb.nickname, pb.displayName);
        openIdToPlayer.put(pb.openId, entry);
        playerToEntry.put(lower, entry);
        if (pb.qqNumber != null && !pb.qqNumber.isEmpty()) qqToPlayer.put(pb.qqNumber, entry);
        save();
        return null;
    }

    private void cleanExpired() {
        long now = System.currentTimeMillis();
        pendingByCode.values().removeIf(pb -> pb.timeout <= now);
        pendingByQQ.values().removeIf(pb -> pb.timeout <= now);
    }

    private boolean isExpired(PendingBind pb) { return pb.timeout <= System.currentTimeMillis(); }

    @SuppressWarnings("unchecked")
    private void load() {
        try {
            if (!Files.exists(DATA_FILE)) {
                if (!Files.exists(DATA_DIR)) Files.createDirectories(DATA_DIR);
                save(); return;
            }
            try (Reader reader = Files.newBufferedReader(DATA_FILE)) {
                Map<String, Object> data = GSON.fromJson(reader, Map.class);
                if (data == null) return;
                Object binds = data.get("bindings");
                if (binds instanceof List<?> list) {
                    for (Object o : list) {
                        if (o instanceof Map<?, ?> entry) {
                            String openId = str(entry.get("openid"));
                            String qq = str(entry.get("qq"));
                            String mc = str(entry.get("mc"));
                            String nick = str(entry.get("nickname"));
                            if (openId.isEmpty() && qq.isEmpty()) continue;
                            BindEntry be = new BindEntry(
                                openId.isEmpty() ? qq : openId,
                                qq.isEmpty() ? openId : qq,
                                nick,
                                mc
                            );
                            if (!openId.isEmpty()) openIdToPlayer.put(openId, be);
                            if (!qq.isEmpty()) qqToPlayer.put(qq, be);
                            if (!mc.isEmpty()) playerToEntry.put(mc.toLowerCase(), be);
                        }
                    }
                }
            }
            XingyueBot.LOGGER.info("Loaded {} QQ-MC bindings", openIdToPlayer.size());
        } catch (Exception e) {
            XingyueBot.LOGGER.error("Failed to load bindings", e);
        }
    }

    private synchronized void save() {
        try {
            if (!Files.exists(DATA_DIR)) Files.createDirectories(DATA_DIR);
            Set<String> dedup = new HashSet<>();
            List<Map<String, String>> list = new ArrayList<>();
            // 优先以 qqToPlayer 为准（NapCat 模式下存储的主要 map）
            for (BindEntry e : qqToPlayer.values()) {
                if (!dedup.add(e.displayName)) continue;
                Map<String, String> item = new LinkedHashMap<>();
                item.put("qq", e.qqNumber);
                item.put("openid", e.openId.equals(e.qqNumber) ? "" : e.openId);
                if (e.nickname != null && !e.nickname.isEmpty()) item.put("nickname", e.nickname);
                item.put("mc", e.displayName);
                list.add(item);
            }
            // 补充仅有 openId 的条目（QQ 官方模式，无 qq号）
            for (BindEntry e : openIdToPlayer.values()) {
                if (!dedup.add(e.displayName)) continue;
                if (e.qqNumber == null || e.qqNumber.isEmpty()) {
                    Map<String, String> item = new LinkedHashMap<>();
                    item.put("openid", e.openId);
                    if (e.nickname != null && !e.nickname.isEmpty()) item.put("nickname", e.nickname);
                    item.put("mc", e.displayName);
                    list.add(item);
                }
            }
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("bindings", list);
            try (Writer writer = Files.newBufferedWriter(DATA_FILE)) {
                GSON.toJson(data, writer);
            }
        } catch (IOException e) {
            XingyueBot.LOGGER.error("Failed to save bindings", e);
        }
    }

    private static String str(Object o) { return o == null ? "" : o.toString(); }

    // ---- Public data class ----

    public static class BindEntry {
        public final String openId;
        public final String qqNumber;
        public final String nickname;
        public final String displayName;
        public final String playerName; // lowercase

        BindEntry(String openId, String qqNumber, String nickname, String displayName) {
            this.openId = openId;
            this.qqNumber = qqNumber != null ? qqNumber : "";
            this.nickname = nickname != null ? nickname : "";
            this.displayName = displayName;
            this.playerName = displayName != null ? displayName.toLowerCase() : "";
        }
    }

    private static class PendingBind {
        final String openId;
        final String qqNumber;
        final String nickname;
        final String playerName;
        final String displayName;
        final String code;
        final long timeout;
        final String initiatedBy;

        PendingBind(String openId, String qqNumber, String nickname, String playerName, String displayName,
                    String code, long timeout, String initiatedBy) {
            this.openId = openId;
            this.qqNumber = qqNumber;
            this.nickname = nickname;
            this.playerName = playerName;
            this.displayName = displayName;
            this.code = code;
            this.timeout = timeout;
            this.initiatedBy = initiatedBy;
        }
    }
}