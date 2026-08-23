package com.xingyuebot;

import com.xingyuebot.bot.MemberCache;

/**
 * XingyueBot 独立运行的入口。
 * 用法：java -jar xingyuebot.jar [--port <port>]
 *   --port / -p：覆盖 Web 面板端口，例如端口被占用时用：
 *      java -jar xingyuebot.jar --port 9090
 */
public class Main {

    public static void main(String[] args) {
        Config.load();
        // 命令行参数最后应用，优先级最高（可覆盖 config.json 中的端口）
        parseArgs(args);
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            MemberCache.shutdown();
            XingyueBot.stopServices();
            XingyueBot.LOGGER.info("XingyueBot stopped");
        }, "xingyuebot-shutdown"));

        XingyueBot.LOGGER.info("Starting XingyueBot standalone ...");
        XingyueBot.startServices();
        if (XingyueBot.webServer != null) {
            XingyueBot.LOGGER.info("Web panel: http://localhost:{}", Config.webPort);
        }
    }

    /** 解析 --port/-p 参数，覆盖 Web 面板端口。 */
    private static void parseArgs(String[] args) {
        for (int i = 0; i < args.length; i++) {
            String a = args[i];
            if (("--port".equals(a) || "-p".equals(a)) && i + 1 < args.length) {
                try {
                    int p = Integer.parseInt(args[i + 1]);
                    if (p > 0 && p < 65536) {
                        Config.webPort = p;
                        XingyueBot.LOGGER.info("Web panel port overridden to {}", p);
                    }
                } catch (NumberFormatException ignored) {
                }
            } else if (a.startsWith("--port=")) {
                try {
                    int p = Integer.parseInt(a.substring("--port=".length()));
                    if (p > 0 && p < 65536) {
                        Config.webPort = p;
                        XingyueBot.LOGGER.info("Web panel port overridden to {}", p);
                    }
                } catch (NumberFormatException ignored) {
                }
            }
        }
    }
}
