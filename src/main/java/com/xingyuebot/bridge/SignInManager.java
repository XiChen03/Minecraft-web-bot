package com.xingyuebot.bridge;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.reflect.TypeToken;
import com.xingyuebot.Config;
import com.xingyuebot.XingyueBot;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.lang.reflect.Type;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 独立运行版签到（纯记账）。
 * 不再依赖任何 Minecraft 玩家实体或游戏内经济系统；
 * 签到所得金币直接累计到本地账号余额，可随时查询。
 */
public class SignInManager {
    private static final Path DATA_DIR = Path.of("config", "xingyuebot");
    private static final Path DATA_FILE = DATA_DIR.resolve("signins.json");
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final DateTimeFormatter DATE_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd");
    private static final Random RANDOM = new Random();

    private final Map<String, SignInRecord> records = new ConcurrentHashMap<>();
    private final Map<String, Integer> balances = new ConcurrentHashMap<>();

    public SignInManager() {
        load();
        XingyueBot.LOGGER.info("SignInManager initialized (standalone accounting)");
    }

    /** 签到：accountId 可为 QQ 号/openId，displayName 仅为展示名。 */
    public synchronized String doSignIn(String accountId, String displayName) {
        if (!Config.signInEnabled) {
            return "签到功能已关闭";
        }

        String today = LocalDate.now().format(DATE_FMT);
        SignInRecord rec = records.get(accountId);

        if (rec != null && rec.lastSignInDate.equals(today)) {
            return "你今天已经签到过了！明天再来吧";
        }

        int cycleDay;
        if (rec == null || !rec.lastSignInDate.equals(yesterday())) {
            cycleDay = 1;
        } else {
            cycleDay = rec.cycleDay % Config.signInCycleDays + 1;
        }

        boolean isBonus = (cycleDay == Config.signInCycleDays);
        int reward;
        if (isBonus) {
            reward = Config.signInBonusMinCoins + RANDOM.nextInt(Config.signInBonusMaxCoins - Config.signInBonusMinCoins + 1);
        } else {
            reward = Config.signInMinCoins + RANDOM.nextInt(Config.signInMaxCoins - Config.signInMinCoins + 1);
        }

        int totalEarned = (rec != null ? rec.totalEarned : 0) + reward;
        int balance = balances.getOrDefault(accountId, 0) + reward;
        records.put(accountId, new SignInRecord(accountId, displayName, today, cycleDay, totalEarned));
        balances.put(accountId, balance);
        save();

        String suffix = isBonus ? " [第" + cycleDay + "天 Bonus!]" : " (第" + cycleDay + "/" + Config.signInCycleDays + "天)";
        return "签到成功获得：" + reward + " 金币" + suffix
                + "\n当前余额：" + balance + " 金币"
                + "\n总签到获得：" + totalEarned + " 金币";
    }

    public synchronized String getSignInInfo(String accountId, String displayName) {
        if (!Config.signInEnabled) {
            return "签到功能已关闭";
        }

        SignInRecord rec = records.get(accountId);
        if (rec == null) {
            return "你还没有签到过，发送 /sign 开始签到吧！";
        }

        String today = LocalDate.now().format(DATE_FMT);
        int balance = balances.getOrDefault(accountId, 0);
        if (rec.lastSignInDate.equals(today)) {
            StringBuilder sb = new StringBuilder("今日已签到 (第" + rec.cycleDay + "/" + Config.signInCycleDays + "天");
            if (rec.cycleDay == Config.signInCycleDays) sb.append(" [Bonus!]");
            sb.append(")\n当前余额：").append(balance).append(" 金币");
            sb.append("\n总签到获得：").append(rec.totalEarned).append(" 金币");
            return sb.toString();
        }
        return "今天还没有签到，发送 /sign 签到吧！\n上次签到: " + rec.lastSignInDate + " (第" + rec.cycleDay + "天)"
                + "\n当前余额：" + balance + " 金币"
                + "\n总签到获得：" + rec.totalEarned + " 金币";
    }

    /** 查询余额。 */
    public synchronized String getBalance(String accountId) {
        return "当前余额：" + balances.getOrDefault(accountId, 0) + " 金币";
    }

    /** 增加余额（纯记账）。 */
    public synchronized String addCoins(String accountId, int amount) {
        if (amount <= 0) return "§c数量必须大于0";
        int balance = balances.getOrDefault(accountId, 0) + amount;
        balances.put(accountId, balance);
        save();
        return "§a已入账 " + amount + " 金币，当前余额：" + balance;
    }

    /** 扣减余额（纯记账）。 */
    public synchronized String deductCoins(String accountId, int amount) {
        if (amount <= 0) return "§c数量必须大于0";
        int balance = balances.getOrDefault(accountId, 0);
        if (balance < amount) return "§c余额不足";
        balances.put(accountId, balance - amount);
        save();
        return "§a已扣除 " + amount + " 金币，当前余额：" + (balance - amount);
    }

    private String yesterday() {
        return LocalDate.now().minusDays(1).format(DATE_FMT);
    }

    // === Persistence ===

    @SuppressWarnings("unchecked")
    private void load() {
        try {
            if (!Files.exists(DATA_FILE)) return;
            try (Reader reader = Files.newBufferedReader(DATA_FILE)) {
                Type type = new TypeToken<Map<String, List<Map<String, Object>>>>() {}.getType();
                Map<String, List<Map<String, Object>>> data = GSON.fromJson(reader, type);
                if (data == null) return;

                List<Map<String, Object>> recList = data.get("records");
                if (recList != null) {
                    for (Map<String, Object> m : recList) {
                        String id = m.get("accountId") != null ? (String) m.get("accountId") : (String) m.get("qqId");
                        String name = (String) m.get("displayName");
                        if (name == null) name = (String) m.get("playerName");
                        String date = (String) m.get("lastSignInDate");
                        int day = m.get("cycleDay") instanceof Number n ? n.intValue() : 1;
                        int total = m.get("totalEarned") instanceof Number n ? n.intValue() : 0;
                        if (id != null) records.put(id, new SignInRecord(id, name != null ? name : "", date != null ? date : "", day, total));
                    }
                }

                Object bal = data.get("balances");
                if (bal instanceof Map<?, ?> balMap) {
                    for (var e : balMap.entrySet()) {
                        if (e.getKey() != null && e.getValue() instanceof Number n)
                            balances.put(e.getKey().toString(), n.intValue());
                    }
                } else {
                    // 兼容旧版：把 pendingRewards 也纳入余额
                    List<Map<String, Object>> pendList = data.get("pendingRewards");
                    if (pendList != null) {
                        for (Map<String, Object> m : pendList) {
                            String name = (String) m.get("playerName");
                            int amt = m.get("amount") instanceof Number n ? n.intValue() : 0;
                            if (name != null) balances.merge(name, amt, Integer::sum);
                        }
                    }
                }
            }
        } catch (Exception e) {
            XingyueBot.LOGGER.error("Failed to load sign-in data", e);
        }
    }

    private synchronized void save() {
        try {
            if (!Files.exists(DATA_DIR)) Files.createDirectories(DATA_DIR);

            List<Map<String, Object>> recList = new ArrayList<>();
            for (SignInRecord r : records.values()) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("accountId", r.accountId);
                m.put("displayName", r.displayName);
                m.put("lastSignInDate", r.lastSignInDate);
                m.put("cycleDay", r.cycleDay);
                m.put("totalEarned", r.totalEarned);
                recList.add(m);
            }

            Map<String, Object> bal = new LinkedHashMap<>();
            for (var e : balances.entrySet()) {
                bal.put(e.getKey(), e.getValue());
            }

            Map<String, Object> data = new LinkedHashMap<>();
            data.put("records", recList);
            data.put("balances", bal);

            try (Writer w = Files.newBufferedWriter(DATA_FILE)) {
                GSON.toJson(data, w);
            }
        } catch (IOException e) {
            XingyueBot.LOGGER.error("Failed to save sign-in data", e);
        }
    }

    private record SignInRecord(String accountId, String displayName, String lastSignInDate, int cycleDay, int totalEarned) {}
}
