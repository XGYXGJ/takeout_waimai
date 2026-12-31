package com.waimai.service;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.waimai.entity.SysConfig;
import com.waimai.mapper.SysConfigMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 系统配置：本地缓存 + DB + .env 环境变量兜底。
 * 管理端修改后立即生效（无需重启）；若数据库值为空，则自动回退读取 .env / 环境变量。
 */
@Service
public class SysConfigService {

    /** 敏感/外部密钥的 .env 兜底映射 */
    private static final Map<String, String> ENV_FALLBACK = Map.of(
            "map.js_key", "AMAP_JS_KEY",
            "map.amap.js_key", "AMAP_JS_KEY",
            "map.security_code", "AMAP_SECURITY_CODE",
            "map.amap.web_key", "AMAP_WEB_KEY",
            "llm.api_key", "DEEPSEEK_API_KEY",
            "llm.base_url", "DEEPSEEK_BASE_URL"
    );

    private final SysConfigMapper mapper;
    private final Environment environment;
    private final Map<String, String> cache = new ConcurrentHashMap<>();

    public SysConfigService(SysConfigMapper mapper) {
        this(mapper, null);
    }

    @Autowired
    public SysConfigService(SysConfigMapper mapper, Environment environment) {
        this.mapper = mapper;
        this.environment = environment;
    }

    public String get(String key) {
        String val = cache.computeIfAbsent(key, k -> {
            SysConfig c = mapper.selectById(k);
            return c == null || c.getConfigValue() == null ? "" : c.getConfigValue();
        });
        if (val != null && !val.isBlank()) {
            return val;
        }
        String envVal = envFallback(key);
        return envVal == null ? "" : envVal;
    }

    /** 绕过进程内缓存直查数据库并刷新本地缓存（用于跨实例协调标记，如跨自然日清零日期） */
    public String getFresh(String key) {
        if (key == null) return "";
        SysConfig c = mapper.selectById(key);
        String val = c == null || c.getConfigValue() == null ? "" : c.getConfigValue();
        cache.put(key, val);
        if (!val.isBlank()) {
            return val;
        }
        String envVal = envFallback(key);
        return envVal == null ? "" : envVal;
    }

    public double getDouble(String key, double def) {
        try {
            return Double.parseDouble(get(key));
        } catch (Exception e) {
            return def;
        }
    }

    public int getInt(String key, int def) {
        try {
            return Integer.parseInt(get(key));
        } catch (Exception e) {
            return def;
        }
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.waimai.common.cache.HotCache hotCache;

    public void set(String key, String value) {
        SysConfig c = new SysConfig();
        c.setConfigKey(key);
        c.setConfigValue(value);
        SysConfig exist = mapper.selectById(key);
        if (exist == null) {
            mapper.insert(c);
        } else {
            mapper.updateById(c);
        }
        cache.put(key, value == null ? "" : value);
        if (hotCache != null) {
            hotCache.evictPrefixAfterCommit("merchant:", "admin:", "hall:");
        }
    }

    public List<SysConfig> listAll() {
        return mapper.selectList(null);
    }

    /** 管理端展示：API Key / 地图安全密钥等敏感项脱敏，并标注 .env 来源 */
    public List<Map<String, Object>> listAllMasked() {
        return mapper.selectList(null).stream().map(c -> {
            Map<String, Object> m = new java.util.LinkedHashMap<>();
            String k = c.getConfigKey();
            m.put("configKey", k);
            String v = c.getConfigValue();
            boolean secret = isSecretKey(k);
            if (v != null && !v.isBlank()) {
                m.put("configValue", secret ? "******" : v);
            } else {
                String ev = envFallback(k);
                m.put("configValue", ev != null && !ev.isBlank() ? "(已由 .env 提供)" : "");
            }
            m.put("description", c.getDescription());
            return m;
        }).toList();
    }

    private String envFallback(String key) {
        if (environment == null || key == null) return null;
        String envName = ENV_FALLBACK.get(key);
        if (envName == null) return null;
        String v = environment.getProperty(envName);
        return v == null || v.isBlank() ? null : v.trim();
    }

    private boolean isSecretKey(String key) {
        if (key == null) return false;
        return key.contains("api_key") || key.contains("security_code") || key.contains("web_key") || key.contains("secret");
    }
}
