package com.xingyuebot.web;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.xingyuebot.XingyueBot;

import java.io.IOException;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;

public class AuthManager {
    private static final Path DATA_DIR = Path.of("config", "xingyuebot");
    private static final Path DATA_FILE = DATA_DIR.resolve("users.json");
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final long TOKEN_EXPIRY_MS = 86400000;
    private static final SecureRandom RANDOM = new SecureRandom();

    /** PBKDF2 参数：先落盘前缀，登录时据此识别算法；旧的单轮 SHA-256 条目登录成功后自动升级。 */
    private static final String PBKDF2_PREFIX = "pbkdf2$";
    private static final int PBKDF2_ITERATIONS = 120_000;
    private static final int PBKDF2_KEY_BITS = 256;
    private static final int SALT_BYTES = 16;
    private static final int TOKEN_BYTES = 32;

    /**
     * key = 令牌的 SHA-256 十六进制摘要（不再保存令牌原文）。
     * 即便 users.json 泄漏，攻击者拿到的也只是摘要，无法据此登录。
     */
    private final Map<String, TokenEntry> tokens = new ConcurrentHashMap<>();
    private final Map<String, UserInfo> users = new ConcurrentHashMap<>();

    private static class TokenEntry {
        final long expiry;
        final String username;
        TokenEntry(long expiry, String username) {
            this.expiry = expiry;
            this.username = username;
        }
    }

    public static class UserInfo {
        public String username;
        public String passwordHash;
        public String salt;
        public String role;
        public String nickname;
        public String signature;
        public String avatar;

        public UserInfo() {}

        public UserInfo(String username, String passwordHash, String salt, String role) {
            this.username = username;
            this.passwordHash = passwordHash;
            this.salt = salt;
            this.role = role;
            this.nickname = "";
            this.signature = "";
            this.avatar = "";
        }
    }

    public AuthManager() {
        loadUsers();
        if (users.isEmpty()) {
            addUser("admin", "admin", "admin");
            saveUsers();
        }
    }

    public String login(String username, String password) {
        UserInfo user = users.get(username);
        if (user == null) return null;
        if (!verifyPassword(username, password)) return null;
        // 旧格式哈希在验证通过后立刻升级，用户无感
        if (!isModernHash(user.passwordHash)) {
            user.salt = generateSalt();
            user.passwordHash = hashPassword(password, user.salt);
            XingyueBot.LOGGER.info("Upgraded password hash for {}", username);
        }
        String token = generateToken();
        tokens.put(sha256Hex(token), new TokenEntry(System.currentTimeMillis() + TOKEN_EXPIRY_MS, username));
        saveUsers();
        return token;
    }

    public boolean validateToken(String token) {
        if (token == null || token.isEmpty()) return false;
        String key = sha256Hex(token);
        TokenEntry entry = tokens.get(key);
        if (entry == null) return false;
        if (System.currentTimeMillis() > entry.expiry) {
            tokens.remove(key);
            return false;
        }
        return true;
    }

    public String getUsernameByToken(String token) {
        if (token == null || token.isEmpty()) return null;
        TokenEntry entry = tokens.get(sha256Hex(token));
        return entry != null ? entry.username : null;
    }

    /** 吊销某个用户的全部登录态；改密、改名、改角色、删号时必须调用。 */
    public void revokeTokens(String username) {
        if (username == null) return;
        boolean changed = tokens.values().removeIf(t -> username.equals(t.username));
        if (changed) saveUsers();
    }

    /** 除指定令牌外全部吊销（改密码时保留当前会话）。 */
    public void revokeOtherTokens(String username, String keepToken) {
        if (username == null) return;
        String keep = keepToken == null ? null : sha256Hex(keepToken);
        boolean changed = tokens.entrySet().removeIf(e ->
                username.equals(e.getValue().username) && !e.getKey().equals(keep));
        if (changed) saveUsers();
    }

    public boolean userExists(String username) {
        return users.containsKey(username);
    }

    public UserInfo getUser(String username) {
        return users.get(username);
    }

    public boolean isAdmin(String username) {
        return hasRole(username, "admin");
    }

    public boolean isBlogAdmin(String username) {
        return hasRole(username, "admin") || hasRole(username, "blogadmin");
    }

    public boolean isVideoAdmin(String username) {
        return hasRole(username, "admin") || hasRole(username, "videoadmin");
    }

    public boolean isFileAdmin(String username) {
        return hasRole(username, "admin") || hasRole(username, "fileadmin");
    }

    public boolean isSkinAdmin(String username) {
        return hasRole(username, "admin") || hasRole(username, "skinadmin");
    }

    /** 检查用户是否拥有指定角色（role 字段为逗号分隔多值，兼容旧单值格式） */
    public boolean hasRole(String username, String role) {
        UserInfo user = users.get(username);
        if (user == null || user.role == null) return false;
        for (String r : user.role.split(",")) {
            if (r.trim().equals(role)) return true;
        }
        return false;
    }

    /** 获取用户所有角色（逗号分隔） */
    public String getUserRoles(String username) {
        UserInfo user = users.get(username);
        return user != null && user.role != null ? user.role : "user";
    }

    /** 设置用户角色（逗号分隔多值，如 "blogadmin,videoadmin"） */
    public boolean setUserRoles(String username, String roles) {
        UserInfo user = users.get(username);
        if (user == null) return false;
        // 如果目标用户是 admin，检查降级是否安全
        if (hasRole(username, "admin")) {
            String newRoles = (roles == null || roles.isBlank()) ? "user" : roles.trim();
            if (!newRoles.contains("admin")) {
                // 试图移除 admin 角色——检查是否只剩一个 admin
                if (countAdmins() <= 1) return false;
            }
        }
        String before = user.role == null ? "" : user.role;
        user.role = (roles == null || roles.isBlank()) ? "user" : roles.trim();
        saveUsers();
        // 权限变更后强制重新登录，避免旧的越权会话继续用下去
        if (!before.equals(user.role)) revokeTokens(username);
        return true;
    }

    /** 统计拥有 admin 角色的用户数 */
    public int countAdmins() {
        int count = 0;
        for (UserInfo u : users.values()) {
            if (hasRole(u.username, "admin")) count++;
        }
        return count;
    }

    public Map<String, UserInfo> getAllUsers() {
        return Collections.unmodifiableMap(new HashMap<>(users));
    }

    public boolean addUser(String username, String password, String role) {
        if (users.containsKey(username)) return false;
        String salt = generateSalt();
        String hash = hashPassword(password, salt);
        users.put(username, new UserInfo(username, hash, salt, role));
        saveUsers();
        return true;
    }

    public boolean updateUserRole(String username, String newRole) {
        return setUserRoles(username, newRole);
    }

    public boolean removeUser(String username) {
        if (hasRole(username, "admin")) {
            if (countAdmins() <= 1) return false;
        }
        UserInfo removed = users.remove(username);
        if (removed != null) {
            tokens.values().removeIf(t -> username.equals(t.username));
            saveUsers();
            return true;
        }
        return false;
    }

    public boolean changePassword(String username, String newPassword) {
        UserInfo user = users.get(username);
        if (user == null) return false;
        user.salt = generateSalt();
        user.passwordHash = hashPassword(newPassword, user.salt);
        // 密码变了，所有既有会话立刻失效
        tokens.values().removeIf(t -> username.equals(t.username));
        saveUsers();
        return true;
    }

    /** 改密码但保留调用方自己的会话（自助改密用）。 */
    public boolean changePasswordKeepSession(String username, String newPassword, String keepToken) {
        UserInfo user = users.get(username);
        if (user == null) return false;
        user.salt = generateSalt();
        user.passwordHash = hashPassword(newPassword, user.salt);
        String keep = keepToken == null ? null : sha256Hex(keepToken);
        tokens.entrySet().removeIf(e ->
                username.equals(e.getValue().username) && !e.getKey().equals(keep));
        saveUsers();
        return true;
    }

    public boolean changeUsername(String oldUsername, String newUsername) {
        UserInfo user = users.get(oldUsername);
        if (user == null) return false;
        if (newUsername == null || newUsername.isEmpty()) return false;
        if (users.containsKey(newUsername)) return false;
        users.remove(oldUsername);
        user.username = newUsername;
        users.put(newUsername, user);
        // 用户名即登录标识，改名后旧会话必须重新登录
        tokens.values().removeIf(t -> oldUsername.equals(t.username));
        saveUsers();
        return true;
    }

    private String generateToken() {
        byte[] bytes = new byte[TOKEN_BYTES];
        RANDOM.nextBytes(bytes);
        StringBuilder sb = new StringBuilder();
        for (byte b : bytes) sb.append(String.format("%02x", b));
        return sb.toString();
    }

    private String generateSalt() {
        byte[] bytes = new byte[SALT_BYTES];
        RANDOM.nextBytes(bytes);
        StringBuilder sb = new StringBuilder();
        for (byte b : bytes) sb.append(String.format("%02x", b));
        return sb.toString();
    }

    private static boolean isModernHash(String hash) {
        return hash != null && hash.startsWith(PBKDF2_PREFIX);
    }

    /** 新格式：pbkdf2$<迭代数>$<hex>，salt 仍单独存一列。 */
    private String hashPassword(String password, String salt) {
        try {
            byte[] saltBytes = fromHex(salt);
            PBEKeySpec spec = new PBEKeySpec(password.toCharArray(), saltBytes, PBKDF2_ITERATIONS, PBKDF2_KEY_BITS);
            SecretKeyFactory factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256");
            byte[] derived = factory.generateSecret(spec).getEncoded();
            return PBKDF2_PREFIX + PBKDF2_ITERATIONS + "$" + toHex(derived);
        } catch (Exception e) {
            XingyueBot.LOGGER.error("Failed to hash password", e);
            return "";
        }
    }

    /**
     * 兼容历史单轮 SHA-256(salt+password) 条目，仅用于验证，不再用于写入。
     * 老代码用的是平台默认字符集，这里两种都试一次，避免换了系统编码后老用户登不上。
     */
    private static boolean legacyMatches(String password, String salt, String stored) {
        String[] charsets = {StandardCharsets.UTF_8.name(), java.nio.charset.Charset.defaultCharset().name()};
        for (String cs : charsets) {
            try {
                MessageDigest md = MessageDigest.getInstance("SHA-256");
                md.update(salt.getBytes(cs));
                String hex = toHex(md.digest(password.getBytes(cs)));
                if (constantTimeEquals(hex, stored)) return true;
            } catch (Exception ignored) {}
        }
        return false;
    }

    private static String toHex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) sb.append(String.format("%02x", b));
        return sb.toString();
    }

    private static byte[] fromHex(String hex) {
        int len = hex.length();
        byte[] out = new byte[len / 2];
        for (int i = 0; i < len; i += 2) {
            out[i / 2] = (byte) Integer.parseInt(hex.substring(i, i + 2), 16);
        }
        return out;
    }

    private static String sha256Hex(String text) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return toHex(md.digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            return "";
        }
    }

    private void loadUsers() {
        try {
            if (!Files.exists(DATA_FILE)) return;
            JsonObject root = JsonParser.parseString(Files.readString(DATA_FILE)).getAsJsonObject();
            if (root.has("users")) {
                for (JsonElement el : root.getAsJsonArray("users")) {
                    JsonObject item = el.getAsJsonObject();
                    String username = str(item, "username");
                    String passwordHash = str(item, "passwordHash");
                    String salt = str(item, "salt");
                    String role = str(item, "role");
                    if (role == null || role.isEmpty()) role = "user";
                    if (username != null && passwordHash != null && salt != null) {
                        UserInfo u = new UserInfo(username, passwordHash, salt, role);
                        String nick = str(item, "nickname");
                        String sig = str(item, "signature");
                        String avatar = str(item, "avatar");
                        u.nickname = nick != null ? nick : "";
                        u.signature = sig != null ? sig : "";
                        u.avatar = avatar != null ? avatar : "";
                        users.put(username, u);
                    }
                }
            }
            // 恢复登录态：过期 token 直接丢弃。
            // 新格式存 tokenHash；旧格式存令牌原文，读进来统一转成摘要，下次保存即自动迁移。
            if (root.has("tokens")) {
                long now = System.currentTimeMillis();
                for (JsonElement el : root.getAsJsonArray("tokens")) {
                    try {
                        JsonObject t = el.getAsJsonObject();
                        String hash = str(t, "tokenHash");
                        String plain = str(t, "token");
                        String key = hash != null && !hash.isEmpty() ? hash
                                : (plain != null && !plain.isEmpty() ? sha256Hex(plain) : null);
                        if (key == null) continue;
                        long expiry = t.get("expiry").getAsLong();
                        String username = t.get("username").getAsString();
                        if (expiry > now && users.containsKey(username)) {
                            tokens.put(key, new TokenEntry(expiry, username));
                        }
                    } catch (Exception ignored) {}
                }
            }
            XingyueBot.LOGGER.info("Loaded {} web users, {} sessions", users.size(), tokens.size());
        } catch (Exception e) {
            XingyueBot.LOGGER.error("Failed to load web users", e);
        }
    }

    private static String str(JsonObject obj, String key) {
        try {
            return obj.has(key) && obj.get(key).isJsonPrimitive() ? obj.get(key).getAsString() : null;
        } catch (Exception e) {
            return null;
        }
    }

    private synchronized void saveUsers() {
        try {
            if (!Files.exists(DATA_DIR)) Files.createDirectories(DATA_DIR);
            List<Map<String, String>> list = new ArrayList<>();
            for (UserInfo user : users.values()) {
                Map<String, String> item = new LinkedHashMap<>();
                item.put("username", user.username);
                item.put("passwordHash", user.passwordHash);
                item.put("salt", user.salt);
                item.put("role", user.role);
                if (user.nickname != null && !user.nickname.isEmpty()) item.put("nickname", user.nickname);
                if (user.signature != null && !user.signature.isEmpty()) item.put("signature", user.signature);
                if (user.avatar != null && !user.avatar.isEmpty()) item.put("avatar", user.avatar);
                list.add(item);
            }
            // 登录态一并落盘，重启后无需重新登录；只写摘要，不写令牌原文
            long now = System.currentTimeMillis();
            List<Map<String, Object>> tokenList = new ArrayList<>();
            for (Map.Entry<String, TokenEntry> e : tokens.entrySet()) {
                TokenEntry te = e.getValue();
                if (te.expiry <= now || !users.containsKey(te.username)) continue;
                Map<String, Object> t = new LinkedHashMap<>();
                t.put("tokenHash", e.getKey());
                t.put("expiry", te.expiry);
                t.put("username", te.username);
                tokenList.add(t);
            }
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("users", list);
            data.put("tokens", tokenList);
            try (Writer writer = Files.newBufferedWriter(DATA_FILE)) {
                GSON.toJson(data, writer);
            }
        } catch (IOException e) {
            XingyueBot.LOGGER.error("Failed to save web users", e);
        }
    }

    public boolean updateProfile(String username, String nickname, String signature) {
        UserInfo user = users.get(username);
        if (user == null) return false;
        user.nickname = nickname != null ? nickname : "";
        user.signature = signature != null ? signature : "";
        saveUsers();
        return true;
    }

    /** 只改昵称（不动签名）；空字符串表示清除用户自己设置的昵称 */
    public boolean setNickname(String username, String nickname) {
        UserInfo user = users.get(username);
        if (user == null) return false;
        user.nickname = nickname == null ? "" : nickname;
        saveUsers();
        return true;
    }

    public boolean updateAvatar(String username, String avatarPath) {
        UserInfo user = users.get(username);
        if (user == null) return false;
        user.avatar = avatarPath != null ? avatarPath : "";
        saveUsers();
        return true;
    }

    /** 验证密码（供 Yggdrasil 等外部系统调用）；同时兼容旧的单轮 SHA-256 条目。 */
    public boolean verifyPassword(String username, String password) {
        UserInfo user = users.get(username);
        if (user == null || password == null) return false;
        String stored = user.passwordHash;
        if (stored == null || stored.isEmpty()) return false;
        if (isModernHash(stored)) {
            String computed = hashPassword(password, user.salt);
            return constantTimeEquals(computed, stored);
        }
        return legacyMatches(password, user.salt, stored);
    }

    private static boolean constantTimeEquals(String a, String b) {
        if (a == null || b == null) return false;
        return MessageDigest.isEqual(a.getBytes(StandardCharsets.UTF_8), b.getBytes(StandardCharsets.UTF_8));
    }

    /** 强制删除用户（允许删除 admin） */
    public boolean forceRemoveUser(String username) {
        UserInfo removed = users.remove(username);
        if (removed != null) {
            tokens.values().removeIf(t -> username.equals(t.username));
            saveUsers();
            return true;
        }
        return false;
    }
}
