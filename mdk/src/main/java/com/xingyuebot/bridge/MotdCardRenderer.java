package com.xingyuebot.bridge;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.xingyuebot.Config;

import javax.imageio.ImageIO;
import java.awt.AlphaComposite;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.GradientPaint;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.Base64;

/** 生成与参考图相同尺寸和暗色科技风格的 Minecraft 服务器状态卡片。 */
public final class MotdCardRenderer {
    public static final int WIDTH = 674;
    public static final int HEIGHT = 226;

    /** 打包内置的中文字体资源路径（ChillZhuoKai.ttf）。 */
    private static final String FONT_RESOURCE = "/assets/xingyuebot/font/ChillZhuoKai.ttf";
    /** 用于绘制中文/标题的内置字体，加载失败时回退到系统逻辑字体。 */
    private static final Font CJK_FONT;

    static {
        Font loaded = null;
        try (InputStream in = MotdCardRenderer.class.getResourceAsStream(FONT_RESOURCE)) {
            if (in != null) {
                loaded = Font.createFont(Font.TRUETYPE_FONT, in);
            }
        } catch (Exception e) {
            loaded = null;
        }
        CJK_FONT = loaded != null ? loaded : new Font(Font.SANS_SERIF, Font.PLAIN, 13);
    }

    private static Font cjkPlain(float size) {
        return CJK_FONT.deriveFont(Font.PLAIN, size);
    }
    private static Font cjkBold(float size) {
        return CJK_FONT.deriveFont(Font.BOLD, size);
    }

    private MotdCardRenderer() {}

    public static byte[] render(JsonObject status, String address) throws Exception {
        BufferedImage image = new BufferedImage(WIDTH, HEIGHT, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = image.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            g.setPaint(new GradientPaint(0, 0, new Color(0x1c1d39), WIDTH, HEIGHT, new Color(0x0f1d2a)));
            g.fillRect(0, 0, WIDTH, HEIGHT);

            // 背景网格和柔和光晕，保持参考图的深色科技感。
            g.setColor(new Color(100, 130, 255, 18));
            g.setStroke(new BasicStroke(1f));
            for (int x = 0; x < WIDTH; x += 28) g.drawLine(x, 0, x, HEIGHT);
            for (int y = 0; y < HEIGHT; y += 28) g.drawLine(0, y, WIDTH, y);
            g.setColor(new Color(80, 120, 255, 28));
            g.fillOval(WIDTH - 170, -100, 260, 260);

            g.setColor(new Color(255, 255, 255, 20));
            g.fillRoundRect(14, 14, WIDTH - 28, HEIGHT - 28, 18, 18);
            g.setColor(new Color(8, 12, 28, 120));
            g.fillRoundRect(16, 16, WIDTH - 32, HEIGHT - 32, 16, 16);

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

            String title = Config.motdCardTitle == null || Config.motdCardTitle.isBlank()
                    ? "星玥未眠查服系统" : Config.motdCardTitle;
            drawText(g, trim(title, 28), 130, 48, cjkBold(22), Color.WHITE, false);
            drawText(g, trim(address, 42), 131, 72, cjkPlain(12), new Color(176, 190, 220), false);

            g.setColor(new Color(55, 205, 145, 38));
            g.fillRoundRect(WIDTH - 145, 31, 105, 30, 15, 15);
            g.setColor(new Color(82, 224, 165));
            g.fillOval(WIDTH - 128, 42, 8, 8);
            drawText(g, "在线", WIDTH - 112, 52, cjkBold(13), new Color(140, 245, 195), false);

            JsonObject players = status.has("players") && status.get("players").isJsonObject()
                    ? status.getAsJsonObject("players") : new JsonObject();
            int online = players.has("online") ? players.get("online").getAsInt() : 0;
            int max = players.has("max") ? players.get("max").getAsInt() : 0;
            String version = status.has("version") ? status.get("version").getAsString() : "未知版本";
            drawInfoCard(g, 130, 88, 153, 52, "在线玩家", online + " / " + max, new Color(102, 126, 234));
            drawInfoCard(g, 293, 88, 153, 52, "服务器版本", trim(version, 18), new Color(75, 181, 235));
            drawInfoCard(g, 456, 88, 174, 52, "查询地址", trim(address, 25), new Color(167, 112, 234));

            String motd = "欢迎来到 Minecraft 服务器";
            if (status.has("motd") && status.get("motd").isJsonObject()) {
                JsonObject motdObject = status.getAsJsonObject("motd");
                if (motdObject.has("clean") && motdObject.get("clean").isJsonArray()) {
                    JsonArray lines = motdObject.getAsJsonArray("clean");
                    if (!lines.isEmpty()) motd = lines.get(0).getAsString().replace('\n', ' ');
                }
            }
            drawText(g, trim(motd, 82), 32, 177, cjkPlain(13), new Color(190, 201, 225), false);

            String playerSummary = "暂无玩家列表";
            if (players.has("list") && players.get("list").isJsonArray()) {
                JsonArray list = players.getAsJsonArray("list");
                if (list.size() > 0) {
                    // 兼容元素为字符串（玩家名）或对象（含 name 字段）
                    java.util.List<String> names = new java.util.ArrayList<>();
                    for (int i = 0; i < list.size(); i++) {
                        var el = list.get(i);
                        String nm = "未知";
                        if (el.isJsonPrimitive()) {
                            nm = el.getAsString();
                        } else if (el.isJsonObject()) {
                            JsonObject o = el.getAsJsonObject();
                            nm = o.has("name") ? o.get("name").getAsString() : "未知";
                        }
                        if (!"未知".equals(nm)) names.add(nm);
                    }
                    if (!names.isEmpty()) {
                        // 随机打乱后取最多 5 个
                        java.util.Collections.shuffle(names);
                        StringBuilder sb = new StringBuilder();
                        for (int i = 0; i < Math.min(names.size(), 5); i++) {
                            if (i > 0) sb.append(" · ");
                            sb.append(names.get(i));
                        }
                        playerSummary = trim(sb.toString(), 58);
                    }
                }
            }
            drawText(g, playerSummary, 32, 201, cjkPlain(12), new Color(125, 143, 178), false);
            drawText(g, "XingyueBot · MOTD", WIDTH - 151, 201, new Font("Segoe UI", Font.PLAIN, 11), new Color(105, 125, 160), false);
        } finally {
            g.dispose();
        }

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(image, "png", out);
        return out.toByteArray();
    }

    private static void drawInfoCard(Graphics2D g, int x, int y, int width, int height, String label, String value, Color accent) {
        g.setColor(new Color(255, 255, 255, 16));
        g.fillRoundRect(x, y, width, height, 12, 12);
        g.setColor(accent);
        g.fillRoundRect(x, y, 4, height, 4, 4);
        drawText(g, label, x + 14, y + 20, cjkPlain(11), new Color(135, 153, 190), false);
        drawText(g, value, x + 14, y + 40, new Font("Segoe UI", Font.BOLD, 14), Color.WHITE, false);
    }

    /**
     * 绘制文本。逐字符选择字体：主字体能显示的用主字体，否则用 SANS_SERIF 逻辑字体回退，
     * 避免字符缺失时渲染成方块（drawString 不会自动跨字体回退）。
     */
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
            boolean displayable = font.canDisplay(cp);
            Font f = displayable ? font : fallbackFont(font);
            // 收集连续可用同一字体的字符组成片段
            int j = text.offsetByCodePoints(i, 1);
            while (j < text.length()) {
                int next = text.codePointAt(j);
                if (f.canDisplay(next) != displayable) break;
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

    /** 返回与主字体同风格、同字号的跨字体逻辑回退字体。 */
    private static Font fallbackFont(Font primary) {
        return new Font(Font.SANS_SERIF, primary.getStyle(), primary.getSize());
    }

    private static BufferedImage decodeIcon(JsonObject status) {
        try {
            if (!status.has("icon")) return null;
            String value = status.get("icon").getAsString();
            int comma = value.indexOf(',');
            if (comma < 0) return null;
            byte[] bytes = Base64.getDecoder().decode(value.substring(comma + 1));
            return ImageIO.read(new java.io.ByteArrayInputStream(bytes));
        } catch (Exception ignored) {
            return null;
        }
    }

    private static String trim(String value, int max) {
        if (value == null) return "";
        value = value.replaceAll("\\s+", " ").trim();
        return value.length() <= max ? value : value.substring(0, Math.max(0, max - 1)) + "…";
    }
}
