package com.xingyuebot.web;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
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
import java.awt.image.BufferedImage;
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
            if (XingyueBot.LOGGER.isDebugEnabled() || true) {
                XingyueBot.LOGGER.info("QBot callback response: status={} body={} elapsedMs={}", result.statusCode, result.body == null ? "<empty>" : result.body, System.currentTimeMillis() - startTime);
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

        // Public paths that don't require authentication
        java.util.Set<String> publicPaths = java.util.Set.of(
            "/login", "/landing", "/check-email", "/send-code",
            "/register", "/reset-password", "/bg-image", "/motd-ping",
            "/config", "/changeusername", "/favicon",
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
            "/online"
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
                case "/login" -> handleLogin(readBody(exchange));
                case "/status" -> handleStatus(exchange);
                case "/config" -> {
                    if ("GET".equals(method)) yield handleGetConfig();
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
                case "/changeusername" -> handleChangeUsername(readBody(exchange));
                case "/landing" -> {
                    if ("GET".equals(method)) yield handleGetLanding();
                    else if ("PUT".equals(method)) { String r = requireAdmin.apply(null); if (r != null) yield r; yield handleSaveLanding(readBody(exchange)); }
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
                case "/image-host/tg-config" -> handleImageHostTgConfig(exchange, method);
                case "/image-host/test-tg" -> handleImageHostTestTg(exchange, method);
                // 图床文件夹
                case "/image-host/folders" -> handleImageHostFolders(exchange, method);
                case "/image-host/folder" -> handleImageHostFolder(exchange, method);
                case "/image-host/register" -> handleImageHostRegister(exchange, method);
                case "/video-host/upload" -> { String r = requireVideoAdmin.apply(null); if (r != null) yield r; yield handleVideoHostUpload(exchange, method); }
                case "/video-host/register" -> handleVideoHostRegister(exchange, method);
                case "/video-host/tg-info" -> handleVideoHostTgInfo(exchange, method);
                case "/video-host/list" -> handleVideoHostList(exchange, method);
                case "/video-host/delete" -> { String r = requireVideoAdmin.apply(null); if (r != null) yield r; yield handleVideoHostDelete(exchange, method); }
                case "/video-host/rename" -> { String r = requireVideoAdmin.apply(null); if (r != null) yield r; yield handleVideoHostRename(exchange, method); }
                case "/online" -> handleOnline();
                case "/version" -> "{\"version\":\"2026.08-fl\"}";
                default -> "{\"error\":\"unknown endpoint\"}";
            };
            // API 响应一律禁缓存，避免浏览器拿到过期数据
            exchange.getResponseHeaders().add("Cache-Control", "no-store");
            sendResponse(exchange, 200, response);
        } catch (Exception e) {
            try {
                sendResponse(exchange, 500, "{\"error\":\"" + e.getMessage().replace("\"", "\\\"") + "\"}");
            } catch (Exception ignored) {}
        }
    }

    private String handleLogin(String body) {
        JsonObject json = JsonParser.parseString(body).getAsJsonObject();
        String username = json.get("username").getAsString();
        String password = json.get("password").getAsString();
        String token = auth.login(username, password);
        if (token != null) {
            JsonObject resp = new JsonObject();
            resp.addProperty("token", token);
            resp.addProperty("username", username);
        resp.addProperty("admin", auth.isAdmin(username));
        resp.addProperty("role", auth.getUserRoles(username));
            onlineUsers.put(username, System.currentTimeMillis());
            return resp.toString();
        }
        if (!auth.userExists(username)) {
            return "{\"error\":\"账号不存在，请先注册\"}";
        }
        return "{\"error\":\"密码错误\"}";
    }

    private String handleGetUsers() {
        JsonArray arr = new JsonArray();
        for (var entry : auth.getAllUsers().entrySet()) {
            JsonObject u = new JsonObject();
            u.addProperty("username", entry.getKey());
            u.addProperty("role", entry.getValue().role);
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
        JsonObject json = JsonParser.parseString(body).getAsJsonObject();
        String username = json.get("username").getAsString();
        if (auth.removeUser(username)) {
            return "{\"ok\":true}";
        }
        return "{\"error\":\"cannot remove admin or user not found\"}";
    }

    private String handleUpdateUser(String body) {
        try {
            JsonObject json = JsonParser.parseString(body).getAsJsonObject();
            String username = json.get("username").getAsString();
            String role = json.get("role").getAsString();
            XingyueBot.LOGGER.info("Updating user role: {} -> {}", username, role);
            if (auth.updateUserRole(username, role)) {
                return "{\"ok\":true}";
            }
            // Debug: check if user exists
            boolean exists = auth.userExists(username);
            String currentRole = auth.getUser(username) != null ? auth.getUser(username).role : "null";
            XingyueBot.LOGGER.warn("updateUserRole failed: exists={}, role={}", exists, currentRole);
            return "{\"error\":\"cannot update admin or user not found\"}";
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

    private String handleChangeUsername(String body) {
        try {
            JsonObject json = JsonParser.parseString(body).getAsJsonObject();
            String oldUsername = json.get("oldUsername").getAsString();
            String newUsername = json.get("newUsername").getAsString();
            if (newUsername.isEmpty()) return "{\"error\":\"new username cannot be empty\"}";
            if (auth.changeUsername(oldUsername, newUsername)) {
                return "{\"ok\":true}";
            }
            return "{\"error\":\"cannot change username\"}";
        } catch (Exception e) {
            return "{\"error\":\"" + e.getMessage().replace("\"", "'") + "\"}";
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

    private String handleGetConfig() {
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
        cfg.addProperty("serverName", Config.serverName);
        cfg.addProperty("motdCardTitle", Config.motdCardTitle);
        cfg.addProperty("commandPrefix", Config.commandPrefix);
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
        cfg.addProperty("aiProvidersData", AiProvidersStore.load());
        cfg.addProperty("botMemberOpenId", XingyueBot.botClient != null ? XingyueBot.botClient.getBotMemberOpenId() : "");
        cfg.addProperty("qqBotMemberId", Config.qqBotMemberId);
        cfg.addProperty("smtpProvider", Config.smtpProvider);
        cfg.addProperty("smtpEmail", Config.smtpEmail);
        cfg.addProperty("smtpAuthCode", maskSecret(Config.smtpAuthCode));
        cfg.addProperty("smtpSenderName", Config.smtpSenderName);
        cfg.addProperty("smtpSubject", Config.smtpSubject);
        cfg.addProperty("botMode", Config.botMode);
        cfg.addProperty("qbotWebhookEnabled", Config.qbotWebhookEnabled);
        cfg.addProperty("qbotCallbackPath", Config.qbotCallbackPath);
        cfg.addProperty("napcatqqWsUrl", Config.napcatqqWsUrl);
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
        cfg.addProperty("rconEnabled", Config.rconEnabled);
        cfg.addProperty("rconHost", Config.rconHost);
        cfg.addProperty("rconPort", Config.rconPort);
        cfg.addProperty("rconPassword", Config.rconPassword == null || Config.rconPassword.isEmpty() ? "" : "********");
        cfg.addProperty("rconLogPath", Config.rconLogPath);
        cfg.addProperty("rconCoinAddCmd", Config.rconCoinAddCmd);
        cfg.addProperty("rconEventToQQ", Config.rconEventToQQ);
        cfg.addProperty("rconTargetGroups", Config.rconTargetGroups);
        cfg.addProperty("forceBindEnabled", Config.forceBindEnabled);
        cfg.addProperty("sslEnabled", Config.sslEnabled);
        cfg.addProperty("sslCertPem", Config.sslCertPem);
        cfg.addProperty("sslKeyPem", Config.sslKeyPem == null || Config.sslKeyPem.isEmpty() ? "" : "********");
        return cfg.toString();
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
        if (json.has("serverName")) Config.serverName = json.get("serverName").getAsString();
        if (json.has("motdCardTitle")) Config.motdCardTitle = json.get("motdCardTitle").getAsString();
        if (json.has("commandPrefix")) Config.commandPrefix = json.get("commandPrefix").getAsString();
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
        if (json.has("aiProvidersData")) AiProvidersStore.save(json.get("aiProvidersData").getAsString());
        if (json.has("qqBotMemberId")) Config.qqBotMemberId = json.get("qqBotMemberId").getAsString();
        if (json.has("smtpProvider")) Config.smtpProvider = json.get("smtpProvider").getAsString();
        if (json.has("smtpEmail")) Config.smtpEmail = json.get("smtpEmail").getAsString();
        if (json.has("smtpAuthCode") && !json.get("smtpAuthCode").getAsString().contains("****")) {
            Config.smtpAuthCode = json.get("smtpAuthCode").getAsString();
        }
        if (json.has("smtpSenderName")) Config.smtpSenderName = json.get("smtpSenderName").getAsString();
        if (json.has("smtpSubject")) Config.smtpSubject = json.get("smtpSubject").getAsString();
        if (json.has("botMode")) Config.botMode = json.get("botMode").getAsString();
        if (json.has("qbotWebhookEnabled")) Config.qbotWebhookEnabled = json.get("qbotWebhookEnabled").getAsBoolean();
        if (json.has("qbotCallbackPath")) Config.qbotCallbackPath = json.get("qbotCallbackPath").getAsString();
        if (json.has("napcatqqWsUrl")) Config.napcatqqWsUrl = json.get("napcatqqWsUrl").getAsString();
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
        return o;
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
        return loadLandingJson();
    }

    private String handleSaveLanding(String body) {
        saveLandingJson(body);
        return "{\"ok\":true}";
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

        cleanExpiredCodes();
        // Remove any existing codes for this email
        verifyCodes.values().removeIf(c -> c.email.equals(email));

        String code = generateCode();
        long expireAt = System.currentTimeMillis() + CODE_EXPIRE_MS;
        verifyCodes.put(email, new CodeInfo(email, code, expireAt));

        XingyueBot.LOGGER.info("Verification code for {}: {} (expires in 5 min)", email, code);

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
            XingyueBot.LOGGER.warn("SMTP not configured, verification code for {}: {}", email, code);
        }

        JsonObject resp = new JsonObject();
        resp.addProperty("ok", true);
        if (emailSent) {
            resp.addProperty("message", "验证码已发送到 " + email);
        } else {
            resp.addProperty("message", "验证码已记录（SMTP未配置，请联系管理员）");
            // devCode for testing when no SMTP is configured
            resp.addProperty("devCode", code);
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

    private String handleRegister(String body) {
        JsonObject json = JsonParser.parseString(body).getAsJsonObject();
        String email = json.get("email").getAsString();
        String password = json.get("password").getAsString();
        String code = json.get("code").getAsString();

        if (email == null || password == null || code == null) {
            return "{\"ok\":false,\"error\":\"参数不完整\"}";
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
        if (!auth.userExists(email)) {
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

        // Verify old password
        String loginCheck = auth.login(username, oldPassword);
        if (loginCheck == null) {
            return "{\"ok\":false,\"error\":\"当前密码错误\"}";
        }

        auth.changePassword(username, newPassword);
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
            exchange.getResponseHeaders().add("Content-Type", "image/png");
            exchange.getResponseHeaders().add("Cache-Control", "no-cache, must-revalidate");
            sendBinaryResponse(exchange, 200, bytes, "image/png");
        } else {
            // Return a 1x1 transparent PNG as fallback
            String fallback = "data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg==";
            byte[] fallbackBytes = Base64.getDecoder().decode(fallback.substring(fallback.indexOf(",") + 1));
            exchange.getResponseHeaders().add("Content-Type", "image/png");
            sendBinaryResponse(exchange, 200, fallbackBytes, "image/png");
        }
    }

    public static String pingMotdServer(String address) {
        try {
            String host = address;
            int port = 25565;
            if (address.contains(":")) {
                host = address.split(":")[0];
                port = Integer.parseInt(address.split(":")[1]);
            }

            try (Socket socket = new Socket()) {
                socket.connect(new InetSocketAddress(host, port), 5000);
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
            return "{\"online\":false,\"error\":\"" + e.getMessage().replace("\"", "\\\"") + "\"}";
        }
    }

    private String handleMotdPing(String body) {
        JsonObject json = JsonParser.parseString(body).getAsJsonObject();
        String address = json.get("address").getAsString();
        return pingMotdServer(address);
    }

    private static String parseMotdComponent(Object comp) {
        if (comp instanceof com.google.gson.JsonObject obj) {
            StringBuilder sb = new StringBuilder();
            // Text
            if (obj.has("text")) {
                String text = obj.get("text").getAsString();
                String color = obj.has("color") ? obj.get("color").getAsString() : null;
                boolean bold = obj.has("bold") && obj.get("bold").getAsBoolean();
                if (color != null) {
                    if (color.startsWith("#")) {
                        sb.append("<span style=\"color:").append(color).append("\">");
                    } else {
                        sb.append("<span style=\"color:").append(mcColorToHex(color)).append("\">");
                    }
                } else {
                    sb.append("<span>");
                }
                if (bold) sb.append("<b>");
                sb.append(escapeHtml(text).replace("\n", "<br>"));
                if (bold) sb.append("</b>");
                sb.append("</span>");
            }
            // Extra (sibling components)
            if (obj.has("extra")) {
                for (var e : obj.getAsJsonArray("extra")) {
                    sb.append(parseMotdComponent(e));
                }
            }
            return sb.toString();
        } else if (comp instanceof com.google.gson.JsonPrimitive jsonPrim) {
            String text = jsonPrim.getAsString();
            return "<span>" + escapeHtml(text).replace("\n", "<br>") + "</span>";
        }
        return "";
    }

    private static String mcColorToHex(String name) {
        return switch (name) {
            case "black" -> "#000000"; case "dark_blue" -> "#0000AA"; case "dark_green" -> "#00AA00";
            case "dark_aqua" -> "#00AAAA"; case "dark_red" -> "#AA0000"; case "dark_purple" -> "#AA00AA";
            case "gold" -> "#FFAA00"; case "gray" -> "#AAAAAA"; case "dark_gray" -> "#555555";
            case "blue" -> "#5555FF"; case "green" -> "#55FF55"; case "aqua" -> "#55FFFF";
            case "red" -> "#FF5555"; case "light_purple" -> "#FF55FF"; case "yellow" -> "#FFFF55";
            case "white" -> "#FFFFFF"; default -> "#AAAAAA";
        };
    }

    private static String escapeHtml(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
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
        // 只处理 /blog 精确路径，/blog-image/ 等交给 handleStatic
        if (!path.equals("/blog") && !path.equals("/blog/")) {
            handleStatic(exchange);
            return;
        }
        InputStream is = getClass().getResourceAsStream("/assets/xingyuebot/web/blog.html");
        if (is != null) {
            byte[] bytes = is.readAllBytes();
            String content = new String(bytes, StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "text/html; charset=utf-8");
            sendResponse(exchange, 200, content);
        } else {
            sendResponse(exchange, 404, "Not Found");
        }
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
            exchange.getResponseHeaders().add("Content-Type", "text/html; charset=utf-8");
            sendResponse(exchange, 200, content);
        } else {
            sendResponse(exchange, 404, "Not Found");
        }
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
            exchange.getResponseHeaders().add("Content-Type", "text/html; charset=utf-8");
            exchange.getResponseHeaders().add("Cache-Control", "no-cache, no-store, must-revalidate");
            sendResponse(exchange, 200, content);
        } else {
            sendResponse(exchange, 404, "Not Found");
        }
    }

    /** /s/ context 路由 → handleSharePage */
    private void handleSharePageCtx(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getPath();
        String method = exchange.getRequestMethod();
        try {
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
            if (se.passwordHash != null && (pwd == null || !FileLibraryStore.sha256Hex(pwd).equals(se.passwordHash))) {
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
            if (needPwd && (pwd == null || !FileLibraryStore.sha256Hex(pwd).equals(se.passwordHash))) {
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
                              .append(Files.size(p)).append(",\"type\":\"local\"}");
                        }
                    }
                }
            } catch (Exception ignored) {}
            List<FileLibraryStore.TgEntry> tgs = FileLibraryStore.listTgEntries(requestedPath);
            for (FileLibraryStore.TgEntry te : tgs) {
                if (!first) sb.append(',');
                first = false;
                sb.append("{\"name\":\"").append(FileLibraryStore.escPublic(te.name)).append("\",\"size\":")
                  .append(te.size).append(",\"type\":\"tg\",\"url\":\"").append(workerBase).append("/f/").append(te.tgId).append("\"}");
            }
            sb.append("]}");
            sendResponse(exchange, 200, sb.toString());
            return;
        }

        // /s/{id} → 服务分享页面 HTML
        InputStream is = getClass().getResourceAsStream("/assets/xingyuebot/web/share.html");
        if (is != null) {
            byte[] bytes = is.readAllBytes();
            String content = new String(bytes, StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "text/html; charset=utf-8");
            exchange.getResponseHeaders().add("Cache-Control", "no-cache, no-store, must-revalidate");
            sendResponse(exchange, 200, content);
        } else {
            sendResponse(exchange, 404, "Not Found");
        }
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
            exchange.getResponseHeaders().add("Content-Type", "text/html; charset=utf-8");
            sendResponse(exchange, 200, content);
        } else {
            sendResponse(exchange, 404, "Not Found");
        }
    }

    private void handleBlogImage(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getPath();
        String relativePath = path.startsWith("/blog-image/") ? path.substring("/blog-image/".length()) : path;
        if (relativePath.contains("..") || relativePath.isEmpty()) { send404(exchange); return; }
        Path imgFile = BlogStore.BLOG_DIR.resolve(relativePath);
        if (!Files.exists(imgFile) || !Files.isRegularFile(imgFile)) {
            if (!relativePath.contains("/images/")) {
                int slashIdx = relativePath.indexOf('/');
                if (slashIdx > 0) {
                    String username = relativePath.substring(0, slashIdx);
                    String filename = relativePath.substring(slashIdx + 1);
                    Path altPath = BlogStore.BLOG_DIR.resolve(username).resolve("images").resolve(filename);
                    if (Files.exists(altPath) && Files.isRegularFile(altPath)) imgFile = altPath;
                }
            } else {
                String altPath = relativePath.replace("/images/", "/");
                Path altFile = BlogStore.BLOG_DIR.resolve(altPath);
                if (Files.exists(altFile) && Files.isRegularFile(altFile)) imgFile = altFile;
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
        Path imgFile = AVATAR_DIR.resolve(fileName);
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

        String resourcePath = "/assets/xingyuebot/web" + path;
        InputStream is = getClass().getResourceAsStream(resourcePath);

        if (is == null) {
            is = getClass().getResourceAsStream("/assets/xingyuebot/web/index.html");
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

                if (contentType.startsWith("image/")) {
                    String etag = '"' + Integer.toHexString(java.util.Arrays.hashCode(bytes)) + '"';
                    if (etag.equals(exchange.getRequestHeaders().getFirst("If-None-Match"))) {
                        exchange.getResponseHeaders().add("ETag", etag);
                        exchange.getResponseHeaders().add("Cache-Control", "public, max-age=300");
                        exchange.sendResponseHeaders(304, -1);
                        exchange.close();
                        return;
                    }
                    exchange.getResponseHeaders().add("Content-Type", contentType);
                    exchange.getResponseHeaders().add("Cache-Control", "public, max-age=300");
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
        String title = null, desc = null, site = null, keywords = null;
        try {
            JsonObject landing = JsonParser.parseString(loadLandingJson()).getAsJsonObject();
            if (landing.has("pageTitle") && !landing.get("pageTitle").getAsString().isEmpty()) title = landing.get("pageTitle").getAsString();
            if ((title == null || title.isEmpty()) && landing.has("title")) title = landing.get("title").getAsString();
            if (landing.has("metaDescription")) desc = landing.get("metaDescription").getAsString();
            if ((desc == null || desc.isEmpty()) && landing.has("heroSub")) desc = landing.get("heroSub").getAsString().replaceAll("<[^>]+>", "");
            if (landing.has("adminTitle") && !landing.get("adminTitle").getAsString().isEmpty()) site = landing.get("adminTitle").getAsString();
            else if (landing.has("title")) site = landing.get("title").getAsString();
            if (landing.has("keywords")) keywords = landing.get("keywords").getAsString();
        } catch (Exception ignored) {}
        if (baseUrl == null) baseUrl = "";
        // 1) <title>
        if (title != null && !title.isEmpty()) {
            java.util.regex.Matcher mt = java.util.regex.Pattern.compile("(?is)<title[^>]*>.*?</title>").matcher(content);
            if (mt.find()) content = mt.replaceFirst(java.util.regex.Matcher.quoteReplacement("<title>" + escapeHtml(title) + "</title>"));
        }
        // 2) meta description
        if (desc != null && !desc.isEmpty()) {
            String meta = "<meta name=\"description\" content=\"" + escapeHtml(desc) + "\">";
            java.util.regex.Matcher m = java.util.regex.Pattern.compile("(?is)<meta\\s+name=[\"']description[\"']\\s+content=[\"'][^\"']*[\"']\\s*/?>").matcher(content);
            if (m.find()) content = m.replaceFirst(java.util.regex.Matcher.quoteReplacement(meta));
            else content = injectInHead(content, meta);
        }
        // 2b) meta keywords
        if (keywords != null && !keywords.isEmpty()) {
            String kwMeta = "<meta name=\"keywords\" content=\"" + escapeHtml(keywords) + "\">";
            java.util.regex.Matcher mk = java.util.regex.Pattern.compile("(?is)<meta\\s+name=[\"']keywords[\"']\\s+content=[\"'][^\"']*[\"']\\s*/?>").matcher(content);
            if (mk.find()) content = mk.replaceFirst(java.util.regex.Matcher.quoteReplacement(kwMeta));
            else content = injectInHead(content, kwMeta);
        }
        // 3) og 标签（各自按是否已存在判断，避免重复注入）
        StringBuilder og = new StringBuilder();
        boolean anyOg = false;
        if (!content.contains("property=\"og:url\"")) {
            String ogUrl = baseUrl.isEmpty() ? "/" : baseUrl + "/";
            og.append("\n<meta property=\"og:url\" content=\"").append(escapeHtml(ogUrl)).append("\">");
            anyOg = true;
        }
        if (!content.contains("property=\"og:title\"") && title != null && !title.isEmpty()) {
            og.append("\n<meta property=\"og:title\" content=\"").append(escapeHtml(title)).append("\">");
            anyOg = true;
        }
        if (!content.contains("property=\"og:site_name\"") && site != null && !site.isEmpty()) {
            og.append("\n<meta property=\"og:site_name\" content=\"").append(escapeHtml(site)).append("\">");
            anyOg = true;
        }
        if (!content.contains("property=\"og:description\"") && desc != null && !desc.isEmpty()) {
            og.append("\n<meta property=\"og:description\" content=\"").append(escapeHtml(desc)).append("\">");
            anyOg = true;
        }
        if (!content.contains("property=\"og:image\"")) {
            og.append("\n<meta property=\"og:image\" content=\"").append(escapeHtml(baseUrl.isEmpty() ? "/favicon" : baseUrl + "/favicon")).append("\">");
            anyOg = true;
        }
        if (anyOg) content = injectInHead(content, og.toString());
        // 5) application-name meta（必应 / 浏览器标签等识别站点名，避免直接显示裸域名）
        if (site != null && !site.isEmpty() && !content.contains("name=\"application-name\"")) {
            content = injectInHead(content, "\n<meta name=\"application-name\" content=\"" + escapeHtml(site) + "\">");
        }
        // 6) JSON-LD 结构化数据（提升必应等搜索引擎对站点名 / 图标的识别）
        if (title != null && !title.isEmpty() && !content.contains("application/ld+json")) {
            String jsonLd = "\n<script type=\"application/ld+json\">{\"@context\":\"https://schema.org\",\"@type\":\"WebSite\",\"name\":\""
                    + jsonEsc(title) + "\",\"description\":\"" + jsonEsc(desc == null ? "" : desc)
                    + "\",\"image\":\"" + jsonEsc(baseUrl.isEmpty() ? "/favicon" : baseUrl + "/favicon") + "\"}</script>";
            content = injectInHead(content, jsonLd);
        }
        return content;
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

    private String readBody(HttpExchange exchange) throws IOException {
        return new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
    }

    // ==================== 文件库 ====================

    private void handleFileLibraryApi(HttpExchange exchange, String path, String method) throws IOException {
        XingyueBot.LOGGER.info("FileLibrary API: {} {} path={}", method, exchange.getRequestURI(), path);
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
                    || writePath.equals("/file-library/tg-info");
            if (!readOnly) { sendResponse(exchange, 403, "{\"error\":\"无权限，仅管理员可执行写操作\"}"); return; }
        }
        try {
            switch (path) {
                case "/file-library/list" -> {
                    if (!"GET".equals(method)) { sendResponse(exchange, 405, "{\"error\":\"method not allowed\"}"); return; }
                    java.util.Map<String, String> q = parseQuery(exchange);
                    String relPath = q.getOrDefault("path", "");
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
                    sendResponse(exchange, 200, resp.toString());
                }
                case "/file-library/register-tg" -> {
                    if (!"POST".equals(method)) { sendResponse(exchange, 405, "{\"error\":\"method not allowed\"}"); return; }
                    try {
                        JsonObject json = JsonParser.parseString(readBody(exchange)).getAsJsonObject();
                        String relPath = json.has("path") && !json.get("path").isJsonNull() ? json.get("path").getAsString() : "";
                        String name = json.get("name").getAsString();
                        long size = json.has("size") ? json.get("size").getAsLong() : 0;
                        if (name.isEmpty() || size <= 0 || size > 900L * 1024 * 1024) { sendResponse(exchange, 400, "{\"error\":\"参数不合法\"}"); return; }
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
                            tgId = ImageHostStore.writeTgManifestChunks(name, mime, size, outChunks, msgIds);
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
                case "/file-library/download", "/file-library/raw" -> {
                    if (!"GET".equals(method) && !"HEAD".equals(method)) { sendResponse(exchange, 405, "{\"error\":\"method not allowed\"}"); return; }
                    java.util.Map<String, String> q = parseQuery(exchange);
                    String relPath = q.getOrDefault("path", "");
                    String name = q.get("name");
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
                    String folderPath = json.has("path") && !json.get("path").isJsonNull() ? json.get("path").getAsString() : "";
                    String shareName = json.has("name") && !json.get("name").isJsonNull() ? json.get("name").getAsString() : folderPath.isEmpty() ? "根目录" : folderPath;
                    String password = json.has("password") && !json.get("password").isJsonNull() && !json.get("password").getAsString().isEmpty() ? json.get("password").getAsString() : null;
                    long expireDays = json.has("expireDays") ? json.get("expireDays").getAsLong() : 7;
                    FileLibraryStore.ShareEntry se = FileLibraryStore.createShare(folderPath, shareName, password, expireDays, username);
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
                        sb.append("{\"id\":\"").append(se.id).append("\",\"folderPath\":\"").append(FileLibraryStore.escPublic(se.folderPath))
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

    private String handleBlogPosts(HttpExchange exchange, String method) throws IOException {
        if (!"GET".equals(method)) return "{\"error\":\"method not allowed\"}";
        // 支持分页参数: ?page=1&pageSize=10
        String query = exchange.getRequestURI().getQuery();
        int page = 1, pageSize = 10;
        if (query != null) {
            for (String param : query.split("&")) {
                String[] kv = param.split("=", 2);
                if (kv.length != 2) continue;
                try {
                    if ("page".equals(kv[0])) page = Integer.parseInt(kv[1]);
                    if ("pageSize".equals(kv[0])) pageSize = Integer.parseInt(kv[1]);
                } catch (NumberFormatException ignored) {}
            }
        }
        BlogStore.PageResult pr = BlogStore.getPostsPage(BlogStore.getAllPosts(), page, pageSize);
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
            // 增加浏览量
            BlogStore.incrementView(id);
            p = BlogStore.getPost(id);
            return postToJson(p, true).toString();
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
            p.thumbnail = json.has("thumbnail") ? json.get("thumbnail").getAsString() : "";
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
        else if (!month.isEmpty()) result = BlogStore.getPostsByMonth(month);
        else result = BlogStore.getAllPosts();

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
        Map<String, Integer> months = BlogStore.getArchiveMonths();
        JsonArray arr = new JsonArray();
        for (var entry : months.entrySet()) {
            JsonObject obj = new JsonObject();
            obj.addProperty("month", entry.getKey());
            obj.addProperty("count", entry.getValue());
            arr.add(obj);
        }
        JsonObject resp = new JsonObject();
        resp.add("archive", arr);
        return resp.toString();
    }

    // ==================== 博客评论 ====================

    private String handleBlogComments(HttpExchange exchange, String method) throws IOException {
        if ("GET".equals(method)) {
            String query = exchange.getRequestURI().getQuery();
            int postId = 0;
            if (query != null && query.startsWith("postId=")) {
                try { postId = Integer.parseInt(query.substring(7)); } catch (NumberFormatException ignored) {}
            }
            if (postId <= 0) return "{\"error\":\"invalid postId\"}";
            List<BlogStore.BlogComment> list = BlogStore.getComments(postId);
            JsonArray arr = new JsonArray();
            for (BlogStore.BlogComment c : list) {
                JsonObject obj = new JsonObject();
                obj.addProperty("id", c.id);
                obj.addProperty("postId", c.postId);
                obj.addProperty("author", c.author);
                // 评论者昵称和头像
                AuthManager.UserInfo commentUser = auth.getUser(c.author);
                if (commentUser != null) {
                    obj.addProperty("authorNickname", commentUser.nickname != null && !commentUser.nickname.isEmpty() ? commentUser.nickname : c.author);
                    obj.addProperty("authorAvatar", commentUser.avatar != null ? commentUser.avatar : "");
                } else {
                    obj.addProperty("authorNickname", c.author);
                    obj.addProperty("authorAvatar", "");
                }
                obj.addProperty("content", c.content);
                obj.addProperty("createdAt", c.createdAt);
                obj.addProperty("likes", c.likes);
                arr.add(obj);
            }
            JsonObject resp = new JsonObject();
            resp.add("comments", arr);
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
            String content = json.get("content").getAsString().trim();
            if (content.isEmpty()) return "{\"error\":\"content is empty\"}";
            BlogStore.BlogComment c = BlogStore.addComment(postId, username, content);
            if (c == null) return "{\"error\":\"post not found\"}";
            // 发送通知给文章作者
            String postOwner = BlogStore.getPostOwner(postId);
            String postTitle = BlogStore.getPostTitle(postId);
            String preview = content.length() > 50 ? content.substring(0, 50) + "..." : content;
            BlogStore.addNotification("comment", postId, c.id, username, "评论了文章《" + postTitle + "》: " + preview, postOwner);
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
            if (BlogStore.likeComment(commentId, username)) return "{\"ok\":true}";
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
                return "{\"ok\":true}";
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
                    resp.addProperty("role", user.role);
                }
            }
            return resp.toString();
        } else if ("POST".equals(method)) {
            // POST: 更新资料 — 需要登录
            if (username == null) return "{\"error\":\"unauthorized\"}";
            String body = readBody(exchange);
            JsonObject json = JsonParser.parseString(body).getAsJsonObject();
            String nickname = json.has("nickname") ? json.get("nickname").getAsString() : "";
            String signature = json.has("signature") ? json.get("signature").getAsString() : "";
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
        // 验证密码
        String loginCheck = auth.login(username, password);
        if (loginCheck == null) return "{\"error\":\"密码错误\"}";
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
        if (imageBytes.length > 10 * 1024 * 1024) return "{\"error\":\"图片超过10MB限制\"}";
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

                // 构建 multipart/form-data body
                String boundary = "----XingyueBot" + System.currentTimeMillis();
                String safeName = fileName.replaceAll("[^a-zA-Z0-9._\\-\\u4e00-\\u9fa5]", "_");
                if (safeName.isEmpty()) safeName = "file";
                java.io.ByteArrayOutputStream baos = new java.io.ByteArrayOutputStream();
                baos.write(("--" + boundary + "\r\n").getBytes(StandardCharsets.UTF_8));
                baos.write(("Content-Disposition: form-data; name=\"file\"; filename=\"" + safeName + "\"\r\n").getBytes(StandardCharsets.UTF_8));
                baos.write(("Content-Type: " + mime + "\r\n\r\n").getBytes(StandardCharsets.UTF_8));
                baos.write(imageBytes);
                baos.write(("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));

                java.net.http.HttpRequest tgReq = java.net.http.HttpRequest.newBuilder()
                        .uri(java.net.URI.create(workerUrl + "/upload"))
                        .timeout(java.time.Duration.ofSeconds(120))
                        .header("X-Store-Key", tgCfg.storeKey)
                        .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                        .POST(java.net.http.HttpRequest.BodyPublishers.ofByteArray(baos.toByteArray()))
                        .build();

                java.net.http.HttpResponse<String> tgResp = java.net.http.HttpClient.newHttpClient()
                        .send(tgReq, java.net.http.HttpResponse.BodyHandlers.ofString());
                JsonObject tgResult = JsonParser.parseString(tgResp.body()).getAsJsonObject();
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
        JsonArray arr = new JsonArray();
        for (ImageHostStore.ImageEntry img : list) {
            JsonObject obj = new JsonObject();
            obj.addProperty("id", img.id);
            obj.addProperty("name", img.name);
            obj.addProperty("filename", img.filename);
            obj.addProperty("uploader", img.uploader);
            obj.addProperty("time", img.time);
            obj.addProperty("size", img.size);
            obj.addProperty("storage", img.storage);
            obj.addProperty("scope", img.scope);
            obj.addProperty("folder", img.folder == null ? "" : img.folder);
            obj.addProperty("url", imageUrl(img));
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
        String id = json.get("id").getAsString();
        if (ImageHostStore.delete(id, username, auth.isAdmin(username))) return "{\"ok\":true}";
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

    /** 容量配置读写（GET 读，POST 写，仅 admin） */
    private String handleImageHostQuota(HttpExchange exchange, String method) throws IOException {
        String token = exchange.getRequestHeaders().getFirst("X-Auth-Token");
        if (token == null || !auth.validateToken(token)) return "{\"error\":\"unauthorized\"}";
        String username = auth.getUsernameByToken(token);
        if (username == null || !auth.isAdmin(username)) return "{\"error\":\"forbidden\"}";
        if ("GET".equals(method)) {
            ImageHostStore.QuotaConfig q = ImageHostStore.getQuotaConfig();
            JsonObject resp = new JsonObject();
            resp.addProperty("publicTotalLimit", q.publicTotalLimit);
            resp.addProperty("videoPublicTotalLimit", q.videoPublicTotalLimit);
            resp.addProperty("userQuota", q.userQuota);
            resp.addProperty("adminQuota", q.adminQuota);
            resp.addProperty("fileLibraryQuota", q.fileLibraryQuota);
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
            ImageHostStore.QuotaConfig q = new ImageHostStore.QuotaConfig();
            q.publicTotalLimit = parseBytes(json, "publicTotalLimit", q.publicTotalLimit);
            q.videoPublicTotalLimit = parseBytes(json, "videoPublicTotalLimit", q.videoPublicTotalLimit);
            q.userQuota = parseBytes(json, "userQuota", q.userQuota);
            q.adminQuota = parseBytes(json, "adminQuota", q.adminQuota);
            q.fileLibraryQuota = parseBytes(json, "fileLibraryQuota", q.fileLibraryQuota);
            ImageHostStore.updateQuotaConfig(q);
            return "{\"ok\":true}";
        }
        return "{\"error\":\"method not allowed\"}";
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
        if ("GET".equals(method)) {
            List<ImageHostStore.FolderEntry> list = ImageHostStore.listFolders(username, scope, auth.isAdmin(username));
            JsonArray arr = new JsonArray();
            for (ImageHostStore.FolderEntry f : list) {
                JsonObject obj = new JsonObject();
                obj.addProperty("id", f.id);
                obj.addProperty("name", f.name);
                obj.addProperty("owner", f.owner);
                obj.addProperty("scope", f.scope);
                obj.addProperty("createdAt", f.createdAt);
                // 文件夹内图片数
                int count = ImageHostStore.list(username, scope, f.id).size();
                obj.addProperty("count", count);
                arr.add(obj);
            }
            return "{\"folders\":" + arr.toString() + ",\"count\":" + list.size() + "}";
        } else if ("POST".equals(method)) {
            JsonObject json = JsonParser.parseString(readBody(exchange)).getAsJsonObject();
            String name = json.has("name") ? json.get("name").getAsString() : "";
            scope = json.has("scope") ? json.get("scope").getAsString() : "private";
            ImageHostStore.FolderEntry f = ImageHostStore.createFolder(username, name, scope, auth.isAdmin(username));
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
            case "move": {
                String imageId = json.get("imageId").getAsString();
                String folderId = json.has("folderId") ? json.get("folderId").getAsString() : null;
                if (ImageHostStore.moveImageToFolder(imageId, folderId, username, isAdmin)) return "{\"ok\":true}";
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
        if (username == null || !auth.isAdmin(username)) return "{\"error\":\"forbidden\"}";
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

    /** 测试 WebDAV 连接（POST，仅 admin） */
    private String handleImageHostTestWebDav(HttpExchange exchange, String method) throws IOException {
        if (!"POST".equals(method)) return "{\"error\":\"method not allowed\"}";
        String token = exchange.getRequestHeaders().getFirst("X-Auth-Token");
        if (token == null || !auth.validateToken(token)) return "{\"error\":\"unauthorized\"}";
        String username = auth.getUsernameByToken(token);
        if (username == null || !auth.isAdmin(username)) return "{\"error\":\"forbidden\"}";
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
            return resp.toString();
        } else if ("POST".equals(method)) {
            JsonObject json = JsonParser.parseString(readBody(exchange)).getAsJsonObject();
            ImageHostStore.TgConfig cfg = new ImageHostStore.TgConfig();
            cfg.enabled = json.has("enabled") && json.get("enabled").getAsBoolean();
            cfg.workerUrl = json.has("workerUrl") ? json.get("workerUrl").getAsString() : "";
            String sk = json.has("storeKey") ? json.get("storeKey").getAsString() : "";
            if ("******".equals(sk)) {
                cfg.storeKey = ImageHostStore.getTgConfig().storeKey;
            } else {
                cfg.storeKey = sk;
            }
            cfg.maxSize = 900L * 1024 * 1024;
            cfg.imageHostEnabled = !json.has("imageHostEnabled") || json.get("imageHostEnabled").getAsBoolean();
            cfg.skinEnabled = json.has("skinEnabled") && json.get("skinEnabled").getAsBoolean();
            cfg.fileLibraryEnabled = json.has("fileLibraryEnabled") && json.get("fileLibraryEnabled").getAsBoolean();
            ImageHostStore.updateTgConfig(cfg);
            return "{\"ok\":true}";
        }
        return "{\"error\":\"method not allowed\"}";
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
            Files.move(tmp, VIDEO_HOST_INDEX, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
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
        if (videoBase64.isEmpty()) return "{\"error\":\"missing video\"}";
        String data = videoBase64;
        if (data.contains(",")) data = data.substring(data.indexOf(",") + 1);
        byte[] videoBytes;
        try { videoBytes = Base64.getDecoder().decode(data); }
        catch (Exception e) { return "{\"error\":\"invalid base64\"}"; }
        if (videoBytes.length > 900L * 1024 * 1024) return "{\"error\":\"视频超过900MB限制\"}";
        // 公开视频总容量校验（所有用户共享）
        long videoUsed = 0;
        for (VideoEntry v : loadVideoIndex()) videoUsed += v.size;
        ImageHostStore.QuotaConfig qc = ImageHostStore.getQuotaConfig();
        if (videoUsed + videoBytes.length > qc.videoPublicTotalLimit) {
            return "{\"error\":\"公开视频总容量已满（" + (videoUsed / 1024 / 1024) + "MB/" + (qc.videoPublicTotalLimit / 1024 / 1024) + "MB），请联系管理员调整\"}";
        }

        String id = java.util.UUID.randomUUID().toString();
        String url;

        if (ImageHostStore.isTgImageHostEnabled()) {
            // TG 模式：通过 Worker 上传
            ImageHostStore.TgConfig tgCfg = ImageHostStore.getTgConfig();
            try {
                String workerUrl = tgCfg.workerUrl.endsWith("/") ? tgCfg.workerUrl.substring(0, tgCfg.workerUrl.length() - 1) : tgCfg.workerUrl;
                String boundary = "----XingyueBotVideo" + System.currentTimeMillis();
                java.io.ByteArrayOutputStream baos = new java.io.ByteArrayOutputStream();
                baos.write(("--" + boundary + "\r\n").getBytes(StandardCharsets.UTF_8));
                baos.write(("Content-Disposition: form-data; name=\"file\"; filename=\"" + fileName.replaceAll("[^a-zA-Z0-9._\\-]", "_") + "\"\r\n").getBytes(StandardCharsets.UTF_8));
                baos.write(("Content-Type: " + mime + "\r\n\r\n").getBytes(StandardCharsets.UTF_8));
                baos.write(videoBytes);
                baos.write(("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
                java.net.http.HttpRequest tgReq = java.net.http.HttpRequest.newBuilder()
                        .uri(java.net.URI.create(workerUrl + "/upload"))
                        .timeout(java.time.Duration.ofSeconds(300))
                        .header("X-Store-Key", tgCfg.storeKey)
                        .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                        .POST(java.net.http.HttpRequest.BodyPublishers.ofByteArray(baos.toByteArray()))
                        .build();
                java.net.http.HttpResponse<String> tgResp = java.net.http.HttpClient.newHttpClient()
                        .send(tgReq, java.net.http.HttpResponse.BodyHandlers.ofString());
                JsonObject tgResult = JsonParser.parseString(tgResp.body()).getAsJsonObject();
                if (!tgResult.has("ok") || !tgResult.get("ok").getAsBoolean()) {
                    String err = tgResult.has("error") ? tgResult.get("error").getAsString() : "TG upload failed";
                    return "{\"error\":\"TG 云储存上传失败: " + err.replace("\"", "\\\"") + "\"}";
                }
                String fileId = tgResult.get("file_id").getAsString();
                String filePath = tgResult.has("file_path") ? tgResult.get("file_path").getAsString() : null;
                int messageId = tgResult.get("message_id").getAsInt();
                String tgId = ImageHostStore.writeTgManifest(fileName, mime, videoBytes.length, fileId, filePath, messageId);
                if (tgId == null) return "{\"error\":\"清单写入失败\"}";
                url = ImageHostStore.getTgFileUrl(tgId);
                // 写索引
                VideoEntry entry = new VideoEntry();
                entry.id = id; entry.name = name; entry.filename = fileName;
                entry.uploader = username;
                entry.time = java.time.LocalDateTime.now().format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"));
                entry.size = videoBytes.length; entry.mime = mime;
                entry.storage = "tg"; entry.tgId = tgId; entry.url = url;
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
        if (size <= 0 || size > 10 * 1024 * 1024) return "{\"error\":\"图片超过10MB限制\"}";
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
        if (!chunked && (fileId.isEmpty() || messageId < 0)) return "{\"error\":\"缺少 TG 上传凭证\"}";
        if (size <= 0 || size > 900L * 1024 * 1024) return "{\"error\":\"视频大小不合法\"}";
        // 总容量校验
        long videoUsed = 0;
        for (VideoEntry v : loadVideoIndex()) videoUsed += v.size;
        ImageHostStore.QuotaConfig qc = ImageHostStore.getQuotaConfig();
        if (videoUsed + size > qc.videoPublicTotalLimit) {
            return "{\"error\":\"公开视频总容量已满（" + (videoUsed / 1024 / 1024) + "MB/" + (qc.videoPublicTotalLimit / 1024 / 1024) + "MB），请联系管理员调整\"}";
        }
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
            tgId = ImageHostStore.writeTgManifestChunks(fileName, mime, size, outChunks, msgIds);
        } else {
            tgId = ImageHostStore.writeTgManifest(fileName, mime, size, fileId, filePath, messageId);
        }
        if (tgId == null) return "{\"error\":\"清单写入失败\"}";
        String url = ImageHostStore.getTgFileUrl(tgId);
        VideoEntry entry = new VideoEntry();
        entry.id = java.util.UUID.randomUUID().toString();
        entry.name = name; entry.filename = fileName;
        entry.uploader = username;
        entry.time = java.time.LocalDateTime.now().format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"));
        entry.size = size; entry.mime = mime;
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
        if (query != null) {
            for (String pair : query.split("&")) {
                if (pair.startsWith("q=")) searchKey = java.net.URLDecoder.decode(pair.substring(2), "UTF-8").toLowerCase();
            }
        }
        List<VideoEntry> allVideos = loadVideoIndex();
        long totalUsed = 0;
        for (VideoEntry v : allVideos) totalUsed += v.size;
        List<VideoEntry> videos = allVideos;
        if (searchKey != null && !searchKey.isEmpty()) {
            String lk = searchKey;
            List<VideoEntry> filtered = new ArrayList<>();
            for (VideoEntry v : videos) {
                if (v.name.toLowerCase().contains(lk) || v.filename.toLowerCase().contains(lk)) filtered.add(v);
            }
            videos = filtered;
        }
        JsonArray arr = new JsonArray();
        for (VideoEntry v : videos) arr.add(VIDEO_GSON.toJsonTree(v));
        return "{\"videos\":" + arr.toString() + ",\"used\":" + totalUsed + ",\"limit\":" + ImageHostStore.getQuotaConfig().videoPublicTotalLimit + "}";
    }

    private String handleVideoHostDelete(HttpExchange exchange, String method) throws IOException {
        if (!"POST".equals(method)) return "{\"error\":\"method not allowed\"}";
        String token = exchange.getRequestHeaders().getFirst("X-Auth-Token");
        if (token == null || !auth.validateToken(token)) return "{\"error\":\"unauthorized\"}";
        String username = auth.getUsernameByToken(token);
        if (username == null) return "{\"error\":\"unauthorized\"}";
        JsonObject json = JsonParser.parseString(readBody(exchange)).getAsJsonObject();
        String id = json.get("id").getAsString();
        List<VideoEntry> videos = loadVideoIndex();
        VideoEntry target = null;
        for (VideoEntry v : videos) { if (v.id.equals(id)) { target = v; break; } }
        if (target == null) return "{\"error\":\"not found\"}";
        if (!auth.isAdmin(username) && !auth.isVideoAdmin(username) && !target.uploader.equals(username)) return "{\"error\":\"forbidden\"}";
        // 删除存储
        if ("tg".equals(target.storage) && target.tgId != null) {
            ImageHostStore.deleteTgFile(target.tgId);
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

    // ==================== Ƥ??վ MCPkin ====================

    /** /mcskin ҳ?? + CSL API + ?????ļ??? */
    private void handleMcskinPage(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getPath();

        // /mcskin/textures/{hash} -> 纹理文件（TG 储存的 302 到 Worker 直链，零服务器带宽）
        if (path.startsWith("/mcskin/textures/")) {
            String hash = path.substring("/mcskin/textures/".length()).replace(".png", "");
            McSkinStore.Texture tex = McSkinStore.findTextureByHash(hash, "skin");
            if (tex == null) tex = McSkinStore.findTextureByHash(hash, "cape");
            if (tex != null && tex.tgId != null && !tex.tgId.isEmpty()) {
                String tgUrl = ImageHostStore.getTgFileUrl(tex.tgId);
                if (tgUrl != null) {
                    exchange.getResponseHeaders().add("Location", tgUrl);
                    exchange.getResponseHeaders().add("Cache-Control", "public, max-age=86400");
                    exchange.sendResponseHeaders(302, -1);
                    exchange.close();
                    return;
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
            Path file = VIDEO_DIR.resolve(filename);
            if (Files.isRegularFile(file)) {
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

        // /mcskin -> serve mcskin.html
        InputStream is = getClass().getResourceAsStream("/assets/xingyuebot/web/mcskin.html");
        if (is != null) {
            byte[] bytes = is.readAllBytes();
            String content = new String(bytes, StandardCharsets.UTF_8);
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
        if ("/mcskin/skinlib".equals(path) && "GET".equals(method)) {
            String query = exchange.getRequestURI().getQuery();
            String search = null, type = null; int page = 1;
            if (query != null) {
                for (String param : query.split("&")) {
                    String[] kv = param.split("=", 2);
                    if (kv.length == 2) {
                        if ("search".equals(kv[0])) search = java.net.URLDecoder.decode(kv[1], "UTF-8");
                        else if ("type".equals(kv[0])) type = kv[1];
                        else if ("page".equals(kv[0])) try { page = Integer.parseInt(kv[1]); } catch (Exception ignored) {}
                    }
                }
            }
            com.google.gson.JsonObject resp = new com.google.gson.JsonObject();
            resp.add("items", GSON.toJsonTree(McSkinStore.skinLibrary(search, type, page, 20)));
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

private void handleYggdrasilApi(HttpExchange exchange, String path, String method, String body) throws IOException {
        exchange.getResponseHeaders().add("Content-Type", "application/json; charset=utf-8");

        // authlib-injector API 元数据：PCL 启动时会 GET 根地址预取（否则报 404 无法连接）
        if ("/yggdrasil".equals(path) && "GET".equals(method)) {
            com.google.gson.JsonObject root = new com.google.gson.JsonObject();
            com.google.gson.JsonObject meta = new com.google.gson.JsonObject();
            meta.addProperty("serverName", Config.serverName);
            meta.addProperty("implementationName", "XingYueBot");
            meta.addProperty("implementationVersion", "1.4.0");
            meta.addProperty("feature.no_email_login", true);
            root.add("meta", meta);
            String baseUrl = getBaseUrl(exchange);
            String host = baseUrl.replaceFirst("^https?://", "");
            int slash = host.indexOf('/');
            if (slash >= 0) host = host.substring(0, slash);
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
                String playerName = obj.get("selectedProfile").getAsJsonObject().get("name").getAsString();
                boolean ok = McSkinStore.sessionJoin(playerName, obj.get("serverId").getAsString(),
                        obj.has("ip") ? obj.get("ip").getAsString() : null);
                sendResponse(exchange, ok ? 200 : 204, "");
            } catch (Exception e) { sendResponse(exchange, 400, ""); }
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
            } else { sendResponse(exchange, 204, ""); }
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
        try { Files.createDirectories(VIDEO_DIR); Files.writeString(VIDEO_DATA_FILE, GSON.toJson(videoList)); }
        catch (IOException e) { XingyueBot.LOGGER.warn("Failed to save videos.json: {}", e.getMessage()); }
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
