package com.waimai.controller;

import com.waimai.storage.HybridStorageService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import org.springframework.web.util.UriUtils;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * 静态素材统一访问入口（/uploads/**）：
 * <ul>
 *   <li>正常联网且线上 OSS 已启用并存在对应副本时，返回 {@code 302 Found} 优先走线上 OSS CDN；</li>
 *   <li>线上 OSS 未启用、故障熔断、远端缺失或前端裂图显式携带 {@code ?fallback=local} 时，
 *       自动回退由本机 {@code uploads/} 目录直接返回 {@code 200 OK}，确保图片零裂图。</li>
 * </ul>
 */
@RestController
@RequiredArgsConstructor
public class AssetController {

    private static final String PREFIX = "/uploads/";

    private final HybridStorageService storageService;

    @GetMapping("/uploads/**")
    public ResponseEntity<Resource> serve(HttpServletRequest request,
                                          @RequestParam(required = false) String fallback) {
        String uri = request.getRequestURI();
        int idx = uri.indexOf(PREFIX);
        if (idx < 0) return ResponseEntity.notFound().build();

        String rawKey = uri.substring(idx + PREFIX.length());
        String relativeKey;
        try {
            // 使用 RFC 3986 路径解码（保留文件名中的合法 '+' 号，不会像 URLDecoder 那样错转为空格）
            relativeKey = UriUtils.decode(rawKey, StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().build();
        }
        String cleanKey = HybridStorageService.sanitizeKey(relativeKey);
        if (cleanKey.isEmpty()) {
            return ResponseEntity.badRequest().build();
        }

        // 1. 优先走线上 OSS（除非显式指定 ?fallback=local 强制本地兜底）
        if (!"local".equalsIgnoreCase(fallback)) {
            String ossUrl = storageService.resolveOnlineUrlIfAvailable(cleanKey);
            if (ossUrl != null) {
                return ResponseEntity.status(HttpStatus.FOUND)
                        .header(HttpHeaders.LOCATION, ossUrl)
                        .header(HttpHeaders.CACHE_CONTROL, "public, max-age=300")
                        .header("X-Storage-Source", "oss-redirect")
                        .build();
            }
        }

        // 2. 本地 uploads/ 兜底直出
        try {
            Path file = storageService.resolveLocalFile(cleanKey);
            if (!Files.exists(file) || !Files.isRegularFile(file)) {
                return ResponseEntity.notFound().build();
            }
            String mime = storageService.detectContentType(cleanKey, Files.probeContentType(file));
            // 禁止同源内联渲染 HTML/SVG 等潜在脚本文件
            if (mime != null && (mime.contains("html") || mime.contains("svg") || mime.contains("javascript"))) {
                mime = MediaType.APPLICATION_OCTET_STREAM_VALUE;
            }
            return ResponseEntity.ok()
                    .contentType(MediaType.parseMediaType(mime))
                    .header("X-Content-Type-Options", "nosniff")
                    .header(HttpHeaders.CACHE_CONTROL, "public, max-age=86400")
                    .header("X-Storage-Source", "local")
                    .body(new FileSystemResource(file));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().build();
        } catch (Exception e) {
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).build();
        }
    }
}
