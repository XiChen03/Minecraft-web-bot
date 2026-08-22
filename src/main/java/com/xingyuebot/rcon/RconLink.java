package com.xingyuebot.rcon;

import com.xingyuebot.Config;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * RCON 互通整合层：
 *  - QQ → 游戏：广播 /say、查询在线 /list、发金币（可配置指令模板）、任意 /rcon <cmd>
 *  - 游戏 → QQ：轮询服务器 logs/latest.log，解析玩家聊天/进出服/死亡推送回 QQ。
 * 断线自动重连。仅在 {@link Config#rconEnabled} 为 true 时运行。
 */
public class RconLink {
    private static final Logger LOGGER = LoggerFactory.getLogger(RconLink.class);

    /** 把消息推送到指定 QQ 群的回调。 */
    public interface GroupSender {
        void sendToGroups(List<String> groupIds, String message);
    }

    private final GroupSender sender;
    private final AtomicBoolean running = new AtomicBoolean(false);
    private final ExecutorService pool = Executors.newCachedThreadPool();

    // 在线玩家缓存（供“绑定检测/在线”查询）
    private volatile List<String> onlinePlayers = new ArrayList<>();

    // 日志轮询状态
    private long lastFileSize = 0;
    private boolean fileInitialized = false;

    // 通用日志解析正则（Forge 1.20.1）
    private static final Pattern P_JOIN = Pattern.compile("(\\S+?) joined the game");
    private static final Pattern P_LEFT = Pattern.compile("(\\S+?) left the game");
    private static final Pattern P_DEATH = Pattern.compile("(?:\\.git|:)? ?(?<name>\\S+?) (?:was shot by|was slain by|was pricked to death|drowned|fell from a high place|hit the ground too hard|fell off|lava|burned to death|blew up|was killed by|died|was suffocated in a wall|was squashed|went off with a bang)");
    private static final Pattern P_CHAT = Pattern.compile("^\\s*<($|[^>]+)> (.+)$");

    public RconLink(GroupSender sender) {
        this.sender = sender;
    }

    /** 返回当前指向的连接（每次调用都会检测并尽力重建）。 */
    private RconClient currentClient() {
        RconClient c = client;
        if (c == null) return null;
        return c;
    }

    private volatile RconClient client;
    private volatile long lastConnectAttempt = 0;

    public synchronized void start() {
        if (!Config.rconEnabled) return;
        if (!running.compareAndSet(false, true)) return;
        LOGGER.info("RCON link starting: {}:{}, log={}", Config.rconHost, Config.rconPort, Config.rconLogPath);
        pool.submit(this::connectLoop);
        if (Config.rconEventToQQ && Config.rconLogPath != null && !Config.rconLogPath.isEmpty()) {
            pool.submit(this::logWatchLoop);
        }
    }

    public synchronized void stop() {
        running.set(false);
        RconClient c = client;
        client = null;
        if (c != null) c.close();
        pool.shutdownNow();
    }

    /** 后台连接循环：启动即连接，断线后自动重连。 */
    private void connectLoop() {
        while (running.get()) {
            if (client == null) {
                try {
                    RconClient c = new RconClient(Config.rconHost, Config.rconPort, Config.rconPassword, 5000);
                    if (c.connect()) {
                        client = c;
                        LOGGER.info("RCON connected");
                    } else {
                        LOGGER.warn("RCON auth failed (wrong password?)");
                        c.close();
                        sleep(8000);
                    }
                } catch (Exception e) {
                    LOGGER.debug("RCON connect failed: {}", e.getMessage());
                    sleep(5000);
                }
            } else {
                sleep(3000);
            }
        }
    }

    public boolean isReady() {
        RconClient c = client;
        return c != null && c.isConnected();
    }

    /** QQ → 游戏广播（/say）。 */
    public boolean sayToGame(String message) {
        RconClient c = client;
        if (c == null || !c.isConnected()) return false;
        String cleaned = message.replaceAll("§[0-9a-fklmnor]", "");
        String resp = c.sendSync("/say " + cleaned);
        return resp != null;
    }

    /** 返回在线玩家名列表（可能略旧，由 /list 轮询更新）。 */
    public List<String> getOnlinePlayers() {
        return onlinePlayers;
    }

    /** 刷新在线玩家（/list 立即查询）。 */
    public List<String> refreshOnlinePlayers() {
        RconClient c = client;
        if (c == null || !c.isConnected()) return onlinePlayers;
        String resp = c.sendSync("/list");
        if (resp == null) return onlinePlayers;
        onlinePlayers = parseList(resp);
        return onlinePlayers;
    }

    /** 解析 /list 输出里的玩家名。兼容 "§a0§r/§a20§r" 与 "在线玩家: a, b"。 */
    public static List<String> parseList(String output) {
        List<String> names = new ArrayList<>();
        if (output == null) return names;
        // 取冒号后的玩家列表部分（1.20 形如 "There are 0 of a max of 20 players online:" 或 RCON 输出包含逗号分隔）
        String colon = output;
        int ci = output.lastIndexOf(':');
        if (ci >= 0) colon = output.substring(ci + 1);
        String[] parts = colon.split(",");
        Pattern name = Pattern.compile("[ \\u00a7A-Za-z0-9_]{1,16}");
        for (String p : parts) {
            String trimmed = stripColor(p);
            if (!trimmed.isEmpty()) names.add(trimmed);
        }
        return names;
    }

    private static String stripColor(String s) {
        if (s == null) return "";
        return s.replaceAll("§[0-9a-fklmnor]", "").replaceAll("[\\[\\]]", "").replace(":", "").trim();
    }

    /** 给玩家发金币（用配置的指令模板）。 */
    public String giveCoins(String player, int amount) {
        String tpl = Config.rconCoinAddCmd;
        if (tpl == null || tpl.trim().isEmpty()) {
            return "未配置 rconCoinAddCmd（加币指令模板）";
        }
        String cmd = tpl.replace("{player}", player).replace("{amount}", String.valueOf(amount));
        RconClient c = client;
        if (c == null || !c.isConnected()) return "RCON 未连接";
        String resp = c.sendSync(cmd);
        return resp == null ? "指令执行失败" : ("已执行: " + cmd + "\n" + stripColor(resp));
    }

    /** 通过 RCON 执行任意命令。 */
    public String execute(String command) {
        RconClient c = client;
        if (c == null || !c.isConnected()) return "RCON 未连接";
        String cleaned = command.replaceAll("§[0-9a-fklmnor]", "");
        String resp = c.sendSync(cleaned.startsWith("/") ? cleaned : "/" + cleaned);
        return resp == null ? "执行失败" : stripColor(resp);
    }

    // ==================== latest.log 轮询（游戏 → QQ）====================

    private void logWatchLoop() {
        lastFileSize = 0;
        fileInitialized = false;
        while (running.get()) {
            try {
                watchOnce(Config.rconLogPath);
            } catch (Exception e) {
                LOGGER.debug("log watch error: {}", e.getMessage());
            }
            sleep(2000);
        }
    }

    private void watchOnce(String path) throws IOException {
        File f = new File(path);
        if (!f.exists() || !f.isFile()) return;
        long size = f.length();
        if (!fileInitialized) {
            // 首次启动只定位，不读历史
            lastFileSize = size;
            fileInitialized = true;
            return;
        }
        if (size < lastFileSize) {
            lastFileSize = 0; // 日志被截断/轮转，重新定位
        }
        if (size == lastFileSize) return;
        List<String> lines = new ArrayList<>();
        try (RandomAccessFile raf = new RandomAccessFile(f, "r")) {
            raf.seek(lastFileSize);
            int n = (int) (size - lastFileSize);
            byte[] buf = new byte[n];
            int r = raf.read(buf);
            lastFileSize = raf.getFilePointer();
            String text = new String(buf, 0, Math.max(r, 0), StandardCharsets.UTF_8);
            for (String line : text.split("\\r?\\n")) {
                if (!line.trim().isEmpty()) lines.add(line);
            }
        }
        for (String line : lines) {
            String trimmed = line.trim();
            if (trimmed.isEmpty()) continue;
            String event = parseLogEvent(trimmed);
            if (event != null) {
                sender.sendToGroups(targetGroups(), event);
            }
        }
    }

    private List<String> targetGroups() {
        String g = Config.rconTargetGroups;
        List<String> list = new ArrayList<>();
        if (g != null && !g.trim().isEmpty()) {
            String[] arr = g.split(",");
            for (String s : arr) if (!s.trim().isEmpty()) list.add(s.trim());
            return list;
        }
        if (Config.qqBotGroupIds != null) list.addAll(Config.qqBotGroupIds);
        // NapCat 模式 auto-accept，空列表表示不限
        return list;
    }

    /** 解析一行日志，若能识别出“进服/离开/死亡/聊天”事件则返回格式化消息，否则 null。 */
    public static String parseLogEvent(String line) {
        if (line == null) return null;
        // 去掉日志前缀 [HH:mm:ss] [logger]: 
        String body = line;
        int close = body.indexOf("]: ");
        if (close > 0) body = body.substring(close + 3);
        // 去掉开头的额外 [Server thread/INFO] 若仍存在
        int c2 = body.indexOf("]: ");
        if (c2 > 0 && c2 < 80 && body.substring(0, c2).startsWith("[")) body = body.substring(c2 + 3);
        body = body.trim();

        Matcher j = P_JOIN.matcher(body);
        if (j.find()) return "§e" + j.group(1) + " 加入了游戏";
        Matcher l = P_LEFT.matcher(body);
        if (l.find()) return "§e" + l.group(1) + " 离开了游戏";
        Matcher d = P_DEATH.matcher(body);
        if (d.find()) return "§c" + body;
        Matcher c = P_CHAT.matcher(body);
        if (c.matches()) {
            String name = c.group(1);
            String msg = c.group(2);
            if (msg != null && !msg.isEmpty() && !name.equals("-")) {
                return "§7[MC] §f" + name + "§7: " + msg;
            }
        }
        return null;
    }

    private void sleep(long ms) {
        try { Thread.sleep(ms); } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
    }
}
