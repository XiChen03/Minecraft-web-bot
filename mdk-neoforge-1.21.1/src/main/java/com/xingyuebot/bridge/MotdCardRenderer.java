package com.xingyuebot.bridge;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.xingyuebot.Config;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.GradientPaint;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.awt.image.RenderedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.Base64;
import javax.imageio.ImageIO;

/**
 * 将 MC 服务器状态 JSON 渲染成一张 PNG 卡片图片（与 XingyueBot 原版一致）。
 * 输入来自 WebServer.pingMotdServer(...) 返回的 JSON，字段约定：
 *   - online: bool
 *   - version: String
 *   - players: { online:int, max:int, list:[ {id,name} ] }
 *   - motd:    { clean:[ "...", ... ] }（取第一行）
 *   - icon:    "data:image/png;base64,..."（可选，取逗号后的 base64）
 */
public final class MotdCardRenderer {
    public static final int WIDTH = 674;
    public static final int HEIGHT = 226;

    /** 主显示字体（拙楷 ChillZhuoKai）：好看，字库较全（星玥未眠等均可显示）。 */
    private static final String FONT_RESOURCE = "/assets/xingyuebot/font/ChillZhuoKai.ttf";
    private static final Font CJK_FONT;
    /** 中文兜底字体（思源黑体 Noto Sans SC）：补全主字体缺失的汉字/标点。 */
    private static final String FALLBACK_FONT_RESOURCE = "/assets/xingyuebot/font/NotoSansSC-Regular.ttf";
    private static final Font FALLBACK_FONT;
    /** 符号兜底字体（Noto Sans Symbols2）：补全 ❀✿◕ 等花/几何符号。 */
    private static final String SYMBOL_FONT_RESOURCE = "/assets/xingyuebot/font/NotoSansSymbols-Regular.ttf";
    private static final Font SYMBOL_FONT;
    /** 拉丁符号兜底字体（Noto Sans）：补全 ‿（undertie）等较冷门的拉丁符号。 */
    private static final String LATIN_FONT_RESOURCE = "/assets/xingyuebot/font/NotoSans-Regular.ttf";
    private static final Font LATIN_FONT;
    /** 系统符号兜底字体：Segoe UI Symbol (Windows) / DejaVu Sans (Linux) 等，补全 ✿◕‿ 等 Unicode 符号。 */
    private static final Font SYSTEM_SYMBOL_FONT;
    /** 兜底字体链：依次尝试，直到找到能显示当前字符的字体。 */
    private static Font[] fallbackChain() {
        return new Font[]{FALLBACK_FONT, SYMBOL_FONT, LATIN_FONT, SYSTEM_SYMBOL_FONT};
    }

    private MotdCardRenderer() {}

    /**
     * 字全兜底字体获取：优先用打包的思源黑体；若其未加载，再退回系统可显示中文的字体，
     * 最后退回 SansSerif，避免在无中文字体的服务器上把中文渲染成方格（tofu）。
     */
    private static Font cjkFallback() {
        if (FALLBACK_FONT != null) {
            return FALLBACK_FONT;
        }
        String[] candidates = {
                "Microsoft YaHei", "微软雅黑", "SimSun", "宋体",
                "PingFang SC", "Noto Sans CJK SC", "Source Han Sans SC",
                "Noto Sans SC", "WenQuanYi Micro Hei", "Heiti SC", "Droid Sans Fallback"
        };
        for (String name : candidates) {
            try {
                Font f = new Font(name, Font.PLAIN, 13);
                if (f.canDisplay('在') && f.canDisplay('风') && f.canDisplay('玩') && f.canDisplay('玥')) {
                    return f;
                }
            } catch (Exception ignored) {
                // 继续尝试下一个候选字体
            }
        }
        return new Font(Font.SANS_SERIF, Font.PLAIN, 13);
    }

    private static Font cjkPlain(float size) {
        Font f = CJK_FONT;
        if (f == null) f = cjkFallback();
        return f.deriveFont(Font.PLAIN, size);
    }

    private static Font cjkBold(float size) {
        Font f = CJK_FONT;
        if (f == null) f = cjkFallback();
        return f.deriveFont(Font.BOLD, size);
    }

    public static byte[] render(JsonObject status, String address) throws Exception {
        BufferedImage image = new BufferedImage(WIDTH, HEIGHT, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = image.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);

            // 深蓝渐变背景
            g.setPaint(new GradientPaint(0f, 0f, new Color(1842489), (float) WIDTH, (float) HEIGHT, new Color(990506)));
            g.fillRect(0, 0, WIDTH, HEIGHT);

            // 半透明网格线
            g.setColor(new Color(100, 130, 255, 18));
            g.setStroke(new BasicStroke(1.0f));
            for (int x = 0; x < WIDTH; x += 28) g.drawLine(x, 0, x, HEIGHT);
            for (int y = 0; y < HEIGHT; y += 28) g.drawLine(0, y, WIDTH, y);

            // 右上角装饰圆
            g.setColor(new Color(80, 120, 255, 28));
            g.fillOval(504, -100, 260, 260);

            // 卡片圆角边框
            g.setColor(new Color(255, 255, 255, 20));
            g.fillRoundRect(14, 14, 646, 198, 18, 18);
            g.setColor(new Color(8, 12, 28, 120));
            g.fillRoundRect(16, 16, 642, 194, 16, 16);

            // 服务器图标
            BufferedImage icon = decodeIcon(status);
            if (icon != null) {
                g.setColor(new Color(0, 0, 0, 80));
                g.fillRoundRect(30, 59, 82, 82, 14, 14);
                g.drawImage(icon, 37, 66, 68, 68, null);
            } else {
                g.setColor(new Color(102, 126, 234, 70));
                g.fillRoundRect(30, 59, 82, 82, 14, 14);
                drawText(g, "MC", 71, 108, new Font("Segoe UI", Font.BOLD, 24), Color.WHITE, true);
            }

            // 标题与地址
            String title = Config.motdCardTitle == null || Config.motdCardTitle.isBlank() ? "星玥未眠查服系统" : Config.motdCardTitle;
            drawText(g, trim(title, 28), 130, 48, cjkBold(22f), Color.WHITE, false);
            drawText(g, trim(address, 42), 131, 72, cjkPlain(12f), new Color(176, 190, 220), false);

            // 在线状态徽标
            g.setColor(new Color(55, 205, 145, 38));
            g.fillRoundRect(529, 31, 105, 30, 15, 15);
            g.setColor(new Color(82, 224, 165));
            g.fillOval(546, 42, 8, 8);
            drawText(g, "在线", 562, 52, cjkBold(13f), new Color(140, 245, 195), false);

            // TPS 徽标：「在线」左侧，数值由调用方写入 status.tps；没有该字段就不画
            if (Config.motdCardShowTps && status.has("tps") && !status.get("tps").isJsonNull()) {
                double tps = status.get("tps").getAsDouble();
                // 颜色分级：>=18 绿、>=15 黄、其余红
                Color accent = tps >= 18 ? new Color(82, 224, 165)
                        : (tps >= 15 ? new Color(240, 200, 90) : new Color(235, 110, 110));
                g.setColor(new Color(accent.getRed(), accent.getGreen(), accent.getBlue(), 34));
                g.fillRoundRect(437, 31, 84, 30, 15, 15);
                String tpsText = String.format(java.util.Locale.ROOT, "TPS %.1f", tps);
                drawText(g, tpsText, 479, 52, new Font("Segoe UI", Font.BOLD, 12), accent, true);
            }

            // 玩家信息卡
            JsonObject players = status.has("players") && status.get("players").isJsonObject()
                    ? status.getAsJsonObject("players") : new JsonObject();
            int online = players.has("online") ? players.get("online").getAsInt() : 0;
            int max = players.has("max") ? players.get("max").getAsInt() : 0;
            String version = status.has("version") ? status.get("version").getAsString() : "未知版本";
            drawInfoCard(g, 130, 88, 153, 52, "在线玩家", online + " / " + max, new Color(102, 126, 234));
            drawInfoCard(g, 293, 88, 153, 52, "服务器版本", trim(version, 18), new Color(75, 181, 235));
            drawInfoCard(g, 456, 88, 174, 52, "查询地址", trim(address, 25), new Color(167, 112, 234));

            // MOTD 文案
            String motd = "欢迎来到 Minecraft 服务器";
            if (status.has("motd") && status.get("motd").isJsonObject()) {
                JsonObject motdObject = status.getAsJsonObject("motd");
                if (motdObject.has("clean") && motdObject.get("clean").isJsonArray()) {
                    JsonArray lines = motdObject.getAsJsonArray("clean");
                    if (!lines.isEmpty()) {
                        motd = lines.get(0).getAsString().replace('\n', ' ');
                    }
                }
            }
            drawText(g, trim(motd, 82), 32, 177, cjkPlain(13f), new Color(190, 201, 225), false);

            // 玩家列表摘要（随机取最多 5 个，多个用 · 分隔）
            String playerSummary = "暂无玩家列表";
            if (players.has("list") && players.get("list").isJsonArray()) {
                JsonArray list = players.getAsJsonArray("list");
                if (!list.isEmpty()) {
                    java.util.List<String> nameList = new java.util.ArrayList<>();
                    for (int i = 0; i < list.size(); i++) {
                        String nm;
                        try {
                            JsonElement el = list.get(i);
                            if (el.isJsonObject()) {
                                JsonObject p = el.getAsJsonObject();
                                nm = p.has("name") ? p.get("name").getAsString() : "未知";
                            } else if (el.isJsonPrimitive()) {
                                nm = el.getAsString();
                            } else {
                                continue;
                            }
                        } catch (Exception ex) {
                            continue;
                        }
                        if (nm != null && !nm.isBlank()) nameList.add(nm);
                    }
                    if (!nameList.isEmpty()) {
                        java.util.Collections.shuffle(nameList); // 随机打乱
                        StringBuilder names = new StringBuilder();
                        int count = Math.min(nameList.size(), 5);
                        for (int i = 0; i < count; i++) {
                            if (i > 0) names.append(" · ");
                            names.append(nameList.get(i));
                        }
                        playerSummary = trim(names.toString(), 58);
                    }
                }
            }
            drawText(g, playerSummary, 32, 201, cjkPlain(12f), new Color(125, 143, 178), false);

            drawText(g, "XingyueBot · MOTD", 523, 201, new Font("Segoe UI", Font.PLAIN, 11), new Color(105, 125, 160), false);
        } finally {
            g.dispose();
        }

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write((RenderedImage) image, "png", out);
        return out.toByteArray();
    }

    private static void drawInfoCard(Graphics2D g, int x, int y, int width, int height, String label, String value, Color accent) {
        g.setColor(new Color(255, 255, 255, 16));
        g.fillRoundRect(x, y, width, height, 12, 12);
        g.setColor(accent);
        g.fillRoundRect(x, y, 4, height, 4, 4);
        drawText(g, label, x + 14, y + 20, cjkPlain(11f), new Color(135, 153, 190), false);
        drawText(g, value, x + 14, y + 40, new Font("Segoe UI", Font.BOLD, 14), Color.WHITE, false);
    }

    /** 支持中英混排的文本绘制：每个字符按“主字体 → 兜底字体链”选取能显示的字体，避免缺字渲染成方格。 */
    private static void drawText(Graphics2D g, String text, int x, int baseline, Font font, Color color, boolean centered) {
        if (text == null || text.isEmpty()) return;
        g.setColor(color);
        g.setFont(font);
        if (centered) {
            x -= g.getFontMetrics().stringWidth(text) / 2;
        }
        int cursor = x;
        int i = 0;
        while (i < text.length()) {
            int cp = text.codePointAt(i);
            Font f = pickFont(font, cp);
            int j = text.offsetByCodePoints(i, 1);
            while (j < text.length() && pickFont(font, text.codePointAt(j)) == f) {
                j = text.offsetByCodePoints(j, 1);
            }
            String seg = text.substring(i, j);
            g.setFont(f);
            int segWidth = g.getFontMetrics().stringWidth(seg);
            g.drawString(seg, cursor, baseline);
            cursor += segWidth;
            i = j;
        }
    }

    /** 为单个码点选取字体：主字体能显示则用它，否则依次尝试兜底字体链，最后退回主字体。 */
    private static Font pickFont(Font primary, int cp) {
        if (primary.canDisplay(cp)) return primary;
        for (Font fb : fallbackChain()) {
            if (fb != null && fb.canDisplay(cp)) return fb;
        }
        return primary;
    }

    private static Font fallbackFont(Font primary) {
        if (FALLBACK_FONT != null) {
            return FALLBACK_FONT.deriveFont(primary.getStyle(), primary.getSize());
        }
        return new Font("SansSerif", primary.getStyle(), primary.getSize());
    }

    /** 解码 status 中的服务器 favicon（data:image/png;base64,...）。 */
    private static BufferedImage decodeIcon(JsonObject status) {
        try {
            if (!status.has("icon")) return null;
            String value = status.get("icon").getAsString();
            int comma = value.indexOf(',');
            if (comma < 0) return null;
            byte[] bytes = Base64.getDecoder().decode(value.substring(comma + 1));
            return ImageIO.read(new ByteArrayInputStream(bytes));
        } catch (Exception ignored) {
            return null;
        }
    }

    private static String trim(String value, int max) {
        if (value == null) return "";
        value = value.replaceAll("\\s+", " ").trim();
        if (value.length() <= max) return value;
        return value.substring(0, Math.max(0, max - 1)) + "…";
    }

    static {
        Font loaded = null;
        try (InputStream in = MotdCardRenderer.class.getResourceAsStream(FONT_RESOURCE)) {
            if (in != null) {
                loaded = Font.createFont(Font.TRUETYPE_FONT, in);
            }
        } catch (Exception e) {
            loaded = null;
        }
        CJK_FONT = loaded;

        Font fallback = null;
        try (InputStream in = MotdCardRenderer.class.getResourceAsStream(FALLBACK_FONT_RESOURCE)) {
            if (in != null) {
                fallback = Font.createFont(Font.TRUETYPE_FONT, in);
            }
        } catch (Exception e) {
            fallback = null;
        }
        FALLBACK_FONT = fallback;

        Font symbol = null;
        try (InputStream in = MotdCardRenderer.class.getResourceAsStream(SYMBOL_FONT_RESOURCE)) {
            if (in != null) {
                symbol = Font.createFont(Font.TRUETYPE_FONT, in);
            }
        } catch (Exception e) {
            symbol = null;
        }
        SYMBOL_FONT = symbol;

        Font latin = null;
        try (InputStream in = MotdCardRenderer.class.getResourceAsStream(LATIN_FONT_RESOURCE)) {
            if (in != null) {
                latin = Font.createFont(Font.TRUETYPE_FONT, in);
            }
        } catch (Exception e) {
            latin = null;
        }
        LATIN_FONT = latin;

        // 系统符号兜底字体：尝试常见系统符号字体
        Font sysSymbol = null;
        String[] symbolCandidates = {"Segoe UI Symbol", "Segoe UI", "DejaVu Sans", "Noto Sans Symbols", "Arial Unicode MS"};
        for (String name : symbolCandidates) {
            try {
                Font f = new Font(name, Font.PLAIN, 13);
                if (f.canDisplay('\u273F') || f.canDisplay('\u25D5')) { sysSymbol = f; break; }
            } catch (Exception ignored) {}
        }
        if (sysSymbol == null) sysSymbol = new Font(Font.SANS_SERIF, Font.PLAIN, 13);
        SYSTEM_SYMBOL_FONT = sysSymbol;
    }
}
