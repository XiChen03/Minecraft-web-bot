package com.xingyuebot.bot;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.xingyuebot.Config;
import com.xingyuebot.XingyueBot;
import com.xingyuebot.bot.MemberCache;

import java.net.URI;
import java.net.http.HttpClient;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.time.Duration;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

public class QQBotClient {
    private static final int MAX_LOG_LINES = 200;
    private static final java.util.List<String> logBuffer = java.util.Collections.synchronizedList(new java.util.ArrayList<>());

    private void log(String msg) {
        String time = java.time.LocalTime.now().format(java.time.format.DateTimeFormatter.ofPattern("HH:mm:ss"));
        logBuffer.add("[" + time + "] " + msg);
        if (logBuffer.size() > MAX_LOG_LINES) logBuffer.remove(0);
    }

    public static java.util.List<String> getLogs() {
        return new java.util.ArrayList<>(logBuffer);
    }

    private WebSocket ws;
    private final HttpClient httpClient;
    private boolean connected = false;
    private boolean stopped = false;
    private final ScheduledExecutorService scheduler;
    private ScheduledFuture<?> heartbeatTask;
    private ScheduledFuture<?> reconnectFuture;
    private int reconnectAttempt;
    private ScheduledFuture<?> tokenRefreshFuture;
    private final AtomicInteger lastSeq = new AtomicInteger(0);
    private String sessionId = "";
    private int heartbeatIntervalMs = 45000;
    protected Consumer<GroupMessageEvent> onGroupMessage;
    protected Consumer<C2CMessageEvent> onC2CMessage;
    private final Set<String> processedMsgIds = java.util.concurrent.ConcurrentHashMap.newKeySet();
    /** 同一 msg_id 多次被动回复必须递增 msg_seq，否则平台会拒绝第二条 */
    private final java.util.concurrent.ConcurrentHashMap<String, Integer> msgSeqMap = new java.util.concurrent.ConcurrentHashMap<>();
    /** 每个群最近一条入站消息：MC→QQ 主动推送时改走被动回复，绕开"主动消息需权限"的限制 */
    private final java.util.concurrent.ConcurrentHashMap<String, LastInbound> lastInbound = new java.util.concurrent.ConcurrentHashMap<>();
    /** 最近一次心跳 ACK（op=11）时间，用来发现"连接还在但已失效"的半死状态 */
    private volatile long lastAckAt = 0;

    /** 一条入站消息的引用，用于被动回复 */
    static final class LastInbound {
        final String msgId;
        final String eventId;
        final long at;
        LastInbound(String msgId, String eventId, long at) {
            this.msgId = msgId == null ? "" : msgId;
            this.eventId = eventId == null ? "" : eventId;
            this.at = at;
        }
    }
    private Consumer<Boolean> onConnectionChange;
    private String accessToken = null;
    private long accessTokenExpiry = 0;
    private final java.util.Set<String> knownGroupIds = new java.util.concurrent.CopyOnWriteArraySet<>();
    private final java.util.Set<String> knownMemberIds = new java.util.concurrent.CopyOnWriteArraySet<>();
    private final java.util.concurrent.ConcurrentHashMap<String, String> nicknameCache = new java.util.concurrent.ConcurrentHashMap<>();
    private final java.util.concurrent.ConcurrentHashMap<String, String> qqNumberCache = new java.util.concurrent.ConcurrentHashMap<>();
    private String botMemberOpenId;

    public java.util.Set<String> getKnownGroupIds() {
        return knownGroupIds;
    }

    public java.util.Set<String> getKnownMemberIds() {
        return knownMemberIds;
    }

    public static class C2CMessageEvent {
        public final String userOpenId;
        public final String nickname;
        public final String content;
        public final String msgId;
        public final List<String> attachments;

        public C2CMessageEvent(String userOpenId, String nickname, String content, String msgId, List<String> attachments) { 
            this.userOpenId = userOpenId;
            this.nickname = nickname;
            this.content = content;
            this.msgId = msgId;
            this.attachments = attachments;
        }
    }

    public static class GroupMessageEvent {
        public final String groupOpenId;
        public final String memberOpenId;
        public final String nickname;
        public final String content;
        public final String msgId;
        public final boolean isAtMessage;
        public final List<String> attachments;
        public final String replyMsgId;
        public final String eventId;

        public GroupMessageEvent(String groupOpenId, String memberOpenId, String nickname, String content, String msgId, boolean isAtMessage, List<String> attachments, String replyMsgId, String eventId) { 
            this.groupOpenId = groupOpenId;
            this.memberOpenId = memberOpenId;
            this.nickname = nickname;
            this.content = content;
            this.msgId = msgId;
            this.isAtMessage = isAtMessage;
            this.attachments = attachments;
            this.replyMsgId = replyMsgId;
            this.eventId = eventId;
        }
    }

    public QQBotClient() {
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .build();
        this.scheduler = Executors.newScheduledThreadPool(2);
        if (!Config.qqBotMemberId.isEmpty()) {
            this.botMemberOpenId = Config.qqBotMemberId;
                            XingyueBot.LOGGER.info("Using configured bot memberOpenId: {}", botMemberOpenId);
                log("已配置 bot memberOpenId");
        }
    }

    public String getBotMemberOpenId() {
        return botMemberOpenId;
    }

    public void setOnGroupMessage(Consumer<GroupMessageEvent> onGroupMessage) {
        this.onGroupMessage = onGroupMessage;
    }

    public void setOnC2CMessage(Consumer<C2CMessageEvent> onC2CMessage) {
        this.onC2CMessage = onC2CMessage;
    }

    public void setOnConnectionChange(Consumer<Boolean> onConnectionChange) {
        this.onConnectionChange = onConnectionChange;
    }

    public boolean isConnected() {
        return connected;
    }

    private String authHeader() {
        if (accessToken != null) {
            return "QQBot " + accessToken;
        }
        return "Bot " + Config.qqBotAppId + "." + Config.qqBotToken;
    }

    public void connect() {
        if (stopped) return;
        log("正在连接 QQ 官方 API...");
        if (Config.qqBotAppId.isEmpty() || (Config.qqBotAppSecret.isEmpty() && Config.qqBotToken.isEmpty())) {
            XingyueBot.LOGGER.warn("QQ Bot not configured (need AppID + AppSecret, or AppID + Token)");
            return;
        }
        scheduler.execute(() -> {
            try {
                if (!Config.qqBotAppSecret.isEmpty()) {
                    if (!fetchAccessToken()) {
                        XingyueBot.LOGGER.error("Failed to obtain access token, will retry");
                        scheduleReconnect();
                        return;
                    }
                    scheduleTokenRefresh();
                }
                connectWebSocket();
            } catch (Exception e) {
                XingyueBot.LOGGER.error("Failed to connect QQ Bot: {}", e.getMessage());
                scheduleReconnect();
            }
        });
    }

    /** Webhook 模式下只获取访问令牌、建立连接标志，但不建立 WebSocket 长连接。 */
    public void initForWebhook() {
        if (stopped) return;
        if (Config.qqBotAppId.isEmpty() || (Config.qqBotAppSecret.isEmpty() && Config.qqBotToken.isEmpty())) {
            XingyueBot.LOGGER.warn("QQ Bot not configured for webhook (need AppID + AppSecret, or AppID + Token)");
            return;
        }
        scheduler.execute(() -> {
            try {
                boolean ok = true;
                if (!Config.qqBotAppSecret.isEmpty()) {
                    ok = fetchAccessToken();
                    if (ok) scheduleTokenRefresh();
                }
                // 取不到 token 时不能标记"已连接"，否则面板显示在线但所有请求都 401
                setConnected(ok);
                if (ok) {
                    XingyueBot.LOGGER.info("QBot webhook client ready (no WebSocket)");
                } else {
                    XingyueBot.LOGGER.error("QBot webhook client 初始化失败：获取 access token 失败");
                }
            } catch (Exception e) {
                XingyueBot.LOGGER.error("Failed to init QBot webhook client: {}", e.getMessage());
            }
        });
    }

    private boolean fetchAccessToken() {
        try {
            JsonObject body = new JsonObject();
            body.addProperty("appId", Config.qqBotAppId);
            body.addProperty("clientSecret", Config.qqBotAppSecret);
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create("https://bots.qq.com/app/getAppAccessToken"))
                    .header("Content-Type", "application/json")
                    .POST(BodyPublishers.ofString(body.toString()))
                    .timeout(Duration.ofSeconds(10))
                    .build();
            HttpResponse<String> resp = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() == 200) {
                JsonObject json = JsonParser.parseString(resp.body()).getAsJsonObject();
                accessToken = json.get("access_token").getAsString();
                int expiresIn = json.has("expires_in") ? json.get("expires_in").getAsInt() : 7200;
                accessTokenExpiry = System.currentTimeMillis() + expiresIn * 1000L;
                XingyueBot.LOGGER.debug("Obtained QQ Bot access token via OAuth (expires in {}s)", expiresIn);
                return true;
            } else {
                XingyueBot.LOGGER.warn("Get access token failed ({}): {}", resp.statusCode(), resp.body());
                return false;
            }
        } catch (Exception e) {
            XingyueBot.LOGGER.error("Error fetching access token: {}", e.getMessage());
            return false;
        }
    }

    public void disconnect() {
        log("用户请求断开连接");
        stopHeartbeat();
        stopTokenRefresh();
        cancelReconnect();
        if (ws != null) {
            ws.sendClose(1000, "bye");
            ws = null;
        }
        setConnected(false);
    }

    public void stop() {
        stopped = true;
        disconnect();
        scheduler.shutdownNow();
    }

    public void sendC2CMessage(String userOpenId, String message) {
        String clean = message.replaceAll("§[0-9a-fklmnor]", "");
        scheduler.execute(() -> {
            try {
                String body = "{\"content\":\"" + escapeJson(clean) + "\",\"msg_type\":0}";
                URI uri = URI.create("https://api.sgroup.qq.com/v2/users/" + userOpenId + "/messages");
                HttpResponse<String> resp = executeWithAuth(uri, "POST", body, Duration.ofSeconds(10));
                if (resp.statusCode() != 200) {
                    XingyueBot.LOGGER.warn("Send C2C message failed ({}): {}", resp.statusCode(), resp.body());
                }
            } catch (Exception e) {
                XingyueBot.LOGGER.error("Failed to send C2C message: {}", e.getMessage());
            }
        });
    }

    public String fetchMessageContent(String groupOpenId, String msgId) {
        try {
            URI uri = URI.create("https://api.sgroup.qq.com/v2/groups/" + groupOpenId + "/messages/" + msgId);
            HttpResponse<String> resp = executeWithAuth(uri, "GET", null, Duration.ofSeconds(5));
            if (resp.statusCode() == 200) {
                JsonObject json = JsonParser.parseString(resp.body()).getAsJsonObject();
                StringBuilder sb = new StringBuilder();
                if (json.has("content")) sb.append(json.get("content").getAsString());
                if (json.has("attachments")) {
                    JsonArray arr = json.getAsJsonArray("attachments");
                    for (int i = 0; i < arr.size(); i++) {
                        JsonObject a = arr.get(i).getAsJsonObject();
                        String url = a.has("url") ? a.get("url").getAsString() : "";
                        String type = a.has("content_type") ? a.get("content_type").getAsString() : "";
                        if (!url.isEmpty()) {
                            if (sb.length() > 0) sb.append(" ");
                            sb.append("[").append(type).append(": ").append(url).append("]");
                        }
                    }
                }
                return sb.toString();
            }
        } catch (Exception e) {
            XingyueBot.LOGGER.warn("Failed to fetch message {}: {}", msgId, e.getMessage());
        }
        return "";
    }

    public void sendGroupMessage(String groupOpenId, String message) {
        sendGroupMessage(groupOpenId, message, "", "");
    }

    public void sendGroupMessage(String groupOpenId, String message, String msgId, String eventId) {
        String clean = message.replaceAll("§[0-9a-fklmnor]", "");
        try {
            scheduler.execute(() -> {
                try {
                    StringBuilder body = new StringBuilder();
                body.append("{\"content\":\"").append(escapeJson(clean)).append("\",\"msg_type\":0");
                if (msgId != null && !msgId.isEmpty()) {
                    body.append(",\"msg_id\":\"").append(escapeJson(msgId)).append("\"");
                }
                if (eventId != null && !eventId.isEmpty()) {
                    body.append(",\"event_id\":\"").append(escapeJson(eventId)).append("\"");
                }
                // 同一 msg_id 的第 N 次回复必须带递增的 msg_seq，否则平台只认第一条
                if (msgId != null && !msgId.isEmpty()) {
                    String seqKey = groupOpenId + "|" + msgId;
                    int seq = msgSeqMap.merge(seqKey, 1, Integer::sum);
                    if (msgSeqMap.size() > 2000) msgSeqMap.clear();
                    body.append(",\"msg_seq\":").append(seq);
                }
                body.append("}");
                URI uri = URI.create("https://api.sgroup.qq.com/v2/groups/" + groupOpenId + "/messages");
                HttpResponse<String> resp = executeWithAuth(uri, "POST", body.toString(), Duration.ofSeconds(10));
                if (resp.statusCode() != 200 && resp.statusCode() != 204) {
                    boolean passive = msgId != null && !msgId.isEmpty();
                    XingyueBot.LOGGER.warn("发送群消息失败 ({}): {}{}", resp.statusCode(), resp.body(),
                            passive ? "" : "（主动消息，需要机器人具备主动消息权限）");
                }
                // No success log needed for normal operation
            } catch (Exception e) {
                XingyueBot.LOGGER.error("Failed to send group message: {}", e.getMessage());
            }
        });
        } catch (java.util.concurrent.RejectedExecutionException ree) {
            XingyueBot.LOGGER.debug("Send message rejected (server shutting down)");
        }
    }

    /**
     * 智能发送：该群最近 4 分钟内有入站消息就走被动回复（不受主动消息权限限制），
     * 否则退回普通发送。用于 MC→QQ 通知这类没有 msg_id 的主动推送。
     */
    public void sendGroupMessageSmart(String groupOpenId, String message) {
        LastInbound last = lastInbound.get(groupOpenId);
        long ttl = 4 * 60 * 1000L;   // 平台被动回复窗口约 5 分钟，留 1 分钟余量
        if (last != null && !last.msgId.isEmpty() && System.currentTimeMillis() - last.at < ttl) {
            sendGroupMessage(groupOpenId, message, last.msgId, last.eventId);
        } else {
            sendGroupMessage(groupOpenId, message);
        }
    }

    /** 使用 QQ 官方机器人 API 发送图片消息（先以公网 URL 上传获取 file_info，再发媒体消息）。返回是否成功入队发送。 */
    public boolean sendGroupImage(String groupOpenId, byte[] imageBytes, String caption) {
        return sendGroupImage(groupOpenId, imageBytes, caption, "", "");
    }

    public boolean sendGroupImage(String groupOpenId, byte[] imageBytes, String caption, String msgId, String eventId) {
        if (imageBytes == null || imageBytes.length == 0) return false;
        try {
            scheduler.execute(() -> {
                try {
                    // 1) 优先用公网 URL 上传；没配公网域名时退回 base64 直传
                    String fileInfo = null;
                    String publicUrl = com.xingyuebot.web.WebServer.getMotdCardPublicUrl();
                    if (publicUrl != null && !publicUrl.contains("localhost")) {
                        fileInfo = uploadGroupFileByUrl(groupOpenId, publicUrl);
                    }
                    if (fileInfo == null || fileInfo.isEmpty()) {
                        fileInfo = uploadGroupFileByData(groupOpenId, imageBytes);
                    }
                    if (fileInfo == null || fileInfo.isEmpty()) {
                        XingyueBot.LOGGER.warn("群图片上传失败（URL 与 base64 两条通道都没成功），消息未发送");
                        return;
                    }
                    // 2) 发送媒体消息 msg_type=7
                    JsonObject media = new JsonObject();
                    media.addProperty("file_info", fileInfo);
                    JsonObject body = new JsonObject();
                    body.addProperty("content", caption == null ? "" : caption.replaceAll("§[0-9a-fklmnor]", ""));
                    body.addProperty("msg_type", 7);
                    body.add("media", media);
                    if (msgId != null && !msgId.isEmpty()) body.addProperty("msg_id", msgId);
                    if (eventId != null && !eventId.isEmpty()) body.addProperty("event_id", eventId);
                    URI uri = URI.create("https://api.sgroup.qq.com/v2/groups/" + groupOpenId + "/messages");
                    HttpResponse<String> resp = executeWithAuth(uri, "POST", body.toString(), Duration.ofSeconds(15));
                    if (resp.statusCode() != 200 && resp.statusCode() != 204) {
                        XingyueBot.LOGGER.warn("Send group image failed ({}): {}", resp.statusCode(), resp.body());
                    }
                } catch (Exception e) {
                    XingyueBot.LOGGER.error("Failed to send group image: {}", e.getMessage());
                }
            });
        } catch (java.util.concurrent.RejectedExecutionException ree) {
            XingyueBot.LOGGER.debug("Image send rejected (server shutting down)");
            return false;
        }
        return true;
    }

    /**
     * 上传文件到 QQ 官方 API 群，返回 media 消息所需的 file_info。
     * 接口：POST /v2/groups/{groupOpenId}/files；JSON body：{"file_type":1(图片),"url":"<公网URL>","srv_send_msg":false}
     */
    private String uploadGroupFileByUrl(String groupOpenId, String url) {
        try {
            JsonObject body = new JsonObject();
            body.addProperty("file_type", 1);
            body.addProperty("url", url);
            body.addProperty("srv_send_msg", false);
            URI uri = URI.create("https://api.sgroup.qq.com/v2/groups/" + groupOpenId + "/files");
            HttpResponse<String> resp = executeWithAuth(uri, "POST", body.toString(), Duration.ofSeconds(20));
            if (resp.statusCode() != 200) {
                XingyueBot.LOGGER.warn("Upload group media via URL failed ({}): {}", resp.statusCode(), resp.body());
                return null;
            }
            JsonObject json = JsonParser.parseString(resp.body()).getAsJsonObject();
            return json.has("file_info") ? json.get("file_info").getAsString() : null;
        } catch (Exception e) {
            XingyueBot.LOGGER.error("Upload group media via URL error: {}", e.getMessage());
            return null;
        }
    }

    /**
     * 以 base64 直传群图片，返回 file_info。
     * 接口：POST /v2/groups/{groupOpenId}/files；body：{"file_type":1,"file_data":"<base64>","srv_send_msg":false}
     */
    private String uploadGroupFileByData(String groupOpenId, byte[] imageBytes) {
        try {
            JsonObject body = new JsonObject();
            body.addProperty("file_type", 1);
            body.addProperty("file_data", java.util.Base64.getEncoder().encodeToString(imageBytes));
            body.addProperty("srv_send_msg", false);
            URI uri = URI.create("https://api.sgroup.qq.com/v2/groups/" + groupOpenId + "/files");
            HttpResponse<String> resp = executeWithAuth(uri, "POST", body.toString(), Duration.ofSeconds(30));
            if (resp.statusCode() != 200) {
                XingyueBot.LOGGER.warn("群图片 base64 上传失败 ({}): {}", resp.statusCode(), resp.body());
                return null;
            }
            JsonObject json = JsonParser.parseString(resp.body()).getAsJsonObject();
            return json.has("file_info") ? json.get("file_info").getAsString() : null;
        } catch (Exception e) {
            XingyueBot.LOGGER.error("群图片 base64 上传异常: {}", e.getMessage());
            return null;
        }
    }

    public void kickMember(String groupOpenId, String memberOpenId) {
        if (!isConnected() || groupOpenId == null || memberOpenId == null) return;
        try {
            scheduler.execute(() -> {
            try {
                URI uri = URI.create("https://api.sgroup.qq.com/v2/groups/" + groupOpenId + "/members/" + memberOpenId);
                HttpResponse<String> resp = executeWithAuth(uri, "DELETE", null, Duration.ofSeconds(10));
                if (resp.statusCode() == 200 || resp.statusCode() == 204) {
                    XingyueBot.LOGGER.info("Kicked member {} from group {}", memberOpenId, groupOpenId);
                } else {
                    XingyueBot.LOGGER.warn("Kick member failed ({}): {}", resp.statusCode(), resp.body());
                }
            } catch (Exception e) {
                XingyueBot.LOGGER.error("Failed to kick member: {}", e.getMessage());
            }
        });
        } catch (java.util.concurrent.RejectedExecutionException ree) {
            XingyueBot.LOGGER.debug("Kick rejected (server shutting down)");
        }
    }

    private HttpResponse<String> executeWithAuth(URI uri, String method, String body, Duration timeout) throws Exception {
        HttpRequest request = buildRequest(uri, method, body, timeout);
        HttpResponse<String> resp = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
        if (resp.statusCode() == 401 && !Config.qqBotAppSecret.isEmpty()) {
            XingyueBot.LOGGER.warn("Token expired (401), refreshing immediately...");
            if (fetchAccessToken()) {
                scheduleTokenRefresh();
                resp = httpClient.send(buildRequest(uri, method, body, timeout), HttpResponse.BodyHandlers.ofString());
            }
        }
        return resp;
    }

    private HttpRequest buildRequest(URI uri, String method, String body, Duration timeout) {
        HttpRequest.Builder builder = HttpRequest.newBuilder().uri(uri);
        if ("POST".equals(method)) {
            builder.POST(BodyPublishers.ofString(body != null ? body : ""));
        } else if ("DELETE".equals(method)) {
            builder.DELETE();
        } else {
            builder.GET();
        }
        return builder.header("Authorization", authHeader())
                .header("Content-Type", "application/json")
                .timeout(timeout)
                .build();
    }

    private void setConnected(boolean value) {
        if (connected != value) {
            connected = value;
            if (value) reconnectAttempt = 0;
            if (onConnectionChange != null) {
                onConnectionChange.accept(value);
            }
        }
    }

    private void connectWebSocket() {
        try {
            var builder = httpClient.newWebSocketBuilder();
            builder.buildAsync(URI.create("wss://api.sgroup.qq.com/websocket/"), new Listener())
                    .thenAccept(webSocket -> {
                        this.ws = webSocket;
                        XingyueBot.LOGGER.debug("QQ Bot WebSocket connected");
                        log("WebSocket 已连接 ✅");
                    })
                    .exceptionally(e -> {
                        if (!stopped) {
                            XingyueBot.LOGGER.error("QQ Bot WebSocket connect failed: {}", e.getMessage());
                            scheduleReconnect();
                        }
                        return null;
                    });
        } catch (Exception e) {
            XingyueBot.LOGGER.error("Error connecting WebSocket: {}", e.getMessage());
            scheduleReconnect();
        }
    }

    private void sendIdentify() {
        if (ws == null) return;
        JsonObject d = new JsonObject();
        d.addProperty("token", authHeader());
        d.addProperty("intents", (1 << 24) | (1 << 25) | (1 << 28));
        JsonObject payload = new JsonObject();
        payload.addProperty("op", 2);
        payload.add("d", d);
        String raw = payload.toString();
        ws.sendText(raw, true);
        XingyueBot.LOGGER.debug("Sent QQ Bot identify");
    }

    private void sendResume() {
        if (ws == null) return;
        JsonObject d = new JsonObject();
        d.addProperty("token", authHeader());
        d.addProperty("session_id", sessionId);
        d.addProperty("seq", lastSeq.get());
        JsonObject payload = new JsonObject();
        payload.addProperty("op", 6);
        payload.add("d", d);
        ws.sendText(payload.toString(), true);
    }

    private void startHeartbeat(int intervalMs) {
        stopHeartbeat();
        this.heartbeatIntervalMs = intervalMs;
        this.lastAckAt = System.currentTimeMillis();
        heartbeatTask = scheduler.scheduleAtFixedRate(() -> {
            if (ws != null && connected) {
                // 半死连接检测：网关不再回 op=11 时，TCP 可能还没断，但实际已经收不到消息了
                long silence = System.currentTimeMillis() - lastAckAt;
                if (lastAckAt > 0 && silence > Math.max(90_000L, intervalMs * 2L)) {
                    XingyueBot.LOGGER.warn("心跳超过 {}s 未收到 ACK，判定连接失效，主动重连", silence / 1000);
                    lastAckAt = 0;
                    try { if (ws != null) ws.abort(); } catch (Exception ignored) {}
                    return;
                }
                JsonObject payload = new JsonObject();
                payload.addProperty("op", 1);
                payload.addProperty("d", lastSeq.get());
                ws.sendText(payload.toString(), true);
            }
        }, intervalMs, intervalMs, TimeUnit.MILLISECONDS);
    }

    private void stopHeartbeat() {
        if (heartbeatTask != null) {
            heartbeatTask.cancel(false);
            heartbeatTask = null;
        }
    }

    private void scheduleTokenRefresh() {
        stopTokenRefresh();
        if (Config.qqBotAppSecret.isEmpty()) return;
        long now = System.currentTimeMillis();
        long ttl = accessTokenExpiry - now;
        if (ttl <= 0) ttl = 7200_000L;
        long refreshDelay = Math.max(30_000L, (long) (ttl * 0.75));
        tokenRefreshFuture = scheduler.schedule(() -> {
            if (stopped) return;
            // 即使当前未连接也要刷新：token 过期后重连会一直 401
            if (!connected && System.currentTimeMillis() < accessTokenExpiry) {
                scheduleTokenRefresh();
                return;
            }
            XingyueBot.LOGGER.debug("Refreshing QQ Bot access token...");
            String oldToken = accessToken;
            if (fetchAccessToken()) {
                XingyueBot.LOGGER.debug("QQ Bot access token refreshed successfully");
                scheduleTokenRefresh();
            } else {
                accessToken = oldToken;
                XingyueBot.LOGGER.warn("Failed to refresh QQ Bot access token, retrying in 30s");
                tokenRefreshFuture = scheduler.schedule(this::scheduleTokenRefresh, 30, TimeUnit.SECONDS);
            }
        }, refreshDelay, TimeUnit.MILLISECONDS);
    }

    private void stopTokenRefresh() {
        if (tokenRefreshFuture != null) {
            tokenRefreshFuture.cancel(false);
            tokenRefreshFuture = null;
        }
    }

    private void cancelReconnect() {
        if (reconnectFuture != null) {
            reconnectFuture.cancel(false);
            reconnectFuture = null;
        }
    }

    private void scheduleReconnect() {
        if (stopped) return;
        cancelReconnect();
        // 指数退避 1,2,4,8,16,32,60…，上限 60 秒，避免平台限流时被持续敲打
        int delay = Math.min(60, 1 << Math.min(reconnectAttempt, 6));
        reconnectAttempt++;
        XingyueBot.LOGGER.info("QQ Bot 将在 {}s 后重连（第 {} 次）", delay, reconnectAttempt);
        reconnectFuture = scheduler.schedule(() -> {
            if (!stopped) {
                XingyueBot.LOGGER.debug("Reconnecting QQ Bot...");
                connect();
            }
        }, delay, TimeUnit.SECONDS);
    }

    public String fetchNickname(String groupOpenId, String memberOpenId) {
        String cached = nicknameCache.get(memberOpenId);
        if (cached != null) return cached;
        try {
            URI uri = URI.create("https://api.sgroup.qq.com/v2/groups/" + groupOpenId + "/members/" + memberOpenId);
            HttpResponse<String> resp = executeWithAuth(uri, "GET", null, Duration.ofSeconds(5));
            if (resp.statusCode() == 200) {
                JsonObject json = JsonParser.parseString(resp.body()).getAsJsonObject();
                String nick = json.has("username") ? json.get("username").getAsString() : (json.has("nickname") ? json.get("nickname").getAsString() : "");
                if (!nick.isEmpty()) {
                    nicknameCache.put(memberOpenId, nick);
                    return nick;
                }
            }
        } catch (Exception e) {
            XingyueBot.LOGGER.warn("Failed to fetch nickname for {}: {}", memberOpenId, e.getMessage());
        }
        return "";
    }

    public String fetchQQNumber(String groupOpenId, String memberOpenId) {
        String cached = qqNumberCache.get(memberOpenId);
        if (cached != null) return cached;
        try {
            URI uri = URI.create("https://api.sgroup.qq.com/v2/groups/" + groupOpenId + "/members/" + memberOpenId);
            HttpResponse<String> resp = executeWithAuth(uri, "GET", null, Duration.ofSeconds(5));
            if (resp.statusCode() == 200) {
                JsonObject json = JsonParser.parseString(resp.body()).getAsJsonObject();
                if (json.has("qq")) {
                    String qq = json.get("qq").getAsString();
                    qqNumberCache.put(memberOpenId, qq);
                    return qq;
                }
            }
        } catch (Exception e) {
            XingyueBot.LOGGER.warn("Failed to fetch QQ number for {}: {}", memberOpenId, e.getMessage());
        }
        return "";
    }

    private static String escapeJson(String s) {
        return s.replace("\\", "\\\\")
                .replace("\"", "\\\"")
                .replace("\n", "\\n")
                .replace("\r", "\\r")
                .replace("\t", "\\t");
    }

    public void handleDispatch(JsonObject payload) {
        String t = payload.has("t") ? payload.get("t").getAsString() : "";
        String eventId = payload.has("id") ? payload.get("id").getAsString() : "";
        JsonObject d = payload.has("d") ? payload.getAsJsonObject("d") : null;
        int seq = payload.has("s") && !payload.get("s").isJsonNull() ? payload.get("s").getAsInt() : 0;
        if (seq > 0) lastSeq.set(seq);

        if (t.equals("READY") && d != null) {
            sessionId = d.has("id") ? d.get("id").getAsString() : "";
            XingyueBot.LOGGER.debug("QQ Bot READY received: sessionId={}", sessionId);
            return;
        }

        switch (t) {
            case "C2C_MESSAGE_CREATE" -> {
                if (d == null) return;
                String userContent = d.has("content") ? d.get("content").getAsString().trim() : "";
                String userMsgId = d.has("id") ? d.get("id").getAsString() : "";
                String userOpenId = "";
                String userNick = "私聊用户";
                if (d.has("author")) {
                    JsonObject author = d.getAsJsonObject("author");
                    userOpenId = author.has("user_openid") ? author.get("user_openid").getAsString() : "";
                    if (author.has("nickname")) userNick = author.get("nickname").getAsString();
                }
                if (userOpenId.isEmpty()) return;
                JsonArray userAttachArr = d.has("attachments") ? d.getAsJsonArray("attachments") : null;
                List<String> userAttachUrls = new java.util.ArrayList<>();
                if (userAttachArr != null) {
                    for (int i = 0; i < userAttachArr.size(); i++) {
                        JsonObject a = userAttachArr.get(i).getAsJsonObject();
                        if (a.has("url")) userAttachUrls.add(a.get("url").getAsString());
                    }
                }
                if (!userMsgId.isEmpty()) {
                    if (processedMsgIds.contains(userMsgId)) return;
                    processedMsgIds.add(userMsgId);
                    if (processedMsgIds.size() > 1000) processedMsgIds.clear();
                }
                if (onC2CMessage != null) {
                    onC2CMessage.accept(new C2CMessageEvent(userOpenId, userNick, userContent, userMsgId, userAttachUrls));
                }
            }
            case "GROUP_AT_MESSAGE_CREATE", "GROUP_MESSAGE_CREATE" -> {
                if (d == null) return;
                String groupOpenId = d.has("group_openid") ? d.get("group_openid").getAsString() : "";
                if (!groupOpenId.isEmpty()) knownGroupIds.add(groupOpenId);
                String content = d.has("content") ? d.get("content").getAsString().trim() : "";
                java.util.List<String> mentionedIds = new java.util.ArrayList<>();
                if (d.has("mentions")) {
                    JsonArray mentions = d.getAsJsonArray("mentions");
                    for (int i = 0; i < mentions.size(); i++) {
                        JsonObject m = mentions.get(i).getAsJsonObject();
                        String id = m.has("id") ? m.get("id").getAsString() : "";
                        String name = m.has("name") ? m.get("name").getAsString() : (m.has("nickname") ? m.get("nickname").getAsString() : "");
                        if (!id.isEmpty() && !name.isEmpty()) {
                            mentionedIds.add(id);
                            content = content.replace("<@" + id + ">", "@" + name);
                            nicknameCache.put(id, name);
                            MemberCache.updateNickname(id, name);
                        } else if (!id.isEmpty()) {
                            mentionedIds.add(id);
                        }
                    }
                }
                if (botMemberOpenId == null) {
                    String rawContent = d.has("content") ? d.get("content").getAsString() : "";
                    java.util.regex.Matcher matcher = java.util.regex.Pattern.compile("<@([A-Za-z0-9]+)>").matcher(rawContent);
                    java.util.List<String> rawIds = new java.util.ArrayList<>();
                    while (matcher.find()) {
                        rawIds.add(matcher.group(1));
                    }
                    if (rawIds.size() == 1) {
                        String id = rawIds.get(0);
                        if ("GROUP_AT_MESSAGE_CREATE".equals(t)) {
                            botMemberOpenId = id;
                            XingyueBot.LOGGER.info("Learned bot memberOpenId: {} from GROUP_AT_MESSAGE_CREATE", botMemberOpenId);
                        } else if (mentionedIds.isEmpty() || !mentionedIds.contains(id)) {
                            botMemberOpenId = id;
                            XingyueBot.LOGGER.info("Learned bot memberOpenId: {} from GROUP_MESSAGE_CREATE (heuristic)", botMemberOpenId);
                        }
                    }
                }
                boolean isAt;
                if (botMemberOpenId != null) {
                    isAt = mentionedIds.contains(botMemberOpenId) || content.contains("<@" + botMemberOpenId + ">");
                } else if ("GROUP_AT_MESSAGE_CREATE".equals(t)) {
                    isAt = true;
                } else {
                    isAt = content.matches("^<@[A-Za-z0-9]+>.*");
                }
                java.util.regex.Matcher remainingMatcher = java.util.regex.Pattern.compile("<@([A-Za-z0-9]+)>").matcher(content);
                while (remainingMatcher.find()) {
                    String rawId = remainingMatcher.group(1);
                    String nick = fetchNickname(groupOpenId, rawId);
                    if (!nick.isEmpty()) {
                        content = content.replace("<@" + rawId + ">", "@" + nick);
                    } else {
                        // Try local disk cache first
                        String cachedNick = MemberCache.getNickname(rawId);
                        if (!cachedNick.isEmpty()) {
                            content = content.replace("<@" + rawId + ">", "@" + cachedNick);
                            continue;
                        }
                        String qqNum = MemberCache.getQQNumber(rawId);
                        if (qqNum.isEmpty()) qqNum = fetchQQNumber(groupOpenId, rawId);
                        if (!qqNum.isEmpty()) {
                            content = content.replace("<@" + rawId + ">", "@" + qqNum);
                            MemberCache.update(rawId, "", qqNum);
                        } else {
                            content = content.replace("<@" + rawId + ">", "@" + rawId.substring(0, Math.min(6, rawId.length())));
                        }
                    }
                }
                String msgId = d.has("id") ? d.get("id").getAsString() : "";
                String memberOpenId = "";
                String nickname = "未知";
                if (d.has("author")) {
                    JsonObject author = d.getAsJsonObject("author");
                    memberOpenId = author.has("member_openid") ? author.get("member_openid").getAsString() : "";
                    if (author.has("nickname")) {
                        nickname = author.get("nickname").getAsString();
                    } else if (author.has("username")) {
                        nickname = author.get("username").getAsString();
                    }
                }
                if (memberOpenId.isEmpty()) return;
                knownMemberIds.add(memberOpenId);
                if (!nickname.equals("未知")) {
                    nicknameCache.put(memberOpenId, nickname);
                    MemberCache.updateNickname(memberOpenId, nickname);
                }
                String finalNick = nickname;
                String finalGroup = groupOpenId;
                String finalMember = memberOpenId;
                if (finalNick.equals("未知") || finalNick.isEmpty()) {
                    String fetched = fetchNickname(finalGroup, finalMember);
                    if (!fetched.isEmpty()) finalNick = fetched;
                }
                JsonArray attachArr = d.has("attachments") ? d.getAsJsonArray("attachments") : null;
                List<String> attachUrls = new java.util.ArrayList<>();
                if (attachArr != null) {
                    for (int i = 0; i < attachArr.size(); i++) {
                        JsonObject a = attachArr.get(i).getAsJsonObject();
                        if (a.has("url")) attachUrls.add(a.get("url").getAsString());
                    }
                }
                String replyMsgId = "";
                if (d.has("message_reference")) {
                    JsonObject ref = d.getAsJsonObject("message_reference");
                    if (ref.has("message_id")) replyMsgId = ref.get("message_id").getAsString();
                }
                if (!msgId.isEmpty()) {
                    if (processedMsgIds.contains(msgId)) return;
                    processedMsgIds.add(msgId);
                    if (processedMsgIds.size() > 1000) {
                        processedMsgIds.clear();
                    }
                    // 记下这轮的入站消息，MC→QQ 推送时据此走被动回复
                    lastInbound.put(finalGroup, new LastInbound(msgId, eventId, System.currentTimeMillis()));
                    if (lastInbound.size() > 500) lastInbound.clear();
                }
                if (onGroupMessage != null) {
                    log("[收到] " + finalNick + ": " + content.substring(0, Math.min(50, content.length())));
                    onGroupMessage.accept(new GroupMessageEvent(finalGroup, finalMember, finalNick, content, msgId, isAt, attachUrls, replyMsgId, eventId));
                }
            }
            case "GROUP_ADD_ROBOT" -> {
                if (d != null && d.has("group_openid")) {
                    String gid = d.get("group_openid").getAsString();
                    knownGroupIds.add(gid);
                    XingyueBot.LOGGER.info("Bot added to group: {}", gid);
                }
            }
            case "GROUP_DEL_ROBOT" -> {
                if (d != null && d.has("group_openid")) {
                    XingyueBot.LOGGER.info("Bot removed from group: {}", d.get("group_openid").getAsString());
                }
            }
        }
    }

    private class Listener implements WebSocket.Listener {
        private final StringBuilder buffer = new StringBuilder();

        @Override
        public void onOpen(WebSocket webSocket) {
            ws = webSocket;
            setConnected(true);
            webSocket.request(1);
        }

        @Override
        public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
            buffer.append(data);
            if (last) {
                String json = buffer.toString();
                buffer.setLength(0);
                try {
                    JsonObject payload = JsonParser.parseString(json).getAsJsonObject();
                    int op = payload.has("op") ? payload.get("op").getAsInt() : -1;

                    switch (op) {
                        case 10 -> {
                            XingyueBot.LOGGER.debug("QQ Bot Hello received");
                        log("已连接到 QQ 官方网关");
                            if (payload.has("d")) {
                                int interval = payload.getAsJsonObject("d").get("heartbeat_interval").getAsInt();
                                startHeartbeat(interval);
                            }
                            if (!sessionId.isEmpty()) {
                                sendResume();
                            } else {
                                sendIdentify();
                            }
                        }
                        case 0 -> handleDispatch(payload);
                        case 11 -> lastAckAt = System.currentTimeMillis();
                        case 7 -> {
                            XingyueBot.LOGGER.debug("Server requested reconnect");
                            cancelReconnect();
                            scheduler.execute(() -> { disconnect(); connect(); });
                        }
                        case 9 -> {
                            XingyueBot.LOGGER.debug("Invalid session, re-identifying");
                            sessionId = "";
                            scheduler.execute(() -> { disconnect(); connect(); });
                        }
                    }
                } catch (java.util.concurrent.RejectedExecutionException ree) {
                    XingyueBot.LOGGER.debug("Scheduler rejected task (server shutting down)");
                } catch (Exception e) {
                    XingyueBot.LOGGER.error("Failed to parse gateway message: {}", e.getMessage());
                }
            }
            webSocket.request(1);
            return null;
        }

        @Override
        public CompletionStage<?> onClose(WebSocket webSocket, int statusCode, String reason) {
            setConnected(false);
            ws = null;
            XingyueBot.LOGGER.debug("QQ Bot WebSocket closed: code={}, reason={}", statusCode, reason);
            log("WebSocket 断开 (" + statusCode + "/" + reason + ")");
            scheduleReconnect();
            return null;
        }

        @Override
        public void onError(WebSocket webSocket, Throwable error) {
            setConnected(false);
            ws = null;
            XingyueBot.LOGGER.error("QQ Bot WebSocket error: {}", error.getMessage());
            scheduleReconnect();
        }
    }
}
