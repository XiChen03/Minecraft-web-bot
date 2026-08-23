package com.xingyuebot.web;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.reflect.TypeToken;
import com.xingyuebot.XingyueBot;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.lang.reflect.Type;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

public class AuthManager {
    private static final Path DATA_DIR = Path.of("config", "xingyuebot");
    private static final Path DATA_FILE = DATA_DIR.resolve("users.json");
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final long TOKEN_EXPIRY_MS = 86400000;
    private static final SecureRandom RANDOM = new SecureRandom();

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
        String hash = hashPassword(password, user.salt);
        if (!hash.equals(user.passwordHash)) return null;
        String token = generateToken();
        tokens.put(token, new TokenEntry(System.currentTimeMillis() + TOKEN_EXPIRY_MS, username));
        return token;
    }

    public boolean validateToken(String token) {
        TokenEntry entry = tokens.get(token);
        if (entry == null) return false;
        if (System.currentTimeMillis() > entry.expiry) {
            tokens.remove(token);
            return false;
        }
        return true;
    }

    public String getUsernameByToken(String token) {
        TokenEntry entry = tokens.get(token);
        return entry != null ? entry.username : null;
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
        user.role = (roles == null || roles.isBlank()) ? "user" : roles.trim();
        saveUsers();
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
        saveUsers();
        return true;
    }

    public boolean changeUsername(String oldUsername, String newUsername) {
        UserInfo user = users.get(oldUsername);
        if (user == null) return false;
        if (users.containsKey(newUsername)) return false;
        users.remove(oldUsername);
        user.username = newUsername;
        users.put(newUsername, user);
        saveUsers();
        return true;
    }

    private String generateToken() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        StringBuilder sb = new StringBuilder();
        for (byte b : bytes) sb.append(String.format("%02x", b));
        return sb.toString();
    }

    private String generateSalt() {
        byte[] bytes = new byte[16];
        RANDOM.nextBytes(bytes);
        StringBuilder sb = new StringBuilder();
        for (byte b : bytes) sb.append(String.format("%02x", b));
        return sb.toString();
    }

    private String hashPassword(String password, String salt) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            md.update(salt.getBytes());
            byte[] hash = md.digest(password.getBytes());
            StringBuilder sb = new StringBuilder();
            for (byte b : hash) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }

    private void loadUsers() {
        try {
            if (!Files.exists(DATA_FILE)) return;
            try (Reader reader = Files.newBufferedReader(DATA_FILE)) {
                Type type = new TypeToken<Map<String, List<Map<String, String>>>>() {}.getType();
                Map<String, List<Map<String, String>>> data = GSON.fromJson(reader, type);
                if (data == null || !data.containsKey("users")) return;
                for (Map<String, String> item : data.get("users")) {
                    String username = item.get("username");
                    String passwordHash = item.get("passwordHash");
                    String salt = item.get("salt");
                    String role = item.getOrDefault("role", "user");
                    if (username != null && passwordHash != null && salt != null) {
                        UserInfo u = new UserInfo(username, passwordHash, salt, role);
                        u.nickname = item.getOrDefault("nickname", "");
                        u.signature = item.getOrDefault("signature", "");
                        u.avatar = item.getOrDefault("avatar", "");
                        users.put(username, u);
                    }
                }
            }
            XingyueBot.LOGGER.info("Loaded {} web users", users.size());
        } catch (Exception e) {
            XingyueBot.LOGGER.error("Failed to load web users", e);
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
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("users", list);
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

    public boolean updateAvatar(String username, String avatarPath) {
        UserInfo user = users.get(username);
        if (user == null) return false;
        user.avatar = avatarPath != null ? avatarPath : "";
        saveUsers();
        return true;
    }

    /** 验证密码（供 Yggdrasil 等外部系统调用） */
    public boolean verifyPassword(String username, String password) {
        UserInfo user = users.get(username);
        if (user == null) return false;
        String hash = hashPassword(password, user.salt);
        return hash.equals(user.passwordHash);
    }

    /** 强制删除用户（允许删除 admin） */
    public boolean forceRemoveUser(String username) {
        UserInfo removed = users.remove(username);
        if (removed != null) {
            saveUsers();
            return true;
        }
        return false;
    }
}
