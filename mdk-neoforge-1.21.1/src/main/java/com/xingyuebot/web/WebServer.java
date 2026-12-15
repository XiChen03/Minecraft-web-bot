package com.xingyuebot.web;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.xingyuebot.AiProvidersStore;
import com.xingyuebot.Config;
import com.xingyuebot.XingyueBot;
import com.xingyuebot.bot.QQBotClient;
import com.xingyuebot.bot.WebhookHandler;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import javax.imageio.ImageIO;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.UUID;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.stream.Stream;
import java.util.zip.GZIPOutputStream;
import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.MemoryCacheImageOutputStream;

import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

public class WebServer {
    private HttpServer server;
    private boolean running = false;
    private final AuthManager auth = XingyueBot.authManager;

    /** 最新生成的 MOTD 卡片 PNG（供 /motd-card.png 公网访问，作为官方上传的 url 源）。 */
    private static volatile byte[] motdCardBytes = new byte[0];

    /** 文件库已解锁的加密文件夹：username → Set<相对路径>（内存，重启失效） */
    private static final ConcurrentHashMap<String, java.util.Set<String>> unlockedFolders = new ConcurrentHashMap<>();

    // === Verification codes (in-memory) ===
    private static final Map<String, CodeInfo> verifyCodes = new ConcurrentHashMap<>();
    private static final SecureRandom CODE_RANDOM = new SecureRandom();
    private static final long CODE_EXPIRE_MS = 300_000; // 5 minutes

    // === Online user tracking ===
    private static final ConcurrentHashMap<String, Long> onlineUsers = new ConcurrentHashMap<>();
    private static final com.google.gson.Gson GSON = new com.google.gson.Gson();

    // === Landing page storage ===
    private static final Path DATA_DIR = Path.of("config", "xingyuebot");
    // === Video storage ===
    private static final Path VIDEO_DIR = Path.of("video");
    private static final Path VIDEO_DATA_FILE = VIDEO_DIR.resolve("videos.json");
    private static final List<JsonObject> videoList = new ArrayList<>();
    static { loadVideoData(); }
    private static final Path LANDING_FILE = DATA_DIR.resolve("landing.json");
    private static final Path BG_DIR = DATA_DIR.resolve("bg");
    private static JsonObject landingCache = null;

    private static class CodeInfo {
        final String email;
        final String code;
        final long expireAt;
        CodeInfo(String email, String code, long expireAt) {
            this.email = email;
            this.code = code;
            this.expireAt = expireAt;
        }
        boolean isExpired() { return System.currentTimeMillis() > expireAt; }
    }

    public void start() throws IOException {
        int port = Config.webPort;
        if (Config.sslEnabled && Config.sslCertPem != null && !Config.sslCertPem.isEmpty()
                && Config.sslKeyPem != null && !Config.sslKeyPem.isEmpty()) {
            try {
                javax.net.ssl.SSLContext ctx = loadSslContext(Config.sslCertPem, Config.sslKeyPem);
                // 使用 HttpsServer（继承自 HttpServer）
                server = com.sun.net.httpserver.HttpsServer.create(new InetSocketAddress(port), 0);
                ((com.sun.net.httpserver.HttpsServer) server).setHttpsConfigurator(new com.sun.net.httpserver.HttpsConfigurator(ctx));
                XingyueBot.LOGGER.info("Web panel started with SSL at https://{}:{}", getLocalIP(), port);
            } catch (Exception e) {
                XingyueBot.LOGGER.error("SSL startup failed, falling back to HTTP: {}", e.getMessage());
                server = HttpServer.create(new InetSocketAddress(port), 0);
                XingyueBot.LOGGER.info("Web panel started at http://{}:{} (SSL failed: {})", getLocalIP(), port, e.getMessage());
            }
        } else {
            server = HttpServer.create(new InetSocketAddress(port), 0);
            XingyueBot.LOGGER.info("Web panel started at http://{}:{}", getLocalIP(), port);
            XingyueBot.LOGGER.info("Web panel also at http://localhost:{}", port);
        }
        server.createContext("/api", this::handleApi);
        // 回调入口按配置的 qbotCallbackPath 动态注册，支持自定义路径（如 /qq/callback）
        String qbotCallbackContext = Config.qbotCallbackPath == null || Config.qbotCallbackPath.isEmpty()
                ? "/qbot/callback" : Config.qbotCallbackPath;
        if (!qbotCallbackContext.startsWith("/")) qbotCallbackContext = "/" + qbotCallbackContext;
        server.createContext(qbotCallbackContext, this::handleQbotCallback);
        server.createContext("/motd-card.png", this::handleMotdCard);
        server.createContext("/blog-image", this::handleBlogImage);
        server.createContext("/profile-avatar", this::handleProfileAvatar);
        server.createContext("/blog", this::handleBlogPage);
        server.createContext("/launcher", this::handleLauncherPage);
        server.createContext("/launcher-settings", this::handleLauncherSettingsPage);
        server.createContext("/sitemap.xml", this::handleSitemap);
        server.createContext("/robots.txt", this::handleRobots);
        server.createContext("/admin", this::handleAdminPage);
        server.createContext("/profile", this::handleProfilePage);
        server.createContext("/user", this::handleUserPage);
        server.createContext("/blog-settings", this::handleBlogSettingsPage);
        server.createContext("/follow", this::handleFollowPage);
        server.createContext("/messages", this::handleMessagesPage);
        server.createContext("/discover", this::handleDiscoverPage);
        server.createContext("/image-hosting", this::handleImageHostingPage);
        server.createContext("/image-host-settings", this::handleImageHostSettingsPage);
        server.createContext("/image-host", this::handleImageHostFile);
        server.createContext("/tgstore", this::handleTgStoreFile);
        server.createContext("/admin-panel", this::handleAdminPanelFragment);
        server.createContext("/files", this::handleFilesPage);
        server.createContext("/file-library-settings", this::handleFileLibrarySettingsPage);
        server.createContext("/file-library-shares", this::handleFileLibrarySharesPage);
        server.createContext("/mcskin", this::handleMcskinPage);
        server.createContext("/mcskin-settings", this::handleMcskinSettingsPage);
        server.createContext("/s/", this::handleSharePageCtx);
        server.createContext("/f/", this::handleFolderSharePageCtx);
        server.createContext("/fav/", this::handleFavSharePageCtx);
        server.createContext("/", this::handleStatic);
        server.setExecutor(Executors.newCachedThreadPool());
        server.start();
        running = true;
        XingyueBot.LOGGER.info("Web panel started at http://{}:{}", getLocalIP(), port);
        XingyueBot.LOGGER.info("Web panel also at http://localhost:{}", port);
    }

    /**
     * 加载 SSL 上下文，从 PEM 内容字符串解析（证书+私钥）
     * @param certPem PEM 证书链内容
     * @param keyPem  PEM 私钥内容
     */
    private javax.net.ssl.SSLContext loadSslContext(String certPem, String keyPem) throws Exception {
        // 解析证书链（可能包含多张证书）
        java.security.cert.CertificateFactory cf = java.security.cert.CertificateFactory.getInstance("X.509");
        java.util.List<java.security.cert.X509Certificate> chain = new java.util.ArrayList<>();
        java.util.regex.Matcher m = java.util.regex.Pattern.compile(
                "-----BEGIN CERTIFICATE-----([\\s\\S]*?)-----END CERTIFICATE-----").matcher(certPem);
        while (m.find()) {
            byte[] der = Base64.getMimeDecoder().decode(m.group(1).trim());
            chain.add((java.security.cert.X509Certificate) cf.generateCertificate(new java.io.ByteArrayInputStream(der)));
        }
        if (chain.isEmpty()) throw new Exception("证书内容中没有找到 PEM 证书块");
        // 解析私钥（支持 PKCS#8 和传统 RSA 格式）
        java.security.PrivateKey privateKey = parsePrivateKey(keyPem);
        java.security.KeyStore ks = java.security.KeyStore.getInstance("PKCS12");
        ks.load(null, null);
        char[] password = "".toCharArray();
        ks.setKeyEntry("key", privateKey, password, chain.toArray(new java.security.cert.Certificate[0]));
        javax.net.ssl.KeyManagerFactory kmf = javax.net.ssl.KeyManagerFactory.getInstance("SunX509");
        kmf.init(ks, password);
        javax.net.ssl.SSLContext ctx = javax.net.ssl.SSLContext.getInstance("TLS");
        ctx.init(kmf.getKeyManagers(), null, null);
        return ctx;
    }

    /** 解析 PEM 私钥（支持 PKCS#8、RSA PRIVATE KEY、EC PRIVATE KEY） */
    private java.security.PrivateKey parsePrivateKey(String keyPem) throws Exception {
        // 1. 优先检测 RSA PRIVATE KEY 格式（必须在通用 PRIVATE KEY 之前）
        java.util.regex.Matcher mRsa = java.util.regex.Pattern.compile(
                "-----BEGIN RSA PRIVATE KEY-----([\\s\\S]*?)-----END RSA PRIVATE KEY-----").matcher(keyPem);
        if (mRsa.find()) {
            byte[] der = Base64.getMimeDecoder().decode(mRsa.group(1).trim());
            java.security.spec.RSAPrivateCrtKeySpec spec = parseRsaPkcs1(der);
            java.security.KeyFactory kf = java.security.KeyFactory.getInstance("RSA");
            java.security.PrivateKey pkcs8Key = kf.generatePrivate(spec);
            return kf.generatePrivate(new java.security.spec.PKCS8EncodedKeySpec(pkcs8Key.getEncoded()));
        }
        // 2. EC PRIVATE KEY
        java.util.regex.Matcher mEc = java.util.regex.Pattern.compile(
                "-----BEGIN EC PRIVATE KEY-----([\\s\\S]*?)-----END EC PRIVATE KEY-----").matcher(keyPem);
        if (mEc.find()) {
            byte[] der = Base64.getMimeDecoder().decode(mEc.group(1).trim());
            java.security.spec.PKCS8EncodedKeySpec pkcs8 = new java.security.spec.PKCS8EncodedKeySpec(der);
            return java.security.KeyFactory.getInstance("EC").generatePrivate(pkcs8);
        }
        // 3. PKCS#8 格式（BEGIN PRIVATE KEY）
        java.util.regex.Matcher m8 = java.util.regex.Pattern.compile(
                "-----BEGIN PRIVATE KEY-----([\\s\\S]*?)-----END PRIVATE KEY-----").matcher(keyPem);
        if (m8.find()) {
            byte[] der = Base64.getMimeDecoder().decode(m8.group(1).trim());
            try {
                return java.security.KeyFactory.getInstance("RSA").generatePrivate(
                        new java.security.spec.PKCS8EncodedKeySpec(der));
            } catch (Exception e) {
                try {
                    return java.security.KeyFactory.getInstance("EC").generatePrivate(
                            new java.security.spec.PKCS8EncodedKeySpec(der));
                } catch (Exception e2) {
                    throw new Exception("PKCS#8 私钥解析失败: " + e.getMessage());
                }
            }
        }
        throw new Exception("私钥文件格式不支持（需要 RSA PRIVATE KEY / PRIVATE KEY / EC PRIVATE KEY）");
    }

    /** 把传统 RSA 私钥（PKCS#1）转换为 PKCS#8 格式 */
    private java.security.spec.PKCS8EncodedKeySpec convertRsaToPkcs8(byte[] pkcs1) throws Exception {
        java.security.spec.RSAPrivateCrtKeySpec spec = parseRsaPkcs1(pkcs1);
        java.security.KeyFactory kf = java.security.KeyFactory.getInstance("RSA");
        java.security.PrivateKey key = kf.generatePrivate(spec);
        byte[] encoded = key.getEncoded();
        return new java.security.spec.PKCS8EncodedKeySpec(encoded);
    }

    /** 解析 PKCS#1 RSA 私钥结构（RSAPrivateKey ASN.1） */
    private java.security.spec.RSAPrivateCrtKeySpec parseRsaPkcs1(byte[] pkcs1) throws Exception {
        DerReader r = new DerReader(pkcs1);
        r.readSequence(); // outer SEQUENCE
        r.readInteger();  // version
        java.math.BigInteger n = r.readInteger();
        java.math.BigInteger e = r.readInteger();
        java.math.BigInteger d = r.readInteger();
        java.math.BigInteger p = r.readInteger();
        java.math.BigInteger q = r.readInteger();
        java.math.BigInteger dp = r.readInteger();
        java.math.BigInteger dq = r.readInteger();
        java.math.BigInteger coeff = r.readInteger();
        return new java.security.spec.RSAPrivateCrtKeySpec(n, e, d, p, q, dp, dq, coeff);
    }

    /** 简化版 DER 读取器（仅支持 SEQUENCE 和 INTEGER） */
    private static class DerReader {
        private final byte[] data;
        private int pos = 0;
        DerReader(byte[] data) { this.data = data; }
        private int readTag() throws Exception {
            if (pos >= data.length) throw new Exception("DER 数据截断");
            return data[pos++] & 0xFF;
        }
        private int readLength() throws Exception {
            int len = readTag();
            if ((len & 0x80) != 0) {
                int count = len & 0x7F;
                if (count > 4) throw new Exception("DER 长度过长");
                len = 0;
                for (int i = 0; i < count; i++) len = (len << 8) | (data[pos++] & 0xFF);
            }
            return len;
        }
        void readSequence() throws Exception {
            int tag = readTag();
            if (tag != 0x30) throw new Exception("期望 SEQUENCE(0x30)，实际 " + Integer.toHexString(tag));
            readLength();
        }
        java.math.BigInteger readInteger() throws Exception {
            int tag = readTag();
            if (tag != 0x02) throw new Exception("期望 INTEGER(0x02)，实际 " + Integer.toHexString(tag));
            int len = readLength();
            if (pos + len > data.length) throw new Exception("DER 数据越界");
            byte[] val = new byte[len];
            System.arraycopy(data, pos, val, 0, len);
            pos += len;
            return new java.math.BigInteger(1, val);
        }
    }

    public void stop() {
        if (server != null) {
            server.stop(0);
            running = false;
        }
    }

    public boolean isRunning() {
        return running;
    }

    private String getLocalIP() {
        try {
            return InetAddress.getLocalHost().getHostAddress();
        } catch (Exception e) {
            return "127.0.0.1";
        }
    }

    /** 让最新 MOTD 卡片 PNG 可在公网访问（官方上传用 url 拉取）。 */
    public static void setMotdCard(byte[] png) {
        if (png != null) motdCardBytes = png;
    }

    /** 返回公网可访问的 MOTD 卡片 URL（供 QQ 官方 files 接口的 url 字段）。 */
    public static String getMotdCardPublicUrl() {
        String domain = Config.publicDomain;
        if (domain != null && !domain.isEmpty()) {
            return (domain.startsWith("http://") || domain.startsWith("https://") ? domain : "https://" + domain) + "/motd-card.png";
        }
        return "https://localhost/motd-card.png";
    }

    /** 动态返回最新 MOTD 卡片 PNG。 */
    private void handleMotdCard(HttpExchange exchange) throws IOException {
        byte[] data = motdCardBytes;
        if (data.length == 0) {
            exchange.sendResponseHeaders(404, -1);
            exchange.close();
            return;
        }
        exchange.getResponseHeaders().add("Content-Type", "image/png");
        exchange.getResponseHeaders().add("Cache-Control", "no-store");
        exchange.sendResponseHeaders(200, data.length);
        try (OutputStream os = exchange.getResponseBody()) { os.write(data); }
    }

    private void handleQbotCallback(HttpExchange exchange) throws IOException {
        long startTime = System.currentTimeMillis();
        exchange.getResponseHeaders().add("Access-Control-Allow-Origin", "*");
        String method = exchange.getRequestMethod();
        // 仅接受配置的回调路径，避免 /qbot 前缀全局暴露。
        String path = exchange.getRequestURI().getPath();
        String expect = Config.qbotCallbackPath == null || Config.qbotCallbackPath.isEmpty()
                ? "/qbot/callback" : Config.qbotCallbackPath;
        if (!expect.equals(path)) {
            byte[] notFound = "not found".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(404, notFound.length);
            try (OutputStream os = exchange.getResponseBody()) { os.write(notFound); }
            return;
        }
        try {
            Map<String, String> headers = new java.util.HashMap<>();
            for (String name : exchange.getRequestHeaders().keySet()) {
                String value = exchange.getRequestHeaders().getFirst(name);
                if (value != null) headers.put(name, value);
            }
            String rawBody = readBody(exchange);
            WebhookHandler.Result result;
            try {
                result = WebhookHandler.handle(method, headers, rawBody);
            } catch (Exception e) {
                XingyueBot.LOGGER.warn("QBot callback error: {}", e.getMessage());
                result = new WebhookHandler.Result(500, "internal error");
            }
            exchange.getResponseHeaders().add("Content-Type", "application/json; charset=utf-8");
            byte[] bytes = result.body == null ? new byte[0] : result.body.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(result.statusCode, bytes.length);
            if (bytes.length > 0) {
                try (OutputStream os = exchange.getResponseBody()) {
                    os.write(bytes);
                }
            }
            // 只在 debug 时打印，避免把消息内容与回调细节长期写进日志
            if (XingyueBot.LOGGER.isDebugEnabled()) {
                XingyueBot.LOGGER.debug("QBot callback response: status={} body={} elapsedMs={}", result.statusCode, result.body == null ? "<empty>" : result.body, System.currentTimeMillis() - startTime);
            }
        } catch (IOException ioe) {
            if (!exchange.getResponseHeaders().containsKey("Content-Type")) {
                try {
                    byte[] bytes = "bad request".getBytes(StandardCharsets.UTF_8);
                    exchange.sendResponseHeaders(400, bytes.length);
                    try (OutputStream os = exchange.getResponseBody()) {
                        os.write(bytes);
                    }
                } catch (IOException ignored) {}
            }
        }
    }


    // ===== 按 IP 限流（服务在 Cloudflare 之后，需读 CF-Connecting-IP） =====
    private static final ConcurrentHashMap<String, RateBucket> rateBuckets = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, String> fileHashCache = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, long[]> loginFailStats = new ConcurrentHashMap<>();
    private static final int LOGIN_FAIL_LIMIT = 5;
    private static final long LOGIN_FAIL_WINDOW_MS = 10 * 60_000L;

    private static final class RateBucket {
        double tokens;
        long last;
        RateBucket(double tokens, long last) { this.tokens = tokens; this.last = last; }
    }

    /**
     * 真实客户端 IP。
     * 转发头只能由我们自己信任的反代填写，否则任何人手写一个 X-Forwarded-For 就能
     * 绕过限流（每个假 IP 都是一只新令牌桶）。规则：
     *   - 直连对端不是本机/内网（或未开启反代信任）时，只用 TCP 对端地址；
     *   - 直连对端可信时，才读取 CF-Connecting-IP / X-Forwarded-For / X-Real-IP。
     */
    private static String clientIp(HttpExchange exchange) {
        String remote = null;
        try {
            java.net.InetSocketAddress addr = exchange.getRemoteAddress();
            if (addr != null && addr.getAddress() != null) remote = addr.getAddress().getHostAddress();
        } catch (Exception ignored) {}

        if (Config.trustProxy && isTrustedProxy(remote)) {
            String ip = exchange.getRequestHeaders().getFirst("CF-Connecting-IP");
            if (ip == null || ip.isBlank()) ip = exchange.getRequestHeaders().getFirst("X-Forwarded-For");
            if (ip == null || ip.isBlank()) ip = exchange.getRequestHeaders().getFirst("X-Real-IP");
            if (ip != null && !ip.isBlank()) {
                int comma = ip.indexOf(',');
                if (comma > 0) ip = ip.substring(0, comma);
                ip = ip.trim();
                if (!ip.isEmpty()) return ip;
            }
        }
        return remote != null ? remote : "unknown";
    }

    /** 只有本机与内网地址才允许作为反代（Cloudflare Tunnel / Nginx 通常就在同机或内网）。 */
    private static boolean isTrustedProxy(String ip) {
        if (ip == null) return false;
        if ("127.0.0.1".equals(ip) || "::1".equals(ip) || "0:0:0:0:0:0:0:1".equals(ip)) return true;
        if (ip.startsWith("10.") || ip.startsWith("192.168.")) return true;
        if (ip.startsWith("172.")) {
            try {
                int second = Integer.parseInt(ip.split("\\.")[1]);
                if (second >= 16 && second <= 31) return true;
            } catch (Exception ignored) {}
        }
        return false;
    }

    /** 按接口返回 {容量, 窗口毫秒}；额度偏宽松，避免误伤正常浏览。 */
    private static long[] rateRule(String path) {
        if ("/login".equals(path)) return new long[]{Math.max(1, Config.rateLimitLogin), 60_000L};
        if ("/send-code".equals(path)) return new long[]{Math.max(1, Config.rateLimitSendCode), 300_000L};
        if ("/register".equals(path) || "/reset-password".equals(path)) return new long[]{Math.max(1, Config.rateLimitRegister), 3_600_000L};
        if (path.contains("/upload")) return new long[]{Math.max(1, Config.rateLimitUpload), 60_000L};
        return new long[]{Math.max(1, Config.rateLimitApi), 60_000L};
    }

    /** 令牌桶限流；返回 true 表示已拦截并写出 429。 */
    private boolean rejectIfRateLimited(HttpExchange exchange, String path) {
        if (!Config.rateLimitEnabled) return false;
        long[] rule = rateRule(path);
        return rejectKeyIfRateLimited(exchange, path + "|" + clientIp(exchange), rule[0], rule[1]);
    }

    /**
     * 通用令牌桶。/f/ 、/s/ 分享页不走 /api，所以必须单独调用这里限流，
     * 否则分享密码可以无限次试（旧实现就是无限制）。
     */
    private boolean rejectKeyIfRateLimited(HttpExchange exchange, String key, double capacity, long windowMs) {
        if (!Config.rateLimitEnabled) return false;
        final double cap = Math.max(1, capacity);
        double refillPerMs = cap / (double) windowMs;
        long now = System.currentTimeMillis();
        RateBucket bucket = rateBuckets.computeIfAbsent(key, k -> new RateBucket(cap, now));
        boolean limited = false;
        long retryAfter = 1;
        synchronized (bucket) {
            long elapsed = now - bucket.last;
            if (elapsed > 0) {
                bucket.tokens = Math.min(cap, bucket.tokens + elapsed * refillPerMs);
                bucket.last = now;
            }
            if (bucket.tokens >= 1.0) {
                bucket.tokens -= 1.0;
            } else {
                limited = true;
                retryAfter = Math.max(1L, (long) Math.ceil((1.0 - bucket.tokens) / refillPerMs / 1000.0));
            }
        }
        if (limited) {
            try {
                exchange.getResponseHeaders().set("Retry-After", String.valueOf(retryAfter));
                sendResponse(exchange, 429, "{\"error\":\"请求过于频繁，请 " + retryAfter + " 秒后再试\",\"retryAfter\":" + retryAfter + "}");
                XingyueBot.LOGGER.warn("Rate limited {} {} from {}", exchange.getRequestMethod(), key, clientIp(exchange));
            } catch (Exception ignored) {}
            return true;
        }
        if (rateBuckets.size() > 5000) {
            long cutoff = now - 10 * 60_000L;
            rateBuckets.entrySet().removeIf(e -> e.getValue().last < cutoff);
        }
        return false;
    }

    /**
     * 分享页（/f/、/s/）入口限流：带 password 参数的请求按 IP 单独计一只小桶，
     * 正常用户只会试一两次，暴力破解则被 429 挡住。
     */
    private boolean rejectSharePasswordAttempt(HttpExchange exchange) {
        if (!Config.rateLimitEnabled) return false;
        String query = exchange.getRequestURI().getQuery();
        if (query == null || !query.contains("password=")) return false;
        return rejectKeyIfRateLimited(exchange, "sharepwd|" + clientIp(exchange), 15, 60_000L);
    }

    /** 登录失败统计 key（IP + 账号） */
    private static String loginFailKey(HttpExchange exchange, String username) {
        return clientIp(exchange) + "|" + (username == null ? "" : username.toLowerCase());
    }

    private void handleApi(HttpExchange exchange) throws IOException {
        exchange.getResponseHeaders().add("Content-Type", "application/json; charset=utf-8");
        exchange.getResponseHeaders().add("Access-Control-Allow-Origin", "*");
        exchange.getResponseHeaders().add("Access-Control-Allow-Headers", "Content-Type, X-Auth-Token");
        exchange.getResponseHeaders().add("Access-Control-Allow-Methods", "GET, POST, PUT, DELETE, OPTIONS");

        // CORS preflight
        if ("OPTIONS".equals(exchange.getRequestMethod())) {
            exchange.sendResponseHeaders(204, -1);
            return;
        }

        String path = exchange.getRequestURI().getPath().replace("/api", "");
        // 归一化路径：合并重复斜杠、去掉末尾斜杠（HMCL 会在认证服务器 URL 后补 / 并可能产生 //）
        path = path.replaceAll("/{2,}", "/");
        if (path.length() > 1 && path.endsWith("/")) path = path.substring(0, path.length() - 1);
        String method = exchange.getRequestMethod();

        // 限流：OPTIONS 预检不计入，其余 API 请求先过令牌桶
        if (!"OPTIONS".equals(method) && rejectIfRateLimited(exchange, path)) return;

        // Public paths that don't require authentication
        java.util.Set<String> publicPaths = java.util.Set.of(
            "/login", "/landing", "/check-email", "/send-code",
            "/register", "/reset-password", "/bg-image", "/motd-ping",
            "/config", "/favicon",
            "/blog/posts", "/blog/post", "/blog/search",
            "/blog/categories", "/blog/tags", "/blog/archive",
            "/blog/comments",
            "/blog/manage-categories", "/blog/manage-tags",
            "/blog/user-stats", "/blog/user-images", "/blog/user-posts",
            "/profile",
            "/blog/notifications", "/blog/notifications/read",
            "/blog/following", "/blog/followers",
            "/blog/conversations", "/blog/conversation",
            "/blog/discover",
            "/online", "/launcher/config"
        );
        boolean isPublic = publicPaths.contains(path);
        // Yggdrasil endpoints are always public (auth is done via request body)
        if (path.startsWith("/yggdrasil")) isPublic = true;
        // GET /landing is public, PUT /landing requires auth
        if ("/landing".equals(path) && "PUT".equals(method)) isPublic = false;
        if ("/profile".equals(path) && "POST".equals(method)) isPublic = false;
        if ("/blog/notifications".equals(path) && "POST".equals(method)) isPublic = false;
        if ("/blog/notifications/read".equals(path) && "POST".equals(method)) isPublic = false;

        // 文件库自带鉴权（支持 <a> 下载的 ?t= token），跳过全局 header 门
        boolean fileLibrary = path.startsWith("/file-library");
        if (!isPublic && !fileLibrary) {
            String token = exchange.getRequestHeaders().getFirst("X-Auth-Token");
            if (token == null || !auth.validateToken(token)) {
                sendResponse(exchange, 401, "{\"error\":\"unauthorized\"}");
                return;
            }
            // 任何带有效 token 的请求都更新在线状态
            String uname = auth.getUsernameByToken(token);
            if (uname != null) onlineUsers.put(uname, System.currentTimeMillis());
        }

        // Extract username from token for role checks
        java.util.function.Function<String, String> requireAdmin = (String msg) -> {
            String t = exchange.getRequestHeaders().getFirst("X-Auth-Token");
            String u = t != null ? auth.getUsernameByToken(t) : null;
            if (u == null || !auth.isAdmin(u)) return "{\"error\":\"forbidden\"}";
            return null; // null = allowed
        };
        java.util.function.Function<String, String> requireBlogAdmin = (String msg) -> {
            String t = exchange.getRequestHeaders().getFirst("X-Auth-Token");
            String u = t != null ? auth.getUsernameByToken(t) : null;
            if (u == null || !auth.isBlogAdmin(u)) return "{\"error\":\"forbidden\"}";
            return null;
        };
        java.util.function.Function<String, String> requireVideoAdmin = (String msg) -> {
            String t = exchange.getRequestHeaders().getFirst("X-Auth-Token");
            String u = t != null ? auth.getUsernameByToken(t) : null;
            if (u == null || !auth.isVideoAdmin(u)) return "{\"error\":\"forbidden\"}";
            return null;
        };
        java.util.function.Function<String, String> requireFileAdmin = (String msg) -> {
            String t = exchange.getRequestHeaders().getFirst("X-Auth-Token");
            String u = t != null ? auth.getUsernameByToken(t) : null;
            if (u == null || !auth.isFileAdmin(u)) return "{\"error\":\"forbidden\"}";
            return null;
        };
        java.util.function.Function<String, String> requireSkinAdmin = (String msg) -> {
            String t = exchange.getRequestHeaders().getFirst("X-Auth-Token");
            String u = t != null ? auth.getUsernameByToken(t) : null;
            if (u == null || !auth.isSkinAdmin(u)) return "{\"error\":\"forbidden\"}";
            return null;
        };

        if ("/messages".equals(path)) {
            handleGetMessages(exchange);
            return;
        }

        if ("/bg-image".equals(path)) {
            handleBgImage(exchange);
            return;
        }

        if ("/favicon".equals(path)) {
            handleFavicon(exchange);
            return;
        }

        // 皮肤站 API
        if (path.startsWith("/mcskin")) {
            if ("/mcskin/video/upload".equals(path) && "POST".equals(method)) {
                handleVideoUploadRaw(exchange);
                return;
            }
            String body = readBody(exchange);
            handleMcskinApi(exchange, path, method, body);
            return;
        }
        // Yggdrasil API
        if (path.startsWith("/yggdrasil")) {
            String body = readBody(exchange);
            handleYggdrasilApi(exchange, path, method, body);
            return;
        }
        // 文件库 API
        if (path.startsWith("/file-library")) {
            handleFileLibraryApi(exchange, path, method);
            return;
        }

        try {
            String response = switch (path) {
                case "/login" -> handleLogin(exchange, readBody(exchange));
                case "/status" -> handleStatus(exchange);
                case "/config" -> {
                    if ("GET".equals(method)) yield handleGetConfig(exchange);
                    else if ("POST".equals(method)) { String r = requireAdmin.apply(null); if (r != null) yield r; yield handleSaveConfig(readBody(exchange)); }
                    else yield "{\"error\":\"method not allowed\"}";
                }
                case "/connect" -> {
                    String r = requireAdmin.apply(null); if (r != null) yield r;
                    XingyueBot.restartBot();
                    yield "{\"ok\":true}";
                }
                case "/disconnect" -> {
                    String r = requireAdmin.apply(null); if (r != null) yield r;
                    if (XingyueBot.botClient != null) XingyueBot.botClient.disconnect();
                    yield "{\"ok\":true}";
                }
                case "/groups" -> {
                    if ("GET".equals(method)) yield handleGetGroups();
                    else { String r = requireAdmin.apply(null); if (r != null) yield r;
                    if ("POST".equals(method)) yield handleAddGroup(readBody(exchange));
                    else if ("DELETE".equals(method)) yield handleRemoveGroup(readBody(exchange));
                    else yield "{\"error\":\"method not allowed\"}"; }
                }
                case "/say" -> {
                    String r = requireAdmin.apply(null); if (r != null) yield r;
                    if ("POST".equals(method)) yield handleSay(readBody(exchange));
                    else yield "{\"error\":\"method not allowed\"}";
                }
                case "/web-send" -> {
                    String r = requireAdmin.apply(null); if (r != null) yield r;
                    if ("POST".equals(method)) yield handleWebSend(readBody(exchange));
                    else yield "{\"error\":\"method not allowed\"}";
                }
                case "/admins" -> {
                    if ("GET".equals(method)) yield handleGetAdmins();
                    else { String r = requireAdmin.apply(null); if (r != null) yield r;
                    if ("POST".equals(method)) yield handleAddAdmin(readBody(exchange));
                    else if ("DELETE".equals(method)) yield handleRemoveAdmin(readBody(exchange));
                    else yield "{\"error\":\"method not allowed\"}"; }
                }
                case "/bindings" -> {
                    if ("GET".equals(method)) yield handleGetBindings();
                    else if ("DELETE".equals(method)) yield handleRemoveBinding(readBody(exchange));
                    else yield "{\"error\":\"method not allowed\"}";
                }
                case "/users" -> {
                    if ("GET".equals(method)) { String r = requireAdmin.apply(null); if (r != null) yield r; yield handleGetUsers(); }
                    else { String r = requireAdmin.apply(null); if (r != null) yield r;
                    if ("POST".equals(method)) yield handleAddUser(readBody(exchange));
                    else if ("PUT".equals(method)) yield handleUpdateUser(readBody(exchange));
                    else if ("DELETE".equals(method)) yield handleRemoveUser(readBody(exchange));
                    else yield "{\"error\":\"method not allowed\"}"; }
                }
                case "/backup/list" -> {
                    String r = requireAdmin.apply(null); if (r != null) yield r;
                    yield handleBackupList();
                }
                case "/backup/run" -> {
                    String r = requireAdmin.apply(null); if (r != null) yield r;
                    if (!"POST".equals(method)) yield "{\"error\":\"method not allowed\"}";
                    yield handleBackupRun();
                }
                case "/backup/delete" -> {
                    String r = requireAdmin.apply(null); if (r != null) yield r;
                    if (!"POST".equals(method)) yield "{\"error\":\"method not allowed\"}";
                    yield handleBackupDelete(readBody(exchange));
                }
                case "/ai/chat" -> {
                    if ("POST".equals(method)) yield handleAiChat(readBody(exchange));
                    else yield "{\"error\":\"method not allowed\"}";
                }
                case "/saved-connections" -> {
                    if ("GET".equals(method)) yield handleGetSavedConnections();
                    else if ("POST".equals(method)) yield handleAddSavedConnection(readBody(exchange));
                    else if ("DELETE".equals(method)) yield handleDeleteSavedConnection(readBody(exchange));
                    else yield "{\"error\":\"method not allowed\"}";
                }
                case "/changepass" -> { String r = requireAdmin.apply(null); if (r != null) yield r; yield handleChangePass(readBody(exchange)); }
                case "/changeusername" -> handleChangeUsername(exchange, readBody(exchange));
                case "/launcher/config" -> handleGetLauncherConfig();
                case "/landing" -> {
                    if ("GET".equals(method)) yield handleGetLanding();
                    else if ("PUT".equals(method)) yield handleSaveLandingAuth(exchange);
                    else yield "{\"error\":\"method not allowed\"}";
                }
                case "/check-email" -> handleCheckEmail(readBody(exchange));
                case "/send-code" -> handleSendCode(readBody(exchange));
                case "/register" -> handleRegister(readBody(exchange));
                case "/reset-password" -> handleResetPassword(readBody(exchange));
                case "/changepass-self" -> handleChangePassSelf(exchange);
                case "/motd-ping" -> handleMotdPing(readBody(exchange));
                case "/upload-bg" -> { String r = requireAdmin.apply(null); if (r != null) yield r; yield handleUploadBg(readBody(exchange)); }
                case "/upload-favicon" -> { String r = requireAdmin.apply(null); if (r != null) yield r; yield handleUploadFavicon(readBody(exchange)); }
                // 金币管理操作
                case "/coins/add" -> { String r = requireAdmin.apply(null); if (r != null) yield r; yield handleCoinsAdd(readBody(exchange)); }
                case "/coins/deduct" -> { String r = requireAdmin.apply(null); if (r != null) yield r; yield handleCoinsDeduct(readBody(exchange)); }
                // NapCat 群管理操作（仅在 NapCat 模式下可用）
                case "/napcat/group-list" -> {
                    String r = requireAdmin.apply(null); if (r != null) yield r;
                    if ("napcatqq".equals(Config.botMode) && XingyueBot.napCatClient != null) {
                        yield XingyueBot.napCatClient.getGroupList().toString();
                    }
                    yield "{\"error\":\"self-hosted bot mode not active\"}";
                }
                case "/napcat/group-card" -> {
                    String r = requireAdmin.apply(null); if (r != null) yield r;
                    if ("POST".equals(method)) yield handleNapcatGroupCard(readBody(exchange));
                    else yield "{\"error\":\"method not allowed\"}";
                }
                case "/napcat/group-ban" -> {
                    String r = requireAdmin.apply(null); if (r != null) yield r;
                    if ("POST".equals(method)) yield handleNapcatGroupBan(readBody(exchange));
                    else yield "{\"error\":\"method not allowed\"}";
                }
                case "/napcat/group-kick" -> {
                    String r = requireAdmin.apply(null); if (r != null) yield r;
                    if ("POST".equals(method)) yield handleNapcatGroupKick(readBody(exchange));
                    else yield "{\"error\":\"method not allowed\"}";
                }
                case "/napcat/like" -> {
                    String r = requireAdmin.apply(null); if (r != null) yield r;
                    if ("POST".equals(method)) yield handleNapcatLike(readBody(exchange));
                    else yield "{\"error\":\"method not allowed\"}";
                }
                case "/napcat/group-name" -> {
                    String r = requireAdmin.apply(null); if (r != null) yield r;
                    if ("POST".equals(method)) yield handleNapcatGroupName(readBody(exchange));
                    else yield "{\"error\":\"method not allowed\"}";
                }
                case "/napcat-logs" -> {
                    com.google.gson.JsonArray logs = new com.google.gson.JsonArray();
                    if ("napcatqq".equals(Config.botMode) && XingyueBot.napCatClient != null) {
                        for (String l : com.xingyuebot.bot.NapCatClient.getLogs()) logs.add(l);
                    } else if (XingyueBot.qqBotClient != null) {
                        for (String l : QQBotClient.getLogs()) logs.add(l);
                    }
                    yield "{\"logs\":" + logs.toString() + "}";
                }
                // === Blog API ===
                case "/blog/posts" -> handleBlogPosts(exchange, method);
                case "/blog/post" -> handleBlogPost(exchange, method);
                case "/blog/search" -> handleBlogSearch(exchange, method);
                case "/blog/categories" -> handleBlogCategories(exchange, method);
                case "/blog/tags" -> handleBlogTags(exchange, method);
                case "/blog/archive" -> handleBlogArchive(exchange, method);
                case "/blog/comments" -> handleBlogComments(exchange, method);
                case "/blog/like" -> handleBlogLike(exchange, method);
                case "/blog/image" -> handleBlogImageUpload(exchange, method);
                case "/blog/images" -> handleBlogImageList(exchange, method);
                case "/blog/manage-categories" -> handleManageCategories(exchange, method);
                case "/blog/manage-tags" -> handleManageTags(exchange, method);
                case "/blog/user-stats" -> handleUserStats(exchange, method);
                case "/blog/user-posts" -> handleUserPosts(exchange, method);
                case "/blog/user-images" -> handleUserImages(exchange, method);
                case "/profile" -> handleProfile(exchange, method);
                case "/profile/avatar" -> handleProfileAvatar(exchange, method);
                case "/profile/delete-account" -> handleDeleteAccount(exchange, method);
                case "/blog/notifications" -> handleNotifications(exchange, method);
                case "/blog/notifications/read" -> handleNotificationsRead(exchange, method);
                // 关注系统
                case "/blog/follow" -> handleFollow(exchange, method);
                case "/blog/unfollow" -> handleUnfollow(exchange, method);
                case "/blog/following" -> handleFollowing(exchange, method);
                case "/blog/followers" -> handleFollowers(exchange, method);
                // 私信系统
                case "/blog/send-message" -> handleSendMessage(exchange, method);
                case "/blog/conversations" -> handleConversations(exchange, method);
                case "/blog/conversation" -> handleConversation(exchange, method);
                case "/blog/conversation/read" -> handleConversationRead(exchange, method);
                case "/blog/discover" -> handleDiscover(exchange, method);
                // 图床系统
                case "/image-host/upload" -> handleImageHostUpload(exchange, method);
                case "/image-host/list" -> handleImageHostList(exchange, method);
                case "/image-host/delete" -> handleImageHostDelete(exchange, method);
                case "/image-host/link" -> handleImageHostLink(exchange, method);
                case "/image-host/stats" -> handleImageHostStats(exchange, method);
                case "/image-host/webdav-config" -> handleImageHostWebDavConfig(exchange, method);
                case "/image-host/test-webdav" -> handleImageHostTestWebDav(exchange, method);
                case "/image-host/quota" -> handleImageHostQuota(exchange, method);
                case "/image-host/user-quota" -> handleImageHostUserQuota(exchange, method);
                case "/image-host/video-folder-quota" -> handleVideoFolderUserQuota(exchange, method);
                case "/image-host/tg-config" -> handleImageHostTgConfig(exchange, method);
                case "/image-host/test-tg" -> handleImageHostTestTg(exchange, method);
                // 图床文件夹
                case "/image-host/folders" -> handleImageHostFolders(exchange, method);
                case "/image-host/folder" -> handleImageHostFolder(exchange, method);
                case "/image-host/register" -> handleImageHostRegister(exchange, method);
                // 文件夹密码 / 文件夹分享（图片图床）
                case "/image-host/folder-password" -> handleImageHostFolderPassword(exchange, method);
                case "/image-host/folder-verify" -> handleImageHostFolderVerify(exchange, method);
                case "/image-host/folder-share" -> handleFolderShareApi(exchange, method, "image");
                // 收藏夹
                case "/image-host/favorites" -> handleFavorites(exchange, method);
                case "/image-host/favorite" -> handleFavoriteToggle(exchange, method);
                case "/image-host/favorite-settings" -> handleFavoriteSettings(exchange, method);
                // 视频文件夹（与图床文件夹完全隔离）
                case "/video-host/folders" -> handleVideoHostFolders(exchange, method);
                case "/video-host/folder" -> handleVideoHostFolder(exchange, method);
                case "/video-host/folder-password" -> handleVideoHostFolderPassword(exchange, method);
                case "/video-host/folder-share" -> handleFolderShareApi(exchange, method, "video");
                case "/video-host/upload" -> { String r = requireVideoAdmin.apply(null); if (r != null) yield r; yield handleVideoHostUpload(exchange, method); }
                case "/video-host/register" -> handleVideoHostRegister(exchange, method);
                case "/video-host/tg-info" -> handleVideoHostTgInfo(exchange, method);
                case "/video-host/list" -> handleVideoHostList(exchange, method);
                case "/video-host/delete" -> { String r = requireVideoAdmin.apply(null); if (r != null) yield r; yield handleVideoHostDelete(exchange, method); }
                case "/video-host/rename" -> { String r = requireVideoAdmin.apply(null); if (r != null) yield r; yield handleVideoHostRename(exchange, method); }
                case "/video-host/move" -> handleVideoHostMove(exchange, method);
                case "/online" -> handleOnline();
                case "/version" -> "{\"version\":\"2026.08-fl\"}";
                default -> "{\"error\":\"unknown endpoint\"}";
            };
            // API 响应一律禁缓存，避免浏览器拿到过期数据
            exchange.getResponseHeaders().add("Cache-Control", "no-store");
            sendResponse(exchange, 200, response);
        } catch (Exception e) {
            // 请求体超限给 413，别混进 500；其余只回通用文案，
            // 异常细节（类名、绝对路径）写日志，不回给客户端。
            String msg = e.getMessage() == null ? "" : e.getMessage();
            boolean tooLarge = msg.contains("request body too large");
            try {
                if (tooLarge) {
                    sendResponse(exchange, 413, "{\"error\":\"请求体过大\"}");
                } else {
                    XingyueBot.LOGGER.warn("API {} {} failed: {}",
                            exchange.getRequestMethod(), exchange.getRequestURI().getPath(), e.toString());
                    sendResponse(exchange, 500, "{\"error\":\"服务器内部错误\"}");
                }
            } catch (Exception ignored) {}
        }
    }

    private String handleLogin(HttpExchange exchange, String body) {
        JsonObject json = JsonParser.parseString(body).getAsJsonObject();
        String username = json.get("username") != null ? json.get("username").getAsString() : "";
        String password = json.get("password") != null ? json.get("password").getAsString() : "";
        String failKey = loginFailKey(exchange, username);
        long now = System.currentTimeMillis();
        long[] stat = loginFailStats.get(failKey);
        if (stat != null) {
            synchronized (stat) {
                long failWindowMs = Math.max(1, Config.rateLimitLoginFailMinutes) * 60_000L;
                if (now - stat[1] > failWindowMs) {
                    loginFailStats.remove(failKey);
                } else if (stat[0] >= Math.max(1, Config.rateLimitLoginFail)) {
                    long failWindow = Math.max(1, Config.rateLimitLoginFailMinutes) * 60_000L;
                    long leftMin = Math.max(1L, (failWindow - (now - stat[1])) / 60_000L);
                    return "{\"error\":\"密码错误次数过多，请 " + leftMin + " 分钟后再试\",\"locked\":true}";
                }
            }
        }
        String token = auth.login(username, password);
        if (token != null) {
            loginFailStats.remove(failKey);
            JsonObject resp = new JsonObject();
            resp.addProperty("token", token);
            resp.addProperty("username", username);
        resp.addProperty("admin", auth.isAdmin(username));
        resp.addProperty("role", auth.getUserRoles(username));
            onlineUsers.put(username, System.currentTimeMillis());
            return resp.toString();
        }
        long failWindowMs2 = Math.max(1, Config.rateLimitLoginFailMinutes) * 60_000L;
        long[] st = loginFailStats.computeIfAbsent(failKey, k -> new long[]{0, now});
        synchronized (st) {
            if (now - st[1] > failWindowMs2) { st[0] = 0; st[1] = now; }
            st[0]++;
        }
        if (loginFailStats.size() > 5000) {
            long cutoff = now - LOGIN_FAIL_WINDOW_MS;
            loginFailStats.entrySet().removeIf(e -> e.getValue()[1] < cutoff);
        }
        // 不区分「邮箱未注册」与「密码错误」，避免账号枚举
        return "{\"error\":\"邮箱或密码错误\"}";
    }

    private String handleBackupList() {
        JsonObject resp = new JsonObject();
        resp.addProperty("enabled", Config.backupEnabled);
        resp.addProperty("intervalHours", Config.backupIntervalHours);
        resp.addProperty("keep", Config.backupKeep);
        resp.addProperty("lastBackup", BackupManager.lastBackupTime());
        JsonArray arr = new JsonArray();
        for (BackupManager.BackupInfo b : BackupManager.listBackups()) {
            JsonObject o = new JsonObject();
            o.addProperty("name", b.name);
            o.addProperty("size", b.size);
            o.addProperty("time", b.time);
            arr.add(o);
        }
        resp.add("backups", arr);
        return resp.toString();
    }

    private String handleBackupRun() {
        try {
            BackupManager.BackupResult r = BackupManager.createBackup();
            JsonObject resp = new JsonObject();
            resp.addProperty("ok", true);
            resp.addProperty("name", r.name);
            resp.addProperty("size", r.size);
            return resp.toString();
        } catch (Exception e) {
            XingyueBot.LOGGER.error("Manual backup failed", e);
            return "{\"error\":\"" + e.getMessage().replace("\"", "'") + "\"}";
        }
    }

    private String handleBackupDelete(String body) {
        try {
            JsonObject json = JsonParser.parseString(body == null ? "" : body).getAsJsonObject();
            String name = json.has("name") && !json.get("name").isJsonNull() ? json.get("name").getAsString() : "";
            if (BackupManager.deleteBackup(name)) return "{\"ok\":true}";
            return "{\"error\":\"删除失败或文件不存在\"}";
        } catch (Exception e) {
            return "{\"error\":\"" + e.getMessage().replace("\"", "'") + "\"}";
        }
    }

    private String handleGetUsers() {
        JsonArray arr = new JsonArray();
        for (var entry : auth.getAllUsers().entrySet()) {
            JsonObject u = new JsonObject();
            u.addProperty("username", entry.getKey());
            u.addProperty("role", entry.getValue().role);
            String nick = entry.getValue().nickname;
            u.addProperty("nickname", nick == null ? "" : nick);
            String sign = entry.getValue().signature;
            u.addProperty("signature", sign == null ? "" : sign);
            arr.add(u);
        }
        JsonObject resp = new JsonObject();
        resp.add("users", arr);
        return resp.toString();
    }

    private String handleAddUser(String body) {
        JsonObject json = JsonParser.parseString(body).getAsJsonObject();
        String username = json.get("username").getAsString();
        String password = json.get("password").getAsString();
        if (auth.addUser(username, password, "user")) {
            return "{\"ok\":true}";
        }
        return "{\"error\":\"user already exists\"}";
    }

    private String handleRemoveUser(String body) {
        JsonObject json;
        try {
            json = JsonParser.parseString(body == null ? "" : body).getAsJsonObject();
        } catch (Exception e) {
            return "{\"error\":\"invalid request body\"}";
        }
        if (json == null || !json.has("username") || json.get("username").isJsonNull()) {
            return "{\"error\":\"username required\"}";
        }
        String username = json.get("username").getAsString();
        if (auth.removeUser(username)) {
            return "{\"ok\":true}";
        }
        return "{\"error\":\"cannot remove admin or user not found\"}";
    }

    private String handleUpdateUser(String body) {
        try {
            JsonObject json = JsonParser.parseString(body == null ? "" : body).getAsJsonObject();
            if (json == null || !json.has("username") || json.get("username").isJsonNull()) {
                return "{\"error\":\"username required\"}";
            }
            String username = json.get("username").getAsString();
            boolean hasRole = json.has("role") && !json.get("role").isJsonNull();
            boolean hasNick = json.has("nickname") && !json.get("nickname").isJsonNull();
            if (!hasRole && !hasNick) {
                return "{\"error\":\"role or nickname required\"}";
            }
            if (hasRole) {
                String role = json.get("role").getAsString();
                XingyueBot.LOGGER.info("Updating user role: {} -> {}", username, role);
                if (!auth.updateUserRole(username, role)) {
                    boolean exists = auth.userExists(username);
                    String currentRole = auth.getUser(username) != null ? auth.getUser(username).role : "null";
                    XingyueBot.LOGGER.warn("updateUserRole failed: exists={}, role={}", exists, currentRole);
                    return "{\"error\":\"cannot update admin or user not found\"}";
                }
            }
            if (hasNick) {
                String nickname = json.get("nickname").getAsString().trim();
                if (nickname.length() > 24) nickname = nickname.substring(0, 24);
                if (isReservedNickname(nickname)) {
                    return "{\"error\":\"该昵称不可使用，请换一个\"}";
                }
                if (!auth.setNickname(username, nickname)) {
                    return "{\"error\":\"user not found\"}";
                }
            }
            return "{\"ok\":true}";
        } catch (Exception e) {
            XingyueBot.LOGGER.error("Error updating user role", e);
            return "{\"error\":\"" + e.getMessage().replace("\"", "'") + "\"}";
        }
    }

    private String handleChangePass(String body) {
        JsonObject json = JsonParser.parseString(body).getAsJsonObject();
        String username = json.get("username").getAsString();
        String newPassword = json.get("newPassword").getAsString();
        if (auth.changePassword(username, newPassword)) {
            return "{\"ok\":true}";
        }
        return "{\"error\":\"user not found\"}";
    }

    /**
     * 改名。安全要求：
     *   - 必须已登录（本接口已移出 publicPaths，走到这里说明 header 门已过）；
     *   - 只能改自己的名字；改别人的必须是管理员；
     *   - 改名会吊销该账号的所有会话，并把结果写进日志便于事后追查。
     * 历史上这里没有任何校验，任何人都能把任意账号的用户名改成自己的邮箱，
     * 再用"发验证码 → 重置密码"接管账号，这是本次入侵的入口。
     */
    private String handleChangeUsername(HttpExchange exchange, String body) {
        try {
            String token = exchange.getRequestHeaders().getFirst("X-Auth-Token");
            String caller = token != null ? auth.getUsernameByToken(token) : null;
            if (caller == null) return "{\"error\":\"unauthorized\"}";

            JsonObject json = JsonParser.parseString(body).getAsJsonObject();
            String oldUsername = json.has("oldUsername") && !json.get("oldUsername").isJsonNull()
                    ? json.get("oldUsername").getAsString() : caller;
            String newUsername = json.has("newUsername") && !json.get("newUsername").isJsonNull()
                    ? json.get("newUsername").getAsString().trim() : "";
            if (newUsername.isEmpty()) return "{\"error\":\"new username cannot be empty\"}";

            if (!caller.equals(oldUsername) && !auth.isAdmin(caller)) {
                XingyueBot.LOGGER.warn("Blocked username change by {} targeting {}", caller, oldUsername);
                return "{\"error\":\"forbidden\"}";
            }
            if (!auth.userExists(oldUsername)) return "{\"error\":\"cannot change username\"}";
            if (auth.userExists(newUsername)) return "{\"error\":\"username already exists\"}";

            if (auth.changeUsername(oldUsername, newUsername)) {
                XingyueBot.LOGGER.info("Username changed: {} -> {} (by {})", oldUsername, newUsername, caller);
                return "{\"ok\":true}";
            }
            return "{\"error\":\"cannot change username\"}";
        } catch (Exception e) {
            return "{\"error\":\"invalid request\"}";
        }
    }

    private void handleGetMessages(HttpExchange exchange) throws IOException {
        long since = 0;
        String sinceStr = exchange.getRequestURI().getQuery();
        if (sinceStr != null && sinceStr.startsWith("since=")) {
            try { since = Long.parseLong(sinceStr.substring(6)); } catch (NumberFormatException ignored) {}
        }
        var list = XingyueBot.messageBuffer.getSince(since);
        JsonArray arr = new JsonArray();
        for (var m : list) {
            JsonObject item = new JsonObject();
            item.addProperty("id", m.id);
            item.addProperty("time", m.time);
            item.addProperty("direction", m.direction);
            item.addProperty("nickname", m.nickname);
            item.addProperty("content", m.content);
            arr.add(item);
        }
        JsonObject resp = new JsonObject();
        resp.add("messages", arr);
        sendResponse(exchange, 200, resp.toString());
    }

    private String handleStatus(HttpExchange exchange) {
        boolean connected = XingyueBot.botClient != null && XingyueBot.botClient.isConnected();
        JsonObject status = new JsonObject();
        status.addProperty("connected", connected);
        status.addProperty("webPort", Config.webPort);
        status.addProperty("qqBotAppId", Config.qqBotAppId);
        status.addProperty("serverName", Config.serverName);
        status.addProperty("boundGroupCount", Config.qqBotGroupIds.size());
        status.addProperty("mode", Config.botMode);
        status.addProperty("storageMode", ImageHostStore.isTgImageHostEnabled() ? "cloud" : "local");
        java.util.LinkedHashSet<String> allGroups = new java.util.LinkedHashSet<>();
        java.util.LinkedHashSet<String> allMembers = new java.util.LinkedHashSet<>();
        allGroups.addAll(Config.qqBotGroupIds);
        allMembers.addAll(Config.qqAdmins);
        if (XingyueBot.botClient != null) {
            allGroups.addAll(XingyueBot.botClient.getKnownGroupIds());
            allMembers.addAll(XingyueBot.botClient.getKnownMemberIds());
        }
        JsonArray knownGroups = new JsonArray();
        for (String gid : allGroups) knownGroups.add(gid);
        status.add("knownGroupIds", knownGroups);
        JsonArray knownMembers = new JsonArray();
        for (String mid : allMembers) knownMembers.add(mid);
        status.add("knownMemberIds", knownMembers);
        JsonArray boundGroupIds = new JsonArray();
        for (String gid : Config.qqBotGroupIds) boundGroupIds.add(gid);
        status.add("boundGroupIds", boundGroupIds);
        status.addProperty("publicDomain", Config.publicDomain);
        JsonArray boundMemberIds = new JsonArray();
        for (String mid : Config.qqAdmins) boundMemberIds.add(mid);
        status.add("boundMemberIds", boundMemberIds);
        // 记录在线心跳
        String token = exchange.getRequestHeaders().getFirst("X-Auth-Token");
        String uname = token != null ? auth.getUsernameByToken(token) : null;
        if (uname != null) onlineUsers.put(uname, System.currentTimeMillis());
        return status.toString();
    }

    /** 当前请求的调用者是否管理员（无令牌或令牌无效都算否）。 */
    private boolean callerIsAdmin(HttpExchange exchange) {
        String t = exchange.getRequestHeaders().getFirst("X-Auth-Token");
        String u = t != null ? auth.getUsernameByToken(t) : null;
        return u != null && auth.isAdmin(u);
    }

    /**
     * 脱敏 ai_providers.json：把每个服务商的 apiKey 打码后再返回给前端。
     * 前端本来就用不着明文——它只会把打码值原样交回来，保存时再还原。
     */
    private static String maskProvidersJson(String raw) {
        try {
            JsonObject all = JsonParser.parseString(raw).getAsJsonObject();
            for (String name : new ArrayList<>(all.keySet())) {
                JsonElement el = all.get(name);
                if (el == null || !el.isJsonObject()) continue;
                JsonObject provider = el.getAsJsonObject();
                if (provider.has("apiKey") && !provider.get("apiKey").isJsonNull()) {
                    provider.addProperty("apiKey", maskSecret(provider.get("apiKey").getAsString()));
                }
            }
            return all.toString();
        } catch (Exception e) {
            return "{}";
        }
    }

    /**
     * 保存时把打码值还原成原密钥：前端拿到的就是打码值，若原样提交回来，
     * 直接落盘会把真实密钥覆盖成 "sk-a****wxyz"。
     */
    private static String unmaskProvidersJson(String incoming) {
        try {
            JsonObject next = JsonParser.parseString(incoming).getAsJsonObject();
            JsonObject prev;
            try {
                prev = JsonParser.parseString(AiProvidersStore.load()).getAsJsonObject();
            } catch (Exception e) {
                prev = new JsonObject();
            }
            for (String name : new ArrayList<>(next.keySet())) {
                JsonElement el = next.get(name);
                if (el == null || !el.isJsonObject()) continue;
                JsonObject provider = el.getAsJsonObject();
                if (!provider.has("apiKey") || provider.get("apiKey").isJsonNull()) continue;
                String key = provider.get("apiKey").getAsString();
                if (key.contains("****") && prev.has(name) && prev.get(name).isJsonObject()) {
                    JsonObject old = prev.getAsJsonObject(name);
                    if (old.has("apiKey") && !old.get("apiKey").isJsonNull()) {
                        provider.addProperty("apiKey", old.get("apiKey").getAsString());
                    }
                }
            }
            return next.toString();
        } catch (Exception e) {
            return incoming;
        }
    }

    private String handleGetConfig(HttpExchange exchange) {
        boolean isAdminCaller = callerIsAdmin(exchange);
        JsonObject cfg = new JsonObject();
        cfg.addProperty("webPort", Config.webPort);
        cfg.addProperty("qqBotAppId", Config.qqBotAppId);
        cfg.addProperty("qqBotAppSecret", maskSecret(Config.qqBotAppSecret));
        cfg.addProperty("qqBotToken", maskSecret(Config.qqBotToken));
        cfg.addProperty("mcToQQFormat", Config.mcToQQFormat);
        cfg.addProperty("qqToMCFormat", Config.qqToMCFormat);
        cfg.addProperty("notifyJoin", Config.notifyJoin);
        cfg.addProperty("notifyLeave", Config.notifyLeave);
        cfg.addProperty("notifyDeath", Config.notifyDeath);
        cfg.addProperty("notifyFormatGame", Config.notifyFormatGame);
        cfg.addProperty("notifyFormatQQ", Config.notifyFormatQQ);
        cfg.addProperty("notifyGameEnabled", Config.notifyGameEnabled);
        cfg.addProperty("aiPrivateFormat", Config.aiPrivateFormat);
        cfg.addProperty("bindCodeGame", Config.bindCodeGame);
        cfg.addProperty("bindAskQQ", Config.bindAskQQ);
        cfg.addProperty("bindCodeQQ", Config.bindCodeQQ);
        cfg.addProperty("bindAskGame", Config.bindAskGame);
        cfg.addProperty("bindSuccessGame", Config.bindSuccessGame);
        cfg.addProperty("bindSuccessQQ", Config.bindSuccessQQ);
        cfg.addProperty("bindTutorialGame", Config.bindTutorialGame);
        cfg.addProperty("bindActionbarGame", Config.bindActionbarGame);
        cfg.addProperty("serverName", Config.serverName);
        cfg.addProperty("motdCardTitle", Config.motdCardTitle);
        cfg.addProperty("motdCardShowTps", Config.motdCardShowTps);
        cfg.addProperty("backupEnabled", Config.backupEnabled);
        cfg.addProperty("backupIntervalHours", Config.backupIntervalHours);
        cfg.addProperty("backupKeep", Config.backupKeep);
        cfg.addProperty("commandPrefix", Config.commandPrefix);
        JsonArray ccArr = new JsonArray();
        if (Config.customCommands != null) {
            for (Config.CustomCommand cc : Config.customCommands) {
                if (cc == null) continue;
                JsonObject o = new JsonObject();
                o.addProperty("cmd", cc.cmd == null ? "" : cc.cmd);
                o.addProperty("desc", cc.desc == null ? "" : cc.desc);
                o.addProperty("text", cc.text == null ? "" : cc.text);
                o.addProperty("image", cc.image == null ? "" : cc.image);
                ccArr.add(o);
            }
        }
        cfg.add("customCommands", ccArr);
        cfg.addProperty("signInEnabled", Config.signInEnabled);
        cfg.addProperty("signInMinCoins", Config.signInMinCoins);
        cfg.addProperty("signInMaxCoins", Config.signInMaxCoins);
        cfg.addProperty("signInBonusMinCoins", Config.signInBonusMinCoins);
        cfg.addProperty("signInBonusMaxCoins", Config.signInBonusMaxCoins);
        cfg.addProperty("signInCycleDays", Config.signInCycleDays);
        cfg.addProperty("aiEnabled", Config.aiEnabled);
        cfg.addProperty("aiEndpoint", Config.aiEndpoint);
        cfg.addProperty("aiModel", Config.aiModel);
        cfg.addProperty("aiApiKey", maskSecret(Config.aiApiKey));
        cfg.addProperty("aiSystemPrompt", Config.aiSystemPrompt);
        cfg.addProperty("aiTemperature", Config.aiTemperature);
        cfg.addProperty("aiMaxTokens", Config.aiMaxTokens);
        cfg.addProperty("aiPrefix", Config.aiPrefix);
        cfg.addProperty("aiResponseName", Config.aiResponseName);
        cfg.addProperty("aiProvider", Config.aiProvider);
        cfg.addProperty("aiWebSearch", Config.aiWebSearch);
        cfg.addProperty("aiSearchMode", Config.aiSearchMode);
        cfg.addProperty("aiSearchEngine", Config.aiSearchEngine);
        cfg.addProperty("aiSearchApiKey", maskSecret(Config.aiSearchApiKey));
        cfg.addProperty("aiSearchEngineId", Config.aiSearchEngineId);
        // 服务商的 API Key 一律打码（管理员也一样）：面板只需要回显打码值，
        // 保存时由 unmaskProvidersJson 还原，避免密钥在网络上再明文走一趟。
        cfg.addProperty("aiProvidersData", maskProvidersJson(AiProvidersStore.load()));
        cfg.addProperty("botMemberOpenId", XingyueBot.botClient != null ? XingyueBot.botClient.getBotMemberOpenId() : "");
        cfg.addProperty("qqBotMemberId", Config.qqBotMemberId);
        cfg.addProperty("smtpProvider", Config.smtpProvider);
        cfg.addProperty("smtpEmail", Config.smtpEmail == null ? "" : maskEmail(Config.smtpEmail));
        cfg.addProperty("smtpAuthCode", maskSecret(Config.smtpAuthCode));
        cfg.addProperty("smtpSenderName", Config.smtpSenderName);
        cfg.addProperty("smtpSubject", Config.smtpSubject);
        cfg.addProperty("botMode", Config.botMode);
        cfg.addProperty("qbotWebhookEnabled", Config.qbotWebhookEnabled);
        cfg.addProperty("qbotCallbackPath", Config.qbotCallbackPath);
        cfg.addProperty("napcatqqWsUrl", Config.napcatqqWsUrl);
        cfg.addProperty("napcatReconnectEnabled", Config.napcatReconnectEnabled);
        cfg.addProperty("napcatReconnectTimes", Config.napcatReconnectTimes);
        cfg.addProperty("napcatqqHttpUrl", Config.napcatqqHttpUrl);
        cfg.addProperty("napcatqqToken", maskSecret(Config.napcatqqToken));
        cfg.addProperty("napcatqqHttpToken", maskSecret(Config.napcatqqHttpToken));
        cfg.addProperty("publicDomain", Config.publicDomain);
        cfg.addProperty("motdEnabled", Config.motdEnabled);
        cfg.addProperty("motdAddress", Config.motdAddress);
        cfg.addProperty("btnNameServer", Config.btnNameServer);
        cfg.addProperty("btnNameMsg", Config.btnNameMsg);
        cfg.addProperty("btnNameQuick", Config.btnNameQuick);
        cfg.addProperty("btnTitleServer", Config.btnTitleServer);
        cfg.addProperty("btnTitleMsg", Config.btnTitleMsg);
        cfg.addProperty("btnTitleNav", Config.btnTitleNav);
        cfg.addProperty("btnTitleGuide", Config.btnTitleGuide);
        cfg.addProperty("videoPageLogo", Config.videoPageLogo);
        cfg.addProperty("videoBtnLabel", Config.videoBtnLabel);
        cfg.addProperty("btnNameOwner", Config.btnNameOwner);
        cfg.addProperty("btnTitleOwner", Config.btnTitleOwner);
        cfg.addProperty("btnShowServer", Config.btnShowServer);
        cfg.addProperty("btnShowMsg", Config.btnShowMsg);
        cfg.addProperty("btnShowOwner", Config.btnShowOwner);
        cfg.addProperty("btnShowNav", Config.btnShowNav);
        cfg.addProperty("btnShowGuide", Config.btnShowGuide);
        cfg.addProperty("ownerLink", Config.ownerLink);
        cfg.addProperty("btnShowGuestServer", Config.btnShowGuestServer);
        cfg.addProperty("btnShowGuestMsg", Config.btnShowGuestMsg);
        cfg.addProperty("btnShowGuestNav", Config.btnShowGuestNav);
        cfg.addProperty("btnShowGuestOwner", Config.btnShowGuestOwner);
        cfg.addProperty("btnShowGuestGuide", Config.btnShowGuestGuide);
        cfg.addProperty("btnShowAdminServer", Config.btnShowAdminServer);
        cfg.addProperty("btnShowAdminMsg", Config.btnShowAdminMsg);
        cfg.addProperty("btnShowAdminNav", Config.btnShowAdminNav);
        cfg.addProperty("btnShowAdminOwner", Config.btnShowAdminOwner);
        cfg.addProperty("btnShowAdminGuide", Config.btnShowAdminGuide);
        cfg.addProperty("serverIp", Config.serverIp);
        cfg.addProperty("motdQueryEnabled", Config.motdQueryEnabled);
        cfg.addProperty("motdDefaultAddress", Config.motdDefaultAddress);
        cfg.addProperty("kickEnabled", Config.kickEnabled);
        cfg.addProperty("likeEnabled", Config.likeEnabled);
        cfg.addProperty("mcskinTokenDays", Config.mcskinTokenDays);
        cfg.addProperty("rconEnabled", Config.rconEnabled);
        cfg.addProperty("rconHost", Config.rconHost);
        cfg.addProperty("rconPort", Config.rconPort);
        cfg.addProperty("rconPassword", Config.rconPassword == null || Config.rconPassword.isEmpty() ? "" : "********");
        cfg.addProperty("rconLogPath", Config.rconLogPath);
        cfg.addProperty("rconCoinAddCmd", Config.rconCoinAddCmd);
        cfg.addProperty("rconEventToQQ", Config.rconEventToQQ);
        cfg.addProperty("rconTargetGroups", Config.rconTargetGroups);
        cfg.addProperty("forceBindEnabled", Config.forceBindEnabled);
        cfg.addProperty("rateLimitEnabled", Config.rateLimitEnabled);
        cfg.addProperty("rateLimitLogin", Config.rateLimitLogin);
        cfg.addProperty("rateLimitLoginFail", Config.rateLimitLoginFail);
        cfg.addProperty("rateLimitLoginFailMinutes", Config.rateLimitLoginFailMinutes);
        cfg.addProperty("rateLimitSendCode", Config.rateLimitSendCode);
        cfg.addProperty("rateLimitRegister", Config.rateLimitRegister);
        cfg.addProperty("rateLimitUpload", Config.rateLimitUpload);
        cfg.addProperty("rateLimitApi", Config.rateLimitApi);
        cfg.addProperty("trustProxy", Config.trustProxy);
        cfg.addProperty("sslEnabled", Config.sslEnabled);
        cfg.addProperty("sslCertPem", Config.sslCertPem);
        cfg.addProperty("sslKeyPem", Config.sslKeyPem == null || Config.sslKeyPem.isEmpty() ? "" : "********");
        if (!isAdminCaller) return publicConfigView(cfg).toString();
        return cfg.toString();
    }

    /**
     * 未登录/非管理员可见的配置子集。
     * /config 是公开接口（首页要拿按钮显隐、服务器地址等来渲染），
     * 但它以前把整份配置连同 API Key、SMTP 授权码一起吐出去，
     * 匿名请求就能拿到明文密钥。白名单只保留纯粹用于展示的字段。
     */
    private static JsonObject publicConfigView(JsonObject cfg) {
        String[] allow = {
            "serverName", "serverIp", "motdAddress", "motdDefaultAddress", "publicDomain",
            "ownerLink", "videoPageLogo", "videoBtnLabel", "mcskinTokenDays", "botMode",
            "btnNameServer", "btnNameMsg", "btnNameQuick", "btnNameOwner",
            "btnTitleServer", "btnTitleMsg", "btnTitleNav", "btnTitleGuide", "btnTitleOwner",
            "btnShowServer", "btnShowMsg", "btnShowOwner", "btnShowNav", "btnShowGuide",
            "btnShowGuestServer", "btnShowGuestMsg", "btnShowGuestNav", "btnShowGuestOwner", "btnShowGuestGuide",
            "btnShowAdminServer", "btnShowAdminMsg", "btnShowAdminNav", "btnShowAdminOwner", "btnShowAdminGuide"
        };
        JsonObject out = new JsonObject();
        for (String key : allow) {
            if (cfg.has(key)) out.add(key, cfg.get(key));
        }
        return out;
    }

    private String handleSaveConfig(String body) {
        JsonObject json = JsonParser.parseString(body).getAsJsonObject();
        if (json.has("webPort")) Config.webPort = json.get("webPort").getAsInt();
        if (json.has("qqBotAppId")) Config.qqBotAppId = json.get("qqBotAppId").getAsString();
        if (json.has("qqBotAppSecret") && !json.get("qqBotAppSecret").getAsString().contains("****")) {
            Config.qqBotAppSecret = json.get("qqBotAppSecret").getAsString();
        }
        if (json.has("qqBotToken") && !json.get("qqBotToken").getAsString().contains("****")) {
            Config.qqBotToken = json.get("qqBotToken").getAsString();
        }
        if (json.has("mcToQQFormat")) Config.mcToQQFormat = json.get("mcToQQFormat").getAsString();
        if (json.has("qqToMCFormat")) Config.qqToMCFormat = json.get("qqToMCFormat").getAsString();
        if (json.has("notifyJoin")) Config.notifyJoin = json.get("notifyJoin").getAsBoolean();
        if (json.has("notifyLeave")) Config.notifyLeave = json.get("notifyLeave").getAsBoolean();
        if (json.has("notifyDeath")) Config.notifyDeath = json.get("notifyDeath").getAsBoolean();
        if (json.has("notifyFormatGame")) Config.notifyFormatGame = json.get("notifyFormatGame").getAsString();
        if (json.has("notifyFormatQQ")) Config.notifyFormatQQ = json.get("notifyFormatQQ").getAsString();
        if (json.has("notifyGameEnabled")) Config.notifyGameEnabled = json.get("notifyGameEnabled").getAsBoolean();
        if (json.has("aiPrivateFormat")) Config.aiPrivateFormat = json.get("aiPrivateFormat").getAsString();
        // 绑定提示清空时保持原值：这几个文案一旦为空，玩家就收不到验证码，
        // 绑定流程会静默卡死，比"改错一个字"严重得多
        if (json.has("bindCodeGame") && !json.get("bindCodeGame").getAsString().isBlank()) Config.bindCodeGame = json.get("bindCodeGame").getAsString();
        if (json.has("bindAskQQ") && !json.get("bindAskQQ").getAsString().isBlank()) Config.bindAskQQ = json.get("bindAskQQ").getAsString();
        if (json.has("bindCodeQQ") && !json.get("bindCodeQQ").getAsString().isBlank()) Config.bindCodeQQ = json.get("bindCodeQQ").getAsString();
        if (json.has("bindAskGame") && !json.get("bindAskGame").getAsString().isBlank()) Config.bindAskGame = json.get("bindAskGame").getAsString();
        if (json.has("bindSuccessGame") && !json.get("bindSuccessGame").getAsString().isBlank()) Config.bindSuccessGame = json.get("bindSuccessGame").getAsString();
        if (json.has("bindSuccessQQ") && !json.get("bindSuccessQQ").getAsString().isBlank()) Config.bindSuccessQQ = json.get("bindSuccessQQ").getAsString();
        // 未绑定提示：允许留空（留空 = 不显示该条）
        if (json.has("bindTutorialGame")) Config.bindTutorialGame = json.get("bindTutorialGame").getAsString();
        if (json.has("bindActionbarGame")) Config.bindActionbarGame = json.get("bindActionbarGame").getAsString();
        if (json.has("serverName")) Config.serverName = json.get("serverName").getAsString();
        if (json.has("motdCardTitle")) Config.motdCardTitle = json.get("motdCardTitle").getAsString();
        if (json.has("motdCardShowTps")) Config.motdCardShowTps = json.get("motdCardShowTps").getAsBoolean();
        if (json.has("backupEnabled")) Config.backupEnabled = json.get("backupEnabled").getAsBoolean();
        if (json.has("backupIntervalHours")) Config.backupIntervalHours = Math.max(1, Math.min(24 * 365, json.get("backupIntervalHours").getAsInt()));
        if (json.has("backupKeep")) Config.backupKeep = Math.max(1, Math.min(200, json.get("backupKeep").getAsInt()));
        if (json.has("commandPrefix")) Config.commandPrefix = json.get("commandPrefix").getAsString();
        if (json.has("customCommands") && json.get("customCommands").isJsonArray()) {
            java.util.List<Config.CustomCommand> ccList = new java.util.ArrayList<>();
            for (var el : json.getAsJsonArray("customCommands")) {
                if (!el.isJsonObject()) continue;
                var o = el.getAsJsonObject();
                String ccCmd = o.has("cmd") && !o.get("cmd").isJsonNull() ? o.get("cmd").getAsString().trim() : "";
                if (ccCmd.isEmpty()) continue;
                String ccDesc = o.has("desc") && !o.get("desc").isJsonNull() ? o.get("desc").getAsString() : "";
                String ccText = o.has("text") && !o.get("text").isJsonNull() ? o.get("text").getAsString() : "";
                String ccImage = o.has("image") && !o.get("image").isJsonNull() ? o.get("image").getAsString() : "";
                ccList.add(new Config.CustomCommand(ccCmd, ccDesc, ccText, ccImage));
            }
            Config.customCommands = ccList;
        }
        if (json.has("signInEnabled")) Config.signInEnabled = json.get("signInEnabled").getAsBoolean();
        if (json.has("signInMinCoins")) Config.signInMinCoins = json.get("signInMinCoins").getAsInt();
        if (json.has("signInMaxCoins")) Config.signInMaxCoins = json.get("signInMaxCoins").getAsInt();
        if (json.has("signInBonusMinCoins")) Config.signInBonusMinCoins = json.get("signInBonusMinCoins").getAsInt();
        if (json.has("signInBonusMaxCoins")) Config.signInBonusMaxCoins = json.get("signInBonusMaxCoins").getAsInt();
        if (json.has("signInCycleDays")) Config.signInCycleDays = json.get("signInCycleDays").getAsInt();
        if (json.has("aiEnabled")) Config.aiEnabled = json.get("aiEnabled").getAsBoolean();
        if (json.has("aiEndpoint")) Config.aiEndpoint = json.get("aiEndpoint").getAsString();
        if (json.has("aiModel")) Config.aiModel = json.get("aiModel").getAsString();
        if (json.has("aiApiKey") && !json.get("aiApiKey").getAsString().contains("****")) {
            Config.aiApiKey = json.get("aiApiKey").getAsString();
        }
        if (json.has("aiSystemPrompt")) Config.aiSystemPrompt = json.get("aiSystemPrompt").getAsString();
        if (json.has("aiTemperature")) Config.aiTemperature = json.get("aiTemperature").getAsDouble();
        if (json.has("aiMaxTokens")) Config.aiMaxTokens = json.get("aiMaxTokens").getAsInt();
        if (json.has("aiPrefix")) Config.aiPrefix = json.get("aiPrefix").getAsString();
        if (json.has("aiResponseName")) Config.aiResponseName = json.get("aiResponseName").getAsString();
        if (json.has("aiProvider")) Config.aiProvider = json.get("aiProvider").getAsString();
        if (json.has("aiWebSearch")) Config.aiWebSearch = json.get("aiWebSearch").getAsBoolean();
        if (json.has("aiSearchMode")) Config.aiSearchMode = json.get("aiSearchMode").getAsString();
        if (json.has("aiSearchEngine")) Config.aiSearchEngine = json.get("aiSearchEngine").getAsString();
        if (json.has("aiSearchApiKey") && !json.get("aiSearchApiKey").getAsString().contains("****")) {
            Config.aiSearchApiKey = json.get("aiSearchApiKey").getAsString();
        }
        if (json.has("aiSearchEngineId")) Config.aiSearchEngineId = json.get("aiSearchEngineId").getAsString();
        // 前端拿到的 aiProvidersData 是打码后的，若原样提交回来要先把真实 Key 还原
        if (json.has("aiProvidersData")) AiProvidersStore.save(unmaskProvidersJson(json.get("aiProvidersData").getAsString()));
        if (json.has("qqBotMemberId")) Config.qqBotMemberId = json.get("qqBotMemberId").getAsString();
        if (json.has("smtpProvider")) Config.smtpProvider = json.get("smtpProvider").getAsString();
        if (json.has("smtpEmail")) {
            String v = json.get("smtpEmail").getAsString();
            // 打码的回显值不能覆盖真实发件地址，否则下一次发信就发不出去了
            if (!v.contains("****")) Config.smtpEmail = v;
        }
        if (json.has("smtpAuthCode") && !json.get("smtpAuthCode").getAsString().contains("****")) {
            Config.smtpAuthCode = json.get("smtpAuthCode").getAsString();
        }
        if (json.has("smtpSenderName")) Config.smtpSenderName = json.get("smtpSenderName").getAsString();
        if (json.has("smtpSubject")) Config.smtpSubject = json.get("smtpSubject").getAsString();
        if (json.has("botMode")) Config.botMode = json.get("botMode").getAsString();
        if (json.has("qbotWebhookEnabled")) Config.qbotWebhookEnabled = json.get("qbotWebhookEnabled").getAsBoolean();
        if (json.has("qbotCallbackPath")) Config.qbotCallbackPath = json.get("qbotCallbackPath").getAsString();
        if (json.has("napcatqqWsUrl")) Config.napcatqqWsUrl = json.get("napcatqqWsUrl").getAsString();
        if (json.has("napcatReconnectEnabled")) Config.napcatReconnectEnabled = json.get("napcatReconnectEnabled").getAsBoolean();
        if (json.has("napcatReconnectTimes")) Config.napcatReconnectTimes = json.get("napcatReconnectTimes").getAsString();
        if (json.has("napcatqqHttpUrl")) Config.napcatqqHttpUrl = json.get("napcatqqHttpUrl").getAsString();
        if (json.has("napcatqqToken") && !json.get("napcatqqToken").getAsString().contains("****")) {
            Config.napcatqqToken = json.get("napcatqqToken").getAsString();
        }
        if (json.has("napcatqqHttpToken") && !json.get("napcatqqHttpToken").getAsString().contains("****")) {
            Config.napcatqqHttpToken = json.get("napcatqqHttpToken").getAsString();
        }
        if (json.has("publicDomain")) Config.publicDomain = json.get("publicDomain").getAsString();
        if (json.has("motdEnabled")) Config.motdEnabled = json.get("motdEnabled").getAsBoolean();
        if (json.has("motdAddress")) Config.motdAddress = json.get("motdAddress").getAsString();
        if (json.has("motdQueryEnabled")) Config.motdQueryEnabled = json.get("motdQueryEnabled").getAsBoolean();
        if (json.has("motdDefaultAddress")) Config.motdDefaultAddress = json.get("motdDefaultAddress").getAsString();
        if (json.has("kickEnabled")) Config.kickEnabled = json.get("kickEnabled").getAsBoolean();
        if (json.has("likeEnabled")) Config.likeEnabled = json.get("likeEnabled").getAsBoolean();
        if (json.has("mcskinTokenDays")) {
            int days = json.get("mcskinTokenDays").getAsInt();
            if (days < 0) days = 0;
            Config.mcskinTokenDays = days;
        }
        if (json.has("rconEnabled")) Config.rconEnabled = json.get("rconEnabled").getAsBoolean();
        if (json.has("rconHost")) Config.rconHost = json.get("rconHost").getAsString();
        if (json.has("rconPort")) Config.rconPort = json.get("rconPort").getAsInt();
        if (json.has("rconPassword")) {
            String v = json.get("rconPassword").getAsString();
            if (!v.contains("****")) Config.rconPassword = v;
        }
        if (json.has("rconLogPath")) Config.rconLogPath = json.get("rconLogPath").getAsString();
        if (json.has("rconCoinAddCmd")) Config.rconCoinAddCmd = json.get("rconCoinAddCmd").getAsString();
        if (json.has("rconEventToQQ")) Config.rconEventToQQ = json.get("rconEventToQQ").getAsBoolean();
        if (json.has("rconTargetGroups")) Config.rconTargetGroups = json.get("rconTargetGroups").getAsString();
        if (json.has("forceBindEnabled")) Config.forceBindEnabled = json.get("forceBindEnabled").getAsBoolean();
        if (json.has("btnNameServer")) Config.btnNameServer = json.get("btnNameServer").getAsString();
        if (json.has("btnNameMsg")) Config.btnNameMsg = json.get("btnNameMsg").getAsString();
        if (json.has("btnNameQuick")) Config.btnNameQuick = json.get("btnNameQuick").getAsString();
        if (json.has("btnTitleServer")) Config.btnTitleServer = json.get("btnTitleServer").getAsString();
        if (json.has("btnTitleMsg")) Config.btnTitleMsg = json.get("btnTitleMsg").getAsString();
        if (json.has("btnTitleNav")) Config.btnTitleNav = json.get("btnTitleNav").getAsString();
        if (json.has("btnTitleGuide")) Config.btnTitleGuide = json.get("btnTitleGuide").getAsString();
        if (json.has("videoPageLogo")) Config.videoPageLogo = json.get("videoPageLogo").getAsString();
        if (json.has("videoBtnLabel")) Config.videoBtnLabel = json.get("videoBtnLabel").getAsString();
        if (json.has("btnNameOwner")) Config.btnNameOwner = json.get("btnNameOwner").getAsString();
        if (json.has("btnTitleOwner")) Config.btnTitleOwner = json.get("btnTitleOwner").getAsString();
        if (json.has("btnShowServer")) Config.btnShowServer = json.get("btnShowServer").getAsBoolean();
        if (json.has("btnShowMsg")) Config.btnShowMsg = json.get("btnShowMsg").getAsBoolean();
        if (json.has("btnShowOwner")) Config.btnShowOwner = json.get("btnShowOwner").getAsBoolean();
        if (json.has("btnShowNav")) Config.btnShowNav = json.get("btnShowNav").getAsBoolean();
        if (json.has("btnShowGuide")) Config.btnShowGuide = json.get("btnShowGuide").getAsBoolean();
        if (json.has("ownerLink")) Config.ownerLink = json.get("ownerLink").getAsString();
        if (json.has("btnShowGuestServer")) Config.btnShowGuestServer = json.get("btnShowGuestServer").getAsBoolean();
        if (json.has("btnShowGuestMsg")) Config.btnShowGuestMsg = json.get("btnShowGuestMsg").getAsBoolean();
        if (json.has("btnShowGuestNav")) Config.btnShowGuestNav = json.get("btnShowGuestNav").getAsBoolean();
        if (json.has("btnShowGuestOwner")) Config.btnShowGuestOwner = json.get("btnShowGuestOwner").getAsBoolean();
        if (json.has("btnShowGuestGuide")) Config.btnShowGuestGuide = json.get("btnShowGuestGuide").getAsBoolean();
        if (json.has("btnShowAdminServer")) Config.btnShowAdminServer = json.get("btnShowAdminServer").getAsBoolean();
        if (json.has("btnShowAdminMsg")) Config.btnShowAdminMsg = json.get("btnShowAdminMsg").getAsBoolean();
        if (json.has("btnShowAdminNav")) Config.btnShowAdminNav = json.get("btnShowAdminNav").getAsBoolean();
        if (json.has("btnShowAdminOwner")) Config.btnShowAdminOwner = json.get("btnShowAdminOwner").getAsBoolean();
        if (json.has("btnShowAdminGuide")) Config.btnShowAdminGuide = json.get("btnShowAdminGuide").getAsBoolean();
        if (json.has("serverIp")) Config.serverIp = json.get("serverIp").getAsString();
        if (json.has("rateLimitEnabled")) Config.rateLimitEnabled = json.get("rateLimitEnabled").getAsBoolean();
        if (json.has("rateLimitLogin")) Config.rateLimitLogin = json.get("rateLimitLogin").getAsInt();
        if (json.has("rateLimitLoginFail")) Config.rateLimitLoginFail = json.get("rateLimitLoginFail").getAsInt();
        if (json.has("rateLimitLoginFailMinutes")) Config.rateLimitLoginFailMinutes = json.get("rateLimitLoginFailMinutes").getAsInt();
        if (json.has("rateLimitSendCode")) Config.rateLimitSendCode = json.get("rateLimitSendCode").getAsInt();
        if (json.has("rateLimitRegister")) Config.rateLimitRegister = json.get("rateLimitRegister").getAsInt();
        if (json.has("rateLimitUpload")) Config.rateLimitUpload = json.get("rateLimitUpload").getAsInt();
        if (json.has("rateLimitApi")) Config.rateLimitApi = json.get("rateLimitApi").getAsInt();
        if (json.has("trustProxy")) Config.trustProxy = json.get("trustProxy").getAsBoolean();
        if (json.has("sslEnabled")) Config.sslEnabled = json.get("sslEnabled").getAsBoolean();
        if (json.has("sslCertPem")) Config.sslCertPem = json.get("sslCertPem").getAsString();
        if (json.has("sslKeyPem")) {
            String v = json.get("sslKeyPem").getAsString();
            if (!v.contains("****")) Config.sslKeyPem = v;
        }
        Config.save();
        return "{\"ok\":true}";
    }

    private String handleGetGroups() {
        JsonArray groups = new JsonArray();
        for (String g : Config.qqBotGroupIds) {
            groups.add(g);
        }
        JsonObject resp = new JsonObject();
        resp.add("groups", groups);
        resp.addProperty("mode", Config.botMode);
        return resp.toString();
    }

    private String handleAddGroup(String body) {
        JsonObject json = JsonParser.parseString(body).getAsJsonObject();
        String group = json.get("groupId").getAsString();
        var list = new ArrayList<>(Config.qqBotGroupIds);
        if (!list.contains(group)) {
            list.add(group);
        }
        Config.qqBotGroupIds = list;
        Config.save();
        return "{\"ok\":true}";
    }

    private String handleRemoveGroup(String body) {
        JsonObject json = JsonParser.parseString(body).getAsJsonObject();
        String group = json.get("groupId").getAsString();
        var list = new ArrayList<>(Config.qqBotGroupIds);
        list.remove(group);
        Config.qqBotGroupIds = list;
        Config.save();
        return "{\"ok\":true}";
    }

    private String handleGetBindings() {
        // 独立运行版已移除 QQ-MC 玩家绑定功能，返回空列表
        JsonObject resp = new JsonObject();
        resp.add("bindings", new JsonArray());
        resp.addProperty("mode", Config.botMode);
        return resp.toString();
    }

    private String handleRemoveBinding(String body) {
        // 独立运行版已移除绑定功能，空操作
        return "{\"ok\":true}";
    }

    private String handleGetAdmins() {
        JsonArray admins = new JsonArray();
        for (String a : Config.qqAdmins) {
            admins.add(a);
        }
        JsonObject resp = new JsonObject();
        resp.add("admins", admins);
        resp.addProperty("mode", Config.botMode);
        return resp.toString();
    }

    private String handleAddAdmin(String body) {
        JsonObject json = JsonParser.parseString(body).getAsJsonObject();
        String qq = json.get("qqId").getAsString();
        var list = new ArrayList<>(Config.qqAdmins);
        if (!list.contains(qq)) {
            list.add(qq);
        }
        Config.qqAdmins = list;
        Config.save();
        return "{\"ok\":true}";
    }

    private String handleRemoveAdmin(String body) {
        JsonObject json = JsonParser.parseString(body).getAsJsonObject();
        String qq = json.get("qqId").getAsString();
        var list = new ArrayList<>(Config.qqAdmins);
        list.remove(qq);
        Config.qqAdmins = list;
        Config.save();
        return "{\"ok\":true}";
    }

    private String handleAiChat(String body) {
        JsonObject json = JsonParser.parseString(body).getAsJsonObject();
        String message = json.get("message").getAsString();
        if (XingyueBot.aiManager == null) {
            return "{\"error\":\"AI manager not initialized\"}";
        }
        String reply = XingyueBot.aiManager.chatSync(message, "web:" + (json.has("sessionId") ? json.get("sessionId").getAsString() : "preview"));
        JsonObject resp = new JsonObject();
        resp.addProperty("reply", reply);
        return resp.toString();
    }

    private String handleSay(String body) {
        JsonObject json = JsonParser.parseString(body).getAsJsonObject();
        String groupId = json.get("groupId").getAsString();
        String message = json.get("message").getAsString();
        if (XingyueBot.botClient != null && XingyueBot.botClient.isConnected()) {
            XingyueBot.botClient.sendGroupMessage(groupId, message);
        }
        return "{\"ok\":true}";
    }

    private String handleWebSend(String body) {
        try {
            JsonObject json = JsonParser.parseString(body).getAsJsonObject();
            String username = json.get("username").getAsString();
            String message = json.get("message").getAsString();
            String formatted = "网页-" + username + ": " + message;
            // 发送到所有绑定的 QQ 群
            if (XingyueBot.botClient != null && XingyueBot.botClient.isConnected()) {
                for (String gid : Config.qqBotGroupIds) {
                    XingyueBot.botClient.sendGroupMessage(gid, formatted);
                }
            }
            // 广播到游戏内玩家（独立运行版已移除 MC 互通）
            return "{\"ok\":true}";
        } catch (Exception e) {
            return "{\"ok\":false,\"error\":\"" + e.getMessage().replace("\"", "\\\"") + "\"}";
        }
    }

    private String handleGetSavedConnections() {
        return Config.qqBotSavedConnections;
    }

    private String handleAddSavedConnection(String body) {
        JsonObject entry = JsonParser.parseString(body).getAsJsonObject();
        JsonArray arr = JsonParser.parseString(Config.qqBotSavedConnections).getAsJsonArray();
        arr.add(entry);
        Config.qqBotSavedConnections = arr.toString();
        Config.save();
        return "{\"ok\":true}";
    }

    private String handleDeleteSavedConnection(String body) {
        JsonObject json = JsonParser.parseString(body).getAsJsonObject();
        int index = json.get("index").getAsInt();
        JsonArray arr = JsonParser.parseString(Config.qqBotSavedConnections).getAsJsonArray();
        if (index >= 0 && index < arr.size()) {
            arr.remove(index);
            Config.qqBotSavedConnections = arr.toString();
            Config.save();
        }
        return "{\"ok\":true}";
    }

    // ==================== Landing Page ====================

    private static synchronized String loadLandingJson() {
        try {
            if (landingCache != null) return landingCache.toString();
            if (Files.exists(LANDING_FILE)) {
                String json = Files.readString(LANDING_FILE);
                landingCache = JsonParser.parseString(json).getAsJsonObject();
                return landingCache.toString();
            }
        } catch (Exception e) {
            XingyueBot.LOGGER.warn("Failed to load landing.json: {}", e.getMessage());
        }
        // Return default landing
        JsonObject def = new JsonObject();
        def.addProperty("title", "星玥未眠");
        def.addProperty("heroTitle", "欢迎来到 星玥未眠");
        def.addProperty("heroSub", "一个充满冒险与创造的 Minecraft 世界<br>与好友一起探索、建造、战斗！");
        def.addProperty("serverIp", "play.xingyueserver.com");
        def.addProperty("featuresTitle", "服务器特色");
        def.addProperty("howToJoinTitle", "如何加入");
        def.addProperty("ownerLink", "");
        def.addProperty("adminTitle", "星玥未眠");
        def.addProperty("navBtnLabel", "🔗 快速链接");
        def.addProperty("fileLibraryTitle", "文件库");
        def.addProperty("fileLibraryBtnLabel", "📁 文件库");
        def.addProperty("fileLibraryPageTitle", "星玥未眠 - 文件库");
        def.addProperty("imageHostPageTitle", "星玥未眠 - 图床");
        def.addProperty("mcskinTitle", "🎨 皮肤站");
        def.addProperty("mcskinBtnLabel", "🎨 皮肤站");
        def.addProperty("mcskinPageTitle", "星玥未眠 - 皮肤站");
        def.addProperty("background", "default");
        def.addProperty("pageTitle", "星玥未眠 - Minecraft 服务器 | 休闲养老服务器");
        def.addProperty("metaDescription", "星玥未眠（Xingyue）是一个以生存、创造、小游戏为核心的 Minecraft 服务器，与好友一起探索世界、建造家园、挑战副本，欢迎加入我们的社区。");
        def.addProperty("keywords", "星玥未眠,Minecraft,我的世界,服务器,生存,创造,小游戏,MC服务器,休闲养老");
        // ===== 启动器下载页（/launcher，全部文案在 /launcher-settings 里编辑）=====
        def.add("launcher", defaultLauncherConfig());
        JsonArray features = new JsonArray();
        features.add(makeFeature("🎮🔄", "自由建筑", "广阔的领地系统，让你尽情发挥创意"));
        features.add(makeFeature("⚙️", "趣味玩法", "签到、经济、QQ互通，更多玩法等你探索"));
        features.add(makeFeature("🧂", "友善社区", "和谐的游戏氛围，结识志同道合的朋友"));
        features.add(makeFeature("🌆", "持续更新", "定期更新内容，保持游戏新鲜感"));
        def.add("features", features);
        JsonArray howToJoin = new JsonArray();
        howToJoin.add(makeHowToJoin("📜", "下载客户端", "确保你的 Minecraft 版本为 1.20.1", true));
        howToJoin.add(makeHowToJoin("🔆", "连接服务器", "多人游戏 -> 添加服务器 -> 输入 IP", false));
        howToJoin.add(makeHowToJoin("🎃", "开始冒险", "与好友一起享受游戏！", false));
        def.add("howToJoin", howToJoin);
        def.add("downloads", new JsonArray());
        def.add("headerButtons", new JsonArray());
        JsonObject defaultTheme = new JsonObject();
        defaultTheme.addProperty("colorTitle", "#e0e0e0");
        defaultTheme.addProperty("colorTitleOp", 100);
        defaultTheme.addProperty("colorSub", "#8888aa");
        defaultTheme.addProperty("colorSubOp", 100);
        defaultTheme.addProperty("colorCardTitle", "#e0e0e0");
        defaultTheme.addProperty("colorCardTitleOp", 100);
        defaultTheme.addProperty("colorCardDesc", "#8888aa");
        defaultTheme.addProperty("colorCardDescOp", 100);
        defaultTheme.addProperty("colorFooter", "#666666");
        defaultTheme.addProperty("colorFooterOp", 100);
        defaultTheme.addProperty("colorLogo", "#667eea");
        defaultTheme.addProperty("colorLogoOp", 100);
        defaultTheme.addProperty("btnStyle", "glass");
        defaultTheme.addProperty("btnOpacityHeader", 85);
        defaultTheme.addProperty("btnOpacityFeatures", 85);
        defaultTheme.addProperty("btnOpacityHtj", 85);
        defaultTheme.addProperty("btnOpacityFloat", 45);
        def.add("theme", defaultTheme);
        landingCache = def;
        return def.toString();
    }

    private static JsonObject makeFeature(String icon, String title, String desc) {
        JsonObject o = new JsonObject();
        o.addProperty("icon", icon);
        o.addProperty("title", title);
        o.addProperty("desc", desc);
        return o;
    }

    private static JsonObject makeHowToJoin(String icon, String title, String desc, boolean download) {
        JsonObject o = new JsonObject();
        o.addProperty("icon", icon);
        o.addProperty("title", title);
        o.addProperty("desc", desc);
        o.addProperty("download", download);
        // 每张「如何加入」卡片可单独配置链接（旧字段 download/downloads 仅用于兼容旧数据）
        o.add("links", new JsonArray());
        return o;
    }

    // ==================== 启动器下载页配置 ====================

    /** 构造一个 JsonObject，参数按 key, value, key, value… 交替传入。 */
    private static JsonObject jo(String... kv) {
        JsonObject o = new JsonObject();
        for (int i = 0; i + 1 < kv.length; i += 2) o.addProperty(kv[i], kv[i + 1]);
        return o;
    }

    /** 启动器页默认文案：任何字段缺失都会回落到这里，保证页面永远有内容可显示。 */
    private static JsonObject defaultLauncherConfig() {
        JsonObject o = new JsonObject();
        // 下载信息
        o.addProperty("version", "1.0.0");
        o.addProperty("downloadUrl", "");
        o.addProperty("sha256", "");
        o.addProperty("platform", "支持 Windows 10 / 11");
        o.addProperty("downloadText", "⬇️ 下载 Windows 版");
        o.addProperty("downloadTextEmpty", "下载地址配置中");
        o.addProperty("changelogBtn", "📋 更新日志");
        // SEO
        o.addProperty("pageTitle", "");
        o.addProperty("metaDesc", "");
        o.addProperty("keywords", "XingYue Launcher,星玥未眠,启动器,Minecraft启动器,我的世界启动器");
        // 首屏
        // 顶栏
        o.addProperty("navTitle", "发布页");
        o.addProperty("badge", "✦ 官方启动器 · 免费 · 持续更新");
        o.addProperty("titleTop", "XingYue Launcher");
        o.addProperty("titleMain", "星玥未眠 Minecraft 启动器");
        o.addProperty("desc", "XingYue Launcher 是星玥未眠服务器官方出品的 Minecraft 启动器："
                + "一键安装整合包、自动更新版本、内置模组与资源管理，登录即可直接进入服务器。");
        // 特性
        o.addProperty("featuresTitle", "为什么用 XingYue Launcher");
        o.addProperty("featuresSub", "专为星玥未眠服务器优化，装好就能玩");
        JsonArray feats = new JsonArray();
        feats.add(jo("icon", "⚡", "title", "一键安装整合包", "desc", "不需要手动装 Forge、Fabric，选好整合包点一下，依赖和模组自动配好。"));
        feats.add(jo("icon", "🔄", "title", "自动更新", "desc", "启动器与整合包自动检测新版本，后台静默下载，减少手动折腾。"));
        feats.add(jo("icon", "🔐", "title", "账号安全", "desc", "支持正版与离线登录，令牌本地保存，不经过任何第三方服务器。"));
        feats.add(jo("icon", "🧩", "title", "模组管理", "desc", "可视化启用/禁用模组，冲突检测，支持导入导出整合包配置。"));
        feats.add(jo("icon", "🚀", "title", "优化启动", "desc", "预置 JVM 参数与内存分配建议，低配电脑也能稳定 60 帧。"));
        feats.add(jo("icon", "💬", "title", "社区直达", "desc", "内置服务器公告、更新日志与官方链接，不用再到处找群号。"));
        o.add("features", feats);
        // 步骤
        o.addProperty("stepsTitle", "三步开始游戏");
        o.addProperty("stepsSub", "从下载到进入服务器，通常不超过五分钟");
        JsonArray steps = new JsonArray();
        steps.add(jo("title", "下载并运行", "desc", "下载 XingYue Launcher 安装包，双击运行，无需额外安装 Java。"));
        steps.add(jo("title", "登录账号", "desc", "正版账号直接登录；离线模式填写一个昵称即可开始。"));
        steps.add(jo("title", "选择整合包开玩", "desc", "在启动器里选中星玥未眠整合包，点击启动，自动进入服务器。"));
        o.add("steps", steps);
        // 系统要求
        o.addProperty("specsTitle", "系统要求");
        o.addProperty("specsSub", "满足最低配置即可流畅游玩");
        JsonArray specs = new JsonArray();
        specs.add(jo("label", "操作系统", "value", "Windows 10 / 11（64 位）"));
        specs.add(jo("label", "处理器", "value", "双核 2.0 GHz 及以上"));
        specs.add(jo("label", "内存", "value", "4 GB 起（建议 8 GB 及以上）"));
        specs.add(jo("label", "硬盘空间", "value", "整合包约 1–3 GB，建议预留 10 GB"));
        specs.add(jo("label", "Java 环境", "value", "无需手动安装，启动器内置运行时"));
        o.add("specs", specs);
        // 更新日志
        o.addProperty("changelogTitle", "更新日志");
        o.addProperty("changelogSub", "最新版本的改动记录");
        o.addProperty("changelog", "");
        // FAQ
        o.addProperty("faqTitle", "常见问题");
        o.addProperty("faqSub", "");
        JsonArray faq = new JsonArray();
        faq.add(jo("q", "XingYue Launcher 收费吗？", "a", "免费。启动器本身不收费，服务器也不设付费门槛。"));
        faq.add(jo("q", "需要正版 Minecraft 账号吗？", "a", "支持正版登录，也支持离线昵称登录，具体以服务器规则为准。"));
        faq.add(jo("q", "下载后提示“文件不完整”怎么办？", "a", "先用页面上的 SHA256 校验下载文件，不一致就重新下载；仍失败可到博客留言。"));
        faq.add(jo("q", "支持 Mac / Linux 吗？", "a", "当前版本仅支持 Windows 10 / 11 64 位。"));
        faq.add(jo("q", "怎么加入服务器？", "a", "启动器里选中星玥未眠整合包并启动，会自动连接；也可以在多人游戏中手动添加服务器地址。"));
        o.add("faq", faq);
        // 页脚 + 区块开关
        o.addProperty("footerNote", "XingYue Launcher 为星玥未眠服务器官方启动器");
        o.addProperty("showFeatures", true);
        o.addProperty("showSteps", true);
        o.addProperty("showSpecs", true);
        o.addProperty("showChangelog", true);
        o.addProperty("showFaq", true);
        return o;
    }

    /** 把 landing.json 里保存的 launcher 配置合并到默认值上（缺失字段自动回落）。 */
    private static JsonObject getLauncherConfig(JsonObject landing) {
        JsonObject cfg = defaultLauncherConfig();
        if (landing != null && landing.has("launcher") && landing.get("launcher").isJsonObject()) {
            JsonObject saved = landing.getAsJsonObject("launcher");
            for (String k : saved.keySet()) cfg.add(k, saved.get(k));
        } else if (landing != null) {
            // 兼容最初版本的扁平字段（launcherVersion / launcherDownloadUrl / …）
            if (landing.has("launcherVersion")) cfg.add("version", landing.get("launcherVersion"));
            if (landing.has("launcherDownloadUrl")) cfg.add("downloadUrl", landing.get("launcherDownloadUrl"));
            if (landing.has("launcherSha256")) cfg.add("sha256", landing.get("launcherSha256"));
            if (landing.has("launcherDesc")) cfg.add("desc", landing.get("launcherDesc"));
            if (landing.has("launcherChangelog")) cfg.add("changelog", landing.get("launcherChangelog"));
        }
        return cfg;
    }

    private static String cfgStr(JsonObject cfg, String key) {
        JsonElement el = cfg.get(key);
        return el == null || el.isJsonNull() ? "" : el.getAsString();
    }

    private static boolean cfgBool(JsonObject cfg, String key) {
        JsonElement el = cfg.get(key);
        try {
            return el != null && !el.isJsonNull() && el.getAsBoolean();
        } catch (Exception e) {
            return true;
        }
    }

    private static JsonArray cfgArr(JsonObject cfg, String key) {
        JsonElement el = cfg.get(key);
        return el != null && el.isJsonArray() ? el.getAsJsonArray() : new JsonArray();
    }

    /** 文本转义后再把换行变成 &lt;br&gt;，用于后台填写的多行文案。 */
    private static String htmlMultiline(String s) {
        return escapeHtml(s == null ? "" : s).replace("\r\n", "\n").replace("\n", "<br>");
    }

    private static String launcherCards(JsonArray arr) {
        StringBuilder sb = new StringBuilder();
        for (JsonElement el : arr) {
            if (!el.isJsonObject()) continue;
            JsonObject o = el.getAsJsonObject();
            String title = cfgStr(o, "title");
            String desc = cfgStr(o, "desc");
            if (title.isEmpty() && desc.isEmpty()) continue;
            sb.append("<div class=\"card\"><div class=\"ic\">").append(escapeHtml(cfgStr(o, "icon"))).append("</div>")
              .append("<h3>").append(escapeHtml(title)).append("</h3>")
              .append("<p>").append(htmlMultiline(desc)).append("</p></div>\n      ");
        }
        return sb.toString();
    }

    private static String launcherSteps(JsonArray arr) {
        StringBuilder sb = new StringBuilder();
        for (JsonElement el : arr) {
            if (!el.isJsonObject()) continue;
            JsonObject o = el.getAsJsonObject();
            String title = cfgStr(o, "title");
            String desc = cfgStr(o, "desc");
            if (title.isEmpty() && desc.isEmpty()) continue;
            sb.append("<div class=\"step\"><h3>").append(escapeHtml(title)).append("</h3>")
              .append("<p>").append(htmlMultiline(desc)).append("</p></div>\n      ");
        }
        return sb.toString();
    }

    private static String launcherSpecs(JsonArray arr) {
        StringBuilder sb = new StringBuilder();
        for (JsonElement el : arr) {
            if (!el.isJsonObject()) continue;
            JsonObject o = el.getAsJsonObject();
            String label = cfgStr(o, "label");
            String value = cfgStr(o, "value");
            if (label.isEmpty() && value.isEmpty()) continue;
            sb.append("<tr><th>").append(escapeHtml(label)).append("</th><td>")
              .append(htmlMultiline(value)).append("</td></tr>\n      ");
        }
        return sb.toString();
    }

    private static String launcherFaq(JsonArray arr) {
        StringBuilder sb = new StringBuilder();
        for (JsonElement el : arr) {
            if (!el.isJsonObject()) continue;
            JsonObject o = el.getAsJsonObject();
            String q = cfgStr(o, "q");
            String a = cfgStr(o, "a");
            if (q.isEmpty()) continue;
            sb.append("<details class=\"faq\"><summary>").append(escapeHtml(q)).append("</summary><p>")
              .append(htmlMultiline(a)).append("</p></details>\n    ");
        }
        return sb.toString();
    }

    /** 隐藏某些区块：模板里用 <!--SEC:name--> … <!--/SEC:name--> 包裹。 */
    private static String hideLauncherSection(String content, String name) {
        String start = "<!--SEC:" + name + "-->";
        String end = "<!--/SEC:" + name + "-->";
        int a = content.indexOf(start);
        if (a < 0) return content;
        int b = content.indexOf(end, a);
        if (b < 0) return content;
        return content.substring(0, a) + content.substring(b + end.length());
    }

    private static String clrLauncherSection(String content) {
        return content.replaceAll("<!--/?SEC:[a-zA-Z]+-->\\s*", "");
    }

    private static synchronized void saveLandingJson(String jsonStr) {
        try {
            Files.createDirectories(DATA_DIR);
            JsonObject newObj = JsonParser.parseString(jsonStr).getAsJsonObject();
            // Merge with existing data to preserve fields not included in the save (e.g. favicon)
            JsonObject existing = landingCache;
            if (existing != null) {
                for (String key : existing.keySet()) {
                    if (!newObj.has(key)) {
                        newObj.add(key, existing.get(key));
                    }
                }
            }
            Files.writeString(LANDING_FILE, newObj.toString());
            landingCache = newObj;
        } catch (Exception e) {
            XingyueBot.LOGGER.error("Failed to save landing.json: {}", e.getMessage());
        }
    }

    private String handleGetLanding() {
        String json = loadLandingJson();
        // 合并 config 中的 serverIp / motdAddress，供主页悬浮窗读取（这两个字段保存在 /config 而非 /landing）
        try {
            JsonObject obj = JsonParser.parseString(json).getAsJsonObject();
            obj.addProperty("serverIp", Config.serverIp);
            obj.addProperty("motdAddress", Config.motdAddress);
            return obj.toString();
        } catch (Exception e) {
            return json;
        }
    }


    private String handleSaveLanding(String body) {
        saveLandingJson(body);
        return "{\"ok\":true}";
    }

    /**
     * PUT /landing 权限分级：admin 可改全部字段；
     * blogadmin（blog 前缀 + imageHost 前缀）、fileadmin（fileLibrary 前缀）、skinadmin（mcskin 前缀）
     * 只能改自己负责的字段，其余字段保持原值，避免越权改坏别的模块。
     */
    private String handleSaveLandingAuth(HttpExchange exchange) throws IOException {
        String token = exchange.getRequestHeaders().getFirst("X-Auth-Token");
        String username = token != null ? auth.getUsernameByToken(token) : null;
        if (username == null) return "{\"error\":\"unauthorized\"}";
        String body = readBody(exchange);
        if (auth.isAdmin(username)) return handleSaveLanding(body);
        java.util.List<String> prefixes = new java.util.ArrayList<>();
        if (auth.isBlogAdmin(username)) { prefixes.add("blog"); prefixes.add("imageHost"); }
        if (auth.isFileAdmin(username)) prefixes.add("fileLibrary");
        if (auth.isSkinAdmin(username)) prefixes.add("mcskin");
        if (prefixes.isEmpty()) return "{\"error\":\"forbidden\"}";
        try {
            JsonObject in = JsonParser.parseString(body).getAsJsonObject();
            loadLandingJson(); // 确保 landingCache 就绪
            JsonObject filtered = new JsonObject();
            for (String key : in.keySet()) {
                for (String p : prefixes) {
                    if (key.startsWith(p)) { filtered.add(key, in.get(key)); break; }
                }
            }
            if (filtered.keySet().isEmpty()) return "{\"error\":\"forbidden\"}";
            saveLandingJson(filtered.toString());
            return "{\"ok\":true}";
        } catch (Exception e) {
            return "{\"error\":\"invalid json\"}";
        }
    }

    // ==================== Verification Code ====================

    private static String generateCode() {
        int code = 100000 + CODE_RANDOM.nextInt(900000);
        return String.valueOf(code);
    }

    private static void cleanExpiredCodes() {
        verifyCodes.values().removeIf(CodeInfo::isExpired);
    }

    private String handleCheckEmail(String body) {
        JsonObject json = JsonParser.parseString(body).getAsJsonObject();
        String email = json.get("email").getAsString();
        boolean exists = auth.userExists(email);
        JsonObject resp = new JsonObject();
        resp.addProperty("exists", exists);
        return resp.toString();
    }

    private String handleSendCode(String body) {
        JsonObject json = JsonParser.parseString(body).getAsJsonObject();
        String email = json.get("email").getAsString();
        if (email == null || email.isEmpty()) {
            return "{\"ok\":false,\"error\":\"邮箱不能为空\"}";
        }
        if (!isValidEmail(email)) {
            return "{\"ok\":false,\"error\":\"请输入正确的邮箱地址\"}";
        }

        cleanExpiredCodes();
        // Remove any existing codes for this email
        verifyCodes.values().removeIf(c -> c.email.equals(email));

        String code = generateCode();
        long expireAt = System.currentTimeMillis() + CODE_EXPIRE_MS;
        verifyCodes.put(email, new CodeInfo(email, code, expireAt));

        XingyueBot.LOGGER.info("Verification code issued for {} (expires in 5 min)", email);

        // Try to send email via SMTP if configured
        boolean emailSent = false;
        String smtpUser = Config.smtpEmail;
        String smtpPass = Config.smtpAuthCode;
        if (smtpUser != null && !smtpUser.isEmpty() && smtpPass != null && !smtpPass.isEmpty()) {
            try {
                String subject = Config.smtpSubject != null && !Config.smtpSubject.isEmpty() ? Config.smtpSubject : "Xingyue Bot 验证码";
                sendEmail(smtpUser, smtpPass, email, subject,
                    "<h2>您的验证码</h2><p>验证码：<b style=\"font-size:24px;color:#667eea\">" + code + "</b></p>" +
                    "<p>有效期 5 分钟，请尽快使用。</p><p>如果这不是您本人的操作，请忽略此邮件。</p>",
                    Config.smtpSenderName);
                emailSent = true;
                XingyueBot.LOGGER.info("Verification email sent to {}", email);
            } catch (Exception e) {
                XingyueBot.LOGGER.warn("Failed to send email to {}: {}", email, e.getMessage());
            }
        } else {
            // 只有管理员在本地日志里能看到验证码；接口响应绝不外泄
            XingyueBot.LOGGER.warn("SMTP not configured, verification code for {}: {}", email, code);
        }

        JsonObject resp = new JsonObject();
        resp.addProperty("ok", true);
        if (emailSent) {
            resp.addProperty("message", "验证码已发送到 " + email);
        } else {
            // 绝不把验证码回给调用方：SMTP 未配置时返回验证码等于任何人都能重置任意账号
            resp.addProperty("message", "邮件服务未配置，请联系管理员");
        }
        return resp.toString();
    }

    private void sendEmail(String fromEmail, String authCode, String toEmail, String subject, String htmlContent, String senderName) throws Exception {
        // 根据 smtpProvider 选择发件服务器
        String provider = Config.smtpProvider;
        String host;
        int port;
        boolean startTls;
        if ("163".equals(provider)) {
            host = "smtp.163.com"; port = 465; startTls = false;
        } else if ("outlook".equals(provider)) {
            host = "smtp.office365.com"; port = 587; startTls = true;
        } else {
            host = "smtp.qq.com"; port = 465; startTls = false;
        }
        XingyueBot.LOGGER.info("Sending email via {}:{} (starttls={})", host, port, startTls);

        if (startTls) {
            sendEmailStartTls(host, port, fromEmail, authCode, toEmail, subject, htmlContent, senderName);
        } else {
            sendEmailSsl(host, port, fromEmail, authCode, toEmail, subject, htmlContent, senderName);
        }
    }

    // SSL 直连（465 端口）：QQ / 163
    private void sendEmailSsl(String host, int port, String fromEmail, String authCode, String toEmail, String subject, String htmlContent, String senderName) throws Exception {
        SSLSocketFactory factory = (SSLSocketFactory) SSLSocketFactory.getDefault();
        try (SSLSocket socket = (SSLSocket) factory.createSocket(host, port);
             BufferedReader reader = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
             Writer writer = new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8)) {

            socket.startHandshake();
            // Read greeting
            reader.readLine();

            // EHLO
            writer.write("EHLO xingyuebot\r\n"); writer.flush();
            readSmtpResponse(reader);

            smtpAuth(reader, writer, fromEmail, authCode);
            smtpSendMessage(reader, writer, fromEmail, toEmail, subject, htmlContent, senderName);

            // QUIT
            writer.write("QUIT\r\n"); writer.flush();
        }
    }

    // STARTTLS 升级（587 端口）：Outlook / Office365
    private void sendEmailStartTls(String host, int port, String fromEmail, String authCode, String toEmail, String subject, String htmlContent, String senderName) throws Exception {
        SSLSocketFactory factory = (SSLSocketFactory) SSLSocketFactory.getDefault();
        try (Socket plain = new Socket(host, port);
             BufferedReader reader = new BufferedReader(new InputStreamReader(plain.getInputStream(), StandardCharsets.UTF_8));
             Writer writer = new OutputStreamWriter(plain.getOutputStream(), StandardCharsets.UTF_8)) {

            // Read greeting
            reader.readLine();

            // EHLO
            writer.write("EHLO xingyuebot\r\n"); writer.flush();
            readSmtpResponse(reader);

            // STARTTLS
            writer.write("STARTTLS\r\n"); writer.flush();
            readSmtpResponse(reader);

            // 升级为 TLS
            SSLSocket ssl = (SSLSocket) factory.createSocket(plain, host, port, true);
            ssl.startHandshake();
            try (BufferedReader sslReader = new BufferedReader(new InputStreamReader(ssl.getInputStream(), StandardCharsets.UTF_8));
                 Writer sslWriter = new OutputStreamWriter(ssl.getOutputStream(), StandardCharsets.UTF_8)) {

                // TLS 后需重新 EHLO
                sslWriter.write("EHLO xingyuebot\r\n"); sslWriter.flush();
                readSmtpResponse(sslReader);

                smtpAuth(sslReader, sslWriter, fromEmail, authCode);
                smtpSendMessage(sslReader, sslWriter, fromEmail, toEmail, subject, htmlContent, senderName);

                sslWriter.write("QUIT\r\n"); sslWriter.flush();
            }
        }
    }

    // AUTH LOGIN
    private void smtpAuth(BufferedReader reader, Writer writer, String fromEmail, String authCode) throws IOException {
        writer.write("AUTH LOGIN\r\n"); writer.flush();
        reader.readLine();

        // Username (base64)
        writer.write(Base64.getEncoder().encodeToString(fromEmail.getBytes(StandardCharsets.UTF_8)) + "\r\n"); writer.flush();
        reader.readLine();

        // Password (base64)
        writer.write(Base64.getEncoder().encodeToString(authCode.getBytes(StandardCharsets.UTF_8)) + "\r\n"); writer.flush();
        reader.readLine();
    }

    // MAIL FROM → RCPT → DATA → 正文 → .
    private void smtpSendMessage(BufferedReader reader, Writer writer, String fromEmail, String toEmail, String subject, String htmlContent, String senderName) throws IOException {
        // MAIL FROM
        writer.write("MAIL FROM:<" + fromEmail + ">\r\n"); writer.flush();
        reader.readLine();

        // RCPT TO
        writer.write("RCPT TO:<" + toEmail + ">\r\n"); writer.flush();
        reader.readLine();

        // DATA
        writer.write("DATA\r\n"); writer.flush();
        reader.readLine();

        // Email content
        // From 头：发件人昵称 <邮箱地址>（昵称使用 UTF-8 base64 编码，兼容中文）
        String fromHeader;
        if (senderName != null && !senderName.isEmpty()) {
            fromHeader = "From: =?UTF-8?B?" + Base64.getEncoder().encodeToString(senderName.getBytes(StandardCharsets.UTF_8)) + "?= <" + fromEmail + ">\r\n";
        } else {
            fromHeader = "From: " + fromEmail + "\r\n";
        }
        writer.write(fromHeader);
        writer.write("To: " + toEmail + "\r\n");
        writer.write("Subject: =?UTF-8?B?" + Base64.getEncoder().encodeToString(subject.getBytes(StandardCharsets.UTF_8)) + "?=\r\n");
        writer.write("MIME-Version: 1.0\r\n");
        writer.write("Content-Type: text/html; charset=UTF-8\r\n");
        writer.write("\r\n");
        writer.write(htmlContent + "\r\n");
        writer.write(".\r\n"); writer.flush();
        reader.readLine();
    }

    private void readSmtpResponse(BufferedReader reader) throws IOException {
        String line;
        while ((line = reader.readLine()) != null) {
            if (line.length() < 4 || line.charAt(3) != '-') break;
        }
    }

    /**
     * 邮箱格式校验。注册/找回密码都以此为准：
     * 用户名就是登录标识，而找回密码链路把"能收信"当作身份证明，
     * 所以账号名必须真的是一个邮箱，否则这条链路就是无主的。
     */
    private static boolean isValidEmail(String email) {
        if (email == null || email.isEmpty() || email.length() > 254) return false;
        int at = email.indexOf('@');
        if (at <= 0 || at != email.lastIndexOf('@')) return false;
        String local = email.substring(0, at);
        String domain = email.substring(at + 1);
        if (local.isEmpty() || domain.isEmpty()) return false;
        if (!domain.contains(".") || domain.startsWith(".") || domain.endsWith(".")) return false;
        return email.matches("^[A-Za-z0-9._%+\\-]+@[A-Za-z0-9.\\-]+\\.[A-Za-z]{2,}$");
    }

    /**
     * 昵称是否属于保留词。管理员/系统类昵称容易被冒充，直接禁止。
     * 匹配时忽略大小写与首尾空格。
     */
    private static boolean isReservedNickname(String nickname) {
        if (nickname == null) return false;
        String n = nickname.trim().toLowerCase(java.util.Locale.ROOT);
        if (n.isEmpty()) return false;
        switch (n) {
            case "admin":
            case "administrator":
            case "超级管理员":
            case "管理员":
            case "管理員":
            case "系统":
            case "系統":
            case "system":
            case "root":
                return true;
            default:
                return false;
        }
    }

    private String handleRegister(String body) {
        JsonObject json = JsonParser.parseString(body).getAsJsonObject();
        String email = json.get("email").getAsString();
        String password = json.get("password").getAsString();
        String code = json.get("code").getAsString();
        // OptionalNickname: 注册时可选昵称（留空则不设置）
        String nickname = json.has("nickname") && !json.get("nickname").isJsonNull()
                ? json.get("nickname").getAsString().trim() : "";
        if (nickname.length() > 24) nickname = nickname.substring(0, 24);
        if (isReservedNickname(nickname)) {
            return "{\"ok\":false,\"error\":\"该昵称不可使用，请换一个\"}";
        }

        if (email == null || password == null || code == null) {
            return "{\"ok\":false,\"error\":\"参数不完整\"}";
        }
        if (!isValidEmail(email)) {
            return "{\"ok\":false,\"error\":\"请输入正确的邮箱地址\"}";
        }
        if (auth.userExists(email)) {
            return "{\"ok\":false,\"error\":\"该邮箱已注册\"}";
        }
        if (password.length() < 6) {
            return "{\"ok\":false,\"error\":\"密码至少6位\"}";
        }

        cleanExpiredCodes();
        CodeInfo stored = verifyCodes.get(email);
        if (stored == null || stored.isExpired()) {
            return "{\"ok\":false,\"error\":\"验证码已过期，请重新获取\"}";
        }
        if (!stored.code.equals(code)) {
            return "{\"ok\":false,\"error\":\"验证码错误\"}";
        }

        verifyCodes.remove(email);
        auth.addUser(email, password, "user");
        if (!nickname.isEmpty()) auth.updateProfile(email, nickname, "");
        XingyueBot.LOGGER.info("New user registered: {}", email);
        return "{\"ok\":true}";
    }

    private String handleResetPassword(String body) {
        JsonObject json = JsonParser.parseString(body).getAsJsonObject();
        String email = json.get("email").getAsString();
        String code = json.get("code").getAsString();
        String newPassword = json.get("newPassword").getAsString();

        if (email == null || code == null || newPassword == null) {
            return "{\"ok\":false,\"error\":\"参数不完整\"}";
        }
        // 找回密码的前提是"这个邮箱确实是某个账号的登录名"。
        // 账号名不是邮箱（历史遗留的名字、或被人改过）一律不允许走这条链路，
        // 否则把别人账号改名成自己的邮箱就能接管。
        if (!isValidEmail(email) || !auth.userExists(email)) {
            return "{\"ok\":false,\"error\":\"该邮箱未注册\"}";
        }
        if (newPassword.length() < 6) {
            return "{\"ok\":false,\"error\":\"密码至少6位\"}";
        }

        cleanExpiredCodes();
        CodeInfo stored = verifyCodes.get(email);
        if (stored == null || stored.isExpired()) {
            return "{\"ok\":false,\"error\":\"验证码已过期，请重新获取\"}";
        }
        if (!stored.code.equals(code)) {
            return "{\"ok\":false,\"error\":\"验证码错误\"}";
        }

        verifyCodes.remove(email);
        auth.changePassword(email, newPassword);
        return "{\"ok\":true}";
    }

    private String handleChangePassSelf(HttpExchange exchange) throws IOException {
        String body = readBody(exchange);
        JsonObject json = JsonParser.parseString(body).getAsJsonObject();
        String oldPassword = json.get("oldPassword").getAsString();
        String newPassword = json.get("newPassword").getAsString();

        if (newPassword == null || newPassword.length() < 6) {
            return "{\"ok\":false,\"error\":\"新密码至少6位\"}";
        }
        if (oldPassword == null || oldPassword.isEmpty()) {
            return "{\"ok\":false,\"error\":\"请填写当前密码\"}";
        }

        // Identify user from token
        String token = exchange.getRequestHeaders().getFirst("X-Auth-Token");
        String username = auth.getUsernameByToken(token);
        if (username == null) {
            return "{\"ok\":false,\"error\":\"无法识别用户身份\"}";
        }

        // Verify old password（用 verifyPassword，绝不能调用 login：那会额外签发一个没人回收的 token）
        if (!auth.verifyPassword(username, oldPassword)) {
            return "{\"ok\":false,\"error\":\"当前密码错误\"}";
        }

        // 改密后只保留当前会话，其余设备一律掉线
        auth.changePasswordKeepSession(username, newPassword, token);
        return "{\"ok\":true}";
    }

    // ==================== Background Image ====================

    private String handleUploadBg(String body) {
        try {
            JsonObject json = JsonParser.parseString(body).getAsJsonObject();
            String imageData = json.get("image").getAsString();
            String type = json.has("type") ? json.get("type").getAsString() : "desktop";

            Files.createDirectories(BG_DIR);
            // Strip data URL prefix if present
            String base64Data = imageData;
            if (base64Data.contains(",")) {
                base64Data = base64Data.substring(base64Data.indexOf(",") + 1);
            }
            byte[] imageBytes = Base64.getDecoder().decode(base64Data);

            Path bgFile = BG_DIR.resolve("bg_" + type + ".png");
            Files.write(bgFile, imageBytes);

            XingyueBot.LOGGER.info("Background image saved: {} ({} bytes)", bgFile, imageBytes.length);
            return "{\"ok\":true}";
        } catch (Exception e) {
            XingyueBot.LOGGER.error("Failed to save background image: {}", e.getMessage());
            return "{\"ok\":false,\"error\":\"保存背景图片失败\"}";
        }
    }

    private String handleUploadFavicon(String body) {
        try {
            JsonObject json = JsonParser.parseString(body).getAsJsonObject();
            String imageData = json.get("image").getAsString();
            Files.createDirectories(DATA_DIR);
            String base64Data = imageData;
            if (base64Data.contains(",")) {
                base64Data = base64Data.substring(base64Data.indexOf(",") + 1);
            }
            byte[] imageBytes = Base64.getDecoder().decode(base64Data);
            Path faviconFile = DATA_DIR.resolve("favicon.png");
            Files.write(faviconFile, imageBytes);
            XingyueBot.LOGGER.info("Favicon saved: {} ({} bytes)", faviconFile, imageBytes.length);
            return "{\"ok\":true}";
        } catch (Exception e) {
            XingyueBot.LOGGER.error("Failed to save favicon: {}", e.getMessage());
            return "{\"ok\":false,\"error\":\"保存图标失败\"}";
        }
    }

    /** 后台上传的图标（原图 PNG）缓存；mtime+size 变化即失效。 */
    private volatile byte[] siteIconSource;
    private volatile long siteIconStamp = -1;
    /** 按 "尺寸:@stamp" / "ico:@stamp" 缓存生成结果。 */
    private final Map<String, byte[]> siteIconVariants = new ConcurrentHashMap<>();

    /** 读取后台上传的图标原图；没有上传过返回 null。 */
    private byte[] siteIconSource() {
        try {
            Path f = DATA_DIR.resolve("favicon.png");
            if (!Files.exists(f)) return null;
            long stamp = Files.getLastModifiedTime(f).toMillis() + Files.size(f);
            if (stamp != siteIconStamp) {
                siteIconSource = Files.readAllBytes(f);
                siteIconStamp = stamp;
                siteIconVariants.clear();
            }
            return siteIconSource;
        } catch (Exception e) {
            return null;
        }
    }

    /** 把原图缩放成指定边长的 PNG 字节。 */
    private byte[] siteIconPng(byte[] src, int size) throws IOException {
        String key = size + "@" + siteIconStamp;
        byte[] cached = siteIconVariants.get(key);
        if (cached != null) return cached;
        BufferedImage img = ImageIO.read(new ByteArrayInputStream(src));
        if (img == null) return null;
        BufferedImage out = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = out.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.drawImage(img, 0, 0, size, size, null);
        g.dispose();
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        ImageIO.write(out, "png", bos);
        byte[] bytes = bos.toByteArray();
        siteIconVariants.put(key, bytes);
        return bytes;
    }

    /** 生成多尺寸 ICO（每个尺寸内嵌 PNG 帧，现代浏览器与 Windows 10/11 均支持）。 */
    private byte[] siteIconIco(byte[] src) throws IOException {
        String key = "ico@" + siteIconStamp;
        byte[] cached = siteIconVariants.get(key);
        if (cached != null) return cached;
        int[] sizes = {16, 32, 48, 64};
        List<byte[]> frames = new ArrayList<>();
        for (int size : sizes) {
            byte[] png = siteIconPng(src, size);
            if (png != null) frames.add(png);
        }
        if (frames.isEmpty()) return null;
        int headerSize = 6 + 16 * frames.size();
        int total = headerSize;
        for (byte[] f : frames) total += f.length;
        // ICO 是 little-endian，DataOutputStream 默认大端，这里用 ByteBuffer 手动写
        java.nio.ByteBuffer buf = java.nio.ByteBuffer.allocate(total).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        buf.putShort((short) 0);              // reserved
        buf.putShort((short) 1);              // type: 1 = icon
        buf.putShort((short) frames.size());  // image count
        int offset = headerSize;
        for (int i = 0; i < frames.size(); i++) {
            int size = sizes[i];
            buf.put((byte) (size >= 256 ? 0 : size));  // width
            buf.put((byte) (size >= 256 ? 0 : size));  // height
            buf.put((byte) 0);                         // palette colors
            buf.put((byte) 0);                         // reserved
            buf.putShort((short) 1);                   // color planes
            buf.putShort((short) 32);                  // bits per pixel
            buf.putInt(frames.get(i).length);          // data size
            buf.putInt(offset);                        // data offset
            offset += frames.get(i).length;
        }
        for (byte[] f : frames) buf.put(f);
        byte[] bytes = buf.array();
        siteIconVariants.put(key, bytes);
        return bytes;
    }

    /**
     * 站点图标统一出口：/favicon.ico、/favicon.png、/favicon-32.png、/apple-touch-icon.png、
     * /icon-192.png、/icon-512.png 都从后台设置的那张图标生成。
     *
     * @return true 表示已处理（调用方直接 return），false 表示没上传过图标、继续走静态资源
     */
    private boolean serveSiteIcon(HttpExchange exchange, String path) throws IOException {
        int size;
        String contentType;
        switch (path) {
            case "/favicon.ico" -> { size = 0; contentType = "image/x-icon"; }
            case "/favicon.png" -> { size = -1; contentType = "image/png"; }
            case "/favicon-32.png" -> { size = 32; contentType = "image/png"; }
            case "/apple-touch-icon.png" -> { size = 180; contentType = "image/png"; }
            case "/icon-192.png" -> { size = 192; contentType = "image/png"; }
            case "/icon-512.png" -> { size = 512; contentType = "image/png"; }
            default -> { return false; }
        }
        byte[] src = siteIconSource();
        if (src == null) return false;   // 没自定义图标 → 用 jar 里打包的默认图标
        byte[] bytes;
        if (size == 0) bytes = siteIconIco(src);
        else if (size == -1) bytes = src;
        else bytes = siteIconPng(src, size);
        if (bytes == null) return false;
        String etag = '"' + Integer.toHexString(java.util.Arrays.hashCode(bytes)) + '"';
        exchange.getResponseHeaders().add("Cache-Control", "public, max-age=300");
        exchange.getResponseHeaders().add("ETag", etag);
        if (etag.equals(exchange.getRequestHeaders().getFirst("If-None-Match"))) {
            exchange.sendResponseHeaders(304, -1);
            exchange.close();
            return true;
        }
        sendBinaryResponse(exchange, 200, bytes, contentType);
        return true;
    }

    private void handleFavicon(HttpExchange exchange) throws IOException {
        Path faviconFile = DATA_DIR.resolve("favicon.png");
        if (Files.exists(faviconFile)) {
            byte[] bytes = Files.readAllBytes(faviconFile);
            exchange.getResponseHeaders().add("Content-Type", "image/png");
            exchange.getResponseHeaders().add("Cache-Control", "no-cache, must-revalidate");
            sendBinaryResponse(exchange, 200, bytes, "image/png");
        } else {
            // Try to load default favicon from classpath
            InputStream is = getClass().getResourceAsStream("/assets/xingyuebot/web/favicon.png");
            if (is != null) {
                byte[] bytes = is.readAllBytes();
                exchange.getResponseHeaders().add("Content-Type", "image/png");
                sendBinaryResponse(exchange, 200, bytes, "image/png");
            } else {
                sendResponse(exchange, 404, "Not Found");
            }
        }
    }

    private void handleBgImage(HttpExchange exchange) throws IOException {
        String query = exchange.getRequestURI().getQuery();
        String type = "desktop";
        if (query != null && query.contains("type=mobile")) {
            type = "mobile";
        }

        Path bgFile = BG_DIR.resolve("bg_" + type + ".png");
        if (Files.exists(bgFile)) {
            byte[] bytes = Files.readAllBytes(bgFile);
            exchange.getResponseHeaders().add("Cache-Control", "no-cache, must-revalidate");
            sendBinaryResponse(exchange, 200, bytes, "image/png");
        } else {
            // Return a 1x1 transparent PNG as fallback
            String fallback = "data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg==";
            byte[] fallbackBytes = Base64.getDecoder().decode(fallback.substring(fallback.indexOf(",") + 1));
            sendBinaryResponse(exchange, 200, fallbackBytes, "image/png");
        }
    }

    /**
     * 拒绝内网 / 回环 / 链路本地 / 保留地址。
     * /motd-ping 是公开接口（首页“查服”），不挡的话任何人都能拿它当内网端口扫描器，
     * 顺便还能打到云主机的 169.254.169.254 元数据服务。
     */
    private static boolean isBlockedTarget(java.net.InetAddress a) {
        if (a == null) return true;
        if (a.isAnyLocalAddress() || a.isLoopbackAddress() || a.isLinkLocalAddress()
                || a.isSiteLocalAddress() || a.isMulticastAddress()) return true;
        byte[] b = a.getAddress();
        if (b.length == 4) {
            int b0 = b[0] & 0xFF, b1 = b[1] & 0xFF;
            if (b0 == 0 || b0 == 10 || b0 == 127 || b0 >= 224) return true;
            if (b0 == 169 && b1 == 254) return true;                 // 链路本地 / 云元数据
            if (b0 == 100 && b1 >= 64 && b1 <= 127) return true;     // CGNAT
            if (b0 == 172 && b1 >= 16 && b1 <= 31) return true;
            if (b0 == 192 && b1 == 168) return true;
            if (b0 == 192 && b1 == 0) return true;
            if (b0 == 198 && (b1 == 18 || b1 == 19)) return true;
        } else if (b.length == 16) {
            if ((b[0] & 0xFE) == 0xFC) return true;                  // fc00::/7
        }
        return false;
    }

    public static String pingMotdServer(String address) {
        try {
            String host = address;
            int port = 25565;
            if (address.contains(":")) {
                host = address.split(":")[0];
                try { port = Integer.parseInt(address.split(":")[1]); }
                catch (NumberFormatException e) { return "{\"online\":false,\"error\":\"端口非法\"}"; }
            }
            if (host == null || host.isEmpty() || host.length() > 253) {
                return "{\"online\":false,\"error\":\"地址非法\"}";
            }
            if (port < 1 || port > 65535) {
                return "{\"online\":false,\"error\":\"端口非法\"}";
            }
            java.net.InetAddress[] addrs;
            try {
                addrs = java.net.InetAddress.getAllByName(host);
            } catch (Exception e) {
                return "{\"online\":false,\"error\":\"无法解析该域名\"}";
            }
            for (java.net.InetAddress a : addrs) {
                if (isBlockedTarget(a)) {
                    return "{\"online\":false,\"error\":\"不允许查询内网或保留地址\"}";
                }
            }

            try (Socket socket = new Socket()) {
                // 连已校验过的 IP，避免 DNS 二次解析被 rebinding 绕过
                socket.connect(new InetSocketAddress(addrs[0], port), 5000);
                socket.setSoTimeout(5000);
                DataInputStream in = new DataInputStream(socket.getInputStream());
                DataOutputStream out = new DataOutputStream(socket.getOutputStream());

                // 1. Handshake packet (Packet ID 0x00)
                ByteArrayOutputStream handshakeBuf = new ByteArrayOutputStream();
                DataOutputStream handshake = new DataOutputStream(handshakeBuf);
                writeVarInt(handshake, -1);
                writeString(handshake, host);
                handshake.writeShort(port);
                writeVarInt(handshake, 1);
                handshake.flush();
                sendPacket(out, 0x00, handshakeBuf.toByteArray());

                // 2. Request packet
                sendPacket(out, 0x00, new byte[0]);

                // 3. Read Response
                int packetLen = readVarInt(in);
                int packetId = readVarInt(in);
                if (packetId != 0x00) {
                    return "{\"online\":false,\"error\":\"unexpected packet id: " + packetId + "\"}";
                }
                String responseJson = readString(in);

                JsonObject sr = JsonParser.parseString(responseJson).getAsJsonObject();
                JsonObject result = new JsonObject();
                result.addProperty("online", true);

                if (sr.has("version")) {
                    JsonObject v = sr.getAsJsonObject("version");
                    result.addProperty("version", v.get("name").getAsString());
                }

                if (sr.has("players")) {
                    JsonObject p = sr.getAsJsonObject("players");
                    JsonObject players = new JsonObject();
                    players.addProperty("online", p.get("online").getAsInt());
                    players.addProperty("max", p.get("max").getAsInt());
                    if (p.has("sample")) {
                        JsonArray list = new JsonArray();
                        for (var sample : p.getAsJsonArray("sample")) {
                            JsonObject s = sample.getAsJsonObject();
                            JsonObject player = new JsonObject();
                            player.addProperty("name", s.get("name").getAsString());
                            player.addProperty("id", s.get("id").getAsString());
                            list.add(player);
                        }
                        players.add("list", list);
                    }
                    result.add("players", players);
                }

                // MOTD - also include clean text for QQ display
                if (sr.has("description")) {
                    JsonObject motd = new JsonObject();
                    JsonArray html = new JsonArray();
                    JsonArray clean = new JsonArray();
                    String rawText = parseMotdComponent(sr.get("description"));
                    html.add(rawText);
                    clean.add(rawText.replaceAll("<[^>]+>", ""));
                    motd.add("html", html);
                    motd.add("clean", clean);
                    result.add("motd", motd);
                }

                if (sr.has("favicon")) {
                    result.addProperty("icon", sr.get("favicon").getAsString());
                }

                return result.toString();
            }
        } catch (Exception e) {
            // 公开接口，别把内部异常细节（类名/路径/堆栈）回给调用方
            XingyueBot.LOGGER.debug("motd ping failed for {}: {}", address, e.toString());
            return "{\"online\":false,\"error\":\"查询失败\"}";
        }
    }

    private String handleMotdPing(String body) {
        JsonObject json = JsonParser.parseString(body).getAsJsonObject();
        String address = json.get("address").getAsString();
        return pingMotdServer(address);
    }

    private static String parseMotdComponent(Object comp) {
        return parseMotdComponent(comp, null, false, false, false, false, false);
    }

    /** 递归解析 MOTD 组件，支持颜色/格式继承与 § 颜色代码。
     *  @param inheritColor 继承的父级颜色（null 表示未指定）
     *  @param inheritBold  继承的父级加粗
     *  @param inheritObf   继承的父级混淆
     */
    private static String parseMotdComponent(Object comp, String inheritColor, boolean inheritBold, boolean inheritObf,
                                             boolean inheritItalic, boolean inheritUnderline, boolean inheritStrike) {
        if (comp instanceof com.google.gson.JsonObject obj) {
            StringBuilder sb = new StringBuilder();
            String color = obj.has("color") ? normalizeColor(obj.get("color").getAsString()) : inheritColor;
            boolean bold = obj.has("bold") ? obj.get("bold").getAsBoolean() : inheritBold;
            boolean italic = obj.has("italic") ? obj.get("italic").getAsBoolean() : inheritItalic;
            boolean underline = obj.has("underline") ? obj.get("underline").getAsBoolean() : inheritUnderline;
            boolean strike = obj.has("strikethrough") ? obj.get("strikethrough").getAsBoolean() : inheritStrike;

            String text = obj.has("text") ? obj.get("text").getAsString() : "";
            sb.append(parseMcColorCodes(text, color, bold, italic, underline, strike));

            if (obj.has("extra")) {
                for (var e : obj.getAsJsonArray("extra")) {
                    sb.append(parseMotdComponent(e, color, bold, inheritObf, italic, underline, strike));
                }
            }
            return sb.toString();
        } else if (comp instanceof com.google.gson.JsonPrimitive jsonPrim) {
            String text = jsonPrim.getAsString();
            return parseMcColorCodes(text, inheritColor, inheritBold, inheritItalic, inheritUnderline, inheritStrike);
        } else if (comp instanceof com.google.gson.JsonArray arr) {
            StringBuilder sb = new StringBuilder();
            for (var e : arr) {
                sb.append(parseMotdComponent(e, inheritColor, inheritBold, inheritObf, inheritItalic, inheritUnderline, inheritStrike));
            }
            return sb.toString();
        }
        return "";
    }

    /** 把 MOTD 颜色值规范化为 CSS 十六进制：#xxx、命名色（white/red/gold...） */
    private static String normalizeColor(String color) {
        if (color == null || color.isEmpty()) return null;
        if (color.startsWith("#")) return color;
        if ("reset".equalsIgnoreCase(color) || "none".equalsIgnoreCase(color)) return null;
        String hex = mcColorToHex(color.toLowerCase());
        // 未知命名色（模组自定义）保持原值；空值回退白色
        return hex != null ? hex : ("".equals(color) ? null : color);
    }

    /** 解析字符串中的 Minecraft § 颜色代码（如 §a 绿色、§l 加粗），转为平铺 span（避免嵌套错乱）。 */
    private static String parseMcColorCodes(String text, String fallbackColor, boolean inheritBold) {
        return parseMcColorCodes(text, fallbackColor, inheritBold, false, false, false);
    }

    private static String parseMcColorCodes(String text, String fallbackColor, boolean inheritBold,
                                            boolean inheritItalic, boolean inheritUnderline, boolean inheritStrike) {
        if (text == null || text.isEmpty()) return "";
        String baseColor = (fallbackColor != null && !fallbackColor.isEmpty()) ? fallbackColor : "#FFFFFF";
        String curColor = baseColor;
        boolean bold = inheritBold, italic = inheritItalic, underline = inheritUnderline, strike = inheritStrike;
        StringBuilder out = new StringBuilder();
        StringBuilder seg = new StringBuilder();
        int i = 0;
        while (i < text.length()) {
            char c = text.charAt(i);
            if (c == '§' && i + 1 < text.length()) {
                char code = Character.toLowerCase(text.charAt(i + 1));
                i += 2;
                String hex = mcCodeToHex(code);
                if (hex != null) {
                    motdFlush(seg, curColor, bold, italic, underline, strike, out);
                    curColor = hex;
                    // 游戏机制：颜色代码会重置所有格式
                    bold = false; italic = false; underline = false; strike = false;
                    continue;
                }
                switch (code) {
                    case 'x' -> {
                        // §x§R§R§G§G§B§B：六组十六进制
                        if (i + 12 <= text.length()) {
                            StringBuilder hx = new StringBuilder("#");
                            int k = i;
                            boolean ok = true;
                            for (int n = 0; n < 6; n++) {
                                if (k + 1 >= text.length() || text.charAt(k) != '§' || Character.digit(text.charAt(k + 1), 16) < 0) {
                                    ok = false;
                                    break;
                                }
                                hx.append(Character.toUpperCase(text.charAt(k + 1)));
                                k += 2;
                            }
                            if (ok) {
                                motdFlush(seg, curColor, bold, italic, underline, strike, out);
                                curColor = hx.toString();
                                bold = false; italic = false; underline = false; strike = false;
                                i = k;
                                continue;
                            }
                        }
                    }
                    case 'l' -> bold = true;
                    case 'o' -> italic = true;
                    case 'n' -> underline = true;
                    case 'm' -> strike = true;
                    case 'r' -> {
                        motdFlush(seg, curColor, bold, italic, underline, strike, out);
                        curColor = baseColor;
                        bold = inheritBold; italic = inheritItalic; underline = inheritUnderline; strike = inheritStrike;
                    }
                    default -> { /* 混淆码等无法静态模拟，忽略 */ }
                }
                continue;
            }
            seg.append(c);
            i++;
        }
        motdFlush(seg, curColor, bold, italic, underline, strike, out);
        return out.toString();
    }

    private static void motdFlush(StringBuilder seg, String color, boolean bold, boolean italic,
                                  boolean underline, boolean strike, StringBuilder out) {
        if (seg.length() == 0) return;
        String txt = escapeHtml(seg.toString()).replace("\n", "<br>");
        StringBuilder st = new StringBuilder("color:").append(color);
        if (bold) st.append(";font-weight:bold");
        if (italic) st.append(";font-style:italic");
        if (underline || strike) {
            st.append(";text-decoration:");
            if (underline) st.append(" underline");
            if (strike) st.append(" line-through");
        }
        out.append("<span style=\"").append(st).append("\">").append(txt).append("</span>");
        seg.setLength(0);
    }

    /** Minecraft § 颜色代码 → 十六进制 */
    private static String mcCodeToHex(char code) {
        return switch (code) {
            case '0' -> "#000000"; case '1' -> "#0000AA"; case '2' -> "#00AA00"; case '3' -> "#00AAAA";
            case '4' -> "#AA0000"; case '5' -> "#AA00AA"; case '6' -> "#FFAA00"; case '7' -> "#AAAAAA";
            case '8' -> "#555555"; case '9' -> "#5555FF"; case 'a' -> "#55FF55"; case 'b' -> "#55FFFF";
            case 'c' -> "#FF5555"; case 'd' -> "#FF55FF"; case 'e' -> "#FFFF55"; case 'f' -> "#FFFFFF";
            default -> null;
        };
    }

    private static String mcColorToHex(String name) {
        return switch (name) {
            case "black" -> "#000000"; case "dark_blue" -> "#0000AA"; case "dark_green" -> "#00AA00";
            case "dark_aqua" -> "#00AAAA"; case "dark_red" -> "#AA0000"; case "dark_purple" -> "#AA00AA";
            case "gold" -> "#FFAA00"; case "gray" -> "#AAAAAA"; case "dark_gray" -> "#555555";
            case "blue" -> "#5555FF"; case "green" -> "#55FF55"; case "aqua" -> "#55FFFF";
            case "red" -> "#FF5555"; case "light_purple" -> "#FF55FF"; case "yellow" -> "#FFFF55";
            case "white" -> "#FFFFFF"; default -> null;
        };
    }

    private static String escapeHtml(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }

    /**
     * 站点名：取「主页布局设置」里左上角标题（landing.title），
     * 供分享页页脚等公开页面复用，保证改名后各处显示一致。
     */
    private static String siteTitle() {
        try {
            JsonObject landing = JsonParser.parseString(loadLandingJson()).getAsJsonObject();
            return nonEmpty(field(landing, "title"), field(landing, "adminTitle"), "星玥未眠");
        } catch (Exception ignored) {}
        return "星玥未眠";
    }

    // Minecraft protocol helpers
    private static void sendPacket(DataOutputStream out, int packetId, byte[] data) throws IOException {
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        DataOutputStream dos = new DataOutputStream(buf);
        writeVarInt(dos, packetId);
        dos.write(data);
        dos.flush();
        byte[] packetData = buf.toByteArray();
        writeVarInt(out, packetData.length);
        out.write(packetData);
        out.flush();
    }

    private static void writeVarInt(DataOutputStream out, int value) throws IOException {
        while (true) {
            if ((value & 0xFFFFFF80) == 0) {
                out.writeByte(value);
                return;
            }
            out.writeByte(value & 0x7F | 0x80);
            value >>>= 7;
        }
    }

    private static int readVarInt(DataInputStream in) throws IOException {
        int result = 0;
        int shift = 0;
        while (true) {
            int b = in.readByte();
            result |= (b & 0x7F) << shift;
            if ((b & 0x80) == 0) return result;
            shift += 7;
            if (shift >= 32) throw new IOException("VarInt too big");
        }
    }

    private static void writeString(DataOutputStream out, String s) throws IOException {
        byte[] bytes = s.getBytes(StandardCharsets.UTF_8);
        writeVarInt(out, bytes.length);
        out.write(bytes);
    }

    private static String readString(DataInputStream in) throws IOException {
        int len = readVarInt(in);
        byte[] bytes = new byte[len];
        in.readFully(bytes);
        return new String(bytes, StandardCharsets.UTF_8);
    }

    private void handleBlogPage(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getPath();
        // 支持 /blog、/blog/、/blog/{id}（文章页）三种形态；/blog-image/ 等仍交给 handleStatic
        int postId = 0;
        if (path.equals("/blog") || path.equals("/blog/")) {
            String q = exchange.getRequestURI().getQuery();
            if (q != null) {
                for (String kv : q.split("&")) {
                    if (kv.startsWith("id=")) {
                        try {
                            postId = Integer.parseInt(java.net.URLDecoder.decode(kv.substring(3), StandardCharsets.UTF_8));
                        } catch (NumberFormatException ignored) {}
                        break;
                    }
                }
            }
        } else if (path.startsWith("/blog/") && path.length() > 6) {
            String rest = path.substring(6);
            if (!rest.matches("\\d{1,10}")) {
                handleStatic(exchange);
                return;
            }
            try {
                postId = Integer.parseInt(rest);
            } catch (NumberFormatException ignored) {}
        } else {
            handleStatic(exchange);
            return;
        }
        InputStream is = getClass().getResourceAsStream("/assets/xingyuebot/web/blog.html");
        if (is == null) {
            sendResponse(exchange, 404, "Not Found");
            return;
        }
        byte[] bytes = is.readAllBytes();
        String content = new String(bytes, StandardCharsets.UTF_8);
        String baseUrl = getBaseUrl(exchange);
        BlogStore.BlogPost post = postId > 0 ? BlogStore.getPost(postId) : null;
        // /blog/{id} 是文章详情页：文章不存在时必须返回真 404，不能返回 200 的空列表页（软 404 会污染索引）
        if (post == null && path.startsWith("/blog/")) {
            send404Page(exchange);
            return;
        }
        // 与首页一致：按后台 SEO 设置注入标题 / 描述 / 关键词 / og / JSON-LD，
        // 否则模板里写死的「星玥未眠 - 博客」会一直顶掉后台配置
        if (post == null) {
            content = injectSeo(content, baseUrl, "/blog");
            // 服务端先输出最近文章的链接列表：爬虫不执行 JS，也能顺着链接抓到每篇文章
            try {
                List<BlogStore.BlogPost> recent = new ArrayList<>(BlogStore.getAllPosts());
                recent.sort((a, b) -> String.valueOf(b.createdAt).compareTo(String.valueOf(a.createdAt)));
                if (recent.size() > 30) recent = recent.subList(0, 30);
                if (!recent.isEmpty()) {
                    StringBuilder lb = new StringBuilder();
                    lb.append("\n<section id=\"seoPostList\" style=\"max-width:820px;margin:0 auto 24px;padding:0 20px;line-height:1.9\">");
                    lb.append("<h2 style=\"font-size:16px;margin:0 0 10px\">最新文章</h2><ul style=\"margin:0;padding-left:20px;font-size:14px\">");
                    for (BlogStore.BlogPost rp : recent) {
                        lb.append("<li><a href=\"/blog/").append(rp.id).append("\">").append(escapeHtml(rp.title)).append("</a>");
                        String d = isoDate(rp.createdAt);
                        if (!d.isEmpty()) lb.append(" <span style=\"color:#999;font-size:12px\">").append(escapeHtml(d)).append("</span>");
                        lb.append("</li>");
                    }
                    lb.append("</ul></section>\n");
                    content = content.replace("</body>", lb + "</body>");
                }
            } catch (Exception ignored) {}
        } else {
            JsonObject landing = loadLandingObj();
            String site = nonEmpty(field(landing, "title"), field(landing, "adminTitle"), "星玥未眠");
            String plain = post.content == null ? "" : post.content.replaceAll("<[^>]+>", " ").replaceAll("\\s+", " ").trim();
            String desc = nonEmpty(post.summary, plain.length() > 150 ? plain.substring(0, 150) : plain, post.title);
            String pagePath = "/blog/" + post.id;
            String pageUrl = (baseUrl.isEmpty() ? "" : baseUrl) + pagePath;
            // 文章封面：优先用缩略图，绝对地址直接透传，相对路径补全域名
            String cover = "";
            String thumb = nonEmpty(post.thumbnail);
            if (!thumb.isEmpty()) {
                if (thumb.startsWith("http://") || thumb.startsWith("https://")) cover = thumb;
                else cover = baseUrl + (thumb.startsWith("/") ? thumb : "/" + thumb);
            }
            String articleLd = "\n<script type=\"application/ld+json\">{\"@context\":\"https://schema.org\",\"@type\":\"Article\""
                    + ",\"headline\":\"" + jsonEsc(post.title) + "\""
                    + ",\"description\":\"" + jsonEsc(desc) + "\""
                    + ",\"author\":{\"@type\":\"Person\",\"name\":\"" + jsonEsc(nonEmpty(post.author, site)) + "\"}"
                    + ",\"publisher\":{\"@type\":\"Organization\",\"name\":\"" + jsonEsc(site) + "\"}"
                    + ",\"datePublished\":\"" + jsonEsc(isoDate(post.createdAt)) + "\""
                    + ",\"dateModified\":\"" + jsonEsc(isoDate(nonEmpty(post.updatedAt, post.createdAt))) + "\""
                    + ",\"mainEntityOfPage\":\"" + jsonEsc(pageUrl) + "\""
                    + ",\"image\":\"" + jsonEsc(nonEmpty(cover, baseUrl + "/favicon.png")) + "\"}</script>";
            content = applySeo(content, baseUrl, pagePath,
                    post.title + " - " + site,
                    desc, site, field(landing, "keywords"), articleLd, cover);
            // 文章页的 og:type 应为 article，分享卡片才会显示作者/时间
            content = setMetaTag(content, "property", "og:type", "article");
            // 让前端知道当前文章 id（/blog/{id} 这种路径前端读不到 query 参数）
            content = content.replace("</head>", "<script>window.__BLOG_POST_ID__=" + post.id + ";</script>\n</head>");
            // 服务端输出一份可被爬虫直接读到的正文；前端渲染完成后会自行移除
            String crumb = escapeHtml(post.title);
            String article = "\n<article id=\"seoArticle\" style=\"max-width:820px;margin:24px auto;padding:0 20px;line-height:1.85\">"
                    + "<h1 style=\"font-size:26px;margin:0 0 12px\">" + crumb + "</h1>"
                    + "<p style=\"color:#888;font-size:13px;margin:0 0 20px\">"
                    + escapeHtml(nonEmpty(post.author, "")) + " · " + escapeHtml(isoDate(post.createdAt)) + "</p>"
                    + "<div class=\"seo-article-body\">" + (post.content == null ? "" : post.content) + "</div>"
                    + "</article>\n";
            content = content.replace("</body>", article + "</body>");
        }
        exchange.getResponseHeaders().add("Content-Type", "text/html; charset=utf-8");
        sendResponse(exchange, 200, content);
    }

    /** landing.json 解析成对象，失败（或文件不存在）返回 null。 */
    private static JsonObject loadLandingObj() {
        try {
            return JsonParser.parseString(loadLandingJson()).getAsJsonObject();
        } catch (Exception e) {
            return null;
        }
    }

    /** 安全取 landing 里的字符串字段。 */
    private static String field(JsonObject o, String key) {
        try {
            if (o != null && o.has(key) && !o.get(key).isJsonNull()) return o.get(key).getAsString();
        } catch (Exception ignored) {}
        return "";
    }

    /** 返回第一个非空字符串。 */
    private static String nonEmpty(String... values) {
        for (String v : values) if (v != null && !v.trim().isEmpty()) return v.trim();
        return "";
    }

    /**
     * 把博客里的时间（"yyyy-MM-dd HH:mm:ss" / "yyyy-MM-dd" / ISO-8601）统一成 sitemap 与 JSON-LD
     * 都能接受的 yyyy-MM-dd；解析不了就原样返回。
     */
    private static String isoDate(String raw) {
        if (raw == null || raw.trim().isEmpty()) return "";
        String s = raw.trim().replace('T', ' ');
        if (s.length() >= 10 && s.matches("\\d{4}-\\d{2}-\\d{2}.*")) return s.substring(0, 10);
        if (s.length() >= 10 && s.matches("\\d{4}/\\d{2}/\\d{2}.*")) return s.substring(0, 10).replace('/', '-');
        return s;
    }

    /** robots.txt：允许抓取，并指向 sitemap（爬虫发现新文章的主要入口）。 */
    private void handleRobots(HttpExchange exchange) throws IOException {
        String base = getBaseUrl(exchange);
        String body = "User-agent: *\n"
                + "Allow: /\n"
                + "Disallow: /admin\n"
                + "Disallow: /admin-panel\n"
                + "Disallow: /api/\n"
                + "Disallow: /launcher-settings\n"
                + "Disallow: /blog-settings\n"
                + "Disallow: /image-host-settings\n"
                + "Disallow: /file-library-settings\n"
                + "Disallow: /file-library-shares\n"
                + "Disallow: /mcskin-settings\n"
                + "Disallow: /profile\n"
                + "Disallow: /user\n"
                + "Disallow: /messages\n"
                + "Disallow: /follow\n"
                + "Disallow: /s/\n"
                + "\n"
                + "Sitemap: " + base + "/sitemap.xml\n";
        exchange.getResponseHeaders().add("Content-Type", "text/plain; charset=utf-8");
        exchange.getResponseHeaders().add("Cache-Control", "public, max-age=3600");
        sendResponse(exchange, 200, body);
    }

    /** sitemap.xml：首页 + 各功能页 + 全部博客文章，带 lastmod。 */
    private void handleSitemap(HttpExchange exchange) throws IOException {
        String base = getBaseUrl(exchange);
        StringBuilder sb = new StringBuilder(4096);
        sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n");
        sb.append("<urlset xmlns=\"http://www.sitemaps.org/schemas/sitemap/0.9\">\n");
        String[] pages = {"/", "/launcher", "/blog", "/discover", "/files", "/image-hosting", "/mcskin"};
        String today = java.time.LocalDate.now().toString();
        for (String p : pages) {
            sb.append("  <url><loc>").append(xmlEsc(base + p)).append("</loc>")
              .append("<lastmod>").append(today).append("</lastmod>")
              .append("<changefreq>").append(p.equals("/") ? "daily" : "weekly").append("</changefreq>")
              .append("<priority>").append(p.equals("/") ? "1.0" : "0.8").append("</priority></url>\n");
        }
        try {
            List<BlogStore.BlogPost> posts = new ArrayList<>(BlogStore.getAllPosts());
            posts.sort((a, b) -> String.valueOf(b.createdAt).compareTo(String.valueOf(a.createdAt)));
            for (BlogStore.BlogPost p : posts) {
                String lastmod = isoDate(nonEmpty(p.updatedAt, p.createdAt));
                sb.append("  <url><loc>").append(xmlEsc(base + "/blog/" + p.id)).append("</loc>");
                if (!lastmod.isEmpty()) sb.append("<lastmod>").append(lastmod).append("</lastmod>");
                sb.append("<changefreq>monthly</changefreq><priority>0.6</priority></url>\n");
            }
        } catch (Exception ignored) {}
        sb.append("</urlset>\n");
        exchange.getResponseHeaders().add("Content-Type", "application/xml; charset=utf-8");
        exchange.getResponseHeaders().add("Cache-Control", "public, max-age=600");
        sendResponse(exchange, 200, sb.toString());
    }

    /** XML 文本转义（sitemap 用）。 */
    private static String xmlEsc(String s) {
        if (s == null) return "";
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;").replace("'", "&apos;");
    }

    /** 启动器下载页：标题/描述按「XingYue Launcher」定制，并输出 SoftwareApplication 结构化数据。 */
    private void handleLauncherPage(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getPath();
        if (!path.equals("/launcher") && !path.equals("/launcher/")) {
            handleStatic(exchange);
            return;
        }
        InputStream is = getClass().getResourceAsStream("/assets/xingyuebot/web/launcher.html");
        if (is == null) {
            handleStatic(exchange);
            return;
        }
        String content = new String(is.readAllBytes(), StandardCharsets.UTF_8);
        String baseUrl = getBaseUrl(exchange);
        JsonObject landing = loadLandingObj();
        String site = nonEmpty(field(landing, "title"), field(landing, "adminTitle"), "星玥未眠");
        JsonObject cfg = getLauncherConfig(landing);
        String version = nonEmpty(cfgStr(cfg, "version"), "1.0.0");
        String downloadUrl = cfgStr(cfg, "downloadUrl").trim();
        String title = nonEmpty(cfgStr(cfg, "pageTitle"),
                "XingYue Launcher - " + site + " Minecraft 启动器 下载");
        String desc = nonEmpty(cfgStr(cfg, "metaDesc"), cfgStr(cfg, "desc"),
                "XingYue Launcher 是" + site + "服务器的官方 Minecraft 启动器，支持一键安装整合包、自动更新、模组管理，"
                        + "免费下载 Windows 版，登录即可进入服务器。");
        String ld = "\n<script type=\"application/ld+json\">{\"@context\":\"https://schema.org\",\"@type\":\"SoftwareApplication\""
                + ",\"name\":\"XingYue Launcher\""
                + ",\"applicationCategory\":\"GameApplication\""
                + ",\"operatingSystem\":\"Windows 10, Windows 11\""
                + ",\"softwareVersion\":\"" + jsonEsc(version) + "\""
                + ",\"description\":\"" + jsonEsc(desc) + "\""
                + ",\"url\":\"" + jsonEsc(baseUrl + "/launcher") + "\""
                + ",\"downloadUrl\":\"" + jsonEsc(downloadUrl.isEmpty() ? baseUrl + "/launcher" : downloadUrl) + "\""
                + ",\"image\":\"" + jsonEsc(baseUrl + "/favicon.png") + "\""
                + ",\"offers\":{\"@type\":\"Offer\",\"price\":\"0\",\"priceCurrency\":\"CNY\",\"availability\":\"https://schema.org/InStock\"}"
                + ",\"publisher\":{\"@type\":\"Organization\",\"name\":\"" + jsonEsc(site) + "\",\"url\":\"" + jsonEsc(baseUrl + "/") + "\"}"
                + "}</script>";
        content = renderLauncherPage(content, cfg, site);
        content = applySeo(content, baseUrl, "/launcher", title, desc, site, cfgStr(cfg, "keywords"), ld);
        exchange.getResponseHeaders().add("Content-Type", "text/html; charset=utf-8");
        sendResponse(exchange, 200, content);
    }

    /** 把后台配置渲染进启动器页模板（launcher.html 里的 {{占位符}} 与 <!--SEC:xx--> 区块标记）。 */
    private String renderLauncherPage(String tpl, JsonObject cfg, String site) {
        String c = tpl;
        String downloadUrl = cfgStr(cfg, "downloadUrl").trim();
        boolean hasDl = !downloadUrl.isEmpty();
        String features = launcherCards(cfgArr(cfg, "features"));
        String steps = launcherSteps(cfgArr(cfg, "steps"));
        String specs = launcherSpecs(cfgArr(cfg, "specs"));
        String faq = launcherFaq(cfgArr(cfg, "faq"));
        String changelog = cfgStr(cfg, "changelog").trim();

        // 区块显隐：手动关闭、或者内容为空时整块不输出
        if (!cfgBool(cfg, "showFeatures") || features.isEmpty()) c = hideLauncherSection(c, "features");
        if (!cfgBool(cfg, "showSteps") || steps.isEmpty()) c = hideLauncherSection(c, "steps");
        if (!cfgBool(cfg, "showSpecs") || specs.isEmpty()) c = hideLauncherSection(c, "specs");
        if (!cfgBool(cfg, "showChangelog")) c = hideLauncherSection(c, "changelog");
        if (!cfgBool(cfg, "showFaq") || faq.isEmpty()) c = hideLauncherSection(c, "faq");
        c = clrLauncherSection(c);

        String sha = cfgStr(cfg, "sha256").trim();
        String shaRow = sha.isEmpty() ? "" :
                "<span>SHA256 <code>" + escapeHtml(sha) + "</code></span>";
        String dlText = hasDl
                ? nonEmpty(cfgStr(cfg, "downloadText"), "下载")
                : nonEmpty(cfgStr(cfg, "downloadTextEmpty"), "下载地址配置中");
        String dlAttrs = hasDl ? "href=\"" + escapeHtml(downloadUrl) + "\" target=\"_blank\" rel=\"noopener\"" : "href=\"#\" aria-disabled=\"true\"";
        String logBody = changelog.isEmpty()
                ? "<pre class=\"empty\">暂无更新日志，可在「启动器下载页设置」里填写。</pre>"
                : "<pre>" + htmlMultiline(changelog) + "</pre>";

        c = c.replace("{{NAV_TITLE}}", escapeHtml(nonEmpty(cfgStr(cfg, "navTitle"), "发布页")));
        c = c.replace("{{SITE}}", escapeHtml(site));
        c = c.replace("{{BADGE}}", escapeHtml(cfgStr(cfg, "badge")));
        c = c.replace("{{TITLE_TOP}}", escapeHtml(cfgStr(cfg, "titleTop")));
        c = c.replace("{{TITLE_MAIN}}", escapeHtml(cfgStr(cfg, "titleMain")));
        c = c.replace("{{DESC}}", htmlMultiline(cfgStr(cfg, "desc")));
        c = c.replace("{{DL_TEXT}}", escapeHtml(dlText));
        c = c.replace("{{DL_ATTRS}}", dlAttrs);
        c = c.replace("{{DL_DISABLED}}", hasDl ? "" : " disabled");
        c = c.replace("{{CL_TEXT}}", escapeHtml(nonEmpty(cfgStr(cfg, "changelogBtn"), "更新日志")));
        c = c.replace("{{VERSION}}", escapeHtml(nonEmpty(cfgStr(cfg, "version"), "1.0.0")));
        c = c.replace("{{PLATFORM}}", escapeHtml(cfgStr(cfg, "platform")));
        c = c.replace("{{SHA_ROW}}", shaRow);
        c = c.replace("{{FEATURES_TITLE}}", escapeHtml(cfgStr(cfg, "featuresTitle")));
        c = c.replace("{{FEATURES_SUB}}", escapeHtml(cfgStr(cfg, "featuresSub")));
        c = c.replace("{{FEATURES_ITEMS}}", features);
        c = c.replace("{{STEPS_TITLE}}", escapeHtml(cfgStr(cfg, "stepsTitle")));
        c = c.replace("{{STEPS_SUB}}", escapeHtml(cfgStr(cfg, "stepsSub")));
        c = c.replace("{{STEPS_ITEMS}}", steps);
        c = c.replace("{{SPECS_TITLE}}", escapeHtml(cfgStr(cfg, "specsTitle")));
        c = c.replace("{{SPECS_SUB}}", escapeHtml(cfgStr(cfg, "specsSub")));
        c = c.replace("{{SPECS_ITEMS}}", specs);
        c = c.replace("{{LOG_TITLE}}", escapeHtml(cfgStr(cfg, "changelogTitle")));
        c = c.replace("{{LOG_SUB}}", escapeHtml(cfgStr(cfg, "changelogSub")));
        c = c.replace("{{LOG_BODY}}", logBody);
        c = c.replace("{{FAQ_TITLE}}", escapeHtml(cfgStr(cfg, "faqTitle")));
        c = c.replace("{{FAQ_SUB}}", escapeHtml(cfgStr(cfg, "faqSub")));
        c = c.replace("{{FAQ_ITEMS}}", faq);
        c = c.replace("{{FOOT_NOTE}}", escapeHtml(cfgStr(cfg, "footerNote")));
        return c;
    }

    /** GET /api/launcher/config：返回合并默认值后的启动器页配置，供 /launcher-settings 编辑用。 */
    private String handleGetLauncherConfig() {
        JsonObject landing = JsonParser.parseString(loadLandingJson()).getAsJsonObject();
        return getLauncherConfig(landing).toString();
    }

    /** GET /launcher-settings：启动器下载页的独立编辑页（前端做角色校验）。 */
    private void handleLauncherSettingsPage(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getPath();
        if (!path.equals("/launcher-settings") && !path.equals("/launcher-settings/")) {
            handleStatic(exchange);
            return;
        }
        InputStream is = getClass().getResourceAsStream("/assets/xingyuebot/web/launcher-settings.html");
        if (is == null) {
            sendResponse(exchange, 404, "Not Found");
            return;
        }
        String content = new String(is.readAllBytes(), StandardCharsets.UTF_8);
        String baseUrl = getBaseUrl(exchange);
        JsonObject landing = loadLandingObj();
        String site = nonEmpty(field(landing, "title"), field(landing, "adminTitle"), "星玥未眠");
        content = content.replace("{{SITE}}", escapeHtml(site));
        exchange.getResponseHeaders().add("Content-Type", "text/html; charset=utf-8");
        exchange.getResponseHeaders().add("X-Robots-Tag", "noindex, nofollow");
        sendResponse(exchange, 200, content);
    }

    private void handleAdminPage(HttpExchange exchange) throws IOException {
        // Check admin token from cookie/header
        String token = exchange.getRequestHeaders().getFirst("X-Auth-Token");
        if (token == null || !auth.validateToken(token)) {
            // Return 401 and redirect to landing page
            exchange.getResponseHeaders().add("Content-Type", "application/json; charset=utf-8");
            sendResponse(exchange, 401, "{\"error\":\"unauthorized\",\"redirect\":\"/\"}");
            return;
        }
        String username = auth.getUsernameByToken(token);
        if (username == null || !auth.isAdmin(username)) {
            sendResponse(exchange, 403, "{\"error\":\"forbidden\"}");
            return;
        }
        InputStream is = getClass().getResourceAsStream("/assets/xingyuebot/web/index.html");
        if (is != null) {
            byte[] bytes = is.readAllBytes();
            String content = new String(bytes, StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "text/html; charset=utf-8");
            sendResponse(exchange, 200, content);
        } else {
            sendResponse(exchange, 404, "Not Found");
        }
    }

    /** 后台管理面板 HTML 片段（已从 index.html 分离，需管理员 token，避免被搜索引擎收录）。 */
    private void handleAdminPanelFragment(HttpExchange exchange) throws IOException {
        String token = exchange.getRequestHeaders().getFirst("X-Auth-Token");
        String username = token != null ? auth.getUsernameByToken(token) : null;
        if (username == null || !auth.isAdmin(username)) {
            sendResponse(exchange, 401, "{\"error\":\"unauthorized\"}");
            return;
        }
        InputStream is = getClass().getResourceAsStream("/assets/xingyuebot/web/admin-panel.html");
        if (is != null) {
            byte[] bytes = is.readAllBytes();
            exchange.getResponseHeaders().add("Content-Type", "text/html; charset=utf-8");
            sendResponse(exchange, 200, new String(bytes, StandardCharsets.UTF_8));
        } else {
            sendResponse(exchange, 404, "Not Found");
        }
    }

    private void handleProfilePage(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getPath();
        // 只处理 /profile 精确路径，/profile-avatar/ 等交给 handleStatic
        if (!path.equals("/profile")) {
            handleStatic(exchange);
            return;
        }
        InputStream is = getClass().getResourceAsStream("/assets/xingyuebot/web/profile.html");
        if (is != null) {
            byte[] bytes = is.readAllBytes();
            String content = new String(bytes, StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("X-Robots-Tag", "noindex, nofollow");
            exchange.getResponseHeaders().add("Content-Type", "text/html; charset=utf-8");
            sendResponse(exchange, 200, content);
        } else {
            sendResponse(exchange, 404, "Not Found");
        }
    }

    private void handleUserPage(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getPath();
        if (!path.equals("/user")) { handleStatic(exchange); return; }
        InputStream is = getClass().getResourceAsStream("/assets/xingyuebot/web/user.html");
        if (is != null) {
            byte[] bytes = is.readAllBytes();
            String content = new String(bytes, StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("X-Robots-Tag", "noindex, nofollow");
            exchange.getResponseHeaders().add("Content-Type", "text/html; charset=utf-8");
            sendResponse(exchange, 200, content);
        } else {
            sendResponse(exchange, 404, "Not Found");
        }
    }

    private void handleFollowPage(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getPath();
        if (!path.equals("/follow") && !path.equals("/follow/")) {
            handleStatic(exchange);
            return;
        }
        InputStream is = getClass().getResourceAsStream("/assets/xingyuebot/web/follow.html");
        if (is != null) {
            byte[] bytes = is.readAllBytes();
            String content = new String(bytes, StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("X-Robots-Tag", "noindex, nofollow");
            exchange.getResponseHeaders().add("Content-Type", "text/html; charset=utf-8");
            sendResponse(exchange, 200, content);
        } else {
            sendResponse(exchange, 404, "Not Found");
        }
    }

    private void handleMessagesPage(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getPath();
        if (!path.equals("/messages") && !path.equals("/messages/")) {
            handleStatic(exchange);
            return;
        }
        InputStream is = getClass().getResourceAsStream("/assets/xingyuebot/web/messages.html");
        if (is != null) {
            byte[] bytes = is.readAllBytes();
            String content = new String(bytes, StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("X-Robots-Tag", "noindex, nofollow");
            exchange.getResponseHeaders().add("Content-Type", "text/html; charset=utf-8");
            sendResponse(exchange, 200, content);
        } else {
            sendResponse(exchange, 404, "Not Found");
        }
    }

    /** 普通内容页注入 SEO：标题/描述/关键词/canonical/og，站点名统一取 landing.title。 */
    private String applyPageSeo(HttpExchange exchange, String content, String pageTitle, String desc) {
        JsonObject landing = loadLandingObj();
        String site = nonEmpty(field(landing, "title"), field(landing, "adminTitle"), "星玥未眠");
        String title = nonEmpty(pageTitle, site);
        String d = nonEmpty(desc, field(landing, "metaDescription"), site + " - " + title);
        return applySeo(content, getBaseUrl(exchange), exchange.getRequestURI().getPath(), title, d, site,
                field(landing, "keywords"), "");
    }

    private void handleDiscoverPage(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getPath();
        if (!path.equals("/discover") && !path.equals("/discover/")) {
            handleStatic(exchange);
            return;
        }
        InputStream is = getClass().getResourceAsStream("/assets/xingyuebot/web/discover.html");
        if (is != null) {
            byte[] bytes = is.readAllBytes();
            String content = new String(bytes, StandardCharsets.UTF_8);
            JsonObject __l = loadLandingObj();
            String __site = nonEmpty(field(__l, "title"), field(__l, "adminTitle"), "星玥未眠");
            content = applyPageSeo(exchange, content, "发现 - " + __site, "发现服务器里的文章、图片与文件。");

            exchange.getResponseHeaders().add("Content-Type", "text/html; charset=utf-8");
            sendResponse(exchange, 200, content);
        } else {
            sendResponse(exchange, 404, "Not Found");
        }
    }

    private void handleImageHostingPage(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getPath();
        if (!path.equals("/image-hosting") && !path.equals("/image-hosting/")) {
            handleStatic(exchange);
            return;
        }
        InputStream is = getClass().getResourceAsStream("/assets/xingyuebot/web/image-hosting.html");
        if (is != null) {
            byte[] bytes = is.readAllBytes();
            String content = new String(bytes, StandardCharsets.UTF_8);
            JsonObject __l = loadLandingObj();
            String __site = nonEmpty(field(__l, "title"), field(__l, "adminTitle"), "星玥未眠");
            content = applyPageSeo(exchange, content, nonEmpty(field(__l, "imageHostPageTitle"), __site + " - 图床"), "图片上传与外链分享，支持 WebDAV 远程存储。");

            exchange.getResponseHeaders().add("Content-Type", "text/html; charset=utf-8");
            sendResponse(exchange, 200, content);
        } else {
            sendResponse(exchange, 404, "Not Found");
        }
    }

    private void handleFilesPage(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getPath();
        if (!path.equals("/files") && !path.equals("/files/")) {
            handleStatic(exchange);
            return;
        }
        InputStream is = getClass().getResourceAsStream("/assets/xingyuebot/web/files.html");
        if (is != null) {
            byte[] bytes = is.readAllBytes();
            String content = new String(bytes, StandardCharsets.UTF_8);
            JsonObject __l = loadLandingObj();
            String __site = nonEmpty(field(__l, "title"), field(__l, "adminTitle"), "星玥未眠");
            content = applyPageSeo(exchange, content, nonEmpty(field(__l, "fileLibraryPageTitle"), __site + " - 文件库"),
                    "上传、分享、在线预览文件，支持大文件与视频播放。");
            exchange.getResponseHeaders().add("Content-Type", "text/html; charset=utf-8");
            exchange.getResponseHeaders().add("Cache-Control", "no-cache, no-store, must-revalidate");
            sendResponse(exchange, 200, content);
        } else {
            sendResponse(exchange, 404, "Not Found");
        }
    }

    private void handleFileLibrarySettingsPage(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getPath();
        if (!path.equals("/file-library-settings") && !path.equals("/file-library-settings/")) {
            handleStatic(exchange);
            return;
        }
        InputStream is = getClass().getResourceAsStream("/assets/xingyuebot/web/file-library-settings.html");
        if (is != null) {
            byte[] bytes = is.readAllBytes();
            String content = new String(bytes, StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("X-Robots-Tag", "noindex, nofollow");
            exchange.getResponseHeaders().add("Content-Type", "text/html; charset=utf-8");
            exchange.getResponseHeaders().add("Cache-Control", "no-cache, no-store, must-revalidate");
            sendResponse(exchange, 200, content);
        } else {
            sendResponse(exchange, 404, "Not Found");
        }
    }

    private void handleFileLibrarySharesPage(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getPath();
        if (!path.equals("/file-library-shares") && !path.equals("/file-library-shares/")) { handleStatic(exchange); return; }
        InputStream is = getClass().getResourceAsStream("/assets/xingyuebot/web/file-library-shares.html");
        if (is == null) { sendResponse(exchange, 404, "Not Found"); return; }
        exchange.getResponseHeaders().add("X-Robots-Tag", "noindex, nofollow");
        exchange.getResponseHeaders().add("Content-Type", "text/html; charset=utf-8");
        sendResponse(exchange, 200, new String(is.readAllBytes(), StandardCharsets.UTF_8));
    }

    private void handleMcskinSettingsPage(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getPath();
        if (!path.equals("/mcskin-settings") && !path.equals("/mcskin-settings/")) {
            handleStatic(exchange);
            return;
        }
        InputStream is = getClass().getResourceAsStream("/assets/xingyuebot/web/mcskin-settings.html");
        if (is != null) {
            byte[] bytes = is.readAllBytes();
            String content = new String(bytes, StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("X-Robots-Tag", "noindex, nofollow");
            exchange.getResponseHeaders().add("Content-Type", "text/html; charset=utf-8");
            exchange.getResponseHeaders().add("Cache-Control", "no-cache, no-store, must-revalidate");
            sendResponse(exchange, 200, content);
        } else {
            sendResponse(exchange, 404, "Not Found");
        }
    }

    /** /s/ context 路由 → handleSharePage */
    /** 文件夹分享公开页 /f/{shareId}，以及 /f/{shareId}/file/{itemId} 单文件下载 */
    private void handleFolderSharePageCtx(HttpExchange exchange) throws IOException {
        try {
            if (rejectSharePasswordAttempt(exchange)) return;
            String path = exchange.getRequestURI().getPath();
            String rest = path.substring("/f/".length());
            if (rest.isEmpty() || rest.contains("..")) { send404(exchange); return; }
            String shareId = rest;
            String tail = "";
            int slash = rest.indexOf('/');
            if (slash >= 0) { shareId = rest.substring(0, slash); tail = rest.substring(slash + 1); }
            ImageHostStore.FolderShare sh = ImageHostStore.findFolderShare(shareId);
            if (sh == null) { sendShareMessage(exchange, 404, "分享不存在", "这个分享链接可能已经被删除。"); return; }
            if (sh.expireAt > 0 && sh.expireAt < System.currentTimeMillis()) {
                sendShareMessage(exchange, 410, "分享已过期", "这个分享链接已经失效。"); return;
            }
            java.util.Map<String, String> q = parseQuery(exchange);
            String pwd = q.get("password");
            if (sh.passwordHash != null) {
                if (pwd == null || !FileLibraryStore.verifyPassword(pwd, sh.passwordHash)) {
                    sendHtml(exchange, 200, folderSharePasswordPage(sh));
                    return;
                }
            }
            // 批量下载（全部打包成 zip）
            if (tail.equals("zip")) { sendShareZip(exchange, sh); return; }
            // 单文件下载
            if (tail.startsWith("file/")) {
                String itemId = tail.substring("file/".length());
                int dot = itemId.lastIndexOf('.');
                String cleanId = dot > 0 ? itemId.substring(0, dot) : itemId;
                if ("video".equals(sh.kind)) sendSharedVideo(exchange, sh, cleanId);
                else sendSharedImage(exchange, sh, cleanId);
                return;
            }
            ImageHostStore.bumpFolderShareView(sh.id);
            sendHtml(exchange, 200, folderSharePage(sh, pwd));
        } catch (Exception e) {
            XingyueBot.LOGGER.warn("folder share page error: {}", e.getMessage());
            sendResponse(exchange, 500, "internal error");
        }
    }

    private void sendHtml(HttpExchange exchange, int status, String html) throws IOException {
        byte[] data = html.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "text/html; charset=utf-8");
        exchange.getResponseHeaders().add("X-Robots-Tag", "noindex, nofollow");
        exchange.getResponseHeaders().add("Cache-Control", "no-cache");
        sendBinaryResponse(exchange, status, data, "text/html; charset=utf-8");
    }

    /** 图床文件夹分享里的单张图片 */
    private void sendSharedImage(HttpExchange exchange, ImageHostStore.FolderShare sh, String imageId) throws IOException {
        ImageHostStore.ImageEntry e = ImageHostStore.getById(imageId);
        if (e == null || e.folder == null) { send404(exchange); return; }
        List<String> _tree = new ArrayList<>();
        ImageHostStore.collectFolderTree(sh.folderId, _tree);
        if (!_tree.contains(e.folder)) { send404(exchange); return; }
        if ("tg".equals(e.storage) && e.tgId != null) {
            String u = ImageHostStore.getTgFileUrl(e.tgId);
            if (u != null) { exchange.getResponseHeaders().add("Location", u); exchange.sendResponseHeaders(302, -1); exchange.close(); return; }
        }
        byte[] data = ImageHostStore.readContent(e);
        if (data == null) { send404(exchange); return; }
        String ct = "image/png";
        String fn = e.filename.toLowerCase();
        if (fn.endsWith(".jpg") || fn.endsWith(".jpeg")) ct = "image/jpeg";
        else if (fn.endsWith(".gif")) ct = "image/gif";
        else if (fn.endsWith(".webp")) ct = "image/webp";
        exchange.getResponseHeaders().add("Cache-Control", "public, max-age=3600");
        sendBinaryResponse(exchange, 200, data, ct);
    }

    /** 视频文件夹分享里的单个视频（支持 Range，方便在线播放） */
    private void sendSharedVideo(HttpExchange exchange, ImageHostStore.FolderShare sh, String videoId) throws IOException {
        VideoEntry target = null;
        for (VideoEntry v : loadVideoIndex()) {
            if (v.id.equals(videoId)) { target = v; break; }
        }
        if (target == null || target.folder == null) { send404(exchange); return; }
        List<String> _vtree = new ArrayList<>();
        ImageHostStore.collectVideoFolderTree(sh.folderId, _vtree);
        if (!_vtree.contains(target.folder)) { send404(exchange); return; }
        if ("tg".equals(target.storage) && target.tgId != null) {
            String u = ImageHostStore.getTgFileUrl(target.tgId);
            if (u != null) { exchange.getResponseHeaders().add("Location", u); exchange.sendResponseHeaders(302, -1); exchange.close(); return; }
        }
        Path f = VIDEO_DIR.resolve(target.filename == null ? "" : target.filename);
        if (!Files.isRegularFile(f)) { send404(exchange); return; }
        long size = Files.size(f);
        String ct = "video/mp4";
        String fn = target.filename.toLowerCase();
        if (fn.endsWith(".webm")) ct = "video/webm";
        else if (fn.endsWith(".ogg")) ct = "video/ogg";
        String range = exchange.getRequestHeaders().getFirst("Range");
        exchange.getResponseHeaders().add("Accept-Ranges", "bytes");
        exchange.getResponseHeaders().add("Cache-Control", "public, max-age=3600");
        if (range != null && range.startsWith("bytes=")) {
            String spec = range.substring(6);
            int dash = spec.indexOf('-');
            long start = 0, end = size - 1;
            try {
                start = dash <= 0 ? 0 : Long.parseLong(spec.substring(0, dash));
                if (dash >= 0 && dash < spec.length() - 1) end = Long.parseLong(spec.substring(dash + 1));
            } catch (Exception ignored) {}
            if (start < 0) start = 0;
            if (end >= size) end = size - 1;
            if (start > end) { exchange.getResponseHeaders().add("Content-Range", "bytes */" + size); exchange.sendResponseHeaders(416, -1); exchange.close(); return; }
            byte[] chunk = new byte[(int) (end - start + 1)];
            try (java.io.RandomAccessFile raf = new java.io.RandomAccessFile(f.toFile(), "r")) {
                raf.seek(start);
                raf.readFully(chunk);
            }
            exchange.getResponseHeaders().add("Content-Range", "bytes " + start + "-" + end + "/" + size);
            exchange.getResponseHeaders().add("Content-Type", ct);
            exchange.sendResponseHeaders(206, chunk.length);
            try (OutputStream os = exchange.getResponseBody()) { os.write(chunk); }
        } else {
            exchange.getResponseHeaders().add("Content-Type", ct);
            sendBinaryResponse(exchange, 200, Files.readAllBytes(f), ct);
        }
    }

    /** zip 内用的文件名：优先展示名，缺扩展名时补原文件扩展名 */
    private static String zipDisplayName(String name, String filename) {
        String n = (name == null || name.trim().isEmpty()) ? filename : name.trim();
        if (n == null || n.trim().isEmpty()) return "file";
        if (extOf(n).isEmpty()) {
            String ext = extOf(filename);
            if (!ext.isEmpty()) n = n + ext;
        }
        return n;
    }

    /** 生成一个不重复的 zip 条目名 */
    /** 解析 ?ids=a,b,c（URL 解码）；未传或为空返回 null 表示「全部」 */
    private static java.util.Set<String> parseIdFilter(HttpExchange exchange) {
        String q = exchange.getRequestURI().getQuery();
        if (q == null) return null;
        for (String pair : q.split("&")) {
            if (!pair.startsWith("ids=")) continue;
            String raw = pair.substring(4);
            if (raw.isEmpty()) return null;
            java.util.Set<String> out = new java.util.LinkedHashSet<>();
            for (String one : raw.split(",")) {
                String t = one.trim();
                if (t.isEmpty()) continue;
                try { t = java.net.URLDecoder.decode(t, "UTF-8"); } catch (Exception ignore) { }
                out.add(t);
            }
            return out.isEmpty() ? null : out;
        }
        return null;
    }

    private static String uniqueZipName(java.util.Set<String> used, String raw) {
        String name = (raw == null || raw.trim().isEmpty()) ? "file" : raw.trim();
        name = name.replace('/', '_').replace('\\', '_');
        if (!used.contains(name)) { used.add(name); return name; }
        int dot = name.lastIndexOf('.');
        String base = dot > 0 ? name.substring(0, dot) : name;
        String ext = dot > 0 ? name.substring(dot) : "";
        for (int i = 2; i < 10000; i++) {
            String cand = base + " (" + i + ")" + ext;
            if (!used.contains(cand)) { used.add(cand); return cand; }
        }
        String cand = base + "_" + System.nanoTime() + ext;
        used.add(cand);
        return cand;
    }

    /** 把一段字节写进 zip */
    private static void zipWriteBytes(java.util.zip.ZipOutputStream zos, String name, byte[] data) throws IOException {
        zos.putNextEntry(new java.util.zip.ZipEntry(name));
        zos.write(data);
        zos.closeEntry();
    }

    /** 把输入流写进 zip（分块，避免大文件整块读进内存） */
    private static void zipWriteStream(java.util.zip.ZipOutputStream zos, String name, java.io.InputStream in) throws IOException {
        zos.putNextEntry(new java.util.zip.ZipEntry(name));
        byte[] buf = new byte[65536];
        int n;
        while ((n = in.read(buf)) > 0) zos.write(buf, 0, n);
        zos.closeEntry();
    }

    /** 发起 zip 响应（分块传输） */
    private static java.util.zip.ZipOutputStream openZip(HttpExchange exchange, String zipName) throws IOException {
        String enc = java.net.URLEncoder.encode(zipName, StandardCharsets.UTF_8).replace("+", "%20");
        exchange.getResponseHeaders().add("Content-Type", "application/zip");
        exchange.getResponseHeaders().add("Content-Disposition", "attachment; filename=\"download.zip\"; filename*=UTF-8''" + enc);
        exchange.getResponseHeaders().add("Cache-Control", "no-cache");
        exchange.sendResponseHeaders(200, 0);
        return new java.util.zip.ZipOutputStream(exchange.getResponseBody());
    }

    /** 图床/视频文件夹分享：全部打包下载 */
    private void sendShareZip(HttpExchange exchange, ImageHostStore.FolderShare sh) throws IOException {
        boolean isVideo = "video".equals(sh.kind);
        // ?ids=a,b,c 只打包选中的条目（未传 = 全部）
        java.util.Set<String> onlyIds = parseIdFilter(exchange);
        List<String> tree = new ArrayList<>();
        if (isVideo) ImageHostStore.collectVideoFolderTree(sh.folderId, tree);
        else ImageHostStore.collectFolderTree(sh.folderId, tree);
        int _have = 0;
        if (isVideo) {
            for (VideoEntry v : loadVideoIndex()) { if (v.folder != null && tree.contains(v.folder)) { _have++; break; } }
        } else {
            for (ImageHostStore.ImageEntry e : ImageHostStore.getImagesList()) { if (e.folder != null && tree.contains(e.folder)) { _have++; break; } }
        }
        if (_have == 0) { sendShareMessage(exchange, 404, "没有可下载的内容", "这个分享里还没有可下载的内容。"); return; }
        String zipName = ((sh.name == null || sh.name.trim().isEmpty()) ? (isVideo ? "视频" : "图片") : sh.name.trim()) + ".zip";
        java.util.Set<String> used = new java.util.HashSet<>();
        java.util.zip.ZipOutputStream zos = openZip(exchange, zipName);
        try {
            if (isVideo) {
                for (VideoEntry v : loadVideoIndex()) {
                    if (v.folder == null || !tree.contains(v.folder)) continue;
                    if (onlyIds != null && !onlyIds.contains(v.id)) continue;
                    String entryName = uniqueZipName(used, v.name == null || v.name.isEmpty() ? v.filename : v.name);
                    if ("tg".equals(v.storage) && v.tgId != null) {
                        String u = ImageHostStore.getTgFileUrl(v.tgId);
                        if (u == null) continue;
                        try (java.io.InputStream in = java.net.URI.create(u).toURL().openStream()) { zipWriteStream(zos, entryName, in); }
                        catch (Exception ignore) { }
                    } else {
                        Path f = VIDEO_DIR.resolve(v.filename == null ? "" : v.filename);
                        if (!Files.isRegularFile(f)) continue;
                        try (java.io.InputStream in = Files.newInputStream(f)) { zipWriteStream(zos, entryName, in); }
                    }
                }
            } else {
                for (ImageHostStore.ImageEntry e : ImageHostStore.getImagesList()) {
                    if (e.folder == null || !tree.contains(e.folder)) continue;
                    if (onlyIds != null && !onlyIds.contains(e.id)) continue;
                    byte[] data = ImageHostStore.readContent(e);
                    if (data == null) continue;
                    zipWriteBytes(zos, uniqueZipName(used, zipDisplayName(e.name, e.filename)), data);
                }
            }
            zos.finish();
        } finally {
            try { zos.close(); } catch (Exception ignore) { }
            exchange.close();
        }
    }

    /** 收藏夹分享：全部打包下载 */
    private void sendFavShareZip(HttpExchange exchange, ImageHostStore.FavoriteProfile prof) throws IOException {
        List<ImageHostStore.FavoriteItem> all = ImageHostStore.listFavorites(prof.username);
        String _q = exchange.getRequestURI().getQuery();
        String onlyType = null;
        if (_q != null) {
            for (String kv : _q.split("&")) {
                if (kv.startsWith("type=")) { String v = kv.substring(5); if ("image".equals(v) || "video".equals(v)) onlyType = v; }
            }
        }
        java.util.Set<String> used = new java.util.HashSet<>();
        int _cnt = 0;
        for (ImageHostStore.FavoriteItem fi : all) { if (onlyType == null || onlyType.equals(fi.type)) _cnt++; }
        if (_cnt == 0) { sendShareMessage(exchange, 404, "没有可下载的内容", onlyType == null ? "这个收藏夹还没有内容。" : "当前筛选下没有可下载的内容。"); return; }
        String who = (prof.username == null || prof.username.trim().isEmpty()) ? "我" : prof.username.trim();
        java.util.zip.ZipOutputStream zos = openZip(exchange, who + " 的收藏.zip");
        try {
            for (ImageHostStore.FavoriteItem fi : all) {
                if (onlyType != null && !onlyType.equals(fi.type)) continue;
                if ("video".equals(fi.type)) {
                    VideoEntry v = null;
                    for (VideoEntry cand : loadVideoIndex()) { if (cand.id.equals(fi.itemId)) { v = cand; break; } }
                    if (v == null) continue;
                    String entryName = uniqueZipName(used, v.name == null || v.name.isEmpty() ? v.filename : v.name);
                    if ("tg".equals(v.storage) && v.tgId != null) {
                        String u = ImageHostStore.getTgFileUrl(v.tgId);
                        if (u == null) continue;
                        try (java.io.InputStream in = java.net.URI.create(u).toURL().openStream()) { zipWriteStream(zos, entryName, in); }
                        catch (Exception ignore) { }
                    } else {
                        Path f = VIDEO_DIR.resolve(v.filename == null ? "" : v.filename);
                        if (!Files.isRegularFile(f)) continue;
                        try (java.io.InputStream in = Files.newInputStream(f)) { zipWriteStream(zos, entryName, in); }
                    }
                } else {
                    ImageHostStore.ImageEntry img = ImageHostStore.getById(fi.itemId);
                    if (img == null) continue;
                    byte[] data = ImageHostStore.readContent(img);
                    if (data == null) continue;
                    zipWriteBytes(zos, uniqueZipName(used, zipDisplayName(img.name, img.filename)), data);
                }
            }
            zos.finish();
        } finally {
            try { zos.close(); } catch (Exception ignore) { }
            exchange.close();
        }
    }

    /** 文件夹分享的密码页 */
    private String folderSharePasswordPage(ImageHostStore.FolderShare sh) {
        String title = sh.name == null ? "文件夹" : sh.name;
        return "<!DOCTYPE html><html lang=\"zh-CN\"><head><meta charset=\"utf-8\"><link rel=\"stylesheet\" href=\"/ui-enhance.css\"><script src=\"/ui-enhance.js\" defer></script>"
                + "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">"
                + "<meta name=\"robots\" content=\"noindex,nofollow\"><title>需要密码 - " + escapeHtml(title) + "</title>"
                + fileSharePageStyle()
                + "</head><body><div id=\"card\"><h1>🔒 需要访问密码</h1><p>" + escapeHtml(title) + "</p>"
                + "<input id=\"pwd\" type=\"password\" placeholder=\"请输入访问密码\" autocomplete=\"off\" autofocus>"
                + "<button id=\"go\">进入</button><div class=\"msg\" id=\"msg\"></div></div>"
                + "<script>var SID=" + jsStr(sh.id) + ";"
                + "var inp=document.getElementById('pwd'),btn=document.getElementById('go'),msg=document.getElementById('msg');"
                + "function fail(t){msg.textContent=t;btn.disabled=false;btn.textContent='进入';}"
                + "btn.onclick=function(){var p=inp.value;if(!p){fail('请输入密码');return;}"
                + "btn.disabled=true;btn.textContent='校验中…';msg.textContent='';"
                + "location.href='/f/'+SID+'?password='+encodeURIComponent(p);};"
                + "inp.addEventListener('keydown',function(e){if(e.key==='Enter')btn.click();});</script></body></html>";
    }

    /** 文件夹分享公开页（与图床/视频页一致的卡片网格 + 视频播放器） */
    private String folderSharePage(ImageHostStore.FolderShare sh, String pwd) {
        String title = sh.name == null ? "文件夹分享" : sh.name;
        boolean isVideo = "video".equals(sh.kind);
        JsonArray items = new JsonArray();
        // 分享文件夹时包含其所有子文件夹内容
        List<String> tree = new ArrayList<>();
        if (isVideo) ImageHostStore.collectVideoFolderTree(sh.folderId, tree);
        else ImageHostStore.collectFolderTree(sh.folderId, tree);
        if (isVideo) {
            for (VideoEntry v : loadVideoIndex()) {
                if (v.folder == null || !tree.contains(v.folder)) continue;
                JsonObject o = new JsonObject();
                o.addProperty("id", v.id);
                o.addProperty("name", v.name);
                o.addProperty("size", v.size);
                o.addProperty("time", v.time);
                o.addProperty("kind", "video");
                items.add(o);
            }
        } else {
            for (ImageHostStore.ImageEntry e : ImageHostStore.getImagesList()) {
                if (e.folder == null || !tree.contains(e.folder)) continue;
                JsonObject o = new JsonObject();
                o.addProperty("id", e.id);
                o.addProperty("name", e.name);
                o.addProperty("size", e.size);
                o.addProperty("time", e.time);
                o.addProperty("kind", "image");
                items.add(o);
            }
        }
        long totalSize = 0;
        for (var el : items) totalSize += el.getAsJsonObject().get("size").getAsLong();
        String pwdQ = (pwd == null || pwd.isEmpty()) ? "" : ("?password=" + java.net.URLEncoder.encode(pwd, StandardCharsets.UTF_8));

        // 页面内 JS 使用的条目数组
        StringBuilder jsItems = new StringBuilder("[");
        for (int i = 0; i < items.size(); i++) {
            JsonObject o = items.get(i).getAsJsonObject();
            String iid = o.get("id").getAsString();
            String nmRaw = o.get("name").getAsString();
            // 「带后缀」直链：把原始扩展名拼在 id 后面（服务端按最后一个 . 截断取 id）
            int nmDot = nmRaw.lastIndexOf('.');
            String nmExt = (nmDot > 0 && nmRaw.length() - nmDot <= 6) ? nmRaw.substring(nmDot) : "";
            if (i > 0) jsItems.append(',');
            jsItems.append("{\"id\":").append(jsStr(iid))
                   .append(",\"name\":").append(jsStr(nmRaw))
                   .append(",\"size\":").append(jsStr(formatSize(o.get("size").getAsLong())))
                   .append(",\"sz\":").append(o.get("size").getAsLong())
                   .append(",\"time\":").append(jsStr(o.has("time") && !o.get("time").isJsonNull() ? o.get("time").getAsString() : ""))
                   .append(",\"fav\":").append(ImageHostStore.favCount(iid))
                   .append(",\"url\":").append(jsStr("/f/" + sh.id + "/file/" + iid + pwdQ))
                   .append(",\"ext\":").append(jsStr("/f/" + sh.id + "/file/" + iid + nmExt + pwdQ))
                   .append("}");
        }
        jsItems.append("]");

        StringBuilder sb = new StringBuilder();
        sb.append("<!DOCTYPE html><html lang=\"zh-CN\"><head><meta charset=\"utf-8\"><link rel=\"stylesheet\" href=\"/ui-enhance.css\"><script src=\"/ui-enhance.js\" defer></script>")
          .append("<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">")
          .append("<meta name=\"robots\" content=\"noindex,nofollow\">")
          .append("<title>").append(escapeHtml(title)).append(isVideo ? " - 视频分享" : " - 图片分享").append("</title>")
          .append(isVideo ? "<link rel=\"stylesheet\" href=\"/mui-player.min.css\">" : "")
          .append("<style>")
          .append("*{box-sizing:border-box;margin:0;padding:0}")
          .append("html{color-scheme:light}") // 分享页固定浅色配色，声明 light 可阻止手机浏览器「强制深色」反转颜色
                .append("body{background:#f7f4f6;color:#3a2a2a;font-family:-apple-system,'Segoe UI','Microsoft YaHei',sans-serif;-webkit-font-smoothing:antialiased}")
          .append(".wrap{max-width:1080px;margin:0 auto;padding:24px 18px 64px}")
          .append(".hd{display:flex;align-items:center;gap:14px;flex-wrap:wrap;padding:18px 20px;background:#fff;border:1px solid #f0e2e6;border-radius:16px;margin-bottom:18px}")
          .append(".hd .ic{width:52px;height:52px;border-radius:15px;display:flex;align-items:center;justify-content:center;font-size:26px;background:linear-gradient(135deg,#e080a0,#d06080);color:#fff;flex-shrink:0;box-shadow:0 6px 18px rgba(224,128,160,.32)}")
          .append(".hd .txt{flex:1;min-width:0}")
          .append(".hd h1{font-size:19px;line-height:1.35;overflow:hidden;text-overflow:ellipsis}")
          .append(".hd .meta{color:#9a8585;font-size:12.5px;margin-top:5px}")
          .append(".hd .acts{display:flex;gap:8px;flex-shrink:0;flex-wrap:wrap}")
          .append(".btn{display:inline-flex;align-items:center;gap:6px;padding:9px 16px;border-radius:10px;font-size:13px;font-weight:600;border:1px solid #f0d0d8;background:#fff;color:#8a7070;cursor:pointer;transition:.18s;text-decoration:none}")
          .append(".btn:hover{border-color:#e080a0;color:#d06080}")
          .append(".btn.pri{background:linear-gradient(135deg,#e080a0,#d06080);border-color:transparent;color:#fff;box-shadow:0 4px 14px rgba(224,128,160,.3)}")
          .append(".btn.pri:hover{filter:brightness(1.05);color:#fff}")
          .append(".grid{display:grid;grid-template-columns:repeat(auto-fill,minmax(168px,1fr));gap:14px}")
          .append(".it{background:#fff;border:1px solid #eee3e6;border-radius:14px;overflow:hidden;transition:.18s;cursor:pointer;position:relative}")
          .append(".it:hover{transform:translateY(-2px);border-color:#e3a6bb;box-shadow:0 8px 24px rgba(180,120,140,.16)}")
          .append(".it .thumb{width:100%;aspect-ratio:1/1;object-fit:cover;display:block;background:#f2ecee}")
          .append(".it .vthumb{width:100%;aspect-ratio:16/10;object-fit:cover;display:block;background:#1d1a1c}")
          .append(".it .play{position:absolute;top:0;left:0;right:0;aspect-ratio:16/10;display:flex;align-items:center;justify-content:center;pointer-events:none}")
          .append(".it .play span{width:44px;height:44px;border-radius:50%;background:rgba(0,0,0,.55);color:#fff;display:flex;align-items:center;justify-content:center;font-size:16px;border:1px solid rgba(255,255,255,.4);padding-left:3px;transition:.18s}")
          .append(".it:hover .play span{background:#e080a0;border-color:#e080a0;transform:scale(1.08)}")
          .append(".it .n{padding:9px 11px 3px;font-size:12.5px;font-weight:600;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}")
          .append(".it .s{padding:0 11px 10px;font-size:11px;color:#a89191}")
          .append(".tb{display:flex;align-items:center;gap:9px;flex-wrap:wrap;margin-bottom:14px;background:#fff;border:1px solid #f0e2e6;border-radius:12px;padding:10px 12px}")
          .append(".tb label{font-size:12px;color:#9a8585}")
          .append(".tb select,.tb input{height:32px;border-radius:8px;border:1px solid #f0d0d8;background:#fff;color:#6a5555;font-size:12.5px;padding:0 9px;cursor:pointer;outline:none}")
          .append(".tb select:focus,.tb input:focus{border-color:#e080a0}")
          .append(".tb .dbtn{height:32px;padding:0 11px;border-radius:8px;border:1px solid #f0d0d8;background:#fff;color:#6a5555;font-size:12.5px;cursor:pointer;transition:.15s}")
          .append(".tb .dbtn:hover{border-color:#e080a0;color:#d06080}")
          .append(".tb .sp{flex:1}")
          .append(".tb .pinfo{font-size:11.5px;color:#a89191}")
          .append(".pgr{display:flex;align-items:center;justify-content:center;gap:6px;flex-wrap:wrap;margin-top:20px}")
          .append(".pgr:empty{display:none}")
          .append(".pgr button{min-width:32px;height:32px;padding:0 10px;border-radius:8px;border:1px solid #f0d0d8;background:#fff;color:#8a7070;font-size:12.5px;cursor:pointer;transition:.15s}")
          .append(".pgr button:hover:not(:disabled){border-color:#e080a0;color:#d06080}")
          .append(".pgr button.on{background:linear-gradient(135deg,#e080a0,#d06080);border-color:transparent;color:#fff;font-weight:600}")
          .append(".pgr button:disabled{opacity:.4;cursor:not-allowed}")
          .append(".pgr .pjump{display:flex;align-items:center;gap:5px;font-size:12px;color:#9a8585;margin-left:6px}")
          .append(".pgr .pjump input{width:52px;height:30px;text-align:center;border-radius:7px;border:1px solid #f0d0d8;background:#fff;color:#6a5555;font-size:12.5px;outline:none}")
          .append(".empty{text-align:center;padding:72px 20px;color:#a89191;font-size:14px;background:#fff;border:1px solid #f0e2e6;border-radius:16px}")
          .append(".empty .big{font-size:44px;display:block;margin-bottom:12px}")
          .append(".ft{text-align:center;color:#bda9a9;font-size:11.5px;margin-top:26px}")
          .append("/* 播放 / 预览弹窗 */")
          .append(":root{--vm-veil:rgba(20,12,14,.72)}")
                .append(".ov{position:fixed;inset:0;background:var(--vm-veil,rgba(20,12,14,.88));-webkit-backdrop-filter:blur(6px);backdrop-filter:blur(6px);z-index:900;display:none;align-items:center;justify-content:center;padding:22px;overflow:hidden;overscroll-behavior:contain}")
          .append(".ov.on{display:flex}")
          .append(".ov .box{position:relative;background:#fff;border-radius:16px;overflow:hidden;width:min(960px,100%);max-height:calc(100vh - 44px);max-height:calc(100dvh - 44px);box-shadow:0 24px 70px rgba(0,0,0,.45);display:flex;flex-direction:column}")
          .append(".ov .stage{position:relative;z-index:0;flex:0 1 auto;width:100%;aspect-ratio:16/9;max-height:calc(100vh - 190px);max-height:calc(100dvh - 190px);background:#000;overflow:hidden}")
          .append("#pvMui{width:100%!important;height:100%!important;min-height:0}")
          .append("#pvMui .m-player,#pvMui .player-wrapper{width:100%!important;height:100%!important;max-width:100%!important;max-height:100%!important}")
          .append("#pvMui video{max-width:100%!important;max-height:100%!important}")
          .append("@media(min-width:601px){.ov .stage{max-height:560px}}")
          .append("#pvMui .mplayer-header{display:none!important}")
           .append(".ov .stage{background:#000;line-height:0}.vm-vposter .vplay em{line-height:1.4}")
           // 封面层填满整个画面区（不自己再定比例，比例统一由 .ov .stage 决定，避免两层比例打架）
           .append(".vm-vposter{position:relative;width:100%;height:100%;background:#000;display:flex;align-items:center;justify-content:center;cursor:pointer}")
           .append(".vm-vposter img,.vm-vposter video{width:100%;height:100%;object-fit:contain;background:#000;display:block}")
           .append(".vm-vposter .vplay{position:absolute;inset:0;display:flex;flex-direction:column;align-items:center;justify-content:center;gap:8px;color:#fff;pointer-events:none}")
           .append("#pvMui{--vmPlay:72px}")
           .append("@media(max-width:600px){#pvMui{--vmPlay:56px}}")
           .append("@media(max-width:400px){#pvMui{--vmPlay:48px}}")
           .append(".vm-vposter .vplay span{width:var(--vmPlay,72px);height:var(--vmPlay,72px);border-radius:50%;background:rgba(0,0,0,.5);border:2px solid rgba(255,255,255,.72);display:flex;align-items:center;justify-content:center;font-size:calc(var(--vmPlay,72px) * .42)}")
           .append(".vm-vposter .vplay em{font-style:normal;font-size:12.5px;opacity:.92;white-space:nowrap}")
          .append(".ov .stage img{display:block;width:100%;max-height:78vh;object-fit:contain;background:#0d0b0c}")
          .append(".ov .bar{display:flex;align-items:center;gap:12px;padding:12px 16px;flex-wrap:wrap}")
          .append(".ov .bar .nm{flex:1;min-width:0;font-size:13px;font-weight:600;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}")
          .append(".ov .bar .meta{font-size:11.5px;color:#a89191}")
          .append(".ov .x{position:absolute;top:10px;right:10px;width:32px;height:32px;border-radius:50%;border:none;background:rgba(0,0,0,.5);color:#fff;font-size:15px;cursor:pointer;z-index:5;display:flex;align-items:center;justify-content:center}")
          .append(".ov .x:hover{background:#e080a0}")
          // 关闭按钮固定在视口右上角并用最高层级：视频播放器（MuiPlayer）自带控件层会盖住 .box 里的按钮
          .append(".pvx{position:absolute;top:10px;right:10px;width:36px;height:36px;border-radius:50%;border:none;background:rgba(0,0,0,.5);color:#fff;font-size:17px;line-height:1;cursor:pointer;z-index:9999;display:flex;align-items:center;justify-content:center;box-shadow:0 4px 14px rgba(0,0,0,.35)}")
          .append(".pvx:hover{background:#e080a0}")
          .append("@media(max-width:600px){:root{--vm-veil:rgba(20,12,14,.42)}.ov{padding:10px}.ov .box{max-height:calc(100vh - 20px);max-height:calc(100dvh - 20px)}.ov .stage{aspect-ratio:4/3;max-height:calc(100vh - 150px);max-height:calc(100dvh - 150px)}}")
          .append(".pvbox{position:relative;background:#fff;border-radius:16px;width:min(560px,100%);max-height:92vh;overflow:auto;padding:44px 18px 16px;box-shadow:0 24px 70px rgba(0,0,0,.45)}")
          .append(".pvprev{display:flex;align-items:center;justify-content:center;gap:10px}")
          .append(".pvnav{flex:0 0 32px;width:32px;height:48px;border-radius:8px;border:1px solid #f0d0d8;background:#fff;color:#8a7070;cursor:pointer;font-size:18px;line-height:1}")
          .append(".pvnav:hover:not(:disabled){border-color:#e080a0;color:#d06080}")
          .append(".pvnav:disabled{opacity:.35;cursor:not-allowed}")
          .append(".pvimg{position:relative;flex:1;min-width:0;display:flex;align-items:center;justify-content:center}")
          .append(".pvimg img{max-width:100%;max-height:46vh;border-radius:10px;display:block;background:#f6f1f3}")
          .append(".pvfs{position:absolute;right:6px;bottom:6px;width:32px;height:32px;border-radius:50%;border:1px solid rgba(255,255,255,.4);background:rgba(0,0,0,.5);color:#fff;cursor:pointer;font-size:14px;line-height:1}")
          .append(".pvfs:hover{background:#e080a0}")
          .append(".pvfav{position:absolute;left:6px;bottom:6px;padding:5px 11px;border-radius:999px;border:1px solid rgba(255,255,255,.35);background:rgba(0,0,0,.5);color:#fff;font-size:12px;font-weight:600;cursor:pointer;line-height:1.4}")
          .append(".pvfav.on{background:#e080a0;border-color:#e080a0}")
          .append(".pvcnt{text-align:center;font-size:12px;color:#9a8585;margin:10px 0 12px}")
          .append(".pvlink{display:flex;align-items:center;gap:8px;margin-bottom:9px}")
          .append(".pvlink .lb{flex:0 0 52px;font-size:12px;color:#9a8585;text-align:right}")
          .append(".pvlink input{flex:1;min-width:0;height:32px;border-radius:8px;border:1px solid #f0d0d8;background:#fff;color:#6a5555;font-size:12px;padding:0 9px;outline:none}")
          .append(".pvlink input:focus{border-color:#e080a0}")
          .append(".pvlink button{flex:0 0 auto;height:32px;padding:0 12px;border-radius:8px;border:1px solid #f0d0d8;background:#fff;color:#8a7070;font-size:12px;cursor:pointer}")
          .append(".pvlink button:hover{border-color:#e080a0;color:#d06080}")
          .append(".toast{position:fixed;left:50%;bottom:44px;transform:translateX(-50%);background:#3a2a2a;color:#fff;padding:10px 20px;border-radius:10px;font-size:13px;z-index:10000;opacity:0;transition:.2s;pointer-events:none}")
          .append(".fsx{position:fixed;inset:0;background:#000;z-index:1000;display:none;align-items:center;justify-content:center;overflow:hidden}")
          .append(".fsx.on{display:flex}")
          .append(".fsimg{max-width:92%;max-height:82%;user-select:none;transform-origin:center center;cursor:grab;border-radius:6px}")
          .append(".fsclose{position:absolute;top:16px;right:20px;width:40px;height:40px;border-radius:50%;border:none;background:rgba(255,255,255,.15);color:#fff;font-size:18px;cursor:pointer;z-index:10}")
          .append(".fsclose:hover{background:#e080a0}")
          .append(".fscount{position:absolute;bottom:74px;right:22px;color:#fff;font-size:13px;background:rgba(0,0,0,.45);padding:4px 10px;border-radius:6px;z-index:10}")
          .append(".fsbar{position:absolute;bottom:20px;left:50%;transform:translateX(-50%);display:flex;gap:12px;align-items:center;background:rgba(0,0,0,.6);border-radius:12px;padding:10px 18px;z-index:10}")
          .append(".fsbar button{width:36px;height:36px;border-radius:50%;border:none;background:rgba(255,255,255,.15);color:#fff;font-size:16px;cursor:pointer;line-height:1}")
          .append(".fsbar button:hover{background:#e080a0}")
          .append(".fsbar .fsdl{width:auto;padding:8px 16px;border-radius:8px;background:linear-gradient(135deg,#e080a0,#d06080);font-size:13px;text-decoration:none;display:inline-flex;align-items:center;color:#fff}")
          .append(".hdtag{display:inline-flex;align-items:center;gap:5px;margin-right:2px;font-size:12.5px;font-weight:600;color:#8a7070;max-width:170px;overflow:hidden;white-space:nowrap}")
          .append(".hdtag .ok{color:#2f9e44;font-weight:700}")
          .append(".hdtag .nm{overflow:hidden;text-overflow:ellipsis;white-space:nowrap}")
          .append(".btn.logout{color:#e03131;border-color:#f3bcbc;background:#fff}")
          .append(".btn.logout:hover{background:#fff5f5;border-color:#e03131;color:#e03131}")
          .append(".toast.on{opacity:1}")
          .append(".it.sel{outline:3px solid #e080a0;outline-offset:-3px;border-radius:12px}")
          .append(".it.sel .ck{opacity:1;transform:scale(1)}")
          .append(".it .ck{position:absolute;top:7px;right:7px;width:22px;height:22px;border-radius:50%;background:#c04a70;border:2px solid #fff;box-sizing:border-box;color:#fff;font-size:13px;display:flex;align-items:center;justify-content:center;opacity:0;transform:scale(.6);transition:.15s;pointer-events:none;box-shadow:0 1px 4px rgba(0,0,0,.25);z-index:3}")
          .append(".it{position:relative}")
          .append(".selbar{display:none;position:fixed;left:50%;transform:translateX(-50%);bottom:18px;z-index:60;background:#fff;border:1px solid #f0d0d8;border-radius:14px;box-shadow:0 6px 24px rgba(0,0,0,.14);padding:10px 14px;gap:10px;align-items:center;font-size:13px;color:#8a7070;max-width:calc(100vw - 28px);flex-wrap:wrap;justify-content:center}")
          .append(".selbar.on{display:flex}")
          .append(".selbar .sc{font-weight:700;color:#3a2a2a}")
          .append(".selbar button{border:1px solid #f0d0d8;background:#fff;color:#8a7070;border-radius:9px;padding:7px 13px;font-size:13px;font-weight:600;cursor:pointer;font-family:inherit}")
          .append(".selbar button.pri{background:linear-gradient(135deg,#e080a0,#d06080);border-color:transparent;color:#fff}")
          .append(".selbar button:disabled{opacity:.45;cursor:not-allowed}")
          .append("@media(max-width:600px){.wrap{padding:14px 12px 48px}.hd{padding:14px;gap:11px;border-radius:14px}.hd h1{font-size:16.5px}.hd .ic{width:44px;height:44px;font-size:22px;border-radius:12px}.hd .acts{width:100%}.hd .acts .btn{flex:1;justify-content:center;padding:10px}.grid{grid-template-columns:repeat(auto-fill,minmax(136px,1fr));gap:10px}.ov{padding:10px}.ov .bar{padding:10px 12px}}")
          .append("</style></head><body><div class=\"wrap\">")
          .append("<div class=\"hd\"><div class=\"ic\">").append(isVideo ? "🎬" : "🖼️").append("</div>")
          .append("<div class=\"txt\"><h1>").append(escapeHtml(title)).append("</h1>")
          .append("<div class=\"meta\">").append(items.size()).append(" 个").append(isVideo ? "视频" : "图片")
          .append(" · ").append(formatSize(totalSize)).append("</div></div>")
          .append("<div class=\"acts\">")
          .append("<span class=\"hdtag\" id=\"hdrUser\" style=\"display:none\"></span>")
          .append("<button class=\"btn pri\" onclick=\"copyLink()\">🔗 复制分享链接</button>")
          .append("<button class=\"btn\" id=\"zipBtn\" onclick=\"toggleZipPick()\">☑️ 批量下载</button>")
          .append("<button class=\"btn\" id=\"loginBtn\" onclick=\"showLoginModal()\" style=\"display:none\">👤 登录</button>")
          .append("</div></div>");

        if (items.size() == 0) {
            sb.append("<div class=\"empty\"><span class=\"big\">").append(isVideo ? "🎬" : "🖼️").append("</span>这个文件夹里还没有内容</div>");
        } else {
            sb.append("<div class=\"tb\">")
              .append("<label>排序</label>")
              .append("<select id=\"sortKey\" onchange=\"applySort()\">")
              .append("<option value=\"time\">上传时间</option>")
              .append("<option value=\"name\">名称首字母</option>")
              .append("<option value=\"fav\">收藏数</option>")
              .append("<option value=\"size\">文件大小</option>")
              .append("</select>")
              .append("<button class=\"dbtn\" id=\"sortDir\" onclick=\"toggleDir()\" title=\"切换正序/倒序\">↓ 倒序</button>")
              .append("<span class=\"sp\"></span>")
              .append("<span class=\"pinfo\" id=\"pinfo\"></span>")
              .append("</div>")
              .append("<div class=\"grid\" id=\"grid\"></div>")
              .append("<div class=\"pgr\" id=\"pgr\"></div>");
        }
        sb.append("<div class=\"selbar\" id=\"selbar\">")
          .append("<span>已选 <span class=\"sc\" id=\"selCnt\">0</span> 项</span>")
          .append("<button onclick=\"pickAll()\">全选本页</button>")
          .append("<button onclick=\"pickNone()\">取消</button>")
          .append("<button class=\"pri\" id=\"selGo\" onclick=\"confirmZip()\" disabled>⬇ 下载所选</button>")
          .append("<button onclick=\"toggleZipPick()\">完成</button>")
          .append("</div>");
        sb.append("<div class=\"ft\">").append(escapeHtml(siteTitle())).append(" · 内容分享</div></div>");

        // 弹窗
        sb.append("<div class=\"ov\" id=\"pv\" onclick=\"if(event.target===this)closeItem()\">");
        if (isVideo) {
            sb.append("<div class=\"box\">")
              .append("<button class=\"pvx\" onclick=\"closeItem()\" title=\"关闭\">✕</button>")
              .append("<div class=\"stage\" id=\"pvStage\"></div>")
              .append("<div class=\"bar\"><div class=\"nm\" id=\"pvName\"></div><div class=\"meta\" id=\"pvSize\" style=\"flex-shrink:0\"></div>")
              .append("<a class=\"btn\" id=\"pvDl\" download>⬇ 保存</a></div></div>");
        } else {
            // 图片预览：与图床页预览窗一致（左右翻页 / 计数 / 全屏 / 收藏），链接只保留 URL 与「带后缀」
            sb.append("<div class=\"pvbox\">")
              .append("<button class=\"pvx\" onclick=\"closeItem()\" title=\"关闭\">✕</button>")
              .append("<div class=\"pvprev\">")
              .append("<button class=\"pvnav\" id=\"pvPrev\" onclick=\"prevItem()\" title=\"上一张\">‹</button>")
              .append("<div class=\"pvimg\">")
              .append("<img id=\"pvImg\" src=\"\" alt=\"预览\">")
              .append("<button class=\"pvfs\" onclick=\"fsOpen()\" title=\"全屏预览\">🔍</button>")
              .append("<button class=\"pvfav\" id=\"pvFav\" onclick=\"toggleFav()\" title=\"收藏 / 取消收藏\">⭐ 收藏</button>")
              .append("</div>")
              .append("<button class=\"pvnav\" id=\"pvNext\" onclick=\"nextItem()\" title=\"下一张\">›</button>")
              .append("</div>")
              .append("<div class=\"pvcnt\" id=\"pvCount\"></div>")
              .append("<div class=\"pvlink\"><span class=\"lb\">URL</span><input id=\"pvUrl\" readonly onclick=\"this.select()\"><button onclick=\"copyVal('pvUrl')\">复制</button></div>")
              .append("<div class=\"pvlink\"><span class=\"lb\" title=\"始终以 .png/.jpg 等真实扩展名结尾的直链\">带后缀</span><input id=\"pvExt\" readonly onclick=\"this.select()\"><button onclick=\"copyVal('pvExt')\">复制</button></div>")
              .append("</div>");
        }
        sb.append("</div>")
          .append("<div class=\"fsx\" id=\"fsx\">")
          .append("<button class=\"fsclose\" onclick=\"fsClose()\" title=\"关闭\">✕</button>")
          .append("<img class=\"fsimg\" id=\"fsImg\" src=\"\" alt=\"\">")
          .append("<div class=\"fscount\" id=\"fsCount\"></div>")
          .append("<div class=\"fsbar\"><button onclick=\"fsPrev()\" title=\"上一张\">‹</button>")
          .append("<a class=\"fsdl\" id=\"fsDl\" href=\"#\" download>⬇ 下载</a>")
          .append("<button onclick=\"fsNext()\" title=\"下一张\">›</button></div></div>");
        sb.append("<div class=\"toast\" id=\"toast\"></div>");

        // 脚本
        sb.append("<script>var ZIPURL=").append(jsStr("/f/" + sh.id + "/zip" + pwdQ)).append(",ZIP_TIP=").append(jsStr("正在打包，请稍候…")).append(",ZIP_EMPTY=").append(jsStr("这里还没有内容"))
          .append(";var ITEMS=").append(jsItems).append(";var ISVIDEO=").append(isVideo).append(";")
           .append("var _mp=null,_dash=null;var VIEW=ITEMS.slice();var SK='time',SD='desc',WSTART=1,WEND=1,PS=24;")
           .append("function pageSize(){var g=document.getElementById('grid');var c=1;if(g){var st=getComputedStyle(g).gridTemplateColumns||'';var parts=st.split(' ').filter(Boolean);if(parts.length>1&&parts[0]!=='none'){c=parts.length}else{var minw=window.innerWidth<=600?136:168;var gap=window.innerWidth<=600?10:14;c=Math.max(1,Math.floor(((g.clientWidth||960)+gap)/(minw+gap)))}}var rows=window.innerWidth<=700?30:10;return Math.max(1,c*rows)}")
           .append("function resetWin(){WSTART=1;WEND=1}")
           .append("function winRange(total){var pages=Math.max(1,Math.ceil(total/PS));var s=Math.min(Math.max(1,WSTART|0),pages);var e=Math.min(Math.max(s,WEND|0),pages);WSTART=s;WEND=e;return{pages:pages,start:s,end:e}}")
           .append("function favOf(x){return x.fav||0}")
           .append("function applySort(){SK=document.getElementById('sortKey').value;resetWin();render()}")
           .append("function toggleDir(){SD=SD==='asc'?'desc':'asc';var b=document.getElementById('sortDir');if(b)b.textContent=(SD==='desc'?'↓ 倒序':'↑ 正序');resetWin();render()}")
           .append("function render(){var d=SD==='asc'?1:-1;VIEW=ITEMS.slice().sort(function(a,b){var r=0;")
           .append("if(SK==='name')r=String(a.name).localeCompare(String(b.name),'zh-CN');")
           .append("else if(SK==='size')r=(a.sz||0)-(b.sz||0);")
           .append("else if(SK==='fav')r=favOf(a)-favOf(b);")
           .append("else r=String(a.time||'').localeCompare(String(b.time||''));")
           .append("return r*d});")
           .append("PS=pageSize();var w=winRange(VIEW.length);var pages=w.pages;")
           .append("var sIdx=(w.start-1)*PS,eIdx=Math.min(VIEW.length,w.end*PS);var sl=VIEW.slice(sIdx,eIdx);")
           .append("var g=document.getElementById('grid');")
           .append("g.innerHTML=sl.map(function(it,i){var gi=sIdx+i;var _oc=_pick?('togglePick('+JSON.stringify(it.id)+')'):('openItem('+gi+')');var h='<div class=\"it\" onclick=\"'+_oc+'\"><span class=\"ck\">✓</span>';")
           .append("h+=ISVIDEO?'<video class=\"vthumb\" src=\"'+it.url+'\" preload=\"metadata\" muted></video><div class=\"play\"><span>▶</span></div>':'<img class=\"thumb\" src=\"'+it.url+'\" alt=\"\" loading=\"lazy\">';")
           .append("h+='<div class=\"n\" title=\"'+esc(it.name)+'\">'+esc(it.name)+'</div><div class=\"s\">'+it.size+'</div></div>';return h}).join('');")
           .append("var pi=document.getElementById('pinfo');if(pi)pi.textContent='共 '+VIEW.length+' 个 · 第 '+(w.start===w.end?String(w.start):(w.start+'–'+w.end))+' / '+pages+' 页'+(w.end<pages?'（已显示 '+eIdx+' 个）':'');")
           .append("renderPager(w.start,w.end,pages);syncPick()}")
           .append("function esc(s){return String(s==null?'':s).replace(/&/g,'&amp;').replace(/</g,'&lt;').replace(/>/g,'&gt;').replace(/\"/g,'&quot;')}")
           .append("function renderPager(s,e,pages){var el=document.getElementById('pgr');if(!el)return;")
           .append("if(pages<=1){el.innerHTML='';return}")
           .append("var h='<button onclick=\"goPage('+(s-1)+')\"'+(s<=1?' disabled':'')+'>‹ 上一页</button>';")
           .append("var list=[];for(var p=1;p<=pages;p++){if(p===1||p===pages||Math.abs(p-e)<=1||Math.abs(p-s)<=1)list.push(p);else if(list[list.length-1]!=='...')list.push('...')}")
           .append("for(var i=0;i<list.length;i++){var p=list[i];if(p==='...'){h+='<span style=\"color:#bda9a9;padding:0 2px\">…</span>'}else{h+='<button class=\"'+((p>=s&&p<=e)?'on':'')+'\" onclick=\"goPage('+p+')\">'+p+'</button>'}}")
           .append("h+='<button onclick=\"goPage('+(e+1)+')\"'+(e>=pages?' disabled':'')+'>下一页 ›</button>';")
           .append("if(e<pages)h+='<button class=\"more\" onclick=\"loadMore()\">继续加载 ↓（还有 '+Math.max(0,VIEW.length-e*PS)+' 个）</button>';")
           .append("h+='<span class=\"pjump\">跳到 <input id=\"pgIn\" type=\"number\" min=\"1\" max=\"'+pages+'\" value=\"'+s+'\" onkeydown=\"if(event.keyCode===13)jumpPage()\"> 页 <button onclick=\"jumpPage()\">前往</button></span>';")
           .append("el.innerHTML=h}")
           .append("function goPage(n){var pages=Math.max(1,Math.ceil(VIEW.length/PS));n=Math.max(1,Math.min(pages,n|0));if(n===WSTART&&n===WEND)return;WSTART=n;WEND=n;render();var g=document.getElementById('grid');if(g&&g.scrollIntoView){try{g.scrollIntoView({behavior:'smooth',block:'start'})}catch(e){}}}")
           .append("function loadMore(){var pages=Math.max(1,Math.ceil(VIEW.length/PS));if(WEND>=pages)return;if(WEND<WSTART)WEND=WSTART;WEND=WEND+1;render()}")
           .append("function jumpPage(){var el=document.getElementById('pgIn');if(!el)return;goPage(parseInt(el.value,10)||1)}")
           .append("function toast(t){var e=document.getElementById('toast');if(!e)return;e.textContent=t;e.classList.add('on');setTimeout(function(){e.classList.remove('on')},1800)}")
           .append("var _pick=false,_picked={};")
           .append("function toggleZipPick(){if(!ITEMS.length){toast(ZIP_EMPTY);return}_pick=!_pick;_picked={};var b=document.getElementById('zipBtn');if(b)b.textContent=_pick?'✕ 取消选择':'☑️ 批量下载';var s=document.getElementById('selbar');if(s)s.classList.toggle('on',_pick);render()}")
           .append("function pickAll(){var st=(WSTART-1)*PS,end=Math.min(VIEW.length,WEND*PS);for(var i=st;i<end;i++){if(VIEW[i])_picked[VIEW[i].id]=1}syncPick()}")
           .append("function pickNone(){_picked={};syncPick()}")
           .append("function syncPick(){var n=Object.keys(_picked).length;var c=document.getElementById('selCnt');if(c)c.textContent=n;var g=document.getElementById('selGo');if(g)g.disabled=n===0;var st=(WSTART-1)*PS,end=Math.min(VIEW.length,WEND*PS);var cards=document.querySelectorAll('#grid .it');for(var i=st,k=0;i<end;i++,k++){var it=VIEW[i];var el=cards[k];if(!el||!it)continue;if(_picked[it.id])el.classList.add('sel');else el.classList.remove('sel')}}")
           .append("function togglePick(id){if(_picked[id])delete _picked[id];else _picked[id]=1;syncPick()}")
          .append("function confirmZip(){var ids=Object.keys(_picked);if(!ids.length){toast('请先选择要下载的项目');return}toast(ZIP_TIP);location.href=ZIPURL+(ZIPURL.indexOf('?')<0?'?':'&')+'ids='+encodeURIComponent(ids.join(','))}")
          .append("function copyLink(){var u=location.href;")
          .append("function ok(){toast('✅ 分享链接已复制')}")
          .append("if(navigator.clipboard&&navigator.clipboard.writeText){navigator.clipboard.writeText(u).then(ok,function(){fallback()})}else{fallback()}")
          .append("function fallback(){var i=document.createElement('textarea');i.value=u;i.style.position='fixed';i.style.opacity='0';document.body.appendChild(i);i.select();try{document.execCommand('copy');ok()}catch(e){toast('复制失败，请手动复制地址栏链接')}i.remove()}}")
          .append("var _cur=-1,_favs={};")
          .append("function openItem(i){var it=VIEW[i];if(!it)return;_cur=i;")
          .append("if(ISVIDEO){")
          .append("document.getElementById('pvName').textContent=it.name;")
          .append("document.getElementById('pvSize').textContent=it.size;")
          .append("var dl=document.getElementById('pvDl');dl.href=it.url;dl.setAttribute('download',it.name);")
          .append("document.getElementById('pv').classList.add('on');")
          .append("destroyPlayer();renderVidPoster(it);")
          .append("function renderVidPoster(v){var stage=document.getElementById('pvStage');if(!stage)return;stage.innerHTML='';")
          .append("var fill='width:100%;height:100%;object-fit:contain;background:#000;display:block';")
          .append("var p=v.thumb?('<img src=\"'+esc(v.thumb)+'\" alt=\"\" style=\"'+fill+'\">'):('<video src=\"'+esc(v.url)+'#t=0.1\" preload=\"metadata\" muted playsinline disablepictureinpicture style=\"'+fill+';pointer-events:none\"></video>');")
          .append("var wr=document.createElement('div');wr.className='vm-vposter';wr.id='pvPoster';")
          .append("wr.innerHTML=p+'<div class=\"vplay\"><span>▶</span><em>点击播放</em></div>';")
          .append("wr.onclick=function(){startVidPlay(v)};stage.appendChild(wr)}")
          .append("function startVidPlay(v){if(!v)return;var stage=document.getElementById('pvStage');if(stage)stage.innerHTML='<div id=\"pvMui\"></div>';destroyPlayer();")
          .append("var u=(v.url||'').toLowerCase(),parse;")
          .append("if(u.indexOf('.m3u8')!==-1&&typeof Hls==='function'&&Hls.isSupported()){parse={type:'hls',loader:Hls}}")
          .append("else if(u.indexOf('.flv')!==-1&&typeof flvjs!=='undefined'&&flvjs.isSupported()){parse={type:'flv',loader:flvjs,config:{cors:true}}}")
          .append("else if(u.indexOf('.mpd')!==-1&&window.dashjs){parse={customKernel:function(video,src){var dp=dashjs.MediaPlayer().create();dp.initialize(video,src,false);_dash=dp}}}")
          .append("var cfg={container:'#pvMui',src:v.url,autoplay:true,height:'100%',autoFit:false,objectFit:'contain',")
          .append("plugins:[typeof MuiPlayerDesktopPlugin==='function'?new MuiPlayerDesktopPlugin({leaveHiddenControls:false}):null].filter(Boolean)};")
          .append("if(parse)cfg.parse=parse;")
          .append("try{_mp=new MuiPlayer(cfg)}catch(e){}}")
          .append("}else{")
          .append("var im=document.getElementById('pvImg');im.src=it.url;im.alt=it.name;")
          .append("document.getElementById('pvCount').textContent=(i+1)+' / '+VIEW.length;")
          .append("document.getElementById('pvUrl').value=location.origin+it.url;")
          .append("document.getElementById('pvExt').value=location.origin+(it.ext||it.url);")
          .append("var bp=document.getElementById('pvPrev'),bn=document.getElementById('pvNext');")
          .append("if(bp)bp.disabled=(i<=0);if(bn)bn.disabled=(i>=VIEW.length-1);")
          .append("setFavBtn(it);document.getElementById('pv').classList.add('on')}}")
          .append("var _token=null;try{_token=localStorage.getItem('xingyue_token')}catch(e){}")
          .append("function setFavBtn(it){var b=document.getElementById('pvFav');if(!b)return;if(!_token){b.style.display='none';return}b.style.display='';")
          .append("var on=!!_favs[it.id];b.className='pvfav'+(on?' on':'');b.textContent=on?'⭐ 已收藏':'⭐ 收藏'}")
          .append("function shareLogout(){try{localStorage.removeItem('xingyue_token');localStorage.removeItem('xingyue_user')}catch(e){}location.reload()}")
          .append("function applyLoginState(){var lb=document.getElementById('loginBtn'),lo=document.getElementById('logoutBtn'),hu=document.getElementById('hdrUser'),fb=document.getElementById('pvFav');")
          .append("if(_token){var u={};try{u=JSON.parse(localStorage.getItem('xingyue_user')||'{}')}catch(e){}")
          .append("var nm=(u.nickname&&String(u.nickname).trim())||u.username||'';")
          .append("if(lb)lb.style.display='none';")
          .append("if(lo)lo.style.display='';")
          .append("if(hu){hu.style.display='';hu.innerHTML='<span class=\"ok\">已登录</span><span class=\"nm\">'+esc(nm)+'</span>'}")
          .append("if(fb)fb.style.display=''}")
          .append("else{if(lb){lb.style.display='';lb.textContent='👤 登录';lb.className='btn';lb.onclick=function(){if(window.showLoginModal)window.showLoginModal()}}")
          .append("if(lo)lo.style.display='none';")
          .append("if(hu)hu.style.display='none';if(fb)fb.style.display='none'}}")
          .append("function prevItem(){if(_cur>0)openItem(_cur-1)}")
          .append("function nextItem(){if(_cur<VIEW.length-1)openItem(_cur+1)}")
          .append("function copyVal(id){var el=document.getElementById(id);if(!el)return;var v=el.value;")
          .append("function ok(){toast('✅ 已复制')}function fb(){try{el.select();document.execCommand('copy');ok()}catch(e){toast('复制失败，请手动选择')}}")
          .append("if(navigator.clipboard&&navigator.clipboard.writeText){navigator.clipboard.writeText(v).then(ok,fb)}else{fb()}}")
          .append("var fsScale=1,fsX=0,fsY=0,fsDrag=false,fsSX=0,fsSY=0;")
          .append("function fsApply(){var el=document.getElementById('fsImg');if(el)el.style.transform='translate('+fsX+'px,'+fsY+'px) scale('+fsScale+')'}")
          .append("function fsOpen(){var it=VIEW[_cur];if(!it||ISVIDEO)return;fsScale=1;fsX=0;fsY=0;fsApply();")
          .append("var im=document.getElementById('fsImg');im.src=location.origin+it.url;")
          .append("document.getElementById('fsCount').textContent=(_cur+1)+' / '+VIEW.length;")
          .append("var a=document.getElementById('fsDl');if(a){a.href=location.origin+it.url;a.setAttribute('download',it.name||'')}")
          .append("document.getElementById('fsx').classList.add('on')}")
          .append("function fsClose(){var m=document.getElementById('fsx');if(m)m.classList.remove('on');var i=document.getElementById('fsImg');if(i)i.src=''}")
          .append("function fsPrev(){if(_cur>0){openItem(_cur-1);fsOpen()}}")
          .append("function fsNext(){if(_cur<VIEW.length-1){openItem(_cur+1);fsOpen()}}")
          .append("function toggleFav(){if(ISVIDEO)return;var it=VIEW[_cur];if(!it)return;")
          .append("var t=null;try{t=localStorage.getItem('xingyue_token')}catch(e){}")
          .append("if(!t){toast('请先登录图床再收藏');return}")
          .append("fetch('/api/image-host/favorite',{method:'POST',headers:{'X-Auth-Token':t,'Content-Type':'application/json'},body:JSON.stringify({id:it.id,type:'image'})})")
          .append(".then(function(r){return r.json()}).then(function(d){if(d&&d.ok){_favs[it.id]=d.favorited?1:0;setFavBtn(it);toast(d.favorited?'⭐ 已加入收藏夹':'已取消收藏')}else{toast((d&&d.error)||'操作失败')}})")
          .append(".catch(function(){toast('操作失败')})}")
          .append("function loadFavState(){var t=null;try{t=localStorage.getItem('xingyue_token')}catch(e){}if(!t)return;")
          .append("fetch('/api/image-host/favorites?type=image',{headers:{'X-Auth-Token':t}}).then(function(r){return r.json()})")
          .append(".then(function(d){(d&&d.images||[]).forEach(function(x){_favs[x.id]=1});if(_cur>=0&&!ISVIDEO)setFavBtn(VIEW[_cur])}).catch(function(){})}")
          .append("function destroyPlayer(){if(_mp){try{_mp.destroy()}catch(e){}_mp=null}if(_dash){try{_dash.reset()}catch(e){}_dash=null}}")
          .append("function closeItem(){destroyPlayer();document.getElementById('pv').classList.remove('on');")
          .append("var st=document.getElementById('pvStage');if(st)st.innerHTML='';var im2=document.getElementById('pvImg');if(im2)im2.src=''}")
          .append("var _fsx=document.getElementById('fsx');if(_fsx){_fsx.addEventListener('wheel',function(e){e.preventDefault();fsScale=Math.max(0.2,Math.min(10,fsScale*(e.deltaY<0?1.1:0.9)));fsApply()},{passive:false});")
          .append("_fsx.addEventListener('mousedown',function(e){fsDrag=true;fsSX=e.clientX-fsX;fsSY=e.clientY-fsY});")
          .append("document.addEventListener('mousemove',function(e){if(!fsDrag)return;fsX=e.clientX-fsSX;fsY=e.clientY-fsSY;fsApply()});")
          .append("document.addEventListener('mouseup',function(){fsDrag=false});")
          .append("_fsx.addEventListener('click',function(e){if(e.target===_fsx)fsClose()})}")
          .append("document.addEventListener('keydown',function(e){var _fm=document.getElementById('fsx');if(_fm&&_fm.classList.contains('on')){if(e.key==='Escape'){fsClose();return}if(e.key==='ArrowLeft'){fsPrev();return}if(e.key==='ArrowRight'){fsNext();return}}if(!document.getElementById('pv').classList.contains('on'))return;")
          .append("if(e.key==='Escape')closeItem();else if(ISVIDEO)return;else if(e.key==='ArrowLeft')prevItem();else if(e.key==='ArrowRight')nextItem()});")
          .append("try{var _sk=document.getElementById('sortKey');if(_sk)_sk.value=SK;render()}catch(e){}")
          .append("var _rz=0;window.addEventListener('resize',function(){clearTimeout(_rz);_rz=setTimeout(function(){resetWin();render()},250)});")
          .append("applyLoginState();try{loadFavState()}catch(e){}")
          .append("</script>")
          .append("<script src=\"/login-modal.js\"></script>");

        if (isVideo) {
            sb.append("<script src=\"/mui-player.min.js\"></script>")
              .append("<script src=\"/mui-player-desktop-plugin.min.js\"></script>")
              .append("<script src=\"/hls.min.js\"></script>")
              .append("<script src=\"/flv.min.js\"></script>")
              .append("<script src=\"/dash.all.min.js\"></script>");
        }
        sb.append("</body></html>");
        return sb.toString();
    }

    /** /fav/{shareId} 路由 */
    private void handleFavSharePageCtx(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getPath();
        try {
            handleFavSharePage(exchange, path);
        } catch (Exception e) {
            sendResponse(exchange, 500, "{\"error\":\"internal error\"}");
        }
    }

    /** 收藏夹公开分享页：仅展示该用户已收藏的图片 / 视频 */
    private void handleFavSharePage(HttpExchange exchange, String path) throws IOException {
        String rest = path.substring(5);
        int slash = rest.indexOf('/');
        String shareId = slash < 0 ? rest : rest.substring(0, slash);
        if (shareId.isEmpty() || shareId.contains("..")) { send404(exchange); return; }
        ImageHostStore.FavoriteProfile prof = ImageHostStore.favProfileByShareId(shareId);
        if (prof == null || !prof.shareEnabled) { send404(exchange); return; }
        if (slash >= 0) {
            String tail = rest.substring(slash + 1);
            if (tail.startsWith("file/")) { sendFavSharedItem(exchange, prof, tail.substring(5)); return; }
            if (tail.equals("zip")) { sendFavShareZip(exchange, prof); return; }
            send404(exchange);
            return;
        }
        // ?json=1 → 供资料页取收藏夹预览（最多 12 条）
        String q = exchange.getRequestURI().getQuery();
        if (q != null && q.contains("json=1")) {
            List<ImageHostStore.FavoriteItem> all = ImageHostStore.listFavorites(prof.username);
            // 自定义 9 宫格优先：按用户选的顺序把图片排到最前面
            List<ImageHostStore.FavoriteItem> ordered = new ArrayList<>();
            JsonArray showcaseIds = new JsonArray();
            if (prof.blogShowcase != null) {
                for (String sid : prof.blogShowcase) {
                    for (ImageHostStore.FavoriteItem fi : all) {
                        if (sid.equals(fi.itemId) && !ordered.contains(fi)) {
                            ordered.add(fi);
                            showcaseIds.add(sid);
                            break;
                        }
                    }
                }
            }
            for (ImageHostStore.FavoriteItem fi : all) if (!ordered.contains(fi)) ordered.add(fi);
            JsonArray items = new JsonArray();
            int shown = 0;
            for (ImageHostStore.FavoriteItem fi : ordered) {
                if (shown >= 12) break;
                JsonObject o = new JsonObject();
                o.addProperty("type", fi.type);
                o.addProperty("id", fi.itemId);
                if ("video".equals(fi.type)) {
                    VideoEntry v = null;
                    for (VideoEntry cand : loadVideoIndex()) { if (cand.id.equals(fi.itemId)) { v = cand; break; } }
                    if (v == null) continue;
                    o.addProperty("name", v.name == null || v.name.isEmpty() ? v.filename : v.name);
                    o.addProperty("url", "/fav/" + shareId + "/file/" + v.id);
                    if ("tg".equals(v.storage) && v.tgId != null) {
                        JsonObject mf = ImageHostStore.readTgManifest(v.tgId);
                        if (mf != null && mf.has("thumb_fid") && !mf.get("thumb_fid").isJsonNull()) {
                            o.addProperty("thumb", "/fav/" + shareId + "/file/" + v.id + "?thumb=1");
                        }
                    }
                } else {
                    ImageHostStore.ImageEntry img = ImageHostStore.getById(fi.itemId);
                    if (img == null) continue;
                    o.addProperty("name", img.name);
                    o.addProperty("url", "/fav/" + shareId + "/file/" + img.id);
                    o.addProperty("thumb", "/fav/" + shareId + "/file/" + img.id);
                }
                items.add(o);
                shown++;
            }
            JsonObject resp = new JsonObject();
            resp.add("items", items);
            resp.add("showcase", showcaseIds);
            resp.addProperty("count", all.size());
            sendJson(exchange, resp.toString());
            return;
        }
        sendHtml(exchange, 200, favSharePage(prof));
    }

    /** 收藏夹分享中的单个文件（图片 / 视频） */
    /** 从文件名取扩展名（含点）；没有或太长则返回空串。 */
    private static String extOf(String name) {
        if (name == null) return "";
        int dot = name.lastIndexOf('.');
        if (dot <= 0) return "";
        String ext = name.substring(dot);
        return ext.length() <= 6 ? ext : "";
    }

    private void sendFavSharedItem(HttpExchange exchange, ImageHostStore.FavoriteProfile prof, String itemId) throws IOException {
        // 允许「带后缀」直链：/fav/{id}/file/{itemId}.png → 去掉最后一个扩展名再查
        String _q = exchange.getRequestURI().getQuery();
        boolean wantThumb = _q != null && _q.contains("thumb=1");
        int dot = itemId.lastIndexOf('.');
        if (dot > 0) itemId = itemId.substring(0, dot);
        if (!ImageHostStore.isFavorite(prof.username, itemId, "image")
                && !ImageHostStore.isFavorite(prof.username, itemId, "video")) {
            send404(exchange);
            return;
        }
        // 图片
        ImageHostStore.ImageEntry img = ImageHostStore.getById(itemId);
        if (img != null) {
            if ("tg".equals(img.storage) && img.tgId != null) {
                String tgUrl = ImageHostStore.getTgFileUrl(img.tgId);
                if (tgUrl != null) {
                    exchange.getResponseHeaders().add("Location", tgUrl);
                    exchange.sendResponseHeaders(302, -1);
                    exchange.close();
                    return;
                }
            }
            byte[] data = ImageHostStore.readContent(img);
            if (data == null) { send404(exchange); return; }
            String ct = "image/png";
            String fn = img.filename == null ? "" : img.filename.toLowerCase();
            if (fn.endsWith(".jpg") || fn.endsWith(".jpeg")) ct = "image/jpeg";
            else if (fn.endsWith(".gif")) ct = "image/gif";
            else if (fn.endsWith(".webp")) ct = "image/webp";
            else if (fn.endsWith(".svg")) ct = "image/svg+xml";
            exchange.getResponseHeaders().add("Content-Type", ct);
            exchange.getResponseHeaders().add("Cache-Control", "public, max-age=86400");
            sendBinaryResponse(exchange, 200, data, ct);
            return;
        }
        // 视频
        VideoEntry target = null;
        for (VideoEntry v : loadVideoIndex()) { if (v.id.equals(itemId)) { target = v; break; } }
        if (target == null) { send404(exchange); return; }
        if ("tg".equals(target.storage) && target.tgId != null) {
            String u = ImageHostStore.getTgFileUrl(target.tgId);
            if (u != null && wantThumb) {
                JsonObject mf = ImageHostStore.readTgManifest(target.tgId);
                if (mf != null && mf.has("thumb_fid") && !mf.get("thumb_fid").isJsonNull()) {
                    u = u + (u.contains("?") ? "&" : "?") + "thumb=1";
                }
            }
            if (u != null) {
                exchange.getResponseHeaders().add("Location", u);
                exchange.sendResponseHeaders(302, -1);
                exchange.close();
                return;
            }
        }
        Path f = VIDEO_DIR.resolve(target.filename == null ? "" : target.filename);
        if (!Files.isRegularFile(f)) { send404(exchange); return; }
        long size = Files.size(f);
        String ct = "video/mp4";
        String vfn = target.filename.toLowerCase();
        if (vfn.endsWith(".webm")) ct = "video/webm";
        else if (vfn.endsWith(".ogg")) ct = "video/ogg";
        String range = exchange.getRequestHeaders().getFirst("Range");
        exchange.getResponseHeaders().add("Accept-Ranges", "bytes");
        exchange.getResponseHeaders().add("Cache-Control", "public, max-age=3600");
        if (range != null && range.startsWith("bytes=")) {
            String spec = range.substring(6);
            int dash = spec.indexOf('-');
            long start = 0, end = size - 1;
            try {
                start = dash <= 0 ? 0 : Long.parseLong(spec.substring(0, dash));
                if (dash >= 0 && dash < spec.length() - 1) end = Long.parseLong(spec.substring(dash + 1));
            } catch (Exception ignored) {}
            if (start < 0) start = 0;
            if (end >= size) end = size - 1;
            if (start > end) {
                exchange.getResponseHeaders().add("Content-Range", "bytes */" + size);
                exchange.sendResponseHeaders(416, -1);
                exchange.close();
                return;
            }
            byte[] chunk = new byte[(int) (end - start + 1)];
            try (java.io.RandomAccessFile raf = new java.io.RandomAccessFile(f.toFile(), "r")) {
                raf.seek(start);
                raf.readFully(chunk);
            }
            exchange.getResponseHeaders().add("Content-Range", "bytes " + start + "-" + end + "/" + size);
            exchange.getResponseHeaders().add("Content-Type", ct);
            exchange.sendResponseHeaders(206, chunk.length);
            try (OutputStream os = exchange.getResponseBody()) { os.write(chunk); }
        } else {
            exchange.getResponseHeaders().add("Content-Type", ct);
            sendBinaryResponse(exchange, 200, Files.readAllBytes(f), ct);
        }
    }

    /** 收藏夹分享页 HTML */
    private String favSharePage(ImageHostStore.FavoriteProfile prof) {
        AuthManager.UserInfo user = auth.getUser(prof.username);
        String nick = (user != null && user.nickname != null && !user.nickname.isEmpty()) ? user.nickname : prof.username;
        String avatarPath = (user != null && user.avatar != null && !user.avatar.isEmpty()) ? user.avatar : "";

        JsonArray imgs = new JsonArray();
        JsonArray vids = new JsonArray();
        for (ImageHostStore.FavoriteItem it : ImageHostStore.listFavorites(prof.username)) {
            if ("image".equals(it.type)) {
                ImageHostStore.ImageEntry e = ImageHostStore.getById(it.itemId);
                if (e == null) continue;
                JsonObject o = new JsonObject();
                o.addProperty("id", e.id);
                o.addProperty("name", e.name);
                o.addProperty("size", e.size);
                o.addProperty("time", e.time);
                imgs.add(o);
            } else if ("video".equals(it.type)) {
                VideoEntry v = null;
                for (VideoEntry cand : loadVideoIndex()) { if (cand.id.equals(it.itemId)) { v = cand; break; } }
                if (v == null) continue;
                JsonObject o = new JsonObject();
                o.addProperty("id", v.id);
                o.addProperty("name", v.name);
                o.addProperty("size", v.size);
                o.addProperty("time", v.time);
                AuthManager.UserInfo vu = auth.getUser(v.uploader);
                o.addProperty("upl", (vu != null && vu.nickname != null && !vu.nickname.isEmpty()) ? vu.nickname : v.uploader);
                vids.add(o);
            }
        }

        StringBuilder jsItems = new StringBuilder("[");
        boolean firstItem = true;
        for (var el : imgs) {
            JsonObject o = el.getAsJsonObject();
            if (!firstItem) jsItems.append(',');
            firstItem = false;
            jsItems.append("{\"id\":").append(jsStr(o.get("id").getAsString()))
                   .append(",\"name\":").append(jsStr(o.get("name").getAsString()))
                   .append(",\"size\":").append(jsStr(formatSize(o.get("size").getAsLong())))
                   .append(",\"sz\":").append(o.get("size").getAsLong())
                   .append(",\"time\":").append(jsStr(o.has("time") && !o.get("time").isJsonNull() ? o.get("time").getAsString() : ""))
                   .append(",\"fav\":").append(ImageHostStore.favCount(o.get("id").getAsString()))
                   .append(",\"kind\":\"image\",\"url\":").append(jsStr("/fav/" + prof.shareId + "/file/" + o.get("id").getAsString()))
                   .append(",\"ext\":").append(jsStr("/fav/" + prof.shareId + "/file/" + o.get("id").getAsString() + extOf(o.get("name").getAsString())))
                   .append('}');
        }
        for (var el : vids) {
            JsonObject o = el.getAsJsonObject();
            if (!firstItem) jsItems.append(',');
            firstItem = false;
            jsItems.append("{\"id\":").append(jsStr(o.get("id").getAsString()))
                   .append(",\"name\":").append(jsStr(o.get("name").getAsString()))
                   .append(",\"size\":").append(jsStr(formatSize(o.get("size").getAsLong())))
                   .append(",\"sz\":").append(o.get("size").getAsLong())
                   .append(",\"time\":").append(jsStr(o.has("time") && !o.get("time").isJsonNull() ? o.get("time").getAsString() : ""))
                   .append(",\"fav\":").append(ImageHostStore.favCount(o.get("id").getAsString()))
                   .append(",\"upl\":").append(jsStr(o.has("upl") && !o.get("upl").isJsonNull() ? o.get("upl").getAsString() : ""))
                   .append(",\"thumb\":").append(jsStr(o.has("thumb") && !o.get("thumb").isJsonNull() ? o.get("thumb").getAsString() : ""))
                   .append(",\"kind\":\"video\",\"url\":").append(jsStr("/fav/" + prof.shareId + "/file/" + o.get("id").getAsString()))
                   .append(",\"ext\":").append(jsStr("/fav/" + prof.shareId + "/file/" + o.get("id").getAsString() + extOf(o.get("name").getAsString())))
                   .append('}');
        }
        jsItems.append(']');
        int total = imgs.size() + vids.size();

        StringBuilder sb = new StringBuilder();
        sb.append("<!DOCTYPE html><html lang=\"zh-CN\"><head><meta charset=\"utf-8\"><link rel=\"stylesheet\" href=\"/ui-enhance.css\"><script src=\"/ui-enhance.js\" defer></script>")
          .append("<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">")
          .append("<meta name=\"robots\" content=\"noindex,nofollow\">")
          .append("<title>").append(escapeHtml(nick)).append(" 的收藏夹</title>")
          .append("<link rel=\"stylesheet\" href=\"/mui-player.min.css\">")
          .append("<style>")
          .append("*{box-sizing:border-box;margin:0;padding:0}")
          .append("html{color-scheme:light}") // 分享页固定浅色配色，声明 light 可阻止手机浏览器「强制深色」反转颜色
                .append("body{background:#f7f4f6;color:#3a2a2a;font-family:-apple-system,'Segoe UI','Microsoft YaHei',sans-serif;-webkit-font-smoothing:antialiased}")
          .append(".wrap{max-width:1080px;margin:0 auto;padding:24px 18px 64px}")
          .append(".hd{display:flex;align-items:center;gap:14px;flex-wrap:wrap;padding:18px 20px;background:#fff;border:1px solid #f0e2e6;border-radius:16px;margin-bottom:16px}")
          .append(".hd .av{width:52px;height:52px;border-radius:50%;object-fit:cover;border:2px solid #e080a0;flex-shrink:0;background:#f2ecee}")
          .append(".hd .avph{width:52px;height:52px;border-radius:50%;background:#f2ecee;border:2px solid #e080a0;display:flex;align-items:center;justify-content:center;font-size:22px;flex-shrink:0}")
          .append(".hd .txt{flex:1;min-width:0}")
          .append(".hd h1{font-size:18px;line-height:1.35}")
          .append(".hd .meta{color:#9a8585;font-size:12.5px;margin-top:5px}")
          .append(".chips{display:flex;gap:8px;flex-wrap:wrap;margin-bottom:16px}")
          .append(".chips button{padding:7px 15px;border-radius:999px;border:1px solid #f0d0d8;background:#fff;color:#8a7070;font-size:12.5px;cursor:pointer;transition:.15s}")
          .append(".chips button.on{background:linear-gradient(135deg,#e080a0,#d06080);border-color:transparent;color:#fff;font-weight:600}")
          // 卡片样式与图床「我的收藏夹」保持一致：1:1 缩略图 + ⭐ + 名称/大小 + 分类行 + 操作按钮
          .append(".grid{display:grid;grid-template-columns:repeat(auto-fill,minmax(160px,1fr));gap:12px}")
          .append(".img-card{background:#fff;border:1px solid #eee3e6;border-radius:10px;overflow:hidden;transition:.2s;position:relative;cursor:pointer}")
          .append(".img-card:hover{border-color:#e3a6bb;transform:translateY(-2px)}")
          .append(".img-card .thumb{width:100%;aspect-ratio:1/1;object-fit:cover;display:block;background:#f2ecee;cursor:pointer;-webkit-user-select:none;user-select:none}")
          .append(".img-card.video-card .thumb{object-fit:contain;background:#000}")
          .append(".img-card .img-info{padding:8px 10px;font-size:11px;color:#8a7070;display:flex;justify-content:space-between;align-items:center;gap:6px}")
          .append(".img-card .img-info .name{flex:1;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}")
          .append(".img-card .kindline{padding:0 10px 4px;font-size:10px;color:#d06080}")
          .append(".img-card .img-actions{display:flex;gap:4px;padding:0 8px 8px;flex-wrap:nowrap}")
          .append(".img-card .img-actions button{flex:1 1 0;min-width:0;padding:5px 2px;border-radius:6px;font-size:10.5px;line-height:1.35;white-space:nowrap;overflow:hidden;text-overflow:ellipsis;border:1px solid #f0d0d8;background:transparent;color:#8a7070;cursor:pointer;font-family:inherit;transition:.2s}")
          .append(".img-card .img-actions button:hover{border-color:#e080a0;color:#d06080}")
          .append(".img-card .img-actions .del:hover{border-color:#f44336;color:#f44336}")
          .append(".fav-star{position:absolute;top:6px;left:6px;width:22px;height:22px;border-radius:6px;display:flex;align-items:center;justify-content:center;font-size:13px;z-index:4;pointer-events:none;background:rgba(0,0,0,.4);color:#ffd54f;line-height:1;box-shadow:0 1px 4px rgba(0,0,0,.3)}")
          .append(".video-thumb-wrap{position:relative;aspect-ratio:1/1;background:#000;overflow:hidden}")
          .append(".video-thumb-wrap .thumb{width:100%;height:100%;object-fit:contain;background:#000;display:block;aspect-ratio:auto}")
          .append(".play-overlay{position:absolute;inset:0;display:flex;align-items:center;justify-content:center;pointer-events:none}")
          .append(".play-overlay span{width:46px;height:46px;border-radius:50%;background:rgba(0,0,0,.55);color:#fff;display:flex;align-items:center;justify-content:center;font-size:17px;border:1px solid rgba(255,255,255,.35);transition:.2s;padding-left:3px}")
          .append(".img-card.video-card:hover .play-overlay span{background:#e080a0;border-color:#e080a0;transform:scale(1.08)}")
          // 选择模式：卡片右上角常驻小方块，选中打勾、未选留空；选中卡片整体描边高亮
          .append(".img-card .ck{position:absolute;top:6px;right:6px;width:22px;height:22px;border-radius:6px;border:2px solid rgba(255,255,255,.92);background:rgba(0,0,0,.38);color:transparent;font-size:13px;font-weight:700;line-height:18px;text-align:center;box-shadow:0 1px 4px rgba(0,0,0,.28);opacity:0;transform:scale(.7);transition:.15s;pointer-events:none;z-index:5}")
          .append("body.picking .img-card .ck{opacity:1;transform:scale(1)}")
          .append(".img-card.sel{outline:3px solid #e080a0;outline-offset:-3px}")
          .append(".img-card.sel .ck{background:#c04a70;border-color:#c04a70;color:#fff}")
          // 视频播放弹窗（与图床视频弹窗同款）
          .append(".vm-overlay{position:fixed;inset:0;background:rgba(0,0,0,.85);z-index:1000;display:none;align-items:center;justify-content:center;padding:24px;overflow:hidden;overscroll-behavior:contain}")
          .append(".vm-overlay.on{display:flex}")
          .append(".vm-box{position:relative;background:#fff;border:1px solid #f0e2e6;border-radius:14px;width:min(960px,100%);max-height:calc(100vh - 48px);max-height:calc(100dvh - 48px);overflow:hidden;box-shadow:0 20px 60px rgba(0,0,0,.5);display:flex;flex-direction:column}")
          .append(".vm-stage{position:relative;z-index:0;flex:0 1 auto;width:100%;aspect-ratio:16/9;max-height:calc(100vh - 200px);max-height:calc(100dvh - 200px);background:#000;overflow:hidden}")
          .append("#vmMui{width:100%!important;height:100%!important;min-height:0;background:#000;overflow:hidden}")
          .append("#vmMui .m-player,#vmMui .player-wrapper{width:100%!important;height:100%!important;max-width:100%!important;max-height:100%!important}")
          .append("#vmMui video{max-width:100%!important;max-height:100%!important}")
          .append("@media(min-width:601px){.vm-stage{max-height:560px}}")
          .append("#vmMui .mplayer-header{display:none!important}")
          .append(".vm-vposter{position:relative;width:100%;height:100%;min-height:200px;background:#000;display:flex;align-items:center;justify-content:center;cursor:pointer}")
          .append(".vm-vposter img,.vm-vposter video{width:100%;height:100%;object-fit:contain;background:#000;display:block}")
          .append(".vm-vposter .vplay{position:absolute;inset:0;display:flex;flex-direction:column;align-items:center;justify-content:center;gap:8px;color:#fff;transition:.2s;pointer-events:none}")
          .append("#vmMui{--vmPlay:72px}")
          .append("@media(max-width:600px){#vmMui{--vmPlay:56px}}")
          .append("@media(max-width:400px){#vmMui{--vmPlay:48px}}")
          .append(".vm-vposter .vplay span{width:var(--vmPlay,72px);height:var(--vmPlay,72px);border-radius:50%;background:rgba(0,0,0,.5);border:2px solid rgba(255,255,255,.72);display:flex;align-items:center;justify-content:center;font-size:calc(var(--vmPlay,72px) * .42);transition:.2s}")
          .append(".vm-vposter .vplay em{font-style:normal;font-size:12.5px;opacity:.92;white-space:nowrap}")
          .append(".vm-vposter:hover .vplay span{background:#e080a0;border-color:#e080a0;transform:scale(1.06)}")
          .append(".vm-info{display:flex;justify-content:space-between;align-items:center;gap:12px;padding:14px 16px;flex-wrap:wrap}")
          .append(".vm-title{font-size:14px;font-weight:600;overflow:hidden;text-overflow:ellipsis;white-space:nowrap;max-width:100%}")
          .append(".vm-meta{font-size:11px;color:#9a8585;margin-top:3px;white-space:nowrap}")
          .append(".vm-title-row{display:flex;align-items:center;gap:6px;min-width:0}")
          .append(".vm-actions{display:flex;gap:8px;flex-shrink:0}")
          .append(".vm-actions button{padding:6px 14px;border-radius:8px;font-size:12px;border:1px solid #f0d0d8;background:transparent;color:#6a5555;cursor:pointer;font-family:inherit;transition:.2s}")
          .append(".vm-actions button:hover{border-color:#e080a0;color:#d06080}")
          .append(".vm-actions button.on{background:#e080a0;border-color:#e080a0;color:#fff}")
          .append(".vm-close{position:absolute;top:8px;right:8px;width:32px;height:32px;border-radius:50%;background:rgba(255,255,255,.92);border:1px solid #f0e2e6;color:#6a5555;font-size:16px;cursor:pointer;z-index:1200;line-height:1;display:flex;align-items:center;justify-content:center;transition:.2s;box-shadow:0 2px 10px rgba(0,0,0,.45)}")
          .append(".vm-close:hover{border-color:#f44336;color:#f44336}")
          .append(".chipsrow{display:flex;align-items:center;gap:8px;flex-wrap:wrap;margin-bottom:16px}")
          .append(".chipsrow .chips{margin-bottom:0}")
          .append(".rowacts{margin-left:auto;display:flex;align-items:center;gap:8px;flex-wrap:wrap}")
          .append(".pill{padding:7px 15px;border-radius:999px;border:1px solid #f0d0d8;background:#fff;color:#8a7070;font-size:12.5px;font-weight:600;cursor:pointer;font-family:inherit;transition:.15s;display:inline-flex;align-items:center;gap:5px;line-height:1.4}")
          .append(".pill:hover{border-color:#e080a0;color:#d06080}")
          .append(".pill.on{background:#f7e9ee;border-color:#e080a0;color:#c04a70}")
          .append(".pill.pri{background:linear-gradient(135deg,#e080a0,#d06080);border-color:transparent;color:#fff}")
          .append(".pill.pri:hover{color:#fff;filter:brightness(1.05)}")
          .append(".pill:disabled{opacity:.45;cursor:not-allowed}")
          .append(".pickonly{display:none}")
          .append("body.picking .pickonly{display:inline-flex}")
          .append(".pill .cnt{opacity:.85;font-variant-numeric:tabular-nums}")
          .append(".tb{display:flex;align-items:center;gap:9px;flex-wrap:wrap;margin-bottom:14px;background:#fff;border:1px solid #f0e2e6;border-radius:12px;padding:10px 12px}")
          .append(".tb label{font-size:12px;color:#9a8585}")
          .append(".tb select{height:32px;border-radius:8px;border:1px solid #f0d0d8;background:#fff;color:#6a5555;font-size:12.5px;padding:0 9px;cursor:pointer;outline:none}")
          .append(".tb .dbtn{height:32px;padding:0 11px;border-radius:8px;border:1px solid #f0d0d8;background:#fff;color:#6a5555;font-size:12.5px;cursor:pointer}")
          .append(".tb .dbtn:hover{border-color:#e080a0;color:#d06080}")
          .append(".tb .sp{flex:1}")
          .append(".tb .pinfo{font-size:11.5px;color:#a89191}")
          .append(".pgr{display:flex;align-items:center;justify-content:center;gap:6px;flex-wrap:wrap;margin-top:20px}")
          .append(".pgr:empty{display:none}")
          .append(".pgr button{min-width:32px;height:32px;padding:0 10px;border-radius:8px;border:1px solid #f0d0d8;background:#fff;color:#8a7070;font-size:12.5px;cursor:pointer}")
          .append(".pgr button:hover:not(:disabled){border-color:#e080a0;color:#d06080}")
          .append(".pgr button.on{background:linear-gradient(135deg,#e080a0,#d06080);border-color:transparent;color:#fff;font-weight:600}")
          .append(".pgr button:disabled{opacity:.4;cursor:not-allowed}")
          .append(".pgr .pjump{display:flex;align-items:center;gap:5px;font-size:12px;color:#9a8585;margin-left:6px}")
          .append(".pgr .pjump input{width:52px;height:30px;text-align:center;border-radius:7px;border:1px solid #f0d0d8;background:#fff;color:#6a5555;font-size:12.5px;outline:none}")
          .append(".empty{text-align:center;padding:72px 20px;color:#a89191;font-size:14px;background:#fff;border:1px solid #f0e2e6;border-radius:16px;grid-column:1/-1}")
          .append(":root{--vm-veil:rgba(20,12,14,.72)}")
          .append(".ov{position:fixed;inset:0;background:var(--vm-veil,rgba(20,12,14,.9));-webkit-backdrop-filter:blur(6px);backdrop-filter:blur(6px);z-index:900;display:none;align-items:center;justify-content:center;padding:22px}")
          .append(".ov.on{display:flex}")
          // 关闭按钮固定在视口右上角并用最高层级：视频播放器（MuiPlayer）自带控件层会盖住 .box 里的按钮
          .append(".pvx{position:absolute;top:10px;right:10px;width:36px;height:36px;border-radius:50%;border:none;background:rgba(0,0,0,.5);color:#fff;font-size:17px;line-height:1;cursor:pointer;z-index:9999;display:flex;align-items:center;justify-content:center;box-shadow:0 4px 14px rgba(0,0,0,.35)}")
          .append(".pvx:hover{background:#e080a0}")
          .append("@media(max-width:600px){:root{--vm-veil:rgba(20,12,14,.42)}.ov{padding:10px}.ov .box{max-height:calc(100vh - 20px);max-height:calc(100dvh - 20px)}.ov .stage{aspect-ratio:4/3;max-height:calc(100vh - 150px);max-height:calc(100dvh - 150px)}}")
          .append(".pvbox{position:relative;background:#fff;border-radius:16px;width:min(560px,100%);max-height:92vh;overflow:auto;padding:44px 18px 16px;box-shadow:0 24px 70px rgba(0,0,0,.45)}")
          .append(".pvprev{display:flex;align-items:center;justify-content:center;gap:10px}")
          .append(".pvnav{flex:0 0 32px;width:32px;height:48px;border-radius:8px;border:1px solid #f0d0d8;background:#fff;color:#8a7070;cursor:pointer;font-size:18px;line-height:1}")
          .append(".pvnav:hover:not(:disabled){border-color:#e080a0;color:#d06080}")
          .append(".pvnav:disabled{opacity:.35;cursor:not-allowed}")
          .append(".pvimg{position:relative;flex:1;min-width:0;display:flex;align-items:center;justify-content:center}")
          .append(".pvimg img{max-width:100%;max-height:46vh;border-radius:10px;display:block;background:#f6f1f3}")
          .append(".pvfs{position:absolute;right:6px;bottom:6px;width:32px;height:32px;border-radius:50%;border:1px solid rgba(255,255,255,.4);background:rgba(0,0,0,.5);color:#fff;cursor:pointer;font-size:14px;line-height:1}")
          .append(".pvfs:hover{background:#e080a0}")
          .append(".pvfav{position:absolute;left:6px;bottom:6px;padding:5px 11px;border-radius:999px;border:1px solid rgba(255,255,255,.35);background:rgba(0,0,0,.5);color:#fff;font-size:12px;font-weight:600;cursor:pointer;line-height:1.4}")
          .append(".pvfav.on{background:#e080a0;border-color:#e080a0}")
          .append(".pvcnt{text-align:center;font-size:12px;color:#9a8585;margin:10px 0 12px}")
          .append(".pvlink{display:flex;align-items:center;gap:8px;margin-bottom:9px}")
          .append(".pvlink .lb{flex:0 0 52px;font-size:12px;color:#9a8585;text-align:right}")
          .append(".pvlink input{flex:1;min-width:0;height:32px;border-radius:8px;border:1px solid #f0d0d8;background:#fff;color:#6a5555;font-size:12px;padding:0 9px;outline:none}")
          .append(".pvlink input:focus{border-color:#e080a0}")
          .append(".pvlink button{flex:0 0 auto;height:32px;padding:0 12px;border-radius:8px;border:1px solid #f0d0d8;background:#fff;color:#8a7070;font-size:12px;cursor:pointer}")
          .append(".pvlink button:hover{border-color:#e080a0;color:#d06080}")
          .append(".toast{position:fixed;left:50%;bottom:44px;transform:translateX(-50%);background:#3a2a2a;color:#fff;padding:10px 20px;border-radius:10px;font-size:13px;z-index:10000;opacity:0;transition:.2s;pointer-events:none}")
          .append(".fsx{position:fixed;inset:0;background:#000;z-index:1000;display:none;align-items:center;justify-content:center;overflow:hidden}")
          .append(".fsx.on{display:flex}")
          .append(".fsimg{max-width:92%;max-height:82%;user-select:none;transform-origin:center center;cursor:grab;border-radius:6px}")
          .append(".fsclose{position:absolute;top:16px;right:20px;width:40px;height:40px;border-radius:50%;border:none;background:rgba(255,255,255,.15);color:#fff;font-size:18px;cursor:pointer;z-index:10}")
          .append(".fsclose:hover{background:#e080a0}")
          .append(".fscount{position:absolute;bottom:74px;right:22px;color:#fff;font-size:13px;background:rgba(0,0,0,.45);padding:4px 10px;border-radius:6px;z-index:10}")
          .append(".fsbar{position:absolute;bottom:20px;left:50%;transform:translateX(-50%);display:flex;gap:12px;align-items:center;background:rgba(0,0,0,.6);border-radius:12px;padding:10px 18px;z-index:10}")
          .append(".fsbar button{width:36px;height:36px;border-radius:50%;border:none;background:rgba(255,255,255,.15);color:#fff;font-size:16px;cursor:pointer;line-height:1}")
          .append(".fsbar button:hover{background:#e080a0}")
          .append(".fsbar .fsdl{width:auto;padding:8px 16px;border-radius:8px;background:linear-gradient(135deg,#e080a0,#d06080);font-size:13px;text-decoration:none;display:inline-flex;align-items:center;color:#fff}")
          .append(".hdtag{display:inline-flex;align-items:center;gap:5px;margin-right:2px;font-size:12.5px;font-weight:600;color:#8a7070;max-width:170px;overflow:hidden;white-space:nowrap}")
          .append(".hdtag .ok{color:#2f9e44;font-weight:700}")
          .append(".btn{display:inline-flex;align-items:center;gap:6px;padding:8px 14px;border-radius:10px;font-size:13px;font-weight:600;border:1px solid #f0d0d8;background:#fff;color:#8a7070;cursor:pointer;transition:.18s;text-decoration:none}")
          .append(".hdtag .nm{overflow:hidden;text-overflow:ellipsis;white-space:nowrap}")
          .append(".btn.logout{color:#e03131;border-color:#f3bcbc;background:#fff}")
          .append(".btn.logout:hover{background:#fff5f5;border-color:#e03131;color:#e03131}")
          .append(".toast.on{opacity:1}")
          .append(".ft{text-align:center;color:#bda9a9;font-size:11.5px;margin-top:26px}")
          .append("@media(max-width:600px){.wrap{padding:14px 12px 48px}.hd{padding:14px;border-radius:14px}.chipsrow{gap:8px}.rowacts{margin-left:0;width:100%}.rowacts .pill{flex:1;justify-content:center}.grid{grid-template-columns:repeat(auto-fill,minmax(136px,1fr));gap:10px}.ov{padding:10px}.vm-overlay{padding:12px}.vm-box{max-height:calc(100vh - 24px);max-height:calc(100dvh - 24px)}.vm-stage{min-height:150px}}")
          .append("</style></head><body><div class=\"wrap\">")
          .append("<div class=\"hd\">");
        if (!avatarPath.isEmpty()) {
            sb.append("<img class=\"av\" src=\"/").append(escapeHtml(avatarPath)).append("\" alt=\"\">");
        } else {
            sb.append("<div class=\"avph\">👤</div>");
        }
        sb.append("<div class=\"txt\"><h1>⭐ ").append(escapeHtml(nick)).append(" 的收藏夹</h1>")
          .append("<div class=\"meta\">共 ").append(total).append(" 项 · 图片 ").append(imgs.size())
          .append(" · 视频 ").append(vids.size()).append("</div></div>")
          .append("<div class=\"hacts\">")
          .append("<span class=\"hdtag\" id=\"hdrUser\" style=\"display:none;margin-right:8px\"></span>")
          .append("<button class=\"btn\" id=\"loginBtn\" onclick=\"showLoginModal()\" style=\"display:none\">👤 登录</button>")
          .append("<button class=\"btn logout\" id=\"logoutBtn\" onclick=\"shareLogout()\" style=\"display:none\">登出</button>")
          .append("</div>")
          .append("</div>")
          .append("<div class=\"chipsrow\"><div class=\"chips\"><button onclick=\"setF('all',this)\">全部 ").append(total).append("</button>")
          .append("<button class=\"on\" onclick=\"setF('image',this)\">🖼️ 图片 ").append(imgs.size()).append("</button>")
          .append("<button onclick=\"setF('video',this)\">🎬 视频 ").append(vids.size()).append("</button></div>")
          .append("<div class=\"rowacts\">")
          .append("<button class=\"pill\" id=\"zipBtn\" onclick=\"toggleZipPick()\">☑️ 批量下载</button>")
          .append("<button class=\"pill pickonly\" id=\"pickAllBtn\" onclick=\"pickAll()\">全选本页</button>")
          .append("<button class=\"pill pri pickonly\" id=\"selGo\" onclick=\"confirmZip()\" disabled>⬇ 下载所选（<span class=\"cnt\" id=\"selCnt\">0</span>）</button>")
          .append("</div></div>")
          .append("<div class=\"tb\"><label>排序</label>")
          .append("<select id=\"sortKey\" onchange=\"applySort()\"><option value=\"time\">上传时间</option><option value=\"name\">名称首字母</option><option value=\"fav\">收藏数</option><option value=\"size\">文件大小</option></select>")
          .append("<button class=\"dbtn\" id=\"sortDir\" onclick=\"toggleDir()\">↓ 倒序</button>")
          .append("<span class=\"sp\"></span><span class=\"pinfo\" id=\"pinfo\"></span></div>")
          .append("<div class=\"grid\" id=\"grid\"></div>")
          .append("<div class=\"pgr\" id=\"pgr\"></div>")
          .append("<div class=\"ft\">").append(escapeHtml(siteTitle())).append(" · 收藏夹分享</div></div>")
          .append("<div class=\"vm-overlay\" id=\"videoModal\" onclick=\"if(event.target===this)closeVideoPlayer()\">")
          .append("<div class=\"vm-box\">")
          .append("<button class=\"vm-close\" onclick=\"closeVideoPlayer()\" title=\"关闭 (Esc)\">✕</button>")
          .append("<div class=\"vm-stage\"><div id=\"vmMui\"></div></div>")
          .append("<div class=\"vm-info\"><div style=\"min-width:0\">")
          .append("<div class=\"vm-title-row\"><div class=\"vm-title\" id=\"vmTitle\"></div></div>")
          .append("<div class=\"vm-meta\" id=\"vmMeta\"></div></div>")
          .append("<div class=\"vm-actions\">")
          .append("<button id=\"vmDlBtn\">⬇️ 保存</button>")
          .append("<button id=\"vmLinkBtn\">🔗 复制链接</button>")
          .append("<button id=\"vmFavBtn\">⭐ 收藏</button>")
          .append("</div></div></div></div>")
          .append("<div class=\"ov\" id=\"pv\" onclick=\"if(event.target===this)closeItem()\">")
          .append("<div class=\"pvbox\" id=\"pvImgBox\">")
          .append("<button class=\"pvx\" onclick=\"closeItem()\" title=\"关闭\">✕</button>")
          .append("<div class=\"pvprev\">")
          .append("<button class=\"pvnav\" id=\"pvPrev\" onclick=\"prevItem()\" title=\"上一张\">‹</button>")
          .append("<div class=\"pvimg\">")
          .append("<img id=\"pvImg\" src=\"\" alt=\"预览\">")
          .append("<button class=\"pvfs\" onclick=\"fsOpen()\" title=\"全屏预览\">🔍</button>")
          .append("<button class=\"pvfav\" id=\"pvFav\" onclick=\"toggleFav()\" title=\"收藏 / 取消收藏\">⭐ 收藏</button>")
          .append("</div>")
          .append("<button class=\"pvnav\" id=\"pvNext\" onclick=\"nextItem()\" title=\"下一张\">›</button>")
          .append("</div>")
          .append("<div class=\"pvcnt\" id=\"pvCount\"></div>")
          .append("<div class=\"pvlink\"><span class=\"lb\">URL</span><input id=\"pvUrl\" readonly onclick=\"this.select()\"><button onclick=\"copyVal('pvUrl')\">复制</button></div>")
          .append("<div class=\"pvlink\"><span class=\"lb\" title=\"始终以 .png/.jpg 等真实扩展名结尾的直链\">带后缀</span><input id=\"pvExt\" readonly onclick=\"this.select()\"><button onclick=\"copyVal('pvExt')\">复制</button></div>")
          .append("</div></div>")
          .append("<div class=\"fsx\" id=\"fsx\">")
          .append("<button class=\"fsclose\" onclick=\"fsClose()\" title=\"关闭\">✕</button>")
          .append("<img class=\"fsimg\" id=\"fsImg\" src=\"\" alt=\"\">")
          .append("<div class=\"fscount\" id=\"fsCount\"></div>")
          .append("<div class=\"fsbar\"><button onclick=\"fsPrev()\" title=\"上一张\">‹</button>")
          .append("<a class=\"fsdl\" id=\"fsDl\" href=\"#\" download>⬇ 下载</a>")
          .append("<button onclick=\"fsNext()\" title=\"下一张\">›</button></div></div>")
          .append("<div class=\"toast\" id=\"toast\"></div>")
          .append("<script>var ZIPURL=").append(jsStr("/fav/" + prof.shareId + "/zip")).append(",ZIP_TIP=").append(jsStr("正在打包，请稍候…"))
          .append(",ZIP_EMPTY=").append(jsStr("这里还没有内容"))
          .append(";var ITEMS=").append(jsItems).append(";var F='image',_mp=null;")
          .append("function esc(s){var d=document.createElement('div');d.textContent=s==null?'':s;return d.innerHTML}")
           .append("var SK='time',SD='desc',WSTART=1,WEND=1,PS=24,VIEW=[];")
           .append("function pageSize(){var g=document.getElementById('grid');var c=1;if(g){var st=getComputedStyle(g).gridTemplateColumns||'';var parts=st.split(' ').filter(Boolean);if(parts.length>1&&parts[0]!=='none'){c=parts.length}else{var minw=window.innerWidth<=600?136:168;var gap=window.innerWidth<=600?10:14;c=Math.max(1,Math.floor(((g.clientWidth||960)+gap)/(minw+gap)))}}var rows=window.innerWidth<=700?30:10;return Math.max(1,c*rows)}")
           .append("function resetWin(){WSTART=1;WEND=1}")
           .append("function winRange(total){var pages=Math.max(1,Math.ceil(total/PS));var s=Math.min(Math.max(1,WSTART|0),pages);var e=Math.min(Math.max(s,WEND|0),pages);WSTART=s;WEND=e;return{pages:pages,start:s,end:e}}")
           .append("function applySort(){SK=document.getElementById('sortKey').value;resetWin();render()}")
           .append("function toggleDir(){SD=SD==='asc'?'desc':'asc';document.getElementById('sortDir').textContent=(SD==='desc'?'↓ 倒序':'↑ 正序');resetWin();render()}")
           .append("function render(){var g=document.getElementById('grid');var d=SD==='asc'?1:-1;")
           .append("VIEW=ITEMS.filter(function(x){return F==='all'||x.kind===F}).sort(function(a,b){var r=0;")
           .append("if(SK==='name')r=String(a.name).localeCompare(String(b.name),'zh-CN');")
           .append("else if(SK==='size')r=(a.sz||0)-(b.sz||0);")
           .append("else if(SK==='fav')r=(a.fav||0)-(b.fav||0);")
           .append("else r=String(a.time||'').localeCompare(String(b.time||''));return r*d});")
           .append("PS=pageSize();var w=winRange(VIEW.length);var pages=w.pages;")
           .append("if(!VIEW.length){g.innerHTML='<div class=\"empty\">这个分类还没有内容</div>';document.getElementById('pgr').innerHTML='';document.getElementById('pinfo').textContent='';return}")
           .append("var sIdx=(w.start-1)*PS,eIdx=Math.min(VIEW.length,w.end*PS);var sl=VIEW.slice(sIdx,eIdx);")
           .append("g.innerHTML=sl.map(function(x,i){var idx=ITEMS.indexOf(x);")
           .append("var inner;if(x.kind==='video'){var vt=x.thumb?('<img class=\"thumb\" src=\"'+x.thumb+'\" alt=\"\" loading=\"lazy\">'):('<video class=\"thumb\" src=\"'+x.url+'#t=0.5\" preload=\"metadata\" muted playsinline disablepictureinpicture onerror=\"this.remove()\"></video>');inner='<div class=\"video-thumb-wrap\">'+vt+'<div class=\"play-overlay\"><span>▶</span></div></div>'}else{inner='<img class=\"thumb\" src=\"'+x.url+'\" alt=\"\" loading=\"lazy\">'}")
           .append("var _oc=_pick?(\"togglePick('\"+x.id+\"')\"):('openItem('+idx+')');")
           .append("var acts=x.kind==='video'?('<button onclick=\"event.stopPropagation();openItem('+idx+')\">▶ 播放</button>'):('<button onclick=\"event.stopPropagation();downloadItem('+idx+')\">⬇ 下载</button>');")
           .append("if(_token){if(_favs[x.id])acts+='<button class=\"del\" onclick=\"event.stopPropagation();toggleFavItem(\\''+x.id+'\\',\\''+x.kind+'\\')\" title=\"取消收藏\">✖ 取消</button>';")
           .append("else acts+='<button onclick=\"event.stopPropagation();toggleFavItem(\\''+x.id+'\\',\\''+x.kind+'\\')\" title=\"加入我的收藏夹\">⭐ 收藏</button>'}")
           .append("var star=_favs[x.id]?'<div class=\"fav-star\">⭐</div>':'';")
           .append("return '<div class=\"img-card'+(x.kind==='video'?' video-card':'')+'\" onclick=\"'+_oc+'\"><span class=\"ck\">✓</span>'+star+inner")
           .append("+'<div class=\"img-info\"><span class=\"name\" title=\"'+esc(x.name)+'\">'+esc(x.name)+'</span><span>'+esc(x.size)+'</span></div>'")
           .append("+'<div class=\"kindline\">'+(x.kind==='video'?'🎬 视频':'🖼️ 图片')+'</div>'")
           .append("+'<div class=\"img-actions\">'+acts+'</div></div>'}).join('');")
           .append("document.getElementById('pinfo').textContent='共 '+VIEW.length+' 项 · 第 '+(w.start===w.end?String(w.start):(w.start+'–'+w.end))+' / '+pages+' 页'+(w.end<pages?'（已显示 '+eIdx+' 项）':'');")
           .append("renderPager(w.start,w.end,pages);syncPick()}")
           .append("function renderPager(s,e,pages){var el=document.getElementById('pgr');if(!el)return;")
           .append("if(pages<=1){el.innerHTML='';return}")
           .append("var h='<button onclick=\"goPage('+(s-1)+')\"'+(s<=1?' disabled':'')+'>‹ 上一页</button>';")
           .append("var list=[];for(var p=1;p<=pages;p++){if(p===1||p===pages||Math.abs(p-e)<=1||Math.abs(p-s)<=1)list.push(p);else if(list[list.length-1]!=='...')list.push('...')}")
           .append("for(var i=0;i<list.length;i++){var p=list[i];if(p==='...'){h+='<span style=\"color:#bda9a9;padding:0 2px\">…</span>'}else{h+='<button class=\"'+((p>=s&&p<=e)?'on':'')+'\" onclick=\"goPage('+p+')\">'+p+'</button>'}}")
           .append("h+='<button onclick=\"goPage('+(e+1)+')\"'+(e>=pages?' disabled':'')+'>下一页 ›</button>';")
           .append("if(e<pages)h+='<button class=\"more\" onclick=\"loadMore()\">继续加载 ↓（还有 '+Math.max(0,VIEW.length-e*PS)+' 项）</button>';")
           .append("h+='<span class=\"pjump\">跳到 <input id=\"pgIn\" type=\"number\" min=\"1\" max=\"'+pages+'\" value=\"'+s+'\" onkeydown=\"if(event.keyCode===13)jumpPage()\"> 页 <button onclick=\"jumpPage()\">前往</button></span>';")
           .append("el.innerHTML=h}")
           .append("function goPage(n){var pages=Math.max(1,Math.ceil(VIEW.length/PS));n=Math.max(1,Math.min(pages,n|0));if(n===WSTART&&n===WEND)return;WSTART=n;WEND=n;render();var g=document.getElementById('grid');if(g&&g.scrollIntoView){try{g.scrollIntoView({behavior:'smooth',block:'start'})}catch(e){}}}")
           .append("function loadMore(){var pages=Math.max(1,Math.ceil(VIEW.length/PS));if(WEND>=pages)return;if(WEND<WSTART)WEND=WSTART;WEND=WEND+1;render()}")
           .append("function jumpPage(){var el=document.getElementById('pgIn');if(!el)return;goPage(parseInt(el.value,10)||1)}")
           .append("function setF(f,el){F=f;resetWin();document.querySelectorAll('.chips button').forEach(function(b){b.classList.remove('on')});el.classList.add('on');render()}")
          .append("var _cur=-1,_favs={},_vmItem=null,_vmPending=null,SELF=false,OWNER=").append(jsStr(prof.username)).append(";")
          .append("function copyText(t){var ok=function(){toast('✅ 已复制')};var fb=function(){try{var i=document.createElement('textarea');i.value=t;document.body.appendChild(i);i.select();document.execCommand('copy');i.remove();ok()}catch(e){toast('复制失败，请手动选择')}};if(navigator.clipboard&&navigator.clipboard.writeText){navigator.clipboard.writeText(t).then(ok,fb)}else{fb()}}")
          .append("function downloadItem(i){var it=ITEMS[i];if(!it)return;var a=document.createElement('a');a.href=it.url;a.setAttribute('download',it.name||'');document.body.appendChild(a);a.click();a.remove()}")
          .append("function removeFromList(id){ITEMS=ITEMS.filter(function(x){return x.id!==id});var nf=document.querySelectorAll('.chips button');var n0=ITEMS.length;")
          .append("if(nf[0])nf[0].textContent='全部 '+n0;if(nf[1])nf[1].textContent='🖼️ 图片 '+ITEMS.filter(function(x){return x.kind==='image'}).length;if(nf[2])nf[2].textContent='🎬 视频 '+ITEMS.filter(function(x){return x.kind==='video'}).length}")
          .append("function toggleFavItem(id,kind){var t=null;try{t=localStorage.getItem('xingyue_token')}catch(e){}if(!t){toast('请先登录图床再收藏');return}")
          .append("fetch('/api/image-host/favorite',{method:'POST',headers:{'X-Auth-Token':t,'Content-Type':'application/json'},body:JSON.stringify({id:id,type:kind})})")
          .append(".then(function(r){return r.json()}).then(function(d){if(d&&d.ok){_favs[id]=d.favorited?1:0;")
          .append("if(!d.favorited&&SELF)removeFromList(id);")
          .append("if(_vmItem&&_vmItem.id===id)updateVmFav();if(_cur>=0&&ITEMS[_cur]&&ITEMS[_cur].id===id)setFavBtn(ITEMS[_cur]);render();toast(d.favorited?'⭐ 已加入我的收藏夹':'已取消收藏')}else{toast((d&&d.error)||'操作失败')}}).catch(function(){toast('操作失败')})}")
          // 视频弹窗：与图床同款，先出封面、点了才真正创建播放器
          .append("function openVideoPlayer(it){_vmItem=it;")
          .append("document.getElementById('vmTitle').textContent=it.name;")
          .append("document.getElementById('vmMeta').textContent=it.size;")
          .append("document.getElementById('vmLinkBtn').onclick=function(){copyText(location.origin+it.url)};")
          .append("document.getElementById('vmDlBtn').onclick=function(){downloadItem(ITEMS.indexOf(it))};")
          .append("document.getElementById('vmFavBtn').onclick=toggleFavVideo;")
          .append("updateVmFav();document.getElementById('videoModal').classList.add('on');")
          .append("destroyVideoPlayer();_vmPending=it;renderVideoPoster(it)}")
          .append("function updateVmFav(){var b=document.getElementById('vmFavBtn');if(!b)return;if(!_token){b.style.display='none';return}b.style.display='';var on=!!(_vmItem&&_favs[_vmItem.id]);b.textContent=on?'⭐ 已收藏':'⭐ 收藏';b.classList.toggle('on',on)}")
          .append("function toggleFavVideo(){var it=_vmItem;if(!it)return;toggleFavItem(it.id,'video')}")
          .append("function renderVideoPoster(v){var box=document.getElementById('vmMui');if(!box)return;box.innerHTML='';")
          .append("var fill='width:100%;height:100%;object-fit:contain;background:#000;display:block';")
          .append("var p=v.thumb?('<img src=\"'+esc(v.thumb)+'\" alt=\"\" style=\"'+fill+'\">'):('<video src=\"'+esc(v.url)+'#t=0.1\" preload=\"metadata\" muted playsinline disablepictureinpicture style=\"'+fill+';pointer-events:none\"></video>');")
          .append("var wr=document.createElement('div');wr.className='vm-vposter';wr.id='vmPoster';")
          .append("wr.innerHTML=p+'<div class=\"vplay\"><span>▶</span><em>点击播放</em></div>';")
          .append("wr.onclick=startVideoPlayback;box.appendChild(wr)}")
          .append("function startVideoPlayback(){var v=_vmPending;if(!v)return;_vmPending=null;")
          .append("var box=document.getElementById('vmMui');if(box)box.innerHTML='';destroyVideoPlayer();")
          .append("var u=(v.url||'').toLowerCase();var parse;")
          .append("if(u.indexOf('.m3u8')!==-1&&typeof Hls==='function'&&Hls.isSupported()){parse={type:'hls',loader:Hls}}")
          .append("else if(u.indexOf('.flv')!==-1&&typeof flvjs!=='undefined'&&flvjs.isSupported()){parse={type:'flv',loader:flvjs,config:{cors:true}}}")
          .append("else if(u.indexOf('.mpd')!==-1&&window.dashjs){parse={customKernel:function(video,src){var dp=dashjs.MediaPlayer().create();dp.initialize(video,src,false);window._dash=dp}}}")
          .append("var cfg={container:'#vmMui',src:v.url,autoplay:true,height:'100%',autoFit:false,objectFit:'contain'};")
          .append("if(parse)cfg.parse=parse;try{_mp=new MuiPlayer(cfg)}catch(e){}}")
          .append("function destroyVideoPlayer(){if(_mp){try{_mp.destroy()}catch(e){}_mp=null}if(window._dash){try{window._dash.reset()}catch(e){}window._dash=null}var b=document.getElementById('vmMui');if(b)b.innerHTML=''}")
          .append("function destroy(){destroyVideoPlayer()}")
          .append("function closeVideoPlayer(){destroyVideoPlayer();_vmPending=null;_vmItem=null;document.getElementById('videoModal').classList.remove('on')}")
          .append("function openItem(i){var it=ITEMS[i];if(!it)return;if(it.kind==='video'){openVideoPlayer(it);return}_cur=i;")
          .append("document.getElementById('pv').classList.add('on');")
          .append("var im=document.getElementById('pvImg');im.src=it.url;im.alt=it.name;")
          .append("document.getElementById('pvCount').textContent=(i+1)+' / '+ITEMS.length;")
          .append("document.getElementById('pvUrl').value=location.origin+it.url;")
          .append("document.getElementById('pvExt').value=location.origin+(it.ext||it.url);")
          .append("var bp=document.getElementById('pvPrev'),bn=document.getElementById('pvNext');")
          .append("if(bp)bp.disabled=(i<=0);if(bn)bn.disabled=(i>=ITEMS.length-1);")
          .append("setFavBtn(it)}")
          .append("var _token=null;try{_token=localStorage.getItem('xingyue_token')}catch(e){}")
          .append("function setFavBtn(it){var b=document.getElementById('pvFav');if(!b)return;if(!_token){b.style.display='none';return}b.style.display='';")
          .append("var on=!!_favs[it.id];b.className='pvfav'+(on?' on':'');b.textContent=on?'⭐ 已收藏':'⭐ 收藏'}")
          .append("function shareLogout(){try{localStorage.removeItem('xingyue_token');localStorage.removeItem('xingyue_user')}catch(e){}location.reload()}")
          .append("function applyLoginState(){var lb=document.getElementById('loginBtn'),lo=document.getElementById('logoutBtn'),hu=document.getElementById('hdrUser'),fb=document.getElementById('pvFav');")
          .append("if(_token){var u={};try{u=JSON.parse(localStorage.getItem('xingyue_user')||'{}')}catch(e){}")
          .append("var nm=(u.nickname&&String(u.nickname).trim())||u.username||'';")
          .append("if(lb)lb.style.display='none';")
          .append("if(lo){lo.style.display='';lo.onclick=shareLogout}")
          .append("if(hu){hu.style.display='';hu.innerHTML='<span class=\"ok\">已登录</span><span class=\"nm\">'+esc(nm)+'</span>'}")
          .append("if(fb)fb.style.display='';")
          .append("SELF=(!!u.username&&String(u.username)===OWNER);try{render()}catch(e){}}")
          .append("else{if(lb){lb.style.display='';lb.onclick=function(){if(window.showLoginModal)window.showLoginModal()}}")
          .append("if(lo)lo.style.display='none';")
          .append("if(hu)hu.style.display='none';if(fb)fb.style.display='none';")
          .append("SELF=false;try{render()}catch(e){}}}")
          .append("function prevItem(){if(_cur>0)openItem(_cur-1)}")
          .append("function nextItem(){if(_cur<ITEMS.length-1)openItem(_cur+1)}")
          .append("function copyVal(id){var el=document.getElementById(id);if(!el)return;var v=el.value;")
          .append("function ok(){toast('✅ 已复制')}function fb(){try{el.select();document.execCommand('copy');ok()}catch(e){toast('复制失败，请手动选择')}}")
          .append("if(navigator.clipboard&&navigator.clipboard.writeText){navigator.clipboard.writeText(v).then(ok,fb)}else{fb()}}")
          .append("function toast(t){var e=document.getElementById('toast');if(!e)return;e.textContent=t;e.classList.add('on');setTimeout(function(){e.classList.remove('on')},1800)}")
          .append("var _pick=false,_picked={};")
          .append("function zipBase(){return ZIPURL+(F===undefined||F==='all'?'':('?type='+F))}")
          .append("function toggleZipPick(){if(!ITEMS.length){toast(ZIP_EMPTY);return}_pick=!_pick;_picked={};document.body.classList.toggle('picking',_pick);")
          .append("var b=document.getElementById('zipBtn');if(b){b.textContent=_pick?'✕ 取消选择':'☑️ 批量下载';b.classList.toggle('on',_pick)}")
          .append("var pa=document.getElementById('pickAllBtn');if(pa)pa.textContent='全选本页';render()}")
          .append("function pickAll(){var st=(WSTART-1)*PS;var end=Math.min(VIEW.length,WEND*PS);var all=end>st;")
          .append("for(var i=st;i<end;i++){if(VIEW[i]&&!_picked[VIEW[i].id]){all=false;break}}")
          .append("if(all){for(var j=st;j<end;j++){if(VIEW[j])delete _picked[VIEW[j].id]}}")
          .append("else{for(var k=st;k<end;k++){if(VIEW[k])_picked[VIEW[k].id]=1}}")
          .append("var pa=document.getElementById('pickAllBtn');if(pa)pa.textContent=all?'全选本页':'取消全选';syncPick()}")
          .append("function pickNone(){_picked={};syncPick()}")
          .append("function syncPick(){var n=Object.keys(_picked).length;var c=document.getElementById('selCnt');if(c)c.textContent=n;")
          .append("var g=document.getElementById('selGo');if(g)g.disabled=n===0;")
          .append("var st=(WSTART-1)*PS;var end=Math.min(VIEW.length,WEND*PS);var cards=document.querySelectorAll('#grid .img-card');")
          .append("for(var i=st,k=0;i<end;i++,k++){var it=VIEW[i];var el=cards[k];if(!el||!it)continue;if(_picked[it.id])el.classList.add('sel');else el.classList.remove('sel')}}")
          .append("function togglePick(id){if(_picked[id])delete _picked[id];else _picked[id]=1;")
          .append("var pa=document.getElementById('pickAllBtn');if(pa){var st=(WSTART-1)*PS;var end=Math.min(VIEW.length,WEND*PS);var all=end>st;")
          .append("for(var i=st;i<end;i++){if(VIEW[i]&&!_picked[VIEW[i].id]){all=false;break}}pa.textContent=all?'取消全选':'全选本页'}")
          .append("syncPick()}")
          .append("function confirmZip(){var ids=Object.keys(_picked);if(!ids.length){toast('请先选择要下载的项目');return}toast(ZIP_TIP);var b=zipBase();location.href=b+(b.indexOf('?')<0?'?':'&')+'ids='+encodeURIComponent(ids.join(','))}")
          .append("var fsScale=1,fsX=0,fsY=0,fsDrag=false,fsSX=0,fsSY=0;")
          .append("function fsApply(){var el=document.getElementById('fsImg');if(el)el.style.transform='translate('+fsX+'px,'+fsY+'px) scale('+fsScale+')'}")
          .append("function fsOpen(){var it=ITEMS[_cur];if(!it||it.kind==='video')return;fsScale=1;fsX=0;fsY=0;fsApply();")
          .append("var im=document.getElementById('fsImg');im.src=location.origin+it.url;")
          .append("document.getElementById('fsCount').textContent=(_cur+1)+' / '+ITEMS.length;")
          .append("var a=document.getElementById('fsDl');if(a){a.href=location.origin+it.url;a.setAttribute('download',it.name||'')}")
          .append("document.getElementById('fsx').classList.add('on')}")
          .append("function fsClose(){var m=document.getElementById('fsx');if(m)m.classList.remove('on');var i=document.getElementById('fsImg');if(i)i.src=''}")
          .append("function fsPrev(){if(_cur>0){openItem(_cur-1);fsOpen()}}")
          .append("function fsNext(){if(_cur<ITEMS.length-1){openItem(_cur+1);fsOpen()}}")
          .append("function toggleFav(){var it=ITEMS[_cur];if(!it||it.kind!=='image')return;toggleFavItem(it.id,'image')}")
          .append("function loadFavState(){var t=null;try{t=localStorage.getItem('xingyue_token')}catch(e){}if(!t)return;")
          .append("fetch('/api/image-host/favorites',{headers:{'X-Auth-Token':t}}).then(function(r){return r.json()})")
          .append(".then(function(d){(d&&d.images||[]).forEach(function(x){_favs[x.id]=1});(d&&d.videos||[]).forEach(function(x){_favs[x.id]=1});")
          .append("if(_cur>=0&&ITEMS[_cur]&&ITEMS[_cur].kind==='image')setFavBtn(ITEMS[_cur]);if(_vmItem)updateVmFav();try{render()}catch(e){}}).catch(function(){})}")
          .append("function closeItem(){destroy();document.getElementById('pv').classList.remove('on');")
          .append("var st=document.getElementById('pvStage');if(st)st.innerHTML='';var im2=document.getElementById('pvImg');if(im2)im2.src=''}")
          .append("var _fsx=document.getElementById('fsx');if(_fsx){_fsx.addEventListener('wheel',function(e){e.preventDefault();fsScale=Math.max(0.2,Math.min(10,fsScale*(e.deltaY<0?1.1:0.9)));fsApply()},{passive:false});")
          .append("_fsx.addEventListener('mousedown',function(e){fsDrag=true;fsSX=e.clientX-fsX;fsSY=e.clientY-fsY});")
          .append("document.addEventListener('mousemove',function(e){if(!fsDrag)return;fsX=e.clientX-fsSX;fsY=e.clientY-fsSY;fsApply()});")
          .append("document.addEventListener('mouseup',function(){fsDrag=false});")
          .append("_fsx.addEventListener('click',function(e){if(e.target===_fsx)fsClose()})}")
          .append("document.addEventListener('keydown',function(e){var _fm=document.getElementById('fsx');if(_fm&&_fm.classList.contains('on')){if(e.key==='Escape'){fsClose();return}if(e.key==='ArrowLeft'){fsPrev();return}if(e.key==='ArrowRight'){fsNext();return}}if(!document.getElementById('pv').classList.contains('on'))return;")
          .append("if(e.key==='Escape')closeItem();else if(!ITEMS[_cur]||ITEMS[_cur].kind==='video')return;else if(e.key==='ArrowLeft')prevItem();else if(e.key==='ArrowRight')nextItem()});")
          .append("var _rz=0;window.addEventListener('resize',function(){clearTimeout(_rz);_rz=setTimeout(function(){resetWin();render()},250)});")
          .append("applyLoginState();try{loadFavState()}catch(e){}")
          .append("render();</script>")
          .append("<script src=\"/login-modal.js\"></script>")
          .append("<script src=\"/mui-player.min.js\"></script>")
          .append("<script src=\"/mui-player-desktop-plugin.min.js\"></script>")
          .append("<script src=\"/hls.min.js\"></script>")
          .append("<script src=\"/flv.min.js\"></script>")
          .append("<script src=\"/dash.all.min.js\"></script>")
          .append("</body></html>");
        return sb.toString();
    }

    private static String formatSize(long bytes) {
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024 * 1024) return String.format("%.1f KB", bytes / 1024.0);
        if (bytes < 1024L * 1024 * 1024) return String.format("%.1f MB", bytes / 1024.0 / 1024.0);
        return String.format("%.2f GB", bytes / 1024.0 / 1024.0 / 1024.0);
    }

    private void handleSharePageCtx(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getPath();
        String method = exchange.getRequestMethod();
        try {
            if (rejectSharePasswordAttempt(exchange)) return;
            handleSharePage(exchange, path, method);
        } catch (Exception e) {
            sendResponse(exchange, 500, "{\"error\":\"internal error\"}");
        }
    }

    /** 分享页面 /s/{id} */
    private void handleSharePage(HttpExchange exchange, String path, String method) throws IOException {
        String rest = path.substring(3); // e.g. "0lSsYFc5/info" or "0lSsYFc5/dl/readme.txt"
        int slash = rest.indexOf('/');
        String id = slash < 0 ? rest : rest.substring(0, slash);
        if (id.isEmpty() || id.contains("..")) { send404(exchange); return; }

        // 单文件分享：/s/{id} 直接就是下载（有密码时先弹密码框），不再进入文件夹分享页
        FileLibraryStore.ShareEntry fileShare = FileLibraryStore.findShare(id);
        if (fileShare != null && "file".equals(fileShare.kind)) { handleFileShare(exchange, fileShare, path); return; }

        // /s/{id}/dl/{name} → 下载文件
        if (path.startsWith("/s/" + id + "/dl/")) {
            String name = path.substring(("/s/" + id + "/dl/").length());
            if (name.contains("..") || name.contains("/")) { send404(exchange); return; }
            java.util.Map<String, String> q = parseQuery(exchange);
            String pwd = q.get("password");
            String subPath = q.getOrDefault("path", "").replace('\\', '/');
            FileLibraryStore.ShareEntry se = FileLibraryStore.findShare(id);
            if (se == null) { send404(exchange); return; }
            if (se.expireAt > 0 && System.currentTimeMillis() > se.expireAt) {
                sendResponse(exchange, 410, "{\"error\":\"分享已过期\"}"); return;
            }
            if (se.passwordHash != null && !FileLibraryStore.verifyPassword(pwd, se.passwordHash)) {
                sendResponse(exchange, 403, "{\"error\":\"密码错误\"}"); return;
            }
            // 查找文件：先本地，再 TG
            String folderPath = se.folderPath;
            String requestedPath = subPath.isEmpty() ? folderPath : folderPath + "/" + subPath;
            try {
                Path localFile = FileLibraryStore.resolveFile(requestedPath, name);
                String mime = probeMime(localFile);
                long size = Files.size(localFile);
                exchange.getResponseHeaders().add("Content-Type", mime);
                exchange.getResponseHeaders().add("Content-Disposition", "attachment; filename*=UTF-8''" + java.net.URLEncoder.encode(name, StandardCharsets.UTF_8).replace("+", "%20"));
                exchange.sendResponseHeaders(200, size);
                try (OutputStream os = exchange.getResponseBody()) { Files.copy(localFile, os); }
                return;
            } catch (Exception ignored) {}
            // 检查 TG
            FileLibraryStore.TgEntry te = FileLibraryStore.findTgEntry(requestedPath, name);
            if (te != null) {
                String workerUrl = ImageHostStore.getTgConfig().workerUrl;
                if (workerUrl != null && !workerUrl.isEmpty()) {
                    exchange.getResponseHeaders().add("Location", workerUrl.replaceAll("/$", "") + "/f/" + te.tgId);
                    exchange.sendResponseHeaders(302, -1);
                    exchange.close();
                    return;
                }
            }
            send404(exchange);
            return;
        }

        // /s/{id}/info → 分享信息 + 文件列表（API）
        if (path.equals("/s/" + id + "/info")) {
            java.util.Map<String, String> q = parseQuery(exchange);
            String pwd = q.get("password");
            String subPath = q.getOrDefault("path", "").replace('\\', '/');
            FileLibraryStore.ShareEntry se = FileLibraryStore.findShare(id);
            if (se == null) { sendResponse(exchange, 404, "{\"error\":\"分享不存在或已失效\"}"); return; }
            if (se.expireAt > 0 && System.currentTimeMillis() > se.expireAt) {
                sendResponse(exchange, 410, "{\"error\":\"分享已过期\"}"); return;
            }
            boolean needPwd = se.passwordHash != null;
            if (needPwd && !FileLibraryStore.verifyPassword(pwd, se.passwordHash)) {
                sendResponse(exchange, 200, "{\"needPassword\":true,\"name\":\"" + FileLibraryStore.escPublic(se.name) + "\"}"); return;
            }
            // 列出文件夹内容
            String workerBase = ImageHostStore.getTgConfig().workerUrl;
            if (workerBase != null) workerBase = workerBase.replaceAll("/$", "");
            if (subPath.contains("..") || subPath.startsWith("/") || subPath.contains("//")) { sendResponse(exchange, 400, "{\"error\":\"非法路径\"}"); return; }
            String requestedPath = subPath.isEmpty() ? se.folderPath : se.folderPath + "/" + subPath;
            StringBuilder sb = new StringBuilder("{\"needPassword\":false,\"name\":\"")
                .append(FileLibraryStore.escPublic(se.name)).append("\",\"expireAt\":").append(se.expireAt)
                .append(",\"folders\":[");
            boolean firstFolder = true;
            boolean first = true;
            try {
                Path dir = FileLibraryStore.resolveDir(requestedPath);
                if (Files.isDirectory(dir)) {
                    try (Stream<Path> st = Files.list(dir)) {
                        for (Path p : st.sorted().toList()) {
                            if (!Files.isDirectory(p)) continue;
                            if (!firstFolder) sb.append(',');
                            firstFolder = false;
                            sb.append('"').append(FileLibraryStore.escPublic(p.getFileName().toString())).append('"');
                        }
                    }
                }
            } catch (Exception ignored) {}
            sb.append("],\"files\":[");
            try {
                Path dir = FileLibraryStore.resolveDir(requestedPath);
                if (Files.isDirectory(dir)) {
                    try (Stream<Path> st = Files.list(dir)) {
                        for (Path p : st.sorted().toList()) {
                            if (Files.isDirectory(p)) continue;
                            String fn = p.getFileName().toString();
                            if (!first) sb.append(',');
                            first = false;
                            sb.append("{\"name\":\"").append(FileLibraryStore.escPublic(fn)).append("\",\"size\":")
                              .append(Files.size(p)).append(",\"mtime\":").append(Files.getLastModifiedTime(p).toMillis()).append(",\"type\":\"local\"}");
                        }
                    }
                }
            } catch (Exception ignored) {}
            List<FileLibraryStore.TgEntry> tgs = FileLibraryStore.listTgEntries(requestedPath);
            for (FileLibraryStore.TgEntry te : tgs) {
                if (!first) sb.append(',');
                first = false;
                sb.append("{\"name\":\"").append(FileLibraryStore.escPublic(te.name)).append("\",\"size\":")
                  .append(te.size).append(",\"mtime\":").append(te.mtime).append(",\"type\":\"tg\",\"url\":\"").append(workerBase).append("/f/").append(te.tgId).append("\"}");
            }
            sb.append("]}");
            sendResponse(exchange, 200, sb.toString());
            return;
        }

        // /s/{id} → 服务分享页面 HTML
        if (FileLibraryStore.findShare(id) == null) { send404Page(exchange); return; }
        InputStream is = getClass().getResourceAsStream("/assets/xingyuebot/web/share.html");
        if (is != null) {
            byte[] bytes = is.readAllBytes();
            String content = new String(bytes, StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("X-Robots-Tag", "noindex, nofollow");
            exchange.getResponseHeaders().add("Content-Type", "text/html; charset=utf-8");
            exchange.getResponseHeaders().add("Cache-Control", "no-cache, no-store, must-revalidate");
            sendResponse(exchange, 200, content);
        } else {
            sendResponse(exchange, 404, "Not Found");
        }
    }

    /** 单文件分享：/s/{id} 无密码时直接下载，有密码时输出密码页；/s/{id}/dl/{name} 供密码页取文件 */
    private void handleFileShare(HttpExchange exchange, FileLibraryStore.ShareEntry se, String path) throws IOException {
        java.util.Map<String, String> q = parseQuery(exchange);
        String pwd = q.get("password");
        String dlPrefix = "/s/" + se.id + "/dl/";
        boolean isDl = path.startsWith(dlPrefix);
        if (se.expireAt > 0 && System.currentTimeMillis() > se.expireAt) {
            if (isDl) sendResponse(exchange, 410, "{\"error\":\"分享已过期\"}");
            else sendShareMessage(exchange, 410, "分享已过期", "这个分享链接已经过期了，请联系分享者重新获取。");
            return;
        }
        if (isDl) {
            String name = path.substring(dlPrefix.length());
            if (se.fileName == null || !se.fileName.equals(name)) { send404(exchange); return; }
            if (se.passwordHash != null && !FileLibraryStore.verifyPassword(pwd, se.passwordHash)) {
                sendResponse(exchange, 403, "{\"error\":\"密码错误\"}"); return;
            }
            if (!sendShareFile(exchange, se)) sendShareMessage(exchange, 404, "文件不存在", "分享的文件已被删除或移动。");
            return;
        }
        if (se.passwordHash != null) {
            exchange.getResponseHeaders().add("Content-Type", "text/html; charset=utf-8");
            exchange.getResponseHeaders().add("Cache-Control", "no-store");
            exchange.getResponseHeaders().add("X-Robots-Tag", "noindex, nofollow");
            sendResponse(exchange, 200, fileSharePasswordPage(se));
            return;
        }
        // 浏览器访问（Accept 含 text/html）时输出一个自动下载页：下完自动关标签页，不会留下空白页签。
        String accept = exchange.getRequestHeaders().getFirst("Accept");
        if (accept != null && accept.contains("text/html")) {
            exchange.getResponseHeaders().add("Content-Type", "text/html; charset=utf-8");
            exchange.getResponseHeaders().add("Cache-Control", "no-store");
            exchange.getResponseHeaders().add("X-Robots-Tag", "noindex, nofollow");
            sendResponse(exchange, 200, fileShareDownloadPage(se));
            return;
        }
        if (!sendShareFile(exchange, se)) sendShareMessage(exchange, 404, "文件不存在", "分享的文件已被删除或移动。");
    }

    /** 把单文件分享指向的文件以附件形式发出去（本地优先，其次 TG 云存储 → 302 到 worker）。 */
    private boolean sendShareFile(HttpExchange exchange, FileLibraryStore.ShareEntry se) throws IOException {
        String folderPath = se.folderPath == null ? "" : se.folderPath;
        String fileName = se.fileName == null ? "" : se.fileName;
        if (fileName.isEmpty() || fileName.contains("/") || fileName.contains("\\") || fileName.contains("..")) return false;
        try {
            Path localFile = FileLibraryStore.resolveFile(folderPath, fileName);
            String mime = probeMime(localFile);
            long size = Files.size(localFile);
            exchange.getResponseHeaders().add("Content-Type", mime);
            exchange.getResponseHeaders().add("Content-Disposition", "attachment; filename*=UTF-8''" + java.net.URLEncoder.encode(fileName, StandardCharsets.UTF_8).replace("+", "%20"));
            exchange.getResponseHeaders().add("X-Robots-Tag", "noindex, nofollow");
            exchange.sendResponseHeaders(200, size);
            try (OutputStream os = exchange.getResponseBody()) { Files.copy(localFile, os); }
            return true;
        } catch (Exception ignored) {}
        FileLibraryStore.TgEntry te = FileLibraryStore.findTgEntry(folderPath, fileName);
        if (te != null) {
            String workerUrl = ImageHostStore.getTgConfig().workerUrl;
            if (workerUrl != null && !workerUrl.isEmpty()) {
                exchange.getResponseHeaders().add("X-Robots-Tag", "noindex, nofollow");
                exchange.getResponseHeaders().add("Location", workerUrl.replaceAll("/$", "") + "/f/" + te.tgId);
                exchange.sendResponseHeaders(302, -1);
                exchange.close();
                return true;
            }
        }
        return false;
    }

    /** 分享出错时的极简提示页。 */
    private void sendShareMessage(HttpExchange exchange, int status, String title, String message) throws IOException {
        String html = "<!DOCTYPE html><html lang=\"zh-CN\"><head><meta charset=\"utf-8\"><link rel=\"stylesheet\" href=\"/ui-enhance.css\"><script src=\"/ui-enhance.js\" defer></script>"
                + "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">"
                + "<meta name=\"robots\" content=\"noindex,nofollow\"><title>" + escapeHtml(title) + "</title>"
                + "<style>body{margin:0;min-height:100vh;display:flex;align-items:center;justify-content:center;background:#faf5f5;color:#3a2a2a;font-family:-apple-system,'Segoe UI','Microsoft YaHei',sans-serif}"
                + "div{text-align:center;padding:28px;max-width:420px}h1{font-size:20px;margin:0 0 10px}p{color:#7a6060;font-size:14px;line-height:1.7;margin:0 0 18px}"
                + "a{display:inline-block;padding:9px 20px;border-radius:10px;background:#e080a0;color:#fff;text-decoration:none}</style></head><body><div>"
                + "<h1>" + escapeHtml(title) + "</h1><p>" + escapeHtml(message) + "</p><a href=\"/\">返回首页</a></div></body></html>";
        exchange.getResponseHeaders().add("Content-Type", "text/html; charset=utf-8");
        exchange.getResponseHeaders().add("X-Robots-Tag", "noindex, nofollow");
        sendResponse(exchange, status, html);
    }

    /** 单文件分享的密码页：校验通过后直接触发下载，并尝试自动关掉这个标签页。 */
    private String fileSharePasswordPage(FileLibraryStore.ShareEntry se) {
        String fileName = se.fileName == null ? "文件" : se.fileName;
        return "<!DOCTYPE html><html lang=\"zh-CN\"><head><meta charset=\"utf-8\"><link rel=\"stylesheet\" href=\"/ui-enhance.css\"><script src=\"/ui-enhance.js\" defer></script>"
                + "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">"
                + "<meta name=\"robots\" content=\"noindex,nofollow\"><title>提取文件 - 需要密码</title>"
                + fileSharePageStyle()
                + "</head><body><div id=\"card\">"
                + "<h1>🔒 需要提取密码</h1><p>" + escapeHtml(fileName) + "</p>"
                + "<input id=\"pwd\" type=\"password\" placeholder=\"请输入提取密码\" autocomplete=\"off\" autofocus>"
                + "<button id=\"go\">确认并下载</button><div class=\"msg\" id=\"msg\"></div></div>"
                + "<script src=\"/share-dl.js\"></script>"
                + "<script>var FN=" + jsStr(fileName) + ";var ID=" + jsStr(se.id) + ";var SZ=" + shareFileSize(se) + ";var PWD='';"
                + "function fmtSize(b){b=b||0;var u=['B','KB','MB','GB'],i=0;while(b>=1024&&i<u.length-1){b/=1024;i++}return (i?b.toFixed(1):b)+' '+u[i];}"
                + "var inp=document.getElementById('pwd'),btn=document.getElementById('go');"
                + "var fail=function(t){document.getElementById('msg').textContent=t;btn.disabled=false;btn.textContent='确认并下载';};"
                + "function showDone(){var card=document.getElementById('card');card.innerHTML='<h1>✅ 已开始下载</h1><p>'+FN+'</p><button id=\"cls\" type=\"button\">关闭这个标签页</button>';"
                + "var t=document.createElement('div');t.className='tip';card.appendChild(t);"
                + "t.textContent='如果没有自动关闭，可以按 Ctrl+W（Mac 上 ⌘+W）关掉。';"
                + "document.getElementById('cls').onclick=function(){try{window.close();}catch(e){}"
                + "setTimeout(function(){if(!window.closed)alert('浏览器不允许脚本关闭该标签页，请按 Ctrl+W。');},300);};}"
                + "function start(){var msg=document.getElementById('msg');msg.textContent='正在下载…';"
                + "var job=XYSShare.download({url:'/s/'+ID+'/dl/'+encodeURIComponent(FN)+'?password='+encodeURIComponent(PWD),name:FN,size:SZ,"
                + "onNote:function(s){msg.textContent=s},onProgress:function(p){var pct=p.total?Math.floor(p.done*100/p.total):0;"
                + "msg.textContent='已下载 '+pct+'%（'+fmtSize(p.done)+' / '+fmtSize(p.total)+'）';}});"
                + "job.promise.then(function(){showDone();setTimeout(function(){try{window.close();}catch(e){}},400);})"
                + ".catch(function(e){var s=(e&&e.message)||'下载失败';if(s.indexOf('取消')<0)fail('下载失败：'+s);else msg.textContent='已取消';});}"
                + "btn.onclick=function(){PWD=inp.value;if(!PWD){fail('请输入密码');return;}"
                + "btn.disabled=true;btn.textContent='校验中…';"
                + "fetch('/s/'+ID+'/dl/'+encodeURIComponent(FN)+'?password='+encodeURIComponent(PWD),{headers:{'Range':'bytes=0-0'},credentials:'same-origin'})"
                + ".then(function(r){if(r.status===403){fail('密码错误，请重新输入');return;}if(!r.ok){fail('获取失败（'+r.status+'）');return;}"
                + "btn.disabled=true;btn.textContent='下载中…';start();})"
                + ".catch(function(){fail('网络错误，请重试');});};"
                + "inp.addEventListener('keydown',function(e){if(e.key==='Enter')btn.click();});</script></body></html>";
    }

    /** 单文件分享（无密码）的自动下载页：拿到文件后立刻触发下载，并尽力关掉这个标签页。 */
    private String fileShareDownloadPage(FileLibraryStore.ShareEntry se) {
        String fileName = se.fileName == null ? "文件" : se.fileName;
        return "<!DOCTYPE html><html lang=\"zh-CN\"><head><meta charset=\"utf-8\"><link rel=\"stylesheet\" href=\"/ui-enhance.css\"><script src=\"/ui-enhance.js\" defer></script>"
                + "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">"
                + "<meta name=\"robots\" content=\"noindex,nofollow\"><title>正在下载</title>"
                + fileSharePageStyle()
                + "</head><body><div id=\"card\">"
                + "<h1>⬇️ 正在开始下载</h1><p id=\"fn\">" + escapeHtml(fileName) + "</p>"
                + "<button id=\"again\" type=\"button\">重新下载</button>"
                + "<div class=\"msg\" id=\"msg\"></div>"
                + "<div class=\"tip\" id=\"tip\"></div></div>"
                + "<script src=\"/share-dl.js\"></script>"
                + "<script>var FN=" + jsStr(fileName) + ";var ID=" + jsStr(se.id) + ";var SZ=" + shareFileSize(se) + ";"
                + "function fmtSize(b){b=b||0;var u=['B','KB','MB','GB'],i=0;while(b>=1024&&i<u.length-1){b/=1024;i++}return (i?b.toFixed(1):b)+' '+u[i];}"
                + "var msg=document.getElementById('msg');"
                + "function done(){var card=document.getElementById('card');"
                + "card.innerHTML='<h1>✅ 已开始下载</h1><p>'+FN+'</p><button id=\"cls\" type=\"button\">关闭这个标签页</button>';"
                + "var t=document.createElement('div');t.className='tip';card.appendChild(t);"
                + "t.textContent='如果没有自动关闭，可以按 Ctrl+W（Mac 上 ⌘+W）关掉。';"
                + "document.getElementById('cls').onclick=function(){try{window.close();}catch(e){}"
                + "setTimeout(function(){if(!window.closed)alert('浏览器不允许脚本关闭该标签页，请按 Ctrl+W。');},300);};}"
                + "function grab(){msg.textContent='正在下载…';"
                + "var job=XYSShare.download({url:'/s/'+ID+'/dl/'+encodeURIComponent(FN),name:FN,size:SZ,"
                + "onNote:function(s){msg.textContent=s},onProgress:function(p){var pct=p.total?Math.floor(p.done*100/p.total):0;"
                + "msg.textContent='已下载 '+pct+'%（'+fmtSize(p.done)+' / '+fmtSize(p.total)+'）';}});"
                + "job.promise.then(function(){done();setTimeout(function(){try{window.close();}catch(e){}},400);})"
                + ".catch(function(e){var s=(e&&e.message)||'下载失败';msg.textContent=s.indexOf('取消')<0?('下载失败，请点下面的按钮重试：'+s):'已取消';});}"
                + "document.getElementById('again').onclick=grab;grab();</script></body></html>";
    }

    /** 单文件分享的字节数（本地优先，其次 TG 索引；未知返回 0，前端会自己探测） */
    private long shareFileSize(FileLibraryStore.ShareEntry se) {
        String folderPath = se.folderPath == null ? "" : se.folderPath;
        String fileName = se.fileName == null ? "" : se.fileName;
        if (fileName.isEmpty()) return 0;
        try { return Files.size(FileLibraryStore.resolveFile(folderPath, fileName)); } catch (Exception ignored) {}
        FileLibraryStore.TgEntry te = FileLibraryStore.findTgEntry(folderPath, fileName);
        return te == null ? 0 : Math.max(0, te.size);
    }

    /** 分享相关页面共用的卡片样式（跟随系统浅色，无需主题变量）。 */
    private String fileSharePageStyle() {
        return "<style>*{box-sizing:border-box}body{margin:0;min-height:100vh;display:flex;align-items:center;justify-content:center;"
                + "background:#faf5f5;color:#3a2a2a;font-family:-apple-system,'Segoe UI','Microsoft YaHei',sans-serif}"
                + "body>div{width:100%;max-width:360px;padding:28px 24px;background:#fff;border:1px solid #f2e4e4;border-radius:16px;margin:12px}"
                + "h1{font-size:17px;margin:0 0 6px}p{color:#8a7070;font-size:13px;margin:0 0 16px;word-break:break-all}"
                + "input{width:100%;padding:11px 13px;border:1px solid #f0e0e0;border-radius:10px;font-size:14px;background:#fefafa;color:#3a2a2a}"
                + "button{width:100%;margin-top:20px;padding:12px;border:0;border-radius:10px;background:#e080a0;color:#fff;font-size:14px;font-weight:600;cursor:pointer}"
                + "button[disabled]{opacity:.6;cursor:not-allowed}.msg{margin-top:14px;font-size:13px;color:#c2506f;min-height:18px;text-align:center}"
                + ".tip{margin-top:12px;font-size:12px;color:#a08c8c;text-align:center;line-height:1.6}"
                + "@media (max-width:480px){body{padding:12px}body>div{margin:0;max-width:100%;padding:24px 20px}h1{font-size:16px}"
                + "input{padding:13px 14px;font-size:16px}button{margin-top:22px;padding:13px;font-size:15px}}</style>";
    }

    private void handleImageHostSettingsPage(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getPath();
        if (!path.equals("/image-host-settings") && !path.equals("/image-host-settings/")) {
            handleStatic(exchange);
            return;
        }
        InputStream is = getClass().getResourceAsStream("/assets/xingyuebot/web/image-host-settings.html");
        if (is != null) {
            byte[] bytes = is.readAllBytes();
            String content = new String(bytes, StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("X-Robots-Tag", "noindex, nofollow");
            exchange.getResponseHeaders().add("Content-Type", "text/html; charset=utf-8");
            sendResponse(exchange, 200, content);
        } else {
            sendResponse(exchange, 404, "Not Found");
        }
    }

    /** TG 清单文件访问 /tgstore/{id}.json（Worker 反查清单用，需 X-Store-Key） */
    private void handleTgStoreFile(HttpExchange exchange) throws IOException {
        String storeKey = ImageHostStore.getTgConfig().storeKey;
        String key = exchange.getRequestHeaders().getFirst("X-Store-Key");
        if (storeKey == null || storeKey.isEmpty() || !storeKey.equals(key)) {
            sendResponse(exchange, 403, "{\"error\":\"forbidden\"}");
            return;
        }
        String path = exchange.getRequestURI().getPath();
        String id = path.substring("/tgstore/".length());
        if (id.contains("..") || id.contains("/")) { send404(exchange); return; }
        // 搜索所有子目录
        for (String sub : new String[]{"imagehost", "mcskin", "video", "filelibrary"}) {
            Path file = Path.of("tgstore", sub).resolve(id);
            if (Files.isRegularFile(file)) {
                byte[] data = Files.readAllBytes(file);
                exchange.getResponseHeaders().add("Content-Type", "application/json; charset=utf-8");
                exchange.getResponseHeaders().add("Cache-Control", "private");
                sendBinaryResponse(exchange, 200, data, "application/json");
                return;
            }
        }
        send404(exchange);
    }

    /** 图床图片文件访问 /image-host/file/{id} */
    private void handleImageHostFile(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getPath();
        String prefix = "/image-host/file/";
        if (!path.startsWith(prefix)) {
            handleStatic(exchange);
            return;
        }
        String id = path.substring(prefix.length());
        // 兼容带扩展名直链 /image-host/file/{id}.png（id 为 UUID 不含点，直接剥掉扩展名）
        int dot = id.lastIndexOf('.');
        if (dot > 0) id = id.substring(0, dot);
        ImageHostStore.ImageEntry entry = ImageHostStore.getById(id);
        if (entry == null) {
            sendResponse(exchange, 404, "Not Found");
            return;
        }
        // TG 文件：302 重定向到 Worker 直链
        if ("tg".equals(entry.storage) && entry.tgId != null) {
            String tgUrl = ImageHostStore.getTgFileUrl(entry.tgId);
            if (tgUrl != null) {
                exchange.getResponseHeaders().add("Location", tgUrl);
                exchange.sendResponseHeaders(302, -1);
                exchange.close();
                return;
            }
        }
        byte[] data = ImageHostStore.readContent(entry);
        if (data == null) {
            sendResponse(exchange, 404, "Not Found");
            return;
        }
        try {
            String contentType = "image/png";
            String fn = entry.filename.toLowerCase();
            if (fn.endsWith(".jpg") || fn.endsWith(".jpeg")) contentType = "image/jpeg";
            else if (fn.endsWith(".gif")) contentType = "image/gif";
            else if (fn.endsWith(".webp")) contentType = "image/webp";
            else if (fn.endsWith(".svg")) contentType = "image/svg+xml";
            exchange.getResponseHeaders().add("Content-Type", contentType);
            exchange.getResponseHeaders().add("Cache-Control", "public, max-age=86400");
            sendBinaryResponse(exchange, 200, data, contentType);
        } catch (Exception ignored) {}
    }

    private void handleBlogSettingsPage(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getPath();
        if (!path.equals("/blog-settings")) { handleStatic(exchange); return; }
        InputStream is = getClass().getResourceAsStream("/assets/xingyuebot/web/blog-settings.html");
        if (is != null) {
            byte[] bytes = is.readAllBytes();
            String content = new String(bytes, StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("X-Robots-Tag", "noindex, nofollow");
            exchange.getResponseHeaders().add("Content-Type", "text/html; charset=utf-8");
            sendResponse(exchange, 200, content);
        } else {
            sendResponse(exchange, 404, "Not Found");
        }
    }

    /**
     * 将请求里的相对路径安全地解析到 base 目录内部。
     * 拒绝：绝对路径（盘符 / 前导斜杠 / UNC）、反斜杠、".." 段、
     * 以及 normalize 之后跳出 base 的情况。任一不满足返回 null。
     * 背景：Path.resolve(绝对路径) 会原样返回该绝对路径，只查 ".." 拦不住 /blog-image/C:/Windows/win.ini。
     */
    private static Path safeResolveUnder(Path base, String rel) {
        if (base == null || rel == null) return null;
        String name = rel.trim();
        if (name.isEmpty()) return null;
        if (name.indexOf('\0') >= 0) return null;
        if (name.indexOf('\\') >= 0) return null;
        if (name.indexOf(':') >= 0) return null;
        if (name.startsWith("/") || name.startsWith("~")) return null;
        Path baseAbs = base.toAbsolutePath().normalize();
        Path target;
        try {
            target = baseAbs.resolve(name).normalize();
        } catch (Exception e) {
            return null;
        }
        if (!target.startsWith(baseAbs)) return null;
        if (target.equals(baseAbs)) return null;
        return target;
    }

    private void handleBlogImage(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getPath();
        String relativePath = path.startsWith("/blog-image/") ? path.substring("/blog-image/".length()) : path;
        if (relativePath.contains("..") || relativePath.isEmpty()) { send404(exchange); return; }
        Path imgFile = safeResolveUnder(BlogStore.BLOG_DIR, relativePath);
        if (imgFile == null) { send404(exchange); return; }
        if (!Files.exists(imgFile) || !Files.isRegularFile(imgFile)) {
            if (!relativePath.contains("/images/")) {
                int slashIdx = relativePath.indexOf('/');
                if (slashIdx > 0) {
                    String username = relativePath.substring(0, slashIdx);
                    String filename = relativePath.substring(slashIdx + 1);
                    Path altPath = safeResolveUnder(BlogStore.BLOG_DIR, username + "/images/" + filename);
                    if (altPath != null && Files.exists(altPath) && Files.isRegularFile(altPath)) imgFile = altPath;
                }
            } else {
                String altRel = relativePath.replace("/images/", "/");
                Path altFile = safeResolveUnder(BlogStore.BLOG_DIR, altRel);
                if (altFile != null && Files.exists(altFile) && Files.isRegularFile(altFile)) imgFile = altFile;
            }
        }
        if (Files.exists(imgFile) && Files.isRegularFile(imgFile)) {
            try {
                byte[] bytes = Files.readAllBytes(imgFile);
                String contentType = "image/png";
                String name = relativePath.toLowerCase();
                if (name.endsWith(".jpg") || name.endsWith(".jpeg")) contentType = "image/jpeg";
                else if (name.endsWith(".gif")) contentType = "image/gif";
                else if (name.endsWith(".svg")) contentType = "image/svg+xml";
                else if (name.endsWith(".webp")) contentType = "image/webp";
                exchange.getResponseHeaders().add("Content-Type", contentType);
                exchange.getResponseHeaders().add("Cache-Control", "no-cache, must-revalidate");
                sendBinaryResponse(exchange, 200, bytes, contentType);
            } catch (Exception ignored) {}
        } else { send404(exchange); }
    }

    private void handleProfileAvatar(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getPath();
        String fileName = path.startsWith("/profile-avatar/") ? path.substring("/profile-avatar/".length()) : path;
        if (fileName.contains("..") || fileName.isEmpty()) { send404(exchange); return; }
        Path imgFile = safeResolveUnder(AVATAR_DIR, fileName);
        if (imgFile == null) { send404(exchange); return; }
        if (Files.exists(imgFile) && Files.isRegularFile(imgFile)) {
            try {
                byte[] bytes = Files.readAllBytes(imgFile);
                String contentType = "image/png";
                String name = fileName.toLowerCase();
                if (name.endsWith(".jpg") || name.endsWith(".jpeg")) contentType = "image/jpeg";
                else if (name.endsWith(".gif")) contentType = "image/gif";
                exchange.getResponseHeaders().add("Content-Type", contentType);
                exchange.getResponseHeaders().add("Cache-Control", "no-cache, must-revalidate");
                sendBinaryResponse(exchange, 200, bytes, contentType);
            } catch (Exception ignored) {}
        } else { send404(exchange); }
    }

    private void handleStatic(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getPath();
        if (path == null || path.equals("/")) path = "/index.html";

        // 站点图标：只要后台上传过图标，/favicon.ico 等全部由它实时生成（含 ICO 多尺寸），
        // 这样浏览器标签图标和搜索引擎抓到的 .ico 永远是同一张图。
        if (serveSiteIcon(exchange, path)) return;

        String resourcePath = "/assets/xingyuebot/web" + path;
        InputStream is = getClass().getResourceAsStream(resourcePath);

        if (is == null) {
            // /favicon.ico 这类浏览器默认请求：直接指到真图片，别回落到首页 HTML
            if (path.equals("/favicon.ico") || path.equals("/favicon")) {
                exchange.getResponseHeaders().add("Location", "/favicon.png");
                exchange.getResponseHeaders().add("Cache-Control", "public, max-age=86400");
                exchange.sendResponseHeaders(301, -1);
                exchange.close();
                return;
            }
            send404Page(exchange);
            return;
        }

        if (is != null) {
            try {
                byte[] bytes = is.readAllBytes();
                String contentType = "text/html";
                if (path.endsWith(".css")) contentType = "text/css";
                else if (path.endsWith(".js")) contentType = "application/javascript";
                else if (path.endsWith(".png")) contentType = "image/png";
                else if (path.endsWith(".jpg") || path.endsWith(".jpeg")) contentType = "image/jpeg";
                else if (path.endsWith(".gif")) contentType = "image/gif";
                else if (path.endsWith(".webp")) contentType = "image/webp";
                else if (path.endsWith(".svg")) contentType = "image/svg+xml";
                else if (path.endsWith(".ico")) contentType = "image/x-icon";
                else if (path.endsWith(".webmanifest")) contentType = "application/manifest+json";

                if (contentType.startsWith("image/")) {
                    // 自定义光标图标必须每次协商：旧版本曾被错误缓存在用户浏览器里，改了图也刷不出来
                    String imgCache = path.startsWith("/cur/") ? "no-cache, must-revalidate" : "public, max-age=300";
                    String etag = '"' + Integer.toHexString(java.util.Arrays.hashCode(bytes)) + '"';
                    if (etag.equals(exchange.getRequestHeaders().getFirst("If-None-Match"))) {
                        exchange.getResponseHeaders().add("ETag", etag);
                        exchange.getResponseHeaders().add("Cache-Control", imgCache);
                        exchange.sendResponseHeaders(304, -1);
                        exchange.close();
                        return;
                    }
                    exchange.getResponseHeaders().add("Content-Type", contentType);
                    exchange.getResponseHeaders().add("Cache-Control", imgCache);
                    exchange.getResponseHeaders().add("ETag", etag);
                    sendBinaryResponse(exchange, 200, bytes, contentType);
                } else {
                    String content = new String(bytes, StandardCharsets.UTF_8);
                    if (contentType.equals("text/html")) {
                        content = injectSeo(content, getBaseUrl(exchange));
                    }
                    // HTML/CSS/JS：no-cache 强制协商，内容没变返回 304，变了立即拿到新版
                    byte[] out = content.getBytes(StandardCharsets.UTF_8);
                    String etag = '"' + Integer.toHexString(java.util.Arrays.hashCode(out)) + '-' + out.length + '"';
                    if (etag.equals(exchange.getRequestHeaders().getFirst("If-None-Match"))) {
                        exchange.getResponseHeaders().add("ETag", etag);
                        exchange.getResponseHeaders().add("Cache-Control", "no-cache");
                        exchange.sendResponseHeaders(304, -1);
                        exchange.close();
                        return;
                    }
                    exchange.getResponseHeaders().add("Content-Type", contentType + "; charset=utf-8");
                    exchange.getResponseHeaders().add("Cache-Control", "no-cache");
                    exchange.getResponseHeaders().add("ETag", etag);
                    sendResponse(exchange, 200, content);
                }
            } catch (Exception ignored) {
                // 静态文件加载失败，忽略
            }
        } else {
            sendResponse(exchange, 404, "Not Found");
        }
    }

    /**
     * 服务端按 landing 配置注入 SEO 标签（&lt;title&gt;、meta description、og 标签、JSON-LD 结构化数据），
     * 使搜索引擎爬虫（不执行 JS，只看静态 HTML）也能拿到配置的标题/简介/图标。
     * <ul>
     *   <li>复用/替换 &lt;title&gt;（默认模板标题 → landing 的 pageTitle）；</li>
     *   <li>meta description、og 标签与 JSON-LD（提升必应等搜索引擎对站点名 / 图标的识别）；</li>
     *   <li>og:url / og:image / JSON-LD image 使用完整绝对 URL（依据 baseUrl），而不是写死的 "/"。</li>
     * </ul>
     *
     * @param content HTML 页面源码
     * @param baseUrl 站点基础 URL（协议 + host），如 https://example.com
     */
    private static String injectSeo(String content, String baseUrl) {
        return injectSeo(content, baseUrl, "/");
    }

    /**
     * 同 {@link #injectSeo(String, String)}，但指定当前页面的路径，用于把 og:url 指向本页
     * 而不是永远指向站点根（例如博客页应为 /blog）。
     */
    private static String injectSeo(String content, String baseUrl, String pagePath) {
        String title = null, desc = null, site = null, keywords = null;
        try {
            JsonObject landing = JsonParser.parseString(loadLandingJson()).getAsJsonObject();
            if (landing.has("pageTitle") && !landing.get("pageTitle").getAsString().isEmpty()) title = landing.get("pageTitle").getAsString();
            if ((title == null || title.isEmpty()) && landing.has("title")) title = landing.get("title").getAsString();
            if (landing.has("metaDescription")) desc = landing.get("metaDescription").getAsString();
            if ((desc == null || desc.isEmpty()) && landing.has("heroSub")) desc = landing.get("heroSub").getAsString().replaceAll("<[^>]+>", "");
            // 站点名一律用「公开站名」(title)；adminTitle 是后台面板的名字（如「星玥未眠·后台」），
            // 绝不能出现在公开页的 og:site_name / application-name 里，否则搜索结果会显示「·后台」
            if (landing.has("title") && !landing.get("title").getAsString().isEmpty()) site = landing.get("title").getAsString();
            else if (landing.has("adminTitle")) site = landing.get("adminTitle").getAsString();
            if (landing.has("keywords")) keywords = landing.get("keywords").getAsString();
        } catch (Exception ignored) {}
        return applySeo(content, baseUrl, pagePath, title, desc, site, keywords, null);
    }

    /**
     * 把所有 SEO 标签实际写进 HTML。injectSeo 负责从 landing 取数据，本方法负责落笔，
     * 便于启动器页、文章页这类需要覆盖标题/描述的场景复用。
     *
     * @param extraJsonLd 额外要补的 JSON-LD（已在方法内包好 script 标签；null 表示不加）
     */
    private static String applySeo(String content, String baseUrl, String pagePath,
                                   String title, String desc, String site, String keywords, String extraJsonLd) {
        return applySeo(content, baseUrl, pagePath, title, desc, site, keywords, extraJsonLd, null);
    }

    /** 同上，但可以覆盖 og:image（文章页用封面图，没有再退回站点图标）。 */
    private static String applySeo(String content, String baseUrl, String pagePath,
                                   String title, String desc, String site, String keywords, String extraJsonLd,
                                   String ogImage) {
        if (baseUrl == null) baseUrl = "";
        String faviconUrl = baseUrl.isEmpty() ? "/favicon.png" : baseUrl + "/favicon.png";
        String logoUrl = baseUrl.isEmpty() ? "/icon-512.png" : baseUrl + "/icon-512.png";
        String pageUrl = baseUrl.isEmpty() ? (pagePath == null || pagePath.isEmpty() ? "/" : pagePath)
                : baseUrl + (pagePath == null || pagePath.isEmpty() ? "/" : pagePath);
        // 1) <title>
        if (title != null && !title.isEmpty()) {
            java.util.regex.Matcher mt = java.util.regex.Pattern.compile("(?is)<title[^>]*>.*?</title>").matcher(content);
            if (mt.find()) content = mt.replaceFirst(java.util.regex.Matcher.quoteReplacement("<title>" + escapeHtml(title) + "</title>"));
        }
        // 2) meta description（已存在的标签即使带 id 等额外属性也会被替换，避免出现两条）
        content = setMetaTag(content, "name", "description", desc);
        // 2b) meta keywords（后台「SEO 关键词（逗号分隔）」原样写入，不再沿用模板里写死的那串）
        content = setMetaTag(content, "name", "keywords", keywords);
        // 3) og 标签（同样：存在的就地替换，不存在才补插）
        content = setMetaTag(content, "property", "og:url", pageUrl);
        content = setMetaTag(content, "property", "og:title", title);
        content = setMetaTag(content, "property", "og:site_name", site);
        content = setMetaTag(content, "property", "og:description", desc);
        // 4) og:image：默认指向真正存在的 PNG（/favicon 走静态兜底会返回 HTML，分享卡片会没有图）
        String imageUrl = nonEmpty(ogImage, faviconUrl);
        content = setMetaTag(content, "property", "og:image", imageUrl);
        // 4b) canonical：告诉搜索引擎本页的规范地址，避免 /blog 与 /blog?id=1 之类重复收录
        content = setLinkTag(content, "canonical", pageUrl);
        // 5) application-name meta（必应 / 浏览器标签等识别站点名，避免直接显示裸域名）
        if (site != null && !site.isEmpty() && !content.contains("name=\"application-name\"")) {
            content = injectInHead(content, "\n<meta name=\"application-name\" content=\"" + escapeHtml(site) + "\">");
        }
        // 6) JSON-LD 结构化数据（提升必应等搜索引擎对站点名 / 图标的识别）
        if (!content.contains("application/ld+json") && (title != null && !title.isEmpty() || site != null)) {
            String siteName = site == null || site.isEmpty() ? (title == null ? "" : title) : site;
            String jsonLd = "\n<script type=\"application/ld+json\">{\"@context\":\"https://schema.org\",\"@type\":\"WebSite\",\"name\":\""
                    + jsonEsc(siteName) + "\",\"alternateName\":\"" + jsonEsc(siteName + "服务器") + "\""
                    + ",\"url\":\"" + jsonEsc(baseUrl.isEmpty() ? "/" : baseUrl + "/") + "\""
                    + ",\"description\":\"" + jsonEsc(desc == null ? "" : desc)
                    + "\",\"image\":\"" + jsonEsc(imageUrl) + "\""
                    + ",\"logo\":{\"@type\":\"ImageObject\",\"url\":\"" + jsonEsc(logoUrl) + "\",\"width\":512,\"height\":512}"
                    + ",\"publisher\":{\"@type\":\"Organization\",\"name\":\"" + jsonEsc(siteName) + "\""
                    + ",\"url\":\"" + jsonEsc(baseUrl.isEmpty() ? "/" : baseUrl + "/") + "\""
                    + ",\"logo\":{\"@type\":\"ImageObject\",\"url\":\"" + jsonEsc(logoUrl) + "\",\"width\":512,\"height\":512}}"
                    + "}</script>";
            content = injectInHead(content, jsonLd + (extraJsonLd == null ? "" : extraJsonLd));
        } else if (extraJsonLd != null) {
            content = injectInHead(content, extraJsonLd);
        }
        return content;
    }

    /** 替换（或补插）一个 &lt;link&gt; 标签，如 rel="canonical"。 */
    private static String setLinkTag(String content, String rel, String href) {
        if (href == null || href.isEmpty()) return content;
        String tag = "<link rel=\"" + rel + "\" href=\"" + escapeHtml(href) + "\">";
        java.util.regex.Pattern p = java.util.regex.Pattern.compile(
                "(?is)<link\\b[^>]*\\brel\\s*=\\s*[\"']" + java.util.regex.Pattern.quote(rel) + "[\"'][^>]*>");
        java.util.regex.Matcher m = p.matcher(content);
        if (m.find()) return m.replaceFirst(java.util.regex.Matcher.quoteReplacement(tag));
        return injectInHead(content, "\n" + tag);
    }

    /**
     * 替换（或补插）一个 &lt;meta&gt; 标签。
     * 匹配时只看 name/property 的键，忽略 id、content 的先后顺序，所以模板里写死的
     * <meta name="description" id="blogMetaDesc" content="..."> 也能被正确替换而不是叠加一条。
     *
     * @param attr  属性名：name 或 property
     * @param key   属性值，如 description / keywords / og:title
     * @param value 新的 content 内容（为空则不做任何事）
     */
    private static String setMetaTag(String content, String attr, String key, String value) {
        if (value == null || value.isEmpty()) return content;
        String tag = "<meta " + attr + "=\"" + key + "\" content=\"" + escapeHtml(value) + "\">";
        java.util.regex.Pattern p = java.util.regex.Pattern.compile(
                "(?is)<meta\\b[^>]*\\b" + attr + "\\s*=\\s*[\"']" + java.util.regex.Pattern.quote(key) + "[\"'][^>]*>");
        java.util.regex.Matcher m = p.matcher(content);
        if (m.find()) return m.replaceFirst(java.util.regex.Matcher.quoteReplacement(tag));
        return injectInHead(content, "\n" + tag);
    }

    /** 把字符串转成安全的 JS 字面量（含引号，并转义 < > & 以免打断 script 标签）。 */
    private static String jsStr(String s) {
        if (s == null) return "\"\"";
        StringBuilder sb = new StringBuilder("\"");
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '\\': sb.append("\\\\"); break;
                case '"': sb.append("\\\""); break;
                case '\n': sb.append("\\n"); break;
                case '\r': sb.append("\\r"); break;
                case '\t': sb.append("\\t"); break;
                case '<': sb.append("\\u003c"); break;
                case '>': sb.append("\\u003e"); break;
                case '&': sb.append("\\u0026"); break;
                default: sb.append(c);
            }
        }
        return sb.append("\"").toString();
    }

    /** JSON 字符串转义（处理 \\ 与嵌套引号，供 structured data 使用）。 */
    private static String jsonEsc(String s) {
        if (s == null) return "";
        return s.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    /** 在 &lt;head&gt; 之后插入标签（若无 head 则放在最前）。 */
    private static String injectInHead(String content, String tags) {
        java.util.regex.Matcher hm = java.util.regex.Pattern.compile("(?i)<head\\s*>").matcher(content);
        if (hm.find()) return hm.replaceFirst(java.util.regex.Matcher.quoteReplacement("<head>" + tags));
        return tags + content;
    }

    /** 检查客户端是否支持 gzip */
    private boolean supportsGzip(HttpExchange exchange) {
        String ae = exchange.getRequestHeaders().getFirst("Accept-Encoding");
        return ae != null && ae.contains("gzip");
    }

    /**
     * 发送二进制响应，自动判断是否需要 gzip 压缩。
     * 仅对 SVG、JSON 等文本格式的二进制数据做压缩；PNG/JPEG/GIF/WebP 已压缩，跳过。
     */
    private void sendBinaryResponse(HttpExchange exchange, int code, byte[] data, String contentType) throws IOException {
        // 用 set 替换（而不是 add 追加）：/api/* 路由进入前已默认加过 application/json，
        // 追加会导致响应里出现两个 Content-type，浏览器取第一个而把图片当成 JSON。
        exchange.getResponseHeaders().set("Content-Type", contentType);
        // HEAD 只回响应头不带 body，避免 sendResponseHeaders 的 content-length 警告
        if ("HEAD".equalsIgnoreCase(exchange.getRequestMethod())) {
            exchange.getResponseHeaders().set("Content-Length", String.valueOf(data.length));
            exchange.sendResponseHeaders(code, -1);
            return;
        }
        try {
            // PNG/GIF/JPEG/WebP 本身已经是压缩格式，gzip 再压意义不大
            if (supportsGzip(exchange) && data.length > 256
                    && (contentType.equals("image/svg+xml") || contentType.startsWith("text/")
                        || contentType.startsWith("application/json") || contentType.startsWith("application/javascript"))) {
                ByteArrayOutputStream baos = new ByteArrayOutputStream(data.length / 2);
                try (GZIPOutputStream gzip = new GZIPOutputStream(baos)) {
                    gzip.write(data);
                }
                byte[] compressed = baos.toByteArray();
                if (compressed.length < data.length) {
                    exchange.getResponseHeaders().add("Content-Encoding", "gzip");
                    exchange.getResponseHeaders().add("Vary", "Accept-Encoding");
                    exchange.sendResponseHeaders(code, compressed.length);
                    try (OutputStream os = exchange.getResponseBody()) { os.write(compressed); }
                    return;
                }
            }
            exchange.sendResponseHeaders(code, data.length);
            try (OutputStream os = exchange.getResponseBody()) { os.write(data); }
        } catch (Exception ignored) {}
    }

    private void sendResponse(HttpExchange exchange, int code, String body) throws IOException {
        if ("HEAD".equalsIgnoreCase(exchange.getRequestMethod())) { exchange.sendResponseHeaders(code, -1); return; }
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        try {
            if (supportsGzip(exchange) && bytes.length > 256) {
                // gzip 压缩（仅对大于 256 字节的内容压缩，避免小内容反增体积）
                ByteArrayOutputStream baos = new ByteArrayOutputStream(bytes.length / 2);
                try (GZIPOutputStream gzip = new GZIPOutputStream(baos)) {
                    gzip.write(bytes);
                }
                byte[] compressed = baos.toByteArray();
                // 仅在压缩后确实更小时才使用
                if (compressed.length < bytes.length) {
                    exchange.getResponseHeaders().add("Content-Encoding", "gzip");
                    exchange.getResponseHeaders().add("Vary", "Accept-Encoding");
                    exchange.sendResponseHeaders(code, compressed.length);
                    try (OutputStream os = exchange.getResponseBody()) {
                        os.write(compressed);
                        return;
                    }
                }
            }
            // 不压缩或压缩无收益时：原样发送
            exchange.sendResponseHeaders(code, bytes.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(bytes);
            }
        } catch (Exception ignored) {
            // exchange 可能已被关闭，静默忽略
        }
    }

    private void send404(HttpExchange exchange) throws IOException {
        sendResponse(exchange, 404, "Not Found");
    }

    /** 友好的 404 页面：带 noindex，避免软 404 被搜索引擎收录。 */
    private void send404Page(HttpExchange exchange) throws IOException {
        String base = getBaseUrl(exchange);
        JsonObject landing = loadLandingObj();
        String site = nonEmpty(field(landing, "title"), field(landing, "adminTitle"), "星玥未眠");
        String html = "<!DOCTYPE html><html lang=\"zh-CN\"><head><meta charset=\"utf-8\"><link rel=\"stylesheet\" href=\"/ui-enhance.css\"><script src=\"/ui-enhance.js\" defer></script>"
                + "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">"
                + "<meta name=\"robots\" content=\"noindex,nofollow\">"
                + "<title>页面不存在 - " + escapeHtml(site) + "</title>"
                + "<link rel=\"icon\" href=\"/favicon.png\" type=\"image/png\">"
                + "<style>body{margin:0;min-height:100vh;display:flex;align-items:center;justify-content:center;"
                + "background:#faf5f5;color:#3a2a2a;font-family:-apple-system,'Segoe UI','Microsoft YaHei',sans-serif}"
                + "div{text-align:center;padding:24px}h1{font-size:64px;margin:0;color:#e080a0}"
                + "p{color:#7a6060;margin:10px 0 22px}"
                + "a{display:inline-block;padding:10px 22px;border-radius:10px;background:#e080a0;color:#fff;text-decoration:none}"
                + "a+a{margin-left:10px;background:transparent;border:1px solid #f0e0e0;color:#7a6060}</style></head><body><div>"
                + "<h1>404</h1><p>这个页面不存在，或者已经被移动了。</p>"
                + "<a href=\"/\">返回首页</a><a href=\"/blog\">去博客逛逛</a>"
                + "</div></body></html>";
        exchange.getResponseHeaders().add("Content-Type", "text/html; charset=utf-8");
        exchange.getResponseHeaders().add("X-Robots-Tag", "noindex, nofollow");
        sendResponse(exchange, 404, html);
    }

    /**
     * 请求体上限。旧实现 readAllBytes() 无上限，任何人发一个几 GB 的 body
     * 就能把堆吃光（OOM 直接等于全站下线）。96MB 足够覆盖 base64 视频上传。
     */
    private static final int MAX_BODY_BYTES = 96 * 1024 * 1024;

    private String readBody(HttpExchange exchange) throws IOException {
        String cl = exchange.getRequestHeaders().getFirst("Content-Length");
        if (cl != null) {
            try {
                if (Long.parseLong(cl.trim()) > MAX_BODY_BYTES) throw new IOException("request body too large");
            } catch (NumberFormatException ignored) {}
        }
        java.io.InputStream in = exchange.getRequestBody();
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        int total = 0;
        while ((n = in.read(buf)) > 0) {
            total += n;
            if (total > MAX_BODY_BYTES) throw new IOException("request body too large");
            out.write(buf, 0, n);
        }
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }

    // ==================== 文件库 ====================

    private void handleFileLibraryApi(HttpExchange exchange, String path, String method) throws IOException {
        // 只记路径，不记 query：<a> 下载会把 token 放在 ?t= 里，整条 URI 落日志等于把登录态写进文件
        XingyueBot.LOGGER.info("FileLibrary API: {} {} path={}", method, exchange.getRequestURI().getPath(), path);
        String token = exchange.getRequestHeaders().getFirst("X-Auth-Token");
        if (token == null || token.isBlank()) {
            // <a> 标签下载无法带 header，允许 ?t= 传 token
            token = parseQuery(exchange).get("t");
        }
        if (token == null || !auth.validateToken(token)) { sendResponse(exchange, 401, "{\"error\":\"unauthorized\"}"); return; }
        String username = auth.getUsernameByToken(token);
        if (username == null) { sendResponse(exchange, 401, "{\"error\":\"unauthorized\"}"); return; }
        boolean isAdminUser = auth.isAdmin(username);
        boolean isFileAdminUser = auth.isFileAdmin(username);
        // 非 admin/fileadmin 仅允许读操作（list/folders/usage/download/raw/download-zip）
        if (!isAdminUser && !isFileAdminUser && !"GET".equals(method)) {
            String writePath = path;
            if (writePath.contains("?")) writePath = writePath.substring(0, writePath.indexOf('?'));
            boolean readOnly = writePath.equals("/file-library/list") || writePath.equals("/file-library/folders")
                    || writePath.equals("/file-library/usage") || writePath.equals("/file-library/download")
                    || writePath.equals("/file-library/raw") || writePath.equals("/file-library/download-zip")
                    || writePath.equals("/file-library/tg-info") || writePath.equals("/file-library/hash");
            if (!readOnly) { sendResponse(exchange, 403, "{\"error\":\"无权限，仅管理员可执行写操作\"}"); return; }
        }
        try {
            switch (path) {
                case "/file-library/list" -> {
                    if (!"GET".equals(method)) { sendResponse(exchange, 405, "{\"error\":\"method not allowed\"}"); return; }
                    java.util.Map<String, String> q = parseQuery(exchange);
                    String relPath = q.getOrDefault("path", "");
                    // 文件夹密码检查：当前路径或其任意父级有密码且未解锁
                    String protectedAncestor = FileLibraryStore.findProtectedAncestor(relPath);
                    if (protectedAncestor != null) {
                        java.util.Set<String> unlocked = unlockedFolders.get(username);
                        boolean ok = unlocked != null && unlocked.contains(protectedAncestor);
                        if (!ok) {
                            sendResponse(exchange, 403, "{\"error\":\"该文件夹已加密，需要密码\",\"requiresPwd\":true,\"folder\":\"" + FileLibraryStore.escPublic(protectedAncestor) + "\"}");
                            return;
                        }
                    }
                    JsonObject merged;
                    try {
                        merged = JsonParser.parseString(FileLibraryStore.list(
                                relPath, q.getOrDefault("q", ""),
                                q.getOrDefault("sort", "name"), q.getOrDefault("order", "asc"))).getAsJsonObject();
                    } catch (Exception listErr) {
                        // 兜底：目录不存在或文件系统异常时返回空列表，避免 400
                        XingyueBot.LOGGER.warn("FileLibrary list fallback: {}", listErr.getMessage());
                        merged = new JsonObject();
                        merged.addProperty("path", relPath);
                        merged.add("folders", new com.google.gson.JsonArray());
                        merged.add("files", new com.google.gson.JsonArray());
                    }
                    // 合并 TG 云储存条目（文件夹是本地真实目录，TG 文件挂在其下）
                    com.google.gson.JsonArray files = merged.getAsJsonArray("files");
                    List<FileLibraryStore.TgEntry> tgs = FileLibraryStore.listTgEntries( relPath);
                    String workerUrl = ImageHostStore.getTgConfig().workerUrl;
                    String workerBase = workerUrl.replaceAll("/$", "");
                    for (FileLibraryStore.TgEntry te : tgs) {
                        boolean dup = false;
                        for (var el : files) {
                            if (el.getAsJsonObject().get("name").getAsString().equals(te.name)) { dup = true; break; }
                        }
                        if (dup) continue;
                        JsonObject o = new JsonObject();
                        o.addProperty("name", te.name);
                        o.addProperty("size", te.size);
                        o.addProperty("mtime", te.mtime);
                        o.addProperty("tg", true);
                        String fileUrl = workerBase + "/f/" + te.tgId;
                        o.addProperty("url", fileUrl);
                        // 读清单检查缩略图
                        try {
                            JsonObject manifest = ImageHostStore.readTgManifest(te.tgId);
                            if (manifest != null && manifest.has("thumb_fid")) {
                                o.addProperty("thumbUrl", fileUrl + "?thumb=1");
                            }
                        } catch (Exception ignored) {}
                        files.add(o);
                    }
                    sendResponse(exchange, 200, merged.toString());
                }
                case "/file-library/tg-info" -> {
                    ImageHostStore.TgConfig tg = ImageHostStore.getTgConfig();
                    JsonObject resp = new JsonObject();
                    resp.addProperty("enabled", ImageHostStore.isTgFileLibraryEnabled());
                    resp.addProperty("workerUrl", tg.workerUrl);
                    resp.addProperty("storeKey", tg.storeKey);
                    resp.addProperty("imageChunkMb", tg.imageChunkMb);
                    resp.addProperty("maxSize", tg.maxSize);
                    sendResponse(exchange, 200, resp.toString());
                }
                case "/file-library/register-tg" -> {
                    if (!"POST".equals(method)) { sendResponse(exchange, 405, "{\"error\":\"method not allowed\"}"); return; }
                    try {
                        JsonObject json = JsonParser.parseString(readBody(exchange)).getAsJsonObject();
                        String relPath = json.has("path") && !json.get("path").isJsonNull() ? json.get("path").getAsString() : "";
                        String name = json.get("name").getAsString();
                        long size = json.has("size") ? json.get("size").getAsLong() : 0;
                        if (name.isEmpty() || size <= 0 || size > ImageHostStore.getTgConfig().maxSize) { sendResponse(exchange, 400, "{\"error\":\"文件超过" + maxSizeMb() + "MB限制\"}"); return; }
                        long used = FileLibraryStore.usage() + FileLibraryStore.usageTg();
                        if (used + size > FileLibraryStore.quotaOf(username)) {
                            sendResponse(exchange, 400, "{\"error\":\"文件库空间已满，请联系管理员调整配额\"}");
                            return;
                        }
                        String mime = probeMime(java.nio.file.Path.of(name));
                        String tgId;
                        boolean chunked = json.has("chunks") && json.get("chunks").isJsonArray() && json.getAsJsonArray("chunks").size() > 0;
                        if (chunked) {
                            com.google.gson.JsonArray outChunks = new com.google.gson.JsonArray();
                            com.google.gson.JsonArray msgIds = new com.google.gson.JsonArray();
                            int idx2 = 0;
                            for (var el : json.getAsJsonArray("chunks")) {
                                JsonObject c = el.getAsJsonObject();
                                String fid = c.has("fileId") ? c.get("fileId").getAsString() : "";
                                if (fid.isEmpty()) { sendResponse(exchange, 400, "{\"error\":\"分片信息不完整\"}"); return; }
                                JsonObject oc = new JsonObject();
                                oc.addProperty("index", idx2++);
                                oc.addProperty("fid", fid);
                                if (c.has("filePath") && !c.get("filePath").isJsonNull()) oc.addProperty("filePath", c.get("filePath").getAsString());
                                oc.addProperty("size", c.has("size") ? c.get("size").getAsLong() : 0);
                                outChunks.add(oc);
                                msgIds.add(c.has("messageId") ? c.get("messageId").getAsInt() : -1);
                            }
                            tgId = ImageHostStore.writeTgManifestChunks(name, mime, size, outChunks, msgIds,
                                    json.has("thumb_fid") && !json.get("thumb_fid").isJsonNull() ? json.get("thumb_fid").getAsString() : null,
                                    json.has("thumb_fp") && !json.get("thumb_fp").isJsonNull() ? json.get("thumb_fp").getAsString() : null);
                        } else {
                            String fileId = json.has("fileId") ? json.get("fileId").getAsString() : "";
                            String filePath = json.has("filePath") && !json.get("filePath").isJsonNull() ? json.get("filePath").getAsString() : null;
                            int messageId = json.has("messageId") ? json.get("messageId").getAsInt() : -1;
                            if (fileId.isEmpty() || messageId < 0) { sendResponse(exchange, 400, "{\"error\":\"缺少 TG 上传凭证\"}"); return; }
                            String thumbFid = json.has("thumb_fid") && !json.get("thumb_fid").isJsonNull() ? json.get("thumb_fid").getAsString() : null;
                            String thumbFp = json.has("thumb_fp") && !json.get("thumb_fp").isJsonNull() ? json.get("thumb_fp").getAsString() : null;
                            tgId = ImageHostStore.writeTgManifest(name, mime, size, fileId, filePath, messageId, thumbFid, thumbFp);
                        }
                        if (tgId == null) { sendResponse(exchange, 500, "{\"error\":\"清单写入失败\"}"); return; }
                        String saved = FileLibraryStore.registerTg( relPath, name, size, tgId);
                        String url = ImageHostStore.getTgConfig().workerUrl.replaceAll("/$", "") + "/f/" + tgId;
                        sendResponse(exchange, 200, "{\"ok\":true,\"name\":\"" + saved.replace("\\", "\\\\").replace("\"", "\\\"") + "\",\"size\":" + size + ",\"tg\":true,\"url\":\"" + url + "\"}");
                    } catch (IllegalArgumentException | IllegalStateException e) {
                        XingyueBot.LOGGER.warn("register-tg 400: {}", e.getMessage());
                        sendResponse(exchange, 400, "{\"error\":\"" + e.getMessage().replace("\"", "'") + "\"}");
                    } catch (Exception e) {
                        XingyueBot.LOGGER.error("register-tg error", e);
                        sendResponse(exchange, 500, "{\"error\":\"internal error\"}");
                    }
                }
                case "/file-library/folders" -> {
                    StringBuilder sb = new StringBuilder("{\"folders\":[");
                    try {
                        List<String> fs = FileLibraryStore.listAllFolders();
                        for (int i = 0; i < fs.size(); i++) {
                            if (i > 0) sb.append(',');
                            sb.append('"').append(fs.get(i).replace("\\", "\\\\").replace("\"", "\\\"")).append('"');
                        }
                    } catch (Exception e) { XingyueBot.LOGGER.warn("folders fallback: {}", e.getMessage()); }
                    sendResponse(exchange, 200, sb.append("]}").toString());
                }
                case "/file-library/usage" -> {
                    long used = 0, quota = 1073741824;
                    try {
                        used = FileLibraryStore.usage() + FileLibraryStore.usageTg();
                        quota = FileLibraryStore.quotaOf(username);
                    } catch (Exception e) { XingyueBot.LOGGER.warn("usage fallback: {}", e.getMessage()); }
                    sendResponse(exchange, 200, "{\"used\":" + used + ",\"quota\":" + quota + "}");
                }
                case "/file-library/mkdir", "/file-library/rename", "/file-library/delete",
                     "/file-library/move", "/file-library/upload" -> {
                    if (!"POST".equals(method)) { sendResponse(exchange, 405, "{\"error\":\"method not allowed\"}"); return; }
                    handleFileLibraryPost(exchange, username, path.substring("/file-library/".length()));
                }
                case "/file-library/hash" -> {
                    if (!"GET".equals(method)) { sendResponse(exchange, 405, "{\"error\":\"method not allowed\"}"); return; }
                    java.util.Map<String, String> hq = parseQuery(exchange);
                    String hPath = hq.getOrDefault("path", "");
                    String hName = hq.get("name");
                    if (hName == null || hName.isBlank()) { sendResponse(exchange, 400, "{\"error\":\"name required\"}"); return; }
                    String hProtected = FileLibraryStore.findProtectedAncestor(hPath);
                    if (hProtected != null) {
                        java.util.Set<String> hUnlocked = unlockedFolders.get(username);
                        boolean hOk = hUnlocked != null && hUnlocked.contains(hProtected);
                        if (!hOk) { sendResponse(exchange, 403, "{\"error\":\"该文件夹已加密，需要密码\",\"requiresPwd\":true}"); return; }
                    }
                    JsonObject jo = new JsonObject();
                    FileLibraryStore.TgEntry hTe = null;
                    try { hTe = FileLibraryStore.findTgEntry(hPath, hName); } catch (Exception ignored) {}
                    if (hTe != null) {
                        jo.addProperty("remote", true);
                        jo.addProperty("sha256", "");
                        jo.addProperty("size", hTe.size);
                        jo.addProperty("mtime", hTe.mtime);
                        jo.addProperty("note", "该文件存放在 TG 云储存，暂不支持服务端计算");
                        sendResponse(exchange, 200, jo.toString());
                        return;
                    }
                    java.nio.file.Path hFile = FileLibraryStore.resolveFile(hPath, hName);
                    if (hFile == null || !java.nio.file.Files.isRegularFile(hFile)) { sendResponse(exchange, 404, "{\"error\":\"文件不存在\"}"); return; }
                    java.io.File hf = hFile.toFile();
                    String cacheKey = hf.getAbsolutePath() + "|" + hf.length() + "|" + hf.lastModified();
                    String cached = fileHashCache.get(cacheKey);
                    if (cached == null) {
                        try { cached = FileLibraryStore.sha256File(hf); }
                        catch (Exception e) { sendResponse(exchange, 500, "{\"error\":\"计算失败\"}"); return; }
                        if (fileHashCache.size() > 2000) fileHashCache.clear();
                        fileHashCache.put(cacheKey, cached);
                    }
                    jo.addProperty("remote", false);
                    jo.addProperty("sha256", cached);
                    jo.addProperty("alg", "SHA-256");
                    jo.addProperty("size", hf.length());
                    jo.addProperty("mtime", hf.lastModified());
                    sendResponse(exchange, 200, jo.toString());
                }
                case "/file-library/download", "/file-library/raw" -> {
                    if (!"GET".equals(method) && !"HEAD".equals(method)) { sendResponse(exchange, 405, "{\"error\":\"method not allowed\"}"); return; }
                    java.util.Map<String, String> q = parseQuery(exchange);
                    String relPath = q.getOrDefault("path", "");
                    String name = q.get("name");
                    // 文件夹密码检查：文件所在目录（或父级）加密且未解锁
                    String protectedAncestor = FileLibraryStore.findProtectedAncestor(relPath);
                    if (protectedAncestor != null) {
                        java.util.Set<String> unlocked = unlockedFolders.get(username);
                        boolean ok = unlocked != null && unlocked.contains(protectedAncestor);
                        if (!ok) { sendResponse(exchange, 403, "{\"error\":\"该文件夹已加密，需要密码\",\"requiresPwd\":true,\"folder\":\"" + FileLibraryStore.escPublic(protectedAncestor) + "\"}"); return; }
                    }
                    // TG 云储存条目 → 302 到 Worker 直链
                    FileLibraryStore.TgEntry te = null;
                    try { te = FileLibraryStore.findTgEntry( relPath, name); } catch (Exception ignored) {}
                    if (te != null) {
                        exchange.getResponseHeaders().add("Location", ImageHostStore.getTgFileUrl(te.tgId));
                        sendResponse(exchange, 302, "");
                        return;
                    }
                    Path file = FileLibraryStore.resolveFile( relPath, name);
                    boolean download = path.endsWith("/download");
                    String mime = probeMime(file);
                    exchange.getResponseHeaders().add("Content-Type", mime);
                    if (download) {
                        exchange.getResponseHeaders().add("Content-Disposition", "attachment; filename*=UTF-8''" + java.net.URLEncoder.encode(file.getFileName().toString(), StandardCharsets.UTF_8).replace("+", "%20"));
                    } else {
                        exchange.getResponseHeaders().add("Content-Disposition", "inline");
                        exchange.getResponseHeaders().add("Cache-Control", "private, max-age=3600");
                    }
                     long size = Files.size(file);
                     String range = exchange.getRequestHeaders().getFirst("Range");
                     if (range != null && range.startsWith("bytes=")) {
                         String[] parts = range.substring(6).split("-", 2);
                         long start = Long.parseLong(parts[0]);
                         long end = parts.length > 1 && !parts[1].isEmpty() ? Long.parseLong(parts[1]) : size - 1;
                         if (start < 0 || start >= size || end < start) { exchange.getResponseHeaders().add("Content-Range", "bytes */" + size); sendResponse(exchange, 416, ""); return; }
                         end = Math.min(end, size - 1);
                         long length = end - start + 1;
                         exchange.getResponseHeaders().add("Accept-Ranges", "bytes");
                         exchange.getResponseHeaders().add("Content-Range", "bytes " + start + "-" + end + "/" + size);
                         exchange.sendResponseHeaders(206, length);
                         try (InputStream in = Files.newInputStream(file); OutputStream os = exchange.getResponseBody()) {
                             in.skipNBytes(start);
                             byte[] buffer = new byte[8192];
                             long remaining = length;
                             while (remaining > 0) { int n = in.read(buffer, 0, (int)Math.min(buffer.length, remaining)); if (n < 0) break; os.write(buffer, 0, n); remaining -= n; }
                         }
                     } else {
                         exchange.getResponseHeaders().add("Accept-Ranges", "bytes");
                         exchange.sendResponseHeaders(200, size > 0 ? size : -1);
                         try (OutputStream os = exchange.getResponseBody()) { Files.copy(file, os); }
                     }
                }
                case "/file-library/download-zip" -> {
                    if (!"POST".equals(method)) { sendResponse(exchange, 405, "{\"error\":\"method not allowed\"}"); return; }
                    JsonObject json = JsonParser.parseString(readBody(exchange)).getAsJsonObject();
                    String p = json.has("path") && !json.get("path").isJsonNull() ? json.get("path").getAsString() : "";
                    // 文件夹密码检查
                    String zipProtected = FileLibraryStore.findProtectedAncestor(p);
                    if (zipProtected != null) {
                        java.util.Set<String> unlocked = unlockedFolders.get(username);
                        boolean ok = unlocked != null && unlocked.contains(zipProtected);
                        if (!ok) { sendResponse(exchange, 403, "{\"error\":\"该文件夹已加密，需要密码\",\"requiresPwd\":true,\"folder\":\"" + FileLibraryStore.escPublic(zipProtected) + "\"}"); return; }
                    }
                    List<String> names = new ArrayList<>();
                    for (var el : json.getAsJsonArray("names")) names.add(el.getAsString());
                    if (names.isEmpty()) { sendResponse(exchange, 400, "{\"error\":\"未选择文件\"}"); return; }
                    record ZipItem(String name, Path local, FileLibraryStore.TgEntry tg) {}
                    List<ZipItem> itemsToZip = new ArrayList<>();
                    for (String n : names) {
                        FileLibraryStore.TgEntry te = null;
                        try { te = FileLibraryStore.findTgEntry( p, n); } catch (Exception ignored) {}
                        if (te != null) itemsToZip.add(new ZipItem(n, null, te));
                        else {
                            try { itemsToZip.add(new ZipItem(n, FileLibraryStore.resolveFile( p, n), null)); } catch (Exception ignored) {}
                        }
                    }
                    if (itemsToZip.isEmpty()) { sendResponse(exchange, 400, "{\"error\":\"没有可下载的文件\"}"); return; }
                    exchange.getResponseHeaders().add("Content-Type", "application/zip");
                    exchange.getResponseHeaders().add("Content-Disposition", "attachment; filename=\"library_" + System.currentTimeMillis() + ".zip\"");
                    exchange.sendResponseHeaders(200, 0); // chunked
                    try (OutputStream os = exchange.getResponseBody();
                         java.util.zip.ZipOutputStream zos = new java.util.zip.ZipOutputStream(os, StandardCharsets.UTF_8)) {
                        for (ZipItem it : itemsToZip) {
                            zos.putNextEntry(new java.util.zip.ZipEntry(it.name()));
                            if (it.local() != null) {
                                Files.copy(it.local(), zos);
                            } else {
                                String u = ImageHostStore.getTgFileUrl(it.tg().tgId);
                                try (InputStream in = java.net.URI.create(u).toURL().openStream()) {
                                    in.transferTo(zos);
                                }
                            }
                            zos.closeEntry();
                        }
                    }
                }
                case "/file-library/share/create" -> {
                    if (!"POST".equals(method)) { sendResponse(exchange, 405, "{\"error\":\"method not allowed\"}"); return; }
                    JsonObject json = JsonParser.parseString(readBody(exchange)).getAsJsonObject();
                    String kind = json.has("kind") && !json.get("kind").isJsonNull() ? json.get("kind").getAsString() : "folder";
                    String folderPath = json.has("path") && !json.get("path").isJsonNull() ? json.get("path").getAsString() : "";
                    String fileName = json.has("fileName") && !json.get("fileName").isJsonNull() ? json.get("fileName").getAsString() : "";
                    String shareName = json.has("name") && !json.get("name").isJsonNull() && !json.get("name").getAsString().trim().isEmpty()
                            ? json.get("name").getAsString().trim() : (folderPath.isEmpty() ? "根目录" : folderPath);
                    String password = json.has("password") && !json.get("password").isJsonNull() && !json.get("password").getAsString().isEmpty() ? json.get("password").getAsString() : null;
                    long expireDays = json.has("expireDays") ? json.get("expireDays").getAsLong() : 7;
                    FileLibraryStore.ShareEntry se;
                    if ("file".equals(kind)) {
                        if (fileName.isEmpty() || fileName.contains("/") || fileName.contains("\\") || fileName.contains("..")) {
                            sendResponse(exchange, 400, "{\"error\":\"文件名不合法\"}"); return;
                        }
                        // 文件必须真实存在（本地或 TG 索引里），避免产生死链
                        boolean exists = false;
                        try { exists = Files.isRegularFile(FileLibraryStore.resolveFile(folderPath, fileName)); } catch (Exception ignored) {}
                        if (!exists && FileLibraryStore.findTgEntry(folderPath, fileName) != null) exists = true;
                        if (!exists) { sendResponse(exchange, 404, "{\"error\":\"文件不存在\"}"); return; }
                        se = FileLibraryStore.createFileShare(folderPath, fileName, shareName, password, expireDays, username);
                    } else {
                        se = FileLibraryStore.createShare(folderPath, shareName, password, expireDays, username);
                    }
                    String base = getBaseUrl(exchange);
                    sendResponse(exchange, 200, "{\"ok\":true,\"id\":\"" + se.id + "\",\"url\":\"" + base + "/s/" + se.id + "\"}");
                }
                case "/file-library/share/list" -> {
                    if (!"GET".equals(method)) { sendResponse(exchange, 405, "{\"error\":\"method not allowed\"}"); return; }
                    List<FileLibraryStore.ShareEntry> shares = FileLibraryStore.loadShares();
                    StringBuilder sb = new StringBuilder("{\"shares\":[");
                    for (int i = 0; i < shares.size(); i++) {
                        FileLibraryStore.ShareEntry se = shares.get(i);
                        if (i > 0) sb.append(',');
                        sb.append("{\"id\":\"").append(se.id).append("\",\"kind\":\"").append(se.kind == null ? "folder" : se.kind)
                          .append("\",\"fileName\":").append(se.fileName == null ? "null" : "\"" + FileLibraryStore.escPublic(se.fileName) + "\"")
                          .append(",\"folderPath\":\"").append(FileLibraryStore.escPublic(se.folderPath))
                          .append("\",\"name\":\"").append(FileLibraryStore.escPublic(se.name))
                          .append("\",\"hasPassword\":").append(se.passwordHash != null)
                          .append(",\"expireAt\":").append(se.expireAt)
                          .append(",\"createdAt\":").append(se.createdAt)
                          .append(",\"creator\":\"").append(FileLibraryStore.escPublic(se.creator)).append("\"}");
                    }
                    sb.append("]}");
                    sendResponse(exchange, 200, sb.toString());
                }
                case "/file-library/share/update" -> {
                    if (!"POST".equals(method)) { sendResponse(exchange, 405, "{\"error\":\"method not allowed\"}"); return; }
                    JsonObject json = JsonParser.parseString(readBody(exchange)).getAsJsonObject();
                    String id = json.has("id") ? json.get("id").getAsString() : "";
                    String name = json.has("name") ? json.get("name").getAsString().trim() : "";
                    String password = json.has("password") && !json.get("password").isJsonNull() ? json.get("password").getAsString() : "";
                    long expireDays = json.has("expireDays") ? json.get("expireDays").getAsLong() : 7;
                    if (name.isEmpty()) throw new IllegalArgumentException("分享名称不能为空");
                    if (!FileLibraryStore.updateShare(id, name, password, expireDays)) { sendResponse(exchange, 404, "{\"error\":\"分享不存在\"}"); return; }
                    sendResponse(exchange, 200, "{\"ok\":true}");
                }
                case "/file-library/share/delete" -> {
                    if (!"POST".equals(method)) { sendResponse(exchange, 405, "{\"error\":\"method not allowed\"}"); return; }
                    JsonObject json = JsonParser.parseString(readBody(exchange)).getAsJsonObject();
                    String id = json.has("id") ? json.get("id").getAsString() : "";
                    FileLibraryStore.deleteShare(id);
                    sendResponse(exchange, 200, "{\"ok\":true}");
                }
                case "/file-library/folder/set-password" -> {
                    if (!"POST".equals(method)) { sendResponse(exchange, 405, "{\"error\":\"method not allowed\"}"); return; }
                    if (!isAdminUser && !isFileAdminUser) { sendResponse(exchange, 403, "{\"error\":\"仅管理员可设置文件夹密码\"}"); return; }
                    JsonObject json = JsonParser.parseString(readBody(exchange)).getAsJsonObject();
                    String fp = json.has("path") && !json.get("path").isJsonNull() ? json.get("path").getAsString() : "";
                    String password = json.has("password") && !json.get("password").isJsonNull() ? json.get("password").getAsString() : "";
                    FileLibraryStore.setFolderPassword(fp, password);
                    sendResponse(exchange, 200, "{\"ok\":true}");
                }
                case "/file-library/folder/unlock" -> {
                    if (!"POST".equals(method)) { sendResponse(exchange, 405, "{\"error\":\"method not allowed\"}"); return; }
                    JsonObject json = JsonParser.parseString(readBody(exchange)).getAsJsonObject();
                    String fp = json.has("path") && !json.get("path").isJsonNull() ? json.get("path").getAsString() : "";
                    String password = json.has("password") && !json.get("password").isJsonNull() ? json.get("password").getAsString() : "";
                    boolean ok = FileLibraryStore.verifyFolderPassword(fp, password);
                    if (ok) {
                        // 记录解锁状态（内存，绑定用户，重启失效）
                        unlockedFolders.computeIfAbsent(username, k -> new java.util.HashSet<>())
                            .add(FileLibraryStore.normFolderPath(fp));
                        sendResponse(exchange, 200, "{\"ok\":true}");
                    } else {
                        sendResponse(exchange, 403, "{\"error\":\"密码错误\"}");
                    }
                }
                default -> sendResponse(exchange, 404, "{\"error\":\"unknown endpoint\"}");
            }
        } catch (IllegalArgumentException | IllegalStateException e) {
            XingyueBot.LOGGER.warn("FileLibrary 400: {} - {}", e.getClass().getSimpleName(), e.getMessage());
            sendResponse(exchange, 400, "{\"error\":\"" + e.getMessage().replace("\"", "'") + "\"}");
        } catch (Exception e) {
            XingyueBot.LOGGER.warn("FileLibrary 500: {} - {}", e.getClass().getSimpleName(), e.getMessage());
            sendResponse(exchange, 500, "{\"error\":\"internal error: " + e.getMessage().replace("\"", "'") + "\"}");
        }
    }

    private void handleFileLibraryPost(HttpExchange exchange, String username, String action) throws IOException {
        String body;
        try { body = readBody(exchange); } catch (Exception e) { sendResponse(exchange, 400, "{\"error\":\"请求体读取失败\"}"); return; }
        JsonObject json;
        try { json = JsonParser.parseString(body).getAsJsonObject(); } catch (Exception e) { sendResponse(exchange, 400, "{\"error\":\"JSON 格式错误\"}"); return; }
        String p = json.has("path") && !json.get("path").isJsonNull() ? json.get("path").getAsString() : "";
        switch (action) {
            case "mkdir" -> {
                FileLibraryStore.mkdir( p, json.get("name").getAsString());
                sendResponse(exchange, 200, "{\"ok\":true}");
            }
            case "rename" -> {
                String oldName = json.get("old").getAsString();
                String newName = json.get("new").getAsString();
                FileLibraryStore.TgEntry te = FileLibraryStore.findTgEntry( p, oldName);
                if (te != null) {
                    FileLibraryStore.renameTgEntry( p, oldName, newName);
                } else {
                    boolean isDirectory = false;
                    try { isDirectory = Files.isDirectory(FileLibraryStore.resolveDir(p).resolve(oldName)); } catch (Exception ignored) {}
                    FileLibraryStore.rename(p, oldName, newName);
                    if (isDirectory) FileLibraryStore.updateFolderReferences(p, oldName, newName);
                }
                sendResponse(exchange, 200, "{\"ok\":true}");
            }
            case "delete" -> {
                List<String> names = new ArrayList<>();
                for (var el : json.getAsJsonArray("paths")) names.add(el.getAsString());
                int count = 0;
                List<FileLibraryStore.TgEntry> tgRemoved = new ArrayList<>();
                for (String n : names) {
                    boolean isDir = false;
                    try { isDir = Files.isDirectory(FileLibraryStore.resolveDir( p).resolve(n)); } catch (Exception ignored) {}
                    if (isDir) {
                        // 文件夹：本地递归删 + 清理其下 TG 条目
                        count += FileLibraryStore.delete( p, List.of(n));
                        String prefix = p.isBlank() ? n : p + "/" + n;
                        tgRemoved.addAll(FileLibraryStore.removeTgUnder( prefix));
                    } else {
                        // 先尝试 TG 条目
                        tgRemoved.addAll(FileLibraryStore.removeTgEntries( p, List.of(n)));
                        count += FileLibraryStore.delete( p, List.of(n));
                    }
                }
                for (FileLibraryStore.TgEntry te : tgRemoved) ImageHostStore.deleteTgFile(te.tgId);
                int totalDeleted = count + tgRemoved.size();
                sendResponse(exchange, 200, "{\"ok\":true,\"deleted\":" + totalDeleted + ",\"localDeleted\":" + count + ",\"tgDeleted\":" + tgRemoved.size() + "}");
            }
            case "move" -> {
                List<String> names = new ArrayList<>();
                for (var el : json.getAsJsonArray("paths")) names.add(el.getAsString());
                String target = json.has("target") && !json.get("target").isJsonNull() ? json.get("target").getAsString() : "";
                int moved = 0;
                List<String> tgNames = new ArrayList<>();
                for (String n : names) {
                    boolean isDir = false;
                    try { isDir = Files.isDirectory(FileLibraryStore.resolveDir( p).resolve(n)); } catch (Exception ignored) {}
                    if (isDir) {
                        // 文件夹整体移动（本地目录 + 其下 TG 条目前缀改写）
                        FileLibraryStore.moveFolder( p, n, target);
                        moved++;
                    } else if (FileLibraryStore.findTgEntry( p, n) != null) {
                        tgNames.add(n);
                    } else {
                        moved += FileLibraryStore.move( p, List.of(n), target);
                    }
                }
                if (!tgNames.isEmpty()) moved += FileLibraryStore.moveTgEntries( p, tgNames, target);
                sendResponse(exchange, 200, "{\"ok\":true,\"moved\":" + moved + "}");
            }
            case "upload" -> {
                String name = json.get("name").getAsString();
                String data = json.get("data").getAsString();
                if (data.contains(",")) data = data.substring(data.indexOf(",") + 1);
                byte[] bytes;
                try {
                    bytes = Base64.getDecoder().decode(data);
                } catch (Exception e) {
                    sendResponse(exchange, 400, "{\"error\":\"invalid base64\"}");
                    return;
                }
                if (bytes.length > 100L * 1024 * 1024) { sendResponse(exchange, 400, "{\"error\":\"单个文件不能超过100MB\"}"); return; }
                long used = FileLibraryStore.usage();
                if (used + bytes.length > FileLibraryStore.quotaOf(username)) {
                    sendResponse(exchange, 400, "{\"error\":\"文件库空间已满，请联系管理员调整配额\"}");
                    return;
                }
                String saved = FileLibraryStore.writeFile( p, name, bytes);
                sendResponse(exchange, 200, "{\"ok\":true,\"name\":\"" + saved.replace("\\", "\\\\").replace("\"", "\\\"") + "\",\"size\":" + bytes.length + "}");
            }
            default -> sendResponse(exchange, 404, "{\"error\":\"unknown endpoint\"}");
        }
    }

    private static java.util.Map<String, String> parseQuery(HttpExchange exchange) {
        java.util.Map<String, String> out = new java.util.HashMap<>();
        String query = exchange.getRequestURI().getQuery();
        if (query != null) {
            for (String pair : query.split("&")) {
                int eq = pair.indexOf('=');
                if (eq < 0) continue;
                try {
                    out.put(java.net.URLDecoder.decode(pair.substring(0, eq), "UTF-8"),
                            java.net.URLDecoder.decode(pair.substring(eq + 1), "UTF-8"));
                } catch (Exception ignored) {}
            }
        }
        return out;
    }

    private static String probeMime(Path file) {
        String n = file.getFileName().toString().toLowerCase();
        if (n.endsWith(".png")) return "image/png";
        if (n.endsWith(".jpg") || n.endsWith(".jpeg")) return "image/jpeg";
        if (n.endsWith(".gif")) return "image/gif";
        if (n.endsWith(".webp")) return "image/webp";
        if (n.endsWith(".svg")) return "image/svg+xml";
        if (n.endsWith(".mp4")) return "video/mp4";
        if (n.endsWith(".webm")) return "video/webm";
        if (n.endsWith(".mov")) return "video/quicktime";
        if (n.endsWith(".mp3")) return "audio/mpeg";
        if (n.endsWith(".wav")) return "audio/wav";
        if (n.endsWith(".ogg")) return "audio/ogg";
        if (n.endsWith(".flac")) return "audio/flac";
        if (n.endsWith(".pdf")) return "application/pdf";
        if (n.endsWith(".txt") || n.endsWith(".log") || n.endsWith(".md")) return "text/plain; charset=utf-8";
        if (n.endsWith(".json")) return "application/json";
        if (n.endsWith(".html") || n.endsWith(".htm")) return "text/html; charset=utf-8";
        if (n.endsWith(".zip")) return "application/zip";
        if (n.endsWith(".jar")) return "application/java-archive";
        return "application/octet-stream";
    }

    // ==================== 图片压缩工具 ====================

    /** 压缩结果 */
    private static class CompressResult {
        final byte[] data;
        final int originalSize;
        final int compressedSize;
        final String format; // 输出格式名（"jpeg", "png"）
        CompressResult(byte[] data, int originalSize, int compressedSize, String format) {
            this.data = data;
            this.originalSize = originalSize;
            this.compressedSize = compressedSize;
            this.format = format;
        }
        int savingsPercent() {
            if (originalSize == 0) return 0;
            return (int) ((1.0 - (double) compressedSize / originalSize) * 100);
        }
    }

    /**
     * 压缩图片。
     * 策略：
     *   - JPEG：降低质量到 quality 参数（默认 0.8），通常能缩小 50-70%
     *   - PNG：超大分辨率时等比缩放（maxDim 像素），再用 ImageIO 默认压缩重写
     *   - GIF/WebP：不做压缩（GIF 动画会丢帧；JDK 不支持 WebP）
     * @param imageBytes 原始图片字节
     * @param fileName   文件名（用于判断格式）
     * @param quality    JPEG 压缩质量 0.0~1.0，null 使用默认 0.8
     * @param maxDim     最大边长像素（超过则等比缩小），null 或 0 表示不缩放
     * @return 压缩结果，如果无法压缩则返回 null
     */
    private static CompressResult compressImage(byte[] imageBytes, String fileName, Float quality, Integer maxDim) {
        if (imageBytes == null || imageBytes.length == 0) return null;
        String lower = fileName.toLowerCase();

        // JPEG → 可以通过降低质量大幅压缩
        if (lower.endsWith(".jpg") || lower.endsWith(".jpeg")) {
            return compressJpeg(imageBytes, quality != null ? quality : 0.8f, maxDim);
        }
        // PNG → 可以尝试缩放分辨率来减小体积
        if (lower.endsWith(".png")) {
            return compressPng(imageBytes, maxDim);
        }
        // 其他格式（GIF/WebP/BMP）→ 不做处理
        return null;
    }

    private static CompressResult compressJpeg(byte[] imageBytes, float quality, Integer maxDim) {
        try {
            BufferedImage original = ImageIO.read(new java.io.ByteArrayInputStream(imageBytes));
            if (original == null) return null;

            BufferedImage img = original;
            // 缩放分辨率
            if (maxDim != null && maxDim > 0) {
                img = scaleIfNeeded(original, maxDim);
            }

            // JPEG 压缩
            java.util.Iterator<ImageWriter> writers = ImageIO.getImageWritersByFormatName("jpeg");
            if (!writers.hasNext()) return null;
            ImageWriter writer = writers.next();
            try {
                ImageWriteParam param = writer.getDefaultWriteParam();
                param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
                param.setCompressionQuality(quality);

                ByteArrayOutputStream baos = new ByteArrayOutputStream(imageBytes.length / 2);
                writer.setOutput(new MemoryCacheImageOutputStream(baos));
                writer.write(null, new IIOImage(img, null, null), param);
                byte[] result = baos.toByteArray();
                return new CompressResult(result, imageBytes.length, result.length, "jpeg");
            } finally {
                writer.dispose();
            }
        } catch (Exception e) {
            XingyueBot.LOGGER.warn("JPEG compression failed: {}", e.getMessage());
            return null;
        }
    }

    private static CompressResult compressPng(byte[] imageBytes, Integer maxDim) {
        try {
            BufferedImage original = ImageIO.read(new java.io.ByteArrayInputStream(imageBytes));
            if (original == null) return null;

            BufferedImage img = original;
            // PNG 主要靠缩放分辨率来减小体积
            if (maxDim != null && maxDim > 0) {
                img = scaleIfNeeded(original, maxDim);
            }
            // 如果没缩放，且原图已经是合理大小，不重新编码（避免无谓开销）
            if (img == original && imageBytes.length < 500 * 1024) {
                return null; // 小于 500KB 的 PNG 不压缩
            }

            ByteArrayOutputStream baos = new ByteArrayOutputStream(imageBytes.length / 2);
            ImageIO.write(img, "png", baos);
            byte[] result = baos.toByteArray();
            // 仅在确实更小时才返回
            if (result.length < imageBytes.length) {
                return new CompressResult(result, imageBytes.length, result.length, "png");
            }
            return null;
        } catch (Exception e) {
            XingyueBot.LOGGER.warn("PNG compression failed: {}", e.getMessage());
            return null;
        }
    }

    /** 等比缩放，使最长边不超过 maxDim 像素 */
    private static BufferedImage scaleIfNeeded(BufferedImage src, int maxDim) {
        int w = src.getWidth();
        int h = src.getHeight();
        if (w <= maxDim && h <= maxDim) return src;
        double scale = (double) maxDim / Math.max(w, h);
        int newW = (int) (w * scale);
        int newH = (int) (h * scale);
        BufferedImage scaled = new BufferedImage(newW, newH, BufferedImage.TYPE_INT_RGB);
        java.awt.Graphics2D g = scaled.createGraphics();
        g.setRenderingHint(java.awt.RenderingHints.KEY_INTERPOLATION, java.awt.RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        g.setRenderingHint(java.awt.RenderingHints.KEY_RENDERING, java.awt.RenderingHints.VALUE_RENDER_QUALITY);
        g.drawImage(src, 0, 0, newW, newH, null);
        g.dispose();
        return scaled;
    }

    // ==================== NapCat 群管理操作 ====================

    private String handleNapcatGroupCard(String body) {
        try {
            JsonObject json = JsonParser.parseString(body).getAsJsonObject();
            long groupId = json.get("groupId").getAsLong();
            long userId = json.get("userId").getAsLong();
            String card = json.get("card").getAsString();
            XingyueBot.napCatClient.setGroupCard(groupId, userId, card);
            String msg = card.isEmpty() ? "已清除该用户群名片" : "已设置群名片为: " + card;
            // 在群里发送通知
            XingyueBot.napCatClient.sendGroupMsg(groupId, msg);
            return "{\"ok\":true,\"message\":\"" + msg + "\"}";
        } catch (Exception e) {
            return "{\"ok\":false,\"error\":\"" + e.getMessage().replace("\"", "\\\"") + "\"}";
        }
    }

    private String handleNapcatGroupBan(String body) {
        try {
            JsonObject json = JsonParser.parseString(body).getAsJsonObject();
            long groupId = json.get("groupId").getAsLong();
            long userId = json.get("userId").getAsLong();
            int duration = json.get("duration").getAsInt();
            if (duration <= 0) {
                XingyueBot.napCatClient.setGroupBan(groupId, userId, 0);
                String msg = "已解除禁言";
                XingyueBot.napCatClient.sendGroupMsg(groupId, msg);
                return "{\"ok\":true,\"message\":\"" + msg + "\"}";
            }
            XingyueBot.napCatClient.setGroupBan(groupId, userId, duration);
            String msg = "已禁言 " + duration + " 秒";
            XingyueBot.napCatClient.sendGroupMsg(groupId, msg);
            return "{\"ok\":true,\"message\":\"" + msg + "\"}";
        } catch (Exception e) {
            return "{\"ok\":false,\"error\":\"" + e.getMessage().replace("\"", "\\\"") + "\"}";
        }
    }

    private String handleNapcatGroupKick(String body) {
        try {
            JsonObject json = JsonParser.parseString(body).getAsJsonObject();
            long groupId = json.get("groupId").getAsLong();
            long userId = json.get("userId").getAsLong();
            boolean rejectAdd = json.has("rejectAdd") && json.get("rejectAdd").getAsBoolean();
            String napcatResp = XingyueBot.napCatClient.setGroupKick(groupId, userId, rejectAdd);
            if (napcatResp != null) {
                JsonObject respJson = JsonParser.parseString(napcatResp).getAsJsonObject();
                String status = respJson.has("status") ? respJson.get("status").getAsString() : "";
                if (!"ok".equals(status)) {
                    String errMsg = respJson.has("msg") && !respJson.get("msg").getAsString().isEmpty()
                        ? respJson.get("msg").getAsString() : "";
                    String wording;
                    if (errMsg.contains("管理员") || errMsg.contains("管理員") || errMsg.contains("owner") || errMsg.contains("permission")) {
                        wording = "权限不足，需要管理员权限";
                    } else if (errMsg.contains("群主") || errMsg.contains("不能") || errMsg.contains("无法")) {
                        wording = "无权限踢出该成员";
                    } else {
                        wording = errMsg.isEmpty() ? "操作失败，请检查机器人权限" : errMsg;
                    }
                    return "{\"ok\":false,\"error\":\"" + wording + "\"}";
                }
            }
            String msg = "已踢出QQ: " + userId;
            XingyueBot.napCatClient.sendGroupMsg(groupId, msg);
            return "{\"ok\":true,\"message\":\"" + msg + "\"}";
        } catch (Exception e) {
            return "{\"ok\":false,\"error\":\"" + e.getMessage().replace("\"", "\\\"") + "\"}";
        }
    }

    private String handleNapcatLike(String body) {
        try {
            JsonObject json = JsonParser.parseString(body).getAsJsonObject();
            long userId = json.get("userId").getAsLong();
            int times = json.has("times") ? json.get("times").getAsInt() : 10;
            // 每日限制检查
            String today = java.time.LocalDate.now().toString();
            String likeKey = "like_" + userId;
            String lastLikeDay = (String) XingyueBot.napCatLiked.get(likeKey);
            if (today.equals(lastLikeDay)) {
                return "{\"ok\":false,\"error\":\"今天已经给该用户点赞过了\"}";
            }
            XingyueBot.napCatClient.sendLike(userId, times);
            XingyueBot.napCatLiked.put(likeKey, today);
            return "{\"ok\":true,\"message\":\"已点赞 " + times + " 次\"}";
        } catch (Exception e) {
            return "{\"ok\":false,\"error\":\"" + e.getMessage().replace("\"", "\\\"") + "\"}";
        }
    }

    private String handleNapcatGroupName(String body) {
        try {
            JsonObject json = JsonParser.parseString(body).getAsJsonObject();
            long groupId = json.get("groupId").getAsLong();
            String name = json.get("name").getAsString();
            XingyueBot.napCatClient.setGroupName(groupId, name);
            String msg = "已修改群名为: " + name;
            XingyueBot.napCatClient.sendGroupMsg(groupId, msg);
            return "{\"ok\":true,\"message\":\"" + msg + "\"}";
        } catch (Exception e) {
            return "{\"ok\":false,\"error\":\"" + e.getMessage().replace("\"", "\\\"") + "\"}";
        }
    }

    // ==================== 金币管理 ====================

    private String handleCoinsAdd(String body) {
        try {
            JsonObject json = JsonParser.parseString(body).getAsJsonObject();
            String player = json.get("player").getAsString();
            int amount = json.get("amount").getAsInt();
            if (amount <= 0) return "{\"ok\":false,\"error\":\"数量必须大于0\"}";
            if (XingyueBot.signInManager == null) {
                return "{\"ok\":false,\"error\":\"签到系统未初始化\"}";
            }
            String result = XingyueBot.signInManager.addCoins(player, amount);
            if (result.startsWith("§a")) {
                return "{\"ok\":true,\"message\":\"" + result.replaceAll("§[0-9a-fklmnor]", "").replace("\"", "\\\"") + "\"}";
            }
            return "{\"ok\":false,\"error\":\"" + result.replaceAll("§[0-9a-fklmnor]", "").replace("\"", "\\\"") + "\"}";
        } catch (Exception e) {
            return "{\"ok\":false,\"error\":\"" + e.getMessage().replace("\"", "\\\"") + "\"}";
        }
    }

    private String handleCoinsDeduct(String body) {
        try {
            JsonObject json = JsonParser.parseString(body).getAsJsonObject();
            String player = json.get("player").getAsString();
            int amount = json.get("amount").getAsInt();
            if (amount <= 0) return "{\"ok\":false,\"error\":\"数量必须大于0\"}";
            if (XingyueBot.signInManager == null) {
                return "{\"ok\":false,\"error\":\"签到系统未初始化\"}";
            }
            String result = XingyueBot.signInManager.deductCoins(player, amount);
            if (result.startsWith("§a")) {
                return "{\"ok\":true,\"message\":\"" + result.replaceAll("§[0-9a-fklmnor]", "").replace("\"", "\\\"") + "\"}";
            }
            return "{\"ok\":false,\"error\":\"" + result.replaceAll("§[0-9a-fklmnor]", "").replace("\"", "\\\"") + "\"}";
        } catch (Exception e) {
            return "{\"ok\":false,\"error\":\"" + e.getMessage().replace("\"", "\\\"") + "\"}";
        }
    }

    // ==================== Blog API ====================

    private JsonObject postToJson(BlogStore.BlogPost p, boolean includeContent) {
        JsonObject obj = new JsonObject();
        obj.addProperty("id", p.id);
        obj.addProperty("title", p.title);
        if (includeContent) obj.addProperty("content", p.content);
        obj.addProperty("summary", p.summary);
        obj.addProperty("thumbnail", p.thumbnail != null ? p.thumbnail : "");
        obj.addProperty("author", p.author);
        // 作者昵称和头像
        AuthManager.UserInfo authorInfo = auth.getUser(p.author);
        if (authorInfo != null) {
            obj.addProperty("authorNickname", authorInfo.nickname != null && !authorInfo.nickname.isEmpty() ? authorInfo.nickname : p.author);
            obj.addProperty("authorAvatar", authorInfo.avatar != null ? authorInfo.avatar : "");
        } else {
            obj.addProperty("authorNickname", p.author);
            obj.addProperty("authorAvatar", "");
        }
        obj.addProperty("category", p.category);
        JsonArray ta = new JsonArray();
        if (p.tags != null) for (String t : p.tags) ta.add(t);
        obj.add("tags", ta);
        obj.addProperty("createdAt", p.createdAt);
        obj.addProperty("updatedAt", p.updatedAt);
        obj.addProperty("likes", p.likes);
        obj.addProperty("views", p.views);
        // 返回 likedBy 列表，前端用于判断当前用户是否点赞
        if (p.likedBy != null && !p.likedBy.isEmpty()) {
            JsonArray la = new JsonArray();
            for (String u : p.likedBy) la.add(u);
            obj.add("likedBy", la);
        } else {
            obj.add("likedBy", new JsonArray());
        }
        return obj;
    }

    private JsonObject adjacentJson(BlogStore.BlogPost p) {
        JsonObject o = new JsonObject();
        o.addProperty("id", p.id);
        o.addProperty("title", p.title);
        return o;
    }

    /**
     * 服务器代为下载远端图片（同源转发），失败返回 null。
     * 旧实现每次请求都 new 一个 HttpClient（等于每次新建连接池），且 catch (Exception ignored) 把
     * 超时原因全吞了；线上出现过「?proxy=1 一直转圈 60 秒才断」。现在改为：
     *   - 复用同一个 HttpClient（连接池 + 线程可回收）；
     *   - 分阶段超时（连接 5s / 整个响应 12s），并禁用重定向跟随里可能导致的二次 DNS；
     *   - 失败打 WARN，方便线上定位是 DNS 还是对端慢。
     */
    private static final java.net.http.HttpClient TG_IMAGE_CLIENT = java.net.http.HttpClient.newBuilder()
            .connectTimeout(java.time.Duration.ofSeconds(5))
            .followRedirects(java.net.http.HttpClient.Redirect.NORMAL)
            .executor(java.util.concurrent.Executors.newFixedThreadPool(4, r -> {
                Thread t = new Thread(r, "tg-image-fetch");
                t.setDaemon(true);
                return t;
            }))
            .build();

    private byte[] downloadTgImage(String url) {
        if (url == null || url.isEmpty()) return null;
        try {
            java.net.http.HttpRequest req = java.net.http.HttpRequest.newBuilder(java.net.URI.create(url))
                    .timeout(java.time.Duration.ofSeconds(12))
                    .header("User-Agent", "XingyueBot/1.4.6")
                    .GET()
                    .build();
            java.net.http.HttpResponse<byte[]> resp = TG_IMAGE_CLIENT.send(req, java.net.http.HttpResponse.BodyHandlers.ofByteArray());
            byte[] body = resp.body();
            if (resp.statusCode() == 200 && body != null && body.length > 0 && body.length <= 12 * 1024 * 1024) {
                return body;
            }
            XingyueBot.LOGGER.warn("tg image fetch returned status={} size={} url={}",
                    resp.statusCode(), body == null ? -1 : body.length, url);
        } catch (java.net.http.HttpTimeoutException e) {
            XingyueBot.LOGGER.warn("tg image fetch timeout (12s): {}", url);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            XingyueBot.LOGGER.warn("tg image fetch failed: {} ({})", e.getClass().getSimpleName(), e.getMessage());
        }
        return null;
    }

    /** 从正文提取纯文本摘要（摘要留空时的兜底） */
    private String plainSummary(String html, int max) {
        if (html == null || html.isEmpty()) return "";
        String text = html
            .replaceAll("(?is)<script.*?</script>", " ")
            .replaceAll("(?is)<style.*?</style>", " ")
            .replaceAll("<br\\s*/?>", " ")
            .replaceAll("</(p|div|li|h[1-6])>", " ")
            .replaceAll("<[^>]+>", " ")
            .replace("&nbsp;", " ")
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replaceAll("\\s+", " ")
            .trim();
        if (text.length() > max) text = text.substring(0, max).trim() + "…";
        return text;
    }

    /** 从正文中取第一张图片作为列表缩略图 */
    private String firstImageUrl(String html) {
        if (html == null || html.isEmpty()) return "";
        java.util.regex.Matcher m = java.util.regex.Pattern
            .compile("<img[^>]+src\\s*=\\s*[\"']([^\"']+)[\"']", java.util.regex.Pattern.CASE_INSENSITIVE)
            .matcher(html);
        if (!m.find()) return "";
        String url = m.group(1).trim();
        if (url.length() > 500) return "";
        if (url.startsWith("http://") || url.startsWith("https://") || url.startsWith("/")) return url;
        return "";
    }

    private String handleBlogPosts(HttpExchange exchange, String method) throws IOException {
        if (!"GET".equals(method)) return "{\"error\":\"method not allowed\"}";
        // 支持分页参数: ?page=1&pageSize=10
        String query = exchange.getRequestURI().getQuery();
        int page = 1, pageSize = 10;
        String sort = "";
        if (query != null) {
            for (String param : query.split("&")) {
                String[] kv = param.split("=", 2);
                if (kv.length != 2) continue;
                try {
                    if ("page".equals(kv[0])) page = Integer.parseInt(kv[1]);
                    if ("pageSize".equals(kv[0])) pageSize = Integer.parseInt(kv[1]);
                    if ("sort".equals(kv[0])) sort = kv[1];
                } catch (NumberFormatException ignored) {}
            }
        }
        List<BlogStore.BlogPost> ordered = BlogStore.sortPostsByTime(BlogStore.getAllPosts(), "edited".equals(sort));
        BlogStore.PageResult pr = BlogStore.getPostsPage(ordered, page, pageSize);
        JsonObject resp = new JsonObject();
        resp.addProperty("total", pr.total);
        resp.addProperty("page", pr.page);
        resp.addProperty("pageSize", pr.pageSize);
        resp.addProperty("totalPages", pr.totalPages);
        JsonArray arr = new JsonArray();
        for (BlogStore.BlogPost p : pr.posts) arr.add(postToJson(p, false));
        resp.add("posts", arr);
        return resp.toString();
    }

    private String handleBlogPost(HttpExchange exchange, String method) throws IOException {
        if ("GET".equals(method)) {
            String query = exchange.getRequestURI().getQuery();
            int id = 0;
            if (query != null && query.startsWith("id=")) {
                try { id = Integer.parseInt(query.substring(3)); } catch (NumberFormatException ignored) {}
            }
            if (id <= 0) return "{\"error\":\"invalid id\"}";
            BlogStore.BlogPost p = BlogStore.getPost(id);
            if (p == null) return "{\"error\":\"not found\"}";
            // 浏览量（同一访客 30 分钟内重复打开不重复计数）
            String token = exchange.getRequestHeaders().getFirst("X-Auth-Token");
            String viewer = null;
            if (token != null && auth.validateToken(token)) viewer = auth.getUsernameByToken(token);
            if (viewer == null || viewer.isEmpty()) {
                try { viewer = "ip:" + exchange.getRemoteAddress().getAddress().getHostAddress(); } catch (Exception ignored) {}
            }
            BlogStore.incrementViewOnce(id, viewer);
            p = BlogStore.getPost(id);
            JsonObject obj = postToJson(p, true);
            obj.addProperty("commentCount", BlogStore.getCommentCount(id));
            BlogStore.BlogPost[] adj = BlogStore.getAdjacent(id);
            obj.add("prev", adj[0] == null ? new JsonObject() : adjacentJson(adj[0]));
            obj.add("next", adj[1] == null ? new JsonObject() : adjacentJson(adj[1]));
            return obj.toString();
        } else if ("POST".equals(method)) {
            // 创建/更新 — 需要登录
            String token = exchange.getRequestHeaders().getFirst("X-Auth-Token");
            if (token == null || !auth.validateToken(token)) {
                return "{\"error\":\"unauthorized\"}";
            }
            String username = auth.getUsernameByToken(token);
            if (username == null) {
                return "{\"error\":\"unauthorized\"}";
            }
            String body = readBody(exchange);
            JsonObject json = JsonParser.parseString(body).getAsJsonObject();
            BlogStore.BlogPost p = new BlogStore.BlogPost();
            p.title = json.get("title").getAsString();
            p.content = json.get("content").getAsString();
            p.summary = json.has("summary") ? json.get("summary").getAsString() : "";
            if (p.summary == null) p.summary = "";
            p.summary = p.summary.trim();
            if (p.summary.isEmpty()) p.summary = plainSummary(p.content, 160);
            p.thumbnail = json.has("thumbnail") ? json.get("thumbnail").getAsString() : "";
            if (p.thumbnail == null || p.thumbnail.isEmpty()) p.thumbnail = firstImageUrl(p.content);
            p.author = username;
            p.category = json.has("category") ? json.get("category").getAsString() : "默认";
            p.tags = new java.util.ArrayList<>();
            if (json.has("tags")) {
                JsonArray ta = json.getAsJsonArray("tags");
                for (int i = 0; i < ta.size(); i++) p.tags.add(ta.get(i).getAsString());
            }
            if (json.has("id") && json.get("id").getAsInt() > 0) {
                // 更新 — 只有作者可以
                int updateId = json.get("id").getAsInt();
                String owner = BlogStore.getPostOwner(updateId);
                if (owner == null) return "{\"error\":\"not found\"}";
                // 允许作者或博客管理员更新
                boolean isBlogAdmin = auth.isBlogAdmin(username);
                if (!owner.equals(username) && !isBlogAdmin) {
                    return "{\"error\":\"forbidden\"}";
                }
                BlogStore.BlogPost updated = BlogStore.updatePost(updateId, p, username, isBlogAdmin);
                if (updated == null) return "{\"error\":\"not found or forbidden\"}";
                return "{\"ok\":true,\"id\":" + updated.id + "}";
            } else {
                // 新建
                BlogStore.BlogPost created = BlogStore.addPost(p, username);
                return "{\"ok\":true,\"id\":" + created.id + "}";
            }
        } else if ("DELETE".equals(method)) {
            // 删除 — 需要登录
            String token = exchange.getRequestHeaders().getFirst("X-Auth-Token");
            if (token == null || !auth.validateToken(token)) {
                return "{\"error\":\"unauthorized\"}";
            }
            String username = auth.getUsernameByToken(token);
            if (username == null) {
                return "{\"error\":\"unauthorized\"}";
            }
            String query = exchange.getRequestURI().getQuery();
            int id = 0;
            if (query != null && query.startsWith("id=")) {
                try { id = Integer.parseInt(query.substring(3)); } catch (NumberFormatException ignored) {}
            }
            if (id <= 0) return "{\"error\":\"invalid id\"}";
            // 管理员可以删任何文章，普通用户只能删自己的
            String owner = BlogStore.getPostOwner(id);
            if (owner == null) return "{\"error\":\"not found\"}";
            if (owner.equals(username) || auth.isBlogAdmin(username)) {
                if (BlogStore.adminDeletePost(id)) return "{\"ok\":true}";
                return "{\"error\":\"not found\"}";
            }
            return "{\"error\":\"forbidden\"}";
        }
        return "{\"error\":\"method not allowed\"}";
    }

    // ==================== 博客搜索 ====================

    private String handleBlogSearch(HttpExchange exchange, String method) throws IOException {
        if (!"GET".equals(method)) return "{\"error\":\"method not allowed\"}";
        String query = exchange.getRequestURI().getQuery();
        String keyword = "";
        String cat = "";
        String tag = "";
        String month = "";
        String by = "";
        String sort = "";
        int page = 1, pageSize = 10;
        if (query != null) {
            for (String param : query.split("&")) {
                String[] kv = param.split("=", 2);
                if (kv.length != 2) continue;
                try {
                    String k = java.net.URLDecoder.decode(kv[0], "UTF-8");
                    String v = java.net.URLDecoder.decode(kv[1], "UTF-8");
                    switch (k) {
                        case "keyword" -> keyword = v;
                        case "cat", "category" -> cat = v;
                        case "tag" -> tag = v;
                        case "month" -> month = v;
                        case "by" -> by = v;
                        case "sort" -> sort = v;
                        case "page" -> { try { page = Integer.parseInt(v); } catch (NumberFormatException ignored) {} }
                        case "pageSize" -> { try { pageSize = Integer.parseInt(v); } catch (NumberFormatException ignored) {} }
                    }
                } catch (Exception ignored) {}
            }
        }
        List<BlogStore.BlogPost> result;
        if (!keyword.isEmpty()) result = BlogStore.searchPosts(keyword);
        // "__any__" 表示"全部分类/全部标签"（有任一分类或任一标签的文章）
        else if ("__any__".equals(cat)) result = BlogStore.getPostsWithAnyCategory();
        else if ("__any__".equals(tag)) result = BlogStore.getPostsWithAnyTags();
        else if (!cat.isEmpty()) result = BlogStore.getPostsByCategory(cat);
        else if (!tag.isEmpty()) result = BlogStore.getPostsByTag(tag);
        else if (!month.isEmpty()) result = BlogStore.getPostsByMonth(month, "edited".equals(by));
        else result = BlogStore.getAllPosts();

        boolean orderEdited = sort.isEmpty() ? "edited".equals(by) : "edited".equals(sort);
        result = BlogStore.sortPostsByTime(result, orderEdited);
        BlogStore.PageResult pr = BlogStore.getPostsPage(result, page, pageSize);
        JsonObject resp = new JsonObject();
        resp.addProperty("total", pr.total);
        resp.addProperty("page", pr.page);
        resp.addProperty("pageSize", pr.pageSize);
        resp.addProperty("totalPages", pr.totalPages);
        JsonArray arr = new JsonArray();
        for (BlogStore.BlogPost p : pr.posts) {
            JsonObject obj = postToJson(p, false);
            arr.add(obj);
        }
        resp.add("posts", arr);
        return resp.toString();
    }

    // ==================== 博客分类与标签 ====================

    private String handleBlogCategories(HttpExchange exchange, String method) throws IOException {
        if (!"GET".equals(method)) return "{\"error\":\"method not allowed\"}";
        Map<String, Integer> cats = BlogStore.getCategoryCounts();
        JsonArray arr = new JsonArray();
        for (var entry : cats.entrySet()) {
            JsonObject obj = new JsonObject();
            obj.addProperty("name", entry.getKey());
            obj.addProperty("count", entry.getValue());
            arr.add(obj);
        }
        JsonObject resp = new JsonObject();
        resp.add("categories", arr);
        resp.addProperty("totalWithCategory", BlogStore.getPostsWithAnyCategory().size());
        return resp.toString();
    }

    private String handleBlogTags(HttpExchange exchange, String method) throws IOException {
        if (!"GET".equals(method)) return "{\"error\":\"method not allowed\"}";
        Map<String, Integer> tags = BlogStore.getTagCounts();
        JsonArray arr = new JsonArray();
        for (var entry : tags.entrySet()) {
            JsonObject obj = new JsonObject();
            obj.addProperty("name", entry.getKey());
            obj.addProperty("count", entry.getValue());
            arr.add(obj);
        }
        JsonObject resp = new JsonObject();
        resp.add("tags", arr);
        resp.addProperty("totalWithTags", BlogStore.getPostsWithAnyTags().size());
        return resp.toString();
    }

    // ==================== 博客归档 ====================

    private String handleBlogArchive(HttpExchange exchange, String method) throws IOException {
        if (!"GET".equals(method)) return "{\"error\":\"method not allowed\"}";
        boolean byEdited = "edited".equals(queryParam(exchange, "by"));
        Map<String, Integer> months = BlogStore.getArchiveMonths(byEdited);
        JsonArray arr = new JsonArray();
        for (var entry : months.entrySet()) {
            JsonObject obj = new JsonObject();
            obj.addProperty("month", entry.getKey());
            obj.addProperty("count", entry.getValue());
            arr.add(obj);
        }
        JsonObject resp = new JsonObject();
        resp.add("archive", arr);
        resp.addProperty("by", byEdited ? "edited" : "publish");
        return resp.toString();
    }

    /** 读取 GET 查询参数值（未找到返回 ""） */
    private String queryParam(HttpExchange exchange, String key) {
        String query = exchange.getRequestURI().getQuery();
        if (query == null) return "";
        for (String param : query.split("&")) {
            String[] kv = param.split("=", 2);
            if (kv.length != 2 || !kv[0].equals(key)) continue;
            try {
                return java.net.URLDecoder.decode(kv[1], "UTF-8");
            } catch (Exception ignored) {
                return "";
            }
        }
        return "";
    }

    // ==================== 博客评论 ====================

    private JsonObject commentToJson(BlogStore.BlogComment c) {
        JsonObject obj = new JsonObject();
        obj.addProperty("id", c.id);
        obj.addProperty("postId", c.postId);
        obj.addProperty("parentId", c.parentId);
        obj.addProperty("author", c.author);
        AuthManager.UserInfo commentUser = auth.getUser(c.author);
        if (commentUser != null) {
            obj.addProperty("authorNickname", commentUser.nickname != null && !commentUser.nickname.isEmpty() ? commentUser.nickname : c.author);
            obj.addProperty("authorAvatar", commentUser.avatar != null ? commentUser.avatar : "");
        } else {
            obj.addProperty("authorNickname", c.author);
            obj.addProperty("authorAvatar", "");
        }
        if (c.parentId > 0) {
            BlogStore.BlogComment parent = BlogStore.getCommentById(c.parentId);
            if (parent != null) {
                AuthManager.UserInfo pu = auth.getUser(parent.author);
                obj.addProperty("replyTo", parent.author);
                obj.addProperty("replyToNickname", pu != null && pu.nickname != null && !pu.nickname.isEmpty() ? pu.nickname : parent.author);
            }
        }
        obj.addProperty("content", c.content);
        obj.addProperty("createdAt", c.createdAt);
        obj.addProperty("likes", c.likes);
        JsonArray la = new JsonArray();
        if (c.likedBy != null) for (String u : c.likedBy) la.add(u);
        obj.add("likedBy", la);
        return obj;
    }

    private String handleBlogComments(HttpExchange exchange, String method) throws IOException {
        if ("GET".equals(method)) {
            String query = exchange.getRequestURI().getQuery();
            int postId = 0, page = 1, pageSize = 20;
            if (query != null) {
                for (String param : query.split("&")) {
                    String[] kv = param.split("=", 2);
                    if (kv.length != 2) continue;
                    try {
                        switch (kv[0]) {
                            case "postId" -> postId = Integer.parseInt(kv[1]);
                            case "page" -> page = Integer.parseInt(kv[1]);
                            case "pageSize" -> pageSize = Integer.parseInt(kv[1]);
                        }
                    } catch (NumberFormatException ignored) {}
                }
            }
            if (postId <= 0) return "{\"error\":\"invalid postId\"}";
            BlogStore.CommentPage cp = BlogStore.getCommentsPage(postId, page, Math.min(Math.max(pageSize, 1), 100));
            JsonArray arr = new JsonArray();
            for (BlogStore.BlogComment c : cp.comments) arr.add(commentToJson(c));
            JsonObject resp = new JsonObject();
            resp.add("comments", arr);
            resp.addProperty("total", cp.total);
            resp.addProperty("totalAll", cp.totalAll);
            resp.addProperty("page", cp.page);
            resp.addProperty("pageSize", cp.pageSize);
            resp.addProperty("hasMore", cp.hasMore);
            return resp.toString();
        } else if ("POST".equals(method)) {
            // 发表评论 — 需要登录
            String token = exchange.getRequestHeaders().getFirst("X-Auth-Token");
            if (token == null || !auth.validateToken(token)) {
                return "{\"error\":\"unauthorized\"}";
            }
            String username = auth.getUsernameByToken(token);
            if (username == null) return "{\"error\":\"unauthorized\"}";
            String body = readBody(exchange);
            JsonObject json = JsonParser.parseString(body).getAsJsonObject();
            int postId = json.get("postId").getAsInt();
            int parentId = json.has("parentId") ? json.get("parentId").getAsInt() : 0;
            String content = json.get("content").getAsString().trim();
            if (content.isEmpty()) return "{\"error\":\"content is empty\"}";
            if (content.length() > 2000) content = content.substring(0, 2000);
            BlogStore.BlogComment c = BlogStore.addComment(postId, username, content, parentId);
            if (c == null) return "{\"error\":\"post not found\"}";
            // 发送通知给文章作者
            String postOwner = BlogStore.getPostOwner(postId);
            String postTitle = BlogStore.getPostTitle(postId);
            String preview = content.length() > 50 ? content.substring(0, 50) + "..." : content;
            BlogStore.addNotification("comment", postId, c.id, username, "评论了文章《" + postTitle + "》: " + preview, postOwner);
            // 回复：通知被回复的评论作者
            if (c.parentId > 0) {
                BlogStore.BlogComment parent = BlogStore.getCommentById(c.parentId);
                if (parent != null) {
                    BlogStore.addNotification("reply", postId, c.id, username, "回复了你的评论: " + preview, parent.author);
                }
            }
            JsonObject resp = new JsonObject();
            resp.addProperty("ok", true);
            resp.addProperty("id", c.id);
            return resp.toString();
        } else if ("DELETE".equals(method)) {
            // 删除评论 — 文章作者、评论作者、admin/blogadmin
            String token = exchange.getRequestHeaders().getFirst("X-Auth-Token");
            if (token == null || !auth.validateToken(token)) {
                return "{\"error\":\"unauthorized\"}";
            }
            String username = auth.getUsernameByToken(token);
            if (username == null) return "{\"error\":\"unauthorized\"}";
            String query = exchange.getRequestURI().getQuery();
            int commentId = 0;
            if (query != null && query.startsWith("id=")) {
                try { commentId = Integer.parseInt(query.substring(3)); } catch (NumberFormatException ignored) {}
            }
            if (commentId <= 0) return "{\"error\":\"invalid id\"}";
            // 权限检查：admin/blogadmin、评论作者、文章作者
            if (!auth.isBlogAdmin(username)) {
                // 非管理员需要检查是否是评论作者或文章作者
                BlogStore.BlogComment target = BlogStore.getCommentById(commentId);
                if (target == null) return "{\"error\":\"not found\"}";
                if (!target.author.equals(username)) {
                    String postOwner = BlogStore.getPostOwner(target.postId);
                    if (postOwner == null || !postOwner.equals(username)) {
                        return "{\"error\":\"forbidden\"}";
                    }
                }
            }
            if (BlogStore.deleteComment(commentId)) return "{\"ok\":true}";
            return "{\"error\":\"not found\"}";
        }
        return "{\"error\":\"method not allowed\"}";
    }

    // ==================== 博客点赞 ====================

    private String handleBlogLike(HttpExchange exchange, String method) throws IOException {
        if (!"POST".equals(method)) return "{\"error\":\"method not allowed\"}";
        // 需要登录
        String token = exchange.getRequestHeaders().getFirst("X-Auth-Token");
        if (token == null || !auth.validateToken(token)) {
            return "{\"error\":\"unauthorized\"}";
        }
        String username = auth.getUsernameByToken(token);
        if (username == null) return "{\"error\":\"unauthorized\"}";
        String body = readBody(exchange);
        JsonObject json = JsonParser.parseString(body).getAsJsonObject();
        int postId = json.has("postId") ? json.get("postId").getAsInt() : 0;
        boolean isCommentLike = json.has("type") && "comment".equals(json.get("type").getAsString());
        if (isCommentLike) {
            int commentId = json.get("commentId").getAsInt();
            if (BlogStore.likeComment(commentId, username)) {
                BlogStore.BlogComment c = BlogStore.getCommentById(commentId);
                JsonObject resp = new JsonObject();
                resp.addProperty("ok", true);
                if (c != null) {
                    resp.addProperty("likes", c.likes);
                    JsonArray la = new JsonArray();
                    if (c.likedBy != null) for (String u : c.likedBy) la.add(u);
                    resp.add("likedBy", la);
                    resp.addProperty("commentId", commentId);
                }
                return resp.toString();
            }
            return "{\"error\":\"not found\"}";
        } else {
            // 判断是否是取消点赞（已点过则取消，不发送通知）
            BlogStore.BlogPost p = BlogStore.getPost(postId);
            boolean alreadyLiked = p != null && p.likedBy != null && p.likedBy.contains(username);
            if (BlogStore.toggleLike(postId, username)) {
                // 如果是新点赞，发通知
                if (!alreadyLiked) {
                    String postOwner = BlogStore.getPostOwner(postId);
                    String postTitle = BlogStore.getPostTitle(postId);
                    BlogStore.addNotification("like", postId, 0, username, "赞了文章《" + postTitle + "》", postOwner);
                }
                // 返回最新点赞状态，前端就地更新按钮与数字（不刷新整篇文章）
                BlogStore.BlogPost np = BlogStore.getPost(postId);
                JsonObject resp = new JsonObject();
                resp.addProperty("ok", true);
                if (np != null) {
                    resp.addProperty("likes", np.likes);
                    JsonArray la = new JsonArray();
                    if (np.likedBy != null) for (String u : np.likedBy) la.add(u);
                    resp.add("likedBy", la);
                }
                return resp.toString();
            }
            return "{\"error\":\"not found\"}";
        }
    }

    // ==================== 博客图片上传 ====================

    private String handleBlogImageUpload(HttpExchange exchange, String method) throws IOException {
        if (!"POST".equals(method)) return "{\"error\":\"method not allowed\"}";
        // 需要登录
        String token = exchange.getRequestHeaders().getFirst("X-Auth-Token");
        if (token == null || !auth.validateToken(token)) {
            return "{\"error\":\"unauthorized\"}";
        }
        String username = auth.getUsernameByToken(token);
        if (username == null) {
            return "{\"error\":\"unauthorized\"}";
        }
        try {
            String body = readBody(exchange);
            JsonObject json = JsonParser.parseString(body).getAsJsonObject();
            String imageData = json.get("image").getAsString();
            String rawData = imageData;
            if (rawData.contains(",")) rawData = rawData.substring(rawData.indexOf(",") + 1);
            byte[] imageBytes = Base64.getDecoder().decode(rawData);
            if (imageBytes.length > 2 * 1024 * 1024) {
                return "{\"ok\":false,\"error\":\"图片超过2MB大小限制\"}";
            }
            // ===== ImageIO 图片真实性验证（防恶意文件）=====
            String lowerName = (json.has("fileName") ? json.get("fileName").getAsString() : "image.png").toLowerCase();
            boolean isWebp = lowerName.endsWith(".webp");
            boolean validImage;
            if (isWebp) {
                // JDK ImageIO 不支持 WebP，改用文件头验证 (RIFF....WEBP)
                validImage = imageBytes.length >= 12 &&
                        imageBytes[0] == 'R' && imageBytes[1] == 'I' && imageBytes[2] == 'F' && imageBytes[3] == 'F' &&
                        imageBytes[8] == 'W' && imageBytes[9] == 'E' && imageBytes[10] == 'B' && imageBytes[11] == 'P';
            } else {
                try {
                    java.awt.image.BufferedImage img = javax.imageio.ImageIO.read(new java.io.ByteArrayInputStream(imageBytes));
                    validImage = (img != null);
                } catch (Exception ex) {
                    validImage = false;
                }
            }
            if (!validImage) {
                return "{\"ok\":false,\"error\":\"不是有效的图片文件，已拒绝上传\"}";
            }
            // ===== 图片压缩 =====
            int originalSize = imageBytes.length;
            String fileName = json.has("fileName") ? json.get("fileName").getAsString() : "image.png";
            if (!isWebp) {
                CompressResult cr = compressImage(imageBytes, fileName, 0.8f, 2048);
                if (cr != null && cr.compressedSize < imageBytes.length) {
                    imageBytes = cr.data;
                    imageData = "data:" + ("jpeg".equals(cr.format) ? "image/jpeg" : "image/png") + ";base64," + Base64.getEncoder().encodeToString(imageBytes);
                    XingyueBot.LOGGER.info("Blog image compressed: {} → {} bytes ({}%)", originalSize, cr.compressedSize, cr.savingsPercent());
                }
            }
            String url = BlogStore.saveImage(username, fileName, imageData);
            JsonObject resp = new JsonObject();
            resp.addProperty("ok", true);
            resp.addProperty("url", url);
            return resp.toString();
        } catch (Exception e) {
            XingyueBot.LOGGER.error("Failed to upload blog image: {}", e.getMessage());
            return "{\"ok\":false,\"error\":\"" + e.getMessage().replace("\"", "\\\"") + "\"}";
        }
    }

    private String handleBlogImageList(HttpExchange exchange, String method) throws IOException {
        if (!"GET".equals(method)) return "{\"error\":\"method not allowed\"}";
        try {
            List<String> images = BlogStore.getAllImages();
            JsonArray arr = new JsonArray();
            for (String url : images) {
                JsonObject obj = new JsonObject();
                obj.addProperty("url", url);
                arr.add(obj);
            }
            JsonObject resp = new JsonObject();
            resp.add("images", arr);
            return resp.toString();
        } catch (Exception e) {
            return "{\"ok\":false,\"error\":\"" + e.getMessage().replace("\"", "\\\"") + "\"}";
        }
    }

    // ==================== 用户统计和图片 API ====================

    private String handleUserStats(HttpExchange exchange, String method) throws IOException {
        if (!"GET".equals(method)) return "{\"error\":\"method not allowed\"}";
        String query = exchange.getRequestURI().getQuery();
        String username = "";
        if (query != null && query.startsWith("username=")) {
            username = query.substring("username=".length());
        }
        if (username.isEmpty()) {
            // 从 token 获取
            String token = exchange.getRequestHeaders().getFirst("X-Auth-Token");
            if (token != null && auth.validateToken(token)) username = auth.getUsernameByToken(token);
        }
        if (username == null || username.isEmpty()) return "{\"error\":\"username required\"}";
        try {
            int postCount = BlogStore.getUserPostCount(username);
            int totalLikes = BlogStore.getUserTotalLikes(username);
            int totalViews = BlogStore.getUserTotalViews(username);
            JsonObject resp = new JsonObject();
            resp.addProperty("ok", true);
            resp.addProperty("username", username);
            resp.addProperty("postCount", postCount);
            resp.addProperty("totalLikes", totalLikes);
            resp.addProperty("totalViews", totalViews);
            resp.addProperty("totalComments", BlogStore.getUserTotalComments(username));
            return resp.toString();
        } catch (Exception e) {
            return "{\"ok\":false,\"error\":\"" + e.getMessage().replace("\"", "\\\"") + "\"}";
        }
    }

    private String handleUserImages(HttpExchange exchange, String method) throws IOException {
        if (!"GET".equals(method)) return "{\"error\":\"method not allowed\"}";
        String query = exchange.getRequestURI().getQuery();
        String username = "";
        if (query != null && query.startsWith("username=")) {
            username = query.substring("username=".length());
        }
        if (username.isEmpty()) {
            String token = exchange.getRequestHeaders().getFirst("X-Auth-Token");
            if (token != null && auth.validateToken(token)) username = auth.getUsernameByToken(token);
        }
        if (username == null || username.isEmpty()) return "{\"error\":\"username required\"}";
        try {
            List<String> images = BlogStore.getUserImages(username);
            JsonArray arr = new JsonArray();
            int count = 0;
            for (String url : images) {
                if (count >= 4) break;
                JsonObject obj = new JsonObject();
                obj.addProperty("url", url);
                arr.add(obj);
                count++;
            }
            JsonObject resp = new JsonObject();
            resp.add("images", arr);
            resp.addProperty("total", images.size());
            return resp.toString();
        } catch (Exception e) {
            return "{\"ok\":false,\"error\":\"" + e.getMessage().replace("\"", "\\\"") + "\"}";
        }
    }

    private String handleUserPosts(HttpExchange exchange, String method) throws IOException {
        if (!"GET".equals(method)) return "{\"error\":\"method not allowed\"}";
        String query = exchange.getRequestURI().getQuery();
        String username = "";
        if (query != null && query.startsWith("username=")) {
            username = query.substring("username=".length());
        }
        if (username.isEmpty()) {
            String token = exchange.getRequestHeaders().getFirst("X-Auth-Token");
            if (token != null && auth.validateToken(token)) username = auth.getUsernameByToken(token);
        }
        if (username == null || username.isEmpty()) return "{\"error\":\"username required\"}";
        try {
            List<BlogStore.BlogPost> posts = BlogStore.getUserPosts(username);
            JsonArray arr = new JsonArray();
            for (BlogStore.BlogPost p : posts) {
                JsonObject obj = new JsonObject();
                obj.addProperty("id", p.id);
                obj.addProperty("title", p.title);
                obj.addProperty("summary", p.summary != null ? p.summary : "");
                obj.addProperty("category", p.category != null ? p.category : "");
                obj.addProperty("createdAt", p.createdAt);
                obj.addProperty("likes", p.likes);
                obj.addProperty("views", p.views);
                arr.add(obj);
            }
            JsonObject resp = new JsonObject();
            resp.add("posts", arr);
            return resp.toString();
        } catch (Exception e) {
            return "{\"ok\":false,\"error\":\"" + e.getMessage().replace("\"", "\\\"") + "\"}";
        }
    }

    // ==================== 分类与标签管理 API ====================

    private String handleManageCategories(HttpExchange exchange, String method) throws IOException {
        if ("GET".equals(method)) {
            // 返回预定义分类列表（不要求登录）
            List<String> cats = BlogStore.getManagedCategories();
            JsonArray arr = new JsonArray();
            for (String c : cats) arr.add(c);
            JsonObject resp = new JsonObject();
            resp.add("categories", arr);
            return resp.toString();
        } else if ("POST".equals(method)) {
            // 更新分类列表 — 需要管理员权限
            String token = exchange.getRequestHeaders().getFirst("X-Auth-Token");
            if (token == null || !auth.validateToken(token)) return "{\"error\":\"unauthorized\"}";
            String username = auth.getUsernameByToken(token);
            if (username == null || !auth.isBlogAdmin(username)) return "{\"error\":\"forbidden\"}";
            String body = readBody(exchange);
            JsonObject json = JsonParser.parseString(body).getAsJsonObject();
            JsonArray arr = json.getAsJsonArray("categories");
            List<String> cats = new ArrayList<>();
            for (int i = 0; i < arr.size(); i++) cats.add(arr.get(i).getAsString());
            BlogStore.setManagedCategories(cats);
            return "{\"ok\":true}";
        }
        return "{\"error\":\"method not allowed\"}";
    }

    private String handleManageTags(HttpExchange exchange, String method) throws IOException {
        if ("GET".equals(method)) {
            // 返回预定义标签列表（不要求登录）
            List<String> tags = BlogStore.getManagedTags();
            JsonArray arr = new JsonArray();
            for (String t : tags) arr.add(t);
            JsonObject resp = new JsonObject();
            resp.add("tags", arr);
            return resp.toString();
        } else if ("POST".equals(method)) {
            // 更新标签列表 — 需要管理员权限
            String token = exchange.getRequestHeaders().getFirst("X-Auth-Token");
            if (token == null || !auth.validateToken(token)) return "{\"error\":\"unauthorized\"}";
            String username = auth.getUsernameByToken(token);
            if (username == null || !auth.isBlogAdmin(username)) return "{\"error\":\"forbidden\"}";
            String body = readBody(exchange);
            JsonObject json = JsonParser.parseString(body).getAsJsonObject();
            JsonArray arr = json.getAsJsonArray("tags");
            List<String> tags = new ArrayList<>();
            for (int i = 0; i < arr.size(); i++) tags.add(arr.get(i).getAsString());
            BlogStore.setManagedTags(tags);
            return "{\"ok\":true}";
        }
        return "{\"error\":\"method not allowed\"}";
    }

    // ==================== 通知 API ====================

    private String handleNotifications(HttpExchange exchange, String method) throws IOException {
        if (!"GET".equals(method)) return "{\"error\":\"method not allowed\"}";
        String token = exchange.getRequestHeaders().getFirst("X-Auth-Token");
        if (token == null || !auth.validateToken(token)) return "{\"error\":\"unauthorized\"}";
        String username = auth.getUsernameByToken(token);
        if (username == null) return "{\"error\":\"unauthorized\"}";
        try {
            List<BlogStore.Notification> notifs = BlogStore.getNotificationsForUser(username);
            int unreadCount = BlogStore.getUnreadNotificationCount(username);
            JsonArray arr = new JsonArray();
            for (BlogStore.Notification n : notifs) {
                JsonObject obj = new JsonObject();
                obj.addProperty("id", n.id);
                obj.addProperty("type", n.type);
                obj.addProperty("postId", n.postId);
                if (n.commentId > 0) obj.addProperty("commentId", n.commentId);
                obj.addProperty("fromUser", n.fromUser != null ? n.fromUser : "");
                // 附加发送者的昵称和头像
                AuthManager.UserInfo notifyUser = auth.getUser(n.fromUser);
                if (notifyUser != null) {
                    obj.addProperty("fromUserNickname", notifyUser.nickname != null && !notifyUser.nickname.isEmpty() ? notifyUser.nickname : n.fromUser);
                    obj.addProperty("fromUserAvatar", notifyUser.avatar != null ? notifyUser.avatar : "");
                } else {
                    obj.addProperty("fromUserNickname", n.fromUser != null ? n.fromUser : "");
                    obj.addProperty("fromUserAvatar", "");
                }
                obj.addProperty("content", n.content != null ? n.content : "");
                obj.addProperty("createdAt", n.createdAt);
                obj.addProperty("unread", n.unread);
                arr.add(obj);
            }
            JsonObject resp = new JsonObject();
            resp.add("notifications", arr);
            resp.addProperty("unreadCount", unreadCount);
            // 加上未读私信数量（消息通知也计入）
            int unreadMessages = 0;
            for (Map<String, Object> c : BlogStore.getConversations(username)) {
                unreadMessages += (int) c.get("unread");
            }
            resp.addProperty("unreadMessages", unreadMessages);
            resp.addProperty("totalUnread", unreadCount + unreadMessages);
            return resp.toString();
        } catch (Exception e) {
            return "{\"ok\":false,\"error\":\"" + e.getMessage().replace("\"", "\\\"") + "\"}";
        }
    }

    private String handleNotificationsRead(HttpExchange exchange, String method) throws IOException {
        if (!"POST".equals(method)) return "{\"error\":\"method not allowed\"}";
        String token = exchange.getRequestHeaders().getFirst("X-Auth-Token");
        if (token == null || !auth.validateToken(token)) return "{\"error\":\"unauthorized\"}";
        String username = auth.getUsernameByToken(token);
        if (username == null) return "{\"error\":\"unauthorized\"}";
        int marked = BlogStore.markNotificationsRead(username);
        // 同时把私信会话全部标记已读，消除红点
        for (Map<String, Object> c : BlogStore.getConversations(username)) {
            String other = (String) c.get("withUser");
            if (other != null) BlogStore.markConversationRead(username, other);
        }
        return "{\"ok\":true,\"marked\":" + marked + "}";
    }

    // ==================== 个人中心 API ====================

    private static final Path AVATAR_DIR = Path.of("xingyueblog", "avatars");

    private String handleProfile(HttpExchange exchange, String method) throws IOException {
        String token = exchange.getRequestHeaders().getFirst("X-Auth-Token");
        String username = token != null ? auth.getUsernameByToken(token) : null;

        if ("GET".equals(method)) {
            // GET: 支持 ?username=xxx 查询他人资料，或返回自己的
            String query = exchange.getRequestURI().getQuery();
            if (query != null && query.startsWith("username=")) {
                String queryUsername = query.substring("username=".length());
                username = queryUsername;
            } else if (username == null) {
                username = token != null ? auth.getUsernameByToken(token) : null;
            }
            JsonObject resp = new JsonObject();
            resp.addProperty("ok", true);
            if (username != null) {
                AuthManager.UserInfo user = auth.getUser(username);
                if (user != null) {
                    resp.addProperty("username", user.username);
                    resp.addProperty("nickname", user.nickname != null ? user.nickname : "");
                    resp.addProperty("signature", user.signature != null ? user.signature : "");
                    resp.addProperty("avatar", user.avatar != null ? user.avatar : "");
                    // 收藏夹分享：作者本人开启「在博客个人资料显示」后才对其他访客暴露
                    String _selfName = token != null ? auth.getUsernameByToken(token) : null;
                    boolean _self = username.equals(_selfName);
                    // role 只回给本人：公开返回等于把"谁是管理员"直接列出来
                    if (_self) resp.addProperty("role", user.role);
                    ImageHostStore.FavoriteProfile _fp = ImageHostStore.favProfileExists(username);
                    if (_fp != null && _fp.shareEnabled && _fp.shareId != null && (_fp.blogVisible || _self)) {
                        resp.addProperty("favShareId", _fp.shareId);
                        resp.addProperty("favShareUrl", "/fav/" + _fp.shareId);
                    }
                    if (_self && _fp != null) {
                        resp.addProperty("favShareEnabled", _fp.shareEnabled);
                        resp.addProperty("favBlogVisible", _fp.blogVisible);
                    }
                }
            }
            return resp.toString();
        } else if ("POST".equals(method)) {
            // POST: 更新资料 — 需要登录
            if (username == null) return "{\"error\":\"unauthorized\"}";
            String body = readBody(exchange);
            JsonObject json = JsonParser.parseString(body).getAsJsonObject();
            String nickname = json.has("nickname") ? json.get("nickname").getAsString().trim() : "";
            String signature = json.has("signature") ? json.get("signature").getAsString() : "";
            if (nickname.length() > 24) nickname = nickname.substring(0, 24);
            if (isReservedNickname(nickname)) {
                return "{\"error\":\"该昵称不可使用，请换一个\"}";
            }
            if (auth.updateProfile(username, nickname, signature)) {
                // 如果有头像字段，也更新
                if (json.has("avatar")) {
                    auth.updateAvatar(username, json.get("avatar").getAsString());
                }
                return "{\"ok\":true}";
            }
            return "{\"error\":\"update failed\"}";
        }
        return "{\"error\":\"method not allowed\"}";
    }

    private String handleProfileAvatar(HttpExchange exchange, String method) throws IOException {
        if (!"POST".equals(method)) return "{\"error\":\"method not allowed\"}";
        String token = exchange.getRequestHeaders().getFirst("X-Auth-Token");
        if (token == null || !auth.validateToken(token)) return "{\"error\":\"unauthorized\"}";
        String username = auth.getUsernameByToken(token);
        if (username == null) return "{\"error\":\"unauthorized\"}";
        try {
            String body = readBody(exchange);
            JsonObject json = JsonParser.parseString(body).getAsJsonObject();
            String imageData = json.get("image").getAsString();
            // 解析 base64
            if (imageData.contains(",")) imageData = imageData.substring(imageData.indexOf(",") + 1);
            byte[] imageBytes = Base64.getDecoder().decode(imageData);
            Files.createDirectories(AVATAR_DIR);
            String fileName = username + "_" + System.currentTimeMillis() + ".png";
            Path target = AVATAR_DIR.resolve(fileName);
            Files.write(target, imageBytes);
            String avatarPath = "profile-avatar/" + fileName;
            auth.updateAvatar(username, avatarPath);
            JsonObject resp = new JsonObject();
            resp.addProperty("ok", true);
            resp.addProperty("url", avatarPath);
            return resp.toString();
        } catch (Exception e) {
            return "{\"ok\":false,\"error\":\"" + e.getMessage().replace("\"", "\\\"") + "\"}";
        }
    }

    private String handleDeleteAccount(HttpExchange exchange, String method) throws IOException {
        if (!"POST".equals(method)) return "{\"error\":\"method not allowed\"}";
        String token = exchange.getRequestHeaders().getFirst("X-Auth-Token");
        if (token == null || !auth.validateToken(token)) return "{\"error\":\"unauthorized\"}";
        String username = auth.getUsernameByToken(token);
        if (username == null) return "{\"error\":\"unauthorized\"}";
        String body = readBody(exchange);
        JsonObject json = JsonParser.parseString(body).getAsJsonObject();
        String password = json.get("password").getAsString();
        // 验证密码（verifyPassword 而不是 login：login 会顺手签发一个新 token）
        if (!auth.verifyPassword(username, password)) return "{\"error\":\"密码错误\"}";
        // 强制删除用户
        if (auth.forceRemoveUser(username)) {
            // 同时删除博客数据
            BlogStore.deleteUserData(username);
            return "{\"ok\":true}";
        }
        return "{\"error\":\"删除失败\"}";
    }

    // ==================== 关注系统 ====================
    private String handleFollow(HttpExchange exchange, String method) throws IOException {
        if (!"POST".equals(method)) return "{\"error\":\"method not allowed\"}";
        String token = exchange.getRequestHeaders().getFirst("X-Auth-Token");
        if (token == null || !auth.validateToken(token)) return "{\"error\":\"unauthorized\"}";
        String username = auth.getUsernameByToken(token);
        if (username == null) return "{\"error\":\"unauthorized\"}";
        JsonObject json = JsonParser.parseString(readBody(exchange)).getAsJsonObject();
        String target = json.get("username").getAsString();
        if (target == null || target.isEmpty()) return "{\"error\":\"missing target\"}";
        boolean isNew = !BlogStore.isFollowing(username, target);
        BlogStore.follow(username, target);
        // 关注通知
        if (isNew) {
            BlogStore.addNotification("follow", 0, 0, username, "关注了你", target);
        }
        return "{\"ok\":true}";
    }

    private String handleUnfollow(HttpExchange exchange, String method) throws IOException {
        if (!"POST".equals(method)) return "{\"error\":\"method not allowed\"}";
        String token = exchange.getRequestHeaders().getFirst("X-Auth-Token");
        if (token == null || !auth.validateToken(token)) return "{\"error\":\"unauthorized\"}";
        String username = auth.getUsernameByToken(token);
        if (username == null) return "{\"error\":\"unauthorized\"}";
        JsonObject json = JsonParser.parseString(readBody(exchange)).getAsJsonObject();
        String target = json.get("username").getAsString();
        BlogStore.unfollow(username, target);
        return "{\"ok\":true}";
    }

    private String handleFollowing(HttpExchange exchange, String method) throws IOException {
        String token = exchange.getRequestHeaders().getFirst("X-Auth-Token");
        String username = null;
        if (token != null && auth.validateToken(token)) username = auth.getUsernameByToken(token);
        String query = exchange.getRequestURI().getQuery();
        String target = username;
        if (query != null && query.startsWith("username=")) {
            target = java.net.URLDecoder.decode(query.substring(9), "UTF-8");
        }
        if (target == null) return "{\"error\":\"missing username\"}";
        Set<String> following = BlogStore.getFollowing(target);
        JsonArray arr = new JsonArray();
        for (String f : following) {
            JsonObject obj = new JsonObject();
            obj.addProperty("username", f);
            AuthManager.UserInfo info = auth.getUser(f);
            if (info != null) {
                obj.addProperty("nickname", info.nickname != null ? info.nickname : f);
                obj.addProperty("signature", info.signature != null ? info.signature : "");
                obj.addProperty("avatar", info.avatar != null ? info.avatar : "");
            }
            obj.addProperty("online", onlineUsers.containsKey(f));
            obj.addProperty("isFollowing", username != null && BlogStore.isFollowing(username, f));
            arr.add(obj);
        }
        return "{\"list\":" + arr.toString() + "}";
    }

    private String handleFollowers(HttpExchange exchange, String method) throws IOException {
        String token = exchange.getRequestHeaders().getFirst("X-Auth-Token");
        String username = null;
        if (token != null && auth.validateToken(token)) username = auth.getUsernameByToken(token);
        String query = exchange.getRequestURI().getQuery();
        String target = username;
        if (query != null && query.startsWith("username=")) {
            target = java.net.URLDecoder.decode(query.substring(9), "UTF-8");
        }
        if (target == null) return "{\"error\":\"missing username\"}";
        Set<String> followers = BlogStore.getFollowers(target);
        JsonArray arr = new JsonArray();
        for (String f : followers) {
            JsonObject obj = new JsonObject();
            obj.addProperty("username", f);
            AuthManager.UserInfo info = auth.getUser(f);
            if (info != null) {
                obj.addProperty("nickname", info.nickname != null ? info.nickname : f);
                obj.addProperty("signature", info.signature != null ? info.signature : "");
                obj.addProperty("avatar", info.avatar != null ? info.avatar : "");
            }
            obj.addProperty("online", onlineUsers.containsKey(f));
            obj.addProperty("isFollowing", username != null && BlogStore.isFollowing(username, f));
            arr.add(obj);
        }
        return "{\"list\":" + arr.toString() + "}";
    }

    // ==================== 私信系统 ====================
    private String handleSendMessage(HttpExchange exchange, String method) throws IOException {
        if (!"POST".equals(method)) return "{\"error\":\"method not allowed\"}";
        String token = exchange.getRequestHeaders().getFirst("X-Auth-Token");
        if (token == null || !auth.validateToken(token)) return "{\"error\":\"unauthorized\"}";
        String username = auth.getUsernameByToken(token);
        if (username == null) return "{\"error\":\"unauthorized\"}";
        JsonObject json = JsonParser.parseString(readBody(exchange)).getAsJsonObject();
        String to = json.get("to").getAsString();
        String content = json.get("content").getAsString();
        if (to == null || content == null || to.isEmpty() || content.isEmpty()) return "{\"error\":\"missing fields\"}";
        BlogStore.Message msg = BlogStore.sendMessage(username, to, content);
        // 私信通知
        BlogStore.addNotification("message", 0, 0, username, content, to);
        return "{\"ok\":true,\"id\":" + msg.id + "}";
    }

    private String handleConversations(HttpExchange exchange, String method) throws IOException {
        String token = exchange.getRequestHeaders().getFirst("X-Auth-Token");
        if (token == null || !auth.validateToken(token)) return "{\"error\":\"unauthorized\"}";
        String username = auth.getUsernameByToken(token);
        if (username == null) return "{\"error\":\"unauthorized\"}";
        List<Map<String, Object>> convos = BlogStore.getConversations(username);
        JsonArray arr = new JsonArray();
        for (Map<String, Object> c : convos) {
            JsonObject obj = new JsonObject();
            String other = (String) c.get("withUser");
            obj.addProperty("withUser", other);
            obj.addProperty("username", other);
            obj.addProperty("lastMessage", (String) c.get("lastMessage"));
            obj.addProperty("lastTime", (String) c.get("lastTime"));
            obj.addProperty("unread", (int) c.get("unread"));
            AuthManager.UserInfo info = auth.getUser(other);
            if (info != null) {
                obj.addProperty("nickname", info.nickname != null && !info.nickname.isEmpty() ? info.nickname : other);
                obj.addProperty("avatar", info.avatar != null ? info.avatar : "");
            } else {
                obj.addProperty("nickname", other);
            }
            obj.addProperty("online", onlineUsers.containsKey(other));
            arr.add(obj);
        }
        return "{\"list\":" + arr.toString() + "}";
    }

    private String handleConversation(HttpExchange exchange, String method) throws IOException {
        String token = exchange.getRequestHeaders().getFirst("X-Auth-Token");
        if (token == null || !auth.validateToken(token)) return "{\"error\":\"unauthorized\"}";
        String username = auth.getUsernameByToken(token);
        if (username == null) return "{\"error\":\"unauthorized\"}";
        String query = exchange.getRequestURI().getQuery();
        String other = null;
        if (query != null) {
            for (String pair : query.split("&")) {
                if (pair.startsWith("with=")) {
                    other = java.net.URLDecoder.decode(pair.substring(5), "UTF-8");
                    break;
                }
            }
        }
        if (other == null) return "{\"error\":\"missing with param\"}";
        List<BlogStore.Message> msgs = BlogStore.getConversation(username, other);
        JsonArray arr = new JsonArray();
        for (BlogStore.Message m : msgs) {
            JsonObject obj = new JsonObject();
            obj.addProperty("id", m.id);
            obj.addProperty("fromUser", m.fromUser);
            obj.addProperty("from", m.fromUser);
            obj.addProperty("username", m.fromUser);
            obj.addProperty("content", m.content);
            obj.addProperty("createdAt", m.createdAt);
            obj.addProperty("timestamp", m.createdAt);
            obj.addProperty("isMine", m.fromUser.equals(username));
            // 附加发送者昵称（有昵称显示昵称，没有则显示用户名）
            AuthManager.UserInfo msgUser = auth.getUser(m.fromUser);
            if (msgUser != null) {
                obj.addProperty("nickname", msgUser.nickname != null && !msgUser.nickname.isEmpty() ? msgUser.nickname : m.fromUser);
                obj.addProperty("avatar", msgUser.avatar != null ? msgUser.avatar : "");
            } else {
                obj.addProperty("nickname", m.fromUser);
                obj.addProperty("avatar", "");
            }
            arr.add(obj);
        }
        return "{\"messages\":" + arr.toString() + "}";
    }

    private String handleConversationRead(HttpExchange exchange, String method) throws IOException {
        if (!"POST".equals(method)) return "{\"error\":\"method not allowed\"}";
        String token = exchange.getRequestHeaders().getFirst("X-Auth-Token");
        if (token == null || !auth.validateToken(token)) return "{\"error\":\"unauthorized\"}";
        String username = auth.getUsernameByToken(token);
        if (username == null) return "{\"error\":\"unauthorized\"}";
        JsonObject json = JsonParser.parseString(readBody(exchange)).getAsJsonObject();
        String other = json.get("with").getAsString();
        BlogStore.markConversationRead(username, other);
        // 打开与某人的会话时，同步清除来自该用户的私信类通知未读状态，
        // 让消息列表顶部固定「通知消息」入口的红点实时消掉
        BlogStore.markMessageNotificationsRead(username, other);
        return "{\"ok\":true}";
    }

    private String handleDiscover(HttpExchange exchange, String method) throws IOException {
        if (!"GET".equals(method)) return "{\"error\":\"method not allowed\"}";
        String token = exchange.getRequestHeaders().getFirst("X-Auth-Token");
        String me = null;
        if (token != null && auth.validateToken(token)) me = auth.getUsernameByToken(token);
        JsonArray arr = new JsonArray();
        for (var entry : auth.getAllUsers().entrySet()) {
            String name = entry.getKey();
            AuthManager.UserInfo info = entry.getValue();
            JsonObject u = new JsonObject();
            u.addProperty("username", name);
            u.addProperty("nickname", info.nickname != null && !info.nickname.isEmpty() ? info.nickname : name);
            u.addProperty("signature", info.signature != null ? info.signature : "");
            u.addProperty("avatar", info.avatar != null ? info.avatar : "");
            u.addProperty("role", info.role != null ? info.role : "user");
            u.addProperty("online", onlineUsers.containsKey(name));
            u.addProperty("isFollowing", me != null && BlogStore.isFollowing(me, name));
            u.addProperty("isMe", me != null && me.equals(name));
            arr.add(u);
        }
        return "{\"list\":" + arr.toString() + "}";
    }

    // ==================== 图床系统 ====================

    /** 图片直链前缀 */
    private static final String IMAGE_HOST_URL_PREFIX = "/image-host/file/";

    /** 从文件名提取扩展名（.png/.jpg/.gif/.webp 等），无扩展名时默认 .png */
    private static String imageExt(ImageHostStore.ImageEntry entry) {
        String fn = entry.filename.toLowerCase();
        int dot = fn.lastIndexOf('.');
        if (dot >= 0) {
            String e = fn.substring(dot);
            if (e.matches("\\.[a-z0-9]{2,5}")) return e;
        }
        return ".png";
    }

    /** 生成图片直链；TG 文件走 Worker 直链 */
    private static String imageUrl(ImageHostStore.ImageEntry entry) {
        if ("tg".equals(entry.storage) && entry.tgId != null) {
            String tgUrl = ImageHostStore.getTgFileUrl(entry.tgId);
            if (tgUrl != null) return tgUrl;
        }
        return IMAGE_HOST_URL_PREFIX + entry.id + imageExt(entry);
    }

    /**
     * 上传一个文件到 TG Worker，返回响应的 JSON 字符串。
     *
     * 优先走 /upload-raw：原始字节直传，Worker 侧完全不做 formData() 解析，
     * CPU 占用接近零（Cloudflare Free 只有 10ms/请求，multipart 解析必被杀，
     * 表现就是上传途中 5xx 或页面报错）。
     *
     * 若 Worker 还是老版本（没有 /upload-raw，未知路径兜底返回纯文本 200），
     * 自动回退到旧的 multipart /upload，保证升级 jar 后不会直接把上传打断。
     */
    private static String tgUploadToWorker(String workerUrl, String storeKey, String fileName, String mime,
                                           byte[] bytes, int timeoutSec) throws Exception {
        java.net.http.HttpClient client = java.net.http.HttpClient.newHttpClient();
        String safe = fileName == null ? "file" : fileName.replaceAll("[^a-zA-Z0-9._\\-]", "_");
        if (safe.isEmpty()) safe = "file";
        // 1) 先试 raw
        try {
            java.net.http.HttpRequest req = java.net.http.HttpRequest.newBuilder()
                    .uri(java.net.URI.create(workerUrl + "/upload-raw"))
                    .timeout(java.time.Duration.ofSeconds(timeoutSec))
                    .header("X-Store-Key", storeKey)
                    .header("X-File-Name", java.net.URLEncoder.encode(safe, StandardCharsets.UTF_8))
                    .header("Content-Type", mime)
                    .POST(java.net.http.HttpRequest.BodyPublishers.ofByteArray(bytes))
                    .build();
            java.net.http.HttpResponse<String> resp = client.send(req, java.net.http.HttpResponse.BodyHandlers.ofString());
            String body = resp.body() == null ? "" : resp.body().trim();
            // 老 Worker 对未知路径兜底返回纯文本 200，必须判成"不支持 raw"再回退
            if (resp.statusCode() == 200 && body.startsWith("{")) return body;
            if (resp.statusCode() != 404 && resp.statusCode() != 405 && resp.statusCode() != 200) {
                XingyueBot.LOGGER.info("TG raw upload HTTP {}, fallback to multipart", resp.statusCode());
            }
        } catch (Exception e) {
            XingyueBot.LOGGER.info("TG raw upload failed ({}), fallback to multipart", e.getMessage());
        }
        // 2) 回退：老的 multipart /upload
        String boundary = "----XingyueBot" + System.currentTimeMillis();
        java.io.ByteArrayOutputStream baos = new java.io.ByteArrayOutputStream();
        baos.write(("--" + boundary + "\r\n").getBytes(StandardCharsets.UTF_8));
        baos.write(("Content-Disposition: form-data; name=\"file\"; filename=\"" + safe + "\"\r\n").getBytes(StandardCharsets.UTF_8));
        baos.write(("Content-Type: " + mime + "\r\n\r\n").getBytes(StandardCharsets.UTF_8));
        baos.write(bytes);
        baos.write(("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
        java.net.http.HttpRequest req2 = java.net.http.HttpRequest.newBuilder()
                .uri(java.net.URI.create(workerUrl + "/upload"))
                .timeout(java.time.Duration.ofSeconds(timeoutSec))
                .header("X-Store-Key", storeKey)
                .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .POST(java.net.http.HttpRequest.BodyPublishers.ofByteArray(baos.toByteArray()))
                .build();
        java.net.http.HttpResponse<String> resp2 = client.send(req2, java.net.http.HttpResponse.BodyHandlers.ofString());
        return resp2.body() == null ? "" : resp2.body();
    }

    /** 上传图片（POST，需登录） */
    private String handleImageHostUpload(HttpExchange exchange, String method) throws IOException {
        if (!"POST".equals(method)) return "{\"error\":\"method not allowed\"}";
        String token = exchange.getRequestHeaders().getFirst("X-Auth-Token");
        if (token == null || !auth.validateToken(token)) return "{\"error\":\"unauthorized\"}";
        String username = auth.getUsernameByToken(token);
        if (username == null) return "{\"error\":\"unauthorized\"}";
        JsonObject json = JsonParser.parseString(readBody(exchange)).getAsJsonObject();
        if (!json.has("image") || json.get("image").isJsonNull()) return "{\"error\":\"missing image\"}";
        String image = json.get("image").getAsString();
        String fileName = json.has("fileName") ? json.get("fileName").getAsString() : "image.png";
        if (image.isEmpty()) return "{\"error\":\"missing image\"}";
        String data = image;
        if (data.contains(",")) data = data.substring(data.indexOf(",") + 1);
        byte[] imageBytes;
        try {
            imageBytes = Base64.getDecoder().decode(data);
        } catch (Exception e) {
            return "{\"error\":\"invalid base64\"}";
        }
        long imgMax = Math.max(1, ImageHostStore.getTgConfig().imageMaxMb) * 1024L * 1024L;
        if (imageBytes.length > imgMax) {
            return "{\"error\":\"图片超过" + ImageHostStore.getTgConfig().imageMaxMb + "MB限制\"}";
        }
        // ===== ImageIO 图片真实性验证（防恶意文件）=====
        String lowerName = fileName.toLowerCase();
        boolean isWebp = lowerName.endsWith(".webp");
        if (isWebp) {
            // JDK ImageIO 不支持 WebP，改用文件头验证 (RIFF....WEBP)
            if (imageBytes.length < 12 ||
                    imageBytes[0] != 'R' || imageBytes[1] != 'I' || imageBytes[2] != 'F' || imageBytes[3] != 'F' ||
                    imageBytes[8] != 'W' || imageBytes[9] != 'E' || imageBytes[10] != 'B' || imageBytes[11] != 'P') {
                return "{\"error\":\"不是有效的 WebP 图片文件\"}";
            }
        } else {
            // jpg/png/gif 用 ImageIO 解码验证：能解码才是真图片
            boolean validImage = false;
            try {
                java.awt.image.BufferedImage img = javax.imageio.ImageIO.read(new java.io.ByteArrayInputStream(imageBytes));
                validImage = (img != null);
            } catch (Exception e) {
                validImage = false;
            }
            if (!validImage) return "{\"error\":\"不是有效的图片文件，已拒绝上传\"}";
        }
        // ===== 图片压缩（JPEG 降质 + 超大图缩放）=====
        int originalSize = imageBytes.length;
        String mime = "image/png";
        if (lowerName.endsWith(".jpg") || lowerName.endsWith(".jpeg")) mime = "image/jpeg";
        else if (lowerName.endsWith(".gif")) mime = "image/gif";
        else if (lowerName.endsWith(".webp")) mime = "image/webp";
        boolean compress = !json.has("compress") || json.get("compress").getAsBoolean(); // 默认开启
        int maxDim = json.has("maxDim") ? json.get("maxDim").getAsInt() : 2048; // 默认最大 2048px
        float quality = json.has("quality") ? json.get("quality").getAsFloat() : 0.8f;
        if (compress && !isWebp) { // WebP 不支持 JDK ImageIO 压缩
            CompressResult cr = compressImage(imageBytes, fileName, quality, maxDim > 0 ? maxDim : null);
            if (cr != null && cr.compressedSize < imageBytes.length) {
                imageBytes = cr.data;
                XingyueBot.LOGGER.info("Image compressed: {} → {} bytes ({}%, {})",
                        originalSize, cr.compressedSize, cr.savingsPercent(), cr.format);
                // 如果压缩后变成了 JPEG 格式（PNG 照片转 JPEG 可能更小）
                if ("jpeg".equals(cr.format) && lowerName.endsWith(".png")) {
                    mime = "image/jpeg";
                }
            }
        }
        String scope = json.has("scope") ? json.get("scope").getAsString() : "private";
        String folder = json.has("folder") && !json.get("folder").isJsonNull() ? json.get("folder").getAsString() : null;
        boolean isAdmin = auth.isAdmin(username);

        // TG 云储存模式：通过 Worker 上传
        if (ImageHostStore.isTgImageHostEnabled()) {
            ImageHostStore.TgConfig tgCfg = ImageHostStore.getTgConfig();
            try {
                String workerUrl = tgCfg.workerUrl.endsWith("/") ? tgCfg.workerUrl.substring(0, tgCfg.workerUrl.length() - 1) : tgCfg.workerUrl;

                // 走 /upload-raw 原始字节直传（老 Worker 会自动回退 multipart）：
                // Worker 侧不做 formData() 解析，那是 CPU 密集操作，
                // 在 Cloudflare Free 的 10ms 预算下会被强杀
                String rawName = fileName == null ? "file" : fileName;

                String rawBody = tgUploadToWorker(workerUrl, tgCfg.storeKey, rawName, mime, imageBytes, 120);
                JsonObject tgResult = JsonParser.parseString(rawBody).getAsJsonObject();
                if (!tgResult.has("ok") || !tgResult.get("ok").getAsBoolean()) {
                    String err = tgResult.has("error") ? tgResult.get("error").getAsString() : "TG upload failed";
                    XingyueBot.LOGGER.warn("TG upload failed: {}", err);
                    return "{\"error\":\"TG 云储存上传失败: " + err.replace("\"", "\\\"") + "\"}";
                }

                String fileId = tgResult.get("file_id").getAsString();
                String filePath = tgResult.has("file_path") ? tgResult.get("file_path").getAsString() : null;
                int messageId = tgResult.get("message_id").getAsInt();
                long tgSize = tgResult.has("size") ? tgResult.get("size").getAsLong() : imageBytes.length;

                // 写清单
                String tgId = ImageHostStore.writeTgManifest(fileName, mime, tgSize, fileId, filePath, messageId);
                if (tgId == null) return "{\"error\":\"TG 清单写入失败\"}";

                // 写索引
                ImageHostStore.ImageEntry entry = new ImageHostStore.ImageEntry();
                entry.id = java.util.UUID.randomUUID().toString();
                entry.name = fileName;
                entry.filename = tgId + ".tg";
                entry.uploader = username;
                entry.time = java.time.LocalDateTime.now().format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"));
                entry.size = tgSize;
                entry.storage = "tg";
                entry.scope = scope == null ? "private" : scope;
                entry.folder = folder;
                entry.tgId = tgId;
                // 直接加入索引（跳过容量检查——TG 存储无本地容量限制）
                synchronized (ImageHostStore.class) {
                    ImageHostStore.getImagesList().add(0, entry);
                    ImageHostStore.persist();
                }

                JsonObject resp = new JsonObject();
                resp.addProperty("ok", true);
                resp.addProperty("id", entry.id);
                resp.addProperty("url", ImageHostStore.getTgFileUrl(tgId));
                resp.addProperty("name", entry.name);
                resp.addProperty("filename", entry.filename);
                resp.addProperty("time", entry.time);
                resp.addProperty("size", entry.size);
                resp.addProperty("storage", "tg");
                resp.addProperty("scope", entry.scope);
                return resp.toString();
            } catch (Exception e) {
                XingyueBot.LOGGER.error("TG upload error", e);
                return "{\"error\":\"TG 云储存上传异常: " + e.getMessage().replace("\"", "\\\"") + "\"}";
            }
        }

        ImageHostStore.ImageEntry entry = ImageHostStore.upload(username, fileName, imageBytes, mime, scope, isAdmin, folder);
        if (entry == null) {
            if ("public".equals(scope)) return "{\"error\":\"公开图床容量不足，请联系管理员\"}";
            return "{\"error\":\"个人图床容量不足\"}";
        }
        JsonObject resp = new JsonObject();
        resp.addProperty("ok", true);
        resp.addProperty("id", entry.id);
        resp.addProperty("url", imageUrl(entry));
        resp.addProperty("name", entry.name);
        resp.addProperty("filename", entry.filename);
        resp.addProperty("time", entry.time);
        resp.addProperty("size", entry.size);
        resp.addProperty("storage", entry.storage);
        resp.addProperty("scope", entry.scope);
        // 压缩信息
        if (originalSize > imageBytes.length) {
            resp.addProperty("originalSize", originalSize);
            resp.addProperty("compressedSize", imageBytes.length);
            resp.addProperty("savings", (int) ((1.0 - (double) imageBytes.length / originalSize) * 100));
        }
        return resp.toString();
    }

    /** 图片列表（GET，需登录，支持 scope=private|public） */
    private String handleImageHostList(HttpExchange exchange, String method) throws IOException {
        if (!"GET".equals(method)) return "{\"error\":\"method not allowed\"}";
        String token = exchange.getRequestHeaders().getFirst("X-Auth-Token");
        if (token == null || !auth.validateToken(token)) return "{\"error\":\"unauthorized\"}";
        String username = auth.getUsernameByToken(token);
        if (username == null) return "{\"error\":\"unauthorized\"}";
        String scope = "private";
        String folder = null;
        boolean allFolders = false;
        String query = exchange.getRequestURI().getQuery();
        if (query != null) {
            for (String pair : query.split("&")) {
                if (pair.startsWith("scope=")) {
                    scope = java.net.URLDecoder.decode(pair.substring(6), "UTF-8");
                } else if (pair.startsWith("folder=")) {
                    String v = java.net.URLDecoder.decode(pair.substring(7), "UTF-8");
                    if ("__all__".equals(v)) { allFolders = true; folder = null; }
                    else folder = v.isEmpty() ? null : v;
                }
            }
        }
        List<ImageHostStore.ImageEntry> list = allFolders
                ? ImageHostStore.listAll(username, scope)
                : ImageHostStore.list(username, scope, folder);
        java.util.Map<String, Integer> _favc = ImageHostStore.favCounts();
        JsonArray arr = new JsonArray();
        for (ImageHostStore.ImageEntry img : list) {
            JsonObject obj = new JsonObject();
            obj.addProperty("id", img.id);
            obj.addProperty("name", img.name);
            obj.addProperty("filename", img.filename);
            obj.addProperty("uploader", img.uploader);
            {
                AuthManager.UserInfo _u = auth.getUser(img.uploader);
                obj.addProperty("uploaderNickname", _u != null && _u.nickname != null && !_u.nickname.isEmpty() ? _u.nickname : img.uploader);
            }
            obj.addProperty("time", img.time);
            obj.addProperty("size", img.size);
            obj.addProperty("storage", img.storage);
            obj.addProperty("scope", img.scope);
            obj.addProperty("folder", img.folder == null ? "" : img.folder);
            obj.addProperty("url", imageUrl(img));
            obj.addProperty("favCount", _favc.getOrDefault(img.id, 0));
            arr.add(obj);
        }
        return "{\"images\":" + arr.toString() + ",\"count\":" + list.size() + "}";
    }

    /** 删除图片（POST，admin 或上传者） */
    private String handleImageHostDelete(HttpExchange exchange, String method) throws IOException {
        if (!"POST".equals(method)) return "{\"error\":\"method not allowed\"}";
        String token = exchange.getRequestHeaders().getFirst("X-Auth-Token");
        if (token == null || !auth.validateToken(token)) return "{\"error\":\"unauthorized\"}";
        String username = auth.getUsernameByToken(token);
        if (username == null) return "{\"error\":\"unauthorized\"}";
        JsonObject json = JsonParser.parseString(readBody(exchange)).getAsJsonObject();
        List<String> ids = new ArrayList<>();
        if (json.has("ids") && json.get("ids").isJsonArray()) {
            for (JsonElement el : json.getAsJsonArray("ids")) {
                if (el != null && !el.isJsonNull()) ids.add(el.getAsString());
            }
        } else if (json.has("id") && !json.get("id").isJsonNull()) {
            ids.add(json.get("id").getAsString());
        }
        if (ids.isEmpty()) return "{\"error\":\"missing id\"}";
        int deleted = 0;
        boolean isAdmin = auth.isAdmin(username);
        for (String id : ids) {
            if (ImageHostStore.delete(id, username, isAdmin)) deleted++;
        }
        // 本地索引已删完即返回；TG 云端消息由后台队列并行清理，不阻塞响应
        if (deleted > 0) return "{\"ok\":true,\"deleted\":" + deleted + "}";
        return "{\"error\":\"删除失败或无权限\"}";
    }

    /** 获取多格式链接（GET，需登录） */
    private String handleImageHostLink(HttpExchange exchange, String method) throws IOException {
        if (!"GET".equals(method)) return "{\"error\":\"method not allowed\"}";
        String token = exchange.getRequestHeaders().getFirst("X-Auth-Token");
        if (token == null || !auth.validateToken(token)) return "{\"error\":\"unauthorized\"}";
        String query = exchange.getRequestURI().getQuery();
        if (query == null) return "{\"error\":\"missing id\"}";
        String id = "";
        for (String pair : query.split("&")) {
            if (pair.startsWith("id=")) {
                id = java.net.URLDecoder.decode(pair.substring(3), "UTF-8");
                break;
            }
        }
        if (id.isEmpty()) return "{\"error\":\"missing id\"}";
        ImageHostStore.ImageEntry entry = ImageHostStore.getById(id);
        if (entry == null) return "{\"error\":\"图片不存在\"}";
        String urlRaw = imageUrl(entry);
        String url = urlRaw.startsWith("http") ? urlRaw : getBaseUrl(exchange) + urlRaw;
        String name = entry.name;
        JsonObject resp = new JsonObject();
        resp.addProperty("url", url);
        resp.addProperty("markdown", "![" + name.replace("]", "\\]") + "](" + url + ")");
        resp.addProperty("bbcode", "[img]" + url + "[/img]");
        resp.addProperty("html", "<img src=\"" + url + "\" alt=\"" + name.replace("\"", "&quot;") + "\">");
        resp.addProperty("filename", entry.filename);
        resp.addProperty("name", name);
        return resp.toString();
    }

    /** 统计（GET，需登录） */
    private String handleImageHostStats(HttpExchange exchange, String method) throws IOException {
        if (!"GET".equals(method)) return "{\"error\":\"method not allowed\"}";
        String token = exchange.getRequestHeaders().getFirst("X-Auth-Token");
        if (token == null || !auth.validateToken(token)) return "{\"error\":\"unauthorized\"}";
        String username = auth.getUsernameByToken(token);
        if (username == null) return "{\"error\":\"unauthorized\"}";
        ImageHostStore.WebDavConfig cfg = ImageHostStore.getWebDavConfig();
        ImageHostStore.QuotaConfig quota = ImageHostStore.getQuotaConfig();
        boolean isAdmin = auth.isAdmin(username);
        JsonObject resp = new JsonObject();
        // 私有图床（当前用户）
        List<ImageHostStore.ImageEntry> mine = ImageHostStore.listAll(username, "private");
        long myBytes = 0;
        for (ImageHostStore.ImageEntry img : mine) myBytes += img.size;
        resp.addProperty("myCount", mine.size());
        resp.addProperty("myBytes", myBytes);
        resp.addProperty("myQuota", ImageHostStore.getUserQuota(username, isAdmin));
        // 公开图床（所有人共享）
        List<ImageHostStore.ImageEntry> publics = ImageHostStore.listAll(username, "public");
        long publicBytes = 0;
        for (ImageHostStore.ImageEntry img : publics) publicBytes += img.size;
        resp.addProperty("publicCount", publics.size());
        resp.addProperty("publicBytes", publicBytes);
        resp.addProperty("publicQuota", quota.publicTotalLimit);
        resp.addProperty("webdavEnabled", cfg.enabled);
        resp.addProperty("storageMode", cfg.enabled ? "webdav" : "local");
        return resp.toString();
    }

    /**
     * 容量配置读写（GET 读，POST 写）。
     * admin/blogadmin 可改全部容量；fileadmin 只能改文件库配额；
     * 图床管理员（videoadmin）只能改「单次上传图片数量上限」imageUploadBatchLimit，其它容量字段一律忽略。
     */
    private String handleImageHostQuota(HttpExchange exchange, String method) throws IOException {
        String token = exchange.getRequestHeaders().getFirst("X-Auth-Token");
        if (token == null || !auth.validateToken(token)) return "{\"error\":\"unauthorized\"}";
        String username = auth.getUsernameByToken(token);
        if (username == null) return "{\"error\":\"forbidden\"}";
        boolean fullAdmin = auth.isAdmin(username) || auth.isBlogAdmin(username);
        boolean fileAdmin = auth.isFileAdmin(username);
        boolean uploadLimitAdmin = auth.isAdmin(username) || auth.isVideoAdmin(username);
        // 图床管理员只需读写「单次上传数量」，因此也要能进入该接口（否则前端输入框永远拿不到值）
        if (!fullAdmin && !fileAdmin && !uploadLimitAdmin) return "{\"error\":\"forbidden\"}";
        if ("GET".equals(method)) {
            ImageHostStore.QuotaConfig q = ImageHostStore.getQuotaConfig();
            JsonObject resp = new JsonObject();
            resp.addProperty("publicTotalLimit", q.publicTotalLimit);
            resp.addProperty("videoPublicTotalLimit", q.videoPublicTotalLimit);
            resp.addProperty("userQuota", q.userQuota);
            resp.addProperty("adminQuota", q.adminQuota);
            resp.addProperty("fileLibraryQuota", q.fileLibraryQuota);
            resp.addProperty("videoFolderUserQuota", q.videoFolderUserQuota);
            resp.addProperty("imageUploadBatchLimit", ImageHostStore.getImageUploadBatchLimit());
            // 当前账号能否修改「单次上传数量」（仅 admin / 图床管理员）
            resp.addProperty("canEditUploadLimit", uploadLimitAdmin);
            JsonObject ov = new JsonObject();
            for (var e : ImageHostStore.getUserQuotaOverrides().entrySet()) ov.addProperty(e.getKey(), e.getValue());
            resp.add("userQuotaOverrides", ov);
            JsonObject ovv = new JsonObject();
            for (var e2 : ImageHostStore.getVideoFolderQuotaOverrides().entrySet()) ovv.addProperty(e2.getKey(), e2.getValue());
            resp.add("videoFolderQuotaOverrides", ovv);
            long fileLibraryUsed = 0;
            try { fileLibraryUsed = FileLibraryStore.usage() + FileLibraryStore.usageTg(); } catch (Exception ignored) {}
            resp.addProperty("fileLibraryUsed", fileLibraryUsed);
            resp.addProperty("publicUsed", ImageHostStore.getPublicUsedBytes());
            long videoUsed = 0;
            for (VideoEntry v : loadVideoIndex()) videoUsed += v.size;
            resp.addProperty("videoPublicUsed", videoUsed);
            return resp.toString();
        } else if ("POST".equals(method)) {
            JsonObject json = JsonParser.parseString(readBody(exchange)).getAsJsonObject();
            // 以当前配置为基准，未提交的字段（如文件库配额）保持原值不被重置
            ImageHostStore.QuotaConfig cur = ImageHostStore.getQuotaConfig();
            ImageHostStore.QuotaConfig q = new ImageHostStore.QuotaConfig();
            q.publicTotalLimit = cur.publicTotalLimit;
            q.videoPublicTotalLimit = cur.videoPublicTotalLimit;
            q.userQuota = cur.userQuota;
            q.adminQuota = cur.adminQuota;
            q.fileLibraryQuota = cur.fileLibraryQuota;
            q.videoFolderUserQuota = cur.videoFolderUserQuota;
            q.imageUploadBatchLimit = cur.imageUploadBatchLimit;
            q.userQuotaOverrides = cur.userQuotaOverrides;
            q.videoFolderQuotaOverrides = cur.videoFolderQuotaOverrides;
            if (fullAdmin) {
                q.publicTotalLimit = parseBytes(json, "publicTotalLimit", q.publicTotalLimit);
                q.videoPublicTotalLimit = parseBytes(json, "videoPublicTotalLimit", q.videoPublicTotalLimit);
                q.userQuota = parseBytes(json, "userQuota", q.userQuota);
                q.adminQuota = parseBytes(json, "adminQuota", q.adminQuota);
            }
            // 文件库/视频文件夹配额：admin、blogadmin、fileadmin 可改（与旧行为一致），视频管理员无权改容量
            if (fullAdmin || fileAdmin) {
                q.fileLibraryQuota = parseBytes(json, "fileLibraryQuota", q.fileLibraryQuota);
                q.videoFolderUserQuota = parseBytes(json, "videoFolderUserQuota", q.videoFolderUserQuota);
            }
            // 单次上传数量：仅 admin / 图床管理员（videoadmin）可改，其他角色提交时静默忽略
            if (json.has("imageUploadBatchLimit") && !json.get("imageUploadBatchLimit").isJsonNull()
                    && uploadLimitAdmin) {
                q.imageUploadBatchLimit = clampUploadBatchLimit(
                        json.get("imageUploadBatchLimit").getAsInt(), q.imageUploadBatchLimit);
            }
            ImageHostStore.updateQuotaConfig(q);
            return "{\"ok\":true}";
        }
        return "{\"error\":\"method not allowed\"}";
    }

    /**
     * 单用户图床容量：GET 列出全部用户 + 当前生效配额；POST 设置/清除某个用户的配额。
     * 仅 admin 组可用。
     */
    private String handleImageHostUserQuota(HttpExchange exchange, String method) throws IOException {
        String token = exchange.getRequestHeaders().getFirst("X-Auth-Token");
        if (token == null || !auth.validateToken(token)) return "{\"error\":\"unauthorized\"}";
        String me = auth.getUsernameByToken(token);
        if (me == null) return "{\"error\":\"forbidden\"}";
        if (!auth.isAdmin(me)) return "{\"error\":\"forbidden\"}";

        if ("GET".equals(method)) {
            JsonArray arr = new JsonArray();
            java.util.Map<String, Long> ovs = ImageHostStore.getUserQuotaOverrides();
            for (var entry : auth.getAllUsers().entrySet()) {
                String uname = entry.getKey();
                String role = entry.getValue().role == null ? "" : entry.getValue().role;
                boolean isAdmin = auth.isAdmin(uname);
                JsonObject o = new JsonObject();
                o.addProperty("username", uname);
                String nick = entry.getValue().nickname;
                o.addProperty("nickname", nick == null ? "" : nick);
                o.addProperty("role", role);
                o.addProperty("quota", ImageHostStore.getUserQuota(uname, isAdmin));
                o.addProperty("defaultQuota", isAdmin
                        ? ImageHostStore.getQuotaConfig().adminQuota
                        : ImageHostStore.getQuotaConfig().userQuota);
                o.addProperty("custom", ovs.containsKey(uname));
                o.addProperty("used", ImageHostStore.getUserUsedBytes(uname));
                arr.add(o);
            }
            JsonObject resp = new JsonObject();
            resp.add("users", arr);
            return resp.toString();
        }
        if (!"POST".equals(method)) return "{\"error\":\"method not allowed\"}";
        JsonObject json = JsonParser.parseString(readBody(exchange)).getAsJsonObject();
        String target = json.has("username") && !json.get("username").isJsonNull() ? json.get("username").getAsString().trim() : "";
        if (target.isEmpty() || auth.getUser(target) == null) return "{\"error\":\"用户不存在\"}";
        boolean clear = json.has("clear") && json.get("clear").getAsBoolean();
        if (clear) {
            ImageHostStore.setUserQuotaOverride(target, 0);
            return "{\"ok\":true,\"quota\":" + ImageHostStore.getUserQuota(target, auth.isAdmin(target)) + ",\"custom\":false}";
        }
        long bytes = parseBytes(json, "quota", -1);
        if (bytes <= 0) return "{\"error\":\"容量必须大于 0\"}";
        // 不能小于已用空间，否则该用户无法继续上传（仍然允许设置，但给出提示）
        ImageHostStore.setUserQuotaOverride(target, bytes);
        JsonObject resp = new JsonObject();
        resp.addProperty("ok", true);
        resp.addProperty("quota", ImageHostStore.getUserQuota(target, auth.isAdmin(target)));
        resp.addProperty("custom", true);
        resp.addProperty("used", ImageHostStore.getUserUsedBytes(target));
        return resp.toString();
    }

    /**
     * 单用户「视频文件夹」配额：GET 列出全部用户 + 当前生效配额；POST 设置/清除。
     * 仅 admin 组可用。与图床配额（userQuotaOverrides）完全独立。
     */
    private String handleVideoFolderUserQuota(HttpExchange exchange, String method) throws IOException {
        String token = exchange.getRequestHeaders().getFirst("X-Auth-Token");
        if (token == null || !auth.validateToken(token)) return "{\"error\":\"unauthorized\"}";
        String me = auth.getUsernameByToken(token);
        if (me == null) return "{\"error\":\"forbidden\"}";
        if (!auth.isAdmin(me)) return "{\"error\":\"forbidden\"}";
        long defQuota = ImageHostStore.getVideoFolderQuota(null);

        if ("GET".equals(method)) {
            // 先算出每个文件夹的视频字节，再按用户汇总
            java.util.Map<String, Long> sizes = new java.util.HashMap<>();
            for (VideoEntry v : loadVideoIndex()) {
                if (v.folder == null) continue;
                Long cur = sizes.get(v.folder);
                sizes.put(v.folder, (cur == null ? 0 : cur) + v.size);
            }
            java.util.Map<String, Long> ovs = ImageHostStore.getVideoFolderQuotaOverrides();
            JsonArray arr = new JsonArray();
            for (var entry : auth.getAllUsers().entrySet()) {
                String uname = entry.getKey();
                JsonObject o = new JsonObject();
                o.addProperty("username", uname);
                String nick = entry.getValue().nickname;
                o.addProperty("nickname", nick == null ? "" : nick);
                o.addProperty("role", entry.getValue().role == null ? "" : entry.getValue().role);
                o.addProperty("quota", ImageHostStore.getVideoFolderQuota(uname));
                o.addProperty("defaultQuota", defQuota);
                o.addProperty("custom", ovs.containsKey(uname));
                o.addProperty("used", ImageHostStore.userVideoFolderUsedBytes(uname, sizes));
                o.addProperty("folderCount", ImageHostStore.countUserRootVideoFolders(uname));
                arr.add(o);
            }
            JsonObject resp = new JsonObject();
            resp.add("users", arr);
            resp.addProperty("defaultQuota", defQuota);
            return resp.toString();
        }
        if (!"POST".equals(method)) return "{\"error\":\"method not allowed\"}";
        JsonObject json = JsonParser.parseString(readBody(exchange)).getAsJsonObject();
        String target = json.has("username") && !json.get("username").isJsonNull() ? json.get("username").getAsString().trim() : "";
        if (target.isEmpty() || auth.getUser(target) == null) return "{\"error\":\"用户不存在\"}";
        boolean clear = json.has("clear") && json.get("clear").getAsBoolean();
        if (clear) {
            ImageHostStore.setVideoFolderQuotaOverride(target, 0);
            return "{\"ok\":true,\"quota\":" + ImageHostStore.getVideoFolderQuota(target) + ",\"custom\":false}";
        }
        long bytes = parseBytes(json, "quota", -1);
        if (bytes <= 0) return "{\"error\":\"容量必须大于 0\"}";
        ImageHostStore.setVideoFolderQuotaOverride(target, bytes);
        JsonObject resp = new JsonObject();
        resp.addProperty("ok", true);
        resp.addProperty("quota", ImageHostStore.getVideoFolderQuota(target));
        resp.addProperty("custom", true);
        return resp.toString();
    }

    /** 解析字节数（支持 "512MB"/"1G"/数字字节） */
    private long parseBytes(JsonObject json, String key, long def) {
        try {
            if (!json.has(key)) return def;
            JsonObject obj = json.getAsJsonObject();
            if (json.get(key).isJsonPrimitive() && json.get(key).getAsJsonPrimitive().isNumber()) {
                return json.get(key).getAsLong();
            }
            String s = json.get(key).getAsString().trim().toUpperCase();
            long mult = 1;
            if (s.endsWith("GB") || s.endsWith("G")) { mult = 1024L * 1024 * 1024; s = s.replaceAll("[^0-9.]", ""); }
            else if (s.endsWith("MB") || s.endsWith("M")) { mult = 1024L * 1024; s = s.replaceAll("[^0-9.]", ""); }
            else if (s.endsWith("KB") || s.endsWith("K")) { mult = 1024L; s = s.replaceAll("[^0-9.]", ""); }
            else { s = s.replaceAll("[^0-9.]", ""); }
            double val = Double.parseDouble(s);
            return (long) (val * mult);
        } catch (Exception e) {
            return def;
        }
    }

    // ==================== 图床文件夹 ====================

    /** 文件夹列表（GET）与创建（POST） */
    private String handleImageHostFolders(HttpExchange exchange, String method) throws IOException {
        String token = exchange.getRequestHeaders().getFirst("X-Auth-Token");
        if (token == null || !auth.validateToken(token)) return "{\"error\":\"unauthorized\"}";
        String username = auth.getUsernameByToken(token);
        if (username == null) return "{\"error\":\"unauthorized\"}";
        String scope = "private";
        String query = exchange.getRequestURI().getQuery();
        if (query != null) {
            for (String pair : query.split("&")) {
                if (pair.startsWith("scope=")) {
                    scope = java.net.URLDecoder.decode(pair.substring(6), "UTF-8");
                    break;
                }
            }
        }
        // ?parent=<id> 只列该目录下的子文件夹；?parent=__root__ 只列顶层；不传 = 全部
        String parentFilter = null;
        boolean parentGiven = false;
        if (query != null) {
            for (String pair : query.split("&")) {
                if (pair.startsWith("parent=")) {
                    String v = java.net.URLDecoder.decode(pair.substring(7), "UTF-8");
                    parentGiven = true;
                    parentFilter = ("__root__".equals(v) || v.isEmpty()) ? null : v;
                    break;
                }
            }
        }
        if ("GET".equals(method)) {
            List<ImageHostStore.FolderEntry> all = ImageHostStore.listFolders(username, scope, auth.isAdmin(username));
            List<ImageHostStore.FolderEntry> list = new ArrayList<>();
            for (ImageHostStore.FolderEntry f : all) {
                if (parentGiven) {
                    String fp = (f.parent == null || f.parent.isEmpty()) ? null : f.parent;
                    if (!java.util.Objects.equals(fp, parentFilter)) continue;
                }
                list.add(f);
            }
            JsonArray arr = new JsonArray();
            for (ImageHostStore.FolderEntry f : list) {
                JsonObject obj = new JsonObject();
                obj.addProperty("id", f.id);
                obj.addProperty("name", f.name);
                obj.addProperty("owner", f.owner);
                AuthManager.UserInfo _ownerInfo = auth.getUser(f.owner);
                obj.addProperty("ownerNickname", (_ownerInfo != null && _ownerInfo.nickname != null && !_ownerInfo.nickname.isEmpty()) ? _ownerInfo.nickname : f.owner);
                obj.addProperty("scope", f.scope);
                obj.addProperty("createdAt", f.createdAt);
                obj.addProperty("parent", f.parent == null ? "" : f.parent);
                obj.addProperty("path", ImageHostStore.folderPath(f.id));
                obj.addProperty("locked", f.passwordHash != null);
                // 文件夹内图片数（含子文件夹）
                List<String> tree = new ArrayList<>();
                ImageHostStore.collectFolderTree(f.id, tree);
                int count = 0;
                for (String fid : tree) count += ImageHostStore.list(username, scope, fid).size();
                obj.addProperty("count", count);
                int subCount = 0;
                for (ImageHostStore.FolderEntry c : all) if (f.id.equals(c.parent)) subCount++;
                obj.addProperty("subCount", subCount);
                ImageHostStore.FolderShare shf = ImageHostStore.shareOfFolder("image", f.id);
                if (shf != null) obj.addProperty("shareId", shf.id);
                arr.add(obj);
            }
            return "{\"folders\":" + arr.toString() + ",\"count\":" + list.size() + "}";
        } else if ("POST".equals(method)) {
            JsonObject json = JsonParser.parseString(readBody(exchange)).getAsJsonObject();
            String name = json.has("name") ? json.get("name").getAsString() : "";
            scope = json.has("scope") ? json.get("scope").getAsString() : "private";
            String parent = (json.has("parent") && !json.get("parent").isJsonNull()) ? json.get("parent").getAsString() : null;
            ImageHostStore.FolderEntry f = ImageHostStore.createFolder(username, name, scope, auth.isAdmin(username), parent);
            if (f == null) {
                if ("public".equals(scope)) return "{\"error\":\"公开图床每人仅可创建 1 个文件夹（admin 不限）\"}";
                return "{\"error\":\"创建失败\"}";
            }
            JsonObject resp = new JsonObject();
            resp.addProperty("ok", true);
            resp.addProperty("id", f.id);
            resp.addProperty("name", f.name);
            return resp.toString();
        }
        return "{\"error\":\"method not allowed\"}";
    }

    /** 文件夹操作（POST：rename / delete / move-image） */
    private String handleImageHostFolder(HttpExchange exchange, String method) throws IOException {
        if (!"POST".equals(method)) return "{\"error\":\"method not allowed\"}";
        String token = exchange.getRequestHeaders().getFirst("X-Auth-Token");
        if (token == null || !auth.validateToken(token)) return "{\"error\":\"unauthorized\"}";
        String username = auth.getUsernameByToken(token);
        if (username == null) return "{\"error\":\"unauthorized\"}";
        JsonObject json = JsonParser.parseString(readBody(exchange)).getAsJsonObject();
        String action = json.has("action") ? json.get("action").getAsString() : "";
        boolean isAdmin = auth.isAdmin(username);
        switch (action) {
            case "rename": {
                String id = json.get("id").getAsString();
                String newName = json.get("name").getAsString();
                if (ImageHostStore.renameFolder(id, username, newName, isAdmin)) return "{\"ok\":true}";
                return "{\"error\":\"重命名失败或无权限\"}";
            }
            case "delete": {
                String id = json.get("id").getAsString();
                if (ImageHostStore.deleteFolder(id, username, isAdmin)) return "{\"ok\":true}";
                return "{\"error\":\"删除失败或无权限\"}";
            }
            case "moveFolder": {
                String id = json.get("id").getAsString();
                String parentId = (json.has("parentId") && !json.get("parentId").isJsonNull())
                        ? json.get("parentId").getAsString() : null;
                if (ImageHostStore.moveFolderTo(id, parentId, username, isAdmin)) return "{\"ok\":true}";
                return "{\"error\":\"移动失败（不能移动到自身或其子文件夹）\"}";
            }
            case "move": {
                // folderId 允许为 null（= 根目录 / 未分类图片），JsonNull 不能直接 getAsString
                String folderId = (json.has("folderId") && !json.get("folderId").isJsonNull())
                        ? json.get("folderId").getAsString() : null;
                List<String> ids = new ArrayList<>();
                if (json.has("imageIds") && json.get("imageIds").isJsonArray()) {
                    for (JsonElement el : json.getAsJsonArray("imageIds")) {
                        if (el != null && !el.isJsonNull()) ids.add(el.getAsString());
                    }
                } else if (json.has("imageId") && !json.get("imageId").isJsonNull()) {
                    ids.add(json.get("imageId").getAsString());
                }
                if (ids.isEmpty()) return "{\"error\":\"missing imageId\"}";
                String targetScope = (json.has("targetScope") && !json.get("targetScope").isJsonNull())
                        ? json.get("targetScope").getAsString() : null;
                int moved = ImageHostStore.moveImagesToFolder(ids, folderId, targetScope, username, isAdmin);
                if (moved > 0) return "{\"ok\":true,\"moved\":" + moved + "}";
                return "{\"error\":\"移动失败或无权限\"}";
            }
            default:
                return "{\"error\":\"unknown action\"}";
        }
    }

    /** WebDAV 配置读写（GET 读，POST 写，仅 admin） */
    private String handleImageHostWebDavConfig(HttpExchange exchange, String method) throws IOException {
        String token = exchange.getRequestHeaders().getFirst("X-Auth-Token");
        if (token == null || !auth.validateToken(token)) return "{\"error\":\"unauthorized\"}";
        String username = auth.getUsernameByToken(token);
        if (username == null || !auth.isBlogAdmin(username)) return "{\"error\":\"forbidden\"}";
        if ("GET".equals(method)) {
            ImageHostStore.WebDavConfig cfg = ImageHostStore.getWebDavConfig();
            JsonObject resp = new JsonObject();
            resp.addProperty("enabled", cfg.enabled);
            resp.addProperty("url", cfg.url);
            resp.addProperty("username", cfg.username);
            resp.addProperty("password", cfg.password != null && !cfg.password.isEmpty() ? "******" : "");
            resp.addProperty("imgDir", cfg.imgDir);
            return resp.toString();
        } else if ("POST".equals(method)) {
            JsonObject json = JsonParser.parseString(readBody(exchange)).getAsJsonObject();
            ImageHostStore.WebDavConfig cfg = new ImageHostStore.WebDavConfig();
            cfg.enabled = json.has("enabled") && json.get("enabled").getAsBoolean();
            cfg.url = json.has("url") ? json.get("url").getAsString() : "";
            cfg.username = json.has("username") ? json.get("username").getAsString() : "";
            String password = json.has("password") ? json.get("password").getAsString() : "";
            // 密码为 ****** 时保留原密码
            if ("******".equals(password)) {
                cfg.password = ImageHostStore.getWebDavConfig().password;
            } else {
                cfg.password = password;
            }
            cfg.imgDir = json.has("imgDir") ? json.get("imgDir").getAsString() : "imagehost";
            ImageHostStore.updateWebDavConfig(cfg);
            return "{\"ok\":true}";
        }
        return "{\"error\":\"method not allowed\"}";
    }

    /** 测试 WebDAV 连接（POST，admin/blogadmin） */
    private String handleImageHostTestWebDav(HttpExchange exchange, String method) throws IOException {
        if (!"POST".equals(method)) return "{\"error\":\"method not allowed\"}";
        String token = exchange.getRequestHeaders().getFirst("X-Auth-Token");
        if (token == null || !auth.validateToken(token)) return "{\"error\":\"unauthorized\"}";
        String username = auth.getUsernameByToken(token);
        if (username == null || !auth.isBlogAdmin(username)) return "{\"error\":\"forbidden\"}";
        JsonObject json = JsonParser.parseString(readBody(exchange)).getAsJsonObject();
        String url = json.has("url") ? json.get("url").getAsString() : "";
        String user = json.has("username") ? json.get("username").getAsString() : "";
        String pass = json.has("password") ? json.get("password").getAsString() : "";
        String dir = json.has("imgDir") ? json.get("imgDir").getAsString() : "imagehost";
        boolean ok = ImageHostStore.testWebDavConnection(url, user, pass, dir);
        return ok ? "{\"ok\":true,\"message\":\"连接成功\"}" : "{\"ok\":false,\"error\":\"连接失败，请检查地址、账号密码\"}";
    }

    /** TG 云储存配置（GET/POST，仅 admin） */
    private String handleImageHostTgConfig(HttpExchange exchange, String method) throws IOException {
        String token = exchange.getRequestHeaders().getFirst("X-Auth-Token");
        if (token == null || !auth.validateToken(token)) return "{\"error\":\"unauthorized\"}";
        String username = auth.getUsernameByToken(token);
        if (username == null || !auth.isAdmin(username)) return "{\"error\":\"forbidden\"}";
        if ("GET".equals(method)) {
            ImageHostStore.TgConfig cfg = ImageHostStore.getTgConfig();
            JsonObject resp = new JsonObject();
            resp.addProperty("enabled", cfg.enabled);
            resp.addProperty("workerUrl", cfg.workerUrl);
            resp.addProperty("storeKey", cfg.storeKey != null && !cfg.storeKey.isEmpty() ? "******" : "");
            resp.addProperty("imageHostEnabled", cfg.imageHostEnabled);
            resp.addProperty("skinEnabled", cfg.skinEnabled);
            resp.addProperty("fileLibraryEnabled", cfg.fileLibraryEnabled);
            resp.addProperty("videoChunkMb", cfg.videoChunkMb);
            resp.addProperty("imageChunkMb", cfg.imageChunkMb);
            resp.addProperty("imageMaxMb", cfg.imageMaxMb);
            resp.addProperty("maxSize", cfg.maxSize);
            return resp.toString();
        } else if ("POST".equals(method)) {
            JsonObject json = JsonParser.parseString(readBody(exchange)).getAsJsonObject();
            ImageHostStore.TgConfig prev = ImageHostStore.getTgConfig();
            ImageHostStore.TgConfig cfg = new ImageHostStore.TgConfig();
            // 未传的字段保持原值（设置页是逐项自动保存，每次只带改动项）
            cfg.enabled = json.has("enabled") ? json.get("enabled").getAsBoolean() : prev.enabled;
            cfg.workerUrl = json.has("workerUrl") ? json.get("workerUrl").getAsString() : prev.workerUrl;
            String sk = json.has("storeKey") ? json.get("storeKey").getAsString() : "******";
            if ("******".equals(sk)) {
                cfg.storeKey = ImageHostStore.getTgConfig().storeKey;
            } else {
                cfg.storeKey = sk;
            }
            cfg.maxSize = clampMaxSizeMb(json.has("maxSizeMb") && !json.get("maxSizeMb").isJsonNull()
                    ? json.get("maxSizeMb").getAsLong() : 0, prev.maxSize);
            cfg.imageHostEnabled = json.has("imageHostEnabled") ? json.get("imageHostEnabled").getAsBoolean() : prev.imageHostEnabled;
            cfg.skinEnabled = json.has("skinEnabled") ? json.get("skinEnabled").getAsBoolean() : prev.skinEnabled;
            cfg.fileLibraryEnabled = json.has("fileLibraryEnabled") ? json.get("fileLibraryEnabled").getAsBoolean() : prev.fileLibraryEnabled;
            // 分片大小与图片上限（网页端可调，不用重新 deploy Worker）
            ImageHostStore.TgConfig old = ImageHostStore.getTgConfig();
            cfg.videoChunkMb = clampChunkMb(json.has("videoChunkMb") && !json.get("videoChunkMb").isJsonNull()
                    ? json.get("videoChunkMb").getAsInt() : old.videoChunkMb, old.videoChunkMb);
            cfg.imageChunkMb = clampChunkMb(json.has("imageChunkMb") && !json.get("imageChunkMb").isJsonNull()
                    ? json.get("imageChunkMb").getAsInt() : old.imageChunkMb, old.imageChunkMb);
            cfg.imageMaxMb = clampImageMb(json.has("imageMaxMb") && !json.get("imageMaxMb").isJsonNull()
                    ? json.get("imageMaxMb").getAsInt() : old.imageMaxMb, old.imageMaxMb);
            ImageHostStore.updateTgConfig(cfg);
            return "{\"ok\":true}";
        }
        return "{\"error\":\"method not allowed\"}";
    }

    /** 图床单次批量上传数量：1~100，非法值沿用旧值 */
    private static int clampUploadBatchLimit(int v, int fallback) {
        if (v <= 0) return fallback > 0 ? Math.min(100, fallback) : 8;
        return Math.max(1, Math.min(100, v));
    }

    /** 分片大小限定在 1~20MB（TG 单文件上传上限 50MB，留余量） */
    private static int clampChunkMb(int v, int fallback) {
        if (v <= 0) return fallback > 0 ? fallback : 20;
        return Math.max(1, Math.min(20, v));
    }

    /** 单文件大小上限：1MB~100GB，入参为 MB，0/非法时沿用旧值 */
    private static long clampMaxSizeMb(long mb, long fallbackBytes) {
        if (mb <= 0) return fallbackBytes > 0 ? fallbackBytes : 5L * 1024 * 1024 * 1024;
        long v = Math.max(1L, Math.min(102400L, mb));
        return v * 1024L * 1024L;
    }

    /** 上限的 MB 数（用于错误文案） */
    private static long maxSizeMb() {
        return ImageHostStore.getTgConfig().maxSize / (1024L * 1024L);
    }

    /**
     * 视频文件夹配额校验：普通用户往「自己的文件夹」里上传时，
     * 该用户名下所有文件夹（含子文件夹）的总占用不能超过其配额。
     * 视频管理员 / admin 不受限。
     * @return 错误 JSON，或 null 表示放行
     */
    private String checkVideoFolderQuota(String username, String folderId, long addSize) {
        if (folderId == null || folderId.isEmpty()) return null;
        if (auth.isAdmin(username) || auth.isVideoAdmin(username)) return null;
        ImageHostStore.VideoFolder vf = ImageHostStore.getVideoFolder(folderId);
        if (vf == null) return null;
        // 只限制往「自己创建的文件夹」里上传
        if (!username.equals(vf.owner)) return null;
        java.util.Map<String, Long> sizes = new java.util.HashMap<>();
        for (VideoEntry v : loadVideoIndex()) {
            if (v.folder == null) continue;
            Long cur = sizes.get(v.folder);
            sizes.put(v.folder, (cur == null ? 0 : cur) + v.size);
        }
        long used = ImageHostStore.userVideoFolderUsedBytes(username, sizes);
        long quota = ImageHostStore.getVideoFolderQuota(username);
        if (used + addSize > quota) {
            return "{\"error\":\"文件夹配额不足（已用 " + fmtMb(used) + " / " + fmtMb(quota) + "）\",\"code\":\"quota_exceeded\"}";
        }
        return null;
    }

    /** 字节 → MB/GB 文案 */
    private static String fmtMb(long bytes) {
        if (bytes >= 1024L * 1024 * 1024) {
            double g = bytes / 1024.0 / 1024 / 1024;
            return (g == Math.floor(g) ? String.valueOf((long) g) : String.format("%.1f", g)) + "GB";
        }
        long mb = bytes / (1024L * 1024);
        return mb + "MB";
    }

    /** 单张图片上限限定在 1~50MB */
    private static int clampImageMb(int v, int fallback) {
        if (v <= 0) return fallback > 0 ? fallback : 20;
        return Math.max(1, Math.min(50, v));
    }

    /** 测试 TG 云储存连接（POST，仅 admin） */
    private String handleImageHostTestTg(HttpExchange exchange, String method) throws IOException {
        if (!"POST".equals(method)) return "{\"error\":\"method not allowed\"}";
        String token = exchange.getRequestHeaders().getFirst("X-Auth-Token");
        if (token == null || !auth.validateToken(token)) return "{\"error\":\"unauthorized\"}";
        String username = auth.getUsernameByToken(token);
        if (username == null || !auth.isAdmin(username)) return "{\"error\":\"forbidden\"}";
        JsonObject json = JsonParser.parseString(readBody(exchange)).getAsJsonObject();
        String workerUrl = json.has("workerUrl") ? json.get("workerUrl").getAsString() : "";
        String storeKey = json.has("storeKey") ? json.get("storeKey").getAsString() : "";
        if (workerUrl.isEmpty() || storeKey.isEmpty()) {
            return "{\"ok\":false,\"error\":\"请填写 Worker 地址和存储密钥\"}";
        }
        try {
            java.net.http.HttpRequest req = java.net.http.HttpRequest.newBuilder()
                    .uri(java.net.URI.create(workerUrl.endsWith("/") ? workerUrl : workerUrl + "/"))
                    .timeout(java.time.Duration.ofSeconds(10))
                    .GET().build();
            java.net.http.HttpResponse<String> resp = java.net.http.HttpClient.newHttpClient()
                    .send(req, java.net.http.HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() == 200) {
                return "{\"ok\":true,\"message\":\"Worker 连接成功\"}";
            }
            return "{\"ok\":false,\"error\":\"Worker 返回状态码 \" + resp.statusCode()}";
        } catch (Exception e) {
            return "{\"ok\":false,\"error\":\"连接失败: \" + e.getMessage()}";
        }
    }

    // ==================== 公开视频 ====================
    private static final Path VIDEO_HOST_DIR = Path.of("tgstore/video");
    private static final Path VIDEO_HOST_INDEX = VIDEO_HOST_DIR.resolve("videos.json");
    private static final Gson VIDEO_GSON = new com.google.gson.GsonBuilder().setPrettyPrinting().create();

    public static class VideoEntry {
        public String id;
        public String name;
        public String filename;
        public String uploader;
        public String time;
        public long size;
        public String mime;
        public String storage;  // "local" or "tg"
        public String tgId;
        public String url;
        public String folder;   // 所属视频文件夹 id（null=根目录）
    }

    private static List<VideoEntry> loadVideoIndex() {
        try {
            if (Files.isRegularFile(VIDEO_HOST_INDEX)) {
                String text = Files.readString(VIDEO_HOST_INDEX);
                JsonObject root = JsonParser.parseString(text).getAsJsonObject();
                if (root.has("videos")) {
                    List<VideoEntry> list = new ArrayList<>();
                    for (var e : root.getAsJsonArray("videos")) {
                        VideoEntry v = VIDEO_GSON.fromJson(e.getAsJsonObject(), VideoEntry.class);
                        if (v != null) list.add(v);
                    }
                    return list;
                }
            }
        } catch (Exception e) {
            XingyueBot.LOGGER.warn("Failed to load video index: {}", e.getMessage());
        }
        return new ArrayList<>();
    }

    private static synchronized void saveVideoIndex(List<VideoEntry> videos) {
        try {
            Files.createDirectories(VIDEO_HOST_DIR);
            JsonObject root = new JsonObject();
            JsonArray arr = new JsonArray();
            for (VideoEntry v : videos) arr.add(VIDEO_GSON.toJsonTree(v));
            root.add("videos", arr);
            Path tmp = VIDEO_HOST_INDEX.resolveSibling("videos.json.tmp");
            Files.writeString(tmp, VIDEO_GSON.toJson(root), StandardCharsets.UTF_8);
            try {
                Files.move(tmp, VIDEO_HOST_INDEX, java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                        java.nio.file.StandardCopyOption.ATOMIC_MOVE);
            } catch (java.nio.file.AtomicMoveNotSupportedException ne) {
                Files.move(tmp, VIDEO_HOST_INDEX, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (Exception e) {
            XingyueBot.LOGGER.error("Failed to save video index: {}", e.getMessage());
        }
    }

    private String handleVideoHostUpload(HttpExchange exchange, String method) throws IOException {
        if (!"POST".equals(method)) return "{\"error\":\"method not allowed\"}";
        String token = exchange.getRequestHeaders().getFirst("X-Auth-Token");
        if (token == null || !auth.validateToken(token)) return "{\"error\":\"unauthorized\"}";
        String username = auth.getUsernameByToken(token);
        if (username == null) return "{\"error\":\"unauthorized\"}";
        JsonObject json = JsonParser.parseString(readBody(exchange)).getAsJsonObject();
        String videoBase64 = json.has("video") ? json.get("video").getAsString() : "";
        String fileName = json.has("fileName") ? json.get("fileName").getAsString() : "video.mp4";
        String name = json.has("name") ? json.get("name").getAsString() : fileName;
        long reqSize = json.has("size") ? json.get("size").getAsLong() : 0;
        String mime = json.has("mime") ? json.get("mime").getAsString() : "video/mp4";
        String videoFolder = (json.has("folder") && !json.get("folder").isJsonNull()) ? json.get("folder").getAsString() : null;
        if (videoFolder != null && videoFolder.isEmpty()) videoFolder = null;
        if (videoBase64.isEmpty()) return "{\"error\":\"missing video\"}";
        String data = videoBase64;
        if (data.contains(",")) data = data.substring(data.indexOf(",") + 1);
        byte[] videoBytes;
        try { videoBytes = Base64.getDecoder().decode(data); }
        catch (Exception e) { return "{\"error\":\"invalid base64\"}"; }
        if (videoBytes.length > ImageHostStore.getTgConfig().maxSize) return "{\"error\":\"视频超过" + maxSizeMb() + "MB限制\"}";
        // 公开视频总容量校验（所有用户共享）
        long videoUsed = 0;
        for (VideoEntry v : loadVideoIndex()) videoUsed += v.size;
        ImageHostStore.QuotaConfig qc = ImageHostStore.getQuotaConfig();
        if (videoUsed + videoBytes.length > qc.videoPublicTotalLimit) {
            return "{\"error\":\"公开视频总容量已满（" + (videoUsed / 1024 / 1024) + "MB/" + (qc.videoPublicTotalLimit / 1024 / 1024) + "MB），请联系管理员调整\"}";
        }
        // 用户自己文件夹的配额（默认 2GB）
        String _qerr2 = checkVideoFolderQuota(username, videoFolder, videoBytes.length);
        if (_qerr2 != null) return _qerr2;

        String id = java.util.UUID.randomUUID().toString();
        String url;

        if (ImageHostStore.isTgImageHostEnabled()) {
            // TG 模式：通过 Worker 上传
            ImageHostStore.TgConfig tgCfg = ImageHostStore.getTgConfig();
            try {
                String workerUrl = tgCfg.workerUrl.endsWith("/") ? tgCfg.workerUrl.substring(0, tgCfg.workerUrl.length() - 1) : tgCfg.workerUrl;
                // 走 /upload-raw 原始字节直传：Worker 侧不做 formData() 解析，
                // 那是 CPU 密集操作，在 Cloudflare Free 的 10ms 预算下会被强杀
                String rawBody = tgUploadToWorker(workerUrl, tgCfg.storeKey, fileName, mime, videoBytes, 300);
                JsonObject tgResult = JsonParser.parseString(rawBody).getAsJsonObject();
                if (!tgResult.has("ok") || !tgResult.get("ok").getAsBoolean()) {
                    String err = tgResult.has("error") ? tgResult.get("error").getAsString() : "TG upload failed";
                    return "{\"error\":\"TG 云储存上传失败: " + err.replace("\"", "\\\"") + "\"}";
                }
                String fileId = tgResult.get("file_id").getAsString();
                String filePath = tgResult.has("file_path") ? tgResult.get("file_path").getAsString() : null;
                int messageId = tgResult.get("message_id").getAsInt();
                // TG 对视频会自动生成缩略图，存进清单后列表就能直接用 ?thumb=1，不用拉视频头
                String thumbFid = tgResult.has("thumb_fid") && !tgResult.get("thumb_fid").isJsonNull()
                        ? tgResult.get("thumb_fid").getAsString() : null;
                String thumbFp = tgResult.has("thumb_fp") && !tgResult.get("thumb_fp").isJsonNull()
                        ? tgResult.get("thumb_fp").getAsString() : null;
                String tgId = ImageHostStore.writeTgManifest(fileName, mime, videoBytes.length, fileId, filePath, messageId, thumbFid, thumbFp);
                if (tgId == null) return "{\"error\":\"清单写入失败\"}";
                url = ImageHostStore.getTgFileUrl(tgId);
                // 写索引
                VideoEntry entry = new VideoEntry();
                entry.id = id; entry.name = name; entry.filename = fileName;
                entry.uploader = username;
                entry.time = java.time.LocalDateTime.now().format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"));
                entry.size = videoBytes.length; entry.mime = mime;
                entry.storage = "tg"; entry.tgId = tgId; entry.url = url;
                entry.folder = videoFolder;
                List<VideoEntry> videos = loadVideoIndex();
                videos.add(0, entry);
                saveVideoIndex(videos);
                JsonObject resp = new JsonObject();
                resp.addProperty("ok", true); resp.addProperty("id", id); resp.addProperty("url", url);
                resp.addProperty("name", name); resp.addProperty("size", videoBytes.length);
                resp.addProperty("storage", "tg");
                return resp.toString();
            } catch (Exception e) {
                XingyueBot.LOGGER.error("TG video upload error", e);
                return "{\"error\":\"TG 上传异常: " + e.getMessage().replace("\"", "\\\"") + "\"}";
            }
        } else {
            // 本地模式
            String ext = ".mp4";
            if (mime.contains("webm")) ext = ".webm";
            else if (mime.contains("ogg")) ext = ".ogg";
            String localName = System.currentTimeMillis() + "_" + id.substring(0, 8) + ext;
            Files.createDirectories(VIDEO_DIR);
            Files.write(VIDEO_DIR.resolve(localName), videoBytes);
            url = getBaseUrl(exchange) + "/mcskin/video/files/" + localName;
            VideoEntry entry = new VideoEntry();
            entry.id = id; entry.name = name; entry.filename = localName;
            entry.uploader = username;
            entry.time = java.time.LocalDateTime.now().format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"));
            entry.size = videoBytes.length; entry.mime = mime;
            entry.storage = "local"; entry.url = url;
            entry.folder = videoFolder;
            List<VideoEntry> videos = loadVideoIndex();
            videos.add(0, entry);
            saveVideoIndex(videos);
            JsonObject resp = new JsonObject();
            resp.addProperty("ok", true); resp.addProperty("id", id); resp.addProperty("url", url);
            resp.addProperty("name", name); resp.addProperty("size", videoBytes.length);
            resp.addProperty("storage", "local");
            return resp.toString();
        }
    }

    /** 浏览器直传 Worker 后的图片登记接口：只收元信息，写清单+索引 */
    private String handleImageHostRegister(HttpExchange exchange, String method) throws IOException {
        if (!"POST".equals(method)) return "{\"error\":\"method not allowed\"}";
        String token = exchange.getRequestHeaders().getFirst("X-Auth-Token");
        if (token == null || !auth.validateToken(token)) return "{\"error\":\"unauthorized\"}";
        String username = auth.getUsernameByToken(token);
        if (username == null) return "{\"error\":\"unauthorized\"}";
        if (!ImageHostStore.isTgImageHostEnabled()) return "{\"error\":\"TG 云储存未开启\"}";
        JsonObject json = JsonParser.parseString(readBody(exchange)).getAsJsonObject();
        String fileName = json.has("fileName") ? json.get("fileName").getAsString() : "image.png";
        String scope = json.has("scope") ? json.get("scope").getAsString() : "private";
        String folder = json.has("folder") && !json.get("folder").isJsonNull() ? json.get("folder").getAsString() : null;
        long size = json.has("size") ? json.get("size").getAsLong() : 0;
        String mime = json.has("mime") ? json.get("mime").getAsString() : "image/png";
        String fileId = json.has("fileId") ? json.get("fileId").getAsString() : "";
        String filePath = json.has("filePath") && !json.get("filePath").isJsonNull() ? json.get("filePath").getAsString() : null;
        int messageId = json.has("messageId") ? json.get("messageId").getAsInt() : -1;
        if (fileId.isEmpty() || messageId < 0) return "{\"error\":\"缺少 TG 上传凭证\"}";
        int imgMaxMb = Math.max(1, ImageHostStore.getTgConfig().imageMaxMb);
        if (size <= 0 || size > imgMaxMb * 1024L * 1024L) return "{\"error\":\"图片超过" + imgMaxMb + "MB限制\"}";
        // 写清单
        String tgId = ImageHostStore.writeTgManifest(fileName, mime, size, fileId, filePath, messageId);
        if (tgId == null) return "{\"error\":\"TG 清单写入失败\"}";
        // 写索引
        ImageHostStore.ImageEntry entry = new ImageHostStore.ImageEntry();
        entry.id = java.util.UUID.randomUUID().toString();
        entry.name = fileName;
        entry.filename = tgId + ".tg";
        entry.uploader = username;
        entry.time = java.time.LocalDateTime.now().format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"));
        entry.size = size;
        entry.storage = "tg";
        entry.scope = scope == null ? "private" : scope;
        entry.folder = folder;
        entry.tgId = tgId;
        synchronized (ImageHostStore.class) {
            ImageHostStore.getImagesList().add(0, entry);
            ImageHostStore.persist();
        }
        JsonObject resp = new JsonObject();
        resp.addProperty("ok", true);
        resp.addProperty("id", entry.id);
        resp.addProperty("url", ImageHostStore.getTgFileUrl(tgId));
        resp.addProperty("name", entry.name);
        resp.addProperty("filename", entry.filename);
        resp.addProperty("time", entry.time);
        resp.addProperty("size", entry.size);
        resp.addProperty("storage", "tg");
        resp.addProperty("scope", entry.scope);
        return resp.toString();
    }

    private String handleVideoHostTgInfo(HttpExchange exchange, String method) throws IOException {
        if (!"GET".equals(method)) return "{\"error\":\"method not allowed\"}";
        String token = exchange.getRequestHeaders().getFirst("X-Auth-Token");
        if (token == null || !auth.validateToken(token)) return "{\"error\":\"unauthorized\"}";
        ImageHostStore.TgConfig tg = ImageHostStore.getTgConfig();
        JsonObject resp = new JsonObject();
        resp.addProperty("enabled", ImageHostStore.isTgImageHostEnabled());
        resp.addProperty("workerUrl", tg.workerUrl);
        resp.addProperty("storeKey", tg.storeKey);
        resp.addProperty("videoChunkMb", tg.videoChunkMb);
        resp.addProperty("imageChunkMb", tg.imageChunkMb);
        resp.addProperty("imageMaxMb", tg.imageMaxMb);
        resp.addProperty("maxSize", tg.maxSize);
        // 单次批量上传数量上限（图床设置页可改）
        resp.addProperty("imageUploadBatchLimit", ImageHostStore.getImageUploadBatchLimit());
        return resp.toString();
    }

    /** 浏览器直传 Worker 后的登记接口：只收元信息，写清单+索引 */
    private String handleVideoHostRegister(HttpExchange exchange, String method) throws IOException {
        if (!"POST".equals(method)) return "{\"error\":\"method not allowed\"}";
        String token = exchange.getRequestHeaders().getFirst("X-Auth-Token");
        if (token == null || !auth.validateToken(token)) return "{\"error\":\"unauthorized\"}";
        String username = auth.getUsernameByToken(token);
        if (username == null) return "{\"error\":\"unauthorized\"}";
        if (!ImageHostStore.isTgImageHostEnabled()) return "{\"error\":\"TG 云储存未开启\"}";
        JsonObject json = JsonParser.parseString(readBody(exchange)).getAsJsonObject();
        String fileName = json.has("fileName") ? json.get("fileName").getAsString() : "video.mp4";
        String name = json.has("name") ? json.get("name").getAsString() : fileName;
        long size = json.has("size") ? json.get("size").getAsLong() : 0;
        String mime = json.has("mime") ? json.get("mime").getAsString() : "video/mp4";
        String fileId = json.has("fileId") ? json.get("fileId").getAsString() : "";
        String filePath = json.has("filePath") && !json.get("filePath").isJsonNull() ? json.get("filePath").getAsString() : null;
        int messageId = json.has("messageId") ? json.get("messageId").getAsInt() : -1;
        boolean chunked = json.has("chunks") && json.get("chunks").isJsonArray() && json.getAsJsonArray("chunks").size() > 0;
        String videoFolder = (json.has("folder") && !json.get("folder").isJsonNull()) ? json.get("folder").getAsString() : null;
        if (videoFolder != null && videoFolder.isEmpty()) videoFolder = null;
        if (!chunked && (fileId.isEmpty() || messageId < 0)) return "{\"error\":\"缺少 TG 上传凭证\"}";
        if (size <= 0 || size > ImageHostStore.getTgConfig().maxSize) return "{\"error\":\"视频超过" + maxSizeMb() + "MB限制\"}";
        // 总容量校验
        long videoUsed = 0;
        for (VideoEntry v : loadVideoIndex()) videoUsed += v.size;
        ImageHostStore.QuotaConfig qc = ImageHostStore.getQuotaConfig();
        if (videoUsed + size > qc.videoPublicTotalLimit) {
            return "{\"error\":\"公开视频总容量已满（" + (videoUsed / 1024 / 1024) + "MB/" + (qc.videoPublicTotalLimit / 1024 / 1024) + "MB），请联系管理员调整\"}";
        }
        // 用户自己文件夹的配额（默认 2GB）
        String _qerr = checkVideoFolderQuota(username, videoFolder, size);
        if (_qerr != null) return _qerr;
        String tgId;
        if (chunked) {
            // 分片模式：浏览器逐片直传后登记
            JsonArray inChunks = json.getAsJsonArray("chunks");
            JsonArray outChunks = new JsonArray();
            JsonArray msgIds = new JsonArray();
            int idx = 0;
            for (var el : inChunks) {
                JsonObject c = el.getAsJsonObject();
                String fid = c.has("fileId") ? c.get("fileId").getAsString() : "";
                if (fid.isEmpty()) return "{\"error\":\"分片信息不完整\"}";
                String fpath = c.has("filePath") && !c.get("filePath").isJsonNull() ? c.get("filePath").getAsString() : null;
                long csz = c.has("size") ? c.get("size").getAsLong() : 0;
                int mid = c.has("messageId") ? c.get("messageId").getAsInt() : -1;
                JsonObject oc = new JsonObject();
                oc.addProperty("index", idx++);
                oc.addProperty("fid", fid);
                if (fpath != null) oc.addProperty("filePath", fpath);
                oc.addProperty("size", csz);
                outChunks.add(oc);
                msgIds.add(mid);
            }
            // 分片视频的缩略图取自首片（分片名 xxx.c0，按原 mime 走 sendVideo，
            // TG 同样会生成首帧缩略图），存进清单后列表就能用 ?thumb=1 出图，
            // 不必每个卡片再去拉一次视频头
            tgId = ImageHostStore.writeTgManifestChunks(fileName, mime, size, outChunks, msgIds,
                    json.has("thumb_fid") && !json.get("thumb_fid").isJsonNull() ? json.get("thumb_fid").getAsString() : null,
                    json.has("thumb_fp") && !json.get("thumb_fp").isJsonNull() ? json.get("thumb_fp").getAsString() : null);
        } else {
            // 缩略图（TG 自动生成的视频首帧），存进清单供列表直接用 ?thumb=1
            String thumbFid = json.has("thumb_fid") && !json.get("thumb_fid").isJsonNull() ? json.get("thumb_fid").getAsString() : null;
            String thumbFp = json.has("thumb_fp") && !json.get("thumb_fp").isJsonNull() ? json.get("thumb_fp").getAsString() : null;
            tgId = ImageHostStore.writeTgManifest(fileName, mime, size, fileId, filePath, messageId, thumbFid, thumbFp);
        }
        if (tgId == null) return "{\"error\":\"清单写入失败\"}";
        String url = ImageHostStore.getTgFileUrl(tgId);
        VideoEntry entry = new VideoEntry();
        entry.id = java.util.UUID.randomUUID().toString();
        entry.name = name; entry.filename = fileName;
        entry.uploader = username;
        entry.time = java.time.LocalDateTime.now().format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"));
        entry.size = size; entry.mime = mime;
        entry.folder = videoFolder;
        entry.storage = "tg"; entry.tgId = tgId; entry.url = url;
        List<VideoEntry> videos = loadVideoIndex();
        videos.add(0, entry);
        saveVideoIndex(videos);
        JsonObject resp = new JsonObject();
        resp.addProperty("ok", true); resp.addProperty("id", entry.id); resp.addProperty("url", url);
        resp.addProperty("name", name); resp.addProperty("size", size);
        resp.addProperty("storage", "tg");
        return resp.toString();
    }

    private String handleVideoHostList(HttpExchange exchange, String method) throws IOException {
        if (!"GET".equals(method)) return "{\"error\":\"method not allowed\"}";
        String token = exchange.getRequestHeaders().getFirst("X-Auth-Token");
        if (token == null || !auth.validateToken(token)) return "{\"error\":\"unauthorized\"}";
        String query = exchange.getRequestURI().getQuery();
        String searchKey = null;
        String folder = null;
        boolean allFolders = false;
        if (query != null) {
            for (String pair : query.split("&")) {
                if (pair.startsWith("q=")) searchKey = java.net.URLDecoder.decode(pair.substring(2), "UTF-8").toLowerCase();
                else if (pair.startsWith("folder=")) {
                    String v = java.net.URLDecoder.decode(pair.substring(7), "UTF-8");
                    if ("__all__".equals(v)) { allFolders = true; folder = null; }
                    else folder = v.isEmpty() ? null : v;
                }
            }
        }
        List<VideoEntry> allVideos = loadVideoIndex();
        long totalUsed = 0;
        for (VideoEntry v : allVideos) totalUsed += v.size;
        List<VideoEntry> videos = new ArrayList<>();
        for (VideoEntry v : allVideos) {
            if (!allFolders) {
                boolean folderMatch = (folder == null)
                        ? (v.folder == null || v.folder.isEmpty())
                        : folder.equals(v.folder);
                if (!folderMatch) continue;
            }
            if (searchKey != null && !searchKey.isEmpty()) {
                if (!v.name.toLowerCase().contains(searchKey) && !v.filename.toLowerCase().contains(searchKey)) continue;
            }
            videos.add(v);
        }
        JsonArray arr = new JsonArray();
        java.util.Map<String, Integer> _favc = ImageHostStore.favCounts();
        for (VideoEntry v : videos) {
            JsonObject vo = VIDEO_GSON.toJsonTree(v).getAsJsonObject();
            AuthManager.UserInfo _u = auth.getUser(v.uploader);
            vo.addProperty("uploaderNickname", _u != null && _u.nickname != null && !_u.nickname.isEmpty() ? _u.nickname : v.uploader);
            vo.addProperty("favCount", _favc.getOrDefault(v.id, 0));
            // 本地视频统一回相对路径：域名换了也能立即生效（绝对地址是上传时写死的旧域名）
            if (!"tg".equals(v.storage)) {
                vo.addProperty("url", "/mcskin/video/files/" + (v.filename == null ? "" : v.filename));
            }
            // 云储存视频优先用 TG 自动生成的缩略图（?thumb=1），避免列表滚动时每个卡片都去拉视频头
            if ("tg".equals(v.storage) && v.tgId != null) {
                JsonObject mf = ImageHostStore.readTgManifest(v.tgId);
                if (mf != null && mf.has("thumb_fid") && !mf.get("thumb_fid").isJsonNull()) {
                    vo.addProperty("thumb", v.url + "?thumb=1");
                }
            }
            arr.add(vo);
        }
        return "{\"videos\":" + arr.toString() + ",\"used\":" + totalUsed + ",\"limit\":" + ImageHostStore.getQuotaConfig().videoPublicTotalLimit + "}";
    }

    private String handleVideoHostDelete(HttpExchange exchange, String method) throws IOException {
        if (!"POST".equals(method)) return "{\"error\":\"method not allowed\"}";
        String token = exchange.getRequestHeaders().getFirst("X-Auth-Token");
        if (token == null || !auth.validateToken(token)) return "{\"error\":\"unauthorized\"}";
        String username = auth.getUsernameByToken(token);
        if (username == null) return "{\"error\":\"unauthorized\"}";
        JsonObject json = JsonParser.parseString(readBody(exchange)).getAsJsonObject();
        // 批量删除：{ids:[...]}（一次请求删多个，逐个做权限校验）
        if (json.has("ids") && json.get("ids").isJsonArray()) {
            List<VideoEntry> all = loadVideoIndex();
            int deleted = 0;
            boolean changed = false;
            for (var el : json.getAsJsonArray("ids")) {
                String vid = el.getAsString();
                VideoEntry target = null;
                for (VideoEntry v : all) { if (v.id.equals(vid)) { target = v; break; } }
                if (target == null) continue;
                if (!auth.isAdmin(username) && !auth.isVideoAdmin(username) && !target.uploader.equals(username)) continue;
                if ("tg".equals(target.storage) && target.tgId != null) {
                    ImageHostStore.queueTgDelete(target.tgId);   // 云端异步清理，不阻塞响应
                } else if ("local".equals(target.storage)) {
                    try { Files.deleteIfExists(VIDEO_DIR.resolve(target.filename)); } catch (Exception ignored) {}
                }
                all.remove(target);
                deleted++;
                changed = true;
            }
            if (changed) saveVideoIndex(all);
            return "{\"ok\":true,\"deleted\":" + deleted + "}";
        }
        String id = json.get("id").getAsString();
        List<VideoEntry> videos = loadVideoIndex();
        VideoEntry target = null;
        for (VideoEntry v : videos) { if (v.id.equals(id)) { target = v; break; } }
        if (target == null) return "{\"error\":\"not found\"}";
        if (!auth.isAdmin(username) && !auth.isVideoAdmin(username) && !target.uploader.equals(username)) return "{\"error\":\"forbidden\"}";
        // 删除存储
        if ("tg".equals(target.storage) && target.tgId != null) {
            ImageHostStore.queueTgDelete(target.tgId);
        } else if ("local".equals(target.storage)) {
            try { Files.deleteIfExists(VIDEO_DIR.resolve(target.filename)); } catch (Exception ignored) {}
        }
        videos.remove(target);
        saveVideoIndex(videos);
        return "{\"ok\":true}";
    }

    private String handleVideoHostRename(HttpExchange exchange, String method) throws IOException {
        if (!"POST".equals(method)) return "{\"error\":\"method not allowed\"}";
        String token = exchange.getRequestHeaders().getFirst("X-Auth-Token");
        if (token == null || !auth.validateToken(token)) return "{\"error\":\"unauthorized\"}";
        String username = auth.getUsernameByToken(token);
        if (username == null) return "{\"error\":\"unauthorized\"}";
        JsonObject json = JsonParser.parseString(readBody(exchange)).getAsJsonObject();
        String id = json.get("id").getAsString();
        String name = json.has("name") && !json.get("name").isJsonNull() ? json.get("name").getAsString() : null;
        if (name == null || name.isBlank()) return "{\"error\":\"名称不能为空\"}";
        name = name.trim();
        if (name.isEmpty()) return "{\"error\":\"名称不能为空\"}";
        if (name.length() > 120) return "{\"error\":\"名称过长（最多120字）\"}";
        if (name.matches(".*[\\\\/:*?\"<>|].*")) return "{\"error\":\"名称不能包含 \\\\ / : * ? \\\" < > |\"}";
        List<VideoEntry> videos = loadVideoIndex();
        VideoEntry target = null;
        for (VideoEntry v : videos) { if (v.id.equals(id)) { target = v; break; } }
        if (target == null) return "{\"error\":\"not found\"}";
        if (!auth.isAdmin(username) && !auth.isVideoAdmin(username) && !target.uploader.equals(username)) return "{\"error\":\"forbidden\"}";
        target.name = name;
        saveVideoIndex(videos);
        return "{\"ok\":true}";
    }

    /** 批量移动视频到文件夹（folderId 为 null/空 = 根目录） */
    private String handleVideoHostMove(HttpExchange exchange, String method) throws IOException {
        if (!"POST".equals(method)) return "{\"error\":\"method not allowed\"}";
        String token = exchange.getRequestHeaders().getFirst("X-Auth-Token");
        if (token == null || !auth.validateToken(token)) return "{\"error\":\"unauthorized\"}";
        String username = auth.getUsernameByToken(token);
        if (username == null) return "{\"error\":\"unauthorized\"}";
        JsonObject json = JsonParser.parseString(readBody(exchange)).getAsJsonObject();
        String folderId = (json.has("folderId") && !json.get("folderId").isJsonNull()) ? json.get("folderId").getAsString() : null;
        if (folderId != null && folderId.isEmpty()) folderId = null;
        List<String> ids = new ArrayList<>();
        if (json.has("videoIds") && json.get("videoIds").isJsonArray()) {
            for (JsonElement el : json.getAsJsonArray("videoIds")) if (el != null && !el.isJsonNull()) ids.add(el.getAsString());
        } else if (json.has("id") && !json.get("id").isJsonNull()) {
            ids.add(json.get("id").getAsString());
        }
        if (ids.isEmpty()) return "{\"error\":\"missing id\"}";
        boolean isAdmin = auth.isAdmin(username);
        boolean isVAdmin = auth.isVideoAdmin(username);
        if (!isAdmin && !isVAdmin) {
            // 普通用户只能在自己的文件夹树内部移动：不能移进别人的文件夹，也不能移回「未分类」根目录
            if (folderId == null) return "{\"error\":\"只能移动到自己的文件夹\",\"code\":\"move_scope\"}";
            ImageHostStore.VideoFolder vf = ImageHostStore.getVideoFolder(folderId);
            if (vf == null) return "{\"error\":\"文件夹不存在\"}";
            boolean mine = false;
            ImageHostStore.VideoFolder cur = vf;
            int guard = 0;
            while (cur != null && guard++ < 64) {
                if (username.equals(cur.owner)) { mine = true; break; }
                String pid = (cur.parent == null || cur.parent.isEmpty()) ? null : cur.parent;
                cur = pid == null ? null : ImageHostStore.getVideoFolder(pid);
            }
            if (!mine) return "{\"error\":\"只能移动到自己的文件夹\",\"code\":\"move_scope\"}";
        } else if (folderId != null) {
            ImageHostStore.VideoFolder vf = ImageHostStore.getVideoFolder(folderId);
            if (vf == null) return "{\"error\":\"文件夹不存在\"}";
        }
        List<VideoEntry> videos = loadVideoIndex();
        int moved = 0;
        for (VideoEntry v : videos) {
            if (!ids.contains(v.id)) continue;
            if (!isAdmin && !isVAdmin && !v.uploader.equals(username)) continue;
            v.folder = folderId;
            moved++;
        }
        if (moved > 0) saveVideoIndex(videos);
        if (moved == 0) return "{\"error\":\"移动失败或无权限\"}";
        return "{\"ok\":true,\"moved\":" + moved + "}";
    }

    /** 视频文件夹列表 / 新建 */
    private String handleVideoHostFolders(HttpExchange exchange, String method) throws IOException {
        String token = exchange.getRequestHeaders().getFirst("X-Auth-Token");
        if (token == null || !auth.validateToken(token)) return "{\"error\":\"unauthorized\"}";
        String username = auth.getUsernameByToken(token);
        if (username == null) return "{\"error\":\"unauthorized\"}";
        boolean isAdmin = auth.isAdmin(username) || auth.isVideoAdmin(username);
        String parentFilter = null;
        boolean parentGiven = false;
        String query = exchange.getRequestURI().getQuery();
        if (query != null) {
            for (String pair : query.split("&")) {
                if (pair.startsWith("parent=")) {
                    String v = java.net.URLDecoder.decode(pair.substring(7), "UTF-8");
                    parentGiven = true;
                    parentFilter = ("__root__".equals(v) || v.isEmpty()) ? null : v;
                    break;
                }
            }
        }
        if ("GET".equals(method)) {
            List<ImageHostStore.VideoFolder> all = ImageHostStore.listVideoFolders(username, isAdmin);
            List<ImageHostStore.VideoFolder> list = new ArrayList<>();
            for (ImageHostStore.VideoFolder f : all) {
                if (parentGiven) {
                    String fp = (f.parent == null || f.parent.isEmpty()) ? null : f.parent;
                    if (!java.util.Objects.equals(fp, parentFilter)) continue;
                }
                list.add(f);
            }
            List<VideoEntry> videos = loadVideoIndex();
            java.util.Map<String, Long> videoSizes = new java.util.HashMap<>();
            for (VideoEntry v : videos) {
                if (v.folder == null) continue;
                Long cur = videoSizes.get(v.folder);
                videoSizes.put(v.folder, (cur == null ? 0 : cur) + v.size);
            }
            JsonArray arr = new JsonArray();
            for (ImageHostStore.VideoFolder f : list) {
                JsonObject o = new JsonObject();
                o.addProperty("id", f.id);
                o.addProperty("name", f.name);
                o.addProperty("owner", f.owner);
                AuthManager.UserInfo _vownerInfo = auth.getUser(f.owner);
                o.addProperty("ownerNickname", (_vownerInfo != null && _vownerInfo.nickname != null && !_vownerInfo.nickname.isEmpty()) ? _vownerInfo.nickname : f.owner);
                o.addProperty("createdAt", f.createdAt);
                o.addProperty("parent", f.parent == null ? "" : f.parent);
                o.addProperty("path", ImageHostStore.videoFolderPath(f.id));
                o.addProperty("locked", f.passwordHash != null);
                List<String> tree = new ArrayList<>();
                ImageHostStore.collectVideoFolderTree(f.id, tree);
                int count = 0;
                for (VideoEntry v : videos) if (v.folder != null && tree.contains(v.folder)) count++;
                o.addProperty("count", count);
                int subCount = 0;
                for (ImageHostStore.VideoFolder c : all) if (f.id.equals(c.parent)) subCount++;
                o.addProperty("subCount", subCount);
                ImageHostStore.FolderShare sh = ImageHostStore.shareOfFolder("video", f.id);
                if (sh != null) o.addProperty("shareId", sh.id);
                boolean _root = (f.parent == null || f.parent.isEmpty());
                o.addProperty("isRoot", _root);
                o.addProperty("isMine", username.equals(f.owner));
                o.addProperty("quota", ImageHostStore.getVideoFolderQuota(f.owner));
                o.addProperty("used", ImageHostStore.userVideoFolderUsedBytes(f.owner, videoSizes));
                arr.add(o);
            }
            return "{\"folders\":" + arr.toString() + "}";
        } else if ("POST".equals(method)) {
            JsonObject json = JsonParser.parseString(readBody(exchange)).getAsJsonObject();
            String name = json.has("name") ? json.get("name").getAsString() : "";
            String parent = (json.has("parent") && !json.get("parent").isJsonNull()) ? json.get("parent").getAsString() : null;
            // 普通用户每人只能创建一个根文件夹；视频管理员 / admin 不受限
            boolean canMany = auth.isVideoAdmin(username) || auth.isAdmin(username);
            if (!canMany && (parent == null || parent.isEmpty())
                    && ImageHostStore.countUserRootVideoFolders(username) >= 1) {
                return "{\"error\":\"每人只能创建一个文件夹\",\"code\":\"folder_limit\"}";
            }
            ImageHostStore.VideoFolder f = ImageHostStore.createVideoFolder(username, name, parent);
            if (f == null) return "{\"error\":\"创建失败\"}";
            JsonObject resp = new JsonObject();
            resp.addProperty("ok", true); resp.addProperty("id", f.id); resp.addProperty("name", f.name);
            return resp.toString();
        }
        return "{\"error\":\"method not allowed\"}";
    }

    /** 视频文件夹重命名 / 删除 */
    private String handleVideoHostFolder(HttpExchange exchange, String method) throws IOException {
        if (!"POST".equals(method)) return "{\"error\":\"method not allowed\"}";
        String token = exchange.getRequestHeaders().getFirst("X-Auth-Token");
        if (token == null || !auth.validateToken(token)) return "{\"error\":\"unauthorized\"}";
        String username = auth.getUsernameByToken(token);
        if (username == null) return "{\"error\":\"unauthorized\"}";
        boolean isAdmin = auth.isAdmin(username) || auth.isVideoAdmin(username);
        JsonObject json = JsonParser.parseString(readBody(exchange)).getAsJsonObject();
        String action = json.has("action") ? json.get("action").getAsString() : "";
        String id = json.has("id") && !json.get("id").isJsonNull() ? json.get("id").getAsString() : "";
        switch (action) {
            case "rename": {
                String name = json.has("name") ? json.get("name").getAsString() : "";
                if (ImageHostStore.renameVideoFolder(id, name, username, isAdmin)) return "{\"ok\":true}";
                return "{\"error\":\"重命名失败或无权限\"}";
            }
            case "delete": {
                List<String> doomed = new ArrayList<>();
                ImageHostStore.collectVideoFolderTree(id, doomed);
                if (!ImageHostStore.deleteVideoFolder(id, username, isAdmin)) return "{\"error\":\"删除失败或无权限\"}";
                // 文件夹（含子文件夹）内视频回到根目录
                List<VideoEntry> videos = loadVideoIndex();
                for (VideoEntry v : videos) if (v.folder != null && doomed.contains(v.folder)) v.folder = null;
                saveVideoIndex(videos);
                return "{\"ok\":true}";
            }
            case "moveFolder": {
                String parentId = (json.has("parentId") && !json.get("parentId").isJsonNull())
                        ? json.get("parentId").getAsString() : null;
                if (ImageHostStore.moveVideoFolderTo(id, parentId, username, isAdmin)) return "{\"ok\":true}";
                return "{\"error\":\"移动失败（不能移动到自身或其子文件夹）\"}";
            }
            default:
                return "{\"error\":\"unknown action\"}";
        }
    }

    /** 视频文件夹密码 */
    private String handleVideoHostFolderPassword(HttpExchange exchange, String method) throws IOException {
        if (!"POST".equals(method)) return "{\"error\":\"method not allowed\"}";
        String token = exchange.getRequestHeaders().getFirst("X-Auth-Token");
        if (token == null || !auth.validateToken(token)) return "{\"error\":\"unauthorized\"}";
        String username = auth.getUsernameByToken(token);
        if (username == null) return "{\"error\":\"unauthorized\"}";
        boolean isAdmin = auth.isAdmin(username) || auth.isVideoAdmin(username);
        JsonObject json = JsonParser.parseString(readBody(exchange)).getAsJsonObject();
        String id = json.has("id") && !json.get("id").isJsonNull() ? json.get("id").getAsString() : "";
        // verify 模式：只校验密码，不改动
        if (json.has("verify") && json.get("verify").getAsBoolean()) {
            ImageHostStore.VideoFolder vf = ImageHostStore.getVideoFolder(id);
            if (vf == null) return "{\"error\":\"文件夹不存在\"}";
            if (vf.passwordHash == null) return "{\"ok\":true}";
            if (isAdmin || vf.owner.equals(username)) return "{\"ok\":true}";
            String vpwd = json.has("password") && !json.get("password").isJsonNull() ? json.get("password").getAsString() : "";
            if (ImageHostStore.verifyVideoFolderPassword(id, vpwd)) return "{\"ok\":true}";
            return "{\"error\":\"密码错误\"}";
        }
        String password = json.has("password") && !json.get("password").isJsonNull() ? json.get("password").getAsString() : null;
        if (ImageHostStore.setVideoFolderPassword(id, password, username, isAdmin)) return "{\"ok\":true,\"locked\":" + (password != null && !password.isEmpty()) + "}";
        return "{\"error\":\"设置失败或无权限\"}";
    }

    /** 图片文件夹密码设置 */
    private String handleImageHostFolderPassword(HttpExchange exchange, String method) throws IOException {
        if (!"POST".equals(method)) return "{\"error\":\"method not allowed\"}";
        String token = exchange.getRequestHeaders().getFirst("X-Auth-Token");
        if (token == null || !auth.validateToken(token)) return "{\"error\":\"unauthorized\"}";
        String username = auth.getUsernameByToken(token);
        if (username == null) return "{\"error\":\"unauthorized\"}";
        JsonObject json = JsonParser.parseString(readBody(exchange)).getAsJsonObject();
        String id = json.has("id") && !json.get("id").isJsonNull() ? json.get("id").getAsString() : "";
        String password = json.has("password") && !json.get("password").isJsonNull() ? json.get("password").getAsString() : null;
        if (ImageHostStore.setFolderPassword(id, password, username, auth.isAdmin(username)))
            return "{\"ok\":true,\"locked\":" + (password != null && !password.isEmpty()) + "}";
        return "{\"error\":\"设置失败或无权限\"}";
    }

    /** 校验图片文件夹密码（前端解锁用） */
    private String handleImageHostFolderVerify(HttpExchange exchange, String method) throws IOException {
        if (!"POST".equals(method)) return "{\"error\":\"method not allowed\"}";
        String token = exchange.getRequestHeaders().getFirst("X-Auth-Token");
        if (token == null || !auth.validateToken(token)) return "{\"error\":\"unauthorized\"}";
        String username = auth.getUsernameByToken(token);
        if (username == null) return "{\"error\":\"unauthorized\"}";
        JsonObject json = JsonParser.parseString(readBody(exchange)).getAsJsonObject();
        String id = json.has("id") && !json.get("id").isJsonNull() ? json.get("id").getAsString() : "";
        String pwd = json.has("password") && !json.get("password").isJsonNull() ? json.get("password").getAsString() : "";
        ImageHostStore.FolderEntry f = ImageHostStore.getFolderById(id);
        if (f == null) return "{\"error\":\"文件夹不存在\"}";
        if (f.passwordHash == null) return "{\"ok\":true}";
        // 文件夹所有者/管理员直接放行
        if (auth.isAdmin(username) || f.owner.equals(username)) return "{\"ok\":true}";
        if (ImageHostStore.verifyFolderPassword(id, pwd)) return "{\"ok\":true}";
        return "{\"error\":\"密码错误\"}";
    }

    /** 文件夹分享：创建 / 列表 / 更新 / 删除（kind = image / video） */
    /** 收藏夹：列表（含图片/视频详情） */
    private String handleFavorites(HttpExchange exchange, String method) throws IOException {
        String token = exchange.getRequestHeaders().getFirst("X-Auth-Token");
        if (token == null || !auth.validateToken(token)) return "{\"error\":\"unauthorized\"}";
        String username = auth.getUsernameByToken(token);
        if (username == null) return "{\"error\":\"unauthorized\"}";
        String filter = "";
        String query = exchange.getRequestURI().getQuery();
        if (query != null) {
            for (String pair : query.split("&")) {
                if (pair.startsWith("type=")) filter = java.net.URLDecoder.decode(pair.substring(5), "UTF-8");
            }
        }
        if ("all".equals(filter)) filter = "";
        ImageHostStore.FavoriteProfile prof = ImageHostStore.favProfile(username);
        JsonArray imgs = new JsonArray();
        JsonArray vids = new JsonArray();
        for (ImageHostStore.FavoriteItem it : ImageHostStore.listFavorites(username)) {
            if ("image".equals(it.type) && (filter.isEmpty() || "image".equals(filter))) {
                ImageHostStore.ImageEntry e = ImageHostStore.getById(it.itemId);
                if (e == null) continue;
                JsonObject o = new JsonObject();
                o.addProperty("id", e.id);
                o.addProperty("name", e.name);
                o.addProperty("size", e.size);
                o.addProperty("time", e.time);
                o.addProperty("uploader", e.uploader);
                AuthManager.UserInfo u = auth.getUser(e.uploader);
                o.addProperty("uploaderNickname", u != null && u.nickname != null && !u.nickname.isEmpty() ? u.nickname : e.uploader);
                o.addProperty("scope", e.scope);
                o.addProperty("folder", e.folder == null ? "" : e.folder);
                o.addProperty("url", imageUrl(e));
                o.addProperty("storage", e.storage);
                o.addProperty("favAt", it.createdAt);
                o.addProperty("favCount", ImageHostStore.favCount(e.id));
                imgs.add(o);
            } else if ("video".equals(it.type) && (filter.isEmpty() || "video".equals(filter))) {
                VideoEntry v = null;
                for (VideoEntry cand : loadVideoIndex()) { if (cand.id.equals(it.itemId)) { v = cand; break; } }
                if (v == null) continue;
                JsonObject o = new JsonObject();
                o.addProperty("id", v.id);
                o.addProperty("name", v.name);
                o.addProperty("size", v.size);
                o.addProperty("time", v.time);
                o.addProperty("uploader", v.uploader);
                AuthManager.UserInfo u = auth.getUser(v.uploader);
                o.addProperty("uploaderNickname", u != null && u.nickname != null && !u.nickname.isEmpty() ? u.nickname : v.uploader);
                o.addProperty("url", v.url);
                o.addProperty("storage", v.storage);
                o.addProperty("favAt", it.createdAt);
                o.addProperty("favCount", ImageHostStore.favCount(v.id));
                if ("tg".equals(v.storage) && v.tgId != null) {
                    JsonObject mf = ImageHostStore.readTgManifest(v.tgId);
                    if (mf != null && mf.has("thumb_fid") && !mf.get("thumb_fid").isJsonNull()) {
                        o.addProperty("thumb", v.url + "?thumb=1");
                    }
                }
                vids.add(o);
            }
        }
        JsonObject resp = new JsonObject();
        resp.addProperty("ok", true);
        resp.add("images", imgs);
        resp.add("videos", vids);
        resp.addProperty("imageCount", imgs.size());
        resp.addProperty("videoCount", vids.size());
        resp.addProperty("shareEnabled", prof != null && prof.shareEnabled);
        resp.addProperty("shareId", prof == null || prof.shareId == null ? "" : prof.shareId);
        resp.addProperty("blogVisible", prof != null && prof.blogVisible);
        JsonArray showcase = new JsonArray();
        if (prof != null && prof.blogShowcase != null) for (String sid : prof.blogShowcase) showcase.add(sid);
        resp.add("blogShowcase", showcase);
        return resp.toString();
    }

    /** 收藏 / 取消收藏（POST {id, type}） */
    private String handleFavoriteToggle(HttpExchange exchange, String method) throws IOException {
        if (!"POST".equals(method)) return "{\"error\":\"method not allowed\"}";
        String token = exchange.getRequestHeaders().getFirst("X-Auth-Token");
        if (token == null || !auth.validateToken(token)) return "{\"error\":\"unauthorized\"}";
        String username = auth.getUsernameByToken(token);
        if (username == null) return "{\"error\":\"unauthorized\"}";
        JsonObject json = JsonParser.parseString(readBody(exchange)).getAsJsonObject();
        String id = json.has("id") ? json.get("id").getAsString() : "";
        String type = json.has("type") ? json.get("type").getAsString() : "image";
        if (id.isEmpty()) return "{\"error\":\"missing id\"}";
        boolean on = !ImageHostStore.isFavorite(username, id, type);
        if (on) {
            String scope = "";
            if ("image".equals(type)) {
                ImageHostStore.ImageEntry e = ImageHostStore.getById(id);
                if (e == null) return "{\"error\":\"图片不存在\"}";
                scope = e.scope == null ? "" : e.scope;
            } else {
                boolean found = false;
                for (VideoEntry v : loadVideoIndex()) { if (v.id.equals(id)) { found = true; break; } }
                if (!found) return "{\"error\":\"视频不存在\"}";
            }
            ImageHostStore.addFavorite(username, id, type, scope);
        } else {
            ImageHostStore.removeFavorite(username, id, type);
        }
        JsonObject resp = new JsonObject();
        resp.addProperty("ok", true);
        resp.addProperty("favorited", on);
        return resp.toString();
    }

    /** 收藏夹设置：分享开关 / 博客资料卡展示开关 */
    private String handleFavoriteSettings(HttpExchange exchange, String method) throws IOException {
        if (!"POST".equals(method)) return "{\"error\":\"method not allowed\"}";
        String token = exchange.getRequestHeaders().getFirst("X-Auth-Token");
        if (token == null || !auth.validateToken(token)) return "{\"error\":\"unauthorized\"}";
        String username = auth.getUsernameByToken(token);
        if (username == null) return "{\"error\":\"unauthorized\"}";
        JsonObject json = JsonParser.parseString(readBody(exchange)).getAsJsonObject();
        JsonObject resp = new JsonObject();
        resp.addProperty("ok", true);
        if (json.has("shareEnabled")) {
            String sid = ImageHostStore.setFavShare(username, json.get("shareEnabled").getAsBoolean());
            resp.addProperty("shareEnabled", json.get("shareEnabled").getAsBoolean());
            resp.addProperty("shareId", sid == null ? "" : sid);
        }
        if (json.has("blogVisible")) {
            ImageHostStore.setFavBlogVisible(username, json.get("blogVisible").getAsBoolean());
            resp.addProperty("blogVisible", json.get("blogVisible").getAsBoolean());
        }
        if (json.has("blogShowcase") && json.get("blogShowcase").isJsonArray()) {
            List<String> ids = new ArrayList<>();
            for (JsonElement e : json.getAsJsonArray("blogShowcase")) {
                if (e != null && !e.isJsonNull()) ids.add(e.getAsString());
            }
            ImageHostStore.setFavBlogShowcase(username, ids);
            ImageHostStore.FavoriteProfile sp = ImageHostStore.favProfile(username);
            JsonArray arr = new JsonArray();
            if (sp != null && sp.blogShowcase != null) for (String sid : sp.blogShowcase) arr.add(sid);
            resp.add("blogShowcase", arr);
        }
        ImageHostStore.FavoriteProfile p = ImageHostStore.favProfile(username);
        resp.addProperty("shareId", p == null || p.shareId == null ? "" : p.shareId);
        return resp.toString();
    }

    /** 分享的「可管理者」：创建者本人，或该文件夹的所有者 */
    private boolean isShareOwnerOf(String username, ImageHostStore.FolderShare s) {
        if (username == null || s == null) return false;
        if (username.equals(s.creator)) return true;
        if ("video".equals(s.kind)) {
            ImageHostStore.VideoFolder vf = ImageHostStore.getVideoFolder(s.folderId);
            return vf != null && username.equals(vf.owner);
        }
        ImageHostStore.FolderEntry f = ImageHostStore.getFolderById(s.folderId);
        return f != null && username.equals(f.owner);
    }

    private String handleFolderShareApi(HttpExchange exchange, String method, String kind) throws IOException {
        String token = exchange.getRequestHeaders().getFirst("X-Auth-Token");
        if (token == null || !auth.validateToken(token)) return "{\"error\":\"unauthorized\"}";
        String username = auth.getUsernameByToken(token);
        if (username == null) return "{\"error\":\"unauthorized\"}";
        boolean isAdmin = auth.isAdmin(username) || ("video".equals(kind) && auth.isVideoAdmin(username));
        if ("GET".equals(method)) {
            List<ImageHostStore.FolderShare> list = new ArrayList<>();
            for (ImageHostStore.FolderShare s : ImageHostStore.listFolderShares(username, isAdmin)) {
                if (!s.kind.equals(kind)) continue;
                list.add(s);
            }
            JsonArray arr = new JsonArray();
            for (ImageHostStore.FolderShare s : list) {
                JsonObject o = new JsonObject();
                o.addProperty("id", s.id);
                o.addProperty("kind", s.kind);
                o.addProperty("folderId", s.folderId);
                o.addProperty("name", s.name);
                o.addProperty("scope", s.scope == null ? "" : s.scope);
                o.addProperty("locked", s.passwordHash != null);
                o.addProperty("createdAt", s.createdAt);
                o.addProperty("expireAt", s.expireAt);
                o.addProperty("views", s.views);
                o.addProperty("expired", s.expireAt > 0 && s.expireAt < System.currentTimeMillis());
                arr.add(o);
            }
            return "{\"shares\":" + arr.toString() + "}";
        }
        if (!"POST".equals(method)) return "{\"error\":\"method not allowed\"}";
        JsonObject json = JsonParser.parseString(readBody(exchange)).getAsJsonObject();
        String action = json.has("action") ? json.get("action").getAsString() : "create";
        switch (action) {
            case "create": {
                String folderId = json.has("folderId") ? json.get("folderId").getAsString() : "";
                String scope = json.has("scope") && !json.get("scope").isJsonNull() ? json.get("scope").getAsString() : "";
                String name = json.has("name") && !json.get("name").isJsonNull() ? json.get("name").getAsString().trim() : "";
                String password = json.has("password") && !json.get("password").isJsonNull() && !json.get("password").getAsString().isEmpty()
                        ? json.get("password").getAsString() : null;
                long expireDays = json.has("expireDays") ? json.get("expireDays").getAsLong() : 7;
                String folderName;
                if ("video".equals(kind)) {
                    ImageHostStore.VideoFolder vf = ImageHostStore.getVideoFolder(folderId);
                    if (vf == null) return "{\"error\":\"文件夹不存在\"}";
                    if (!isAdmin && !vf.owner.equals(username)) return "{\"error\":\"forbidden\"}";
                    folderName = vf.name;
                } else {
                    ImageHostStore.FolderEntry f = ImageHostStore.getFolderById(folderId);
                    if (f == null) return "{\"error\":\"文件夹不存在\"}";
                    if (!isAdmin && !f.owner.equals(username)) return "{\"error\":\"forbidden\"}";
                    folderName = f.name;
                    if (scope.isEmpty()) scope = f.scope;
                }
                ImageHostStore.FolderShare s = ImageHostStore.createFolderShare(kind, folderId, scope,
                        name.isEmpty() ? folderName : name, password, expireDays, username);
                JsonObject resp = new JsonObject();
                resp.addProperty("ok", true);
                resp.addProperty("id", s.id);
                resp.addProperty("url", "/f/" + s.id);
                return resp.toString();
            }
            case "update": {
                String id = json.has("id") ? json.get("id").getAsString() : "";
                ImageHostStore.FolderShare s = ImageHostStore.findFolderShare(id);
                if (s == null) return "{\"error\":\"分享不存在\"}";
                if (!isAdmin && !isShareOwnerOf(username, s)) return "{\"error\":\"forbidden\"}";
                String name = json.has("name") && !json.get("name").isJsonNull() ? json.get("name").getAsString().trim() : null;
                // password 字段缺失 = 保持原密码；存在（含空串）= 改密码，空串即清除
                boolean changePwd = json.has("password") && !json.get("password").isJsonNull();
                String password = changePwd ? json.get("password").getAsString() : null;
                long expireDays = json.has("expireDays") ? json.get("expireDays").getAsLong() : -1;
                if (expireDays < 0) expireDays = s.expireAt <= 0 ? 0 : Math.max(0, (s.expireAt - System.currentTimeMillis()) / 86400_000L);
                ImageHostStore.updateFolderShare(id, name, password, expireDays, changePwd);
                return "{\"ok\":true}";
            }
            case "delete": {
                String id = json.has("id") ? json.get("id").getAsString() : "";
                ImageHostStore.FolderShare s0 = ImageHostStore.findFolderShare(id);
                if (s0 != null && !isAdmin && !isShareOwnerOf(username, s0)) return "{\"error\":\"删除失败或无权限\"}";
                if (ImageHostStore.deleteFolderShare(id, username, isAdmin)) return "{\"ok\":true}";
                return "{\"error\":\"删除失败或无权限\"}";
            }
            default:
                return "{\"error\":\"unknown action\"}";
        }
    }

    /** 获取基础 URL（协议+host） */
    private String getBaseUrl(HttpExchange exchange) {
        // 优先使用配置的公网域名
        if (Config.publicDomain != null && !Config.publicDomain.isEmpty()) {
            // 如果 publicDomain 已经包含协议头则直接使用
            if (Config.publicDomain.startsWith("http://") || Config.publicDomain.startsWith("https://")) {
                return Config.publicDomain;
            }
            return "https://" + Config.publicDomain;
        }
        String host = exchange.getRequestHeaders().getFirst("Host");
        if (host == null) host = "localhost";
        // 检查反向代理设置的协议头
        boolean https = "https".equalsIgnoreCase(exchange.getRequestHeaders().getFirst("X-Forwarded-Proto"));
        // 检查反向代理设置的 Host 头（如 X-Forwarded-Host）
        String forwardedHost = exchange.getRequestHeaders().getFirst("X-Forwarded-Host");
        if (forwardedHost != null && !forwardedHost.isEmpty()) {
            host = forwardedHost;
        }
        return (https ? "https://" : "http://") + host;
    }

    private String handleOnline() {
        long deadline = System.currentTimeMillis() - 300_000;
        onlineUsers.entrySet().removeIf(e -> e.getValue() < deadline);
        int online = onlineUsers.size();
        int total = auth.getAllUsers().size();
        return "{\"online\":" + online + ",\"total\":" + total + "}";
    }

    private static String maskSecret(String secret) {
        if (secret == null || secret.length() < 8) return "****";
        return secret.substring(0, 4) + "****" + secret.substring(secret.length() - 4);
    }

    /** 邮箱打码：保留首字符与域名，够管理员确认是哪个账号，又不至于被直接抓走。 */
    private static String maskEmail(String email) {
        if (email == null || email.isEmpty()) return "";
        int at = email.indexOf('@');
        if (at <= 0) return maskSecret(email);
        String local = email.substring(0, at);
        String domain = email.substring(at);
        if (local.length() <= 2) return "****" + domain;
        return local.charAt(0) + "****" + local.charAt(local.length() - 1) + domain;
    }

    // ==================== Ƥ??վ MCPkin ====================

    /** /mcskin ҳ?? + CSL API + ?????ļ??? */
    private void handleMcskinPage(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getPath();

        // /mcskin/textures/{hash} -> 纹理文件（TG 储存的 302 到 Worker 直链，零服务器带宽）
        // ?proxy=1 时由服务器转发字节（同源），供 canvas/WebGL 缩略图与 3D 预览使用，避免跨域污染画布
        if (path.startsWith("/mcskin/textures/")) {
            String hash = path.substring("/mcskin/textures/".length()).replace(".png", "");
            String texQuery = exchange.getRequestURI().getQuery();
            boolean proxy = texQuery != null && (texQuery.equals("proxy=1") || texQuery.contains("proxy=1"));
            McSkinStore.Texture tex = McSkinStore.findTextureByHash(hash, "skin");
            if (tex == null) tex = McSkinStore.findTextureByHash(hash, "cape");
            if (tex != null && tex.tgId != null && !tex.tgId.isEmpty()) {
                String tgUrl = ImageHostStore.getTgFileUrl(tex.tgId);
                if (tgUrl != null) {
                    if (!proxy) {
                        exchange.getResponseHeaders().add("Location", tgUrl);
                        exchange.getResponseHeaders().add("Cache-Control", "public, max-age=86400");
                        exchange.sendResponseHeaders(302, -1);
                        exchange.close();
                        return;
                    }
                    byte[] remote = downloadTgImage(tgUrl);
                    if (remote != null) {
                        exchange.getResponseHeaders().add("Cache-Control", "public, max-age=86400");
                        sendBinaryResponse(exchange, 200, remote, "image/png");
                        return;
                    }
                }
            }
            byte[] data = McSkinStore.readTexture(hash);
            if (data != null) {
                exchange.getResponseHeaders().add("Content-Type", "image/png");
                exchange.getResponseHeaders().add("Cache-Control", "public, max-age=86400");
                sendBinaryResponse(exchange, 200, data, "image/png");
            } else { send404(exchange); }
            return;
        }

        // /mcskin/thumbver -> 预览缩略图缓存代次（公开；清理缓存后 +1，用于使浏览器缓存失效）
        if ("/mcskin/thumbver".equals(path)) {
            exchange.getResponseHeaders().add("Content-Type", "text/plain; charset=utf-8");
            exchange.getResponseHeaders().add("Cache-Control", "no-store");
            sendResponse(exchange, 200, String.valueOf(McSkinStore.getThumbGen()));
            return;
        }

        // /mcskin/thumb/{hash} -> 预览缩略图缓存（内容哈希寻址；GET 公开，POST 需登录）
        if (path.startsWith("/mcskin/thumb/")) {
            String thHash = path.substring("/mcskin/thumb/".length()).replace(".png", "");
            String thVer = "1";
            String thQuery = exchange.getRequestURI().getQuery();
            if (thQuery != null) {
                for (String kv : thQuery.split("&")) {
                    if (kv.startsWith("v=")) {
                        String v = kv.substring(2);
                        if (v.matches("[0-9]{1,3}(\\.[0-9]{1,9})?")) thVer = v;
                    }
                }
            }
            if (!thHash.matches("[0-9a-fA-F]{32,128}")) { sendResponse(exchange, 400, "{\"error\":\"bad hash\"}"); return; }
            if ("GET".equals(exchange.getRequestMethod()) || "HEAD".equals(exchange.getRequestMethod())) {
                byte[] thumb = McSkinStore.readThumb(thVer, thHash);
                if (thumb == null) { send404(exchange); return; }
                exchange.getResponseHeaders().add("Cache-Control", "public, max-age=31536000, immutable");
                sendBinaryResponse(exchange, 200, thumb, "image/png");
                return;
            }
            if ("POST".equals(exchange.getRequestMethod())) {
                String thToken = exchange.getRequestHeaders().getFirst("X-Auth-Token");
                if (thToken == null || !auth.validateToken(thToken)) { sendResponse(exchange, 401, "{\"error\":\"unauthorized\"}"); return; }
                try {
                    JsonObject thObj = JsonParser.parseString(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8)).getAsJsonObject();
                    String thB64 = thObj.get("data").getAsString();
                    if (thB64.contains(",")) thB64 = thB64.substring(thB64.indexOf(',') + 1);
                    byte[] thData = Base64.getDecoder().decode(thB64);
                    if (thData.length == 0 || thData.length > 4 * 1024 * 1024) { sendResponse(exchange, 413, "{\"error\":\"too large\"}"); return; }
                    boolean thOk = McSkinStore.saveThumb(thVer, thHash, thData);
                    sendResponse(exchange, thOk ? 200 : 500, thOk ? "{\"ok\":true}" : "{\"error\":\"save failed\"}");
                } catch (Exception e) { sendResponse(exchange, 400, "{\"error\":\"bad request\"}"); }
                return;
            }
            sendResponse(exchange, 405, "{\"error\":\"method not allowed\"}");
            return;
        }

        // /mcskin/{name}.json -> CSL CustomSkinAPI ?????
        if (path.matches("/mcskin/[a-zA-Z0-9_]+\\.json")) {
            String name = path.substring("/mcskin/".length()).replace(".json", "");
            com.google.gson.JsonObject profile = McSkinStore.buildCslProfile(name);
            if (profile != null) {
                exchange.getResponseHeaders().add("Content-Type", "application/json; charset=utf-8");
                sendResponse(exchange, 200, profile.toString());
            } else {
                exchange.getResponseHeaders().add("Content-Type", "application/json; charset=utf-8");
                sendResponse(exchange, 404, "{\"error\":\"not found\"}");
            }
            return;
        }

        // /mcskin/video/files/{filename} -> 视频文件
        if (path.startsWith("/mcskin/video/files/")) {
            String filename = path.substring("/mcskin/video/files/".length());
            Path file = safeResolveUnder(VIDEO_DIR, filename);
            if (file != null && Files.isRegularFile(file)) {
                byte[] data = Files.readAllBytes(file);
                String ct = "video/mp4";
                if (filename.endsWith(".webm")) ct = "video/webm";
                else if (filename.endsWith(".ogg")) ct = "video/ogg";
                exchange.getResponseHeaders().add("Content-Type", ct);
                exchange.getResponseHeaders().add("Cache-Control", "public, max-age=86400");
                sendBinaryResponse(exchange, 200, data, ct);
            } else { send404(exchange); }
            return;
        }

        // /mcskin 页面本身只认 /mcskin 与 /mcskin/ 两个地址。
        // 旧实现无条件把 mcskin.html 吐给任何未匹配的 /mcskin* 路径，于是配置里 root 少写斜杠
        // （https://xxx/mcskin → 请求 /mcskinSteve.json）会拿到 200 + 一整页 HTML，
        // CustomSkinLoader 解析 JSON 失败后只打一句 "Exception occurs while loading."，极难排查。
        // 这里改成 404 + JSON 错误体，让 CSL 明确报「角色不存在」。
        if (!"/mcskin".equals(path) && !"/mcskin/".equals(path)) {
            if (path.endsWith(".json")) {
                exchange.getResponseHeaders().add("Content-Type", "application/json; charset=utf-8");
                sendResponse(exchange, 404, "{\"error\":\"not found\",\"hint\":\"CSL 地址需以 /mcskin/ 结尾，例如 https://your.domain/mcskin/\"}");
            } else {
                send404(exchange);
            }
            return;
        }

        // /mcskin -> serve mcskin.html
        InputStream is = getClass().getResourceAsStream("/assets/xingyuebot/web/mcskin.html");
        if (is != null) {
            byte[] bytes = is.readAllBytes();
            String content = new String(bytes, StandardCharsets.UTF_8);
            JsonObject __l = loadLandingObj();
            String __site = nonEmpty(field(__l, "title"), field(__l, "adminTitle"), "星玥未眠");
            content = applyPageSeo(exchange, content, nonEmpty(field(__l, "mcskinPageTitle"), __site + " - 皮肤站"), __site + " 皮肤站：在线预览与上传 Minecraft 皮肤。");
            exchange.getResponseHeaders().add("Content-Type", "text/html; charset=utf-8");
            sendResponse(exchange, 200, content);
        } else { send404(exchange); }
    }

    /** ?Ƥ??վ?û? API */
    private void handleVideoUploadRaw(HttpExchange exchange) throws IOException {
        String token = exchange.getRequestHeaders().getFirst("X-Auth-Token");
        String username = token != null ? auth.getUsernameByToken(token) : null;
        if (username == null || !auth.isAdmin(username)) {
            sendResponse(exchange, 403, "{\"error\":\"forbidden\"}");
            return;
        }
        try {
            String name = "video";
            String query = exchange.getRequestURI().getQuery();
            if (query != null) {
                for (String param : query.split("&")) {
                    String[] kv = param.split("=", 2);
                    if (kv.length == 2 && "name".equals(kv[0])) {
                        try { name = java.net.URLDecoder.decode(kv[1], "UTF-8"); } catch (Exception ignored) {}
                        break;
                    }
                }
            }
            byte[] data = exchange.getRequestBody().readAllBytes();
            String ct = exchange.getRequestHeaders().getFirst("Content-Type");
            if (ct == null) ct = "";
            String ext = ".mp4";
            if (ct.contains("webm")) ext = ".webm";
            else if (ct.contains("ogg")) ext = ".ogv";
            else if (ct.contains("quicktime")) ext = ".mov";
            String filename = System.currentTimeMillis() + "_" + UUID.randomUUID().toString().substring(0, 8) + ext;
            Files.createDirectories(VIDEO_DIR);
            Files.write(VIDEO_DIR.resolve(filename), data);
            JsonObject v = addVideo(name, filename, username, data.length);
            sendJson(exchange, GSON.toJson(v));
        } catch (Exception e) {
            XingyueBot.LOGGER.error("Video upload error: {}", e.getMessage());
            sendResponse(exchange, 400, "{\"error\":\"upload failed\"}");
        }
    }

    private void handleMcskinApi(HttpExchange exchange, String path, String method, String body) throws IOException {
        String token = exchange.getRequestHeaders().getFirst("X-Auth-Token");
        boolean authed = token != null && auth.validateToken(token);
        String username = authed ? auth.getUsernameByToken(token) : null;
            boolean isAdmin = username != null && (auth.isAdmin(username) || auth.isSkinAdmin(username));

        // TG 储存配置下发（浏览器直传用）
        if ("/mcskin/tg-info".equals(path) && "GET".equals(method)) {
            if (!authed) { sendResponse(exchange, 401, "{\"error\":\"unauthorized\"}"); return; }
            ImageHostStore.TgConfig tg = ImageHostStore.getTgConfig();
            JsonObject resp = new JsonObject();
            resp.addProperty("enabled", ImageHostStore.isTgSkinEnabled());
            resp.addProperty("workerUrl", tg.workerUrl);
            resp.addProperty("storeKey", tg.storeKey);
            sendJson(exchange, resp.toString());
            return;
        }
        // hash 去重查询
        if ("/mcskin/check-hash".equals(path) && "GET".equals(method)) {
            if (!authed) { sendResponse(exchange, 401, "{\"error\":\"unauthorized\"}"); return; }
            String hash = null, type = null;
            String query = exchange.getRequestURI().getQuery();
            if (query != null) {
                for (String pair : query.split("&")) {
                    if (pair.startsWith("hash=")) hash = java.net.URLDecoder.decode(pair.substring(5), "UTF-8");
                    else if (pair.startsWith("type=")) type = java.net.URLDecoder.decode(pair.substring(5), "UTF-8");
                }
            }
            McSkinStore.Texture t = (hash != null && type != null) ? McSkinStore.findTextureByHash(hash.toLowerCase(), type) : null;
            JsonObject resp = new JsonObject();
            resp.addProperty("exists", t != null);
            if (t != null) resp.add("texture", JsonParser.parseString(GSON.toJson(t)));
            sendJson(exchange, resp.toString());
            return;
        }
        // 浏览器直传 TG 后的登记
        if ("/mcskin/register-tg".equals(path) && "POST".equals(method)) {
            if (!authed) { sendResponse(exchange, 401, "{\"error\":\"unauthorized\"}"); return; }
            if (!ImageHostStore.isTgSkinEnabled()) { sendResponse(exchange, 400, "{\"error\":\"皮肤站 TG 储存未开启\"}"); return; }
            try {
                JsonObject json = JsonParser.parseString(body).getAsJsonObject();
                String type = json.has("type") ? json.get("type").getAsString() : "";
                String hash = json.has("hash") ? json.get("hash").getAsString().toLowerCase() : "";
                String name = json.has("name") && !json.get("name").isJsonNull() ? json.get("name").getAsString() : null;
                long size = json.has("size") ? json.get("size").getAsLong() : 0;
                String fileId = json.has("fileId") ? json.get("fileId").getAsString() : "";
                String filePath = json.has("filePath") && !json.get("filePath").isJsonNull() ? json.get("filePath").getAsString() : null;
                int messageId = json.has("messageId") ? json.get("messageId").getAsInt() : -1;
                if (fileId.isEmpty() || messageId < 0) { sendResponse(exchange, 400, "{\"error\":\"缺少 TG 上传凭证\"}"); return; }
                String tgId = ImageHostStore.writeTgManifestTo(ImageHostStore.TG_STORE_DIR_MCSKIN, hash + ".png", "image/png", size, fileId, filePath, messageId, null, null);
                if (tgId == null) { sendResponse(exchange, 500, "{\"error\":\"清单写入失败\"}"); return; }
                McSkinStore.Texture t = McSkinStore.registerTgTexture(username, type, hash, name, size, tgId);
                if (t == null) { ImageHostStore.deleteTgManifest(tgId); sendResponse(exchange, 400, "{\"error\":\"登记失败（参数不合法或已存在）\"}"); return; }
                sendJson(exchange, GSON.toJson(t));
            } catch (Exception e) { sendResponse(exchange, 400, "{\"error\":\"bad request\"}"); }
            return;
        }

        if ("/mcskin/players".equals(path) && "GET".equals(method)) {
            if (!authed) { sendResponse(exchange, 401, "{\"error\":\"unauthorized\"}"); return; }
            sendJson(exchange, GSON.toJson(McSkinStore.listPlayers(username, false)));
            return;
        }
        if ("/mcskin/players/add".equals(path) && "POST".equals(method)) {
            if (!authed) { sendResponse(exchange, 401, "{\"error\":\"unauthorized\"}"); return; }
            try {
                String name = JsonParser.parseString(body).getAsJsonObject().get("name").getAsString();
                McSkinStore.Player p = McSkinStore.addPlayer(username, name);
                if (p != null) sendJson(exchange, GSON.toJson(p));
                else sendResponse(exchange, 400, "{\"error\":\"failed\"}");
            } catch (Exception e) { sendResponse(exchange, 400, "{\"error\":\"bad request\"}"); }
            return;
        }
        if ("/mcskin/players/remove".equals(path) && "POST".equals(method)) {
            if (!authed) { sendResponse(exchange, 401, "{\"error\":\"unauthorized\"}"); return; }
            try {
                String name = JsonParser.parseString(body).getAsJsonObject().get("name").getAsString();
                boolean ok = McSkinStore.removePlayer(name, username, isAdmin);
                sendResponse(exchange, ok ? 200 : 404, ok ? "{\"ok\":true}" : "{\"error\":\"not found\"}");
            } catch (Exception e) { sendResponse(exchange, 400, "{\"error\":\"bad request\"}"); }
            return;
        }
        if ("/mcskin/slim".equals(path) && "POST".equals(method)) {
            if (!authed) { sendResponse(exchange, 401, "{\"error\":\"unauthorized\"}"); return; }
            try {
                com.google.gson.JsonObject obj = JsonParser.parseString(body).getAsJsonObject();
                boolean ok = McSkinStore.setSlim(obj.get("player").getAsString(), username, obj.get("slim").getAsBoolean(), isAdmin);
                sendResponse(exchange, ok ? 200 : 400, ok ? "{\"ok\":true}" : "{\"error\":\"failed\"}");
            } catch (Exception e) { sendResponse(exchange, 400, "{\"error\":\"bad request\"}"); }
            return;
        }
        if ("/mcskin/textures".equals(path) && "GET".equals(method)) {
            if (!authed) { sendResponse(exchange, 401, "{\"error\":\"unauthorized\"}"); return; }
            sendJson(exchange, GSON.toJson(McSkinStore.listTextures(username, false)));
            return;
        }
        if ("/mcskin/upload".equals(path) && "POST".equals(method)) {
            if (!authed) { sendResponse(exchange, 401, "{\"error\":\"unauthorized\"}"); return; }
            XingyueBot.LOGGER.info("McSkin upload: body length={}", body != null ? body.length() : "null");
            try {
                if (body == null || body.isEmpty()) { sendResponse(exchange, 400, "{\"error\":\"empty body\"}"); return; }
                com.google.gson.JsonObject obj = JsonParser.parseString(body).getAsJsonObject();
                String type = obj.has("type") ? obj.get("type").getAsString() : null;
                String b64 = obj.has("data") ? obj.get("data").getAsString() : null;
                XingyueBot.LOGGER.info("McSkin upload: type={}, dataLen={}", type, b64 != null ? b64.length() : "null");
                if (type == null || b64 == null) { sendResponse(exchange, 400, "{\"error\":\"missing type or data\"}"); return; }
                if (b64.contains(",")) b64 = b64.substring(b64.indexOf(",") + 1);
                byte[] data = Base64.getDecoder().decode(b64);
                XingyueBot.LOGGER.info("McSkin upload: decoded {} bytes", data.length);
                String name = obj.has("name") && !obj.get("name").isJsonNull() ? obj.get("name").getAsString() : null;
                McSkinStore.Texture t = McSkinStore.uploadTexture(username, type, data, name);
                if (t != null) { XingyueBot.LOGGER.info("McSkin upload: success hash={}", t.hash); sendJson(exchange, GSON.toJson(t)); }
                else { XingyueBot.LOGGER.warn("McSkin upload: uploadTexture returned null"); sendResponse(exchange, 400, "{\"error\":\"upload failed (check format/size/dimensions)\"}"); }
            } catch (Exception e) { XingyueBot.LOGGER.error("McSkin upload error: {}", e.getMessage(), e); sendResponse(exchange, 400, "{\"error\":\"" + e.getMessage().replace("\"","'") + "\"}"); }
            return;
        }
        if ("/mcskin/texture/set".equals(path) && "POST".equals(method)) {
            if (!authed) { sendResponse(exchange, 401, "{\"error\":\"unauthorized\"}"); return; }
            try {
                com.google.gson.JsonObject obj = JsonParser.parseString(body).getAsJsonObject();
                boolean ok = McSkinStore.setTexture(obj.get("player").getAsString(), username,
                        obj.get("type").getAsString(), obj.has("hash") && !obj.get("hash").isJsonNull() ? obj.get("hash").getAsString() : null, isAdmin);
                sendResponse(exchange, ok ? 200 : 400, ok ? "{\"ok\":true}" : "{\"error\":\"failed\"}");
            } catch (Exception e) { sendResponse(exchange, 400, "{\"error\":\"bad request\"}"); }
            return;
        }
        if ("/mcskin/texture/remove".equals(path) && "POST".equals(method)) {
            if (!authed) { sendResponse(exchange, 401, "{\"error\":\"unauthorized\"}"); return; }
            try {
                String hash = JsonParser.parseString(body).getAsJsonObject().get("hash").getAsString();
                boolean ok = McSkinStore.removeTexture(hash, username, isAdmin);
                sendResponse(exchange, ok ? 200 : 404, ok ? "{\"ok\":true}" : "{\"error\":\"not found\"}");
            } catch (Exception e) { sendResponse(exchange, 400, "{\"error\":\"bad request\"}"); }
            return;
        }
        if ("/mcskin/texture/rename".equals(path) && "POST".equals(method)) {
            if (!authed) { sendResponse(exchange, 401, "{\"error\":\"unauthorized\"}"); return; }
            try {
                com.google.gson.JsonObject obj = JsonParser.parseString(body).getAsJsonObject();
                boolean ok = McSkinStore.renameTexture(obj.get("hash").getAsString(), username, obj.get("name").getAsString(), isAdmin);
                sendResponse(exchange, ok ? 200 : 400, ok ? "{\"ok\":true}" : "{\"error\":\"failed\"}");
            } catch (Exception e) { sendResponse(exchange, 400, "{\"error\":\"bad request\"}"); }
            return;
        }
        if ("/mcskin/texture/toggle-public".equals(path) && "POST".equals(method)) {
            if (!authed) { sendResponse(exchange, 401, "{\"error\":\"unauthorized\"}"); return; }
            try {
                String hash = JsonParser.parseString(body).getAsJsonObject().get("hash").getAsString();
                boolean ok = McSkinStore.togglePublic(hash, username, isAdmin);
                sendResponse(exchange, ok ? 200 : 400, ok ? "{\"ok\":true}" : "{\"error\":\"failed\"}");
            } catch (Exception e) { sendResponse(exchange, 400, "{\"error\":\"bad request\"}"); }
            return;
        }
        if ("/mcskin/closet".equals(path) && "GET".equals(method)) {
            if (!authed) { sendResponse(exchange, 401, "{\"error\":\"unauthorized\"}"); return; }
            sendJson(exchange, GSON.toJson(McSkinStore.listCloset(username)));
            return;
        }
        if ("/mcskin/closet/add".equals(path) && "POST".equals(method)) {
            if (!authed) { sendResponse(exchange, 401, "{\"error\":\"unauthorized\"}"); return; }
            try {
                String hash = JsonParser.parseString(body).getAsJsonObject().get("hash").getAsString();
                boolean ok = McSkinStore.addToCloset(username, hash);
                sendResponse(exchange, ok ? 200 : 400, ok ? "{\"ok\":true}" : "{\"error\":\"failed\"}");
            } catch (Exception e) { sendResponse(exchange, 400, "{\"error\":\"bad request\"}"); }
            return;
        }
        if ("/mcskin/closet/remove".equals(path) && "POST".equals(method)) {
            if (!authed) { sendResponse(exchange, 401, "{\"error\":\"unauthorized\"}"); return; }
            try {
                String hash = JsonParser.parseString(body).getAsJsonObject().get("hash").getAsString();
                boolean ok = McSkinStore.removeFromCloset(username, hash);
                sendResponse(exchange, ok ? 200 : 404, ok ? "{\"ok\":true}" : "{\"error\":\"not found\"}");
            } catch (Exception e) { sendResponse(exchange, 400, "{\"error\":\"bad request\"}"); }
            return;
        }
        // 预览缩略图缓存：统计与清理（管理员）
        if ("/mcskin/thumb/stats".equals(path) && "GET".equals(method)) {
            if (!isAdmin) { sendResponse(exchange, 403, "{\"error\":\"forbidden\"}"); return; }
            long[] st = McSkinStore.thumbStats();
            JsonObject r = new JsonObject();
            r.addProperty("files", st[0]);
            r.addProperty("bytes", st[1]);
            r.addProperty("gen", McSkinStore.getThumbGen());
            sendJson(exchange, r.toString());
            return;
        }
        if ("/mcskin/thumb/gen".equals(path) && "POST".equals(method)) {
            if (!isAdmin) { sendResponse(exchange, 403, "{\"error\":\"forbidden\"}"); return; }
            try {
                JsonObject gObj = JsonParser.parseString(body).getAsJsonObject();
                int g = gObj.has("gen") ? gObj.get("gen").getAsInt() : McSkinStore.getThumbGen() + 1;
                int saved = McSkinStore.setThumbGen(Math.max(0, Math.min(999999999, g)));
                JsonObject r = new JsonObject();
                r.addProperty("ok", true);
                r.addProperty("gen", saved);
                sendJson(exchange, r.toString());
            } catch (Exception e) { sendResponse(exchange, 400, "{\"error\":\"bad request\"}"); }
            return;
        }

        if ("/mcskin/thumb/clear".equals(path) && "POST".equals(method)) {
            if (!isAdmin) { sendResponse(exchange, 403, "{\"error\":\"forbidden\"}"); return; }
            long[] st = McSkinStore.clearThumbs();
            JsonObject r = new JsonObject();
            r.addProperty("ok", true);
            r.addProperty("removed", st[0]);
            r.addProperty("bytes", st[1]);
            r.addProperty("gen", McSkinStore.getThumbGen());
            sendJson(exchange, r.toString());
            return;
        }

        if ("/mcskin/skinlib".equals(path) && "GET".equals(method)) {
            String query = exchange.getRequestURI().getQuery();
            String search = null, type = null; int page = 1, pageSize = 20;
            if (query != null) {
                for (String param : query.split("&")) {
                    String[] kv = param.split("=", 2);
                    if (kv.length == 2) {
                        if ("search".equals(kv[0])) search = java.net.URLDecoder.decode(kv[1], "UTF-8");
                        else if ("type".equals(kv[0])) type = kv[1];
                        else if ("page".equals(kv[0])) try { page = Integer.parseInt(kv[1]); } catch (Exception ignored) {}
                        else if ("pageSize".equals(kv[0])) try { pageSize = Math.max(4, Math.min(120, Integer.parseInt(kv[1]))); } catch (Exception ignored) {}
                    }
                }
            }
            com.google.gson.JsonObject resp = new com.google.gson.JsonObject();
            resp.add("items", GSON.toJsonTree(McSkinStore.skinLibrary(search, type, page, pageSize)));
            resp.addProperty("total", McSkinStore.skinLibraryCount(search, type));
            resp.addProperty("page", page);
            sendJson(exchange, resp.toString());
            return;
        }
        // ---- 视频管理 ----
        if ("/mcskin/video/list".equals(path) && "GET".equals(method)) {
            sendJson(exchange, GSON.toJson(listVideos()));
            return;
        }
        if ("/mcskin/video/upload".equals(path) && "POST".equals(method)) {
            if (!isAdmin && !auth.isVideoAdmin(username)) { sendResponse(exchange, 403, "{\"error\":\"forbidden\"}"); return; }
            try {
                com.google.gson.JsonObject obj = JsonParser.parseString(body).getAsJsonObject();
                String name = obj.has("name") && !obj.get("name").isJsonNull() ? obj.get("name").getAsString() : "video";
                String b64 = obj.get("data").getAsString();
                if (b64.contains(",")) b64 = b64.substring(b64.indexOf(",") + 1);
                byte[] data = Base64.getDecoder().decode(b64);
                String ext = ".mp4";
                String dataUrl = obj.get("data").getAsString();
                if (dataUrl.contains("video/webm")) ext = ".webm";
                else if (dataUrl.contains("video/ogg")) ext = ".ogg";
                String filename = System.currentTimeMillis() + "_" + UUID.randomUUID().toString().substring(0, 8) + ext;
                Files.write(VIDEO_DIR.resolve(filename), data);
                JsonObject v = addVideo(name, filename, username, data.length);
                sendJson(exchange, GSON.toJson(v));
            } catch (Exception e) { XingyueBot.LOGGER.error("Video upload error: {}", e.getMessage()); sendResponse(exchange, 400, "{\"error\":\"upload failed\"}"); }
            return;
        }
        if ("/mcskin/video/remove".equals(path) && "POST".equals(method)) {
            if (!isAdmin && !auth.isVideoAdmin(username)) { sendResponse(exchange, 403, "{\"error\":\"forbidden\"}"); return; }
            try {
                String filename = JsonParser.parseString(body).getAsJsonObject().get("filename").getAsString();
                boolean ok = removeVideo(filename);
                sendResponse(exchange, ok ? 200 : 404, ok ? "{\"ok\":true}" : "{\"error\":\"not found\"}");
            } catch (Exception e) { sendResponse(exchange, 400, "{\"error\":\"bad request\"}"); }
            return;
        }
        if (path.startsWith("/mcskin/admin")) {
            if (!isAdmin) { sendResponse(exchange, 403, "{\"error\":\"forbidden\"}"); return; }
            if ("/mcskin/admin/players".equals(path) && "GET".equals(method)) {
                sendJson(exchange, GSON.toJson(McSkinStore.listPlayers(null, true)));
                return;
            }
            if ("/mcskin/admin/player/remove".equals(path) && "POST".equals(method)) {
                try {
                    String name = JsonParser.parseString(body).getAsJsonObject().get("name").getAsString();
                    boolean ok = McSkinStore.removePlayer(name, username, true);
                    sendResponse(exchange, ok ? 200 : 404, ok ? "{\"ok\":true}" : "{\"error\":\"not found\"}");
                } catch (Exception e) { sendResponse(exchange, 400, "{\"error\":\"bad request\"}"); }
                return;
            }
            if ("/mcskin/admin/texture/remove".equals(path) && "POST".equals(method)) {
                try {
                    String hash = JsonParser.parseString(body).getAsJsonObject().get("hash").getAsString();
                    boolean ok = McSkinStore.removeTexture(hash, username, true);
                    sendResponse(exchange, ok ? 200 : 404, ok ? "{\"ok\":true}" : "{\"error\":\"not found\"}");
                } catch (Exception e) { sendResponse(exchange, 400, "{\"error\":\"bad request\"}"); }
                return;
            }
        }
        sendResponse(exchange, 404, "{\"error\":\"not found\"}");
    }

    /** join 成功回 204（无消息体），失败回 403 + yggdrasil 标准错误结构。 */
    private void replyJoinResult(HttpExchange exchange, boolean ok) throws IOException {
        if (ok) {
            // 204 不能带消息体（sendResponseHeaders(204, 0) 在部分 JVM 上会抛异常）
            exchange.getResponseHeaders().remove("Content-Type");
            exchange.sendResponseHeaders(204, -1);
            exchange.close();
        } else {
            sendResponse(exchange, 403, "{\"error\":\"ForbiddenOperationException\",\"errorMessage\":\"Invalid profile\"}");
        }
    }

    /**
     * 解析 join 请求里的 selectedProfile，返回角色名。
     * 兼容两种客户端写法：官方 UUID 字符串（真实客户端），以及早期文档里的 {name,id} 对象。
     */
    private static String resolveJoinPlayerName(com.google.gson.JsonElement selected) {        if (selected == null || selected.isJsonNull()) return null;
        if (selected.isJsonPrimitive()) {
            String uuid = selected.getAsString().trim();
            if (uuid.isEmpty()) return null;
            McSkinStore.Player p = McSkinStore.getPlayerByUuid(uuid.toLowerCase(java.util.Locale.ROOT));
            return p != null ? p.name : null;
        }
        if (selected.isJsonObject()) {
            com.google.gson.JsonObject o = selected.getAsJsonObject();
            if (o.has("name") && !o.get("name").isJsonNull()) {
                String n = o.get("name").getAsString().trim();
                if (!n.isEmpty()) return n;
            }
            if (o.has("id") && !o.get("id").isJsonNull()) {
                McSkinStore.Player p = McSkinStore.getPlayerByUuid(o.get("id").getAsString().trim().toLowerCase(java.util.Locale.ROOT));
                return p != null ? p.name : null;
            }
        }
        return null;
    }

private void handleYggdrasilApi(HttpExchange exchange, String path, String method, String body) throws IOException {
        exchange.getResponseHeaders().add("Content-Type", "application/json; charset=utf-8");

        // authlib-injector API 元数据：PCL 启动时会 GET 根地址预取（否则报 404 无法连接）
        if ("/yggdrasil".equals(path) && "GET".equals(method)) {
            com.google.gson.JsonObject root = new com.google.gson.JsonObject();
            com.google.gson.JsonObject meta = new com.google.gson.JsonObject();
            meta.addProperty("serverName", Config.serverName);
            meta.addProperty("implementationName", "XingYueBot");
            meta.addProperty("implementationVersion", "1.4.6");
            meta.addProperty("feature.no_email_login", true);
            root.add("meta", meta);
            String baseUrl = getBaseUrl(exchange);
            String host = baseUrl.replaceFirst("^https?://", "");
            int slash = host.indexOf('/');
            if (slash >= 0) host = host.substring(0, slash);
            // authlib-injector 用 URI.getHost() 取域名做白名单匹配，条目里带端口会永远匹配不上
            int at = host.indexOf('@');
            if (at >= 0) host = host.substring(at + 1);
            if (host.startsWith("[")) {
                int rb = host.indexOf(']');
                if (rb > 0) host = host.substring(0, rb + 1);
            } else {
                int colon = host.lastIndexOf(':');
                if (colon > 0) host = host.substring(0, colon);
            }
            com.google.gson.JsonArray skinDomains = new com.google.gson.JsonArray();
            skinDomains.add(host);
            root.add("skinDomains", skinDomains);
            if (McSkinStore.getPublicKey() != null) {
                // authlib-injector 要求 PEM 格式（带 BEGIN/END 标记），裸 base64 会被判 "Bad signature public key"
                String b64 = java.util.Base64.getEncoder().encodeToString(McSkinStore.getPublicKey().getEncoded());
                String pem = "-----BEGIN PUBLIC KEY-----\n" + b64 + "\n-----END PUBLIC KEY-----";
                root.addProperty("signaturePublickey", pem);
            }
            com.google.gson.JsonObject feature = new com.google.gson.JsonObject();
            feature.addProperty("non_email_login", true);
            root.add("feature", feature);
            sendResponse(exchange, 200, root.toString());
            return;
        }

        if ("/yggdrasil/authserver/authenticate".equals(path) && "POST".equals(method)) {
            try {
                com.google.gson.JsonObject obj = JsonParser.parseString(body).getAsJsonObject();
                String username = obj.get("username").getAsString();
                String password = obj.get("password").getAsString();
                String clientToken = obj.has("clientToken") ? obj.get("clientToken").getAsString() : null;
                McSkinStore.YggToken token = McSkinStore.yggAuthenticate(username, password, clientToken);
                if (token != null) {
                    com.google.gson.JsonObject resp = new com.google.gson.JsonObject();
                    resp.addProperty("accessToken", token.accessToken);
                    resp.addProperty("clientToken", token.clientToken);
                    com.google.gson.JsonObject agent = new com.google.gson.JsonObject();
                    agent.addProperty("name", "Minecraft"); agent.addProperty("version", 1);
                    resp.add("agent", agent);
                    // meta.serverName 告诉启动器显示什么服务器名称（取首页左上Logo名称）
                    String yggServerName = Config.serverName;
                    try {
                        com.google.gson.JsonObject landing = JsonParser.parseString(loadLandingJson()).getAsJsonObject();
                        if (landing.has("adminTitle") && !landing.get("adminTitle").isJsonNull()) {
                            yggServerName = landing.get("adminTitle").getAsString();
                        }
                    } catch (Exception ignored) {}
                    com.google.gson.JsonObject meta = new com.google.gson.JsonObject();
                    meta.addProperty("serverName", yggServerName);
                    resp.add("meta", meta);
                    // 账号所有角色 → availableProfiles（启动器据此展示角色选择）
                    java.util.List<McSkinStore.Player> accPlayers = McSkinStore.listPlayersByOwner(token.userId);
                    com.google.gson.JsonArray availableProfiles = new com.google.gson.JsonArray();
                    if (accPlayers.isEmpty()) {
                        // 无角色时用 账号名 + 离线 UUID 虚拟角色，保证可登录
                        com.google.gson.JsonObject vp = new com.google.gson.JsonObject();
                        vp.addProperty("id", McSkinStore.offlineUuid(token.userId));
                        vp.addProperty("name", token.userId);
                        vp.add("properties", new com.google.gson.JsonArray());
                        availableProfiles.add(vp);
                    } else {
                        for (McSkinStore.Player ap : accPlayers) {
                            com.google.gson.JsonObject prof = new com.google.gson.JsonObject();
                            prof.addProperty("id", ap.uuid);
                            prof.addProperty("name", ap.name);
                            prof.add("properties", new com.google.gson.JsonArray());
                            availableProfiles.add(prof);
                        }
                    }
                    resp.add("availableProfiles", availableProfiles);
                    // selectedProfile：角色名直登 / 单角色 / 无角色时给出；多角色未直选时省略，让启动器弹角色选择
                    com.google.gson.JsonObject selected = null;
                    if (token.playerName != null) {
                        McSkinStore.Player sp = McSkinStore.getPlayerByName(token.playerName);
                        if (sp != null) {
                            selected = new com.google.gson.JsonObject();
                            selected.addProperty("id", sp.uuid);
                            selected.addProperty("name", sp.name);
                            selected.add("properties", new com.google.gson.JsonArray());
                        }
                    } else if (accPlayers.size() <= 1) {
                        selected = availableProfiles.get(0).getAsJsonObject().deepCopy();
                    }
                    if (selected != null) resp.add("selectedProfile", selected);
                    sendResponse(exchange, 200, resp.toString());
                } else { sendResponse(exchange, 403, "{\"error\":\"ForbiddenOperationException\"}"); }
            } catch (Exception e) { sendResponse(exchange, 400, "{\"error\":\"BadRequestException\"}"); }
            return;
        }
        if ("/yggdrasil/authserver/refresh".equals(path) && "POST".equals(method)) {
            try {
com.google.gson.JsonObject obj = JsonParser.parseString(body).getAsJsonObject();
                String selectedUuid = null;
                if (obj.has("selectedProfile") && obj.get("selectedProfile").isJsonObject()
                        && obj.getAsJsonObject("selectedProfile").has("id")
                        && !obj.getAsJsonObject("selectedProfile").get("id").isJsonNull()) {
                    selectedUuid = obj.getAsJsonObject("selectedProfile").get("id").getAsString();
                }
                McSkinStore.YggToken token = McSkinStore.yggRefresh(obj.get("accessToken").getAsString(),
                        obj.has("clientToken") ? obj.get("clientToken").getAsString() : null, selectedUuid);
                if (token != null) {
                    com.google.gson.JsonObject resp = new com.google.gson.JsonObject();
                    resp.addProperty("accessToken", token.accessToken);
                    resp.addProperty("clientToken", token.clientToken);
                    java.util.List<McSkinStore.Player> accPlayers = McSkinStore.listPlayersByOwner(token.userId);
                    com.google.gson.JsonArray availableProfiles = new com.google.gson.JsonArray();
                    if (accPlayers.isEmpty()) {
                        com.google.gson.JsonObject vp = new com.google.gson.JsonObject();
                        vp.addProperty("id", McSkinStore.offlineUuid(token.userId));
                        vp.addProperty("name", token.userId);
                        vp.add("properties", new com.google.gson.JsonArray());
                        availableProfiles.add(vp);
                    } else {
                        for (McSkinStore.Player ap : accPlayers) {
                            com.google.gson.JsonObject prof = new com.google.gson.JsonObject();
                            prof.addProperty("id", ap.uuid);
                            prof.addProperty("name", ap.name);
                            prof.add("properties", new com.google.gson.JsonArray());
                            availableProfiles.add(prof);
                        }
                    }
                    resp.add("availableProfiles", availableProfiles);
                    com.google.gson.JsonObject selected = null;
                    if (token.playerName != null) {
                        McSkinStore.Player sp = McSkinStore.getPlayerByName(token.playerName);
                        if (sp != null) {
                            selected = new com.google.gson.JsonObject();
                            selected.addProperty("id", sp.uuid);
                            selected.addProperty("name", sp.name);
                            selected.add("properties", new com.google.gson.JsonArray());
                        }
                    } else if (accPlayers.size() <= 1) {
                        selected = availableProfiles.get(0).getAsJsonObject().deepCopy();
                    }
                    if (selected != null) resp.add("selectedProfile", selected);
                    sendResponse(exchange, 200, resp.toString());
                } else { sendResponse(exchange, 403, "{\"error\":\"ForbiddenOperationException\"}"); }
            } catch (Exception e) { sendResponse(exchange, 400, "{\"error\":\"BadRequestException\"}"); }
            return;
        }
        if ("/yggdrasil/authserver/validate".equals(path) && "POST".equals(method)) {
            try {
                com.google.gson.JsonObject obj = JsonParser.parseString(body).getAsJsonObject();
                boolean ok = McSkinStore.yggValidate(obj.get("accessToken").getAsString(),
                        obj.has("clientToken") ? obj.get("clientToken").getAsString() : null);
                sendResponse(exchange, ok ? 200 : 403, ok ? "" : "{\"error\":\"ForbiddenOperationException\"}");
            } catch (Exception e) { sendResponse(exchange, 400, "{\"error\":\"BadRequestException\"}"); }
            return;
        }
        if ("/yggdrasil/authserver/invalidate".equals(path) && "POST".equals(method)) {
            try { McSkinStore.yggInvalidate(JsonParser.parseString(body).getAsJsonObject().get("accessToken").getAsString()); sendResponse(exchange, 200, ""); }
            catch (Exception e) { sendResponse(exchange, 400, "{\"error\":\"BadRequestException\"}"); }
            return;
        }
        if ("/yggdrasil/authserver/signout".equals(path) && "POST".equals(method)) {
            try {
                com.google.gson.JsonObject obj = JsonParser.parseString(body).getAsJsonObject();
                McSkinStore.yggSignout(obj.get("username").getAsString(), obj.get("password").getAsString());
                sendResponse(exchange, 200, "");
            } catch (Exception e) { sendResponse(exchange, 400, "{\"error\":\"BadRequestException\"}"); }
            return;
        }
        if ("/yggdrasil/sessionserver/session/minecraft/join".equals(path) && "POST".equals(method)) {
            try {
                com.google.gson.JsonObject obj = JsonParser.parseString(body).getAsJsonObject();
                // 官方协议里 selectedProfile 是「UUID 字符串」（JoinMinecraftServerRequest.selectedProfile 为 UUID），
                // 老版本我们按对象 {name,id} 解析，导致真实客户端每次 join 都 400，会话从未建立。
                // 这里两种形态都吃：对象取 name（缺失时用 id 反查），字符串按 UUID 反查。
                String serverId = obj.has("serverId") && !obj.get("serverId").isJsonNull()
                        ? obj.get("serverId").getAsString().trim() : null;
                if (serverId == null || serverId.isEmpty()) {
                    sendResponse(exchange, 400, "{\"error\":\"IllegalArgumentException\",\"errorMessage\":\"invalid serverId\"}");
                    return;
                }
                if (!obj.has("selectedProfile") || obj.get("selectedProfile").isJsonNull()) {
                    // 老客户端在多角色情况下可能不发 selectedProfile，此时落到该账号默认角色
                    String fromToken = McSkinStore.resolveTokenPlayerName(obj.get("accessToken"));
                    if (fromToken == null) {
                        sendResponse(exchange, 403, "{\"error\":\"ForbiddenOperationException\",\"errorMessage\":\"Invalid profile\"}");
                        return;
                    }
                    boolean okd = McSkinStore.sessionJoin(fromToken, serverId, null);
                    replyJoinResult(exchange, okd);
                    return;
                }
                String playerName = resolveJoinPlayerName(obj.get("selectedProfile"));
                if (playerName == null) {
                    // 请求格式没问题，只是这个 UUID 不是本服角色 —— 按规范回 403 而不是 400
                    sendResponse(exchange, 403, "{\"error\":\"ForbiddenOperationException\",\"errorMessage\":\"Invalid profile\"}");
                    return;
                }
                boolean ok = McSkinStore.sessionJoin(playerName, serverId,
                        obj.has("ip") && !obj.get("ip").isJsonNull() ? obj.get("ip").getAsString() : null);
                replyJoinResult(exchange, ok);
            } catch (Exception e) {
                sendResponse(exchange, 400, "{\"error\":\"IllegalArgumentException\",\"errorMessage\":\"malformed request\"}");
            }
            return;
        }
        if (path.startsWith("/yggdrasil/sessionserver/session/minecraft/hasJoined")) {
            String query = exchange.getRequestURI().getQuery();
            String playerName = null, serverId = null, ip = null;
            if (query != null) {
                for (String param : query.split("&")) {
                    String[] kv = param.split("=", 2);
                    if (kv.length == 2) {
                        if ("username".equals(kv[0])) playerName = java.net.URLDecoder.decode(kv[1], "UTF-8");
                        else if ("serverId".equals(kv[0])) serverId = kv[1];
                        else if ("ip".equals(kv[0])) ip = kv[1];
                    }
                }
            }
            if (playerName == null || serverId == null) { sendResponse(exchange, 400, ""); return; }
            McSkinStore.Session session = McSkinStore.sessionHasJoined(playerName, serverId, ip);
            if (session != null) {
                String baseUrl = getBaseUrl(exchange);
                com.google.gson.JsonObject profile = McSkinStore.buildYggProfile(playerName, baseUrl);
                if (profile != null) sendResponse(exchange, 200, profile.toString());
                else sendResponse(exchange, 404, "");
            } else {
                // 规范：没有会话时 hasJoined 返回 204 且无消息体
                exchange.getResponseHeaders().remove("Content-Type");
                exchange.sendResponseHeaders(204, -1);
                exchange.close();
            }
            return;
        }
        if (path.startsWith("/yggdrasil/sessionserver/session/minecraft/profile/")) {
            String uuid = path.substring("/yggdrasil/sessionserver/session/minecraft/profile/".length());
            McSkinStore.Player p = McSkinStore.getPlayerByUuid(uuid);
            if (p != null) {
                String baseUrl = getBaseUrl(exchange);
                com.google.gson.JsonObject profile = McSkinStore.buildYggProfile(p.name, baseUrl);
                if (profile != null) sendResponse(exchange, 200, profile.toString());
                else sendResponse(exchange, 404, "");
            } else { sendResponse(exchange, 404, ""); }
            return;
        }
        if ("/yggdrasil/api/profiles/minecraft".equals(path) && "POST".equals(method)) {
            try {
                com.google.gson.JsonArray names = JsonParser.parseString(body).getAsJsonArray();
                com.google.gson.JsonArray result = new com.google.gson.JsonArray();
                for (var n : names) {
                    McSkinStore.Player p = McSkinStore.getPlayerByName(n.getAsString());
                    if (p != null) {
                        com.google.gson.JsonObject profile = new com.google.gson.JsonObject();
                        profile.addProperty("id", p.uuid); profile.addProperty("name", p.name);
                        result.add(profile);
                    }
                }
                sendResponse(exchange, 200, result.toString());
            } catch (Exception e) { sendResponse(exchange, 400, "[]"); }
            return;
        }
        sendResponse(exchange, 404, "{\"error\":\"not found\"}");
    }

    // ==================== Video Storage ====================
    private static synchronized void loadVideoData() {
        try { Files.createDirectories(VIDEO_DIR); } catch (IOException ignored) {}
        if (Files.isRegularFile(VIDEO_DATA_FILE)) {
            try {
                var arr = JsonParser.parseString(Files.readString(VIDEO_DATA_FILE)).getAsJsonArray();
                videoList.clear();
                for (var e : arr) videoList.add(e.getAsJsonObject());
            } catch (Exception e) { XingyueBot.LOGGER.warn("Failed to load videos.json: {}", e.getMessage()); }
        }
    }
    private static synchronized void saveVideoData() {
        try {
            Files.createDirectories(VIDEO_DIR);
            ImageHostStore.writeFileAtomic(VIDEO_DATA_FILE, GSON.toJson(videoList));
        } catch (IOException e) { XingyueBot.LOGGER.warn("Failed to save videos.json: {}", e.getMessage()); }
    }
    private static synchronized JsonObject addVideo(String name, String filename, String uploader, long size) {
        JsonObject v = new JsonObject();
        v.addProperty("name", name); v.addProperty("filename", filename);
        v.addProperty("uploader", uploader); v.addProperty("size", size);
        v.addProperty("time", System.currentTimeMillis());
        videoList.add(0, v); saveVideoData(); return v;
    }
    private static synchronized boolean removeVideo(String filename) {
        boolean removed = videoList.removeIf(v -> filename.equals(v.get("filename").getAsString()));
        if (removed) { saveVideoData(); try { Files.deleteIfExists(VIDEO_DIR.resolve(filename)); } catch (IOException ignored) {} }
        return removed;
    }
    private static synchronized List<JsonObject> listVideos() { return new ArrayList<>(videoList); }

    private void sendJson(HttpExchange exchange, String json) throws IOException {
        exchange.getResponseHeaders().add("Content-Type", "application/json; charset=utf-8");
        sendResponse(exchange, 200, json);
    }
}
