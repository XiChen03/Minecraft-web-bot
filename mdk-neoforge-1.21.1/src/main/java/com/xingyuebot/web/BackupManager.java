package com.xingyuebot.web;

import com.xingyuebot.Config;
import com.xingyuebot.XingyueBot;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * 网页配置与用户数据的定时备份。
 *
 * 备份内容：config/xingyuebot/ 整个目录（config.json、users.json、landing.json、
 * ai_providers.json、signins.json、bindings.json、member_cache.json、bg/ 等），
 * 也就是「网页配置 + 用户数据」的全部来源。
 *
 * 备份文件放在 backups/ 目录，文件名形如 backup-20261216-064422.zip。
 * 调度：守护线程每 30 秒检查一次，距上次备份超过配置的间隔小时数就执行一次；
 * 「上次备份时间」直接取最新备份文件的修改时间，重启后不会重置计时。
 */
public final class BackupManager {

    private static final Path CONFIG_DIR = Path.of("config", "xingyuebot");
    private static final Path BACKUP_DIR = Path.of("backups");
    private static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");

    private static volatile boolean running = false;
    private static volatile Thread worker;

    private BackupManager() {}

    public static synchronized void start() {
        if (running) return;
        running = true;
        worker = new Thread(BackupManager::loop, "xingyue-backup");
        worker.setDaemon(true);
        worker.start();
        XingyueBot.LOGGER.info("定时备份调度器已启动");
    }

    public static synchronized void stop() {
        running = false;
        Thread t = worker;
        worker = null;
        if (t != null) t.interrupt();
    }

    private static void loop() {
        while (running) {
            try {
                Thread.sleep(30_000L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
            try {
                tick();
            } catch (Exception e) {
                XingyueBot.LOGGER.warn("定时备份检查失败: {}", e.getMessage());
            }
        }
    }

    private static void tick() {
        if (!Config.backupEnabled) return;
        long intervalMs = Math.max(1, Config.backupIntervalHours) * 3600_000L;
        long last = lastBackupTime();
        long now = System.currentTimeMillis();
        if (last == 0 || now - last >= intervalMs) {
            try {
                BackupResult r = createBackup();
                XingyueBot.LOGGER.info("定时备份完成: {} ({} bytes)", r.name, r.size);
            } catch (Exception e) {
                XingyueBot.LOGGER.warn("定时备份失败: {}", e.getMessage());
            }
        }
    }

    /** 最新备份文件的时间戳（毫秒）；没有备份返回 0 */
    public static long lastBackupTime() {
        List<Path> list = listBackupPaths();
        if (list.isEmpty()) return 0;
        try {
            return Files.getLastModifiedTime(list.get(0)).toMillis();
        } catch (IOException e) {
            return 0;
        }
    }

    /** 按时间倒序列出备份文件 */
    public static List<Path> listBackupPaths() {
        if (!Files.isDirectory(BACKUP_DIR)) return List.of();
        List<Path> out = new ArrayList<>();
        try (Stream<Path> st = Files.list(BACKUP_DIR)) {
            st.filter(Files::isRegularFile)
              .filter(p -> p.getFileName().toString().startsWith("backup-")
                      && p.getFileName().toString().endsWith(".zip"))
              .forEach(out::add);
        } catch (IOException ignored) {
        }
        out.sort(Comparator.comparing((Path p) -> p.getFileName().toString()).reversed());
        return out;
    }

    /** 备份信息（供接口返回） */
    public static final class BackupInfo {
        public final String name;
        public final long size;
        public final long time;
        public BackupInfo(String name, long size, long time) {
            this.name = name;
            this.size = size;
            this.time = time;
        }
    }

    public static List<BackupInfo> listBackups() {
        List<BackupInfo> out = new ArrayList<>();
        for (Path p : listBackupPaths()) {
            try {
                out.add(new BackupInfo(p.getFileName().toString(), Files.size(p),
                        Files.getLastModifiedTime(p).toMillis()));
            } catch (IOException ignored) {
            }
        }
        return out;
    }

    /** 立即执行一次备份，并清理超过保留份数的旧备份 */
    public static BackupResult createBackup() throws IOException {
        Files.createDirectories(BACKUP_DIR);
        String name = "backup-" + LocalDateTime.now().format(TS) + ".zip";
        Path target = BACKUP_DIR.resolve(name);
        try (OutputStream os = Files.newOutputStream(target);
             ZipOutputStream zos = new ZipOutputStream(os)) {
            if (Files.isDirectory(CONFIG_DIR)) {
                try (Stream<Path> st = Files.walk(CONFIG_DIR)) {
                    List<Path> files = st.filter(Files::isRegularFile).sorted().toList();
                    for (Path f : files) {
                        String rel = CONFIG_DIR.relativize(f).toString().replace('\\', '/');
                        ZipEntry entry = new ZipEntry("config/xingyuebot/" + rel);
                        zos.putNextEntry(entry);
                        Files.copy(f, zos);
                        zos.closeEntry();
                    }
                }
            }
        }
        prune(Math.max(1, Config.backupKeep));
        return new BackupResult(name, Files.size(target));
    }

    /** 只保留最新的 keep 份 */
    public static void prune(int keep) {
        List<Path> list = listBackupPaths();
        for (int i = keep; i < list.size(); i++) {
            try {
                Files.deleteIfExists(list.get(i));
            } catch (IOException ignored) {
            }
        }
    }

    /** 删除指定备份；name 必须是本目录下的备份文件名，防止路径穿越 */
    public static boolean deleteBackup(String name) {
        if (name == null || name.isEmpty()) return false;
        if (name.contains("/") || name.contains("\\") || name.contains("..")) return false;
        if (!name.startsWith("backup-") || !name.endsWith(".zip")) return false;
        try {
            return Files.deleteIfExists(BACKUP_DIR.resolve(name));
        } catch (IOException e) {
            return false;
        }
    }

    public static final class BackupResult {
        public final String name;
        public final long size;
        public BackupResult(String name, long size) {
            this.name = name;
            this.size = size;
        }
    }
}
