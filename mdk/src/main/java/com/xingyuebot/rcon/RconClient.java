package com.xingyuebot.rcon;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.Closeable;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Minecraft RCON v3 客户端。
 * 协议：TCP，包 = [length:4BE][requestId:4BE][type:4BE][payload UTF-8][\0\0]。
 * 同一连接上命令需串行（请求-响应配对），这里用同步锁保证。
 */
public class RconClient implements Closeable {
    private static final Logger LOGGER = LoggerFactory.getLogger(RconClient.class);

    public static final int TYPE_RESPONSE = 0;
    public static final int TYPE_COMMAND = 2;
    public static final int TYPE_LOGIN = 3;

    private final String host;
    private final int port;
    private final String password;
    private final long timeoutMs;

    private Socket socket;
    private DataInputStream in;
    private DataOutputStream out;
    private final AtomicInteger reqId = new AtomicInteger(1);
    private final Object cmdLock = new Object();
    private volatile boolean connected;

    public RconClient(String host, int port, String password, long timeoutMs) {
        this.host = host;
        this.port = port;
        this.password = password == null ? "" : password;
        this.timeoutMs = timeoutMs;
    }

    /** 建立连接并完成认证。 */
    public synchronized boolean connect() throws IOException {
        closeQuietly();
        socket = new Socket();
        socket.connect(new InetSocketAddress(host, port), (int) Math.min(timeoutMs, 10000));
        socket.setSoTimeout((int) Math.min(timeoutMs, 10000));
        socket.setTcpNoDelay(true);
        in = new DataInputStream(socket.getInputStream());
        out = new DataOutputStream(socket.getOutputStream());

        int id = reqId.getAndIncrement();
        sendPacket(id, TYPE_LOGIN, password);
        RconResponse resp = readResponse(id);
        connected = resp != null && resp.requestId != -1;
        if (!connected) {
            closeQuietly();
            return false;
        }
        return true;
    }

    public boolean isConnected() { return connected && socket != null && socket.isConnected() && !socket.isClosed(); }

    /**
     * 发送一条命令并等待服务器响应。线程安全（串行）。
     * @return 服务器返回的文本，失败/超时返回 null。
     */
    public String sendSync(String command) {
        if (!isConnected()) return null;
        synchronized (cmdLock) {
            try {
                int id = reqId.getAndIncrement();
                sendPacket(id, TYPE_COMMAND, command);
                RconResponse resp = readResponse(id);
                return resp != null ? resp.payload : null;
            } catch (IOException e) {
                LOGGER.warn("RCON command failed: {}", e.getMessage());
                connected = false;
                closeQuietly();
                return null;
            }
        }
    }

    /** 异步发送，适合在回调外调用。 */
    public CompletableFuture<String> sendAsync(String command) {
        return CompletableFuture.supplyAsync(() -> sendSync(command));
    }

    private void sendPacket(int requestId, int type, String payload) throws IOException {
        byte[] data = payload.getBytes(StandardCharsets.UTF_8);
        int length = 10 + data.length; // 4(type)+4(id)+payload+2 null
        out.writeInt(length);
        out.writeInt(requestId);
        out.writeInt(type);
        out.write(data);
        out.writeShort(0);
        out.flush();
    }

    private RconResponse readResponse(int expectedId) throws IOException {
        long deadline = System.currentTimeMillis() + timeoutMs;
        RconResponse last = null;
        while (System.currentTimeMillis() < deadline) {
            int length;
            try {
                length = in.readInt();
            } catch (java.io.EOFException e) {
                return null;
            }
            if (length < 10 || length > 65535) return null;
            int requestId = in.readInt();
            int type = in.readInt();
            byte[] payload = new byte[length - 8]; // length includes type+id+payload+2null(from the 4th byte)
            in.readFully(payload);
            // 去掉结尾的两个空字节
            int end = payload.length;
            while (end > 0 && payload[end - 1] == 0) end--;
            String text = new String(payload, 0, end, StandardCharsets.UTF_8);
            last = new RconResponse(requestId, type, text);
            if (requestId == expectedId || requestId == -1) {
                return last; // -1 表示登录失败或连接被拒绝，立即返回
            }
            // 若 requestId 一致但还有后续，继续读（部分服务器分多次返回）
        }
        return last;
    }

    private void closeQuietly() {
        try { if (socket != null) socket.close(); } catch (IOException ignored) {}
        in = null; out = null; socket = null;
    }

    @Override
    public synchronized void close() {
        connected = false;
        closeQuietly();
    }

    private record RconResponse(int requestId, int type, String payload) {}
}
