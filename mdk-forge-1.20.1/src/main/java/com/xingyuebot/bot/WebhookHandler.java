package com.xingyuebot.bot;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.xingyuebot.Config;
import com.xingyuebot.XingyueBot;
import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters;
import org.bouncycastle.crypto.params.Ed25519PublicKeyParameters;
import org.bouncycastle.crypto.signers.Ed25519Signer;

import java.nio.charset.StandardCharsets;
import java.util.Map;

/**
 * QQ 开放平台事件订阅（Webhook）接入。
 *
 * <p>参考 QQ 官方文档：
 * <a href="https://bot.q.qq.com/wiki/develop/api-v2/dev-prepare/event-emit/webhook.html">Webhook 方式</a>。
 *
 * <p>协议要点（来自官方文档）：
 * <ul>
 *   <li><b>密钥派生</b>：Ed25519 密钥对完全由 <b>Bot Secret（即 AppSecret/qqBotAppSecret）</b> 派生，
 *       <b>不需要下载单独的密钥对</b>。计算方式：把 secret 字符串 repeat 直到长度 ≥ 32，取前 32 字节作 seed，
 *       由 seed 生成 Ed25519 私钥（并推出公钥）。</li>
 *   <li><b>握手（op=13，URL 验证）</b>：收到 {@code {"d":{"plain_token":"...","event_ts":"..."},"op":13}}，
 *       返回 {@code {"op":13,"d":{"plain_token":"<原样>","signature":"<hex>"}}}，
 *       其中 {@code signature} = Ed25519 私钥对 <b>{@code event_ts + plain_token}</b>（直接拼接、无分隔符）的签名 hex。</li>
 *   <li><b>事件（op=0）验签</b>：用派生公钥验证 header {@code X-Signature-Ed25519} 对
 *       <b>{@code X-Signature-Timestamp + rawBody}</b>（直接拼接）的签名，并校验时间戳新鲜度。</li>
 * </ul>
 */
public final class WebhookHandler {

    private WebhookHandler() {}

    private static final int MAX_BODY_BYTES = 2 * 1024 * 1024;
    private static final int ED25519_SEED_SIZE = 32;
    private static final long TIMESTAMP_WINDOW_SECONDS = 300;

    /** 启动时预热：预加载 BouncyCastle 类并派生一次密钥，避免首次回调因 JIT 冷启动超时。 */
    public static void warmup() {
        try {
            long t0 = System.currentTimeMillis();
            deriveKeyPair("warmup-secret");
            bytesToHex(new byte[64]);
            XingyueBot.LOGGER.info("QBot webhook crypto warmup done in {}ms", System.currentTimeMillis() - t0);
        } catch (Throwable e) {
            XingyueBot.LOGGER.warn("QBot webhook crypto warmup failed: {}", e.getMessage());
        }
    }

    /** 由 AppSecret 派生确定性密钥对（官方算法：secret repeat 到 32 字节作 seed）。 */
    private static KeyPair deriveKeyPair(String secret) {
        String seed = padSeed(secret == null ? "" : secret);
        byte[] seedBytes = seed.getBytes(StandardCharsets.UTF_8);
        Ed25519PrivateKeyParameters priv = new Ed25519PrivateKeyParameters(seedBytes, 0);
        Ed25519PublicKeyParameters pub = priv.generatePublicKey();
        return new KeyPair(pub, priv);
    }

    /** secret repeat 到 ≥ 32 字节，取前 32 字节。 */
    private static String padSeed(String secret) {
        String s = secret;
        int guard = 0;
        while (s.length() < ED25519_SEED_SIZE && guard++ < 20) {
            s = s + s;
        }
        return s.substring(0, ED25519_SEED_SIZE);
    }

    private static byte[] bytesFromHex(String hex) {
        int n = hex.length() / 2;
        byte[] out = new byte[n];
        for (int i = 0; i < n; i++) out[i] = (byte) Integer.parseInt(hex.substring(i * 2, i * 2 + 2), 16);
        return out;
    }

    private static String bytesToHex(byte[] bytes) {
        StringBuilder sb = new StringBuilder();
        for (byte b : bytes) sb.append(String.format("%02x", b));
        return sb.toString();
    }

    /** 用私钥对给定字符串（UTF-8）签名，返回 hex。 */
    private static String sign(Ed25519PrivateKeyParameters priv, String data) {
        Ed25519Signer signer = new Ed25519Signer();
        signer.init(true, priv);
        signer.update(data.getBytes(StandardCharsets.UTF_8), 0, data.getBytes(StandardCharsets.UTF_8).length);
        return bytesToHex(signer.generateSignature());
    }

    /** 用公钥验签（hex 签名字符串 + UTF-8 字符串数据）。 */
    private static boolean verify(Ed25519PublicKeyParameters pub, String signatureHex, String data) {
        try {
            byte[] sig = bytesFromHex(signatureHex);
            Ed25519Signer signer = new Ed25519Signer();
            signer.init(false, pub);
            byte[] msg = data.getBytes(StandardCharsets.UTF_8);
            signer.update(msg, 0, msg.length);
            return signer.verifySignature(sig);
        } catch (Exception e) {
            return false;
        }
    }

    private static String caseInsensitiveGet(Map<String, String> headers, String name) {
        if (headers == null) return null;
        for (Map.Entry<String, String> e : headers.entrySet()) {
            if (e.getKey() != null && e.getKey().equalsIgnoreCase(name)) return e.getValue();
        }
        return null;
    }

    /**
     * 处理一次回调请求。
     *
     * @param method  请求方法（GET/POST），实际 QQ 回调为 POST
     * @param headers 请求头（键大小写不敏感）
     * @param rawBody 请求体（UTF-8 字符串）
     */
    public static Result handle(String method, Map<String, String> headers, String rawBody) {
        // 诊断日志：记录 QQ 回调完整请求，便于排查验签与握手。
        try {
            StringBuilder hb = new StringBuilder();
            if (headers != null) {
                for (Map.Entry<String, String> e : headers.entrySet()) hb.append(e.getKey()).append('=').append(e.getValue()).append(' ');
            }
            XingyueBot.LOGGER.info("QBot callback request: method={} headers=[{}] body={}",
                    method, hb, rawBody == null ? "<null>" : rawBody.substring(0, Math.min(500, rawBody.length())));
        } catch (Exception ignored) {}

        if (!"POST".equalsIgnoreCase(method)) {
            return Result.error(405, "method not allowed");
        }
        if (!Config.qbotWebhookEnabled) {
            return Result.error(403, "webhook disabled");
        }
        if (rawBody == null || rawBody.isEmpty()) {
            return Result.error(400, "empty body");
        }
        if (rawBody.length() > MAX_BODY_BYTES) {
            return Result.error(413, "body too large");
        }

        JsonObject payload;
        try {
            payload = JsonParser.parseString(rawBody).getAsJsonObject();
        } catch (Exception e) {
            return Result.error(400, "bad json");
        }

        int op = payload.has("op") ? payload.get("op").getAsInt() : 0;

        // 会话密钥由 AppSecret 派生。
        String secret = Config.qqBotAppSecret;
        if (secret == null || secret.isEmpty()) {
            XingyueBot.LOGGER.error("QBot callback: AppSecret (qqBotAppSecret) not configured; required to derive Ed25519 key");
            return Result.error(500, "AppSecret not configured");
        }
        KeyPair kp = deriveKeyPair(secret);
        // 诊断:记录调用方 AppID 与派生公钥,便于核对与平台是否一致。
        XingyueBot.LOGGER.info("QBot callback: X-Bot-Appid={} derivedPublicKey={}", caseInsensitiveGet(headers, "X-Bot-Appid"), bytesToHex(kp.publicKey.getEncoded()));

        // 1) 握手 op=13：用私钥签名 event_ts + plain_token（直接拼接）。
        if (op == 13) {
            return handleHandshake(kp, payload);
        }

        // 2) 事件验签 op=0（防伪造）：用派生公钥验证 timestamp + body，并校验时间戳窗口。
        String sigHeader = caseInsensitiveGet(headers, "X-Signature-Ed25519");
        String tsHeader = caseInsensitiveGet(headers, "X-Signature-Timestamp");
        if (sigHeader == null || sigHeader.isEmpty() || tsHeader == null || tsHeader.isEmpty()) {
            XingyueBot.LOGGER.warn("QBot event rejected: missing signature/timestamp (op={})", op);
            return Result.error(403, "missing signature");
        }
        try {
            long ts = Long.parseLong(tsHeader);
            long now = System.currentTimeMillis() / 1000L;
            if (Math.abs(now - ts) > TIMESTAMP_WINDOW_SECONDS) {
                XingyueBot.LOGGER.warn("QBot event rejected: stale timestamp {} (now {})", ts, now);
                return Result.error(403, "stale timestamp");
            }
        } catch (NumberFormatException e) {
            return Result.error(403, "bad timestamp");
        }
        if (!verify(kp.publicKey, sigHeader, tsHeader + rawBody)) {
            XingyueBot.LOGGER.warn("QBot event rejected: Ed25519 signature mismatch (op={})", op);
            return Result.error(403, "bad signature");
        }

        // 3) 事件分发。
        try {
            QQBotClient client = XingyueBot.qqBotClient;
            if (client != null) {
                client.handleDispatch(payload);
            } else {
                XingyueBot.LOGGER.debug("QBot event received but no QQ client active; skipped");
            }
        } catch (Exception e) {
            XingyueBot.LOGGER.warn("QBot event dispatch failed: {}", e.getMessage());
        }
        return Result.ok();
    }

    private static Result handleHandshake(KeyPair kp, JsonObject payload) {
        try {
            JsonObject d = payload.has("d") && payload.get("d").isJsonObject()
                    ? payload.getAsJsonObject("d") : null;
            if (d == null || !d.has("plain_token") || !d.has("event_ts")) {
                return Result.error(400, "bad handshake payload");
            }
            String plainToken = d.get("plain_token").getAsString();
            // event_ts 可能是字符串（"1725442341"）或数字（1725442341），统一转字符串。
            String eventTs = d.get("event_ts").isJsonPrimitive() ? d.get("event_ts").getAsString() : "";

            String toSign = eventTs + plainToken;   // 官方：直接拼接，无分隔符
            String signature = sign(kp.privateKey, toSign);

            // 官方返回结构：顶层 {"plain_token":...,"signature":...}（不带 op/d 包装）。
            JsonObject resp = new JsonObject();
            resp.addProperty("plain_token", plainToken);
            resp.addProperty("signature", signature);
            XingyueBot.LOGGER.info("QBot handshake signed: plain_token={} signature_len={}", plainToken, signature.length());
            return Result.json(200, resp.toString());
        } catch (Exception e) {
            XingyueBot.LOGGER.error("QBot handshake error: {}", e.getMessage());
            return Result.error(500, "handshake error");
        }
    }

    /** 派生出的密钥对。 */
    private static final class KeyPair {
        final Ed25519PublicKeyParameters publicKey;
        final Ed25519PrivateKeyParameters privateKey;
        KeyPair(Ed25519PublicKeyParameters publicKey, Ed25519PrivateKeyParameters privateKey) {
            this.publicKey = publicKey;
            this.privateKey = privateKey;
        }
    }

    /** 一次回调的处理结果（HTTP 状态码 + 响应体）。 */
    public static final class Result {
        public final int statusCode;
        public final String body;
        public Result(int statusCode, String body) {
            this.statusCode = statusCode;
            this.body = body;
        }
        private static Result ok() {
            return new Result(200, "{\"status\":1}");
        }
        private static Result json(int code, String body) {
            return new Result(code, body);
        }
        private static Result error(int code, String msg) {
            return new Result(code, msg);
        }
    }
}
