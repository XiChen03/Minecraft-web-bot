package com.xingyuebot.bot;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.xingyuebot.Config;
import com.xingyuebot.XingyueBot;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * NapCatQQ client using OneBot V11 protocol.
 * Extends QQBotClient to reuse its event types and callback infrastructure.
 */
public class NapCatClient extends QQBotClient {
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
    private final ScheduledExecutorService napScheduler = Executors.newScheduledThreadPool(2);
    private volatile boolean napConnected = false;
    private volatile boolean napStopped = false;
    private java.net.http.WebSocket ws;

    public NapCatClient() {
        super();
    }

    @Override
    public void connect() {
        if (napStopped) return;
        String wsUrl = Config.napcatqqWsUrl;
        if (wsUrl == null || wsUrl.isEmpty()) wsUrl = "ws://127.0.0.1:3001";
        // Append token if configured (OneBot V11 auth)
        String token = Config.napcatqqToken;
        String targetUrl = wsUrl;
        if (token != null && !token.isEmpty()) {
            targetUrl = wsUrl + (wsUrl.contains("?") ? "&" : "?") + "access_token=" + token;
        }
        final String finalUrl = targetUrl;
        napScheduler.execute(() -> {
            try {
                XingyueBot.LOGGER.info("NapCat connecting to {}...", finalUrl);
                log("正在连接 " + finalUrl + " ...");
                HttpClient client = HttpClient.newHttpClient();
                CompletableFuture<java.net.http.WebSocket> future = client.newWebSocketBuilder()
                        .connectTimeout(Duration.ofSeconds(10))
                        .buildAsync(URI.create(finalUrl), new OneBotListener());
                ws = future.get(10, TimeUnit.SECONDS);
                napConnected = true;
                XingyueBot.LOGGER.info("NapCat connected to {}", finalUrl);
                log("已连接 ✅");
            } catch (Exception e) {
                XingyueBot.LOGGER.warn("NapCat connection failed: {}", e.getMessage());
                log("连接失败 ❌ " + e.getMessage());
                napConnected = false;
                scheduleReconnect();
            }
        });
    }

    @Override
    public void disconnect() {
        if (ws != null) {
            ws.sendClose(1000, "user disconnect");
            ws = null;
        }
        napConnected = false;
    }

    @Override
    public void stop() {
        napStopped = true;
        disconnect();
        napScheduler.shutdownNow();
    }

    @Override
    public boolean isConnected() {
        return napConnected;
    }

    @Override
    public void sendGroupMessage(String groupOpenId, String message) {
        sendGroupMessage(groupOpenId, message, "", "");
    }

    @Override
    public void sendGroupMessage(String groupOpenId, String message, String msgId, String eventId) {
        if (!napConnected || groupOpenId == null || groupOpenId.isEmpty()) return;
        // Only send to configured groups (QQ official mode uses openID, NapCat uses QQ numbers)
        // NapCat auto-accepts all groups, so skip this check
        log("[发送] 群" + groupOpenId + ": " + message.substring(0, Math.min(40, message.length())));
        try {
            napScheduler.execute(() -> {
                try {
                    String clean = message.replaceAll("§[0-9a-fklmnor]", "");
                    String httpUrl = Config.napcatqqHttpUrl;
                    if (httpUrl == null || httpUrl.isEmpty()) httpUrl = "http://127.0.0.1:3000";
                    URI uri = URI.create(httpUrl + "/send_group_msg");
                    String body = "{\"group_id\":" + groupOpenId + ",\"message\":\"" + escapeJson(clean) + "\"}";
                    HttpRequest.Builder reqBuilder = HttpRequest.newBuilder()
                            .uri(uri).header("Content-Type", "application/json");
                    String httpToken = Config.napcatqqHttpToken;
                    if (httpToken != null && !httpToken.isEmpty()) reqBuilder.header("Authorization", "Bearer " + httpToken);
                    HttpRequest request = reqBuilder
                            .timeout(Duration.ofSeconds(5))
                            .POST(HttpRequest.BodyPublishers.ofString(body)).build();
                    HttpClient client = HttpClient.newHttpClient();
                    HttpResponse<String> resp = client.send(request, HttpResponse.BodyHandlers.ofString());
                    if (resp.statusCode() != 200) {
                        XingyueBot.LOGGER.warn("NapCat send group msg failed: {} {}", resp.statusCode(), resp.body());
                    }
                } catch (Exception e) {
                    XingyueBot.LOGGER.debug("NapCat send error: {}", e.getMessage());
                }
            });
        } catch (java.util.concurrent.RejectedExecutionException ignored) {}
    }

    /** 使用 OneBot segment 发送图片和可选说明文字。返回是否成功入队发送。 */
    public boolean sendGroupImage(String groupOpenId, byte[] imageBytes, String caption, String msgId, String eventId) {
        if (!napConnected || groupOpenId == null || groupOpenId.isEmpty() || imageBytes == null || imageBytes.length == 0) return false;
        try {
            napScheduler.execute(() -> {
                try {
                    String httpUrl = Config.napcatqqHttpUrl;
                    if (httpUrl == null || httpUrl.isEmpty()) httpUrl = "http://127.0.0.1:3000";
                    URI uri = URI.create(httpUrl + "/send_group_msg");
                    String base64 = java.util.Base64.getEncoder().encodeToString(imageBytes);
                    String text = caption == null ? "" : caption.replaceAll("§[0-9a-fklmnor]", "");
                    String message = "[{\"type\":\"image\",\"data\":{\"file\":\"base64://" + base64 + "\"}}";
                    if (!text.isBlank()) message += ", {\"type\":\"text\",\"data\":{\"text\":\"" + escapeJson(text) + "\"}}";
                    message += "]";
                    String body = "{\"group_id\":" + groupOpenId + ",\"message\":" + message + "}";
                    HttpRequest.Builder reqBuilder = HttpRequest.newBuilder().uri(uri).header("Content-Type", "application/json");
                    String httpToken = Config.napcatqqHttpToken;
                    if (httpToken != null && !httpToken.isEmpty()) reqBuilder.header("Authorization", "Bearer " + httpToken);
                    HttpRequest request = reqBuilder.timeout(Duration.ofSeconds(15)).POST(HttpRequest.BodyPublishers.ofString(body)).build();
                    HttpResponse<String> resp = HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());
                    if (resp.statusCode() != 200 && resp.statusCode() != 204) XingyueBot.LOGGER.warn("NapCat send group image failed: {} {}", resp.statusCode(), resp.body());
                } catch (Exception e) {
                    XingyueBot.LOGGER.error("Failed to send NapCat group image: {}", e.getMessage());
                }
            });
        } catch (java.util.concurrent.RejectedExecutionException ignored) {
            return false;
        }
        return true;
    }

    @Override
    public void sendC2CMessage(String userOpenId, String message) {
        if (!napConnected || userOpenId == null) return;
        try {
            napScheduler.execute(() -> {
                try {
                    String clean = message.replaceAll("§[0-9a-fklmnor]", "");
                    String httpUrl = Config.napcatqqHttpUrl;
                    if (httpUrl == null || httpUrl.isEmpty()) httpUrl = "http://127.0.0.1:3000";
                    URI uri = URI.create(httpUrl + "/send_private_msg");
                    String body = "{\"user_id\":" + userOpenId + ",\"message\":\"" + escapeJson(clean) + "\"}";
                    HttpRequest.Builder reqBuilder2 = HttpRequest.newBuilder()
                            .uri(uri).header("Content-Type", "application/json");
                    String httpToken2 = Config.napcatqqHttpToken;
                    if (httpToken2 != null && !httpToken2.isEmpty()) reqBuilder2.header("Authorization", "Bearer " + httpToken2);
                    HttpRequest request = reqBuilder2
                            .timeout(Duration.ofSeconds(5))
                            .POST(HttpRequest.BodyPublishers.ofString(body)).build();
                    HttpClient client = HttpClient.newHttpClient();
                    HttpResponse<String> resp = client.send(request, HttpResponse.BodyHandlers.ofString());
                    if (resp.statusCode() != 200) {
                        XingyueBot.LOGGER.debug("NapCat send private msg failed: {} {}", resp.statusCode(), resp.body());
                    }
                } catch (Exception e) {
                    XingyueBot.LOGGER.debug("NapCat send private error: {}", e.getMessage());
                }
            });
        } catch (java.util.concurrent.RejectedExecutionException ignored) {}
    }

    @Override
    public String fetchNickname(String groupOpenId, String memberOpenId) {
        try {
            String httpUrl = Config.napcatqqHttpUrl;
            if (httpUrl == null || httpUrl.isEmpty()) httpUrl = "http://127.0.0.1:3000";
            URI uri = URI.create(httpUrl + "/get_group_member_info?group_id=" + groupOpenId + "&user_id=" + memberOpenId);
            HttpRequest request = HttpRequest.newBuilder().uri(uri).timeout(Duration.ofSeconds(3)).GET().build();
            HttpResponse<String> resp = HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() == 200) {
                JsonObject json = JsonParser.parseString(resp.body()).getAsJsonObject();
                if (json.has("data")) {
                    JsonObject data = json.getAsJsonObject("data");
                    String nick = data.has("card") && !data.get("card").getAsString().isEmpty()
                            ? data.get("card").getAsString() : data.get("nickname").getAsString();
                    return nick;
                }
            }
        } catch (Exception ignored) {}
        return "";
    }

    @Override
    public String fetchQQNumber(String groupOpenId, String memberOpenId) {
        try {
            String httpUrl = Config.napcatqqHttpUrl;
            if (httpUrl == null || httpUrl.isEmpty()) httpUrl = "http://127.0.0.1:3000";
            URI uri = URI.create(httpUrl + "/get_group_member_info?group_id=" + groupOpenId + "&user_id=" + memberOpenId);
            HttpRequest request = HttpRequest.newBuilder().uri(uri).timeout(Duration.ofSeconds(3)).GET().build();
            HttpResponse<String> resp = HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() == 200) {
                JsonObject json = JsonParser.parseString(resp.body()).getAsJsonObject();
                if (json.has("data")) {
                    JsonObject data = json.getAsJsonObject("data");
                    return data.get("user_id").getAsString();
                }
            }
        } catch (Exception ignored) {}
        return "";
    }

    // ---- OneBot V11 HTTP API helpers ----

    private String httpBase() {
        String url = Config.napcatqqHttpUrl;
        return (url != null && !url.isEmpty()) ? url : "http://127.0.0.1:3000";
    }

    private HttpRequest.Builder httpReq(URI uri) {
        HttpRequest.Builder b = HttpRequest.newBuilder().uri(uri).header("Content-Type", "application/json");
        String token = Config.napcatqqHttpToken;
        if (token != null && !token.isEmpty()) b.header("Authorization", "Bearer " + token);
        return b;
    }

    private String httpPost(String endpoint, String body) {
        try {
            URI uri = URI.create(httpBase() + endpoint);
            HttpResponse<String> resp = HttpClient.newHttpClient().send(
                httpReq(uri).timeout(Duration.ofSeconds(5)).POST(HttpRequest.BodyPublishers.ofString(body)).build(),
                HttpResponse.BodyHandlers.ofString());
            return resp.body();
        } catch (Exception e) { return null; }
    }

    private String httpGet(String endpoint) {
        try {
            URI uri = URI.create(httpBase() + endpoint);
            HttpResponse<String> resp = HttpClient.newHttpClient().send(
                httpReq(uri).timeout(Duration.ofSeconds(5)).GET().build(),
                HttpResponse.BodyHandlers.ofString());
            return resp.body();
        } catch (Exception e) { return null; }
    }

    // ---- OneBot V11 API methods ----

    /** send_private_msg - 发送私聊消息 */
    public void sendPrivateMsg(long userId, String message) {
        httpPost("/send_private_msg", "{\"user_id\":" + userId + ",\"message\":\"" + escapeJson(message) + "\"}");
    }

    /** send_group_msg - 发送群消息 */
    public void sendGroupMsg(long groupId, String message) {
        httpPost("/send_group_msg", "{\"group_id\":" + groupId + ",\"message\":\"" + escapeJson(message) + "\"}");
    }

    /** send_like - 发送好友赞 */
    public void sendLike(long userId, int times) {
        httpPost("/send_like", "{\"user_id\":" + userId + ",\"times\":" + times + "}");
    }

    /** set_group_kick - 群组踢人，返回响应文本用于判断结果 */
    public String setGroupKick(long groupId, long userId, boolean rejectAdd) {
        return httpPost("/set_group_kick", "{\"group_id\":" + groupId + ",\"user_id\":" + userId + ",\"reject_add_request\":" + rejectAdd + "}");
    }

    @Override
    public void kickMember(String groupOpenId, String memberOpenId) {
        try {
            long gid = Long.parseLong(groupOpenId);
            long uid = Long.parseLong(memberOpenId);
            XingyueBot.LOGGER.info("NapCat kick: group={}, user={}", gid, uid);
            setGroupKick(gid, uid, false);
        } catch (NumberFormatException e) {
            XingyueBot.LOGGER.warn("NapCat kick failed to parse IDs: {} {}", groupOpenId, memberOpenId);
        }
    }

    /** set_group_ban - 群组单人禁言 */
    public void setGroupBan(long groupId, long userId, int duration) {
        httpPost("/set_group_ban", "{\"group_id\":" + groupId + ",\"user_id\":" + userId + ",\"duration\":" + duration + "}");
    }

    /** set_group_whole_ban - 群组全员禁言 */
    public void setGroupWholeBan(long groupId, boolean enable) {
        httpPost("/set_group_whole_ban", "{\"group_id\":" + groupId + ",\"enable\":" + enable + "}");
    }

    /** set_group_admin - 群组设置管理员 */
    public void setGroupAdmin(long groupId, long userId, boolean enable) {
        httpPost("/set_group_admin", "{\"group_id\":" + groupId + ",\"user_id\":" + userId + ",\"enable\":" + enable + "}");
    }

    /** set_group_card - 设置群名片 */
    public void setGroupCard(long groupId, long userId, String card) {
        httpPost("/set_group_card", "{\"group_id\":" + groupId + ",\"user_id\":" + userId + ",\"card\":\"" + escapeJson(card) + "\"}");
    }

    /** set_group_name - 设置群名 */
    public void setGroupName(long groupId, String name) {
        httpPost("/set_group_name", "{\"group_id\":" + groupId + ",\"group_name\":\"" + escapeJson(name) + "\"}");
    }

    /** set_group_leave - 退出群组 */
    public void setGroupLeave(long groupId, boolean dismiss) {
        httpPost("/set_group_leave", "{\"group_id\":" + groupId + ",\"is_dismiss\":" + dismiss + "}");
    }

    /** get_group_member_info - 获取群成员信息 */
    public JsonObject getGroupMemberInfo(long groupId, long userId) {
        String resp = httpGet("/get_group_member_info?group_id=" + groupId + "&user_id=" + userId);
        if (resp != null) try {
            JsonObject json = JsonParser.parseString(resp).getAsJsonObject();
            if (json.has("data")) return json.getAsJsonObject("data");
        } catch (Exception ignored) {}
        return null;
    }

    /** get_group_list - 获取群列表 */
    public JsonArray getGroupList() {
        String resp = httpGet("/get_group_list");
        if (resp != null) try {
            JsonObject json = JsonParser.parseString(resp).getAsJsonObject();
            if (json.has("data")) return json.getAsJsonArray("data");
        } catch (Exception ignored) {}
        return new JsonArray();
    }

    /** get_group_info - 获取群信息 */
    public JsonObject getGroupInfo(long groupId) {
        String resp = httpGet("/get_group_info?group_id=" + groupId);
        if (resp != null) try {
            JsonObject json = JsonParser.parseString(resp).getAsJsonObject();
            if (json.has("data")) return json.getAsJsonObject("data");
        } catch (Exception ignored) {}
        return null;
    }

    /** get_login_info - 获取登录号信息 */
    public JsonObject getLoginInfo() {
        String resp = httpGet("/get_login_info");
        if (resp != null) try {
            JsonObject json = JsonParser.parseString(resp).getAsJsonObject();
            if (json.has("data")) return json.getAsJsonObject("data");
        } catch (Exception ignored) {}
        return null;
    }

    // ---- WebSocket Listener ----

    private class OneBotListener implements java.net.http.WebSocket.Listener {
        private final StringBuilder messageBuffer = new StringBuilder();

        @Override
        public void onOpen(java.net.http.WebSocket webSocket) {
            webSocket.request(Long.MAX_VALUE);
        }

        @Override
        public CompletionStage<?> onText(java.net.http.WebSocket webSocket, CharSequence data, boolean last) {
            messageBuffer.append(data);
            if (last) {
                String full = messageBuffer.toString();
                messageBuffer.setLength(0);
                try {
                    JsonObject json = JsonParser.parseString(full).getAsJsonObject();
                    String postType = json.has("post_type") ? json.get("post_type").getAsString() : "";
                    if ("message".equals(postType)) {
                        handleMessage(json);
                    } else if ("meta_event".equals(postType)) {
                        String metaType = json.has("meta_event_type") ? json.get("meta_event_type").getAsString() : "";
                        if ("lifecycle".equals(metaType)) {
                            XingyueBot.LOGGER.info("NapCat lifecycle: {}", json.get("sub_type").getAsString());
                        }
                    }
                } catch (Exception e) {
                    XingyueBot.LOGGER.debug("NapCat parse: {}", e.getMessage());
                }
            }
            webSocket.request(Long.MAX_VALUE);
            return CompletableFuture.completedFuture(null);
        }

        @Override
        public void onError(java.net.http.WebSocket webSocket, Throwable error) {
            XingyueBot.LOGGER.warn("NapCat WS error: {}", error.getMessage());
            napConnected = false;
            scheduleReconnect();
        }

        @Override
        public CompletionStage<?> onClose(java.net.http.WebSocket webSocket, int statusCode, String reason) {
            XingyueBot.LOGGER.info("NapCat WS closed: {}/{}", statusCode, reason);
            napConnected = false;
            log("WebSocket 断开 (" + statusCode + "/" + reason + ")");
            scheduleReconnect();
            return CompletableFuture.completedFuture(null);
        }
    }

    private void handleMessage(JsonObject json) {
        String messageType = json.has("message_type") ? json.get("message_type").getAsString() : "";
        long groupId = json.has("group_id") ? json.get("group_id").getAsLong() : 0;
        long userId = json.has("user_id") ? json.get("user_id").getAsLong() : 0;
        String rawMessage = json.has("raw_message") ? json.get("raw_message").getAsString() : "";
        // Track group and member for real-time detection
        String groupStr = String.valueOf(groupId);
        String userStr = String.valueOf(userId);
        if (groupId != 0) getKnownGroupIds().add(groupStr);
        if (userId != 0) getKnownMemberIds().add(userStr);
        // If raw_message is empty (array format), build text from message array
        if (rawMessage.isEmpty() && json.has("message")) {
            try {
                StringBuilder sb = new StringBuilder();
                JsonArray msgArr = json.getAsJsonArray("message");
                for (int i = 0; i < msgArr.size(); i++) {
                    JsonObject seg = msgArr.get(i).getAsJsonObject();
                    if (seg.has("type") && "text".equals(seg.get("type").getAsString())) {
                        JsonObject data = seg.getAsJsonObject("data");
                        if (data.has("text")) sb.append(data.get("text").getAsString());
                    }
                }
                rawMessage = sb.toString();
            } catch (Exception ignored) {}
        }
        String senderNick = "";
        if (json.has("sender")) {
            JsonObject sender = json.getAsJsonObject("sender");
            senderNick = sender.has("card") && !sender.get("card").getAsString().isEmpty()
                    ? sender.get("card").getAsString() : sender.has("nickname") ? sender.get("nickname").getAsString() : "";
        }
        String msgId = json.has("message_id") ? String.valueOf(json.get("message_id").getAsLong()) : "";
        String selfId = json.has("self_id") ? String.valueOf(json.get("self_id").getAsLong()) : "";

        List<String> attachments = new ArrayList<>();
        boolean isAt = false;
        if (json.has("message")) {
            String messageStr = json.get("message").toString();
            if (messageStr.contains("\"type\":\"at\"")) {
                try {
                    JsonArray msgArr = json.getAsJsonArray("message");
                    for (int i = 0; i < msgArr.size(); i++) {
                        JsonObject seg = msgArr.get(i).getAsJsonObject();
                        if ("at".equals(seg.get("type").getAsString())) {
                            JsonObject data = seg.getAsJsonObject("data");
                            String qq = data.has("qq") ? data.get("qq").getAsString() : "";
                            if (!qq.isEmpty() && qq.equals(selfId)) isAt = true;
                        }
                    }
                } catch (Exception ignored) {}
            }
            if (messageStr.contains("\"type\":\"image\"")) {
                try {
                    JsonArray msgArr = json.getAsJsonArray("message");
                    for (int i = 0; i < msgArr.size(); i++) {
                        JsonObject seg = msgArr.get(i).getAsJsonObject();
                        if ("image".equals(seg.get("type").getAsString())) {
                            JsonObject data = seg.getAsJsonObject("data");
                            if (data.has("url")) attachments.add(data.get("url").getAsString());
                        }
                    }
                } catch (Exception ignored) {}
            }
        }

        if ("group".equals(messageType)) {
            // Replace CQ:at codes with @nickname
            if (rawMessage.contains("[CQ:at,")) {
                java.util.regex.Matcher atMatcher = java.util.regex.Pattern.compile("\\[CQ:at,qq=(\\d+)\\]").matcher(rawMessage);
                StringBuffer sb = new StringBuffer();
                while (atMatcher.find()) {
                    String qq = atMatcher.group(1);
                    String nick = fetchNickname(String.valueOf(groupId), qq);
                    atMatcher.appendReplacement(sb, java.util.regex.Matcher.quoteReplacement("@" + (nick.isEmpty() ? qq : nick)));
                }
                atMatcher.appendTail(sb);
                rawMessage = sb.toString();
            }
            log("[收到] 群" + groupId + " | " + senderNick + ": " + rawMessage.substring(0, Math.min(50, rawMessage.length())));
            if (onGroupMessage != null) {
                onGroupMessage.accept(new QQBotClient.GroupMessageEvent(
                        String.valueOf(groupId), String.valueOf(userId), senderNick,
                        rawMessage, msgId, isAt, attachments, "", ""
                ));
            }
        } else if ("private".equals(messageType)) {
            if (onC2CMessage != null) {
                onC2CMessage.accept(new QQBotClient.C2CMessageEvent(
                        String.valueOf(userId), senderNick, rawMessage, msgId, attachments
                ));
            }
        }
    }

    private void scheduleReconnect() {
        if (napStopped) return;
        napScheduler.schedule(() -> {
            if (!napStopped) {
                XingyueBot.LOGGER.info("NapCat reconnecting...");
                connect();
            }
        }, 5, TimeUnit.SECONDS);
    }

    private static String escapeJson(String s) {
        return s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n").replace("\r", "\\r").replace("\t", "\\t");
    }
}