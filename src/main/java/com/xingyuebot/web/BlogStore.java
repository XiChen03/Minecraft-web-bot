package com.xingyuebot.web;

import com.google.gson.*;
import com.xingyuebot.XingyueBot;

import java.io.*;
import java.nio.file.*;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

public class BlogStore {
    /** 博客数据根目录（服务器根目录下的 xingyueblog） */
    public static final Path BLOG_DIR = Path.of("xingyueblog");
    /** 全局评论文件 */
    private static final Path COMMENTS_FILE = BLOG_DIR.resolve("comments.json");

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final DateTimeFormatter DTF = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    /** 所有文章: Map<文章ID, BlogPost> */
    private static final Map<Integer, BlogPost> posts = new ConcurrentHashMap<>();
    /** 每篇文章属于哪个用户: Map<文章ID, 用户名> */
    private static final Map<Integer, String> postOwners = new ConcurrentHashMap<>();
    /** 每个用户拥有的文章ID列表: Map<用户名, List<文章ID>> */
    private static final Map<String, List<Integer>> userPosts = new ConcurrentHashMap<>();
    /** 每个用户的图片目录: Map<用户名, List<图片相对路径>>（动态读取） */

    private static final AtomicInteger idSeq = new AtomicInteger(1);
    private static final AtomicInteger commentIdSeq = new AtomicInteger(1);
    private static final AtomicInteger notifIdSeq = new AtomicInteger(1);
    /** 已删除可回收的 ID 池 */
    private static final java.util.PriorityQueue<Integer> freeIds = new java.util.PriorityQueue<>();
    private static final List<Notification> notifications = new CopyOnWriteArrayList<>();
    private static final Path NOTIFICATIONS_FILE = BLOG_DIR.resolve("notifications.json");
    private static final List<BlogComment> comments = new CopyOnWriteArrayList<>();

    // ==================== 分类与标签管理 ====================
    /** 系统预定义分类列表 */
    private static final List<String> managedCategories = new CopyOnWriteArrayList<>();
    /** 系统预定义标签列表 */
    private static final List<String> managedTags = new CopyOnWriteArrayList<>();
    /** 分类配置文件路径 */
    private static final Path CATEGORIES_FILE = BLOG_DIR.resolve("categories.json");
    /** 标签配置文件路径 */
    private static final Path TAGS_FILE = BLOG_DIR.resolve("tags.json");

    // ==================== 数据模型 ====================

    public static class BlogPost {
        public int id;
        public String title;
        public String content;
        public String summary;
        public String thumbnail;
        public String author;
        public String category;
        public List<String> tags;
        public String createdAt;
        public String updatedAt;
        public int likes;
        public int views;
        public Set<String> likedBy; // 点赞用户列表

        public BlogPost() {}

        public BlogPost(int id, String title, String content, String summary, String author,
                        String category, List<String> tags, String createdAt, String updatedAt) {
            this.id = id;
            this.title = title;
            this.content = content;
            this.summary = summary;
            this.author = author;
            this.category = category;
            this.tags = tags;
            this.createdAt = createdAt;
            this.updatedAt = updatedAt;
            this.likes = 0;
            this.views = 0;
            this.likedBy = new HashSet<>();
        }
    }

    public static class BlogComment {
        public int id;
        public int postId;
        public int parentId;   // 0=顶层评论，>0=回复的评论 id
        public String author;
        public String content;
        public String createdAt;
        public int likes;
        public Set<String> likedBy; // 点赞用户列表

        public BlogComment() {}

        public BlogComment(int id, int postId, String author, String content, String createdAt) {
            this.id = id;
            this.postId = postId;
            this.author = author;
            this.content = content;
            this.createdAt = createdAt;
            this.likes = 0;
            this.likedBy = new HashSet<>();
        }
    }

    // ==================== 通知模型 ====================

    public static class Notification {
        public int id;
        public String type;       // "comment" | "like" | "comment_like"
        public int postId;
        public int commentId;
        public String fromUser;
        public String content;    // 预览文本
        public String createdAt;
        public boolean unread;
        public String targetUser;

        public Notification() {}

        public Notification(int id, String type, int postId, int commentId, String fromUser, String content, String createdAt, String targetUser) {
            this.id = id;
            this.type = type;
            this.postId = postId;
            this.commentId = commentId;
            this.fromUser = fromUser;
            this.content = content;
            this.createdAt = createdAt;
            this.unread = true;
            this.targetUser = targetUser;
        }
    }

    // ==================== 路径工具 ====================

    /** 获取某个用户的博客数据目录 */
    public static Path getUserDir(String username) {
        // 防止路径穿越
        String safe = username.replaceAll("[^a-zA-Z0-9_\\u4e00-\\u9fa5]", "_");
        return BLOG_DIR.resolve(safe);
    }

    /** 获取某个用户的 posts.json */
    private static Path getUserPostsFile(String username) {
        return getUserDir(username).resolve("posts.json");
    }

    /** 获取某个用户的图片目录 */
    public static Path getUserImagesDir(String username) {
        return getUserDir(username).resolve("images");
    }

    // ==================== 加载与保存 ====================

    public static void load() {
        posts.clear();
        postOwners.clear();
        userPosts.clear();
        comments.clear();
        notifications.clear();
        managedCategories.clear();
        managedTags.clear();
        uploadedImages.clear();
        try {
            Files.createDirectories(BLOG_DIR);
            loadNotifications();
            loadCategories();
            loadTags();
            loadAllUsersPosts();
            loadComments();
            loadImageIndex();
            // 启动定时清理线程（每5分钟清理一次过期图片）
            Thread cleaner = new Thread(() -> {
                while (true) {
                    try { Thread.sleep(1_800_000); } catch (InterruptedException e) { Thread.currentThread().interrupt(); break; }
                    java.util.Calendar cal = java.util.Calendar.getInstance();
                    int hour = cal.get(java.util.Calendar.HOUR_OF_DAY);
                    int minute = cal.get(java.util.Calendar.MINUTE);
                    // 每天凌晨 4:00~4:10 之间执行一次
                    if (hour == 4 && minute < 10) {
                        try { int n = cleanOrphanedImages(); if (n > 0) XingyueBot.LOGGER.info("Cleaned {} orphaned images", n); } catch (Exception ignored) {}
                        // 等 1 小时避免本次窗口重复执行
                        try { Thread.sleep(3_600_000); } catch (InterruptedException ex) { Thread.currentThread().interrupt(); break; }
                    }
                }
            }, "blog-image-cleaner");
            cleaner.setDaemon(true);
            cleaner.start();
        } catch (Exception e) {
            XingyueBot.LOGGER.error("Failed to load blog data", e);
            // 如果完全没数据，为 admin 创建示例
            if (posts.isEmpty()) {
                createSampleData("admin");
            }
        }
    }

    /** 扫描 xingyueblog/ 下所有子目录，加载每个用户的 posts.json */
    private static void loadAllUsersPosts() {
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(BLOG_DIR, path -> Files.isDirectory(path))) {
            for (Path dir : stream) {
                String username = dir.getFileName().toString();
                // 跳过 images 和系统目录
                if (username.equals("images") || username.startsWith(".")) continue;
                Path postsFile = dir.resolve("posts.json");
                if (Files.exists(postsFile)) {
                    loadUserPosts(username, postsFile);
                }
            }
        } catch (IOException e) {
            XingyueBot.LOGGER.error("Failed to scan blog user dirs", e);
        }
    }

    private static void loadUserPosts(String username, Path postsFile) {
        try {
            String json = Files.readString(postsFile);
            JsonObject root = JsonParser.parseString(json).getAsJsonObject();
            int seq = root.has("seq") ? root.get("seq").getAsInt() : 0;
            // 更新全局 seq
            if (seq >= idSeq.get()) idSeq.set(seq + 1);

            if (root.has("posts")) {
                JsonArray arr = root.getAsJsonArray("posts");
                List<Integer> ids = new ArrayList<>();
                for (int i = 0; i < arr.size(); i++) {
                    JsonObject obj = arr.get(i).getAsJsonObject();
                    BlogPost p = new BlogPost();
                    p.id = obj.get("id").getAsInt();
                    p.title = obj.get("title").getAsString();
                    p.content = obj.get("content").getAsString();
                    p.summary = obj.has("summary") ? obj.get("summary").getAsString() : "";
                    p.thumbnail = obj.has("thumbnail") ? obj.get("thumbnail").getAsString() : "";
                    p.author = obj.has("author") ? obj.get("author").getAsString() : username;
                    p.category = obj.has("category") ? obj.get("category").getAsString() : "";
                    p.tags = new ArrayList<>();
                    if (obj.has("tags")) {
                        JsonArray ta = obj.getAsJsonArray("tags");
                        for (int j = 0; j < ta.size(); j++) p.tags.add(ta.get(j).getAsString());
                    }
                    p.createdAt = obj.get("createdAt").getAsString();
                    p.updatedAt = obj.has("updatedAt") ? obj.get("updatedAt").getAsString() : p.createdAt;
                    p.likes = obj.has("likes") ? obj.get("likes").getAsInt() : 0;
                    p.views = obj.has("views") ? obj.get("views").getAsInt() : 0;
                    p.likedBy = new HashSet<>();
                    if (obj.has("likedBy")) {
                        JsonArray la = obj.getAsJsonArray("likedBy");
                        for (int j = 0; j < la.size(); j++) p.likedBy.add(la.get(j).getAsString());
                        // 兼容旧数据：仅当 likedBy 记录更多时才覆盖 likes，避免历史计数被清零
                        p.likes = Math.max(p.likes, p.likedBy.size());
                    }
                    posts.put(p.id, p);
                    postOwners.put(p.id, username);
                    ids.add(p.id);
                }
                // 从文章 author 字段获取真实用户名（目录名可能经过安全过滤）
                String actualUser = username;
                if (!ids.isEmpty()) {
                    BlogPost firstPost = posts.get(ids.get(0));
                    if (firstPost != null && firstPost.author != null && !firstPost.author.isEmpty()) {
                        actualUser = firstPost.author;
                    }
                }
                // 用真实用户名存储，并修正 postOwners 中的 key
                for (int id : ids) {
                    postOwners.put(id, actualUser);
                }
                userPosts.put(actualUser, ids);
                XingyueBot.LOGGER.info("Loaded {} posts for '{}' (dir={})", ids.size(), actualUser, username);
            }
        } catch (Exception e) {
            XingyueBot.LOGGER.error("Failed to load posts for user '{}'", username, e);
        }
    }

    /** 保存某个用户的所有文章到其文件夹 */
    public static synchronized void saveUserPosts(String username) {
        try {
            Path dir = getUserDir(username);
            Files.createDirectories(dir);
            List<Integer> ids = userPosts.getOrDefault(username, new ArrayList<>());

            JsonObject root = new JsonObject();
            root.addProperty("seq", idSeq.get());
            JsonArray arr = new JsonArray();
            // 按 ID 倒序排列
            List<BlogPost> sorted = ids.stream()
                .map(posts::get)
                .filter(Objects::nonNull)
                .sorted((a, b) -> Integer.compare(b.id, a.id))
                .collect(Collectors.toList());

            for (BlogPost p : sorted) {
                JsonObject obj = new JsonObject();
                obj.addProperty("id", p.id);
                obj.addProperty("title", p.title);
                obj.addProperty("content", p.content);
                obj.addProperty("summary", p.summary);
                obj.addProperty("thumbnail", p.thumbnail != null ? p.thumbnail : "");
                obj.addProperty("author", p.author);
                obj.addProperty("category", p.category);
                JsonArray ta = new JsonArray();
                if (p.tags != null) for (String t : p.tags) ta.add(t);
                obj.add("tags", ta);
                obj.addProperty("createdAt", p.createdAt);
                obj.addProperty("updatedAt", p.updatedAt);
                obj.addProperty("likes", p.likes != 0 ? p.likes : (p.likedBy != null ? p.likedBy.size() : 0));
                obj.addProperty("views", p.views);
                if (p.likedBy != null && !p.likedBy.isEmpty()) {
                    JsonArray la = new JsonArray();
                    for (String u : p.likedBy) la.add(u);
                    obj.add("likedBy", la);
                }
                arr.add(obj);
            }
            root.add("posts", arr);
            Files.writeString(getUserPostsFile(username), GSON.toJson(root));
        } catch (IOException e) {
            XingyueBot.LOGGER.error("Failed to save posts for user '{}'", username, e);
        }
    }

    private static void loadComments() {
        if (!Files.exists(COMMENTS_FILE)) return;
        try {
            String json = Files.readString(COMMENTS_FILE);
            JsonObject root = JsonParser.parseString(json).getAsJsonObject();
            if (root.has("seq")) commentIdSeq.set(root.get("seq").getAsInt());
            if (root.has("comments")) {
                JsonArray arr = root.getAsJsonArray("comments");
                for (int i = 0; i < arr.size(); i++) {
                    JsonObject obj = arr.get(i).getAsJsonObject();
                    BlogComment c = new BlogComment();
                    c.id = obj.get("id").getAsInt();
                    c.postId = obj.get("postId").getAsInt();
                    c.parentId = obj.has("parentId") ? obj.get("parentId").getAsInt() : 0;
                    c.author = obj.get("author").getAsString();
                    c.content = obj.get("content").getAsString();
                    c.createdAt = obj.get("createdAt").getAsString();
                    c.likes = obj.has("likes") ? obj.get("likes").getAsInt() : 0;
                    c.likedBy = new HashSet<>();
                    if (obj.has("likedBy")) {
                        JsonArray la = obj.getAsJsonArray("likedBy");
                        for (int j = 0; j < la.size(); j++) c.likedBy.add(la.get(j).getAsString());
                        c.likes = c.likedBy.size();
                    }
                    comments.add(c);
                }
            }
        } catch (Exception e) {
            XingyueBot.LOGGER.error("Failed to load comments", e);
        }
    }

    public static synchronized void saveComments() {
        try {
            Files.createDirectories(BLOG_DIR);
            JsonObject root = new JsonObject();
            root.addProperty("seq", commentIdSeq.get());
            JsonArray arr = new JsonArray();
            for (BlogComment c : comments) {
                JsonObject obj = new JsonObject();
                obj.addProperty("id", c.id);
                obj.addProperty("postId", c.postId);
                if (c.parentId > 0) obj.addProperty("parentId", c.parentId);
                obj.addProperty("author", c.author);
                obj.addProperty("content", c.content);
                obj.addProperty("createdAt", c.createdAt);
                obj.addProperty("likes", c.likes != 0 ? c.likes : (c.likedBy != null ? c.likedBy.size() : 0));
                if (c.likedBy != null && !c.likedBy.isEmpty()) {
                    JsonArray la = new JsonArray();
                    for (String u : c.likedBy) la.add(u);
                    obj.add("likedBy", la);
                }
                arr.add(obj);
            }
            root.add("comments", arr);
            Files.writeString(COMMENTS_FILE, GSON.toJson(root));
        } catch (IOException e) {
            XingyueBot.LOGGER.error("Failed to save comments", e);
        }
    }

    private static void createSampleData(String username) {
        String now = LocalDateTime.now().format(DTF);
        BlogPost p1 = addPost(new BlogPost(idSeq.getAndIncrement(),
            "欢迎来到服务器博客",
            "<h2>欢迎来到星玥未眠服务器博客！</h2><p>这里是我们服务器的官方博客...</p>",
            "这里是星玥未眠服务器的官方博客，发布最新公告和更新信息。",
            username, "公告", Arrays.asList("公告", "欢迎"), now, now), username);
        BlogPost p2 = addPost(new BlogPost(idSeq.getAndIncrement(),
            "服务器规则 V1.0",
            "<h2>服务器规则</h2><p>为了维护良好的游戏环境...</p>",
            "服务器玩家守则，请所有玩家仔细阅读并遵守。",
            username, "公告", Arrays.asList("公告", "规则"), now, now), username);
        XingyueBot.LOGGER.info("Created sample blog data for user '{}'", username);
    }

    // ==================== 通知持久化 ====================

    private static void loadNotifications() {
        if (!Files.exists(NOTIFICATIONS_FILE)) return;
        try {
            String json = Files.readString(NOTIFICATIONS_FILE);
            JsonObject root = JsonParser.parseString(json).getAsJsonObject();
            if (root.has("seq")) notifIdSeq.set(root.get("seq").getAsInt());
            if (root.has("notifications")) {
                JsonArray arr = root.getAsJsonArray("notifications");
                for (int i = 0; i < arr.size(); i++) {
                    JsonObject obj = arr.get(i).getAsJsonObject();
                    Notification n = new Notification();
                    n.id = obj.get("id").getAsInt();
                    n.type = obj.get("type").getAsString();
                    n.postId = obj.get("postId").getAsInt();
                    n.commentId = obj.has("commentId") ? obj.get("commentId").getAsInt() : 0;
                    n.fromUser = obj.has("fromUser") ? obj.get("fromUser").getAsString() : "";
                    n.content = obj.has("content") ? obj.get("content").getAsString() : "";
                    n.createdAt = obj.get("createdAt").getAsString();
                    n.unread = !obj.has("unread") || obj.get("unread").getAsBoolean();
                    n.targetUser = obj.has("targetUser") ? obj.get("targetUser").getAsString() : "";
                    notifications.add(n);
                }
            }
        } catch (Exception e) {
            XingyueBot.LOGGER.error("Failed to load notifications", e);
        }
    }

    public static synchronized void saveNotifications() {
        try {
            Files.createDirectories(BLOG_DIR);
            JsonObject root = new JsonObject();
            root.addProperty("seq", notifIdSeq.get());
            JsonArray arr = new JsonArray();
            for (Notification n : notifications) {
                JsonObject obj = new JsonObject();
                obj.addProperty("id", n.id);
                obj.addProperty("type", n.type);
                obj.addProperty("postId", n.postId);
                if (n.commentId > 0) obj.addProperty("commentId", n.commentId);
                if (n.fromUser != null && !n.fromUser.isEmpty()) obj.addProperty("fromUser", n.fromUser);
                if (n.content != null && !n.content.isEmpty()) obj.addProperty("content", n.content);
                obj.addProperty("createdAt", n.createdAt);
                obj.addProperty("unread", n.unread);
                obj.addProperty("targetUser", n.targetUser);
                arr.add(obj);
            }
            root.add("notifications", arr);
            Files.writeString(NOTIFICATIONS_FILE, GSON.toJson(root));
        } catch (IOException e) {
            XingyueBot.LOGGER.error("Failed to save notifications", e);
        }
    }

    /** 获取某个用户的所有通知，按时间倒序 */
    public static List<Notification> getNotificationsForUser(String username) {
        List<Notification> result = new ArrayList<>();
        for (Notification n : notifications) {
            if (n.targetUser != null && n.targetUser.equals(username)) {
                result.add(n);
            }
        }
        result.sort((a, b) -> Integer.compare(b.id, a.id));
        return result;
    }

    /** 获取某个用户的未读通知数 */
    public static int getUnreadNotificationCount(String username) {
        int count = 0;
        for (Notification n : notifications) {
            if (n.targetUser != null && n.targetUser.equals(username) && n.unread) count++;
        }
        return count;
    }

    /** 添加通知 */
    public static synchronized Notification addNotification(String type, int postId, int commentId, String fromUser, String content, String targetUser) {
        if (targetUser == null || targetUser.isEmpty() || targetUser.equals(fromUser)) return null; // 不给自己的操作发通知
        Notification n = new Notification(notifIdSeq.getAndIncrement(), type, postId, commentId, fromUser, content, LocalDateTime.now().format(DTF), targetUser);
        notifications.add(n);
        saveNotifications();
        return n;
    }

    /** 将某个用户的所有通知标为已读 */
    public static synchronized int markNotificationsRead(String username) {
        int count = 0;
        for (Notification n : notifications) {
            if (n.targetUser != null && n.targetUser.equals(username) && n.unread) {
                n.unread = false;
                count++;
            }
        }
        if (count > 0) saveNotifications();
        return count;
    }

    /** 将来自某个用户的私信类通知标为已读（打开与该用户的会话时调用） */
    public static synchronized int markMessageNotificationsRead(String username, String fromUser) {
        if (username == null || fromUser == null) return 0;
        int count = 0;
        for (Notification n : notifications) {
            if ("message".equals(n.type) && n.unread
                    && username.equals(n.targetUser) && fromUser.equals(n.fromUser)) {
                n.unread = false;
                count++;
            }
        }
        if (count > 0) saveNotifications();
        return count;
    }

    // ==================== 分类与标签管理 ====================

    /** 加载预定义分类 */
    private static void loadCategories() {
        if (!Files.exists(CATEGORIES_FILE)) {
            // 默认分类
            managedCategories.addAll(Arrays.asList("公告", "更新", "活动", "教程", "其他"));
            saveCategories();
            return;
        }
        try {
            String json = Files.readString(CATEGORIES_FILE);
            JsonArray arr = JsonParser.parseString(json).getAsJsonArray();
            managedCategories.clear();
            for (int i = 0; i < arr.size(); i++) {
                managedCategories.add(arr.get(i).getAsString());
            }
        } catch (Exception e) {
            XingyueBot.LOGGER.error("Failed to load blog categories", e);
        }
    }

    /** 保存预定义分类 */
    public static synchronized void saveCategories() {
        try {
            Files.createDirectories(BLOG_DIR);
            JsonArray arr = new JsonArray();
            for (String c : managedCategories) arr.add(c);
            Files.writeString(CATEGORIES_FILE, GSON.toJson(arr));
        } catch (IOException e) {
            XingyueBot.LOGGER.error("Failed to save blog categories", e);
        }
    }

    /** 加载预定义标签 */
    private static void loadTags() {
        if (!Files.exists(TAGS_FILE)) {
            // 默认标签
            managedTags.addAll(Arrays.asList("公告", "教程", "更新", "活动", "心得", "技巧", "其他"));
            saveTags();
            return;
        }
        try {
            String json = Files.readString(TAGS_FILE);
            JsonArray arr = JsonParser.parseString(json).getAsJsonArray();
            managedTags.clear();
            for (int i = 0; i < arr.size(); i++) {
                managedTags.add(arr.get(i).getAsString());
            }
        } catch (Exception e) {
            XingyueBot.LOGGER.error("Failed to load blog tags", e);
        }
    }

    /** 保存预定义标签 */
    public static synchronized void saveTags() {
        try {
            Files.createDirectories(BLOG_DIR);
            JsonArray arr = new JsonArray();
            for (String t : managedTags) arr.add(t);
            Files.writeString(TAGS_FILE, GSON.toJson(arr));
        } catch (IOException e) {
            XingyueBot.LOGGER.error("Failed to save blog tags", e);
        }
    }

    /** 获取预定义分类列表（不可修改） */
    public static List<String> getManagedCategories() {
        return Collections.unmodifiableList(managedCategories);
    }

    /** 获取预定义标签列表（不可修改） */
    public static List<String> getManagedTags() {
        return Collections.unmodifiableList(managedTags);
    }

    /** 设置预定义分类列表（管理员操作） */
    public static synchronized void setManagedCategories(List<String> categories) {
        managedCategories.clear();
        managedCategories.addAll(categories);
        saveCategories();
    }

    /** 设置预定义标签列表（管理员操作） */
    public static synchronized void setManagedTags(List<String> tags) {
        managedTags.clear();
        managedTags.addAll(tags);
        saveTags();
    }

    // ==================== 文章 CRUD ====================

    public static List<BlogPost> getAllPosts() {
        return posts.values().stream()
            .sorted((a, b) -> Integer.compare(b.id, a.id))
            .collect(Collectors.toList());
    }

    /**
     * 按时间倒序排序（新的在前）。
     * @param byEdited true=编辑时间(updatedAt)，false=发布时间(createdAt)
     * 时间缺失时互相回退；时间相同按 id 倒序，保证分页结果稳定。
     */
    public static List<BlogPost> sortPostsByTime(List<BlogPost> source, boolean byEdited) {
        List<BlogPost> out = new ArrayList<>(source);
        out.sort((a, b) -> {
            String da = byEdited ? pickUpdated(a) : pickCreated(a);
            String db = byEdited ? pickUpdated(b) : pickCreated(b);
            int c = db.compareTo(da);
            return c != 0 ? c : Integer.compare(b.id, a.id);
        });
        return out;
    }

    private static String pickCreated(BlogPost p) {
        if (p.createdAt != null && !p.createdAt.isEmpty()) return p.createdAt;
        return p.updatedAt != null ? p.updatedAt : "";
    }

    private static String pickUpdated(BlogPost p) {
        if (p.updatedAt != null && !p.updatedAt.isEmpty()) return p.updatedAt;
        return p.createdAt != null ? p.createdAt : "";
    }

    public static BlogPost getPost(int id) {
        return posts.get(id);
    }

    public static String getPostTitle(int id) {
        BlogPost p = posts.get(id);
        return p != null ? p.title : "";
    }

    /** 获取某个用户的所有文章 */
    public static List<BlogPost> getUserPosts(String username) {
        List<Integer> ids = userPosts.getOrDefault(username, new ArrayList<>());
        // 去重
        List<Integer> deduped = ids.stream().distinct().collect(Collectors.toList());
        return deduped.stream()
            .map(posts::get)
            .filter(Objects::nonNull)
            .sorted((a, b) -> Integer.compare(b.id, a.id))
            .collect(Collectors.toList());
    }

    /** 获取某篇文章的作者 */
    public static String getPostOwner(int postId) {
        return postOwners.get(postId);
    }

    /** 汇总某用户名下所有文章 ID（兼容旧数据中 author/映射缺失的情况） */
    private static Set<Integer> ownedPostIds(String username) {
        Set<Integer> ids = new HashSet<>();
        if (username == null) return ids;
        List<Integer> list = userPosts.get(username);
        if (list != null) ids.addAll(list);
        for (Map.Entry<Integer, String> e : postOwners.entrySet()) {
            if (username.equals(e.getValue())) ids.add(e.getKey());
        }
        for (BlogPost post : posts.values()) {
            if (post != null && username.equals(post.author)) ids.add(post.id);
        }
        ids.removeIf(id -> !posts.containsKey(id));
        return ids;
    }

    /** 获取某个用户的发帖总数 */
    public static int getUserPostCount(String username) {
        return ownedPostIds(username).size();
    }

    /** 获取某个用户的所有帖子总点赞数（兼容旧数据：likes 与 likedBy 取较大值） */
    public static int getUserTotalLikes(String username) {
        int total = 0;
        for (int id : ownedPostIds(username)) {
            BlogPost p = posts.get(id);
            if (p == null) continue;
            int byLiked = (p.likedBy != null) ? p.likedBy.size() : 0;
            total += Math.max(p.likes, byLiked);
        }
        return total;
    }

    /** 获取某个用户的所有帖子总浏览量 */
    public static int getUserTotalViews(String username) {
        int total = 0;
        for (int id : ownedPostIds(username)) {
            BlogPost p = posts.get(id);
            if (p != null) total += p.views;
        }
        return total;
    }

    /** 获取某个用户文章下的总评论数（含回复；与文章页面 commentCount 口径一致） */
    public static int getUserTotalComments(String username) {
        Set<Integer> ids = ownedPostIds(username);
        if (ids.isEmpty()) return 0;
        int total = 0;
        for (BlogComment c : comments) {
            if (ids.contains(c.postId)) total++;
        }
        return total;
    }

    public static synchronized BlogPost addPost(BlogPost post, String username) {
        // 优先从回收池取 ID
        if (!freeIds.isEmpty()) {
            post.id = freeIds.poll();
        } else {
            post.id = idSeq.getAndIncrement();
        }
        String now = LocalDateTime.now().format(DTF);
        post.createdAt = now;
        post.updatedAt = now;
        post.likes = 0;
        post.views = 0;
        post.author = username;
        posts.put(post.id, post);
        postOwners.put(post.id, username);
        userPosts.computeIfAbsent(username, k -> new ArrayList<>()).add(post.id);
        saveUserPosts(username);
        return post;
    }

    public static synchronized BlogPost updatePost(int id, BlogPost post, String username, boolean isAdmin) {
        BlogPost existing = posts.get(id);
        if (existing == null) return null;
        // 校验所有权：管理员可以跳过
        String owner = postOwners.get(id);
        if (owner != null && !owner.equals(username) && !isAdmin) return null;
        post.id = id;
        post.createdAt = existing.createdAt;
        post.updatedAt = LocalDateTime.now().format(DTF);
        post.likes = existing.likes;
        post.views = existing.views;
        post.author = existing.author; // 保留原作者
        posts.put(id, post);
        // 如果作者变了，需要更新 userPosts 映射
        if (owner != null && !owner.equals(post.author)) {
            List<Integer> oldList = userPosts.get(owner);
            if (oldList != null) oldList.remove(Integer.valueOf(id));
            userPosts.computeIfAbsent(post.author, k -> new ArrayList<>()).add(id);
            postOwners.put(id, post.author);
            saveUserPosts(owner);
            saveUserPosts(post.author);
        } else {
            saveUserPosts(owner != null ? owner : username);
        }
        return post;
    }

    /** 后向兼容：非管理员调用 */
    public static synchronized BlogPost updatePost(int id, BlogPost post, String username) {
        return updatePost(id, post, username, false);
    }

    public static synchronized boolean deletePost(int id, String username) {
        String owner = postOwners.get(id);
        if (owner == null) return false;
        // 只有作者或管理员可以删除（管理员检查由调用方处理）
        if (!owner.equals(username)) return false;
        deletePostImages(id);
        posts.remove(id);
        postOwners.remove(id);
        freeIds.offer(id);
        List<Integer> ids = userPosts.get(owner);
        if (ids != null) ids.remove(Integer.valueOf(id));
        // 同时删除该文章的所有评论
        comments.removeIf(c -> c.postId == id);
        saveUserPosts(owner);
        saveComments();
        return true;
    }

    /**
     * 把 /blog-image/ 之后的相对路径限制在 BLOG_DIR 内部。
     * 绝对路径（盘符/前导斜杠）、反斜杠、".." 越界一律返回 null。
     */
    private static Path safeBlogImagePath(String relativePath) {
        if (relativePath == null) return null;
        String name = relativePath.trim();
        if (name.isEmpty()) return null;
        if (name.indexOf(':') >= 0 || name.indexOf('\\') >= 0 || name.indexOf('\0') >= 0) return null;
        if (name.startsWith("/") || name.startsWith("~")) return null;
        Path base = BLOG_DIR.toAbsolutePath().normalize();
        Path target;
        try { target = base.resolve(name).normalize(); } catch (Exception e) { return null; }
        if (!target.startsWith(base) || target.equals(base)) return null;
        return target;
    }

    /** 删除某篇文章内容中引用的所有图片 */
    public static synchronized void deletePostImages(int postId) {
        BlogPost p = posts.get(postId);
        if (p == null) p = getPost(postId);
        if (p == null || p.content == null) return;
        // 从文章内容中提取所有 /blog-image/ 的图片 URL
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("/blog-image/[^\"'\\s]+").matcher(p.content);
        while (m.find()) {
            String url = m.group();
            // 去掉开头的 /blog-image/
            String relativePath = url.startsWith("/blog-image/") ? url.substring("/blog-image/".length()) : url;
            if (relativePath.contains("..")) continue;
            Path imgFile = safeBlogImagePath(relativePath);
            if (imgFile == null) continue;
            try { Files.deleteIfExists(imgFile); } catch (IOException ignored) {}
            // 从图片索引中移除
            uploadedImages.remove(url);
        }
        saveImageIndex();
    }

    /** 管理员强制删除任何文章（不检查所有权） */
    public static synchronized boolean adminDeletePost(int id) {
        String owner = postOwners.get(id);
        if (owner == null) return false;
        deletePostImages(id);
        posts.remove(id);
        postOwners.remove(id);
        freeIds.offer(id);
        List<Integer> ids = userPosts.get(owner);
        if (ids != null) ids.remove(Integer.valueOf(id));
        comments.removeIf(c -> c.postId == id);
        saveUserPosts(owner);
        saveComments();
        return true;
    }

    public static synchronized void incrementView(int id) {
        BlogPost p = posts.get(id);
        if (p != null) { p.views++;
            String owner = postOwners.get(id);
            if (owner != null) saveUserPosts(owner);
        }
    }

    /** 浏览量去重：同一访客在窗口期内重复打开同一篇文章只计一次 */
    private static final ConcurrentHashMap<String, Long> VIEW_SEEN = new ConcurrentHashMap<>();
    private static final long VIEW_WINDOW_MS = 30L * 60 * 1000;

    public static void incrementViewOnce(int id, String viewerKey) {
        String key = id + "|" + (viewerKey == null || viewerKey.isEmpty() ? "anon" : viewerKey);
        long now = System.currentTimeMillis();
        Long prev = VIEW_SEEN.get(key);
        if (prev != null && now - prev < VIEW_WINDOW_MS) return;
        VIEW_SEEN.put(key, now);
        if (VIEW_SEEN.size() > 20000) {
            VIEW_SEEN.entrySet().removeIf(e -> now - e.getValue() > VIEW_WINDOW_MS);
        }
        incrementView(id);
    }

    /** 按发布时间排序的相邻文章：[0]=上一篇(更旧)，[1]=下一篇(更新) */
    public static BlogPost[] getAdjacent(int id) {
        List<BlogPost> all = sortPostsByTime(getAllPosts(), false);
        int idx = -1;
        for (int i = 0; i < all.size(); i++) {
            if (all.get(i).id == id) { idx = i; break; }
        }
        if (idx < 0) return new BlogPost[]{null, null};
        BlogPost newer = idx > 0 ? all.get(idx - 1) : null;
        BlogPost older = idx + 1 < all.size() ? all.get(idx + 1) : null;
        return new BlogPost[]{older, newer};
    }

    public static synchronized boolean toggleLike(int id, String username) {
        BlogPost p = posts.get(id);
        if (p == null) return false;
        if (p.likedBy == null) p.likedBy = new HashSet<>();
        if (p.likedBy.contains(username)) {
            // 取消点赞
            p.likedBy.remove(username);
            p.likes = p.likedBy.size();
        } else {
            // 点赞
            p.likedBy.add(username);
            p.likes = p.likedBy.size();
        }
        String owner = postOwners.get(id);
        if (owner != null) saveUserPosts(owner);
        return true;
    }

    // 后向兼容
    public static synchronized boolean toggleLike(int id) {
        return toggleLike(id, "anonymous");
    }

    /** 删除某个用户的所有博客数据（注销账号时使用） */
    public static synchronized void deleteUserData(String username) {
        List<Integer> ids = userPosts.getOrDefault(username, new ArrayList<>());
        for (int id : ids) {
            posts.remove(id);
            postOwners.remove(id);
        }
        userPosts.remove(username);
        // 删除用户目录
        Path userDir = getUserDir(username);
        try {
            if (Files.exists(userDir)) {
                try (var stream = Files.walk(userDir)) {
                    stream.sorted(java.util.Comparator.reverseOrder())
                        .forEach(p -> { try { Files.deleteIfExists(p); } catch (IOException ignored) {} });
                }
            }
        } catch (IOException e) {
            XingyueBot.LOGGER.error("Failed to delete blog data for user '{}'", username, e);
        }
        // 清理该用户的评论
        comments.removeIf(c -> {
            try { return c.author.equals(username); } catch (Exception ex) { return false; }
        });
        saveComments();
    }

    // ==================== 搜索 ====================

    public static List<BlogPost> searchPosts(String keyword) {
        if (keyword == null || keyword.trim().isEmpty()) return getAllPosts();
        String kw = keyword.trim().toLowerCase();
        return posts.values().stream()
            .filter(p -> (p.title != null && p.title.toLowerCase().contains(kw))
                      || (p.summary != null && p.summary.toLowerCase().contains(kw))
                      || (p.content != null && p.content.toLowerCase().contains(kw))
                      || (p.category != null && p.category.toLowerCase().contains(kw))
                      || (p.tags != null && p.tags.stream().anyMatch(t -> t != null && t.toLowerCase().contains(kw))))
            .sorted((a, b) -> Integer.compare(b.id, a.id))
            .collect(Collectors.toList());
    }

    // ==================== 分类与标签统计 ====================

    public static Map<String, Integer> getCategoryCounts() {
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (BlogPost p : posts.values()) {
            String cat = (p.category == null || p.category.isEmpty()) ? "默认" : p.category;
            counts.merge(cat, 1, Integer::sum);
        }
        return counts;
    }

    public static Map<String, Integer> getTagCounts() {
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (BlogPost p : posts.values()) {
            if (p.tags != null) {
                for (String tag : p.tags) if (tag != null) counts.merge(tag, 1, Integer::sum);
            }
        }
        return counts;
    }

    public static List<BlogPost> getPostsByCategory(String category) {
        return posts.values().stream()
            .filter(p -> (p.category != null && p.category.equals(category))
                      || (category != null && category.equals("默认") && (p.category == null || p.category.isEmpty())))
            .sorted((a, b) -> Integer.compare(b.id, a.id))
            .collect(Collectors.toList());
    }

    public static List<BlogPost> getPostsByTag(String tag) {
        return posts.values().stream()
            .filter(p -> p.tags != null && p.tags.contains(tag))
            .sorted((a, b) -> Integer.compare(b.id, a.id))
            .collect(Collectors.toList());
    }

    /** 所有"有任一分类"（category 非空，且非"默认"占位）的文章。 */
    public static List<BlogPost> getPostsWithAnyCategory() {
        return posts.values().stream()
            .filter(p -> p.category != null && !p.category.isEmpty() && !"默认".equals(p.category))
            .sorted((a, b) -> Integer.compare(b.id, a.id))
            .collect(Collectors.toList());
    }

    /** 所有"有任一标签"的文章。 */
    public static List<BlogPost> getPostsWithAnyTags() {
        return posts.values().stream()
            .filter(p -> p.tags != null && !p.tags.isEmpty())
            .sorted((a, b) -> Integer.compare(b.id, a.id))
            .collect(Collectors.toList());
    }

    // ==================== 归档 ====================

    public static Map<String, Integer> getArchiveMonths() {
        return getArchiveMonths(false);
    }

    /**
     * 归档月份统计。
     * @param byEdited false=按发布时间(createdAt)归档，true=按编辑时间(updatedAt)归档
     */
    public static Map<String, Integer> getArchiveMonths(boolean byEdited) {
        Map<String, Integer> months = new LinkedHashMap<>();
        for (BlogPost p : posts.values()) {
            String date = byEdited ? p.updatedAt : p.createdAt;
            if (date == null || date.length() < 7) date = p.createdAt;
            if (date == null || date.length() < 7) continue;
            months.merge(date.substring(0, 7), 1, Integer::sum);
        }
        Map<String, Integer> sorted = new LinkedHashMap<>();
        months.entrySet().stream()
            .sorted((a, b) -> b.getKey().compareTo(a.getKey()))
            .forEach(e -> sorted.put(e.getKey(), e.getValue()));
        return sorted;
    }

    public static List<BlogPost> getPostsByMonth(String yearMonth) {
        return getPostsByMonth(yearMonth, false);
    }

    /**
     * @param byEdited false=按发布时间匹配，true=按编辑时间匹配（编辑过的文章会移动到编辑月份）
     */
    public static List<BlogPost> getPostsByMonth(String yearMonth, boolean byEdited) {
        return posts.values().stream()
            .filter(p -> {
                String date = byEdited ? p.updatedAt : p.createdAt;
                if (date == null || date.length() < 7) date = p.createdAt;
                return date != null && date.startsWith(yearMonth);
            })
            .sorted((a, b) -> Integer.compare(b.id, a.id))
            .collect(Collectors.toList());
    }

    // ==================== 分页 ====================

    public static class PageResult {
        public List<BlogPost> posts;
        public int total;
        public int page;
        public int pageSize;
        public int totalPages;

        public PageResult(List<BlogPost> posts, int total, int page, int pageSize) {
            this.posts = posts;
            this.total = total;
            this.page = page;
            this.pageSize = pageSize;
            this.totalPages = (int) Math.ceil((double) total / pageSize);
        }
    }

    public static PageResult getPostsPage(List<BlogPost> source, int page, int pageSize) {
        if (page < 1) page = 1;
        if (pageSize < 1) pageSize = 10;
        int total = source.size();
        int from = (page - 1) * pageSize;
        int to = Math.min(from + pageSize, total);
        List<BlogPost> list = (from >= total) ? new ArrayList<>() : source.subList(from, to);
        return new PageResult(list, total, page, pageSize);
    }

    // ==================== 评论 CRUD ====================

    public static List<BlogComment> getComments(int postId) {
        return comments.stream()
            .filter(c -> c.postId == postId)
            .sorted((a, b) -> Integer.compare(b.id, a.id))
            .collect(Collectors.toList());
    }

    public static int getCommentCount(int postId) {
        int n = 0;
        for (BlogComment c : comments) if (c.postId == postId) n++;
        return n;
    }

    /** 评论分页结果：只对顶层评论分页，回复随顶层评论一起返回 */
    public static class CommentPage {
        public List<BlogComment> comments = new ArrayList<>();
        public int total;      // 顶层评论总数
        public int totalAll;   // 全部评论数（含回复）
        public int page;
        public int pageSize;
        public boolean hasMore;
    }

    public static CommentPage getCommentsPage(int postId, int page, int pageSize) {
        if (page < 1) page = 1;
        if (pageSize < 1) pageSize = 20;
        List<BlogComment> tops = comments.stream()
            .filter(c -> c.postId == postId && c.parentId == 0)
            .sorted((a, b) -> Integer.compare(b.id, a.id))
            .collect(Collectors.toList());
        int total = tops.size();
        int from = Math.min((page - 1) * pageSize, total);
        int to = Math.min(from + pageSize, total);
        CommentPage cp = new CommentPage();
        cp.comments.addAll(tops.subList(from, to));
        cp.total = total;
        cp.totalAll = getCommentCount(postId);
        cp.page = page;
        cp.pageSize = pageSize;
        cp.hasMore = to < total;
        // 收集这些顶层评论的全部后代回复（包括楼中楼）
        Map<Integer, List<BlogComment>> children = new HashMap<>();
        for (BlogComment c : comments) {
            if (c.postId == postId && c.parentId > 0) {
                children.computeIfAbsent(c.parentId, k -> new ArrayList<>()).add(c);
            }
        }
        Set<Integer> seen = new HashSet<>();
        java.util.ArrayDeque<Integer> queue = new java.util.ArrayDeque<>();
        for (BlogComment c : cp.comments) { seen.add(c.id); queue.add(c.id); }
        List<BlogComment> replies = new ArrayList<>();
        while (!queue.isEmpty()) {
            int pid = queue.poll();
            for (BlogComment child : children.getOrDefault(pid, java.util.Collections.emptyList())) {
                if (seen.add(child.id)) {
                    replies.add(child);
                    queue.add(child.id);
                }
            }
        }
        replies.sort((a, b) -> Integer.compare(a.id, b.id));
        cp.comments.addAll(replies);
        return cp;
    }

    public static synchronized BlogComment addComment(int postId, String author, String content) {
        return addComment(postId, author, content, 0);
    }

    public static synchronized BlogComment addComment(int postId, String author, String content, int parentId) {
        if (!posts.containsKey(postId)) return null;
        if (parentId > 0) {
            BlogComment parent = getCommentById(parentId);
            if (parent == null || parent.postId != postId) parentId = 0;
        }
        BlogComment c = new BlogComment(commentIdSeq.getAndIncrement(), postId, author, content, LocalDateTime.now().format(DTF));
        c.parentId = parentId;
        comments.add(c);
        saveComments();
        return c;
    }

    public static synchronized boolean deleteComment(int commentId) {
        if (getCommentById(commentId) == null) return false;
        Set<Integer> ids = new HashSet<>();
        ids.add(commentId);
        boolean added = true;
        while (added) {
            added = false;
            for (BlogComment c : comments) {
                if (c.parentId > 0 && ids.contains(c.parentId) && ids.add(c.id)) added = true;
            }
        }
        boolean removed = comments.removeIf(c -> ids.contains(c.id));
        if (removed) saveComments();
        return removed;
    }

    public static BlogComment getCommentById(int commentId) {
        for (BlogComment c : comments) {
            if (c.id == commentId) return c;
        }
        return null;
    }

    public static synchronized boolean likeComment(int commentId, String username) {
        for (BlogComment c : comments) {
            if (c.id == commentId) {
                if (c.likedBy == null) c.likedBy = new HashSet<>();
                if (c.likedBy.contains(username)) {
                    c.likedBy.remove(username);
                    c.likes = c.likedBy.size();
                } else {
                    c.likedBy.add(username);
                    c.likes = c.likedBy.size();
                }
                saveComments();
                return true;
            }
        }
        return false;
    }

    public static synchronized boolean likeComment(int commentId) {
        return likeComment(commentId, "anonymous");
    }

    // ==================== 图片 ====================

    /** 跟踪上传的图片: Map<图片路径, 上传时间戳> */
    private static final ConcurrentHashMap<String, Long> uploadedImages = new ConcurrentHashMap<>();
    /** 图片索引文件 */
    private static final Path IMAGE_INDEX_FILE = BLOG_DIR.resolve("image_index.json");

    /**
     * 保存上传的图片到对应用户的 images 目录
     * @param username 用户名
     * @param fileName 文件名
     * @param base64Data Base64 数据
     * @return 图片访问 URL
     */
    public static String saveImage(String username, String fileName, String base64Data) throws IOException {
        Path dir = getUserImagesDir(username);
        Files.createDirectories(dir);
        fileName = fileName.replaceAll("[^a-zA-Z0-9._-]", "_");
        if (fileName.isEmpty()) fileName = "image.png";
        String timestamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMddHHmmss"));
        String uniqueName = timestamp + "_" + fileName;
        Path targetFile = dir.resolve(uniqueName);
        String data = base64Data;
        if (data.contains(",")) data = data.substring(data.indexOf(",") + 1);
        byte[] imageBytes = Base64.getDecoder().decode(data);
        Files.write(targetFile, imageBytes);
        // 记录上传时间
        String safeUser = username.replaceAll("[^a-zA-Z0-9_\\u4e00-\\u9fa5]", "_");
        String imagePath = "/blog-image/" + safeUser + "/images/" + uniqueName;
        uploadedImages.put(imagePath, System.currentTimeMillis());
        saveImageIndex();
        XingyueBot.LOGGER.info("Blog image saved for '{}': {} ({} bytes)", username, targetFile, imageBytes.length);
        // 返回带用户标识的路径: /blog-image/{safeUser}/images/{filename}
        return imagePath;
    }

    /** 保存图片索引 */
    private static synchronized void saveImageIndex() {
        try {
            Files.createDirectories(BLOG_DIR);
            JsonObject root = new JsonObject();
            JsonArray arr = new JsonArray();
            for (var entry : uploadedImages.entrySet()) {
                JsonObject obj = new JsonObject();
                obj.addProperty("path", entry.getKey());
                obj.addProperty("time", entry.getValue());
                arr.add(obj);
            }
            root.add("images", arr);
            Files.writeString(IMAGE_INDEX_FILE, GSON.toJson(root));
        } catch (IOException e) {
            XingyueBot.LOGGER.warn("Failed to save image index: {}", e.getMessage());
        }
    }

    /** 加载图片索引 */
    private static synchronized void loadImageIndex() {
        if (!Files.exists(IMAGE_INDEX_FILE)) return;
        try {
            String json = Files.readString(IMAGE_INDEX_FILE);
            JsonObject root = JsonParser.parseString(json).getAsJsonObject();
            JsonArray arr = root.getAsJsonArray("images");
            if (arr != null) {
                for (int i = 0; i < arr.size(); i++) {
                    JsonObject obj = arr.get(i).getAsJsonObject();
                    String path = obj.get("path").getAsString();
                    long time = obj.get("time").getAsLong();
                    uploadedImages.put(path, time);
                }
            }
        } catch (Exception e) {
            XingyueBot.LOGGER.warn("Failed to load image index: {}", e.getMessage());
        }
    }

    /**
     * 清理过期图片（上传超过30分钟且未被任何文章引用）
     */
    public static synchronized int cleanOrphanedImages() {
        // 收集所有文章中引用的图片
        Set<String> usedImages = new HashSet<>();
        for (BlogPost p : posts.values()) {
            if (p.content != null) {
                java.util.regex.Matcher m = java.util.regex.Pattern.compile("/blog-image/[^\"'\\s]+").matcher(p.content);
                while (m.find()) usedImages.add(m.group());
            }
        }
        long deadline = System.currentTimeMillis() - 30 * 60 * 1000; // 30 分钟前
        int cleaned = 0;
        var it = uploadedImages.entrySet().iterator();
        while (it.hasNext()) {
            var entry = it.next();
            String imgPath = entry.getKey();
            long uploadTime = entry.getValue();
            // 超过 30 分钟且未被引用
            if (uploadTime < deadline && !usedImages.contains(imgPath)) {
                // 删除文件
                String relativePath = imgPath.startsWith("/blog-image/") ? imgPath.substring("/blog-image/".length()) : imgPath;
                if (!relativePath.contains("..")) {
                    Path imgFile = safeBlogImagePath(relativePath);
                    if (imgFile != null) {
                        try { Files.deleteIfExists(imgFile); } catch (IOException ignored) {}
                    }
                }
                it.remove();
                cleaned++;
            }
        }
        if (cleaned > 0) saveImageIndex();
        return cleaned;
    }

    /**
     * 获取所有用户的所有图片
     */
    public static List<String> getAllImages() throws IOException {
        List<String> list = new ArrayList<>();
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(BLOG_DIR, path -> Files.isDirectory(path))) {
            for (Path dir : stream) {
                String username = dir.getFileName().toString();
                if (username.equals("images") || username.startsWith(".")) continue;
                Path imgDir = dir.resolve("images");
                if (Files.isDirectory(imgDir)) {
                    try (DirectoryStream<Path> imgs = Files.newDirectoryStream(imgDir)) {
                        for (Path img : imgs) {
                            if (Files.isRegularFile(img)) {
                                list.add("/blog-image/" + username + "/images/" + img.getFileName().toString());
                            }
                        }
                    }
                }
            }
        }
        list.sort(Collections.reverseOrder());
        return list;
    }

    /** 获取某个用户的图片列表 */
    public static List<String> getUserImages(String username) throws IOException {
        Path imgDir = getUserImagesDir(username);
        if (!Files.isDirectory(imgDir)) return new ArrayList<>();
        List<String> list = new ArrayList<>();
        try (DirectoryStream<Path> imgs = Files.newDirectoryStream(imgDir)) {
            for (Path img : imgs) {
                if (Files.isRegularFile(img)) {
                    list.add("/blog-image/" + username + "/images/" + img.getFileName().toString());
                }
            }
        }
        list.sort(Collections.reverseOrder());
        return list;
    }

    // ==================== 关注系统 ====================
    private static final Path FOLLOW_FILE = BLOG_DIR.resolve("follows.json");
    /** 关注关系: Map<用户名, Set<被关注用户名>> */
    private static final ConcurrentHashMap<String, Set<String>> follows = new ConcurrentHashMap<>();

    private static void loadFollows() {
        try {
            if (Files.isRegularFile(FOLLOW_FILE)) {
                String content = Files.readString(FOLLOW_FILE);
                JsonObject root = JsonParser.parseString(content).getAsJsonObject();
                for (var entry : root.entrySet()) {
                    Set<String> set = ConcurrentHashMap.newKeySet();
                    for (var e : entry.getValue().getAsJsonArray()) set.add(e.getAsString());
                    follows.put(entry.getKey(), set);
                }
            }
        } catch (Exception e) { XingyueBot.LOGGER.error("Failed to load follows", e); }
    }

    private static void saveFollows() {
        try {
            JsonObject root = new JsonObject();
            for (var entry : follows.entrySet()) {
                JsonArray arr = new JsonArray();
                for (String f : entry.getValue()) arr.add(f);
                root.add(entry.getKey(), arr);
            }
            Files.writeString(FOLLOW_FILE, GSON.toJson(root));
        } catch (Exception e) { XingyueBot.LOGGER.error("Failed to save follows", e); }
    }

    public static boolean follow(String from, String to) {
        if (from.equals(to)) return false;
        follows.computeIfAbsent(from, k -> ConcurrentHashMap.newKeySet()).add(to);
        saveFollows();
        return true;
    }

    public static boolean unfollow(String from, String to) {
        Set<String> set = follows.get(from);
        if (set != null && set.remove(to)) {
            saveFollows();
            return true;
        }
        return false;
    }

    public static Set<String> getFollowing(String username) {
        return follows.getOrDefault(username, Collections.emptySet());
    }

    public static boolean isFollowing(String from, String to) {
        Set<String> set = follows.get(from);
        return set != null && set.contains(to);
    }

    /** 获取某人的粉丝 */
    public static Set<String> getFollowers(String username) {
        Set<String> result = ConcurrentHashMap.newKeySet();
        for (var entry : follows.entrySet()) {
            if (entry.getValue().contains(username)) result.add(entry.getKey());
        }
        return result;
    }

    // ==================== 私信系统 ====================
    private static final Path MESSAGES_FILE = BLOG_DIR.resolve("messages.json");
    /** 私信: Map<会话ID(两个用户排序), List<Message>> */
    private static final ConcurrentHashMap<String, List<Message>> conversations = new ConcurrentHashMap<>();

    public static class Message {
        public int id;
        public String fromUser;
        public String content;
        public String createdAt;
        public boolean read;
    }

    private static final AtomicInteger msgIdSeq = new AtomicInteger(1);

    private static String conversationKey(String user1, String user2) {
        return user1.compareTo(user2) < 0 ? user1 + ":" + user2 : user2 + ":" + user1;
    }

    private static void loadMessages() {
        try {
            if (Files.isRegularFile(MESSAGES_FILE)) {
                String content = Files.readString(MESSAGES_FILE);
                JsonObject root = JsonParser.parseString(content).getAsJsonObject();
                int maxId = 0;
                for (var entry : root.entrySet()) {
                    List<Message> list = new CopyOnWriteArrayList<>();
                    for (var e : entry.getValue().getAsJsonArray()) {
                        JsonObject obj = e.getAsJsonObject();
                        Message m = new Message();
                        m.id = obj.get("id").getAsInt();
                        if (m.id > maxId) maxId = m.id;
                        m.fromUser = obj.get("fromUser").getAsString();
                        m.content = obj.get("content").getAsString();
                        m.createdAt = obj.get("createdAt").getAsString();
                        m.read = obj.has("read") && obj.get("read").getAsBoolean();
                        list.add(m);
                    }
                    conversations.put(entry.getKey(), list);
                }
                // 关键修复：将 id 序列推进到已加载的最大值，避免重启后 id 重复
                if (maxId > 0) {
                    msgIdSeq.set(maxId + 1);
                }
            }
        } catch (Exception e) { XingyueBot.LOGGER.error("Failed to load messages", e); }
    }

    private static void saveMessages() {
        try {
            JsonObject root = new JsonObject();
            for (var entry : conversations.entrySet()) {
                JsonArray arr = new JsonArray();
                for (Message m : entry.getValue()) {
                    JsonObject obj = new JsonObject();
                    obj.addProperty("id", m.id);
                    obj.addProperty("fromUser", m.fromUser);
                    obj.addProperty("content", m.content);
                    obj.addProperty("createdAt", m.createdAt);
                    obj.addProperty("read", m.read);
                    arr.add(obj);
                }
                root.add(entry.getKey(), arr);
            }
            Files.writeString(MESSAGES_FILE, GSON.toJson(root));
        } catch (Exception e) { XingyueBot.LOGGER.error("Failed to save messages", e); }
    }

    public static Message sendMessage(String from, String to, String content) {
        String key = conversationKey(from, to);
        Message m = new Message();
        m.id = msgIdSeq.getAndIncrement();
        m.fromUser = from;
        m.content = content;
        m.createdAt = LocalDateTime.now().format(DTF);
        m.read = false;
        conversations.computeIfAbsent(key, k -> new CopyOnWriteArrayList<>()).add(m);
        saveMessages();
        return m;
    }

    public static List<Message> getConversation(String user1, String user2) {
        String key = conversationKey(user1, user2);
        List<Message> list = conversations.getOrDefault(key, Collections.emptyList());
        if (list.isEmpty()) return list;
        // 按 id 升序排序，保证消息顺序正确（防重启后 id 混乱）
        List<Message> sorted = new ArrayList<>(list);
        sorted.sort((a, b) -> Integer.compare(a.id, b.id));
        return sorted;
    }

    /** 获取用户的所有会话列表（按最新消息时间排序） */
    public static List<Map<String, Object>> getConversations(String username) {
        List<Map<String, Object>> result = new ArrayList<>();
        for (var entry : conversations.entrySet()) {
            String key = entry.getKey();
            String[] parts = key.split(":");
            if (parts.length != 2) continue;
            if (!parts[0].equals(username) && !parts[1].equals(username)) continue;
            String other = parts[0].equals(username) ? parts[1] : parts[0];
            List<Message> msgs = entry.getValue();
            if (msgs.isEmpty()) continue;
            Message last = msgs.get(msgs.size() - 1);
            int unread = 0;
            for (Message m : msgs) { if (!m.read && !m.fromUser.equals(username)) unread++; }
            Map<String, Object> item = new java.util.LinkedHashMap<>();
            item.put("withUser", other);
            item.put("lastMessage", last.content);
            item.put("lastTime", last.createdAt);
            item.put("unread", unread);
            result.add(item);
        }
        result.sort((a, b) -> b.get("lastTime").toString().compareTo(a.get("lastTime").toString()));
        return result;
    }

    public static void markConversationRead(String username, String other) {
        String key = conversationKey(username, other);
        List<Message> msgs = conversations.get(key);
        if (msgs != null) {
            for (Message m : msgs) {
                if (!m.fromUser.equals(username)) m.read = true;
            }
            saveMessages();
        }
    }

    static {
        loadFollows();
        loadMessages();
    }
}