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
        public String passwordHash;  // 访问/分享密码（null = 无密码）
        public String parent;        // 上级文件夹 id（null = 根目录）
    }

    /** 文件夹分享记录（kind: "image" 图片文件夹 / "video" 视频文件夹） */
    public static class FolderShare {
        public String id;
        public String kind = "image";
        public String folderId;
        public String scope;         // 图片文件夹所属图床；视频为空
        public String name;          // 分享标题
        public String passwordHash;  // null = 无密码
        public String createdAt;
        public long expireAt;        // 0 = 永久
        public String creator;
        public int views;
    }

    /** 收藏夹设置（每个用户一条） */
    public static class FavoriteProfile {
        public String username;
        public boolean shareEnabled;   // 是否允许通过链接分享收藏夹
        public String shareId;         // 分享 id（开启时生成）
        public boolean blogVisible;    // 是否在博客个人资料卡展示收藏夹入口
        public List<String> blogShowcase = new ArrayList<>(); // 博客资料卡 9 宫格自定义图片 id（最多 9，按顺序）
        public String createdAt;
    }

    /** 收藏项（type: image 图片 / video 视频） */
    public static class FavoriteItem {
        public String username;
        public String itemId;
        public String type;            // "image" / "video"
        public String scope;           // image: private / public；video: 空
        public String createdAt;
    }

    /** 收藏夹存储文件（与 images.json 分开，避免主索引膨胀） */
    private static final Path FAV_FILE = IMG_DIR.resolve("favorites.json");
    private static final List<FavoriteProfile> favProfiles = new ArrayList<>();
    private static final List<FavoriteItem> favItems = new ArrayList<>();

    /** 文件夹列表 */
    private static final List<FolderEntry> folders = new ArrayList<>();

    /** 文件夹分享列表 */
    private static final List<FolderShare> folderShares = new ArrayList<>();

    /** 视频文件夹（存 tgstore/video/folders.json，与图床文件夹完全隔离） */
    public static class VideoFolder {
        public String id;
        public String name;
        public String owner;
        public String createdAt;
        public String passwordHash;
        public String parent;        // 上级视频文件夹 id（null = 根目录）
    }

    private static final List<VideoFolder> videoFolders = new ArrayList<>();
    private static final Path VIDEO_FOLDER_FILE = Path.of("tgstore/video/folders.json");
    private static boolean videoFoldersLoaded = false;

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
        public long maxSize = 5L * 1024 * 1024 * 1024;
        public boolean imageHostEnabled = true;   // 图床文件储存（含公开视频）
        public boolean skinEnabled = false;       // 皮肤站文件储存
        public boolean fileLibraryEnabled = false; // 文件库文件储存
        /** 视频分片大小（MB）：分片越小，拖动进度条越快，但上传耗时更长 */
        public int videoChunkMb = 20;
        /** 图床（图片/文件库等）分片大小（MB） */
        public int imageChunkMb = 20;
        /** 单张图片大小上限（MB），默认 20 */
        public int imageMaxMb = 20;
    }

    /** 容量配置 */
    public static class QuotaConfig {
        public long publicTotalLimit = 50L * 1024 * 1024 * 1024;   // 公开图床总容量 50G
        public long videoPublicTotalLimit = 50L * 1024 * 1024 * 1024; // 公开视频总容量 50G
        public long userQuota = 5L * 1024 * 1024 * 1024;           // user/blogadmin 每人 5G
        public long adminQuota = 10L * 1024 * 1024 * 1024;         // admin 每人 10G
        public long fileLibraryQuota = 50L * 1024 * 1024 * 1024;   // 文件库配额 50G
        /** 单用户私有图床配额覆盖（用户名 → 字节数），未列出的用户走 userQuota/adminQuota */
        public java.util.Map<String, Long> userQuotaOverrides = new java.util.LinkedHashMap<>();

        /** 视频文件夹每用户默认配额（该用户自己创建的文件夹 + 子文件夹的总占用） */
        public long videoFolderUserQuota = 2L * 1024 * 1024 * 1024;

        /** 单用户视频文件夹配额覆盖（用户名 → 字节数），未列出的走 videoFolderUserQuota */
        public java.util.Map<String, Long> videoFolderQuotaOverrides = new java.util.LinkedHashMap<>();

        /** 图床单次批量上传的图片数量上限（可在图床设置页修改，仅 admin / 图床管理员） */
        public int imageUploadBatchLimit = 8;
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
                if (quotaConfig.userQuotaOverrides == null) quotaConfig.userQuotaOverrides = new java.util.LinkedHashMap<>();
                if (quotaConfig.videoFolderQuotaOverrides == null) quotaConfig.videoFolderQuotaOverrides = new java.util.LinkedHashMap<>();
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
                if (root.has("folderShares")) {
                    JsonArray arr = root.getAsJsonArray("folderShares");
                    folderShares.clear();
                    for (var e : arr) {
                        FolderShare s = GSON.fromJson(e.getAsJsonObject(), FolderShare.class);
                        if (s != null) folderShares.add(s);
                    }
                }
            }
            // 收藏夹数据（独立文件，缺失时忽略）
            if (Files.isRegularFile(FAV_FILE)) {
                JsonObject fav = JsonParser.parseString(Files.readString(FAV_FILE)).getAsJsonObject();
                if (fav.has("profiles")) {
                    favProfiles.clear();
                    for (var e : fav.getAsJsonArray("profiles")) {
                        FavoriteProfile p = GSON.fromJson(e.getAsJsonObject(), FavoriteProfile.class);
                        if (p != null && p.username != null) favProfiles.add(p);
                    }
                }
                if (fav.has("items")) {
                    favItems.clear();
                    for (var e : fav.getAsJsonArray("items")) {
                        FavoriteItem it = GSON.fromJson(e.getAsJsonObject(), FavoriteItem.class);
                        if (it != null && it.username != null && it.itemId != null) favItems.add(it);
                    }
                }
            }
        } catch (Exception e) {
            XingyueBot.LOGGER.error("Failed to load ImageHostStore ({}), trying to salvage", e.getMessage());
            // 1) 先尝试从半截文件里抢救出完整条目（进程中断导致的截断）
            if (salvageFrom(INDEX_FILE)) {
                XingyueBot.LOGGER.warn("Salvaged image index: {} images, {} folders", images.size(), folders.size());
                // 抢救成功后立刻落盘为完整文件，并把坏文件留档
                try { Files.copy(INDEX_FILE, INDEX_FILE.resolveSibling("images.json.corrupt-" + System.currentTimeMillis()),
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING); } catch (Exception ignored) {}
                save();
            } else {
                // 2) 抢救不了 → 留档坏文件，回退上一次备份
                try {
                    Path bad = INDEX_FILE.resolveSibling("images.json.corrupt-" + System.currentTimeMillis());
                    if (Files.isRegularFile(INDEX_FILE)) Files.move(INDEX_FILE, bad, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                    XingyueBot.LOGGER.warn("Corrupted image index moved to {}", bad);
                } catch (Exception ignored) {}
                loadBackup();
            }
        } finally {
            // 绝不能把 null 配置留给调用方：null 会让上传/统计直接 NPE（表现为「上传失败」「页面加载不出内容」）
            if (webDavConfig == null) webDavConfig = new WebDavConfig();
            if (tgConfig == null) tgConfig = new TgConfig();
            if (quotaConfig == null) quotaConfig = new QuotaConfig();
            if (quotaConfig.userQuotaOverrides == null) quotaConfig.userQuotaOverrides = new java.util.LinkedHashMap<>();
            if (quotaConfig.videoFolderQuotaOverrides == null) quotaConfig.videoFolderQuotaOverrides = new java.util.LinkedHashMap<>();
            // 一次性迁移：早期默认配额太小（视频 5G 总池装不下单个 5GB 文件），
            // 仍停留在旧默认值的安装自动上调；管理员手工改过的不动。
            if (quotaConfig.publicTotalLimit == 5L * 1024 * 1024 * 1024
                    && quotaConfig.videoPublicTotalLimit == 5L * 1024 * 1024 * 1024
                    && quotaConfig.userQuota == 512L * 1024 * 1024
                    && quotaConfig.adminQuota == 1L * 1024 * 1024 * 1024
                    && quotaConfig.fileLibraryQuota == 10L * 1024 * 1024 * 1024) {
                quotaConfig.publicTotalLimit = new QuotaConfig().publicTotalLimit;
                quotaConfig.videoPublicTotalLimit = new QuotaConfig().videoPublicTotalLimit;
                quotaConfig.userQuota = new QuotaConfig().userQuota;
                quotaConfig.adminQuota = new QuotaConfig().adminQuota;
                quotaConfig.fileLibraryQuota = new QuotaConfig().fileLibraryQuota;
                XingyueBot.LOGGER.info("Quota defaults upgraded: public/video 50G, user 5G, admin 10G, filelib 50G");
            }
            // 一次性迁移：早期单文件上限硬编码为 900MB，仍停留在旧值的安装自动升到 5GB。
            if (tgConfig.maxSize == 900L * 1024 * 1024) {
                tgConfig.maxSize = new TgConfig().maxSize;
                XingyueBot.LOGGER.info("TG maxSize upgraded to 5GB");
            }
        }
    }

    /**
     * 从被截断的 images.json 里抢救数据（进程中断/磁盘满导致写到一半）。
     * 思路：逐字符扫描，跟踪字符串状态与括号深度；记录最后一个「在数组里完整闭合的对象」位置，
     * 在那里截断并补齐未闭合的括号，再按正常流程解析。成功后填充内存结构并返回 true。
     */
    private static boolean salvageFrom(Path file) {
        try {
            if (!Files.isRegularFile(file)) return false;
            String raw = Files.readString(file);
            if (raw == null || raw.trim().isEmpty()) return false;
            int cut = lastBalancedCut(raw);
            if (cut <= 0) return false;
            String repaired = closeOpen(raw.substring(0, cut));
            JsonObject root;
            try {
                root = JsonParser.parseString(repaired).getAsJsonObject();
            } catch (Exception e) {
                return false;
            }
            if (root.has("webdav")) webDavConfig = GSON.fromJson(root.get("webdav"), WebDavConfig.class);
            if (root.has("quota")) quotaConfig = GSON.fromJson(root.get("quota"), QuotaConfig.class);
            if (root.has("tg")) tgConfig = GSON.fromJson(root.get("tg"), TgConfig.class);
            int got = 0;
            if (root.has("images") && root.get("images").isJsonArray()) {
                images.clear();
                for (var e : root.getAsJsonArray("images")) {
                    if (!e.isJsonObject()) continue;
                    ImageEntry entry = GSON.fromJson(e.getAsJsonObject(), ImageEntry.class);
                    if (entry != null) {
                        if (entry.scope == null) entry.scope = "private";
                        images.add(entry);
                        got++;
                    }
                }
            }
            if (root.has("folders") && root.get("folders").isJsonArray()) {
                folders.clear();
                for (var e : root.getAsJsonArray("folders")) {
                    if (!e.isJsonObject()) continue;
                    FolderEntry f = GSON.fromJson(e.getAsJsonObject(), FolderEntry.class);
                    if (f != null) folders.add(f);
                }
            }
            if (root.has("folderShares") && root.get("folderShares").isJsonArray()) {
                folderShares.clear();
                for (var e : root.getAsJsonArray("folderShares")) {
                    if (!e.isJsonObject()) continue;
                    FolderShare s = GSON.fromJson(e.getAsJsonObject(), FolderShare.class);
                    if (s != null) folderShares.add(s);
                }
            }
            return got > 0 || root.has("folders");
        } catch (Exception e) {
            XingyueBot.LOGGER.warn("Salvage failed: {}", e.getMessage());
            return false;
        }
    }

    /** 找到字符串里最后一个「数组内对象完整闭合」的位置（不含该对象之后的内容） */
    private static int lastBalancedCut(String s) {
        boolean inStr = false, esc = false;
        int depthObj = 0, depthArr = 0;
        int lastCut = -1;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (inStr) {
                if (esc) esc = false;
                else if (c == '\\') esc = true;
                else if (c == '"') inStr = false;
                continue;
            }
            if (c == '"') { inStr = true; continue; }
            if (c == '{') depthObj++;
            else if (c == '}') {
                depthObj--;
                // 在数组里闭合的对象，或顶层对象闭合，都是安全的截断点
                if (depthObj >= 0 && (depthArr >= 1 || depthObj == 0)) lastCut = i + 1;
            } else if (c == '[') depthArr++;
            else if (c == ']') depthArr--;
        }
        return lastCut;
    }

    /** 把截断后的前缀补齐成合法 JSON：按扫描顺序关闭所有未闭合的数组/对象 */
    private static String closeOpen(String prefix) {
        boolean inStr = false, esc = false;
        StringBuilder stack = new StringBuilder();
        for (int i = 0; i < prefix.length(); i++) {
            char c = prefix.charAt(i);
            if (inStr) {
                if (esc) esc = false;
                else if (c == '\\') esc = true;
                else if (c == '"') inStr = false;
                continue;
            }
            if (c == '"') inStr = true;
            else if (c == '{') stack.append('}');
            else if (c == '[') stack.append(']');
            else if ((c == '}' || c == ']') && stack.length() > 0) stack.setLength(stack.length() - 1);
        }
        StringBuilder out = new StringBuilder(prefix);
        for (int i = stack.length() - 1; i >= 0; i--) out.append(stack.charAt(i));
        return out.toString();
    }

    /** 从 images.json.bak 恢复（主文件损坏时的兜底） */
    private static void loadBackup() {        Path bak = INDEX_FILE.resolveSibling("images.json.bak");
        if (!Files.isRegularFile(bak)) {
            XingyueBot.LOGGER.error("No image index backup available; starting with empty index");
            return;
        }
        try {
            JsonObject root = JsonParser.parseString(Files.readString(bak)).getAsJsonObject();
            if (root.has("webdav")) webDavConfig = GSON.fromJson(root.get("webdav"), WebDavConfig.class);
            if (root.has("quota")) quotaConfig = GSON.fromJson(root.get("quota"), QuotaConfig.class);
            if (root.has("tg")) tgConfig = GSON.fromJson(root.get("tg"), TgConfig.class);
            if (root.has("images")) {
                images.clear();
                for (var e : root.getAsJsonArray("images")) {
                    ImageEntry entry = GSON.fromJson(e.getAsJsonObject(), ImageEntry.class);
                    if (entry != null) {
                        if (entry.scope == null) entry.scope = "private";
                        images.add(entry);
                    }
                }
            }
            if (root.has("folders")) {
                folders.clear();
                for (var e : root.getAsJsonArray("folders")) {
                    FolderEntry f = GSON.fromJson(e.getAsJsonObject(), FolderEntry.class);
                    if (f != null) folders.add(f);
                }
            }
            if (root.has("folderShares")) {
                folderShares.clear();
                for (var e : root.getAsJsonArray("folderShares")) {
                    FolderShare s = GSON.fromJson(e.getAsJsonObject(), FolderShare.class);
                    if (s != null) folderShares.add(s);
                }
            }
            XingyueBot.LOGGER.warn("Recovered image index from backup: {} images, {} folders", images.size(), folders.size());
        } catch (Exception e) {
            XingyueBot.LOGGER.error("Failed to load image index backup: {}", e.getMessage());
        }
    }

    // ==================== 收藏夹 ====================

    private static synchronized void saveFavs() {
        try {
            Files.createDirectories(IMG_DIR);
            JsonObject root = new JsonObject();
            JsonArray pa = new JsonArray();
            for (FavoriteProfile p : favProfiles) pa.add(GSON.toJsonTree(p));
            root.add("profiles", pa);
            JsonArray ia = new JsonArray();
            for (FavoriteItem it : favItems) ia.add(GSON.toJsonTree(it));
            root.add("items", ia);
            Files.writeString(FAV_FILE, GSON.toJson(root));
        } catch (IOException e) {
            XingyueBot.LOGGER.warn("Failed to save favorites: {}", e.getMessage());
        }
    }

    /** 取用户收藏夹设置（不存在则创建） */
    public static synchronized FavoriteProfile favProfile(String username) {
        if (username == null || username.isEmpty()) return null;
        for (FavoriteProfile p : favProfiles) if (username.equals(p.username)) return p;
        FavoriteProfile p = new FavoriteProfile();
        p.username = username;
        p.createdAt = LocalDateTime.now().format(DTF);
        // 默认开启：分享收藏夹 + 在博客个人资料卡显示入口，并先生成分享 ID
        p.shareEnabled = true;
        p.blogVisible = true;
        p.shareId = "fav" + newShortId();
        favProfiles.add(p);
        saveFavs();
        return p;
    }

    /** 取用户收藏夹设置（不存在返回 null，不创建） */
    public static synchronized FavoriteProfile favProfileExists(String username) {
        if (username == null || username.isEmpty()) return null;
        for (FavoriteProfile p : favProfiles) if (username.equals(p.username)) return p;
        return null;
    }

    public static synchronized FavoriteProfile favProfileByShareId(String shareId) {
        if (shareId == null || shareId.isEmpty()) return null;
        for (FavoriteProfile p : favProfiles) {
            if (shareId.equals(p.shareId)) return p;
        }
        return null;
    }

    /** 开启/关闭收藏夹分享；开启时若无 shareId 则生成 */
    public static synchronized String setFavShare(String username, boolean enabled) {
        FavoriteProfile p = favProfile(username);
        if (p == null) return null;
        p.shareEnabled = enabled;
        if (enabled && (p.shareId == null || p.shareId.isEmpty())) {
            p.shareId = "fav" + newShortId();
        }
        saveFavs();
        return enabled ? p.shareId : null;
    }

    public static synchronized void setFavBlogVisible(String username, boolean visible) {
        FavoriteProfile p = favProfile(username);
        if (p == null) return;
        p.blogVisible = visible;
        saveFavs();
    }

    /** 设置博客资料卡 9 宫格展示的收藏内容（最多 9 个，按顺序；只接受确实收藏过的图片或视频） */
    public static synchronized void setFavBlogShowcase(String username, List<String> ids) {
        FavoriteProfile p = favProfile(username);
        if (p == null) return;
        List<String> clean = new ArrayList<>();
        if (ids != null) {
            for (String id : ids) {
                if (id == null || id.isEmpty() || clean.size() >= 9) continue;
                if (clean.contains(id)) continue;
                if (!isFavorite(username, id, "image") && !isFavorite(username, id, "video")) continue;
                clean.add(id);
            }
        }
        p.blogShowcase = clean;
        saveFavs();
    }

    public static synchronized List<FavoriteItem> listFavorites(String username) {
        List<FavoriteItem> out = new ArrayList<>();
        if (username == null) return out;
        for (FavoriteItem it : favItems) if (username.equals(it.username)) out.add(it);
        return out;
    }

    /** 某条目被多少用户收藏（用于排序） */
    public static synchronized int favCount(String itemId) {
        if (itemId == null) return 0;
        int n = 0;
        for (FavoriteItem it : favItems) if (itemId.equals(it.itemId)) n++;
        return n;
    }

    /** 批量统计收藏数：itemId -> count（避免列表接口里 N 次遍历） */
    public static synchronized java.util.Map<String, Integer> favCounts() {
        java.util.Map<String, Integer> m = new java.util.HashMap<>();
        for (FavoriteItem it : favItems) m.merge(it.itemId, 1, Integer::sum);
        return m;
    }

    public static synchronized boolean isFavorite(String username, String itemId, String type) {
        if (username == null || itemId == null) return false;
        for (FavoriteItem it : favItems) {
            if (username.equals(it.username) && itemId.equals(it.itemId) && type.equals(it.type)) return true;
        }
        return false;
    }

    public static synchronized boolean addFavorite(String username, String itemId, String type, String scope) {
        if (username == null || itemId == null || type == null) return false;
        if (isFavorite(username, itemId, type)) return true;
        FavoriteItem it = new FavoriteItem();
        it.username = username;
        it.itemId = itemId;
        it.type = type;
        it.scope = scope;
        it.createdAt = LocalDateTime.now().format(DTF);
        favItems.add(it);
        saveFavs();
        return true;
    }

    public static synchronized boolean removeFavorite(String username, String itemId, String type) {
        if (username == null || itemId == null || type == null) return false;
        boolean removed = favItems.removeIf(it -> username.equals(it.username) && itemId.equals(it.itemId) && type.equals(it.type));
        if (removed) saveFavs();
        return removed;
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
            JsonArray shareArr = new JsonArray();
            for (FolderShare s : folderShares) shareArr.add(GSON.toJsonTree(s));
            root.add("folderShares", shareArr);
            // 原子写入：先写临时文件再改名，避免进程被中断时留下半截 JSON（会污染下次启动）
            backupIndex();
            Path tmp = INDEX_FILE.resolveSibling("images.json.tmp");
            Files.writeString(tmp, GSON.toJson(root));
            Files.move(tmp, INDEX_FILE, java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                    java.nio.file.StandardCopyOption.ATOMIC_MOVE);
            // 分开保存 webdav 配置（兼容旧读取逻辑）
            Files.writeString(CONFIG_FILE, GSON.toJson(webDavConfig));
        } catch (java.nio.file.AtomicMoveNotSupportedException e) {
            try {
                Path tmp = INDEX_FILE.resolveSibling("images.json.tmp");
                Files.writeString(INDEX_FILE, Files.readString(tmp));
                Files.deleteIfExists(tmp);
                Files.writeString(CONFIG_FILE, GSON.toJson(webDavConfig));
            } catch (IOException e2) {
                XingyueBot.LOGGER.warn("Failed to save ImageHostStore: {}", e2.getMessage());
            }
        } catch (IOException e) {
            XingyueBot.LOGGER.warn("Failed to save ImageHostStore: {}", e.getMessage());
        }
    }

    /** 原子写文件（其它索引复用） */
    static void writeFileAtomic(Path target, String content) throws IOException {
        Path tmp = target.resolveSibling(target.getFileName() + ".tmp");
        Files.writeString(tmp, content);
        try {
            Files.move(tmp, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                    java.nio.file.StandardCopyOption.ATOMIC_MOVE);
        } catch (java.nio.file.AtomicMoveNotSupportedException e) {
            Files.writeString(target, content);
            Files.deleteIfExists(tmp);
        }
    }

    /** 备份当前索引（最多每 30 秒一次，避免批量删除时反复拷大文件） */
    private static long lastBackupAt = 0L;
    static void backupIndex() {
        long now = System.currentTimeMillis();
        if (now - lastBackupAt < 30_000L) return;
        lastBackupAt = now;
        try {
            Path bak = INDEX_FILE.resolveSibling("images.json.bak");
            if (Files.isRegularFile(INDEX_FILE) && Files.size(INDEX_FILE) > 64) {
                Files.copy(INDEX_FILE, bak, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException ignored) {}
    }

    // ==================== WebDAV 操作 ====================
    private static HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(java.time.Duration.ofSeconds(8))
            .executor(java.util.concurrent.Executors.newFixedThreadPool(4))
            .build();
    /** TG 删除并发度：批量删除时并行执行，避免逐条串行等待 */
    private static final int TG_DELETE_PARALLELISM = 6;
    /** 批量删除专用的线程池（与 Web 请求线程分离，不阻塞其它接口） */
    private static final java.util.concurrent.ExecutorService TG_DELETE_POOL =
            java.util.concurrent.Executors.newFixedThreadPool(TG_DELETE_PARALLELISM, r -> {
                Thread t = new Thread(r, "tg-delete");
                t.setDaemon(true);
                return t;
            });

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

    /** 获取用户私有图床配额（单用户覆盖优先，其次按角色） */
    public static long getUserQuota(String username, boolean isAdmin) {
        if (username != null && quotaConfig.userQuotaOverrides != null) {
            Long v = quotaConfig.userQuotaOverrides.get(username);
            if (v != null && v > 0) return v;
        }
        if (isAdmin) return quotaConfig.adminQuota;
        return quotaConfig.userQuota;
    }

    /** 该用户是否有单独设置的配额 */
    public static synchronized boolean hasQuotaOverride(String username) {
        if (username == null || quotaConfig.userQuotaOverrides == null) return false;
        Long v = quotaConfig.userQuotaOverrides.get(username);
        return v != null && v > 0;
    }

    /** 获取某用户的视频文件夹配额（单独覆盖优先，其次全局默认） */
    public static long getVideoFolderQuota(String username) {
        QuotaConfig q = getQuotaConfig();
        if (username != null && q.videoFolderQuotaOverrides != null) {
            Long v = q.videoFolderQuotaOverrides.get(username);
            if (v != null && v > 0) return v;
        }
        return q.videoFolderUserQuota > 0 ? q.videoFolderUserQuota : 2L * 1024 * 1024 * 1024;
    }

    /** 图床单次批量上传数量上限（默认 8，范围 1~100） */
    public static int getImageUploadBatchLimit() {
        QuotaConfig q = getQuotaConfig();
        int v = q.imageUploadBatchLimit;
        return v > 0 ? Math.min(100, v) : 8;
    }

    /** 该用户是否有单独的视频文件夹配额 */
    public static synchronized boolean hasVideoFolderQuotaOverride(String username) {
        QuotaConfig q = getQuotaConfig();
        if (username == null || q.videoFolderQuotaOverrides == null) return false;
        Long v = q.videoFolderQuotaOverrides.get(username);
        return v != null && v > 0;
    }

    /** 设置 / 清除单用户视频文件夹配额（bytes <= 0 表示清除覆盖） */
    public static synchronized void setVideoFolderQuotaOverride(String username, long bytes) {
        if (username == null || username.isEmpty()) return;
        QuotaConfig q = getQuotaConfig();
        if (q.videoFolderQuotaOverrides == null) q.videoFolderQuotaOverrides = new java.util.LinkedHashMap<>();
        if (bytes <= 0) q.videoFolderQuotaOverrides.remove(username);
        else q.videoFolderQuotaOverrides.put(username, bytes);
        save();
    }

    /** 单用户视频文件夹配额覆盖表（只读副本） */
    public static synchronized java.util.Map<String, Long> getVideoFolderQuotaOverrides() {
        QuotaConfig q = getQuotaConfig();
        if (q.videoFolderQuotaOverrides == null) return new java.util.LinkedHashMap<>();
        return new java.util.LinkedHashMap<>(q.videoFolderQuotaOverrides);
    }

    /**
     * 设置 / 清除单用户配额。
     * @param bytes <= 0 表示清除覆盖，恢复按角色配额
     */
    public static synchronized void setUserQuotaOverride(String username, long bytes) {
        if (username == null || username.isEmpty()) return;
        if (quotaConfig.userQuotaOverrides == null) quotaConfig.userQuotaOverrides = new java.util.LinkedHashMap<>();
        if (bytes <= 0) quotaConfig.userQuotaOverrides.remove(username);
        else quotaConfig.userQuotaOverrides.put(username, bytes);
        save();
    }

    /** 单用户覆盖表（只读副本） */
    public static synchronized java.util.Map<String, Long> getUserQuotaOverrides() {
        if (quotaConfig.userQuotaOverrides == null) return new java.util.LinkedHashMap<>();
        return new java.util.LinkedHashMap<>(quotaConfig.userQuotaOverrides);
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
        return createFolder(username, name, scope, isAdmin, null);
    }

    /**
     * 创建文件夹（支持多级嵌套）。
     * @param parent 上级文件夹 id；null/空 = 根目录
     */
    public static synchronized FolderEntry createFolder(String username, String name, String scope, boolean isAdmin, String parent) {
        if (name == null || name.trim().isEmpty()) return null;
        name = name.trim();
        if (name.length() > 50) name = name.substring(0, 50);
        String pid = (parent == null || parent.isEmpty()) ? null : parent;
        if (pid != null) {
            FolderEntry pf = getFolderById(pid);
            if (pf == null) return null;
            if (!isAdmin && !pf.owner.equals(username)) return null;
            if (pf.scope != null && !pf.scope.isEmpty()) scope = pf.scope;
        } else {
            // 公开图床非管理员每人仅可创建 1 个顶层文件夹；admin 可无限创建
            if ("public".equals(scope) && !isAdmin) {
                for (FolderEntry f : folders) {
                    if ("public".equals(f.scope) && f.owner.equals(username) && (f.parent == null || f.parent.isEmpty())) {
                        return null; // 已有一个
                    }
                }
            }
        }
        FolderEntry f = new FolderEntry();
        f.id = UUID.randomUUID().toString();
        f.name = name;
        f.owner = username;
        f.scope = scope;
        f.createdAt = LocalDateTime.now().format(DTF);
        f.parent = pid;
        folders.add(f);
        save();
        return f;
    }

    /** 获取文件夹列表（public 只显示自己创建的 + admin 全量；private 所有人（含 admin）只显示自己创建的） */
    public static synchronized List<FolderEntry> listFolders(String username, String scope, boolean isAdmin) {
        List<FolderEntry> result = new ArrayList<>();
        for (FolderEntry f : folders) {
            if ("public".equals(scope)) {
                // 公开图床：所有登录用户都能看到彼此创建的文件夹（只读；改名/删除仍限 owner 或 admin）
                if ("public".equals(f.scope)) result.add(f);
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
        List<String> doomed = new ArrayList<>();
        collectFolderTree(id, doomed);
        for (String fid : doomed) {
            FolderEntry target = getFolderById(fid);
            if (target != null) folders.remove(target);
            // 文件夹内图片归回根目录
            for (ImageEntry img : images) {
                if (fid.equals(img.folder)) img.folder = null;
            }
        }
        save();
        return true;
    }

    /** 递归收集文件夹及其所有子孙 id */
    public static synchronized void collectFolderTree(String id, List<String> out) {
        if (id == null) return;
        if (!out.contains(id)) out.add(id);
        for (FolderEntry f : folders) {
            if (id.equals(f.parent)) collectFolderTree(f.id, out);
        }
    }

    /** 文件夹的完整路径（"A / B / C"） */
    public static synchronized String folderPath(String id) {
        List<String> parts = new ArrayList<>();
        String cur = id;
        int guard = 0;
        while (cur != null && !cur.isEmpty() && guard++ < 64) {
            FolderEntry f = getFolderById(cur);
            if (f == null) break;
            parts.add(0, f.name);
            cur = f.parent;
        }
        return String.join(" / ", parts);
    }

    /** 把文件夹移动到另一个文件夹下（target 为 null = 移到根目录） */
    public static synchronized boolean moveFolderTo(String id, String targetParent, String username, boolean isAdmin) {
        FolderEntry f = getFolderById(id);
        if (f == null) return false;
        if (!isAdmin && !f.owner.equals(username)) return false;
        String pid = (targetParent == null || targetParent.isEmpty()) ? null : targetParent;
        if (pid != null) {
            if (pid.equals(id)) return false;
            // 不能移动到自己的子孙里（会成环）
            List<String> tree = new ArrayList<>();
            collectFolderTree(id, tree);
            if (tree.contains(pid)) return false;
            FolderEntry pf = getFolderById(pid);
            if (pf == null) return false;
            if (!isAdmin && !pf.owner.equals(username)) return false;
            if (pf.scope != null && !pf.scope.isEmpty()) f.scope = pf.scope;
        }
        f.parent = pid;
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

    /** 批量移动图片到文件夹（folderId 为 null/空 = 根目录） */
    public static synchronized int moveImagesToFolder(List<String> imageIds, String folderId, String username, boolean isAdmin) {
        return moveImagesToFolder(imageIds, folderId, null, username, isAdmin);
    }

    /**
     * 批量移动图片到文件夹，可同时切换图床（跨图床移动）。
     * @param targetScope null = 保持原图床；"private"/"public" = 移动到该图床
     */
    public static synchronized int moveImagesToFolder(List<String> imageIds, String folderId, String targetScope, String username, boolean isAdmin) {
        if (imageIds == null || imageIds.isEmpty()) return 0;
        String target = (folderId == null || folderId.isEmpty()) ? null : folderId;
        String scope = (targetScope == null || targetScope.isEmpty()) ? null : targetScope;
        if (target != null) {
            FolderEntry f = getFolderById(target);
            if (f == null) return 0;
            if (!isAdmin && !f.owner.equals(username)) return 0;
            // 目标文件夹自身所属图床为准
            if (f.scope != null && !f.scope.isEmpty()) scope = f.scope;
        }
        int moved = 0;
        for (String imageId : imageIds) {
            ImageEntry img = getById(imageId);
            if (img == null) continue;
            if (!isAdmin && !img.uploader.equals(username)) continue;
            img.folder = target;
            if (scope != null && !scope.equals(img.scope)) {
                String oldScope = img.scope;
                // WebDAV：把远程文件挪到新前缀目录
                if ("webdav".equals(img.storage)) {
                    String oldPath = ("public".equals(oldScope) ? "public/" : "private/") + img.filename;
                    String newPath = ("public".equals(scope) ? "public/" : "private/") + img.filename;
                    try {
                        byte[] data = webDavGet(oldPath);
                        if (data != null && webDavPut(newPath, data)) webDavDelete(oldPath);
                    } catch (Exception ignored) {}
                } else {
                    // 本地：在两个上传目录之间搬文件
                    Path from = ("public".equals(oldScope) ? PUBLIC_UPLOADS : LOCAL_UPLOADS).resolve(img.filename);
                    Path to = ("public".equals(scope) ? PUBLIC_UPLOADS : LOCAL_UPLOADS).resolve(img.filename);
                    try {
                        if (Files.isRegularFile(from)) {
                            Files.createDirectories(to.getParent());
                            Files.move(from, to, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                        }
                    } catch (IOException e) {
                        XingyueBot.LOGGER.warn("Failed to move image file on scope change: {}", e.getMessage());
                    }
                }
                img.scope = scope;
            }
            moved++;
        }
        if (moved > 0) save();
        return moved;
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
            // 云端消息删除改为异步：本地索引立即生效，避免批量删除时逐条串行等 TG
            queueTgDelete(target.tgId);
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
            // 兜底：早年跨图床移动只改了 scope 没搬文件，这里回退到另一个目录再试一次
            Path other = "public".equals(entry.scope) ? LOCAL_UPLOADS : PUBLIC_UPLOADS;
            try {
                return Files.readAllBytes(other.resolve(entry.filename));
            } catch (IOException e2) {
                return null;
            }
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
        if (webDavConfig == null) webDavConfig = new WebDavConfig();
        return webDavConfig;
    }

    /** 更新容量配置 */
    public static synchronized void updateQuotaConfig(QuotaConfig cfg) {
        quotaConfig = cfg;
        if (quotaConfig == null) quotaConfig = new QuotaConfig();
        save();
    }

    public static QuotaConfig getQuotaConfig() {
        if (quotaConfig == null) quotaConfig = new QuotaConfig();
        if (quotaConfig.userQuotaOverrides == null) quotaConfig.userQuotaOverrides = new java.util.LinkedHashMap<>();
        if (quotaConfig.videoFolderQuotaOverrides == null) quotaConfig.videoFolderQuotaOverrides = new java.util.LinkedHashMap<>();
        return quotaConfig;
    }

    /** 更新 TG 云储存配置 */
    public static synchronized void updateTgConfig(TgConfig cfg) {
        tgConfig = cfg;
        if (tgConfig == null) tgConfig = new TgConfig();
        save();
    }

    public static TgConfig getTgConfig() {
        if (tgConfig == null) tgConfig = new TgConfig();
        return tgConfig;
    }

    public static boolean isTgEnabled() {
        TgConfig c = getTgConfig();
        return c.enabled && c.workerUrl != null && !c.workerUrl.isEmpty();
    }

    /** 图床模块（含公开视频）是否走 TG 储存 */
    public static boolean isTgImageHostEnabled() {
        return isTgEnabled() && getTgConfig().imageHostEnabled;
    }

    /** 皮肤站模块是否走 TG 储存 */
    public static boolean isTgSkinEnabled() {
        return isTgEnabled() && getTgConfig().skinEnabled;
    }

    /** 文件库模块是否走 TG 储存 */
    public static boolean isTgFileLibraryEnabled() {
        return isTgEnabled() && getTgConfig().fileLibraryEnabled;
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
        return writeTgManifestChunks(filename, mime, size, chunks, msgIds, null, null);
    }

    /**
     * 写入多分片 TG 清单（含缩略图）。
     *
     * 缩略图为什么必须一起存：清单里没有 thumb_fid 时，视频列表只能退回
     * `<video preload="metadata">` 去拉文件头，而已知分片上传的文件每个卡片都要来一次
     * Range 请求 —— 上传越多的用户，列表滚动时烧掉的 Worker 调用就越多。
     */
    public static synchronized String writeTgManifestChunks(String filename, String mime, long size,
                                                            JsonArray chunks, JsonArray msgIds,
                                                            String thumbFid, String thumbFp) {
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
            if (thumbFid != null && !thumbFid.isEmpty()) manifest.addProperty("thumb_fid", thumbFid);
            if (thumbFp != null && !thumbFp.isEmpty()) manifest.addProperty("thumb_fp", thumbFp);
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

    /** 待删除的 TG 清单 id 队列（异步清理云端消息） */
    private static final java.util.Set<String> pendingTgDeletes =
            java.util.Collections.synchronizedSet(new java.util.LinkedHashSet<>());

    /**
     * 把 TG 文件的云端删除排进后台队列，立即返回。
     * 本地清单先保留（后台线程还要用它读 msgIds），清理完成后再删。
     */
    public static void queueTgDelete(String tgId) {
        if (tgId == null || tgId.isEmpty()) return;
        pendingTgDeletes.add(tgId);
        try {
            TG_DELETE_POOL.execute(ImageHostStore::flushTgDeletes);
        } catch (Exception e) {
            // 池已关闭（例如插件卸载）→ 退回同步删除，保证不丢任务
            deleteTgFile(tgId);
        }
    }

    /** 批量删除：一次性把队列里的云端删除做掉（内部并行） */
    public static void flushTgDeletes() {
        List<String> batch;
        synchronized (pendingTgDeletes) {
            if (pendingTgDeletes.isEmpty()) return;
            batch = new ArrayList<>(pendingTgDeletes);
            pendingTgDeletes.clear();
        }
        try {
            deleteTgFilesBatch(batch);
        } catch (Exception e) {
            XingyueBot.LOGGER.warn("TG batch delete failed: {}", e.getMessage());
        }
    }

    /** 等所有排队中的云端删除完成（关服/测试用） */
    public static void awaitTgDeletes(long timeoutMs) {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            boolean empty;
            synchronized (pendingTgDeletes) { empty = pendingTgDeletes.isEmpty(); }
            if (empty) return;
            try { Thread.sleep(20); } catch (InterruptedException e) { Thread.currentThread().interrupt(); return; }
        }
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
        deleteTgFilesBatch(java.util.List.of(tgId));
    }

    /**
     * 删除一批 TG 文件。
     * 优先用 Worker 的 /del-batch 一次请求清掉所有云端消息（N 次往返 → 1 次），
     * 该接口不存在时（旧版 Worker）回退成并行逐个 DELETE，仍是并发而非串行。
     * 单个文件失败只记日志，不影响其它文件。
     */
    public static void deleteTgFilesBatch(List<String> tgIds) {
        if (tgIds == null || tgIds.isEmpty()) return;
        String workerUrl = tgConfig.workerUrl;
        String storeKey = tgConfig.storeKey;
        boolean canRemote = workerUrl != null && !workerUrl.isEmpty()
                && storeKey != null && !storeKey.isEmpty();
        if (canRemote && workerUrl.endsWith("/")) workerUrl = workerUrl.substring(0, workerUrl.length() - 1);

        // 先把所有清单读出来，拿到每个文件的 msgIds
        Map<String, JsonArray> manifests = new java.util.LinkedHashMap<>();
        for (String tgId : tgIds) {
            try {
                JsonObject mf = readTgManifest(tgId);
                if (mf != null && mf.has("msgIds")) manifests.put(tgId, mf.getAsJsonArray("msgIds"));
            } catch (Exception e) {
                XingyueBot.LOGGER.warn("Failed to read TG manifest {}: {}", tgId, e.getMessage());
            }
        }

        boolean allDone = false;
        if (canRemote && !manifests.isEmpty()) {
            StringBuilder sb = new StringBuilder("{\"items\":[");
            boolean first = true;
            for (var en : manifests.entrySet()) {
                if (!first) sb.append(',');
                first = false;
                sb.append("{\"id\":\"").append(en.getKey()).append("\",\"msgIds\":[");
                boolean f2 = true;
                for (var e : en.getValue()) {
                    if (!f2) sb.append(',');
                    f2 = false;
                    sb.append(e.getAsString());
                }
                sb.append("]}");
            }
            sb.append("]}");
            try {
                java.net.http.HttpRequest req = java.net.http.HttpRequest.newBuilder()
                        .uri(URI.create(workerUrl + "/del-batch"))
                        .timeout(java.time.Duration.ofSeconds(60))
                        .header("X-Store-Key", storeKey)
                        .header("Content-Type", "application/json")
                        .POST(java.net.http.HttpRequest.BodyPublishers.ofString(sb.toString(), StandardCharsets.UTF_8))
                        .build();
                java.net.http.HttpResponse<String> resp = httpClient.send(req,
                        java.net.http.HttpResponse.BodyHandlers.ofString());
                if (resp.statusCode() == 200) {
                    allDone = true;   // 云端已清理（含旧 Worker 返回 404 → 走回退）
                } else {
                    XingyueBot.LOGGER.info("TG del-batch unavailable ({}), fallback to per-file delete", resp.statusCode());
                }
            } catch (Exception e) {
                XingyueBot.LOGGER.warn("TG del-batch failed, fallback: {}", e.getMessage());
            }
        }

        if (!allDone && canRemote) {
            final String baseUrl = workerUrl;
            final String skey = storeKey;
            // 回退：并行逐个 DELETE（并发，不串行）
            int par = Math.min(TG_DELETE_PARALLELISM, Math.max(1, manifests.size()));
            java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(par, r -> {
                Thread t = new Thread(r, "tg-del-batch");
                t.setDaemon(true);
                return t;
            });
            for (var en : manifests.entrySet()) {
                final String tgId = en.getKey();
                final JsonArray ids = en.getValue();
                pool.submit(() -> {
                    try {
                        StringBuilder msgIdStr = new StringBuilder();
                        for (var e : ids) {
                            if (msgIdStr.length() > 0) msgIdStr.append(',');
                            msgIdStr.append(e.getAsString());
                        }
                        java.net.http.HttpRequest req = java.net.http.HttpRequest.newBuilder()
                                .uri(URI.create(baseUrl + "/del/" + tgId + "?msgIds=" + msgIdStr))
                                .timeout(java.time.Duration.ofSeconds(25))
                                .header("X-Store-Key", skey)
                                .DELETE()
                                .build();
                        httpClient.send(req, java.net.http.HttpResponse.BodyHandlers.ofString());
                    } catch (Exception e) {
                        XingyueBot.LOGGER.warn("Failed to delete TG file {}: {}", tgId, e.getMessage());
                    }
                });
            }
            pool.shutdown();
            try {
                if (!pool.awaitTermination(40, java.util.concurrent.TimeUnit.SECONDS)) pool.shutdownNow();
            } catch (InterruptedException ie) {
                pool.shutdownNow();
                Thread.currentThread().interrupt();
            }
        }

        // 本地清单统一删除
        for (String tgId : tgIds) deleteTgManifest(tgId);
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

    // ==================== 密码工具 ====================
    // 密码一律走 FileLibraryStore 的加盐 PBKDF2（旧哈希仍可校验），
    // 裸 SHA-256 只保留作兼容，不再用于新密码。

    public static String hashPassword(String password) {
        return FileLibraryStore.hashPassword(password);
    }

    public static boolean verifyPassword(String password, String stored) {
        return FileLibraryStore.verifyPassword(password, stored);
    }

    public static String sha256(String s) {
        try {
            java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-256");
            byte[] d = md.digest(s.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : d) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Exception e) {
            return null;
        }
    }

    public static String newShortId() {
        return UUID.randomUUID().toString().replace("-", "").substring(0, 12);
    }

    // ==================== 图床文件夹密码 ====================

    /** 设置/清除图片文件夹密码（password 为空 = 清除） */
    public static synchronized boolean setFolderPassword(String folderId, String password, String username, boolean isAdmin) {
        FolderEntry f = getFolderById(folderId);
        if (f == null) return false;
        if (!isAdmin && !f.owner.equals(username)) return false;
        f.passwordHash = (password == null || password.isEmpty()) ? null : hashPassword(password);
        save();
        return true;
    }

    /** 校验图片文件夹密码 */
    public static synchronized boolean verifyFolderPassword(String folderId, String password) {
        FolderEntry f = getFolderById(folderId);
        if (f == null || f.passwordHash == null) return false;
        if (password == null) return false;
        return verifyPassword(password, f.passwordHash);
    }

    public static synchronized boolean hasFolderPassword(String folderId) {
        FolderEntry f = getFolderById(folderId);
        return f != null && f.passwordHash != null;
    }

    // ==================== 视频文件夹 ====================

    private static synchronized void loadVideoFolders() {
        if (videoFoldersLoaded) return;
        videoFoldersLoaded = true;
        try {
            if (Files.isRegularFile(VIDEO_FOLDER_FILE)) {
                JsonObject root = JsonParser.parseString(Files.readString(VIDEO_FOLDER_FILE)).getAsJsonObject();
                if (root.has("folders")) {
                    for (var e : root.getAsJsonArray("folders")) {
                        VideoFolder f = GSON.fromJson(e.getAsJsonObject(), VideoFolder.class);
                        if (f != null) videoFolders.add(f);
                    }
                }
            }
        } catch (Exception e) {
            XingyueBot.LOGGER.warn("Failed to load video folders: {}", e.getMessage());
        }
    }

    private static synchronized void saveVideoFolders() {
        try {
            Files.createDirectories(VIDEO_FOLDER_FILE.getParent());
            JsonObject root = new JsonObject();
            JsonArray arr = new JsonArray();
            for (VideoFolder f : videoFolders) arr.add(GSON.toJsonTree(f));
            root.add("folders", arr);
            Path tmp = VIDEO_FOLDER_FILE.resolveSibling("folders.json.tmp");
            Files.writeString(tmp, GSON.toJson(root), StandardCharsets.UTF_8);
            Files.move(tmp, VIDEO_FOLDER_FILE, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            videoFoldersLoaded = true;
        } catch (Exception e) {
            XingyueBot.LOGGER.warn("Failed to save video folders: {}", e.getMessage());
        }
    }

    public static synchronized VideoFolder createVideoFolder(String username, String name) {
        return createVideoFolder(username, name, null);
    }

    /** 创建视频文件夹（parent 非空时作为子文件夹） */
    public static synchronized VideoFolder createVideoFolder(String username, String name, String parent) {
        loadVideoFolders();
        if (name == null || name.trim().isEmpty()) return null;
        name = name.trim();
        if (name.length() > 50) name = name.substring(0, 50);
        String pid = (parent == null || parent.isEmpty()) ? null : parent;
        if (pid != null && getVideoFolder(pid) == null) return null;
        VideoFolder f = new VideoFolder();
        f.id = "v" + newShortId();
        f.name = name;
        f.owner = username;
        f.createdAt = LocalDateTime.now().format(DTF);
        f.parent = pid;
        videoFolders.add(f);
        saveVideoFolders();
        return f;
    }

    /** 用户自己创建的根文件夹（parent 为 null），按创建时间升序 */
    public static synchronized List<VideoFolder> userRootVideoFolders(String username) {
        loadVideoFolders();
        List<VideoFolder> out = new ArrayList<>();
        for (VideoFolder f : videoFolders) {
            if (username != null && username.equals(f.owner) && (f.parent == null || f.parent.isEmpty())) out.add(f);
        }
        out.sort((a, b) -> String.valueOf(a.createdAt).compareTo(String.valueOf(b.createdAt)));
        return out;
    }

    /** 该用户已拥有的根文件夹数量（用于「每人只能建一个」限制） */
    public static synchronized int countUserRootVideoFolders(String username) {
        return userRootVideoFolders(username).size();
    }

    /** 用户「自己的文件夹」（含子文件夹）占用的视频字节数，videoSizes 由调用方传入以避免重复读盘 */
    public static synchronized long userVideoFolderUsedBytes(String username, java.util.Map<String, Long> videoSizesByFolder) {
        loadVideoFolders();
        List<String> roots = new ArrayList<>();
        for (VideoFolder f : userRootVideoFolders(username)) roots.add(f.id);
        if (roots.isEmpty()) return 0;
        java.util.List<String> tmp = new ArrayList<>();
        for (String r : roots) collectVideoFolderTree(r, tmp);
        long used = 0;
        for (String id : tmp) {
            Long v = videoSizesByFolder.get(id);
            if (v != null) used += v;
        }
        return used;
    }

    /** 递归收集视频文件夹及其子孙 */
    public static synchronized void collectVideoFolderTree(String id, List<String> out) {
        if (id == null) return;
        if (!out.contains(id)) out.add(id);
        for (VideoFolder f : videoFolders) {
            if (id.equals(f.parent)) collectVideoFolderTree(f.id, out);
        }
    }

    /** 视频文件夹完整路径 */
    public static synchronized String videoFolderPath(String id) {
        List<String> parts = new ArrayList<>();
        String cur = id;
        int guard = 0;
        while (cur != null && !cur.isEmpty() && guard++ < 64) {
            VideoFolder f = getVideoFolder(cur);
            if (f == null) break;
            parts.add(0, f.name);
            cur = f.parent;
        }
        return String.join(" / ", parts);
    }

    /** 移动视频文件夹到目标父级（null = 根目录） */
    public static synchronized boolean moveVideoFolderTo(String id, String targetParent, String username, boolean isAdmin) {
        loadVideoFolders();
        VideoFolder f = getVideoFolder(id);
        if (f == null) return false;
        if (!isAdmin && !f.owner.equals(username)) return false;
        String pid = (targetParent == null || targetParent.isEmpty()) ? null : targetParent;
        if (pid != null) {
            if (pid.equals(id)) return false;
            List<String> tree = new ArrayList<>();
            collectVideoFolderTree(id, tree);
            if (tree.contains(pid)) return false;
            VideoFolder pf = getVideoFolder(pid);
            if (pf == null) return false;
            if (!isAdmin && !pf.owner.equals(username)) return false;
        }
        f.parent = pid;
        saveVideoFolders();
        return true;
    }

    public static synchronized List<VideoFolder> listVideoFolders(String username, boolean isAdmin) {
        loadVideoFolders();
        // 公开视频：所有登录用户都能看到彼此创建的文件夹（只读；改名/删除仍限 owner 或 admin）
        return new ArrayList<>(videoFolders);
    }

    public static synchronized VideoFolder getVideoFolder(String id) {
        loadVideoFolders();
        for (VideoFolder f : videoFolders) if (f.id.equals(id)) return f;
        return null;
    }

    public static synchronized boolean renameVideoFolder(String id, String newName, String username, boolean isAdmin) {
        VideoFolder f = getVideoFolder(id);
        if (f == null || newName == null || newName.trim().isEmpty()) return false;
        if (!isAdmin && !f.owner.equals(username)) return false;
        f.name = newName.trim();
        saveVideoFolders();
        return true;
    }

    public static synchronized boolean deleteVideoFolder(String id, String username, boolean isAdmin) {
        loadVideoFolders();
        VideoFolder f = getVideoFolder(id);
        if (f == null) return false;
        if (!isAdmin && !f.owner.equals(username)) return false;
        List<String> doomed = new ArrayList<>();
        collectVideoFolderTree(id, doomed);
        for (String fid : doomed) {
            VideoFolder target = getVideoFolder(fid);
            if (target != null) videoFolders.remove(target);
        }
        saveVideoFolders();
        return true;
    }

    public static synchronized boolean setVideoFolderPassword(String id, String password, String username, boolean isAdmin) {
        VideoFolder f = getVideoFolder(id);
        if (f == null) return false;
        if (!isAdmin && !f.owner.equals(username)) return false;
        f.passwordHash = (password == null || password.isEmpty()) ? null : hashPassword(password);
        saveVideoFolders();
        return true;
    }

    public static synchronized boolean verifyVideoFolderPassword(String id, String password) {
        VideoFolder f = getVideoFolder(id);
        if (f == null || f.passwordHash == null || password == null) return false;
        return verifyPassword(password, f.passwordHash);
    }

    // ==================== 文件夹分享 ====================

    /** 创建/更新文件夹分享（同一文件夹复用旧记录） */
    public static synchronized FolderShare createFolderShare(String kind, String folderId, String scope,
                                                             String name, String password, long expireDays, String creator) {
        FolderShare target = null;
        for (FolderShare s : folderShares) {
            if (s.kind.equals(kind) && s.folderId.equals(folderId)) { target = s; break; }
        }
        String hash = (password == null || password.isEmpty()) ? null : hashPassword(password);
        if (target == null) {
            target = new FolderShare();
            target.id = newShortId();
            target.createdAt = LocalDateTime.now().format(DTF);
            target.creator = creator;
            target.kind = kind;
            target.folderId = folderId;
            folderShares.add(target);
        }
        target.scope = scope;
        target.name = name;
        target.passwordHash = hash;
        target.expireAt = expireDays <= 0 ? 0L : System.currentTimeMillis() + expireDays * 86400_000L;
        save();
        return target;
    }

    public static synchronized FolderShare findFolderShare(String id) {
        for (FolderShare s : folderShares) if (s.id.equals(id)) return s;
        return null;
    }

    public static synchronized List<FolderShare> listFolderShares(String username, boolean isAdmin) {
        List<FolderShare> out = new ArrayList<>();
        for (FolderShare s : folderShares) {
            if (isAdmin || isFolderOwnerOf(username, s)) out.add(s);
            else if ("image".equals(s.kind) && "public".equals(s.scope)) out.add(s);
        }
        return out;
    }

    /** 该用户是否为分享所属文件夹的所有者（或分享创建者） */
    private static boolean isFolderOwnerOf(String username, FolderShare s) {
        if (username == null || s == null) return false;
        if (s.creator != null && s.creator.equals(username)) return true;
        if ("video".equals(s.kind)) {
            loadVideoFolders();
            for (VideoFolder f : videoFolders) if (f.id.equals(s.folderId)) return username.equals(f.owner);
            return false;
        }
        for (FolderEntry f : folders) if (f.id.equals(s.folderId)) return username.equals(f.owner);
        return false;
    }

    public static synchronized boolean updateFolderShare(String id, String name, String password, long expireDays) {
        return updateFolderShare(id, name, password, expireDays, true);
    }

    /**
     * 更新分享设置。
     * @param changePwd true=改密码（password 为空则清除密码）；false=保持原密码不变
     */
    public static synchronized boolean updateFolderShare(String id, String name, String password, long expireDays, boolean changePwd) {
        FolderShare s = findFolderShare(id);
        if (s == null) return false;
        if (name != null) s.name = name;
        if (changePwd) s.passwordHash = (password == null || password.isEmpty()) ? null : hashPassword(password);
        s.expireAt = expireDays <= 0 ? 0L : System.currentTimeMillis() + expireDays * 86400_000L;
        save();
        return true;
    }

    public static synchronized boolean deleteFolderShare(String id, String username, boolean isAdmin) {
        FolderShare s = findFolderShare(id);
        if (s == null) return false;
        if (!isAdmin && !isFolderOwnerOf(username, s)) return false;
        folderShares.remove(s);
        save();
        return true;
    }

    public static synchronized void bumpFolderShareView(String id) {
        FolderShare s = findFolderShare(id);
        if (s != null) { s.views++; save(); }
    }

    /** 某文件夹的分享（没有返回 null） */
    public static synchronized FolderShare shareOfFolder(String kind, String folderId) {
        for (FolderShare s : folderShares) {
            if (s.kind.equals(kind) && s.folderId.equals(folderId)) return s;
        }
        return null;
    }
}
