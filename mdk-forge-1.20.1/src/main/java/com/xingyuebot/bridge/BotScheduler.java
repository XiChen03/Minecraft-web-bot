package com.xingyuebot.bridge;

import com.xingyuebot.Config;
import com.xingyuebot.XingyueBot;

import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * 自部署 Bot（NapCat / OneBot）定时重连。
 *
 * 为什么需要：自部署 Bot 长时间挂着之后，WebSocket 有时会进入"连接还在但实际已经失效"的
 * 状态（发消息没反应、收不到群消息），只能重启 Bot 才能恢复。定时定点重连可以兜住这种情况。
 *
 * 实现：一个守护线程每 20 秒醒一次，命中配置的时间点（HH:mm）且这一分钟内没触发过就重连。
 * 用「分钟级去重」而不是 cron，是因为不需要精确到秒，也不会重复触发。
 */
public final class BotScheduler {

    private static final DateTimeFormatter HHMM = DateTimeFormatter.ofPattern("HH:mm");

    private static volatile boolean running = false;
    private static volatile Thread worker;
    /** 已经触发过的时间点，避免同一分钟内重复重连 */
    private static String lastFiredMinute = "";

    private BotScheduler() {}

    public static synchronized void start() {
        if (running) return;
        running = true;
        worker = new Thread(BotScheduler::loop, "xingyue-bot-scheduler");
        worker.setDaemon(true);
        worker.start();
        XingyueBot.LOGGER.info("Bot 定时重连调度器已启动");
    }

    public static synchronized void stop() {
        running = false;
        Thread t = worker;
        worker = null;
        if (t != null) t.interrupt();
    }

    private static void loop() {
        while (running) {
            try {
                Thread.sleep(20_000L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
            try {
                tick();
            } catch (Exception e) {
                XingyueBot.LOGGER.warn("定时重连检查失败: {}", e.getMessage());
            }
        }
    }

    private static void tick() {
        // 只在自部署 Bot 模式下有意义
        if (!"napcatqq".equals(Config.botMode)) return;
        if (!Config.napcatReconnectEnabled) return;

        LocalTime now = LocalTime.now();
        String hhmm = now.format(HHMM);
        String minuteKey = hhmm;

        // 同一分钟内只处理一次
        if (minuteKey.equals(lastFiredMinute)) return;

        if (!parseTimes().contains(hhmm)) return;

        lastFiredMinute = minuteKey;
        XingyueBot.LOGGER.info("定时重连触发（{}），正在重启自部署 Bot…", hhmm);
        try {
            XingyueBot.restartBot();
            XingyueBot.LOGGER.info("定时重连完成（{}）", hhmm);
        } catch (Exception e) {
            XingyueBot.LOGGER.warn("定时重连失败: {}", e.getMessage());
        }
    }

    /** 解析 "06:00,12:00" 这类配置；非法项直接忽略 */
    private static Set<String> parseTimes() {
        Set<String> out = new LinkedHashSet<>();
        String raw = Config.napcatReconnectTimes;
        if (raw == null || raw.isBlank()) return out;
        for (String part : raw.split("[,，\\s]+")) {
            String s = part.trim();
            if (s.isEmpty()) continue;
            // 兼容 6:00 / 06:00 两种写法
            String[] hm = s.split(":");
            if (hm.length != 2) continue;
            try {
                int h = Integer.parseInt(hm[0].trim());
                int m = Integer.parseInt(hm[1].trim());
                if (h < 0 || h > 23 || m < 0 || m > 59) continue;
                out.add(String.format("%02d:%02d", h, m));
            } catch (NumberFormatException ignored) {
            }
        }
        return out;
    }
}
