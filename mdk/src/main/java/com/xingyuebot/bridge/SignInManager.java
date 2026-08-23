package com.xingyuebot.bridge;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.reflect.TypeToken;
import com.xingyuebot.Config;
import com.xingyuebot.XingyueBot;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.server.ServerLifecycleHooks;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.lang.reflect.Method;
import java.lang.reflect.Type;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

public class SignInManager {
    private static final Path DATA_DIR = Path.of("config", "xingyuebot");
    private static final Path DATA_FILE = DATA_DIR.resolve("signins.json");
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final DateTimeFormatter DATE_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd");
    private static final Random RANDOM = new Random();

    private final Map<String, SignInRecord> records = new ConcurrentHashMap<>();
    private final Map<String, Integer> pendingRewards = new ConcurrentHashMap<>();

    private Method addBalanceMethod;
    private Method deductBalanceMethod;
    private boolean sellBoxReady = false;

    public SignInManager() {
        trySellBox();
        load();
        XingyueBot.LOGGER.info("SignInManager initialized");
    }

    private void trySellBox() {
        try {
            Class<?> economyClass = Class.forName("com.sellbox.mod.shop.SellBoxEconomy");
            addBalanceMethod = economyClass.getMethod("addBalance", ServerPlayer.class, int.class);
            deductBalanceMethod = economyClass.getMethod("deductBalance", ServerPlayer.class, int.class);
            sellBoxReady = true;
            XingyueBot.LOGGER.info("SellBox economy API found, will use SellBox coins for sign-in and economy commands");
        } catch (Exception e) {
            sellBoxReady = false;
            XingyueBot.LOGGER.info("SellBox economy not found ({}), sign-in will not grant coins", e.getClass().getSimpleName());
        }
    }

    public synchronized String doSignIn(String qqId, String playerName) {
        if (!Config.signInEnabled) {
            return "签到功能已关闭";
        }

        String today = LocalDate.now().format(DATE_FMT);
        SignInRecord rec = records.get(qqId);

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
        records.put(qqId, new SignInRecord(qqId, playerName, today, cycleDay, totalEarned));
        save();

        if (giveMoney(playerName, reward)) {
            String suffix = isBonus ? " §e[第" + cycleDay + "天 Bonus!]" : " §7(第" + cycleDay + "/" + Config.signInCycleDays + "天)";
            int pending = pendingRewards.getOrDefault(playerName, 0);
            return "§a签到成功获得：§6" + reward + " 金币" + suffix
                    + "\n§7剩余未上线领取：§6" + pending + " 金币"
                    + "\n§7总签到获得：§6" + totalEarned + " 金币";
        }

        pendingRewards.merge(playerName, reward, Integer::sum);
        save();
        String suffix = isBonus ? " §e[第" + cycleDay + "天 Bonus!]" : " §7(第" + cycleDay + "/" + Config.signInCycleDays + "天)";
        int pending = pendingRewards.getOrDefault(playerName, 0);
        return "§a签到成功获得：§6" + reward + " 金币" + suffix
                + "\n§7剩余未上线领取：§6" + pending + " 金币"
                + "\n§7总签到获得：§6" + totalEarned + " 金币";
    }

    public synchronized String getSignInInfo(String qqId, String playerName) {
        if (!Config.signInEnabled) {
            return "签到功能已关闭";
        }

        SignInRecord rec = records.get(qqId);
        if (rec == null) {
            return "你还没有签到过，发送 /sign 开始签到吧！\n绑定玩家: " + playerName;
        }

        String today = LocalDate.now().format(DATE_FMT);
        if (rec.lastSignInDate.equals(today)) {
            StringBuilder sb = new StringBuilder("今日已签到 (第" + rec.cycleDay + "/" + Config.signInCycleDays + "天");
            if (rec.cycleDay == Config.signInCycleDays) sb.append(" §e[Bonus!]");
            sb.append("§7)\n绑定玩家: ").append(rec.playerName);
            int pending = pendingRewards.getOrDefault(rec.playerName, 0);
            if (pending > 0) sb.append("\n§7未上线领取：§6").append(pending).append(" 金币");
            sb.append("\n§7总签到获得：§6").append(rec.totalEarned).append(" 金币");
            return sb.toString();
        }
        return "今天还没有签到，发送 /sign 签到吧！\n上次签到: " + rec.lastSignInDate + " (第" + rec.cycleDay + "天)\n绑定玩家: " + rec.playerName
                + "\n§7总签到获得：§6" + rec.totalEarned + " 金币";
    }

    public synchronized String claimPending(String playerName) {
        Integer pending = pendingRewards.remove(playerName);
        if (pending == null || pending <= 0) return null;

        if (giveMoney(playerName, pending)) {
            save();
            return "§a已发放离线签到奖励 §6" + pending + " 金币";
        }
        pendingRewards.put(playerName, pending);
        return "§c发放金币失败（玩家不在线或经济系统异常），上线后自动领取";
    }

    private boolean giveMoney(String playerName, int amount) {
        MinecraftServer server = ServerLifecycleHooks.getCurrentServer();
        if (server == null) return false;

        ServerPlayer player = server.getPlayerList().getPlayerByName(playerName);
        if (player == null) return false;

        if (!sellBoxReady) trySellBox();

        if (sellBoxReady && addBalanceMethod != null) {
            try {
                addBalanceMethod.invoke(null, player, amount);
                return true;
            } catch (Exception e) {
                XingyueBot.LOGGER.warn("Failed to add sign-in money: {}", e.getMessage());
            }
        }
        return false;
    }

    public String addCoins(String playerName, int amount) {
        MinecraftServer server = ServerLifecycleHooks.getCurrentServer();
        if (server == null) return "§c服务器未就绪";
        ServerPlayer player = server.getPlayerList().getPlayerByName(playerName);
        if (player == null) return "§c玩家不在线: " + playerName;

        if (!sellBoxReady) trySellBox();
        if (!sellBoxReady || addBalanceMethod == null)
            return "§c经济系统未加载";

        try {
            addBalanceMethod.invoke(null, player, amount);
            return "§a已给 §6" + playerName + " §a" + amount + " 金币";
        } catch (Exception e) {
            XingyueBot.LOGGER.warn("Failed to add coins: {}", e.getMessage());
            return "§c操作失败: " + e.getMessage();
        }
    }

    public String deductCoins(String playerName, int amount) {
        MinecraftServer server = ServerLifecycleHooks.getCurrentServer();
        if (server == null) return "§c服务器未就绪";
        ServerPlayer player = server.getPlayerList().getPlayerByName(playerName);
        if (player == null) return "§c玩家不在线: " + playerName;

        if (!sellBoxReady) trySellBox();
        if (!sellBoxReady || deductBalanceMethod == null)
            return "§c经济系统未加载";

        try {
            boolean ok = (boolean) deductBalanceMethod.invoke(null, player, amount);
            if (ok) return "§a已扣 §6" + playerName + " §a" + amount + " 金币";
            return "§c余额不足";
        } catch (Exception e) {
            XingyueBot.LOGGER.warn("Failed to deduct coins: {}", e.getMessage());
            return "§c操作失败: " + e.getMessage();
        }
    }

    @SubscribeEvent
    public void onPlayerLogin(PlayerEvent.PlayerLoggedInEvent event) {
        String name = event.getEntity().getName().getString();
        String msg = claimPending(name);
        if (msg != null) {
            event.getEntity().sendSystemMessage(Component.literal(msg));
        }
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
                        String qq = (String) m.get("qqId");
                        String name = (String) m.get("playerName");
                        String date = (String) m.get("lastSignInDate");
                        int day = m.get("cycleDay") instanceof Number n ? n.intValue() : 1;
                        int total = m.get("totalEarned") instanceof Number n ? n.intValue() : 0;
                        if (qq != null) records.put(qq, new SignInRecord(qq, name != null ? name : "", date != null ? date : "", day, total));
                    }
                }

                List<Map<String, Object>> pendList = data.get("pendingRewards");
                if (pendList != null) {
                    for (Map<String, Object> m : pendList) {
                        String name = (String) m.get("playerName");
                        int amt = m.get("amount") instanceof Number n ? n.intValue() : 0;
                        if (name != null && amt > 0) pendingRewards.put(name, amt);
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
                m.put("qqId", r.qqId);
                m.put("playerName", r.playerName);
                m.put("lastSignInDate", r.lastSignInDate);
                m.put("cycleDay", r.cycleDay);
                m.put("totalEarned", r.totalEarned);
                recList.add(m);
            }

            List<Map<String, Object>> pendList = new ArrayList<>();
            for (var e : pendingRewards.entrySet()) {
                if (e.getValue() > 0) {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("playerName", e.getKey());
                    m.put("amount", e.getValue());
                    pendList.add(m);
                }
            }

            Map<String, Object> data = new LinkedHashMap<>();
            data.put("records", recList);
            data.put("pendingRewards", pendList);

            try (Writer w = Files.newBufferedWriter(DATA_FILE)) {
                GSON.toJson(data, w);
            }
        } catch (IOException e) {
            XingyueBot.LOGGER.error("Failed to save sign-in data", e);
        }
    }

    private record SignInRecord(String qqId, String playerName, String lastSignInDate, int cycleDay, int totalEarned) {}
}
