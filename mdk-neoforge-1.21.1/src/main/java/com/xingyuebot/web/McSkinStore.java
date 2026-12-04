package com.xingyuebot.web;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.xingyuebot.XingyueBot;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.*;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.*;
import java.util.stream.Collectors;

/**
 * 皮肤站数据层（参考 Blessing Skin Server 设计）
 * - SHA-256 去重：相同文件只存一份
 * - 纹理尺寸校验：Steve/Alex 64x32 或 64x64，披风 2:1
 * - 公开/私有纹理 + 皮肤库
 * - 收藏夹（Closet）
 * - CSL CustomSkinAPI 格式
 * - Yggdrasil profile 格式
 */
public class McSkinStore {

    public static final Path SKIN_DIR = Path.of("mcskin");
    private static final Path DATA_FILE = SKIN_DIR.resolve("data.json");
    private static final Path KEYPAIR_FILE = SKIN_DIR.resolve("keypair.json");
    private static final Path TEXTURES_DIR = SKIN_DIR.resolve("textures");
    private static final Path THUMBS_DIR = SKIN_DIR.resolve("thumbs");
    private static final Path THUMB_GEN_FILE = SKIN_DIR.resolve("thumb-gen.txt");

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final SecureRandom RANDOM = new SecureRandom();

    // ==================== 预览缩略图缓存 ====================

    /** 读取页面端生成的预览缩略图（按渲染器版本 + 内容哈希存储） */
    public static byte[] readThumb(String ver, String hash) {
        try {
            Path f = THUMBS_DIR.resolve(ver).resolve(hash + ".png");
            return Files.isRegularFile(f) ? Files.readAllBytes(f) : null;
        } catch (Exception e) { return null; }
    }

    /** 保存预览缩略图缓存 */
    public static boolean saveThumb(String ver, String hash, byte[] data) {
        try {
            Path dir = THUMBS_DIR.resolve(ver);
            Files.createDirectories(dir);
            Files.write(dir.resolve(hash + ".png"), data);
            return true;
        } catch (Exception e) { return false; }
    }
    /** 缩略图缓存代次（清理后 +1，使浏览器上的 immutable 缓存自动失效） */
    public static int getThumbGen() {
        try {
            if (Files.isRegularFile(THUMB_GEN_FILE)) {
                String t = new String(Files.readAllBytes(THUMB_GEN_FILE), StandardCharsets.UTF_8).trim();
                return Integer.parseInt(t);
            }
        } catch (Exception ignored) {}
        return 0;
    }

    public static int bumpThumbGen() {
        int g = getThumbGen() + 1;
        try {
            Files.createDirectories(SKIN_DIR);
            Files.write(THUMB_GEN_FILE, String.valueOf(g).getBytes(StandardCharsets.UTF_8));
        } catch (Exception ignored) {}
        return g;
    }
    /** 直接设置缓存代次（管理员页面可手动改版本号） */
    public static int setThumbGen(int gen) {
        int g = Math.max(0, gen);
        try {
            Files.createDirectories(SKIN_DIR);
            Files.write(THUMB_GEN_FILE, String.valueOf(g).getBytes(StandardCharsets.UTF_8));
        } catch (Exception ignored) {}
        return g;
    }

    /** 统计缩略图缓存：{ 文件数, 总字节 } */
    public static long[] thumbStats() {
        long count = 0, bytes = 0;
        try {
            if (Files.isDirectory(THUMBS_DIR)) {
                java.util.List<Path> files = new java.util.ArrayList<>();
                Files.walk(THUMBS_DIR).filter(Files::isRegularFile).forEach(files::add);
                for (Path f : files) {
                    count++;
                    try { bytes += Files.size(f); } catch (Exception ignored) {}
                }
            }
        } catch (Exception ignored) {}
        return new long[]{count, bytes};
    }

    /** 清理缩略图缓存，返回清理前的 { 文件数, 总字节 } */
    public static long[] clearThumbs() {
        long[] before = thumbStats();
        try {
            if (Files.isDirectory(THUMBS_DIR)) {
                java.util.List<Path> all = new java.util.ArrayList<>();
                Files.walk(THUMBS_DIR).sorted(java.util.Comparator.reverseOrder()).forEach(all::add);
                for (Path f : all) { try { Files.deleteIfExists(f); } catch (Exception ignored) {} }
            }
        } catch (Exception ignored) {}
        bumpThumbGen();
        return before;
    }

    // ==================== 数据结构 ====================

    public static class Player {
        public String name;
        public String uuid;
        public String owner;
        public String skinHash;
        public String capeHash;
        public boolean slim;
        public long created;
    }

    public static class Texture {
        public String hash;
        public String name;
        public String type;       // "skin" | "cape"
        public String uploader;
        public boolean isPublic;
        public long size;
        public long uploadTime;
        public String tgId;       // TG 云储存清单 ID（null = 本地文件）
    }

    public static class YggToken {
        public String accessToken;
        public String clientToken;
        public String userId;
        public String playerName;
        public String playerUuid;
        public long created;
        public long expires;
    }

    public static class Session {
        public String playerName;
        public String playerUuid;
        public String serverId;
        public String ip;
        public long created;
    }

    // ==================== 内存数据 ====================

    private static final List<Player> players = new ArrayList<>();
    private static final List<Texture> textures = new ArrayList<>();
    private static final List<YggToken> yggTokens = new ArrayList<>();
    private static final List<Session> sessions = new ArrayList<>();
    /** 收藏夹：username → List<texture hash> */
    private static final Map<String, List<String>> closet = new HashMap<>();

    private static PrivateKey privateKey;
    private static PublicKey publicKey;

    static { load(); loadOrGenerateKeyPair(); }

    // ==================== 加载 / 保存 ====================

    private static synchronized void load() {
        try {
            Files.createDirectories(SKIN_DIR);
            Files.createDirectories(TEXTURES_DIR);
            if (Files.isRegularFile(DATA_FILE)) {
                JsonObject root = JsonParser.parseString(Files.readString(DATA_FILE)).getAsJsonObject();
                if (root.has("players"))
                    for (var e : root.getAsJsonArray("players")) { Player p = GSON.fromJson(e, Player.class); if (p != null) players.add(p); }
                if (root.has("textures"))
                    for (var e : root.getAsJsonArray("textures")) { Texture t = GSON.fromJson(e, Texture.class); if (t != null) textures.add(t); }
                if (root.has("yggTokens"))
                    for (var e : root.getAsJsonArray("yggTokens")) { YggToken y = GSON.fromJson(e, YggToken.class); if (y != null) yggTokens.add(y); }
                if (root.has("sessions"))
                    for (var e : root.getAsJsonArray("sessions")) { Session s = GSON.fromJson(e, Session.class); if (s != null) sessions.add(s); }
                if (root.has("closet")) {
                    JsonObject cl = root.getAsJsonObject("closet");
                    for (String key : cl.keySet()) {
                        List<String> hashes = new ArrayList<>();
                        cl.getAsJsonArray(key).forEach(h -> hashes.add(h.getAsString()));
                        closet.put(key, hashes);
                    }
                }
            }
            XingyueBot.LOGGER.info("McSkinStore loaded: {} players, {} textures", players.size(), textures.size());
        } catch (Exception e) {
            XingyueBot.LOGGER.error("Failed to load McSkinStore", e);
        }
    }

    private static synchronized void save() {
        try {
            Files.createDirectories(SKIN_DIR);
            JsonObject root = new JsonObject();
            root.add("players", GSON.toJsonTree(players));
            root.add("textures", GSON.toJsonTree(textures));
            root.add("yggTokens", GSON.toJsonTree(yggTokens));
            root.add("sessions", GSON.toJsonTree(sessions));
            JsonObject cl = new JsonObject();
            for (Map.Entry<String, List<String>> e : closet.entrySet()) {
                cl.add(e.getKey(), GSON.toJsonTree(e.getValue()));
            }
            root.add("closet", cl);
            Files.writeString(DATA_FILE, GSON.toJson(root));
        } catch (IOException e) {
            XingyueBot.LOGGER.warn("Failed to save McSkinStore: {}", e.getMessage());
        }
    }

    // ==================== 工具方法 ====================

    /** SHA-256 哈希 */
    public static String sha256(byte[] data) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] hash = md.digest(data);
            StringBuilder sb = new StringBuilder();
            for (byte b : hash) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Exception e) { return UUID.randomUUID().toString().replace("-", ""); }
    }

    /** 玩家名 → 离线 UUID */
    public static String offlineUuid(String name) {
        try {
            MessageDigest md = MessageDigest.getInstance("MD5");
            byte[] hash = md.digest(("OfflinePlayer:" + name).getBytes(StandardCharsets.UTF_8));
            hash[6] = (byte) ((hash[6] & 0x0f) | 0x30);
            hash[8] = (byte) ((hash[8] & 0x3f) | 0x80);
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 16; i++) sb.append(String.format("%02x", hash[i]));
            return sb.toString();
        } catch (Exception e) { return UUID.randomUUID().toString().replace("-", ""); }
    }

    public static String formatUuid(String hex) {
        if (hex == null) return null;
        hex = hex.replace("-", "");
        if (hex.length() != 32) return hex;
        return hex.substring(0,8) + "-" + hex.substring(8,12) + "-" + hex.substring(12,16) + "-" + hex.substring(16,20) + "-" + hex.substring(20);
    }

    /** 校验纹理尺寸 */
    private static boolean validateTextureDimensions(byte[] data, String type) {
        try {
            BufferedImage img = ImageIO.read(new ByteArrayInputStream(data));
            if (img == null) return false;
            int w = img.getWidth(), h = img.getHeight();
            if ("cape".equals(type)) {
                return w > 0 && h > 0 && w % 2 == 0 && h == w / 2;
            } else {
                return w > 0 && h > 0 && w % 64 == 0 && h % 32 == 0;
            }
        } catch (Exception e) { return false; }
    }

    // ==================== 密钥对 ====================

    private static void loadOrGenerateKeyPair() {
        boolean needGenerate = true;
        try {
            Files.createDirectories(SKIN_DIR);
            if (Files.isRegularFile(KEYPAIR_FILE)) {
                JsonObject kp = JsonParser.parseString(Files.readString(KEYPAIR_FILE)).getAsJsonObject();
                privateKey = KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(Base64.getDecoder().decode(kp.get("private").getAsString())));
                publicKey = KeyFactory.getInstance("RSA").generatePublic(new X509EncodedKeySpec(Base64.getDecoder().decode(kp.get("public").getAsString())));
                // authlib-injector 要求 RSA 至少 2048 位，旧密钥过短则重新生成
                needGenerate = !(publicKey instanceof java.security.interfaces.RSAPublicKey)
                        || ((java.security.interfaces.RSAPublicKey) publicKey).getModulus().bitLength() < 2048;
                if (needGenerate) {
                    Files.deleteIfExists(KEYPAIR_FILE);
                }
            }
        } catch (Exception ignored) {}
        if (!needGenerate) return;
        try {
            KeyPairGenerator gen = KeyPairGenerator.getInstance("RSA");
            gen.initialize(2048, RANDOM);
            KeyPair kp = gen.generateKeyPair();
            privateKey = kp.getPrivate(); publicKey = kp.getPublic();
            JsonObject obj = new JsonObject();
            obj.addProperty("private", Base64.getEncoder().encodeToString(privateKey.getEncoded()));
            obj.addProperty("public", Base64.getEncoder().encodeToString(publicKey.getEncoded()));
            Files.writeString(KEYPAIR_FILE, GSON.toJson(obj));
        } catch (Exception e) { XingyueBot.LOGGER.error("Failed to generate RSA keypair", e); }
    }

    public static PublicKey getPublicKey() { return publicKey; }
    public static PrivateKey getPrivateKey() { return privateKey; }

    // ==================== 角色管理 ====================

    public static synchronized Player addPlayer(String owner, String name) {
        if (name == null || !name.matches("[a-zA-Z0-9_]{3,16}")) return null;
        for (Player p : players) if (p.name.equalsIgnoreCase(name)) return null;
        if (players.stream().filter(p -> p.owner.equals(owner)).count() >= 5) return null;
        Player p = new Player();
        p.name = name; p.uuid = offlineUuid(name); p.owner = owner;
        p.skinHash = null; p.capeHash = null; p.slim = false; p.created = System.currentTimeMillis();
        players.add(p); save(); return p;
    }

    public static synchronized boolean removePlayer(String name, String owner, boolean isAdmin) {
        Player target = players.stream().filter(p -> p.name.equalsIgnoreCase(name)).findFirst().orElse(null);
        if (target == null) return false;
        if (!isAdmin && !target.owner.equals(owner)) return false;
        players.remove(target); save(); return true;
    }

    public static synchronized List<Player> listPlayers(String owner, boolean isAdmin) {
        if (isAdmin && owner == null) return new ArrayList<>(players);
        return players.stream().filter(p -> isAdmin || p.owner.equals(owner)).collect(Collectors.toList());
    }

    public static synchronized List<Player> listPlayersByOwner(String owner) {
        return players.stream().filter(p -> p.owner.equals(owner)).collect(Collectors.toList());
    }

    public static synchronized Player getPlayerByName(String name) {
        return players.stream().filter(p -> p.name.equalsIgnoreCase(name)).findFirst().orElse(null);
    }

    public static synchronized Player getPlayerByUuid(String uuid) {
        if (uuid == null) return null;
        String hex = uuid.replace("-", "");
        return players.stream().filter(p -> p.uuid.equals(hex)).findFirst().orElse(null);
    }

    // ==================== 纹理管理 ====================

    /** 上传纹理（SHA-256 去重 + 尺寸校验） */
    public static synchronized Texture uploadTexture(String owner, String type, byte[] data, String customName) {
        if (data == null || data.length == 0 || data.length > 4 * 1024 * 1024) return null;
        if (!"skin".equals(type) && !"cape".equals(type)) return null;
        if (data.length < 8 || data[0] != (byte) 0x89 || data[1] != 0x50) return null;
        if (!validateTextureDimensions(data, type)) return null;

        String hash = sha256(data);
        // 去重：同 hash 同类型直接返回已有
        for (Texture t : textures) {
            if (t.hash.equals(hash) && t.type.equals(type)) return t;
        }

        String filename = hash + ".png";
        try { Files.write(TEXTURES_DIR.resolve(filename), data); }
        catch (IOException e) { XingyueBot.LOGGER.warn("McSkinStore: write failed: {}", e.getMessage()); return null; }

        Texture t = new Texture();
        t.hash = hash;
        t.name = (customName != null && !customName.isEmpty()) ? customName : type + "_" + hash.substring(0, 8);
        t.type = type; t.uploader = owner;
        t.isPublic = true; t.size = data.length; t.uploadTime = System.currentTimeMillis();
        textures.add(t); save(); return t;
    }

    public static synchronized boolean removeTexture(String hash, String owner, boolean isAdmin) {
        Texture target = textures.stream().filter(t -> t.hash.equals(hash)).findFirst().orElse(null);
        if (target == null) return false;
        if (!isAdmin && !target.uploader.equals(owner)) return false;
        // 删除文件（仅当没有其他纹理引用时）
        boolean hasOther = textures.stream().anyMatch(t -> t.hash.equals(hash) && t != target);
        if (!hasOther) {
            if (target.tgId != null && !target.tgId.isEmpty()) {
                // TG 云储存：同步删除频道消息 + 本地清单
                ImageHostStore.deleteTgFile(target.tgId);
            } else {
                try { Files.deleteIfExists(TEXTURES_DIR.resolve(hash + ".png")); } catch (IOException ignored) {}
            }
        }
        textures.remove(target);
        // 清除角色引用
        for (Player p : players) {
            if (hash.equals(p.skinHash)) p.skinHash = null;
            if (hash.equals(p.capeHash)) p.capeHash = null;
        }
        // 清除收藏夹引用
        closet.values().forEach(list -> list.remove(hash));
        save(); return true;
    }

    /** 按 hash+type 查找已有纹理（浏览器直传前去重） */
    public static synchronized Texture findTextureByHash(String hash, String type) {
        return textures.stream().filter(t -> t.hash.equals(hash) && t.type.equals(type)).findFirst().orElse(null);
    }

    /** 浏览器直传 TG 后的登记入口（服务端不再经手文件字节） */
    public static synchronized Texture registerTgTexture(String owner, String type, String hash,
                                                          String customName, long size, String tgId) {
        if (!"skin".equals(type) && !"cape".equals(type)) return null;
        if (hash == null || !hash.matches("[0-9a-f]{64}")) return null;
        if (size <= 0 || size > 4L * 1024 * 1024) return null;
        if (tgId == null || tgId.isEmpty()) return null;
        // 去重：同 hash 同类型直接复用
        Texture exist = findTextureByHash(hash, type);
        if (exist != null) return exist;
        Texture t = new Texture();
        t.hash = hash;
        t.name = (customName != null && !customName.isEmpty()) ? customName : type + "_" + hash.substring(0, 8);
        t.type = type; t.uploader = owner;
        t.isPublic = true; t.size = size; t.uploadTime = System.currentTimeMillis();
        t.tgId = tgId;
        textures.add(t); save(); return t;
    }

    public static synchronized boolean setTexture(String playerName, String owner, String type, String hash, boolean isAdmin) {
        Player p = getPlayerByName(playerName);
        if (p == null) return false;
        if (!isAdmin && !p.owner.equals(owner)) return false;
        if (hash != null && !hash.isEmpty()) {
            Texture tex = textures.stream().filter(t -> t.hash.equals(hash)).findFirst().orElse(null);
            if (tex == null) return false;
            if (!isAdmin && !tex.uploader.equals(owner)) return false;
        }
        String val = (hash != null && !hash.isEmpty()) ? hash : null;
        if ("skin".equals(type)) p.skinHash = val;
        else if ("cape".equals(type)) p.capeHash = val;
        else return false;
        save(); return true;
    }

    public static synchronized boolean setSlim(String playerName, String owner, boolean slim, boolean isAdmin) {
        Player p = getPlayerByName(playerName);
        if (p == null || (!isAdmin && !p.owner.equals(owner))) return false;
        p.slim = slim; save(); return true;
    }

    public static synchronized boolean renameTexture(String hash, String owner, String newName, boolean isAdmin) {
        Texture t = textures.stream().filter(tx -> tx.hash.equals(hash)).findFirst().orElse(null);
        if (t == null) return false;
        if (!isAdmin && !t.uploader.equals(owner)) return false;
        t.name = newName; save(); return true;
    }

    public static synchronized boolean togglePublic(String hash, String owner, boolean isAdmin) {
        Texture t = textures.stream().filter(tx -> tx.hash.equals(hash)).findFirst().orElse(null);
        if (t == null) return false;
        if (!isAdmin && !t.uploader.equals(owner)) return false;
        t.isPublic = !t.isPublic; save(); return true;
    }

    public static synchronized List<Texture> listTextures(String owner, boolean isAdmin) {
        return textures.stream().filter(t -> isAdmin || t.uploader.equals(owner)).collect(Collectors.toList());
    }

    /** 皮肤库：公开纹理，支持搜索和类型筛选 */
    public static synchronized List<Texture> skinLibrary(String search, String type, int page, int pageSize) {
        return textures.stream()
                .filter(t -> t.isPublic)
                .filter(t -> search == null || search.isEmpty() || t.name.toLowerCase().contains(search.toLowerCase()))
                .filter(t -> type == null || type.isEmpty() || t.type.equals(type))
                .sorted(Comparator.comparingLong((Texture t) -> t.uploadTime).reversed())
                .skip((long) (page - 1) * pageSize)
                .limit(pageSize)
                .collect(Collectors.toList());
    }

    public static synchronized int skinLibraryCount(String search, String type) {
        return (int) textures.stream()
                .filter(t -> t.isPublic)
                .filter(t -> search == null || search.isEmpty() || t.name.toLowerCase().contains(search.toLowerCase()))
                .filter(t -> type == null || type.isEmpty() || t.type.equals(type))
                .count();
    }

    public static byte[] readTexture(String hash) {
        if (hash == null) return null;
        try { return Files.readAllBytes(TEXTURES_DIR.resolve(hash + ".png")); }
        catch (IOException e) { return null; }
    }

    // ==================== 收藏夹 ====================

    public static synchronized List<Texture> listCloset(String owner) {
        List<String> hashes = closet.getOrDefault(owner, Collections.emptyList());
        return hashes.stream().map(h -> textures.stream().filter(t -> t.hash.equals(h)).findFirst().orElse(null))
                .filter(Objects::nonNull).collect(Collectors.toList());
    }

    public static synchronized boolean addToCloset(String owner, String hash) {
        if (textures.stream().noneMatch(t -> t.hash.equals(hash))) return false;
        List<String> list = closet.computeIfAbsent(owner, k -> new ArrayList<>());
        if (list.contains(hash)) return false;
        list.add(hash); save(); return true;
    }

    public static synchronized boolean removeFromCloset(String owner, String hash) {
        List<String> list = closet.get(owner);
        if (list == null) return false;
        boolean removed = list.remove(hash);
        if (removed) save();
        return removed;
    }

    public static synchronized boolean isInCloset(String owner, String hash) {
        List<String> list = closet.get(owner);
        return list != null && list.contains(hash);
    }

    // ==================== Yggdrasil ====================

    private static final long YGG_TOKEN_EXPIRY = 30L * 24 * 3600 * 1000L; // 30 天

    /** 根据 Config.mcskinTokenDays 计算 token 有效期毫秒；0 = 永久（不设过期时间） */
    private static long yggExpiryMs() {
        int days = com.xingyuebot.Config.mcskinTokenDays;
        if (days <= 0) return 0L; // 永久
        return (long) days * 24 * 3600 * 1000L;
    }

    public static synchronized YggToken yggAuthenticate(String username, String password, String clientToken) {
        String owner = null;
        String selectedName = null;
        // 1) 账号名登录
        if (XingyueBot.authManager.verifyPassword(username, password)) {
            owner = username;
            // 若账号名恰好也是其名下角色名，直接选中该角色
            Player byName = getPlayerByName(username);
            if (byName != null && byName.owner.equals(username)) selectedName = byName.name;
        } else {
            // 2) 角色名登录：输入角色名 + 所属账号密码
            Player byName = getPlayerByName(username);
            if (byName != null && XingyueBot.authManager.verifyPassword(byName.owner, password)) {
                owner = byName.owner;
                selectedName = byName.name;
            }
        }
        if (owner == null) return null;
        Player selected = selectedName != null ? getPlayerByName(selectedName) : null;
        String accessToken = UUID.randomUUID().toString().replace("-", "");
        YggToken token = new YggToken();
        token.accessToken = accessToken;
        token.clientToken = clientToken != null ? clientToken : UUID.randomUUID().toString();
        token.userId = owner;
        token.playerName = selected != null ? selected.name : null;
        token.playerUuid = selected != null ? selected.uuid : null;
        token.created = System.currentTimeMillis();
        long expMs = yggExpiryMs();
        token.expires = expMs == 0 ? 0L : (token.created + expMs);
        yggTokens.add(token);
        yggTokens.removeIf(t -> t.expires != 0 && System.currentTimeMillis() > t.expires);
        save(); return token;
    }

    public static synchronized YggToken yggRefresh(String accessToken, String clientToken, String selectedUuid) {
        YggToken old = yggTokens.stream().filter(t -> t.accessToken.equals(accessToken)).findFirst().orElse(null);
        if (old == null) return null;
        if (clientToken != null && !clientToken.equals(old.clientToken)) return null;
        // 角色切换：selectedUuid 必须属于该账号
        Player selected = null;
        if (selectedUuid != null) {
            Player p = getPlayerByUuid(selectedUuid);
            if (p == null || !p.owner.equals(old.userId)) return null;
            selected = p;
        } else {
            // 未指定时保持原角色，原角色失效则取该账号第一个角色
            if (old.playerName != null) selected = getPlayerByName(old.playerName);
            if (selected == null) selected = players.stream().filter(p -> p.owner.equals(old.userId)).findFirst().orElse(null);
        }
        YggToken token = new YggToken();
        token.accessToken = UUID.randomUUID().toString().replace("-", "");
        token.clientToken = old.clientToken; token.userId = old.userId;
        token.playerName = selected != null ? selected.name : null;
        token.playerUuid = selected != null ? selected.uuid : null;
        token.created = System.currentTimeMillis();
        long expMs = yggExpiryMs();
        token.expires = expMs == 0 ? 0L : (token.created + expMs);
        yggTokens.remove(old); yggTokens.add(token); save(); return token;
    }

    /**
     * 由 accessToken 反查该会话当前选中的角色名。
     * 用于 join 请求里客户端没带 selectedProfile 的情况（部分启动器在多角色时省略该字段）。
     * token 无效/过期、或该账号名下没有任何角色时返回 null。
     */
    public static synchronized String resolveTokenPlayerName(com.google.gson.JsonElement accessTokenEl) {
        if (accessTokenEl == null || accessTokenEl.isJsonNull()) return null;
        String accessToken = accessTokenEl.getAsString();
        if (accessToken == null || accessToken.isEmpty()) return null;
        YggToken t = yggTokens.stream()
                .filter(x -> accessToken.equals(x.accessToken))
                .findFirst().orElse(null);
        if (t == null) return null;
        if (t.expires != 0 && System.currentTimeMillis() > t.expires) return null;
        if (t.playerName != null) {
            Player p = getPlayerByName(t.playerName);
            if (p != null && p.owner.equals(t.userId)) return p.name;
        }
        // 没绑定角色（登录时是多角色未选）时，退回该账号名下第一个角色
        return players.stream().filter(p -> p.owner.equals(t.userId))
                .map(p -> p.name).findFirst().orElse(null);
    }

    public static synchronized boolean yggValidate(String accessToken, String clientToken) {        YggToken t = yggTokens.stream().filter(x -> x.accessToken.equals(accessToken)).findFirst().orElse(null);
        if (t == null) return false;
        if (t.expires != 0 && System.currentTimeMillis() > t.expires) { yggTokens.remove(t); save(); return false; }
        return clientToken == null || clientToken.equals(t.clientToken);
    }

    public static synchronized void yggInvalidate(String accessToken) {
        yggTokens.removeIf(t -> t.accessToken.equals(accessToken)); save();
    }

    public static synchronized void yggSignout(String username, String password) {
        if (XingyueBot.authManager.verifyPassword(username, password)) {
            yggTokens.removeIf(t -> t.userId.equals(username)); save();
        }
    }

    public static synchronized boolean sessionJoin(String playerName, String serverId, String ip) {
        Player p = getPlayerByName(playerName);
        if (p == null) return false;
        sessions.removeIf(s -> s.playerName.equals(playerName));
        Session s = new Session();
        s.playerName = playerName; s.playerUuid = p.uuid;
        s.serverId = serverId; s.ip = ip; s.created = System.currentTimeMillis();
        sessions.add(s);
        sessions.removeIf(ses -> System.currentTimeMillis() - ses.created > 300000);
        save(); return true;
    }

    public static synchronized Session sessionHasJoined(String playerName, String serverId, String ip) {
        for (Session s : sessions) {
            if (s.playerName.equals(playerName) && s.serverId.equals(serverId)) {
                if (ip != null && s.ip != null && !s.ip.equals(ip)) return null;
                Session result = s; sessions.remove(s); return result;
            }
        }
        return null;
    }

    // ==================== CSL API 格式 ====================

    /** CSL CustomSkinAPI 格式：{"username":"X","skins":{"default":"hash"},"cape":"hash"} */
    public static JsonObject buildCslProfile(String playerName) {
        Player p = getPlayerByName(playerName);
        if (p == null) return null;
        JsonObject profile = new JsonObject();
        profile.addProperty("username", p.name);
        if (p.skinHash != null) {
            JsonObject skins = new JsonObject();
            // 顺序即偏好顺序：slim 在前；同时补 default，避免只支持 default 模型的客户端渲染错手臂
            if (p.slim) {
                skins.addProperty("slim", p.skinHash);
                skins.addProperty("default", p.skinHash);
            } else {
                skins.addProperty("default", p.skinHash);
            }
            profile.add("skins", skins);
        }
        if (p.capeHash != null) {
            profile.addProperty("cape", p.capeHash);
        }
        return profile;
    }

    // ==================== Yggdrasil Profile 格式 ====================

    /** Yggdrasil session profile：properties 数组 + base64 编码纹理 */
    public static JsonObject buildYggProfile(String playerName, String baseUrl) {
        Player p = getPlayerByName(playerName);
        if (p == null) return null;
        JsonObject profile = new JsonObject();
        profile.addProperty("id", p.uuid);
        profile.addProperty("name", p.name);

        // 构建纹理 JSON 并 base64 编码
        JsonObject texturesObj = new JsonObject();
        texturesObj.addProperty("timestamp", p.created);
        texturesObj.addProperty("profileId", p.uuid);
        texturesObj.addProperty("profileName", p.name);
        JsonObject tex = new JsonObject();
        if (p.skinHash != null) {
            JsonObject skin = new JsonObject();
            skin.addProperty("url", baseUrl + "/mcskin/textures/" + p.skinHash);
            if (p.slim) {
                JsonObject meta = new JsonObject();
                meta.addProperty("model", "slim");
                skin.add("metadata", meta);
            }
            tex.add("SKIN", skin);
        }
        if (p.capeHash != null) {
            JsonObject cape = new JsonObject();
            cape.addProperty("url", baseUrl + "/mcskin/textures/" + p.capeHash);
            tex.add("CAPE", cape);
        }
        texturesObj.add("textures", tex);
        String b64 = Base64.getEncoder().encodeToString(texturesObj.toString().getBytes(StandardCharsets.UTF_8));
        // 1.20.2+ 客户端只对签名有效的 textures 属性渲染皮肤（PlayerSkin.secure()），
        // 未签名会被判定为 UNSIGNED，其他玩家看到默认皮肤
        String sig = signPropertyValue(b64);

        com.google.gson.JsonArray props = new com.google.gson.JsonArray();
        JsonObject prop = new JsonObject();
        prop.addProperty("name", "textures");
        prop.addProperty("value", b64);
        if (sig != null) prop.addProperty("signature", sig);
        props.add(prop);
        profile.add("properties", props);
        return profile;
    }

    /** 对属性值（base64 纹理串）签名：authlib-injector 规范为 SHA1withRSA，签名对象是 base64 字符串本身 */
    public static String signPropertyValue(String value) {
        if (privateKey == null || value == null) return null;
        try {
            Signature sig = Signature.getInstance("SHA1withRSA");
            sig.initSign(privateKey);
            sig.update(value.getBytes(StandardCharsets.UTF_8));
            return Base64.getEncoder().encodeToString(sig.sign());
        } catch (Exception e) { return null; }
    }

    // ==================== 统计 ====================

    public static synchronized Map<String, Object> stats() {
        long publicCount = textures.stream().filter(t -> t.isPublic).count();
        long privateCount = textures.size() - publicCount;
        return Map.of("players", players.size(), "textures", textures.size(),
                "publicTextures", publicCount, "privateTextures", privateCount,
                "closetItems", closet.values().stream().mapToInt(List::size).sum());
    }
}
