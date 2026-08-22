package com.xingyuebot.web;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.xingyuebot.XingyueBot;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 图床存储层：支持本地存储 + WebDAV 双模式
 * 支持 私有图床（个人）/ 公开图床（共享）两种范围
 * 数据保存在 xingyueblog/imagehost/
 */
public class ImageHostStore {

    public static final Path IMG_DIR = Path.of("imagehost");
    private static final Path CONFIG_FILE = IMG_DIR.resolve("config.json");
    private static final Path INDEX_FILE = IMG_DIR.resolve("images.json");

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final DateTimeFormatter DTF = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    /** 图片索引: List<ImageEntry>（scope=private 个人 / public 公开） */
    private static final List<ImageEntry> images = new ArrayList<>();
    /** WebDAV 配置 */
    private static WebDavConfig webDavConfig = new WebDavConfig();
    /** TG 云储存配置 */
    private static TgConfig tgConfig = new TgConfig();

    /** 本地模式存储根目录 */
    private static final Path LOCAL_UPLOADS = IMG_DIR.resolve("uploads");
    /** 公开图床独立存储目录 */
    private static final Path PUBLIC_UPLOADS = IMG_DIR.resolve("public_uploads");
    /** TG 云储存索引目录 */
    public static final Path TG_STORE_DIR = Path.of("tgstore/imagehost");
    public static final Path TG_STORE_DIR_MCSKIN = Path.of("tgstore/mcskin");
    private static final Path[] ALL_TG_DIRS = {TG_STORE_DIR, TG_STORE_DIR_MCSKIN, Path.of("tgstore/video"), Path.of("tgstore/filelibrary")};

    /** 容量配置 */
    private static QuotaConfig quotaConfig = new QuotaConfig();

    public static class ImageEntry {
        public String id;
        public String name;
        public String filename;      // 唯一文件名
        public String uploader;      // 上传用户
        public String time;          // 上传时间
        public long size;
        public String storage;       // "local" / "webdav" / "tg"
        public String scope;         // "private" 或 "public"
        public String folder;        // 所属文件夹 id（null=根目录）
        public String tgId;          // TG 云储存短 ID（storage=tg 时有效）
    }

    /** 文件夹 */
    public static class FolderEntry {
        public String id;
        public String name;
        public String owner;         // 创建者
        public String scope;         // "private" 或 "public"
        public String createdAt;
    }

    /** 文件夹列表 */
    private static final List<FolderEntry> folders = new ArrayList<>();

    public static class WebDavConfig {
        public boolean enabled = false;
        public String url = "";
        public String username = "";
        public String password = "";
        public String imgDir = "imagehost";
    }

    public static class TgConfig {
        public boolean enabled = false;
        public String workerUrl = "";
        public String storeKey = "";
        public long maxSize = 900L * 1024 * 1024;
        public boolean imageHostEnabled = true;   // 图床文件储存（含公开视频）
        public boolean skinEnabled = false;       // 皮肤站文件储存
        public boolean fileLibraryEnabled = false; // 文件库文件储存
    }

    /** 容量配置 */
    public static class QuotaConfig {
        public long publicTotalLimit = 5L * 1024 * 1024 * 1024;   // 公开图床总容量 5G
        public long videoPublicTotalLimit = 5L * 1024 * 1024 * 1024; // 公开视频总容量 5G
        public long userQuota = 512L * 1024 * 1024;               // user/blogadmin 每人 512M
        public long adminQuota = 1L * 1024 * 1024 * 1024;         // admin 每人 1G
        public long fileLibraryQuota = 10L * 1024 * 1024 * 1024;  // 文件库配额 10G
    }

    static {
        load();
    }

    // ==================== 加载 / 保存 ====================
    private static synchronized void load() {
        try {
            Files.createDirectories(IMG_DIR);
            Files.createDirectories(LOCAL_UPLOADS);
            Files.createDirectories(PUBLIC_UPLOADS);
            // 配置读取：优先从 INDEX_FILE（images.json）读取 webdav + quota
            if (Files.isRegularFile(INDEX_FILE)) {
                JsonObject root = JsonParser.parseString(Files.readString(INDEX_FILE)).getAsJsonObject();
                if (root.has("webdav")) {
                    webDavConfig = GSON.fromJson(root.get("webdav"), WebDavConfig.class);
                }
                if (root.has("quota")) {
                    quotaConfig = GSON.fromJson(root.get("quota"), QuotaConfig.class);
                }
                if (root.has("tg")) {
                    tgConfig = GSON.fromJson(root.get("tg"), TgConfig.class);
                }
                if (webDavConfig == null) webDavConfig = new WebDavConfig();
                if (tgConfig == null) tgConfig = new TgConfig();
                if (quotaConfig == null) quotaConfig = new QuotaConfig();
                if (root.has("images")) {
                    JsonArray arr = root.getAsJsonArray("images");
                    images.clear();
                    for (var e : arr) {
                        ImageEntry entry = GSON.fromJson(e.getAsJsonObject(), ImageEntry.class);
                        if (entry != null) {
                            if (entry.scope == null) entry.scope = "private"; // 兼容旧数据
                            images.add(entry);
                        }
                    }
                }
                if (root.has("folders")) {
                    JsonArray arr = root.getAsJsonArray("folders");
                    folders.clear();
                    for (var e : arr) {
                        FolderEntry f = GSON.fromJson(e.getAsJsonObject(), FolderEntry.class);
                        if (f != null) folders.add(f);
                    }
                }
            }
        } catch (Exception e) {
            XingyueBot.LOGGER.error("Failed to load ImageHostStore", e);
        }
    }

    private static synchronized void save() {
        try {
            Files.createDirectories(IMG_DIR);
            JsonObject root = new JsonObject();
            root.add("webdav", GSON.toJsonTree(webDavConfig));
            root.add("quota", GSON.toJsonTree(quotaConfig));
            root.add("tg", GSON.toJsonTree(tgConfig));
            JsonArray arr = new JsonArray();
            for (ImageEntry img : images) {
                arr.add(GSON.toJsonTree(img));
            }
            root.add("images", arr);
            JsonArray folderArr = new JsonArray();
            for (FolderEntry f : folders) {
                folderArr.add(GSON.toJsonTree(f));
            }
            root.add("folders", folderArr);
            Files.writeString(INDEX_FILE, GSON.toJson(root));
            // 分开保存 webdav 配置（兼容旧读取逻辑）
            Files.writeString(CONFIG_FILE, GSON.toJson(webDavConfig));
        } catch (IOException e) {
            XingyueBot.LOGGER.warn("Failed to save ImageHostStore: {}", e.getMessage());
        }
    }

    // ==================== WebDAV 操作 ====================
    private static HttpClient httpClient = HttpClient.newBuilder().build();

    private static String webDavUrl(String remotePath) {
        String base = webDavConfig.url;
        if (!base.endsWith("/")) base += "/";
        String dir = webDavConfig.imgDir == null ? "" : webDavConfig.imgDir.replaceAll("^/+|/+$", "");
        String rel = dir.isEmpty() ? remotePath : dir + "/" + remotePath;
        return base + rel;
    }

    private static HttpRequest.Builder webDavReq(String method, String url) {
        HttpRequest.Builder b = HttpRequest.newBuilder()
                .uri(URI.create(url))
                .timeout(java.time.Duration.ofSeconds(30));
        if (webDavConfig.username != null && !webDavConfig.username.isEmpty()) {
            String auth = Base64.getEncoder().encodeToString(
                    (webDavConfig.username + ":" + (webDavConfig.password == null ? "" : webDavConfig.password))
                            .getBytes(StandardCharsets.UTF_8));
            b.header("Authorization", "Basic " + auth);
        }
        if (method.equals("PUT")) b.method("PUT", HttpRequest.BodyPublishers.noBody());
        else if (method.equals("DELETE")) b.method("DELETE", HttpRequest.BodyPublishers.noBody());
        else if (method.equals("MKCOL")) b.method("MKCOL", HttpRequest.BodyPublishers.noBody());
        else if (method.equals("GET")) b.method("GET", HttpRequest.BodyPublishers.noBody());
        return b;
    }

    /** WebDAV 上传文件（PUT） */
    private static boolean webDavPut(String remotePath, byte[] data) {
        try {
            String url = webDavUrl(remotePath);
            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create(url))
                    .timeout(java.time.Duration.ofSeconds(60))
                    .header("Content-Type", "application/octet-stream")
                    .header("Authorization", "Basic " + Base64.getEncoder().encodeToString(
                            (webDavConfig.username + ":" + (webDavConfig.password == null ? "" : webDavConfig.password))
                                    .getBytes(StandardCharsets.UTF_8)))
                    .PUT(HttpRequest.BodyPublishers.ofByteArray(data))
                    .build();
            HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString());
            return resp.statusCode() == 201 || resp.statusCode() == 204 || resp.statusCode() == 200;
        } catch (Exception e) {
            XingyueBot.LOGGER.warn("WebDAV PUT failed: {}", e.getMessage());
            return false;
        }
    }

    /** WebDAV 创建目录（MKCOL），405=已存在 也视为成功 */
    private static boolean webDavMkDir() {
        try {
            String url = webDavUrl("");
            HttpRequest req = webDavReq("MKCOL", url).build();
            HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString());
            return resp.statusCode() == 201 || resp.statusCode() == 405 || resp.statusCode() == 200;
        } catch (Exception e) {
            XingyueBot.LOGGER.warn("WebDAV MKCOL failed: {}", e.getMessage());
            return false;
        }
    }

    /** WebDAV 删除文件（DELETE） */
    private static boolean webDavDelete(String remotePath) {
        try {
            String url = webDavUrl(remotePath);
            HttpRequest req = webDavReq("DELETE", url).build();
            HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString());
            return resp.statusCode() == 200 || resp.statusCode() == 204 || resp.statusCode() == 404;
        } catch (Exception e) {
            XingyueBot.LOGGER.warn("WebDAV DELETE failed: {}", e.getMessage());
            return false;
        }
    }

    /** WebDAV 读取文件（GET） */
    private static byte[] webDavGet(String remotePath) {
        try {
            String url = webDavUrl(remotePath);
            HttpRequest req = webDavReq("GET", url).build();
            HttpResponse<byte[]> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofByteArray());
            if (resp.statusCode() == 200) return resp.body();
            return null;
        } catch (Exception e) {
            XingyueBot.LOGGER.warn("WebDAV GET failed: {}", e.getMessage());
            return null;
        }
    }

    // ==================== 容量检查 ====================

    /** 获取用户在私有图床已用容量 */
    public static synchronized long getUserUsedBytes(String username) {
        long used = 0;
        for (ImageEntry img : images) {
            if ("private".equals(img.scope) && img.uploader.equals(username)) {
                used += img.size;
            }
        }
        return used;
    }

    /** 获取用户私有图床配额（按角色） */
    public static long getUserQuota(String username, boolean isAdmin) {
        if (isAdmin) return quotaConfig.adminQuota;
        return quotaConfig.userQuota;
    }

    /** 获取公开图床已用容量 */
    public static synchronized long getPublicUsedBytes() {
        long used = 0;
        for (ImageEntry img : images) {
            if ("public".equals(img.scope)) {
                used += img.size;
            }
        }
        return used;
    }

    /** 检查私有图床容量是否足够 */
    public static synchronized boolean canUploadPrivate(String username, boolean isAdmin, long size) {
        long used = getUserUsedBytes(username);
        long quota = getUserQuota(username, isAdmin);
        return (used + size) <= quota;
    }

    /** 检查公开图床容量是否足够 */
    public static synchronized boolean canUploadPublic(long size) {
        long used = getPublicUsedBytes();
        return (used + size) <= quotaConfig.publicTotalLimit;
    }

    // ==================== 公开 API ====================

    /**
     * 上传图片
     * @param scope "private" 或 "public"
     */
    public static synchronized ImageEntry upload(String username, String fileName, byte[] imageBytes, String mimeType, String scope, boolean isAdmin) {
        return upload(username, fileName, imageBytes, mimeType, scope, isAdmin, null);
    }

    /** 上传图片（带文件夹） */
    public static synchronized ImageEntry upload(String username, String fileName, byte[] imageBytes, String mimeType, String scope, boolean isAdmin, String folder) {
        // 容量检查
        if ("public".equals(scope)) {
            if (!canUploadPublic(imageBytes.length)) {
                XingyueBot.LOGGER.warn("Public image host quota exceeded");
                return null;
            }
        } else {
            if (!canUploadPrivate(username, isAdmin, imageBytes.length)) {
                XingyueBot.LOGGER.warn("User '{}' private quota exceeded", username);
                return null;
            }
        }

        String safeName = fileName.replaceAll("[^a-zA-Z0-9._\\u4e00-\\u9fa5-]", "_");
        if (safeName.isEmpty()) safeName = "image.png";
        String uniqueName = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMddHHmmss")) + "_" +
                UUID.randomUUID().toString().substring(0, 6) + "_" + safeName;

        // 本地总是保存一份（WebDAV 模式下本地作为缓存/回退）
        Path targetDir = "public".equals(scope) ? PUBLIC_UPLOADS : LOCAL_UPLOADS;
        Path localFile = targetDir.resolve(uniqueName);
        try {
            Files.createDirectories(targetDir);
            Files.write(localFile, imageBytes);
        } catch (IOException e) {
            XingyueBot.LOGGER.warn("Failed to write local copy: {}", e.getMessage());
            return null;
        }

        // WebDAV 模式下同步到远程
        if (webDavConfig.enabled) {
            if (!webDavMkDir()) {
                XingyueBot.LOGGER.warn("WebDAV mkdir failed, falling back to local");
            }
            boolean saved = webDavPut((("public".equals(scope) ? "public/" : "private/") + uniqueName), imageBytes);
            if (!saved) {
                XingyueBot.LOGGER.warn("WebDAV upload failed for {}, using local", uniqueName);
            }
        }

        ImageEntry entry = new ImageEntry();
        entry.id = UUID.randomUUID().toString();
        entry.name = fileName;
        entry.filename = uniqueName;
        entry.uploader = username;
        entry.time = LocalDateTime.now().format(DTF);
        entry.size = imageBytes.length;
        entry.storage = webDavConfig.enabled ? "webdav" : "local";
        entry.scope = scope == null ? "private" : scope;
        entry.folder = folder;
        images.add(0, entry);
        save();
        XingyueBot.LOGGER.info("ImageHost upload by '{}': {} ({} bytes, {}, {})", username, uniqueName, imageBytes.length, entry.storage, entry.scope);
        return entry;
    }

    /**
     * 获取图片列表
     * @param scope "private" 或 "public"
     * @param username 当前用户（private 按用户隔离；public 全部可见）
     */
    public static synchronized List<ImageEntry> list(String username, String scope) {
        return list(username, scope, null);
    }

    /** 图片列表（按文件夹过滤，folder=null 只看根目录） */
    public static synchronized List<ImageEntry> list(String username, String scope, String folder) {
        List<ImageEntry> result = new ArrayList<>();
        for (ImageEntry img : images) {
            boolean folderMatch = (folder == null)
                    ? (img.folder == null || img.folder.isEmpty())
                    : folder.equals(img.folder);
            if (!folderMatch) continue;
            if ("public".equals(scope)) {
                if ("public".equals(img.scope)) result.add(img);
            } else {
                if ("private".equals(img.scope) && (img.uploader.equals(username) || "admin".equals(username))) {
                    result.add(img);
                }
            }
        }
        return result;
    }

    /** 列出全部图片（不按文件夹过滤，供容量统计/全量使用） */
    public static synchronized List<ImageEntry> listAll(String username, String scope) {
        List<ImageEntry> result = new ArrayList<>();
        for (ImageEntry img : images) {
            if ("public".equals(scope)) {
                if ("public".equals(img.scope)) result.add(img);
            } else {
                if ("private".equals(img.scope) && (img.uploader.equals(username) || "admin".equals(username))) {
                    result.add(img);
                }
            }
        }
        return result;
    }

    // ==================== 文件夹操作 ====================

    /** 创建文件夹。公开图床非管理员每人限 1 个（admin 无限），私有图床无限 */
    public static synchronized FolderEntry createFolder(String username, String name, String scope) {
        return createFolder(username, name, scope, false);
    }

    /** 创建文件夹。公开图床非管理员每人限 1 个（admin 无限），私有图床无限 */
    public static synchronized FolderEntry createFolder(String username, String name, String scope, boolean isAdmin) {
        if (name == null || name.trim().isEmpty()) return null;
        name = name.trim();
        if (name.length() > 50) name = name.substring(0, 50);
        // 公开图床非管理员每人仅可创建 1 个；admin 可无限创建
        if ("public".equals(scope) && !isAdmin) {
            for (FolderEntry f : folders) {
                if ("public".equals(f.scope) && f.owner.equals(username)) {
                    return null; // 已有一个
                }
            }
        }
        FolderEntry f = new FolderEntry();
        f.id = UUID.randomUUID().toString();
        f.name = name;
        f.owner = username;
        f.scope = scope;
        f.createdAt = LocalDateTime.now().format(DTF);
        folders.add(f);
        save();
        return f;
    }

    /** 获取文件夹列表（public 只显示自己创建的 + admin 全量；private 所有人（含 admin）只显示自己创建的） */
    public static synchronized List<FolderEntry> listFolders(String username, String scope, boolean isAdmin) {
        List<FolderEntry> result = new ArrayList<>();
        for (FolderEntry f : folders) {
            if ("public".equals(scope)) {
                if ("public".equals(f.scope) && (f.owner.equals(username) || isAdmin)) result.add(f);
            } else {
                if ("private".equals(f.scope) && f.owner.equals(username)) {
                    result.add(f);
                }
            }
        }
        return result;
    }

    /** 重命名文件夹（仅 owner 或 admin） */
    public static synchronized boolean renameFolder(String id, String username, String newName, boolean isAdmin) {
        if (newName == null || newName.trim().isEmpty()) return false;
        FolderEntry f = getFolderById(id);
        if (f == null) return false;
        if (!isAdmin && !f.owner.equals(username)) return false;
        f.name = newName.trim();
        save();
        return true;
    }

    /** 删除文件夹（仅 owner 或 admin；文件夹内图片回到根目录） */
    public static synchronized boolean deleteFolder(String id, String username, boolean isAdmin) {
        FolderEntry f = getFolderById(id);
        if (f == null) return false;
        if (!isAdmin && !f.owner.equals(username)) return false;
        folders.remove(f);
        // 文件夹内图片归回根目录
        for (ImageEntry img : images) {
            if (id.equals(img.folder)) img.folder = null;
        }
        save();
        return true;
    }

    /** 移动图片到文件夹 */
    public static synchronized boolean moveImageToFolder(String imageId, String folderId, String username, boolean isAdmin) {
        ImageEntry img = getById(imageId);
        if (img == null) return false;
        if (!isAdmin && !img.uploader.equals(username)) return false;
        if (folderId == null || folderId.isEmpty()) {
            img.folder = null;
        } else {
            FolderEntry f = getFolderById(folderId);
            if (f == null) return false;
            if (!isAdmin && !f.owner.equals(username)) return false;
            img.folder = folderId;
        }
        save();
        return true;
    }

    /** 获取文件夹 */
    public static synchronized FolderEntry getFolderById(String id) {
        for (FolderEntry f : folders) {
            if (f.id.equals(id)) return f;
        }
        return null;
    }

    /** 删除图片（public：admin 或上传者可删；private：admin 或上传者可删） */
    public static synchronized boolean delete(String id, String username, boolean isAdmin) {
        ImageEntry target = null;
        for (ImageEntry img : images) {
            if (img.id.equals(id)) {
                target = img;
                break;
            }
        }
        if (target == null) return false;
        if (!isAdmin && !target.uploader.equals(username)) return false;

        if ("webdav".equals(target.storage)) {
            String remotePath = (("public".equals(target.scope) ? "public/" : "private/") + target.filename);
            webDavDelete(remotePath);
        }
        if ("tg".equals(target.storage) && target.tgId != null) {
            deleteTgFile(target.tgId);
        }
        if (!"tg".equals(target.storage)) {
            Path targetDir = "public".equals(target.scope) ? PUBLIC_UPLOADS : LOCAL_UPLOADS;
            try {
                Files.deleteIfExists(targetDir.resolve(target.filename));
            } catch (IOException ignored) {}
        }
        images.remove(target);
        save();
        return true;
    }

    /** 读取图片内容（本地或 WebDAV；TG 文件由 Worker 代理，不经过此方法） */
    public static byte[] readContent(ImageEntry entry) {
        if ("tg".equals(entry.storage)) return null; // TG 文件由 Worker 代理
        if ("webdav".equals(entry.storage)) {
            String remotePath = (("public".equals(entry.scope) ? "public/" : "private/") + entry.filename);
            byte[] remote = webDavGet(remotePath);
            if (remote != null) return remote;
            // 回退本地缓存
        }
        Path targetDir = "public".equals(entry.scope) ? PUBLIC_UPLOADS : LOCAL_UPLOADS;
        try {
            return Files.readAllBytes(targetDir.resolve(entry.filename));
        } catch (IOException e) {
            return null;
        }
    }

    /** 获取单个图片条目 */
    public static synchronized ImageEntry getById(String id) {
        for (ImageEntry img : images) {
            if (img.id.equals(id)) return img;
        }
        return null;
    }

    /** 更新 WebDAV 配置 */
    public static synchronized void updateWebDavConfig(WebDavConfig cfg) {
        webDavConfig = cfg;
        if (webDavConfig == null) webDavConfig = new WebDavConfig();
        save();
    }

    public static WebDavConfig getWebDavConfig() {
        return webDavConfig;
    }

    /** 更新容量配置 */
    public static synchronized void updateQuotaConfig(QuotaConfig cfg) {
        quotaConfig = cfg;
        if (quotaConfig == null) quotaConfig = new QuotaConfig();
        save();
    }

    public static QuotaConfig getQuotaConfig() {
        return quotaConfig;
    }

    /** 更新 TG 云储存配置 */
    public static synchronized void updateTgConfig(TgConfig cfg) {
        tgConfig = cfg;
        if (tgConfig == null) tgConfig = new TgConfig();
        save();
    }

    public static TgConfig getTgConfig() {
        return tgConfig;
    }

    public static boolean isTgEnabled() {
        return tgConfig.enabled && tgConfig.workerUrl != null && !tgConfig.workerUrl.isEmpty();
    }

    /** 图床模块（含公开视频）是否走 TG 储存 */
    public static boolean isTgImageHostEnabled() {
        return isTgEnabled() && tgConfig.imageHostEnabled;
    }

    /** 皮肤站模块是否走 TG 储存 */
    public static boolean isTgSkinEnabled() {
        return isTgEnabled() && tgConfig.skinEnabled;
    }

    /** 文件库模块是否走 TG 储存 */
    public static boolean isTgFileLibraryEnabled() {
        return isTgEnabled() && tgConfig.fileLibraryEnabled;
    }

    // ==================== TG 存储操作 ====================

    /** 生成 TG 短 ID（时间戳base36 + 3位随机） */
    private static String generateTgShortId() {
        String ts = Long.toString(System.currentTimeMillis(), 36);
        String rnd = Integer.toString((int) (Math.random() * 46656), 36);
        while (rnd.length() < 3) rnd = "0" + rnd;
        return ts + rnd;
    }

    /** 写入 TG 清单 JSON（无缩略图） */
    public static synchronized String writeTgManifest(String filename, String mime, long size,
                                                      String fileId, String filePath,
                                                      int messageId) {
        return writeTgManifestTo(TG_STORE_DIR, filename, mime, size, fileId, filePath, messageId, null, null);
    }

    /** 写入 TG 清单 JSON（含缩略图） */
    public static synchronized String writeTgManifest(String filename, String mime, long size,
                                                      String fileId, String filePath,
                                                      int messageId, String thumbFid, String thumbFp) {
        return writeTgManifestTo(TG_STORE_DIR, filename, mime, size, fileId, filePath, messageId, thumbFid, thumbFp);
    }

    /** 写入 TG 清单到指定目录（支持缩略图） */
    public static synchronized String writeTgManifestTo(Path dir, String filename, String mime, long size,
                                                        String fileId, String filePath, int messageId,
                                                        String thumbFid, String thumbFp) {
        try {
            Files.createDirectories(dir);
            String id = generateTgShortId();
            JsonObject manifest = new JsonObject();
            manifest.addProperty("filename", filename);
            manifest.addProperty("mime", mime);
            manifest.addProperty("size", size);
            manifest.addProperty("storage", "tg");
            JsonArray chunks = new JsonArray();
            JsonObject chunk = new JsonObject();
            chunk.addProperty("index", 0);
            chunk.addProperty("fid", fileId);
            if (filePath != null) chunk.addProperty("filePath", filePath);
            chunk.addProperty("size", size);
            chunks.add(chunk);
            manifest.add("chunks", chunks);
            JsonArray msgIds = new JsonArray();
            msgIds.add(messageId);
            manifest.add("msgIds", msgIds);
            if (thumbFid != null) manifest.addProperty("thumb_fid", thumbFid);
            if (thumbFp != null) manifest.addProperty("thumb_fp", thumbFp);
            Path tmp = dir.resolve(id + ".tmp");
            Path target = dir.resolve(id + ".json");
            Files.writeString(tmp, GSON.toJson(manifest), StandardCharsets.UTF_8);
            Files.move(tmp, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            XingyueBot.LOGGER.info("TG manifest written to {}: {}", dir, id);
            return id;
        } catch (Exception e) {
            XingyueBot.LOGGER.error("Failed to write TG manifest: {}", e.getMessage());
            return null;
        }
    }

    /** 写入多分片 TG 清单（浏览器直传分片后登记） */
    public static synchronized String writeTgManifestChunks(String filename, String mime, long size,
                                                            JsonArray chunks, JsonArray msgIds) {
        try {
            Files.createDirectories(TG_STORE_DIR);
            String id = generateTgShortId();
            JsonObject manifest = new JsonObject();
            manifest.addProperty("filename", filename);
            manifest.addProperty("mime", mime);
            manifest.addProperty("size", size);
            manifest.addProperty("storage", "tg");
            manifest.add("chunks", chunks);
            manifest.add("msgIds", msgIds);
            Path tmp = TG_STORE_DIR.resolve(id + ".tmp");
            Path target = TG_STORE_DIR.resolve(id + ".json");
            Files.writeString(tmp, GSON.toJson(manifest), StandardCharsets.UTF_8);
            Files.move(tmp, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            XingyueBot.LOGGER.info("TG chunked manifest written: {} ({} chunks)", id, chunks.size());
            return id;
        } catch (Exception e) {
            XingyueBot.LOGGER.error("Failed to write chunked TG manifest: {}", e.getMessage());
            return null;
        }
    }

    /** 读取 TG 清单（搜索所有子目录） */
    public static JsonObject readTgManifest(String id) {
        for (Path dir : ALL_TG_DIRS) {
            try {
                Path p = dir.resolve(id + ".json");
                if (Files.isRegularFile(p)) {
                    return JsonParser.parseString(Files.readString(p)).getAsJsonObject();
                }
            } catch (Exception e) {
                XingyueBot.LOGGER.warn("Failed to read TG manifest {}: {}", id, e.getMessage());
            }
        }
        return null;
    }

    /** 删除 TG 清单（搜索所有子目录） */
    public static void deleteTgManifest(String id) {
        for (Path dir : ALL_TG_DIRS) {
            try { Files.deleteIfExists(dir.resolve(id + ".json")); } catch (Exception ignored) {}
        }
    }

    /** 获取 TG 文件的访问 URL */
    public static String getTgFileUrl(String id) {
        String base = tgConfig.workerUrl;
        if (base == null || base.isEmpty()) return null;
        if (base.endsWith("/")) base = base.substring(0, base.length() - 1);
        return base + "/f/" + id;
    }

    /** 通过 Worker 删除 TG 频道消息 + 本地清单 */
    public static void deleteTgFile(String tgId) {
        try {
            JsonObject manifest = readTgManifest(tgId);
            if (manifest != null && manifest.has("msgIds")) {
                String workerUrl = tgConfig.workerUrl;
                String storeKey = tgConfig.storeKey;
                if (workerUrl != null && !workerUrl.isEmpty() && storeKey != null && !storeKey.isEmpty()) {
                    if (workerUrl.endsWith("/")) workerUrl = workerUrl.substring(0, workerUrl.length() - 1);
                    String msgIdStr = "";
                    for (var e : manifest.getAsJsonArray("msgIds")) {
                        if (!msgIdStr.isEmpty()) msgIdStr += ",";
                        msgIdStr += e.getAsString();
                    }
                    java.net.http.HttpRequest req = java.net.http.HttpRequest.newBuilder()
                            .uri(URI.create(workerUrl + "/del/" + tgId + "?msgIds=" + msgIdStr))
                            .header("X-Store-Key", storeKey)
                            .DELETE()
                            .build();
                    httpClient.send(req, java.net.http.HttpResponse.BodyHandlers.ofString());
                }
            }
            deleteTgManifest(tgId);
        } catch (Exception e) {
            XingyueBot.LOGGER.warn("Failed to delete TG file {}: {}", tgId, e.getMessage());
        }
    }

    /** 统计信息 */
    public static synchronized Map<String, Object> stats() {
        long privateBytes = 0;
        long publicBytes = 0;
        int privateCount = 0;
        int publicCount = 0;
        for (ImageEntry img : images) {
            if ("public".equals(img.scope)) {
                publicBytes += img.size;
                publicCount++;
            } else {
                privateBytes += img.size;
                privateCount++;
            }
        }
        return Map.of(
                "privateCount", privateCount,
                "privateBytes", privateBytes,
                "publicCount", publicCount,
                "publicBytes", publicBytes
        );
    }

    /** 获取图片列表（供外部直接操作，如 TG 上传后写入索引） */
    public static List<ImageEntry> getImagesList() { return images; }

    /** 持久化（供外部调用） */
    public static void persist() { save(); }

    /** 测试 WebDAV 连接（写入测试文件再删除） */
    public static boolean testWebDavConnection(String url, String username, String password, String imgDir) {
        try {
            String base = url;
            if (!base.endsWith("/")) base += "/";
            String dir = imgDir == null ? "" : imgDir.replaceAll("^/+|/+$", "");
            String testPath = dir + "/.test_" + System.currentTimeMillis() + ".txt";
            String fullUrl = base + testPath;
            byte[] testData = "ok".getBytes(StandardCharsets.UTF_8);
            HttpClient client = HttpClient.newBuilder().build();
            String auth = "Basic " + Base64.getEncoder().encodeToString(
                    (username + ":" + (password == null ? "" : password)).getBytes(StandardCharsets.UTF_8));

            HttpRequest putReq = HttpRequest.newBuilder()
                    .uri(URI.create(fullUrl))
                    .timeout(java.time.Duration.ofSeconds(30))
                    .header("Authorization", auth)
                    .PUT(HttpRequest.BodyPublishers.ofByteArray(testData))
                    .build();
            HttpResponse<String> putResp = client.send(putReq, HttpResponse.BodyHandlers.ofString());
            if (putResp.statusCode() != 201 && putResp.statusCode() != 204 && putResp.statusCode() != 200) {
                return false;
            }
            HttpRequest delReq = HttpRequest.newBuilder()
                    .uri(URI.create(fullUrl))
                    .timeout(java.time.Duration.ofSeconds(30))
                    .header("Authorization", auth)
                    .method("DELETE", HttpRequest.BodyPublishers.noBody())
                    .build();
            client.send(delReq, HttpResponse.BodyHandlers.ofString());
            return true;
        } catch (Exception e) {
            XingyueBot.LOGGER.warn("WebDAV test failed: {}", e.getMessage());
            return false;
        }
    }
}
