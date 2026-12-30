package com.waimai.storage;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.file.*;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;

/**
 * 混合对象存储调度服务：优先调用线上 OSS，本地 uploads 双写并作为自动兜底。
 *
 * <p>核心能力：
 * <ol>
 *   <li><b>可插拔扩展</b>：自动发现所有 {@link ObjectStorageProvider} Bean，按 {@code waimai.storage.provider} 路由；</li>
 *   <li><b>上传双写兜底</b>：先保存本地副本到 {@code uploads/}，再上传线上 OSS；OSS 异常时自动熔断冷却 60s 并无缝返回本地 URL；</li>
 *   <li><b>读取 OSS 优先</b>：{@code /uploads/**} 优先 302 跳转线上 OSS，OSS 不可用或远端缺失时直接回退本地磁盘响应；</li>
 *   <li><b>本地素材镜像同步</b>：支持将本地已有素材一键/增量复制同步至当前配置的 OSS 提供方。</li>
 * </ol>
 */
@Slf4j
@Service
public class HybridStorageService {

    private static final long COOLDOWN_MS = 60_000L;
    private static final long EXISTS_CACHE_TTL_MS = 10 * 60_000L;
    private static final DateTimeFormatter DAY_FMT = DateTimeFormatter.ofPattern("yyyyMMdd");

    private final StorageProperties props;
    private final Map<String, ObjectStorageProvider> providers = new LinkedHashMap<>();
    private final Path localRoot;

    private volatile long cooldownUntil = 0L;
    private volatile String lastError = "";
    private final Map<String, CachedPresence> presenceCache = new ConcurrentHashMap<>();

    public HybridStorageService(
            StorageProperties props,
            List<ObjectStorageProvider> providerList,
            @Value("${waimai.upload.dir:./uploads}") String legacyUploadDir) {
        this.props = props;
        if (providerList != null) {
            for (ObjectStorageProvider p : providerList) {
                providers.put(p.providerName().toLowerCase(Locale.ROOT), p);
            }
        }
        String dir = (props.getLocalDir() != null && !props.getLocalDir().isBlank())
                ? props.getLocalDir()
                : legacyUploadDir;
        this.localRoot = Paths.get(dir).toAbsolutePath().normalize();
    }

    /** 当前激活的云端存储提供方（配置为 local 或不存在时返回 null） */
    public ObjectStorageProvider activeProvider() {
        String name = props.getProvider() == null ? "" : props.getProvider().trim().toLowerCase(Locale.ROOT);
        if (name.isEmpty() || "local".equals(name)) return null;
        return providers.get(name);
    }

    /** 允许上传的安全图片扩展名白名单（拒绝 .svg/.html/.js 等可执行脚本文件，防止同源存储型 XSS） */
    private static final Set<String> ALLOWED_UPLOAD_EXTS = Set.of(".jpg", ".jpeg", ".png", ".gif", ".webp", ".bmp");

    /** 统一文件上传：本地双写兜底 + 优先线上 OSS */
    public Map<String, Object> upload(MultipartFile file) throws IOException {
        if (file == null || file.isEmpty()) {
            throw new IllegalArgumentException("文件为空");
        }
        String original = file.getOriginalFilename();
        String ext = "";
        if (original != null && original.contains(".")) {
            ext = original.substring(original.lastIndexOf(".")).toLowerCase(Locale.ROOT);
        }
        if (!ALLOWED_UPLOAD_EXTS.contains(ext)) {
            throw new IllegalArgumentException("仅支持上传 jpg/jpeg/png/gif/webp/bmp 格式的图片文件");
        }
        String dateDir = LocalDate.now().format(DAY_FMT);
        String relativeKey = dateDir + "/" + UUID.randomUUID().toString().replace("-", "") + ext;
        byte[] bytes = file.getBytes();
        if (!matchesImageMagic(ext, bytes)) {
            throw new IllegalArgumentException("文件内容与图片格式不匹配，仅支持真实的 jpg/jpeg/png/gif/webp/bmp 图片");
        }
        String contentType = detectContentType(relativeKey, file.getContentType());
        return uploadBytes(relativeKey, bytes, contentType);
    }

    /** 校验文件头二进制魔数与声明扩展名是否一致，防止任意脚本/非图片文件改后缀绕过上传白名单 */
    public static boolean matchesImageMagic(String ext, byte[] bytes) {
        if (ext == null || bytes == null || bytes.length < 4) return false;
        return switch (ext.toLowerCase(Locale.ROOT)) {
            case ".jpg", ".jpeg" -> (bytes[0] & 0xFF) == 0xFF
                    && (bytes[1] & 0xFF) == 0xD8
                    && (bytes[2] & 0xFF) == 0xFF;
            case ".png" -> bytes.length >= 8
                    && (bytes[0] & 0xFF) == 0x89
                    && bytes[1] == 'P' && bytes[2] == 'N' && bytes[3] == 'G'
                    && (bytes[4] & 0xFF) == 0x0D && (bytes[5] & 0xFF) == 0x0A
                    && (bytes[6] & 0xFF) == 0x1A && (bytes[7] & 0xFF) == 0x0A;
            case ".gif" -> bytes.length >= 6
                    && bytes[0] == 'G' && bytes[1] == 'I' && bytes[2] == 'F'
                    && bytes[3] == '8' && (bytes[4] == '7' || bytes[4] == '9') && bytes[5] == 'a';
            case ".webp" -> bytes.length >= 12
                    && bytes[0] == 'R' && bytes[1] == 'I' && bytes[2] == 'F' && bytes[3] == 'F'
                    && bytes[8] == 'W' && bytes[9] == 'E' && bytes[10] == 'B' && bytes[11] == 'P';
            case ".bmp" -> bytes[0] == 'B' && bytes[1] == 'M';
            default -> false;
        };
    }

    /** 上传字节流（本地先落盘兜底，再尝试线上 OSS） */
    public Map<String, Object> uploadBytes(String relativeKey, byte[] bytes, String contentType) throws IOException {
        String cleanKey = sanitizeKey(relativeKey);
        if (cleanKey.isEmpty()) {
            throw new IllegalArgumentException("非法文件路径");
        }

        // 1. 始终保存一份本地兜底副本
        Path localPath = resolveLocalFile(cleanKey);
        Files.createDirectories(localPath.getParent());
        Files.write(localPath, bytes);
        String localUrl = localUrlOf(cleanKey);

        // 2. 优先尝试上传至线上 OSS
        ObjectStorageProvider provider = activeProvider();
        String finalUrl = localUrl;
        String usedProvider = "local";
        boolean fallback = true;

        if (props.isPreferOnline() && provider != null && provider.isConfigured() && !inCooldown()) {
            try {
                finalUrl = provider.upload(cleanKey, bytes, contentType);
                usedProvider = provider.providerName();
                fallback = false;
                lastError = "";
                presenceCache.put(cleanKey, new CachedPresence(true, System.currentTimeMillis() + EXISTS_CACHE_TTL_MS));
            } catch (Exception e) {
                triggerCooldown(e);
                log.warn("[Storage] 上传 {} 失败，已自动降级本地兜底 ({}): {}",
                        provider.providerName(), localUrl, e.getMessage());
            }
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("url", finalUrl);
        out.put("localUrl", localUrl);
        out.put("objectKey", cleanKey);
        out.put("provider", usedProvider);
        out.put("fallback", fallback);
        return out;
    }

    /**
     * 解析线上 OSS URL（供 /uploads/** 优先重定向线上 OSS；不可用或远端不存在时返回 null 走本地兜底）。
     */
    public String resolveOnlineUrlIfAvailable(String relativeKey) {
        if (!props.isPreferOnline() || inCooldown()) return null;
        ObjectStorageProvider provider = activeProvider();
        if (provider == null || !provider.isConfigured()) return null;

        String cleanKey = sanitizeKey(relativeKey);
        if (cleanKey.isEmpty()) return null;

        long now = System.currentTimeMillis();
        CachedPresence cached = presenceCache.get(cleanKey);
        if (cached != null && cached.expireAt > now) {
            return cached.exists ? provider.buildPublicUrl(cleanKey) : null;
        }

        try {
            boolean exists = provider.exists(cleanKey);
            presenceCache.put(cleanKey, new CachedPresence(exists, now + EXISTS_CACHE_TTL_MS));
            return exists ? provider.buildPublicUrl(cleanKey) : null;
        } catch (Exception e) {
            triggerCooldown(e);
            log.warn("[Storage] 探测线上 OSS 异常，60s 内切回本地兜底: {}", e.getMessage());
            return null;
        }
    }

    /** 定位本地文件（包含路径穿越防御） */
    public Path resolveLocalFile(String relativeKey) {
        String cleanKey = sanitizeKey(relativeKey);
        if (cleanKey.isEmpty() || cleanKey.contains("..")) {
            throw new IllegalArgumentException("非法文件路径");
        }
        Path target = localRoot.resolve(cleanKey).normalize();
        if (!target.startsWith(localRoot)) {
            throw new IllegalArgumentException("非法文件路径");
        }
        return target;
    }

    /** 将本地 uploads/ 目录中的全部素材复制上传至当前线上 OSS（幂等，已存在自动跳过） */
    public Map<String, Object> syncLocalAssetsToOss(boolean overwrite) {
        ObjectStorageProvider provider = activeProvider();
        if (provider == null || !provider.isConfigured()) {
            throw new IllegalStateException("当前未配置可用的线上 OSS 提供方");
        }
        clearCooldown();

        int total = 0, uploaded = 0, skipped = 0, failed = 0;
        List<String> failedKeys = new ArrayList<>();
        if (Files.exists(localRoot)) {
            try (Stream<Path> stream = Files.walk(localRoot)) {
                List<Path> files = stream.filter(Files::isRegularFile).sorted().toList();
                total = files.size();
                for (Path file : files) {
                    String rel = localRoot.relativize(file).toString().replace("\\", "/");
                    try {
                        if (!overwrite && provider.exists(rel)) {
                            skipped++;
                            presenceCache.put(rel, new CachedPresence(true, System.currentTimeMillis() + EXISTS_CACHE_TTL_MS));
                            continue;
                        }
                        byte[] bytes = Files.readAllBytes(file);
                        String mime = detectContentType(rel, Files.probeContentType(file));
                        provider.upload(rel, bytes, mime);
                        uploaded++;
                        presenceCache.put(rel, new CachedPresence(true, System.currentTimeMillis() + EXISTS_CACHE_TTL_MS));
                    } catch (Exception e) {
                        failed++;
                        failedKeys.add(rel + ": " + e.getMessage());
                        log.warn("[Storage] 同步本地素材 {} 失败: {}", rel, e.getMessage());
                    }
                }
            } catch (IOException e) {
                throw new RuntimeException("遍历本地素材目录失败: " + e.getMessage(), e);
            }
        }

        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("provider", provider.providerName());
        summary.put("domain", provider.publicDomain());
        summary.put("prefix", provider.keyPrefix());
        summary.put("total", total);
        summary.put("uploaded", uploaded);
        summary.put("skipped", skipped);
        summary.put("failed", failed);
        if (!failedKeys.isEmpty()) summary.put("errors", failedKeys);
        return summary;
    }

    /** 对外公开的前端回退配置（不含任何密钥） */
    public Map<String, Object> publicConfig() {
        ObjectStorageProvider provider = activeProvider();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("provider", provider != null && provider.isConfigured() ? provider.providerName() : "local");
        out.put("preferOnline", props.isPreferOnline());
        out.put("ossDomain", provider != null && provider.isConfigured() ? provider.publicDomain() : "");
        out.put("ossPrefix", provider != null && provider.isConfigured() ? provider.keyPrefix() : "");
        out.put("localUrlPrefix", normalizedLocalUrlPrefix());
        return out;
    }

    /** 管理端存储健康与状态快照（不含任何密钥） */
    public Map<String, Object> status() {
        ObjectStorageProvider provider = activeProvider();
        long localCount = 0;
        if (Files.exists(localRoot)) {
            try (Stream<Path> s = Files.walk(localRoot)) {
                localCount = s.filter(Files::isRegularFile).count();
            } catch (IOException ignored) {
            }
        }
        long cooldownRemainSec = Math.max(0L, (cooldownUntil - System.currentTimeMillis()) / 1000L);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("configuredProvider", props.getProvider());
        out.put("availableProviders", new ArrayList<>(providers.keySet()));
        out.put("preferOnline", props.isPreferOnline());
        out.put("onlineReady", provider != null && provider.isConfigured() && cooldownRemainSec == 0);
        out.put("domain", provider != null ? provider.publicDomain() : "");
        out.put("prefix", provider != null ? provider.keyPrefix() : "");
        out.put("localDir", localRoot.toString());
        out.put("localFileCount", localCount);
        out.put("cooldownRemainSec", cooldownRemainSec);
        out.put("lastError", lastError);
        return out;
    }

    public String detectContentType(String key, String fallbackMime) {
        String lower = key == null ? "" : key.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".jpg") || lower.endsWith(".jpeg")) return "image/jpeg";
        if (lower.endsWith(".png")) return "image/png";
        if (lower.endsWith(".webp")) return "image/webp";
        if (lower.endsWith(".gif")) return "image/gif";
        if (lower.endsWith(".svg")) return "image/svg+xml";
        if (fallbackMime != null && !fallbackMime.isBlank()) return fallbackMime;
        return "application/octet-stream";
    }

    public void clearCooldown() {
        cooldownUntil = 0L;
        lastError = "";
    }

    private boolean inCooldown() {
        return System.currentTimeMillis() < cooldownUntil;
    }

    private void triggerCooldown(Exception e) {
        cooldownUntil = System.currentTimeMillis() + COOLDOWN_MS;
        lastError = e.getClass().getSimpleName() + ": " + e.getMessage();
    }

    private String localUrlOf(String cleanKey) {
        return normalizedLocalUrlPrefix() + "/" + cleanKey;
    }

    private String normalizedLocalUrlPrefix() {
        String p = props.getLocalUrlPrefix();
        if (p == null || p.isBlank()) return "/uploads";
        p = p.trim();
        if (!p.startsWith("/")) p = "/" + p;
        while (p.endsWith("/")) p = p.substring(0, p.length() - 1);
        return p;
    }

    public static String sanitizeKey(String raw) {
        if (raw == null) return "";
        String s = raw.trim().replace("\\", "/");
        while (s.startsWith("/")) s = s.substring(1);
        if (s.contains("..")) return "";
        return s;
    }

    private record CachedPresence(boolean exists, long expireAt) {}
}
