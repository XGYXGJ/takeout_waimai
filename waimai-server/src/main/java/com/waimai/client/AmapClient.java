package com.waimai.client;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.waimai.common.cache.HotCache;
import com.waimai.service.SysConfigService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.util.UriComponentsBuilder;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 高德 Web 服务客户端：地理编码 + 骑行路径规划。
 *
 * <p>Key 从 sys_config 表 map.amap.web_key 读取（管理端「系统参数」页面配置）。
 * 所有异常静默降级：返回 null 或空列表，调用方自行决定是否 fallback。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AmapClient {

    private static final String GEO_URL      = "https://restapi.amap.com/v3/geocode/geo";
    private static final String BIKING_URL   = "https://restapi.amap.com/v4/direction/bicycling";

    private final RestTemplate restTemplate;
    private final SysConfigService sysConfigService;
    private final ObjectMapper objectMapper;

    @Autowired(required = false)
    private HotCache hotCache;

    /**
     * 地理编码：地址字符串 → [lng, lat]（10 分钟 L1 缓存，避免重复外网往返）。
     *
     * @return double[]{lng, lat}，失败返回 null
     */
    public double[] geocode(String address) {
        if (address == null || address.isBlank()) return null;
        if (hotCache != null) {
            double[] cached = hotCache.get("amap:geo:" + address.trim());
            if (cached != null) return cached;
        }
        String key = webKey();
        if (key == null) return null;
        try {
            String url = UriComponentsBuilder.fromHttpUrl(GEO_URL)
                    .queryParam("key", key)
                    .queryParam("address", address)
                    .queryParam("output", "JSON")
                    .build().toUriString();
            String body = restTemplate.getForObject(url, String.class);
            JsonNode root = objectMapper.readTree(body);
            if (!"1".equals(root.path("status").asText())) {
                log.warn("[Amap] geocode 失败 info={}", root.path("info").asText());
                return null;
            }
            JsonNode geo = root.path("geocodes").get(0);
            if (geo == null) return null;
            String[] parts = geo.path("location").asText().split(",");
            double[] res = new double[]{Double.parseDouble(parts[0]), Double.parseDouble(parts[1])};
            if (hotCache != null) hotCache.put("amap:geo:" + address.trim(), res, 600_000L);
            return res;
        } catch (Exception e) {
            log.warn("[Amap] geocode 异常 address={}: {}", address, e.getMessage());
            return null;
        }
    }

    /** 骑行路径规划结果（路线点 + 总距离米 + 预计耗时秒） */
    public record BikingPlan(List<double[]> points, int distanceMeters, int durationSeconds) {
        public boolean isEmpty() {
            return points == null || points.isEmpty();
        }
    }

    /**
     * 骑行路径规划：起终点坐标 → 有序路线点列表。
     *
     * <p>高德 v4 骑行接口返回多个 step，每个 step 的 polyline 是
     * "lng,lat;lng,lat;..." 格式，本方法解析展开成逐点列表。
     *
     * @return 路线点列表（每项 double[]{lng,lat}），失败返回空列表
     */
    public List<double[]> bikingRoute(double fromLng, double fromLat, double toLng, double toLat) {
        BikingPlan plan = bikingRouteDetail(fromLng, fromLat, toLng, toLat);
        return plan == null ? List.of() : plan.points();
    }

    /** 骑行路径规划详情（包含总里程与预计用时，5 分钟 L1 缓存），失败返回 null */
    public BikingPlan bikingRouteDetail(double fromLng, double fromLat, double toLng, double toLat) {
        String cacheKey = String.format(Locale.ROOT, "amap:bike:%.4f,%.4f->%.4f,%.4f", fromLng, fromLat, toLng, toLat);
        if (hotCache != null) {
            BikingPlan cached = hotCache.get(cacheKey);
            if (cached != null) return cached;
        }
        String key = webKey();
        if (key == null) return null;
        try {
            String origin      = fromLng + "," + fromLat;
            String destination = toLng   + "," + toLat;
            String url = UriComponentsBuilder.fromHttpUrl(BIKING_URL)
                    .queryParam("key", key)
                    .queryParam("origin", origin)
                    .queryParam("destination", destination)
                    .build().toUriString();
            String body = restTemplate.getForObject(url, String.class);
            JsonNode root = objectMapper.readTree(body);
            // v4 接口：errcode 0 表示成功
            if (root.path("errcode").asInt(-1) != 0) {
                log.warn("[Amap] bikingRoute 失败 errmsg={}", root.path("errmsg").asText());
                return null;
            }
            JsonNode firstPath = root.path("data").path("paths").path(0);
            if (firstPath == null || firstPath.isMissingNode()) return null;
            int distance = firstPath.path("distance").asInt(0);
            int duration = firstPath.path("duration").asInt(0);
            List<double[]> points = new ArrayList<>();
            JsonNode steps = firstPath.path("steps");
            if (steps == null || !steps.isArray()) return null;
            for (JsonNode step : steps) {
                String polyline = step.path("polyline").asText("");
                for (String pair : polyline.split(";")) {
                    String[] xy = pair.trim().split(",");
                    if (xy.length == 2) {
                        points.add(new double[]{Double.parseDouble(xy[0]), Double.parseDouble(xy[1])});
                    }
                }
            }
            if (points.isEmpty()) return null;
            BikingPlan plan = new BikingPlan(points, distance, duration);
            if (hotCache != null) hotCache.put(cacheKey, plan, 300_000L);
            return plan;
        } catch (Exception e) {
            log.warn("[Amap] bikingRoute 异常 from={},{} to={},{}: {}", fromLng, fromLat, toLng, toLat, e.getMessage());
            return null;
        }
    }

    private String webKey() {
        // 优先用 map.amap.web_key，兜底用旧 map.js_key（部分环境只配了一个 key）
        String key = sysConfigService.get("map.amap.web_key");
        if (key == null || key.isBlank()) {
            key = sysConfigService.get("map.js_key");
        }
        if (key == null || key.isBlank()) {
            log.warn("[Amap] Web 服务 Key 未配置（sys_config: map.amap.web_key）");
            return null;
        }
        return key;
    }
}
