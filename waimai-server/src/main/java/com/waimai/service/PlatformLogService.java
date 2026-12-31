package com.waimai.service;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.waimai.common.cache.HotCache;
import com.waimai.entity.*;
import com.waimai.mapper.*;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.task.TaskExecutor;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;
import java.util.stream.Collectors;

/**
 * 全平台日志服务：
 * - 异步旁路写入四端用户点击与操作行为，不阻塞主链路；
 * - 首次访问时若表为空，自动幂等回填历史真实流量点击、用户行为与管理员审计记录；
 * - 提供多维筛选（关键词 / 角色 / 模块 / 结果 / 日期范围）分页查询与统计汇总，支持前端一键导出 CSV。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PlatformLogService {

    private final PlatformLogMapper platformLogMapper;
    private final UserMapper userMapper;
    private final MerchantMapper merchantMapper;
    private final DishMapper dishMapper;
    private final ShopTrafficEventMapper shopTrafficEventMapper;
    private final UserBehaviorMapper userBehaviorMapper;
    private final OperationLogMapper operationLogMapper;

    @Autowired(required = false)
    @Qualifier("platformLogExecutor")
    private org.springframework.beans.factory.ObjectProvider<TaskExecutor> taskExecutorProvider;

    @Autowired(required = false)
    private org.springframework.transaction.support.TransactionTemplate transactionTemplate;

    @Autowired(required = false)
    private HotCache hotCache;

    private volatile boolean backfilled = false;

    /** 异步记录一条全平台行为日志（失败仅打告警，绝不影响主请求） */
    public void recordAsync(Long userId, String role, String module, String action,
                            String summary, String method, String path,
                            String targetType, String targetId,
                            int statusCode, long durationMs, String ip) {
        Runnable task = () -> saveEnriched(userId, role, module, action, summary,
                method, path, targetType, targetId, statusCode, durationMs, ip);
        TaskExecutor exec = taskExecutorProvider == null ? null : taskExecutorProvider.getIfAvailable();
        if (exec != null) {
            try {
                exec.execute(task);
                return;
            } catch (Exception ignored) {
                // 线程池满时降级跳过，不影响主业务
                return;
            }
        }
        task.run();
    }

    /** 同步写库并自动富化用户昵称、商户/菜品名 */
    void saveEnriched(Long userId, String role, String module, String action,
                      String summary, String method, String path,
                      String targetType, String targetId,
                      int statusCode, long durationMs, String ip) {
        try {
            String actorRole = normalizeRole(role, userId);
            String actorName = resolveActorName(userId, actorRole);
            String finalSummary = enrichSummary(summary, targetType, targetId);

            PlatformLog row = new PlatformLog();
            row.setUserId(userId);
            row.setActorName(truncate(actorName, 80));
            row.setActorRole(actorRole);
            row.setModule(truncate(module == null ? "SYSTEM" : module, 32));
            row.setAction(truncate(action == null ? "REQUEST" : action, 64));
            row.setSummary(truncate(finalSummary, 500));
            row.setMethod(truncate(method, 12));
            row.setPath(truncate(path, 200));
            row.setTargetType(truncate(targetType, 32));
            row.setTargetId(truncate(targetId, 64));
            row.setStatusCode(statusCode);
            row.setDurationMs(Math.max(0L, durationMs));
            row.setIp(truncate(normalizeIp(ip), 64));
            row.setCreatedAt(LocalDateTime.now());
            platformLogMapper.insert(row);
            if (hotCache != null) {
                hotCache.evictPrefix("plog:overview:");
            }
        } catch (Exception e) {
            log.debug("[PlatformLog] 写入跳过 action={} path={}: {}", action, path, e.getMessage());
        }
    }

    /** 管理端分页查询（支持关键词 / 角色 / 模块 / 动作 / 状态 / 日期范围） */
    public Map<String, Object> page(String keyword, String role, String module,
                                    String action, String result,
                                    String startDate, String endDate,
                                    int page, int size) {
        ensureInitialBackfill();

        int p = Math.min(Math.max(page, 1), 100_000);
        int s = Math.min(Math.max(size, 1), 500);
        long offset = (long) (p - 1) * s;

        QueryWrapper<PlatformLog> qw = new QueryWrapper<PlatformLog>()
                .eq(role != null && !role.isBlank(), "actor_role", role == null ? null : role.trim().toUpperCase())
                .eq(module != null && !module.isBlank(), "module", module == null ? null : module.trim().toUpperCase())
                .eq(action != null && !action.isBlank(), "action", action == null ? null : action.trim().toUpperCase());

        if ("SUCCESS".equalsIgnoreCase(result)) {
            qw.lt("status_code", 400);
        } else if ("FAIL".equalsIgnoreCase(result)) {
            qw.ge("status_code", 400);
        }

        if (startDate != null && !startDate.isBlank()) {
            try {
                qw.ge("created_at", LocalDate.parse(startDate.trim()).atStartOfDay());
            } catch (Exception ignored) { }
        }
        if (endDate != null && !endDate.isBlank()) {
            try {
                qw.lt("created_at", LocalDate.parse(endDate.trim()).plusDays(1).atStartOfDay());
            } catch (Exception ignored) { }
        }
        if (keyword != null && !keyword.isBlank()) {
            String kw = keyword.trim();
            qw.and(w -> w.like("actor_name", kw)
                    .or().like("summary", kw)
                    .or().like("action", kw)
                    .or().like("path", kw)
                    .or().like("target_id", kw)
                    .or().like("ip", kw));
        }

        qw.orderByDesc("created_at").orderByDesc("id");
        long total = platformLogMapper.selectCount(qw);
        List<PlatformLog> records = platformLogMapper.selectList(
                qw.last("limit " + offset + "," + s));

        // 单条条件聚合 SQL 一次拿齐总数、今日数、失败数与五角色统计（10s L1 缓存，避免高频翻页反复全表扫描）
        LocalDateTime dayStart = LocalDate.now().atStartOfDay();
        Map<String, Object> agg = hotCache != null
                ? hotCache.getOrLoad("plog:overview:" + LocalDate.now(), 10_000L,
                        () -> platformLogMapper.selectOverviewStats(dayStart))
                : platformLogMapper.selectOverviewStats(dayStart);
        long totalAll = readStatLong(agg, "totalAll");
        long todayCount = readStatLong(agg, "todayCount");
        long failCount = readStatLong(agg, "failCount");

        Map<String, Long> roleCounts = new LinkedHashMap<>();
        roleCounts.put("USER", readStatLong(agg, "userCount"));
        roleCounts.put("MERCHANT", readStatLong(agg, "merchantCount"));
        roleCounts.put("RIDER", readStatLong(agg, "riderCount"));
        roleCounts.put("ADMIN", readStatLong(agg, "adminCount"));
        roleCounts.put("GUEST", readStatLong(agg, "guestCount"));

        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("total", total);
        resp.put("records", records);
        resp.put("stats", Map.of(
                "totalAll", totalAll,
                "todayCount", todayCount,
                "failCount", failCount,
                "roleCounts", roleCounts
        ));
        return resp;
    }

    /** 首次查看且表为空时，将存量真实流量点击、用户行为与管理员审计记录幂等回填进平台日志 */
    private void ensureInitialBackfill() {
        if (backfilled) return;
        synchronized (this) {
            if (backfilled) return;
            try {
                Long existing = platformLogMapper.selectCount(null);
                if (existing != null && existing > 0) {
                    backfilled = true;
                    return;
                }
                List<PlatformLog> seed = new ArrayList<>();

                // 1) 回填最近 120 条流量点击/进店/加购/下单埋点
                List<ShopTrafficEvent> trafficList = shopTrafficEventMapper.selectList(
                        new QueryWrapper<ShopTrafficEvent>()
                                .in("event_type", "ENTER", "CART_ADD", "ORDER")
                                .orderByDesc("created_at").last("limit 120"));
                // 2) 回填最近 80 条用户行为（浏览/收藏/评价）
                List<UserBehavior> behList = userBehaviorMapper.selectList(
                        new QueryWrapper<UserBehavior>()
                                .orderByDesc("created_at").last("limit 80"));
                // 3) 回填最近 60 条管理员操作审计
                List<OperationLog> opList = operationLogMapper.selectList(
                        new QueryWrapper<OperationLog>()
                                .orderByDesc("created_at").last("limit 60"));

                Set<Long> uIds = new HashSet<>();
                Set<Long> mIds = new HashSet<>();
                Set<Long> dIds = new HashSet<>();
                trafficList.forEach(e -> {
                    if (e.getUserId() != null) uIds.add(e.getUserId());
                    if (e.getMerchantId() != null) mIds.add(e.getMerchantId());
                    if (e.getDishId() != null) dIds.add(e.getDishId());
                });
                behList.forEach(b -> {
                    if (b.getUserId() != null) uIds.add(b.getUserId());
                    if (b.getMerchantId() != null) mIds.add(b.getMerchantId());
                    if (b.getDishId() != null) dIds.add(b.getDishId());
                });
                opList.forEach(o -> {
                    if (o.getAdminId() != null) uIds.add(o.getAdminId());
                });

                Map<Long, User> uMap = uIds.isEmpty() ? Collections.emptyMap()
                        : userMapper.selectBatchIds(uIds).stream()
                        .collect(Collectors.toMap(User::getId, u -> u, (a, b) -> a));
                Map<Long, Merchant> mMap = mIds.isEmpty() ? Collections.emptyMap()
                        : merchantMapper.selectBatchIds(mIds).stream()
                        .collect(Collectors.toMap(Merchant::getId, m -> m, (a, b) -> a));
                Map<Long, Dish> dMap = dIds.isEmpty() ? Collections.emptyMap()
                        : dishMapper.selectBatchIds(dIds).stream()
                        .collect(Collectors.toMap(Dish::getId, d -> d, (a, b) -> a));

                for (ShopTrafficEvent e : trafficList) {
                    PlatformLog p = new PlatformLog();
                    User u = e.getUserId() == null ? null : uMap.get(e.getUserId());
                    Merchant m = e.getMerchantId() == null ? null : mMap.get(e.getMerchantId());
                    Dish d = e.getDishId() == null ? null : dMap.get(e.getDishId());
                    String shopName = m != null ? m.getShopName() : ("店铺#" + e.getMerchantId());
                    String srcName = sourceLabel(e.getSource());
                    p.setUserId(e.getUserId());
                    p.setActorRole(u != null && u.getRole() != null ? u.getRole().toUpperCase() : (e.getUserId() != null ? "USER" : "GUEST"));
                    p.setActorName(formatUser(u, e.getUserId()));
                    if ("ORDER".equals(e.getEventType())) {
                        p.setModule("ORDER");
                        p.setAction("CREATE_ORDER");
                        p.setSummary("经「" + srcName + "」在「" + shopName + "」提交订单"
                                + (e.getAmount() != null ? "（实付 ¥" + e.getAmount() + "）" : ""));
                        p.setMethod("POST");
                        p.setPath("/api/order");
                        p.setTargetType("ORDER");
                        p.setTargetId(e.getOrderId() == null ? null : String.valueOf(e.getOrderId()));
                    } else if ("CART_ADD".equals(e.getEventType())) {
                        p.setModule("ORDER");
                        p.setAction("ADD_CART");
                        p.setSummary("在「" + shopName + "」加购菜品"
                                + (d != null ? "「" + d.getName() + "」" : ""));
                        p.setMethod("POST");
                        p.setPath("/api/cart/add");
                        p.setTargetType("DISH");
                        p.setTargetId(e.getDishId() == null ? null : String.valueOf(e.getDishId()));
                    } else {
                        p.setModule("BROWSE");
                        p.setAction("STAR_HALL".equals(e.getSource()) ? "CLICK_STAR_HALL"
                                : "SEARCH_AD".equals(e.getSource()) ? "CLICK_AD" : "ENTER_SHOP");
                        p.setSummary("经「" + srcName + "」点击进入店铺「" + shopName + "」");
                        p.setMethod("POST");
                        p.setPath("/api/traffic/track");
                        p.setTargetType("MERCHANT");
                        p.setTargetId(e.getMerchantId() == null ? null : String.valueOf(e.getMerchantId()));
                    }
                    p.setStatusCode(200);
                    p.setDurationMs(18L);
                    p.setIp(null);
                    p.setCreatedAt(e.getCreatedAt() != null ? e.getCreatedAt() : LocalDateTime.now());
                    seed.add(p);
                }

                for (UserBehavior b : behList) {
                    if ("ORDER".equals(b.getAction()) || "CART".equals(b.getAction())) continue;
                    PlatformLog p = new PlatformLog();
                    User u = b.getUserId() == null ? null : uMap.get(b.getUserId());
                    Merchant m = b.getMerchantId() == null ? null : mMap.get(b.getMerchantId());
                    Dish d = b.getDishId() == null ? null : dMap.get(b.getDishId());
                    String shopName = m != null ? m.getShopName() : ("店铺#" + b.getMerchantId());
                    p.setUserId(b.getUserId());
                    p.setActorRole(u != null && u.getRole() != null ? u.getRole().toUpperCase() : "USER");
                    p.setActorName(formatUser(u, b.getUserId()));
                    p.setModule("REVIEW".equals(b.getAction()) ? "ORDER" : "BROWSE");
                    p.setAction("FAV".equals(b.getAction()) ? "FAVORITE"
                            : "REVIEW".equals(b.getAction()) ? "SUBMIT_REVIEW" : "VIEW_DISH");
                    p.setSummary("FAV".equals(b.getAction())
                            ? "收藏了「" + shopName + "」" + (d != null ? "的菜品「" + d.getName() + "」" : "")
                            : "REVIEW".equals(b.getAction())
                            ? "发表了对「" + shopName + "」的订单评价"
                            : "浏览了「" + shopName + "」" + (d != null ? "的「" + d.getName() + "」" : ""));
                    p.setMethod("GET");
                    p.setPath(d != null ? ("/api/merchant/dish/" + d.getId()) : ("/api/merchant/" + b.getMerchantId()));
                    p.setTargetType(d != null ? "DISH" : "MERCHANT");
                    p.setTargetId(String.valueOf(d != null ? d.getId() : b.getMerchantId()));
                    p.setStatusCode(200);
                    p.setDurationMs(15L);
                    p.setIp(null);
                    p.setCreatedAt(b.getCreatedAt() != null ? b.getCreatedAt() : LocalDateTime.now());
                    seed.add(p);
                }

                for (OperationLog o : opList) {
                    PlatformLog p = new PlatformLog();
                    User u = o.getAdminId() == null ? null : uMap.get(o.getAdminId());
                    p.setUserId(o.getAdminId());
                    p.setActorRole("ADMIN");
                    p.setActorName(u != null ? formatUser(u, o.getAdminId()) : "管理员");
                    p.setModule("ADMIN");
                    p.setAction(o.getAction());
                    p.setSummary("[管理操作] " + (o.getDetail() != null ? o.getDetail() : o.getAction()));
                    p.setMethod("PUT");
                    p.setPath("/api/admin/" + (o.getTargetType() == null ? "" : o.getTargetType().toLowerCase()));
                    p.setTargetType(o.getTargetType());
                    p.setTargetId(o.getTargetId() == null ? null : String.valueOf(o.getTargetId()));
                    p.setStatusCode(200);
                    p.setDurationMs(22L);
                    p.setIp(o.getIp() != null && !o.getIp().isBlank() ? normalizeIp(o.getIp()) : null);
                    p.setCreatedAt(o.getCreatedAt() != null ? o.getCreatedAt() : LocalDateTime.now());
                    seed.add(p);
                }

                seed.sort(Comparator.comparing(PlatformLog::getCreatedAt, Comparator.nullsLast(Comparator.naturalOrder())));
                if (transactionTemplate != null) {
                    transactionTemplate.executeWithoutResult(status -> {
                        for (PlatformLog row : seed) {
                            platformLogMapper.insert(row);
                        }
                    });
                } else {
                    for (PlatformLog row : seed) {
                        platformLogMapper.insert(row);
                    }
                }
                backfilled = true;
                log.info("[PlatformLog] 首次初始化回填完成，共 {} 条历史行为轨迹", seed.size());
            } catch (Exception e) {
                log.warn("[PlatformLog] 初始回填跳过: {}", e.getMessage());
                backfilled = true;
            }
        }
    }

    private String normalizeRole(String role, Long userId) {
        if (role != null && !role.isBlank()) return role.trim().toUpperCase();
        if (userId != null) {
            User u = userMapper.selectById(userId);
            if (u != null && u.getRole() != null && !u.getRole().isBlank()) {
                return u.getRole().trim().toUpperCase();
            }
            return "USER";
        }
        return "GUEST";
    }

    private String resolveActorName(Long userId, String role) {
        if (userId == null) return "匿名访客";
        User u = userMapper.selectById(userId);
        return formatUser(u, userId);
    }

    private String formatUser(User u, Long userId) {
        if (u == null) return userId == null ? "匿名访客" : ("用户#" + userId);
        String nick = (u.getNickname() == null || u.getNickname().isBlank()) ? ("用户#" + u.getId()) : u.getNickname();
        String phone = maskPhone(u.getPhone());
        return (phone != null && !phone.isBlank()) ? (nick + " (" + phone + ")") : nick;
    }

    /** 手机号中间星号脱敏（自动剥离空格、连字符与 +86 前缀），避免日志表与 CSV 导出暴露完整明文手机号 */
    public static String maskPhone(String raw) {
        if (raw == null || raw.isBlank()) return null;
        String clean = raw.replaceAll("[\\s-]+", "").replaceFirst("^\\+?86", "");
        if (clean.length() >= 11) {
            return clean.substring(0, 3) + "****" + clean.substring(clean.length() - 4);
        }
        if (clean.length() >= 7) {
            int mid = Math.max(2, clean.length() - 5);
            return clean.substring(0, 3) + "*".repeat(mid) + clean.substring(clean.length() - 2);
        }
        if (clean.length() >= 3) {
            return clean.charAt(0) + "*".repeat(clean.length() - 2) + clean.charAt(clean.length() - 1);
        }
        return "***";
    }

    private long readStatLong(Map<String, Object> agg, String key) {
        if (agg == null || agg.isEmpty()) return 0L;
        Object v = agg.get(key);
        if (v == null) v = agg.get(key.toLowerCase(Locale.ROOT));
        if (v == null) v = agg.get(key.toUpperCase(Locale.ROOT));
        if (v instanceof Number n) return n.longValue();
        if (v instanceof String s) {
            try { return Long.parseLong(s.trim()); } catch (NumberFormatException ignored) { return 0L; }
        }
        return 0L;
    }

    private String enrichSummary(String summary, String targetType, String targetId) {
        String base = summary == null ? "" : summary;
        if (targetId == null || targetId.isBlank()) return base;
        try {
            if ("MERCHANT".equals(targetType) && base.contains("#" + targetId)) {
                Merchant m = merchantMapper.selectById(Long.parseLong(targetId));
                if (m != null && m.getShopName() != null) {
                    return base.replace("#" + targetId, "「" + m.getShopName() + "」");
                }
            } else if ("DISH".equals(targetType) && base.contains("#" + targetId)) {
                Dish d = dishMapper.selectById(Long.parseLong(targetId));
                if (d != null && d.getName() != null) {
                    return base.replace("#" + targetId, "「" + d.getName() + "」");
                }
            }
        } catch (Exception ignored) { }
        return base;
    }

    private String sourceLabel(String src) {
        if (src == null) return "直接访问";
        return switch (src.toUpperCase()) {
            case "HOME_HALL" -> "首页大厅";
            case "STAR_HALL" -> "本周星选";
            case "SEARCH" -> "关键词搜索";
            case "SEARCH_AD" -> "搜索竞价广告";
            case "RECOMMEND" -> "AI 推荐";
            case "AI_CHAT" -> "AI 客服卡片";
            default -> "直接访问";
        };
    }

    private String normalizeIp(String raw) {
        if (raw == null || raw.isBlank()) return null;
        String ip = raw.trim();
        if ("0:0:0:0:0:0:0:1".equals(ip) || "::1".equals(ip)) return "127.0.0.1";
        if (ip.startsWith("::ffff:")) return ip.substring(7);
        return ip;
    }

    private String truncate(String s, int max) {
        if (s == null) return null;
        return s.length() <= max ? s : s.substring(0, max);
    }
}
