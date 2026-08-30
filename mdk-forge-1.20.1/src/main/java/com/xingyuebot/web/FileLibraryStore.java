package com.xingyuebot.web;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

import com.google.gson.JsonObject;

/**
 * 文件库数据层
 * - 共享目录 filelibrary/（admin 可读写，其他用户只读）
 * - 文件夹增删改、文件上传/重命名/移动/删除（递归）
 * - 路径安全校验，禁止越界访问
 */
public class FileLibraryStore {

    public static final Path BASE_DIR = Path.of("filelibrary");

    private static Path ensureBase() throws IOException {
        Files.createDirectories(BASE_DIR);
        return BASE_DIR;
    }

    private static Path resolveSafe(String relPath) {
        Path root = BASE_DIR.toAbsolutePath().normalize();
        Path p = root;
        if (relPath != null && !relPath.isBlank() && !"/".equals(relPath)) {
            for (String seg : relPath.replace('\\', '/').split("/")) {
                if (seg.isEmpty() || ".".equals(seg)) continue;
                if ("..".equals(seg)) throw new IllegalArgumentException("bad path");
                p = p.resolve(seg);
            }
        }
        if (!p.normalize().startsWith(root)) throw new IllegalArgumentException("bad path");
        return p;
    }

    private static String relOf(Path root, Path p) {
        String r = root.toAbsolutePath().normalize().toString();
        String s = p.toAbsolutePath().normalize().toString();
        s = s.substring(r.length()).replace('\\', '/');
        if (s.startsWith("/")) s = s.substring(1);
        return s;
    }

    // ==================== 列表 ====================

    public static synchronized String list(String relPath, String q, String sort, String order) throws IOException {
        Path root = BASE_DIR.toAbsolutePath().normalize();
        List<String[]> folders = new ArrayList<>();
        List<Object[]> files = new ArrayList<>();

        if (q != null && !q.isBlank()) {
            // 搜索模式：遍历所有子目录
            String ql = q.toLowerCase();
            try (Stream<Path> st = Files.walk(BASE_DIR)) {
                st.filter(Files::isRegularFile).forEach(p -> {
                    String name = p.getFileName().toString();
                    if (name.toLowerCase().contains(ql)) {
                        String rel = relOf(root, p.getParent());
                        files.add(new Object[]{name, safeSize(p), safeMtime(p), rel});
                    }
                });
            }
        } else {
            // 正常列表模式：仅当前目录
            Path dir = resolveSafe(relPath);
            if (!Files.isDirectory(dir)) Files.createDirectories(dir);
            try (Stream<Path> st = Files.list(dir)) {
                for (Path p : st.sorted().toList()) {
                    String name = p.getFileName().toString();
                    if (Files.isDirectory(p)) {
                        folders.add(new String[]{name});
                    } else {
                        files.add(new Object[]{name, safeSize(p), safeMtime(p), ""});
                    }
                }
            }
        }

        Comparator<Object[]> fc;
        boolean desc = "desc".equalsIgnoreCase(order);
        switch (sort == null ? "name" : sort) {
            case "time" -> fc = Comparator.comparingLong(a -> (Long) a[2]);
            case "size" -> fc = Comparator.comparingLong(a -> (Long) a[1]);
            default -> fc = Comparator.comparing(a -> ((String) a[0]).toLowerCase());
        }
        if (desc) fc = fc.reversed();
        files.sort(fc);
        // 文件夹始终按名称排序（文件夹没有时间/大小属性），支持升降序
        folders.sort(Comparator.comparing((String[] f) -> f[0].toLowerCase()).thenComparingInt(a -> 0));
        if (desc && "name".equalsIgnoreCase(sort != null ? sort : "name")) {
            folders.sort(Comparator.comparing((String[] f) -> f[0].toLowerCase()).reversed());
        }

        StringBuilder sb = new StringBuilder("{\"path\":\"");
        sb.append(q != null && !q.isBlank() ? esc(q) : esc(relOf(root, resolveSafe(relPath))));
        sb.append("\",\"folders\":[");
        for (int i = 0; i < folders.size(); i++) {
            if (i > 0) sb.append(',');
            sb.append('"').append(esc(folders.get(i)[0])).append('"');
        }
        sb.append("],\"files\":[");
        for (int i = 0; i < files.size(); i++) {
            Object[] f = files.get(i);
            if (i > 0) sb.append(',');
            String folder = (String) f[3];
            sb.append("{\"name\":\"").append(esc((String) f[0]))
              .append("\",\"size\":").append(f[1])
              .append(",\"mtime\":").append(f[2]);
            if (!folder.isEmpty()) sb.append(",\"folder\":\"").append(esc(folder)).append('"');
            sb.append('}');
        }
        sb.append("]}");
        return sb.toString();
    }

    private static long safeSize(Path p) { try { return Files.size(p); } catch (Exception e) { return 0; } }
    private static long safeMtime(Path p) { try { return Files.getLastModifiedTime(p).toMillis(); } catch (Exception e) { return 0; } }

    public static synchronized List<String> listAllFolders() throws IOException {
        ensureBase();
        List<String> out = new ArrayList<>();
        Path root = BASE_DIR.toAbsolutePath().normalize();
        try (Stream<Path> st = Files.walk(BASE_DIR)) {
            st.filter(Files::isDirectory)
              .sorted(Comparator.comparing(Path::toString))
              .forEach(p -> out.add(relOf(root, p)));
        }
        return out;
    }

    // ==================== 操作 ====================

    public static synchronized void mkdir(String relPath, String name) throws IOException {
        ensureBase();
        validateName(name);
        Path dir = resolveSafe(relPath);
        Path target = dir.resolve(name);
        if (Files.exists(target)) throw new IllegalStateException("同名文件或文件夹已存在");
        Files.createDirectories(target);
    }

    public static synchronized void rename(String relPath, String oldName, String newName) throws IOException {
        validateName(newName);
        Path dir = resolveSafe(relPath);
        Path from = dir.resolve(oldName);
        Path to = dir.resolve(newName);
        if (!Files.exists(from)) throw new IllegalStateException("源不存在");
        if (Files.exists(to)) throw new IllegalStateException("目标名已存在");
        try {
            Files.move(from, to, StandardCopyOption.ATOMIC_MOVE);
        } catch (java.nio.file.AtomicMoveNotSupportedException e) {
            Files.move(from, to);
        }
    }

    public static synchronized void updateFolderReferences(String parentPath, String oldName, String newName) throws IOException {
        String parent = parentPath == null ? "" : parentPath.replace('\\', '/').replaceAll("^/+|/+$", "");
        String oldPath = parent.isEmpty() ? oldName : parent + "/" + oldName;
        String newPath = parent.isEmpty() ? newName : parent + "/" + newName;
        rewriteTgFolder(oldPath, newPath);
        List<ShareEntry> shares = loadShares();
        boolean changed = false;
        for (ShareEntry share : shares) {
            if (share.folderPath.equals(oldPath) || share.folderPath.startsWith(oldPath + "/")) {
                share.folderPath = newPath + share.folderPath.substring(oldPath.length());
                changed = true;
            }
        }
        if (changed) saveShares(shares);
    }

    public static synchronized int delete(String relPath, List<String> names) throws IOException {
        ensureBase();
        Path dir = resolveSafe(relPath);
        int count = 0;
        for (String n : names) {
            if (n == null || n.isBlank() || n.contains("/") || n.contains("\\") || "..".equals(n)) continue;
            Path p = dir.resolve(n);
            if (!Files.exists(p)) continue;
            if (Files.isDirectory(p)) {
                try (Stream<Path> st = Files.walk(p)) {
                    for (Path c : st.sorted(Comparator.reverseOrder()).toList()) {
                        if (Files.isRegularFile(c)) count++;
                        Files.deleteIfExists(c);
                    }
                }
            } else {
                Files.deleteIfExists(p);
                count++;
            }
        }
        return count;
    }

    public static synchronized int move(String relPath, List<String> names, String targetRel) throws IOException {
        ensureBase();
        Path fromDir = resolveSafe(relPath);
        Path toDir = resolveSafe(targetRel);
        if (!Files.isDirectory(toDir)) throw new IllegalStateException("目标文件夹不存在");
        int count = 0;
        for (String n : names) {
            if (n == null || n.isBlank() || n.contains("/") || n.contains("\\") || "..".equals(n)) continue;
            Path from = fromDir.resolve(n);
            Path to = toDir.resolve(n);
            if (!Files.exists(from) || from.equals(to)) continue;
            if (from.toAbsolutePath().normalize().startsWith(to.toAbsolutePath().normalize())) continue;
            if (Files.exists(to)) continue;
            Files.move(from, to);
            count++;
        }
        return count;
    }

    public static synchronized String writeFile(String relPath, String name, byte[] data) throws IOException {
        ensureBase();
        validateName(name);
        Path dir = resolveSafe(relPath);
        Files.createDirectories(dir);
        Path target = dir.resolve(name);
        if (Files.exists(target)) {
            String base, ext;
            int dot = name.lastIndexOf('.');
            if (dot > 0) { base = name.substring(0, dot); ext = name.substring(dot); }
            else { base = name; ext = ""; }
            int i = 1;
            while (Files.exists(dir.resolve(base + "_" + i + ext))) i++;
            target = dir.resolve(base + "_" + i + ext);
        }
        Files.write(target, data);
        return target.getFileName().toString();
    }

    public static Path resolveFile(String relPath, String name) {
        if (name == null || name.isBlank() || name.contains("/") || name.contains("\\") || name.contains(".."))
            throw new IllegalArgumentException("bad name");
        Path dir = resolveSafe(relPath);
        Path p = dir.resolve(name);
        if (!Files.isRegularFile(p)) throw new IllegalArgumentException("文件不存在");
        return p;
    }

    public static Path resolveDir(String relPath) {
        return resolveSafe(relPath);
    }

    public static synchronized void moveFolder(String fromPath, String folderName, String targetRel) throws IOException {
        validateName(folderName);
        Path fromDir = resolveSafe(fromPath);
        Path from = fromDir.resolve(folderName);
        if (!Files.isDirectory(from)) throw new IllegalStateException("文件夹不存在");
        Path toDir = resolveSafe(targetRel);
        Path to = toDir.resolve(folderName);
        if (Files.exists(to)) throw new IllegalStateException("目标已存在同名文件夹");
        if (to.toAbsolutePath().normalize().startsWith(from.toAbsolutePath().normalize())) throw new IllegalStateException("不能移动到自身内部");
        Files.move(from, to);
        String fromRel = relOf(BASE_DIR.toAbsolutePath().normalize(), fromDir.resolve(folderName));
        String toRel = relOf(BASE_DIR.toAbsolutePath().normalize(), to);
        rewriteTgFolder(fromRel, toRel);
    }

    public static synchronized long usage() throws IOException {
        if (!Files.isDirectory(BASE_DIR)) return 0;
        try (Stream<Path> st = Files.walk(BASE_DIR)) {
            return st.filter(Files::isRegularFile).mapToLong(p -> {
                try { return Files.size(p); } catch (IOException e) { return 0L; }
            }).sum();
        }
    }

    public static long quotaOf(String username) {
        ImageHostStore.QuotaConfig qc = ImageHostStore.getQuotaConfig();
        return qc.fileLibraryQuota > 0 ? qc.fileLibraryQuota : 10L * 1024 * 1024 * 1024;
    }

    // ==================== TG 云储存 ====================

    public static class TgEntry {
        public String path;
        public String name;
        public long size;
        public long mtime;
        public String tgId;
    }

    private static final Path TG_INDEX = Path.of("tgstore/filelibrary/filelibrary.json");

    private static synchronized List<TgEntry> loadTgIndex() {
        try {
            if (!Files.isRegularFile(TG_INDEX)) return new ArrayList<>();
            List<TgEntry> out = new ArrayList<>();
            com.google.gson.JsonArray arr = com.google.gson.JsonParser.parseString(Files.readString(TG_INDEX)).getAsJsonObject().getAsJsonArray("files");
            if (arr != null) {
                for (var el : arr) {
                    JsonObject o = el.getAsJsonObject();
                    TgEntry e = new TgEntry();
                    e.path = o.has("path") ? o.get("path").getAsString() : "";
                    e.name = o.get("name").getAsString();
                    e.size = o.get("size").getAsLong();
                    e.mtime = o.has("mtime") ? o.get("mtime").getAsLong() : System.currentTimeMillis();
                    e.tgId = o.get("tgId").getAsString();
                    out.add(e);
                }
            }
            return out;
        } catch (Exception e) {
            return new ArrayList<>();
        }
    }

    private static synchronized void saveTgIndex(List<TgEntry> entries) throws IOException {
        Files.createDirectories(TG_INDEX.getParent());
        StringBuilder sb = new StringBuilder("{\"files\":[");
        for (int i = 0; i < entries.size(); i++) {
            TgEntry e = entries.get(i);
            if (i > 0) sb.append(',');
            sb.append("{\"path\":\"").append(esc(e.path)).append("\",\"name\":\"").append(esc(e.name))
              .append("\",\"size\":").append(e.size).append(",\"mtime\":").append(e.mtime)
              .append(",\"tgId\":\"").append(esc(e.tgId)).append("\"}");
        }
        sb.append("]}");
        Path tmp = TG_INDEX.resolveSibling(TG_INDEX.getFileName() + ".tmp");
        Files.writeString(tmp, sb.toString());
        Files.move(tmp, TG_INDEX, StandardCopyOption.REPLACE_EXISTING);
    }

    public static synchronized String registerTg(String relPath, String name, long size, String tgId) throws IOException {
        ensureBase();
        validateName(name);
        Path dir = resolveSafe(relPath);
        Files.createDirectories(dir);
        String finalName = name;
        if (Files.exists(dir.resolve(finalName)) || findTgEntry(relPath, finalName) != null) {
            String base, ext;
            int dot = name.lastIndexOf('.');
            if (dot > 0) { base = name.substring(0, dot); ext = name.substring(dot); }
            else { base = name; ext = ""; }
            int i = 1;
            while (Files.exists(dir.resolve(base + "_" + i + ext)) || findTgEntry(relPath, base + "_" + i + ext) != null) i++;
            finalName = base + "_" + i + ext;
        }
        List<TgEntry> idx = loadTgIndex();
        TgEntry e = new TgEntry();
        e.path = relPath == null ? "" : relPath.replace('\\', '/');
        e.name = finalName;
        e.size = size;
        e.mtime = System.currentTimeMillis();
        e.tgId = tgId;
        idx.add(e);
        saveTgIndex(idx);
        return finalName;
    }

    public static synchronized List<TgEntry> listTgEntries(String relPath) {
        String p = relPath == null ? "" : relPath.replace('\\', '/');
        while (p.endsWith("/")) p = p.substring(0, p.length() - 1);
        List<TgEntry> out = new ArrayList<>();
        for (TgEntry e : loadTgIndex()) {
            if (e.path.equals(p)) out.add(e);
        }
        return out;
    }

    public static synchronized TgEntry findTgEntry(String relPath, String name) {
        String p = relPath == null ? "" : relPath.replace('\\', '/');
        while (p.endsWith("/")) p = p.substring(0, p.length() - 1);
        for (TgEntry e : loadTgIndex()) {
            if (e.path.equals(p) && e.name.equals(name)) return e;
        }
        return null;
    }

    public static synchronized List<TgEntry> removeTgEntries(String relPath, List<String> names) throws IOException {
        String p = relPath == null ? "" : relPath.replace('\\', '/');
        while (p.endsWith("/")) p = p.substring(0, p.length() - 1);
        List<TgEntry> idx = loadTgIndex();
        List<TgEntry> removed = new ArrayList<>();
        List<TgEntry> kept = new ArrayList<>();
        for (TgEntry e : idx) {
            if (e.path.equals(p) && names.contains(e.name)) removed.add(e);
            else kept.add(e);
        }
        if (!removed.isEmpty()) saveTgIndex(kept);
        return removed;
    }

    public static synchronized List<TgEntry> removeTgUnder(String folderRelPath) throws IOException {
        String prefix = folderRelPath == null ? "" : folderRelPath.replace('\\', '/');
        while (prefix.endsWith("/")) prefix = prefix.substring(0, prefix.length() - 1);
        List<TgEntry> idx = loadTgIndex();
        List<TgEntry> removed = new ArrayList<>();
        List<TgEntry> kept = new ArrayList<>();
        for (TgEntry e : idx) {
            boolean under = prefix.isEmpty() || e.path.equals(prefix) || e.path.startsWith(prefix + "/");
            if (under) removed.add(e);
            else kept.add(e);
        }
        if (!removed.isEmpty()) saveTgIndex(kept);
        return removed;
    }

    public static synchronized boolean renameTgEntry(String relPath, String oldName, String newName) throws IOException {
        validateName(newName);
        List<TgEntry> idx = loadTgIndex();
        String p = relPath == null ? "" : relPath.replace('\\', '/');
        for (TgEntry e : idx) {
            if (e.path.equals(p) && e.name.equals(oldName)) {
                e.name = newName;
                e.mtime = System.currentTimeMillis();
                saveTgIndex(idx);
                return true;
            }
        }
        return false;
    }

    public static synchronized int moveTgEntries(String relPath, List<String> names, String targetRel) throws IOException {
        String p = relPath == null ? "" : relPath.replace('\\', '/');
        String t = targetRel == null ? "" : targetRel.replace('\\', '/');
        int n = 0;
        List<TgEntry> idx = loadTgIndex();
        for (TgEntry e : idx) {
            if (e.path.equals(p) && names.contains(e.name)) {
                e.path = t;
                n++;
            }
        }
        if (n > 0) saveTgIndex(idx);
        return n;
    }

    public static synchronized int rewriteTgFolder(String fromDir, String toDir) throws IOException {
        String f = fromDir == null ? "" : fromDir.replace('\\', '/');
        String t = toDir == null ? "" : toDir.replace('\\', '/');
        while (f.endsWith("/")) f = f.substring(0, f.length() - 1);
        while (t.endsWith("/")) t = t.substring(0, t.length() - 1);
        int n = 0;
        List<TgEntry> idx = loadTgIndex();
        for (TgEntry e : idx) {
            if (e.path.equals(f)) { e.path = t; n++; }
            else if (e.path.startsWith(f + "/")) { e.path = t + e.path.substring(f.length()); n++; }
        }
        if (n > 0) saveTgIndex(idx);
        return n;
    }

    public static synchronized long usageTg() {
        long sum = 0;
        for (TgEntry e : loadTgIndex()) sum += e.size;
        return sum;
    }

    private static void validateName(String name) {
        if (name == null || name.isBlank()) throw new IllegalArgumentException("名称不能为空");
        if (name.length() > 120) throw new IllegalArgumentException("名称过长");
        if (name.contains("/") || name.contains("\\") || name.contains("..")) throw new IllegalArgumentException("名称含非法字符");
    }

    private static String esc(String s) {
        if (s == null) return "";
        return s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n").replace("\r", "\\r");
    }

    public static String escPublic(String s) {
        return esc(s);
    }

    // ==================== 分享链接 ====================

    public static class ShareEntry {
        public String id;
        public String folderPath;
        public String name;
        public String passwordHash; // null = 无密码
        public long expireAt;       // 0 = 永不过期
        public long createdAt;
        public String creator;
    }

    private static final Path SHARES_FILE = Path.of("filelibrary/shares.json");

    public static synchronized List<ShareEntry> loadShares() {
        try {
            if (!Files.isRegularFile(SHARES_FILE)) return new ArrayList<>();
            JsonObject root = com.google.gson.JsonParser.parseString(Files.readString(SHARES_FILE)).getAsJsonObject();
            List<ShareEntry> out = new ArrayList<>();
            if (root.has("shares")) {
                for (var el : root.getAsJsonArray("shares")) {
                    JsonObject o = el.getAsJsonObject();
                    ShareEntry e = new ShareEntry();
                    e.id = o.get("id").getAsString();
                    e.folderPath = o.has("folderPath") ? o.get("folderPath").getAsString() : "";
                    e.name = o.has("name") ? o.get("name").getAsString() : "";
                    e.passwordHash = o.has("passwordHash") && !o.get("passwordHash").isJsonNull() ? o.get("passwordHash").getAsString() : null;
                    e.expireAt = o.has("expireAt") ? o.get("expireAt").getAsLong() : 0;
                    e.createdAt = o.has("createdAt") ? o.get("createdAt").getAsLong() : System.currentTimeMillis();
                    e.creator = o.has("creator") ? o.get("creator").getAsString() : "";
                    out.add(e);
                }
            }
            return out;
        } catch (Exception e) { return new ArrayList<>(); }
    }

    public static synchronized void saveShares(List<ShareEntry> shares) throws IOException {
        Files.createDirectories(SHARES_FILE.getParent());
        StringBuilder sb = new StringBuilder("{\"shares\":[");
        for (int i = 0; i < shares.size(); i++) {
            ShareEntry e = shares.get(i);
            if (i > 0) sb.append(',');
            sb.append("{\"id\":\"").append(esc(e.id)).append("\",\"folderPath\":\"").append(esc(e.folderPath))
              .append("\",\"name\":\"").append(esc(e.name)).append("\",\"expireAt\":").append(e.expireAt)
              .append(",\"createdAt\":").append(e.createdAt).append(",\"creator\":\"").append(esc(e.creator)).append('"');
            if (e.passwordHash != null) sb.append(",\"passwordHash\":\"").append(esc(e.passwordHash)).append('"');
            sb.append('}');
        }
        sb.append("]}");
        Path tmp = SHARES_FILE.resolveSibling(SHARES_FILE.getFileName() + ".tmp");
        Files.writeString(tmp, sb.toString());
        Files.move(tmp, SHARES_FILE, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
    }

    public static synchronized ShareEntry findShare(String id) {
        for (ShareEntry e : loadShares()) {
            if (e.id.equals(id)) return e;
        }
        return null;
    }

    public static synchronized ShareEntry createShare(String folderPath, String name, String password, long expireDays, String creator) throws IOException {
        List<ShareEntry> shares = loadShares();
        // 检查同一文件夹是否已有分享，有则更新
        for (ShareEntry e : shares) {
            if (e.folderPath.equals(folderPath)) {
                e.name = name;
                e.passwordHash = password != null ? sha256Hex(password) : null;
                e.expireAt = expireDays <= 0 ? 0 : System.currentTimeMillis() + expireDays * 86400000L;
                e.createdAt = System.currentTimeMillis();
                e.creator = creator;
                saveShares(shares);
                return e;
            }
        }
        ShareEntry e = new ShareEntry();
        e.id = generateShareId();
        e.folderPath = folderPath;
        e.name = name;
        e.passwordHash = password != null ? sha256Hex(password) : null;
        e.expireAt = expireDays <= 0 ? 0 : System.currentTimeMillis() + expireDays * 86400000L;
        e.createdAt = System.currentTimeMillis();
        e.creator = creator;
        shares.add(e);
        saveShares(shares);
        return e;
    }

    public static synchronized boolean updateShare(String id, String name, String password, long expireDays) throws IOException {
        List<ShareEntry> shares = loadShares();
        for (ShareEntry e : shares) {
            if (!e.id.equals(id)) continue;
            e.name = name;
            e.passwordHash = password == null || password.isEmpty() ? null : sha256Hex(password);
            e.expireAt = expireDays <= 0 ? 0 : System.currentTimeMillis() + expireDays * 86400000L;
            saveShares(shares);
            return true;
        }
        return false;
    }

    public static synchronized boolean deleteShare(String id) throws IOException {
        List<ShareEntry> shares = loadShares();
        boolean removed = shares.removeIf(e -> e.id.equals(id));
        if (removed) saveShares(shares);
        return removed;
    }

    public static String sha256Hex(String s) {
        try {
            java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-256");
            byte[] hash = md.digest(s.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : hash) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Exception e) { return s; }
    }

    private static String generateShareId() {
        String chars = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789";
        StringBuilder sb = new StringBuilder(8);
        java.util.Random r = new java.util.Random();
        for (int i = 0; i < 8; i++) sb.append(chars.charAt(r.nextInt(chars.length())));
        return sb.toString();
    }
}
