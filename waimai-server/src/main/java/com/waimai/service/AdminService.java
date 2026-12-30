package com.waimai.service;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.waimai.common.exception.BizException;
import com.waimai.common.util.JsonUtil;
import com.waimai.entity.*;
import com.waimai.mapper.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;
import java.util.stream.Collectors;

/**
 * 管理端：用户/商户/骑手审核、全量订单、退款、评价治理、竞价审核、数据大屏。
 */
@Service
@RequiredArgsConstructor
public class AdminService {

    private final UserMapper userMapper;
    private final MerchantMapper merchantMapper;
    private final RiderMapper riderMapper;
    private final RiderLocationMapper riderLocationMapper;
    private final OrdersMapper ordersMapper;
    private final OrderItemMapper orderItemMapper;
    private final OrderStatusLogMapper orderStatusLogMapper;
    private final ReviewMapper reviewMapper;
    private final BidCampaignMapper bidCampaignMapper;
    private final AddressMapper addressMapper;
    private final FavoriteMapper favoriteMapper;
    private final DishFavoriteMapper dishFavoriteMapper;
    private final DishMapper dishMapper;
    private final ShopTrafficEventMapper shopTrafficEventMapper;
    private final OrderService orderService;
    private final PricingService pricingService;
    private final RecommendLogMapper recommendLogMapper;
    /** 管理端关键操作留痕（审核/退款/封禁/删评/竞价审核） */
    private final OperationLogService operationLogService;
    private final TokenBlacklistService tokenBlacklistService;

    private static int clampPage(int page) {
        return Math.min(Math.max(page, 1), 100_000);
    }

    private static int clampSize(int size) {
        return Math.min(Math.max(size, 1), 1000);
    }

    /** 计入收入统计的订单状态：已支付且未被退款/取消 */
    private static final List<String> SETTLED_STATUS =
            List.of("PAID", "ACCEPTED", "WAITING_PICKUP", "DELIVERING", "DELIVERED");

    /* ---------- 商户 ---------- */

    public Map<String, Object> merchants(Integer auditStatus, Integer openStatus, String keyword, String sort, int page, int size) {
        String kw = keyword == null ? "" : keyword.trim();
        QueryWrapper<Merchant> qw = new QueryWrapper<Merchant>()
                .eq(auditStatus != null, "audit_status", auditStatus)
                .eq(openStatus != null, "open_status", openStatus)
                .and(!kw.isEmpty(), w -> w
                        .like("shop_name", kw).or().like("phone", kw).or().like("address", kw));
        if ("rating".equals(sort)) {
            qw.orderByDesc("rating").orderByDesc("monthly_sales");
        } else if ("sales".equals(sort)) {
            qw.orderByDesc("monthly_sales").orderByDesc("rating");
        } else {
            qw.orderByDesc("created_at");
        }
        long total = merchantMapper.selectCount(qw);
        int p = clampPage(page), s = Math.min(clampSize(size), 100);
        long offset = (long) (p - 1) * s;
        List<Merchant> list = merchantMapper.selectList(qw.last("limit " + offset + "," + s));
        return Map.of("total", total, "records", list);
    }

    public void auditMerchant(Long id, boolean pass, String remark) {
        Merchant m = merchantMapper.selectById(id);
        if (m == null) throw new BizException("商户不存在");
        m.setAuditStatus(pass ? 1 : 2);
        m.setAuditRemark(remark);
        if (!pass) {
            m.setOpenStatus(0);
        }
        merchantMapper.updateById(m);
        if (!pass && m.getUserId() != null) {
            tokenBlacklistService.revokeUserImmediately(m.getUserId());
            com.waimai.websocket.WaimaiWsHandler.kickUser(m.getUserId(), "商户资质已被驳回，已强制退出登录");
        }
        operationLogService.record("AUDIT_MERCHANT", "MERCHANT", id,
                (pass ? "审核通过" : "审核驳回")
                        + (remark == null || remark.isBlank() ? "" : "：" + remark));
    }

    /* ---------- 骑手 ---------- */

    public Map<String, Object> riders(Integer auditStatus, Integer workStatus, String city, String keyword, int page, int size) {
        String kw = keyword == null ? "" : keyword.trim().toLowerCase();
        String cityFilter = city == null ? "" : city.trim();
        QueryWrapper<Rider> qw = new QueryWrapper<Rider>()
                .eq(auditStatus != null, "audit_status", auditStatus)
                .eq(workStatus != null, "work_status", workStatus)
                .orderByDesc("created_at");
        List<Rider> allRiders = riderMapper.selectList(qw);

        Set<Long> riderIds = allRiders.stream().map(Rider::getId).collect(Collectors.toSet());
        Set<Long> userIds = allRiders.stream().map(Rider::getUserId).filter(Objects::nonNull).collect(Collectors.toSet());
        List<Orders> allRiderOrders = riderIds.isEmpty() ? Collections.emptyList()
                : ordersMapper.selectList(new QueryWrapper<Orders>().in("rider_id", riderIds).orderByDesc("created_at"));
        Map<Long, List<Orders>> ordersByRider = allRiderOrders.stream().collect(Collectors.groupingBy(Orders::getRiderId));

        Set<Long> merchantIds = allRiderOrders.stream().map(Orders::getMerchantId).filter(Objects::nonNull).collect(Collectors.toSet());
        Map<Long, Merchant> merchantMap = merchantIds.isEmpty() ? Collections.emptyMap()
                : merchantMapper.selectBatchIds(merchantIds).stream()
                .collect(Collectors.toMap(Merchant::getId, m -> m, (a, b) -> a));

        Map<Long, User> userMap = userIds.isEmpty() ? Collections.emptyMap()
                : userMapper.selectBatchIds(userIds).stream()
                .collect(Collectors.toMap(User::getId, u -> u, (a, b) -> a));

        Map<Long, RiderLocation> latestLocMap = new HashMap<>();
        if (!riderIds.isEmpty()) {
            List<RiderLocation> locs = riderLocationMapper.selectList(new QueryWrapper<RiderLocation>()
                    .in("rider_id", riderIds).orderByDesc("created_at"));
            for (RiderLocation loc : locs) {
                latestLocMap.putIfAbsent(loc.getRiderId(), loc);
            }
        }

        Set<String> citySet = new LinkedHashSet<>();
        List<Map<String, Object>> filtered = new ArrayList<>();
        for (Rider r : allRiders) {
            List<Orders> rOrders = ordersByRider.getOrDefault(r.getId(), Collections.emptyList());
            RiderLocation latestLoc = latestLocMap.get(r.getId());
            Map<String, Object> area = inferRiderRegion(rOrders, merchantMap, latestLoc);
            String rCity = String.valueOf(area.getOrDefault("city", ""));
            String serviceArea = String.valueOf(area.getOrDefault("serviceArea", "暂未接单"));
            if (!rCity.isBlank()) citySet.add(rCity);

            if (!cityFilter.isEmpty() && !cityFilter.equals(rCity)) continue;
            if (!kw.isEmpty()) {
                String nameStr = r.getRealName() == null ? "" : r.getRealName().toLowerCase();
                String phoneStr = r.getPhone() == null ? "" : r.getPhone().toLowerCase();
                String areaStr = serviceArea.toLowerCase();
                if (!nameStr.contains(kw) && !phoneStr.contains(kw) && !areaStr.contains(kw)) continue;
            }

            long delivered = 0;
            long todayDelivered = 0;
            long active = 0;
            BigDecimal income = BigDecimal.ZERO;
            BigDecimal totalKm = BigDecimal.ZERO;
            long durationSumMin = 0;
            long durationCnt = 0;
            LocalDateTime todayStart = LocalDate.now().atStartOfDay();
            LocalDateTime lastActiveAt = latestLoc != null ? latestLoc.getCreatedAt() : null;

            for (Orders o : rOrders) {
                LocalDateTime ot = o.getDeliveredTime() != null ? o.getDeliveredTime() : o.getCreatedAt();
                if (ot != null && (lastActiveAt == null || ot.isAfter(lastActiveAt))) lastActiveAt = ot;
                if ("DELIVERED".equals(o.getStatus())) {
                    delivered++;
                    if (o.getDeliveredTime() != null && !o.getDeliveredTime().isBefore(todayStart)) {
                        todayDelivered++;
                    }
                    if (o.getRiderIncome() != null) income = income.add(o.getRiderIncome());
                    if (o.getDistanceKm() != null) totalKm = totalKm.add(o.getDistanceKm());
                    Long mins = deliveryDurationMinutes(o);
                    if (mins != null) {
                        durationSumMin += mins;
                        durationCnt++;
                    }
                } else if ("ACCEPTED".equals(o.getStatus()) || "WAITING_PICKUP".equals(o.getStatus()) || "DELIVERING".equals(o.getStatus())) {
                    active++;
                }
            }
            User u = userMap.get(r.getUserId());
            Map<String, Object> vo = new LinkedHashMap<>();
            vo.put("id", r.getId());
            vo.put("userId", r.getUserId());
            vo.put("realName", r.getRealName());
            vo.put("phone", r.getPhone());
            vo.put("city", rCity);
            vo.put("district", area.get("district"));
            vo.put("serviceArea", serviceArea);
            vo.put("auditStatus", r.getAuditStatus());
            vo.put("workStatus", r.getWorkStatus());
            vo.put("todayOrders", todayDelivered);
            vo.put("activeOrders", active);
            vo.put("totalDelivered", delivered);
            vo.put("totalOrders", rOrders.size());
            vo.put("totalDistanceKm", totalKm.setScale(1, RoundingMode.HALF_UP));
            vo.put("avgDeliveryMinutes", durationCnt > 0 ? Math.round((double) durationSumMin / durationCnt) : null);
            vo.put("totalIncome", income.setScale(2, RoundingMode.HALF_UP));
            vo.put("accountStatus", u != null ? u.getStatus() : 1);
            vo.put("lastActiveAt", lastActiveAt);
            vo.put("createdAt", r.getCreatedAt());
            filtered.add(vo);
        }

        int safePage = clampPage(page);
        int safeSize = clampSize(size);
        int from = Math.min((safePage - 1) * safeSize, filtered.size());
        int to = Math.min(from + safeSize, filtered.size());
        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("total", filtered.size());
        resp.put("records", filtered.subList(from, to));
        resp.put("cityOptions", new ArrayList<>(citySet));
        return resp;
    }

    /** 骑手详情：完整档案、接单城市与常驻片区、履约 KPI、常跑商户与最近 30 笔配送单 */
    public Map<String, Object> riderDetail(Long riderId) {
        Rider r = riderMapper.selectById(riderId);
        if (r == null) throw new BizException("骑手不存在");
        User u = r.getUserId() == null ? null : userMapper.selectById(r.getUserId());

        List<Orders> allOrders = ordersMapper.selectList(new QueryWrapper<Orders>()
                .eq("rider_id", riderId).orderByDesc("created_at"));
        RiderLocation latestLoc = riderLocationMapper.selectOne(new QueryWrapper<RiderLocation>()
                .eq("rider_id", riderId).orderByDesc("created_at").last("limit 1"));

        Set<Long> allMerchantIds = allOrders.stream().map(Orders::getMerchantId).filter(Objects::nonNull).collect(Collectors.toSet());
        Map<Long, Merchant> mMap = allMerchantIds.isEmpty() ? Collections.emptyMap()
                : merchantMapper.selectBatchIds(allMerchantIds).stream()
                .collect(Collectors.toMap(Merchant::getId, m -> m, (a, b) -> a));

        Map<String, Object> area = inferRiderRegion(allOrders, mMap, latestLoc);

        long delivered = 0;
        long active = 0;
        long cancelled = 0;
        BigDecimal totalIncome = BigDecimal.ZERO;
        BigDecimal totalKm = BigDecimal.ZERO;
        long durationSumMin = 0;
        long durationCnt = 0;
        LocalDateTime lastActiveAt = latestLoc != null ? latestLoc.getCreatedAt() : null;

        Map<Long, long[]> merchantOrderStats = new HashMap<>(); // merchantId -> [count, incomeCents]
        for (Orders o : allOrders) {
            LocalDateTime ot = o.getDeliveredTime() != null ? o.getDeliveredTime() : o.getCreatedAt();
            if (ot != null && (lastActiveAt == null || ot.isAfter(lastActiveAt))) lastActiveAt = ot;
            if ("DELIVERED".equals(o.getStatus())) {
                delivered++;
                if (o.getRiderIncome() != null) totalIncome = totalIncome.add(o.getRiderIncome());
                if (o.getDistanceKm() != null) totalKm = totalKm.add(o.getDistanceKm());
                Long mins = deliveryDurationMinutes(o);
                if (mins != null) {
                    durationSumMin += mins;
                    durationCnt++;
                }
            } else if ("ACCEPTED".equals(o.getStatus()) || "WAITING_PICKUP".equals(o.getStatus()) || "DELIVERING".equals(o.getStatus())) {
                active++;
            } else if ("CANCELLED".equals(o.getStatus()) || "REFUNDED".equals(o.getStatus())) {
                cancelled++;
            }
            if (o.getMerchantId() != null) {
                long[] st = merchantOrderStats.computeIfAbsent(o.getMerchantId(), k -> new long[2]);
                st[0]++;
                if ("DELIVERED".equals(o.getStatus()) && o.getRiderIncome() != null) {
                    st[1] += o.getRiderIncome().multiply(BigDecimal.valueOf(100)).longValue();
                }
            }
        }

        List<Map<String, Object>> topMerchants = merchantOrderStats.entrySet().stream()
                .sorted((a, b) -> Long.compare(b.getValue()[0], a.getValue()[0]))
                .limit(5)
                .map(e -> {
                    Merchant m = mMap.get(e.getKey());
                    Map<String, Object> item = new LinkedHashMap<>();
                    item.put("merchantId", e.getKey());
                    item.put("shopName", m != null ? m.getShopName() : ("商家#" + e.getKey()));
                    item.put("address", m != null ? m.getAddress() : "");
                    item.put("orderCount", e.getValue()[0]);
                    item.put("totalIncome", BigDecimal.valueOf(e.getValue()[1]).divide(BigDecimal.valueOf(100), 2, RoundingMode.HALF_UP));
                    return item;
                }).toList();

        List<Orders> recent = allOrders.size() > 30 ? allOrders.subList(0, 30) : allOrders;
        Set<Long> uIds = recent.stream().map(Orders::getUserId).filter(Objects::nonNull).collect(Collectors.toSet());
        Map<Long, User> buyerMap = uIds.isEmpty() ? Collections.emptyMap()
                : userMapper.selectBatchIds(uIds).stream()
                .collect(Collectors.toMap(User::getId, x -> x, (a, b) -> a));

        List<Map<String, Object>> recentOrders = new ArrayList<>(recent.size());
        for (Orders o : recent) {
            Merchant m = mMap.get(o.getMerchantId());
            User buyer = buyerMap.get(o.getUserId());
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", o.getId());
            row.put("orderNo", o.getOrderNo());
            row.put("merchantId", o.getMerchantId());
            row.put("shopName", m != null ? m.getShopName() : ("商家#" + o.getMerchantId()));
            row.put("merchantAddress", m != null ? m.getAddress() : "");
            row.put("userNickname", buyer != null ? buyer.getNickname() : ("用户#" + o.getUserId()));
            row.put("addressText", addressTextOf(o.getAddressSnapshot()));
            row.put("distanceKm", o.getDistanceKm());
            row.put("deliveryFee", o.getDeliveryFee());
            row.put("riderIncome", o.getRiderIncome());
            row.put("deliveryMinutes", deliveryDurationMinutes(o));
            row.put("status", o.getStatus());
            row.put("createdAt", o.getCreatedAt());
            row.put("pickupTime", o.getPickupTime());
            row.put("deliveredTime", o.getDeliveredTime());
            recentOrders.add(row);
        }

        LocalDateTime todayStart = LocalDate.now().atStartOfDay();
        long todayDelivered = allOrders.stream()
                .filter(o -> "DELIVERED".equals(o.getStatus())
                        && o.getDeliveredTime() != null && !o.getDeliveredTime().isBefore(todayStart))
                .count();

        Map<String, Object> riderInfo = new LinkedHashMap<>();
        riderInfo.put("id", r.getId());
        riderInfo.put("userId", r.getUserId());
        riderInfo.put("realName", r.getRealName());
        riderInfo.put("phone", r.getPhone());
        riderInfo.put("avatar", u != null ? u.getAvatar() : null);
        riderInfo.put("city", area.get("city"));
        riderInfo.put("district", area.get("district"));
        riderInfo.put("serviceArea", area.get("serviceArea"));
        riderInfo.put("activeCities", area.get("activeCities"));
        riderInfo.put("auditStatus", r.getAuditStatus());
        riderInfo.put("workStatus", r.getWorkStatus());
        riderInfo.put("todayOrders", todayDelivered);
        riderInfo.put("accountStatus", u != null ? u.getStatus() : 1);
        riderInfo.put("lastActiveAt", lastActiveAt);
        riderInfo.put("createdAt", r.getCreatedAt());
        if (latestLoc != null) {
            Map<String, Object> locVo = new LinkedHashMap<>();
            locVo.put("lng", latestLoc.getLng());
            locVo.put("lat", latestLoc.getLat());
            locVo.put("updatedAt", latestLoc.getCreatedAt());
            riderInfo.put("latestLocation", locVo);
        }

        long settledBase = delivered + cancelled;
        double completionRate = settledBase > 0 ? Math.round((delivered * 1000.0) / settledBase) / 10.0 : 100.0;
        BigDecimal avgIncome = delivered > 0
                ? totalIncome.divide(BigDecimal.valueOf(delivered), 2, RoundingMode.HALF_UP)
                : BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);
        BigDecimal avgKm = delivered > 0
                ? totalKm.divide(BigDecimal.valueOf(delivered), 2, RoundingMode.HALF_UP)
                : BigDecimal.ZERO.setScale(1, RoundingMode.HALF_UP);

        Map<String, Object> stats = new LinkedHashMap<>();
        stats.put("totalOrders", allOrders.size());
        stats.put("totalDelivered", delivered);
        stats.put("activeOrders", active);
        stats.put("cancelledOrders", cancelled);
        stats.put("todayOrders", todayDelivered);
        stats.put("totalIncome", totalIncome.setScale(2, RoundingMode.HALF_UP));
        stats.put("avgIncomePerOrder", avgIncome);
        stats.put("totalDistanceKm", totalKm.setScale(1, RoundingMode.HALF_UP));
        stats.put("avgDistanceKm", avgKm);
        stats.put("avgDeliveryMinutes", durationCnt > 0 ? Math.round((double) durationSumMin / durationCnt) : null);
        stats.put("completionRate", completionRate);

        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("rider", riderInfo);
        resp.put("stats", stats);
        resp.put("topMerchants", topMerchants);
        resp.put("recentOrders", recentOrders);
        return resp;
    }

    private Long deliveryDurationMinutes(Orders o) {
        if (o == null || o.getDeliveredTime() == null) return null;
        LocalDateTime start = o.getPickupTime() != null ? o.getPickupTime()
                : (o.getAcceptTime() != null ? o.getAcceptTime() : o.getCreatedAt());
        if (start == null || o.getDeliveredTime().isBefore(start)) return null;
        long mins = java.time.Duration.between(start, o.getDeliveredTime()).toMinutes();
        return mins <= 0 ? 1L : Math.min(mins, 360L);
    }

    /** 结合骑手历史配送地址、取餐商户地址及最近上报定位，推导常驻接单城市与片区 */
    private Map<String, Object> inferRiderRegion(List<Orders> orders, Map<Long, Merchant> mMap, RiderLocation latestLoc) {
        Map<String, Integer> cityCounter = new LinkedHashMap<>();
        Map<String, Integer> districtCounter = new LinkedHashMap<>();
        java.util.regex.Pattern cityPat = java.util.regex.Pattern.compile("([\\u4e00-\\u9fa5]{2,5}市)");
        java.util.regex.Pattern distPat = java.util.regex.Pattern.compile("市([\\u4e00-\\u9fa5]{2,5}[区县])");

        for (Orders o : orders) {
            String addr = addressTextOf(o.getAddressSnapshot());
            if ((addr == null || addr.isBlank()) && o.getMerchantId() != null) {
                Merchant m = mMap.get(o.getMerchantId());
                if (m != null) addr = m.getAddress();
            }
            if (addr == null || addr.isBlank()) continue;
            java.util.regex.Matcher cm = cityPat.matcher(addr);
            if (cm.find()) {
                cityCounter.merge(cm.group(1), 1, Integer::sum);
            }
            java.util.regex.Matcher dm = distPat.matcher(addr);
            if (dm.find()) {
                districtCounter.merge(dm.group(1), 1, Integer::sum);
            }
        }

        String mainCity = cityCounter.entrySet().stream()
                .max(Map.Entry.comparingByValue()).map(Map.Entry::getKey).orElse("");
        String mainDistrict = districtCounter.entrySet().stream()
                .max(Map.Entry.comparingByValue()).map(Map.Entry::getKey).orElse("");

        if (mainCity.isBlank() && latestLoc != null && latestLoc.getLng() != null && latestLoc.getLat() != null) {
            double lng = latestLoc.getLng().doubleValue();
            double lat = latestLoc.getLat().doubleValue();
            if (lng >= 112.9 && lng <= 114.0 && lat >= 22.5 && lat <= 23.6) mainCity = "广州市";
            else if (lng >= 113.7 && lng <= 114.6 && lat >= 22.4 && lat <= 22.9) mainCity = "深圳市";
            else if (lng >= 115.7 && lng <= 117.4 && lat >= 39.4 && lat <= 41.1) mainCity = "北京市";
            else if (lng >= 120.8 && lng <= 122.2 && lat >= 30.6 && lat <= 31.9) mainCity = "上海市";
            else if (lng >= 111.5 && lng <= 112.4 && lat >= 21.4 && lat <= 22.3) mainCity = "阳江市";
        }

        String serviceArea = mainCity.isBlank()
                ? "暂未接单"
                : (mainDistrict.isBlank() ? mainCity : (mainCity + " · " + mainDistrict));

        List<Map<String, Object>> activeCities = cityCounter.entrySet().stream()
                .sorted((a, b) -> Integer.compare(b.getValue(), a.getValue()))
                .map(e -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("city", e.getKey());
                    m.put("orders", e.getValue());
                    return m;
                }).toList();

        Map<String, Object> res = new LinkedHashMap<>();
        res.put("city", mainCity);
        res.put("district", mainDistrict);
        res.put("serviceArea", serviceArea);
        res.put("activeCities", activeCities);
        return res;
    }

    public void auditRider(Long id, boolean pass) {
        auditRider(id, pass, null);
    }

    public void auditRider(Long id, boolean pass, String remark) {
        Rider r = riderMapper.selectById(id);
        if (r == null) throw new BizException("骑手不存在");
        r.setAuditStatus(pass ? 1 : 2);
        if (!pass) {
            r.setWorkStatus(0); // 驳回资质时强制切回休息态
        }
        riderMapper.updateById(r);
        String cleanRemark = (remark == null || remark.isBlank()) ? null : remark.trim();
        if (!pass && r.getUserId() != null) {
            tokenBlacklistService.revokeUserImmediately(r.getUserId());
            String kickMsg = cleanRemark != null
                    ? ("骑手资质已被驳回（" + cleanRemark + "），已强制退出登录")
                    : "骑手资质已被驳回，已强制退出登录";
            com.waimai.websocket.WaimaiWsHandler.kickUser(r.getUserId(), kickMsg);
        }
        String detail = pass ? "审核通过" : ("审核驳回" + (cleanRemark != null ? "：" + cleanRemark : ""));
        operationLogService.record("AUDIT_RIDER", "RIDER", id, detail);
    }

    /* ---------- 用户 ---------- */

    public Map<String, Object> users(String role, String keyword, Integer status, String orderFilter, String sort, int page, int size) {
        String kw = keyword == null ? "" : keyword.trim();
        QueryWrapper<User> qw = new QueryWrapper<User>()
                .eq(role != null && !role.isBlank(), "role", role)
                .eq(status != null, "status", status)
                .and(!kw.isEmpty(), w -> {
                    w.like("nickname", kw).or().like("phone", kw);
                    if (kw.matches("^\\d+$")) w.or().eq("id", Long.valueOf(kw));
                })
                .orderByDesc("created_at");
        List<User> matched = userMapper.selectList(qw);

        // 批量聚合每位用户的有效订单数、累计消费与最近下单时间
        Set<Long> userIds = matched.stream().map(User::getId).collect(Collectors.toSet());
        Map<Long, List<Orders>> ordersByUser = userIds.isEmpty() ? Collections.emptyMap()
                : ordersMapper.selectList(new QueryWrapper<Orders>()
                        .in("user_id", userIds)
                        .orderByDesc("created_at"))
                .stream().collect(Collectors.groupingBy(Orders::getUserId));

        List<Map<String, Object>> allRows = new ArrayList<>(matched.size());
        for (User u : matched) {
            List<Orders> uOrders = ordersByUser.getOrDefault(u.getId(), Collections.emptyList());
            long validCount = 0;
            BigDecimal totalSpent = BigDecimal.ZERO;
            LocalDateTime lastOrderAt = null;
            for (Orders o : uOrders) {
                if (lastOrderAt == null && o.getCreatedAt() != null) lastOrderAt = o.getCreatedAt();
                if (SETTLED_STATUS.contains(o.getStatus())) {
                    validCount++;
                    if (o.getPayAmount() != null) totalSpent = totalSpent.add(o.getPayAmount());
                }
            }
            if ("ordered".equals(orderFilter) && validCount == 0) continue;
            if ("unordered".equals(orderFilter) && validCount > 0) continue;

            Map<String, Object> vo = new LinkedHashMap<>();
            vo.put("id", u.getId());
            vo.put("nickname", u.getNickname());
            vo.put("phone", u.getPhone());
            vo.put("avatar", u.getAvatar());
            vo.put("role", u.getRole());
            vo.put("status", u.getStatus());
            vo.put("createdAt", u.getCreatedAt());
            vo.put("orderCount", uOrders.size());
            vo.put("validOrderCount", validCount);
            vo.put("totalSpent", totalSpent.setScale(2, RoundingMode.HALF_UP));
            vo.put("lastOrderAt", lastOrderAt);
            allRows.add(vo);
        }

        if ("spent".equals(sort)) {
            allRows.sort((a, b) -> ((BigDecimal) b.get("totalSpent")).compareTo((BigDecimal) a.get("totalSpent")));
        } else if ("orders".equals(sort)) {
            allRows.sort((a, b) -> Long.compare(((Number) b.get("validOrderCount")).longValue(), ((Number) a.get("validOrderCount")).longValue()));
        }

        int safePage = Math.max(1, page);
        int safeSize = Math.min(Math.max(1, size), 100);
        int total = allRows.size();
        int from = Math.min((safePage - 1) * safeSize, total);
        int to = Math.min(from + safeSize, total);
        return Map.of("total", total, "records", allRows.subList(from, to));
    }

    /** 用户详情：基础资料 + 消费统计 + 收货地址 + 收藏店铺 + 最近 15 笔点单记录 */
    public Map<String, Object> userDetail(Long userId) {
        User u = userMapper.selectById(userId);
        if (u == null) throw new BizException("用户不存在");

        List<Orders> allOrders = ordersMapper.selectList(new QueryWrapper<Orders>()
                .eq("user_id", userId).orderByDesc("created_at"));

        long validCount = 0;
        long cancelCount = 0;
        BigDecimal totalSpent = BigDecimal.ZERO;
        for (Orders o : allOrders) {
            if (SETTLED_STATUS.contains(o.getStatus())) {
                validCount++;
                if (o.getPayAmount() != null) totalSpent = totalSpent.add(o.getPayAmount());
            } else if ("CANCELLED".equals(o.getStatus()) || "REFUNDED".equals(o.getStatus())) {
                cancelCount++;
            }
        }
        BigDecimal avgOrder = validCount > 0
                ? totalSpent.divide(BigDecimal.valueOf(validCount), 2, RoundingMode.HALF_UP)
                : BigDecimal.ZERO;

        List<Address> addresses = addressMapper.selectList(new QueryWrapper<Address>()
                .eq("user_id", userId).orderByDesc("is_default").orderByDesc("created_at"));
        List<Favorite> shopFavs = favoriteMapper.selectList(new QueryWrapper<Favorite>()
                .eq("user_id", userId).orderByDesc("created_at"));
        long dishFavCount = dishFavoriteMapper.selectCount(new QueryWrapper<DishFavorite>().eq("user_id", userId));
        long reviewCount = reviewMapper.selectCount(new QueryWrapper<Review>().eq("user_id", userId));

        List<Orders> recent = allOrders.size() > 15 ? allOrders.subList(0, 15) : allOrders;
        Set<Long> mIds = new HashSet<>();
        recent.forEach(o -> { if (o.getMerchantId() != null) mIds.add(o.getMerchantId()); });
        shopFavs.forEach(f -> { if (f.getMerchantId() != null) mIds.add(f.getMerchantId()); });
        Map<Long, Merchant> mMap = mIds.isEmpty() ? Collections.emptyMap()
                : merchantMapper.selectBatchIds(mIds).stream()
                .collect(Collectors.toMap(Merchant::getId, m -> m, (a, b) -> a));

        Map<Long, String> itemSummaryMap = buildOrderItemsSummary(recent);
        List<Map<String, Object>> recentOrders = new ArrayList<>(recent.size());
        for (Orders o : recent) {
            Merchant m = mMap.get(o.getMerchantId());
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", o.getId());
            row.put("orderNo", o.getOrderNo());
            row.put("merchantId", o.getMerchantId());
            row.put("shopName", m != null ? m.getShopName() : ("商家#" + o.getMerchantId()));
            row.put("itemsSummary", itemSummaryMap.getOrDefault(o.getId(), "—"));
            row.put("payAmount", o.getPayAmount());
            row.put("status", o.getStatus());
            row.put("addressText", addressTextOf(o.getAddressSnapshot()));
            row.put("createdAt", o.getCreatedAt());
            recentOrders.add(row);
        }

        List<Map<String, Object>> favoriteMerchants = new ArrayList<>();
        for (Favorite f : shopFavs) {
            Merchant m = mMap.get(f.getMerchantId());
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("merchantId", f.getMerchantId());
            row.put("shopName", m != null ? m.getShopName() : ("商家#" + f.getMerchantId()));
            row.put("rating", m != null ? m.getRating() : null);
            row.put("createdAt", f.getCreatedAt());
            favoriteMerchants.add(row);
        }

        Map<String, Object> userInfo = new LinkedHashMap<>();
        userInfo.put("id", u.getId());
        userInfo.put("nickname", u.getNickname());
        userInfo.put("phone", u.getPhone());
        userInfo.put("avatar", u.getAvatar());
        userInfo.put("role", u.getRole());
        userInfo.put("status", u.getStatus());
        userInfo.put("createdAt", u.getCreatedAt());

        Map<String, Object> stats = new LinkedHashMap<>();
        stats.put("totalOrders", allOrders.size());
        stats.put("validOrders", validCount);
        stats.put("cancelledOrders", cancelCount);
        stats.put("totalSpent", totalSpent.setScale(2, RoundingMode.HALF_UP));
        stats.put("avgOrderAmount", avgOrder);
        stats.put("addressCount", addresses.size());
        stats.put("favoriteShopCount", shopFavs.size());
        stats.put("favoriteDishCount", dishFavCount);
        stats.put("reviewCount", reviewCount);
        stats.put("lastOrderAt", allOrders.isEmpty() ? null : allOrders.get(0).getCreatedAt());

        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("user", userInfo);
        resp.put("stats", stats);
        resp.put("addresses", addresses);
        resp.put("recentOrders", recentOrders);
        resp.put("favoriteMerchants", favoriteMerchants);
        return resp;
    }

    /** 商户详情：店铺资料 + 经营/7日流量统计 + 招牌菜品 + 最近 15 笔订单 + 最近评价 */
    public Map<String, Object> merchantDetail(Long merchantId) {
        Merchant m = merchantMapper.selectById(merchantId);
        if (m == null) throw new BizException("商户不存在");
        User owner = m.getUserId() == null ? null : userMapper.selectById(m.getUserId());

        List<Orders> allOrders = ordersMapper.selectList(new QueryWrapper<Orders>()
                .eq("merchant_id", merchantId).orderByDesc("created_at"));
        LocalDateTime todayStart = LocalDate.now().atStartOfDay();

        long validOrders = 0;
        long todayOrders = 0;
        BigDecimal totalGmv = BigDecimal.ZERO;
        BigDecimal merchantIncome = BigDecimal.ZERO;
        BigDecimal platformIncome = BigDecimal.ZERO;
        for (Orders o : allOrders) {
            if (SETTLED_STATUS.contains(o.getStatus())) {
                validOrders++;
                if (o.getCreatedAt() != null && !o.getCreatedAt().isBefore(todayStart)) todayOrders++;
                if (o.getPayAmount() != null) totalGmv = totalGmv.add(o.getPayAmount());
                if (o.getMerchantIncome() != null) merchantIncome = merchantIncome.add(o.getMerchantIncome());
                if (o.getPlatformIncome() != null) platformIncome = platformIncome.add(o.getPlatformIncome());
            }
        }

        List<Dish> dishes = dishMapper.selectList(new QueryWrapper<Dish>()
                .eq("merchant_id", merchantId).orderByDesc("monthly_sales"));
        long onSaleDishCount = dishes.stream().filter(d -> d.getStatus() != null && d.getStatus() == 1).count();

        List<Review> allReviews = reviewMapper.selectList(new QueryWrapper<Review>()
                .eq("merchant_id", merchantId).orderByDesc("created_at"));
        long goodReviewCount = allReviews.stream().filter(r -> r.getRating() != null && r.getRating() >= 4).count();
        double goodRate = allReviews.isEmpty() ? 0.0
                : Math.round((goodReviewCount * 1000.0) / allReviews.size()) / 10.0;

        // 近 7 天店铺流量概览
        LocalDateTime since7d = LocalDate.now().minusDays(6).atStartOfDay();
        List<ShopTrafficEvent> ev7d = shopTrafficEventMapper.selectList(new QueryWrapper<ShopTrafficEvent>()
                .eq("merchant_id", merchantId).ge("created_at", since7d));
        Set<String> impUv = new HashSet<>();
        Set<String> entUv = new HashSet<>();
        for (ShopTrafficEvent e : ev7d) {
            String vk = e.getVisitorKey() != null ? e.getVisitorKey() : ("ev:" + e.getId());
            if ("IMPRESSION".equals(e.getEventType())) impUv.add(vk);
            else if ("ENTER".equals(e.getEventType())) entUv.add(vk);
        }
        Set<String> buy7dUv = new HashSet<>();
        for (Orders o : allOrders) {
            if (o.getCreatedAt() != null && !o.getCreatedAt().isBefore(since7d) && SETTLED_STATUS.contains(o.getStatus())) {
                buy7dUv.add(o.getUserId() != null ? "u:" + o.getUserId() : "o:" + o.getId());
            }
        }
        double enterRate = impUv.isEmpty() ? 0.0 : Math.min(100.0, Math.round(entUv.size() * 1000.0 / impUv.size()) / 10.0);
        double purchaseRate = entUv.isEmpty() ? 0.0 : Math.min(100.0, Math.round(buy7dUv.size() * 1000.0 / entUv.size()) / 10.0);

        // 最近 15 笔订单（含下单顾客昵称/手机号与菜品摘要）
        List<Orders> recent = allOrders.size() > 15 ? allOrders.subList(0, 15) : allOrders;
        Set<Long> buyerIds = recent.stream().map(Orders::getUserId).filter(Objects::nonNull).collect(Collectors.toSet());
        Map<Long, User> buyerMap = buyerIds.isEmpty() ? Collections.emptyMap()
                : userMapper.selectBatchIds(buyerIds).stream()
                .collect(Collectors.toMap(User::getId, x -> x, (a, b) -> a));
        Map<Long, String> itemSummaryMap = buildOrderItemsSummary(recent);

        List<Map<String, Object>> recentOrders = new ArrayList<>(recent.size());
        for (Orders o : recent) {
            User buyer = buyerMap.get(o.getUserId());
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", o.getId());
            row.put("orderNo", o.getOrderNo());
            row.put("userId", o.getUserId());
            row.put("userNickname", buyer != null ? buyer.getNickname() : ("用户#" + o.getUserId()));
            row.put("userPhone", buyer != null ? buyer.getPhone() : "");
            row.put("itemsSummary", itemSummaryMap.getOrDefault(o.getId(), "—"));
            row.put("payAmount", o.getPayAmount());
            row.put("merchantIncome", o.getMerchantIncome());
            row.put("status", o.getStatus());
            row.put("createdAt", o.getCreatedAt());
            recentOrders.add(row);
        }

        Map<String, Object> merchantInfo = new LinkedHashMap<>();
        merchantInfo.put("id", m.getId());
        merchantInfo.put("userId", m.getUserId());
        merchantInfo.put("shopName", m.getShopName());
        merchantInfo.put("phone", m.getPhone());
        merchantInfo.put("address", m.getAddress());
        merchantInfo.put("logo", m.getLogo());
        merchantInfo.put("notice", m.getNotice());
        merchantInfo.put("businessHours", m.getBusinessHours());
        merchantInfo.put("rating", m.getRating());
        merchantInfo.put("monthlySales", m.getMonthlySales());
        merchantInfo.put("minOrderAmount", m.getMinOrderAmount());
        merchantInfo.put("deliveryFee", m.getDeliveryFee());
        merchantInfo.put("deliveryRadiusKm", m.getDeliveryRadiusKm());
        merchantInfo.put("packageFee", m.getPackageFee());
        merchantInfo.put("openStatus", m.getOpenStatus());
        merchantInfo.put("auditStatus", m.getAuditStatus());
        merchantInfo.put("auditRemark", m.getAuditRemark());
        merchantInfo.put("accountStatus", owner != null ? owner.getStatus() : 1);
        merchantInfo.put("createdAt", m.getCreatedAt());

        Map<String, Object> traffic7d = new LinkedHashMap<>();
        traffic7d.put("impressionUv", impUv.size());
        traffic7d.put("enterUv", entUv.size());
        traffic7d.put("enterRate", enterRate);
        traffic7d.put("purchaseRate", purchaseRate);

        Map<String, Object> stats = new LinkedHashMap<>();
        stats.put("totalOrders", validOrders);
        stats.put("todayOrders", todayOrders);
        stats.put("totalGmv", totalGmv.setScale(2, RoundingMode.HALF_UP));
        stats.put("merchantIncome", merchantIncome.setScale(2, RoundingMode.HALF_UP));
        stats.put("platformIncome", platformIncome.setScale(2, RoundingMode.HALF_UP));
        stats.put("dishCount", dishes.size());
        stats.put("onSaleDishCount", onSaleDishCount);
        stats.put("reviewCount", allReviews.size());
        stats.put("goodRate", goodRate);
        stats.put("traffic7d", traffic7d);

        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("merchant", merchantInfo);
        resp.put("stats", stats);
        resp.put("topDishes", dishes.size() > 12 ? dishes.subList(0, 12) : dishes);
        resp.put("recentOrders", recentOrders);
        resp.put("recentReviews", allReviews.size() > 8 ? allReviews.subList(0, 8) : allReviews);
        return resp;
    }

    private Map<Long, String> buildOrderItemsSummary(List<Orders> orders) {
        if (orders == null || orders.isEmpty()) return Collections.emptyMap();
        Set<Long> orderIds = orders.stream().map(Orders::getId).collect(Collectors.toSet());
        List<OrderItem> items = orderItemMapper.selectList(new QueryWrapper<OrderItem>().in("order_id", orderIds));
        Map<Long, List<OrderItem>> grouped = items.stream().collect(Collectors.groupingBy(OrderItem::getOrderId));
        Map<Long, String> result = new HashMap<>();
        for (Map.Entry<Long, List<OrderItem>> en : grouped.entrySet()) {
            String summary = en.getValue().stream()
                    .map(it -> (it.getDishName() == null ? "菜品" : it.getDishName()) + "×" + (it.getQuantity() == null ? 1 : it.getQuantity()))
                    .collect(Collectors.joining("、"));
            result.put(en.getKey(), summary);
        }
        return result;
    }

    public void changeUserStatus(Long id, Integer status) {
        if (status == null || (status != 0 && status != 1)) {
            throw new BizException("账号状态仅支持 0（封禁）或 1（正常）");
        }
        User u = userMapper.selectById(id);
        if (u == null) throw new BizException("用户不存在");
        if (status == 0) {
            Long selfId = com.waimai.common.context.UserContext.userId();
            if (selfId != null && Objects.equals(selfId, id)) {
                throw new BizException("不允许封禁当前登录的管理员账号");
            }
            if ("ADMIN".equalsIgnoreCase(u.getRole())) {
                throw new BizException("不允许封禁管理员账号");
            }
        }
        u.setStatus(status);
        userMapper.updateById(u);
        if (status == 0) {
            // 1) 零延迟吊销历史 Token（绕过 1000ms 同秒容错窗口）
            tokenBlacklistService.revokeUserImmediately(id);
            // 2) 同步下线骑手/商户的业务在线状态（避免大屏仍统计在线或店铺仍显示营业中）
            if ("RIDER".equalsIgnoreCase(u.getRole())) {
                riderMapper.update(null, new com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper<Rider>()
                        .set("work_status", 0)
                        .eq("user_id", id));
            } else if ("MERCHANT".equalsIgnoreCase(u.getRole())) {
                merchantMapper.update(null, new com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper<Merchant>()
                        .set("open_status", 0)
                        .eq("user_id", id));
            }
            // 3) 推送 FORCE_LOGOUT 并立刻断开 WebSocket，触发前端秒退登录页
            com.waimai.websocket.WaimaiWsHandler.kickUser(id, "账号已被管理员封禁");
        }
        operationLogService.record("CHANGE_USER_STATUS", "USER", id,
                "账号状态改为 " + status + (status == 0 ? "（封禁）" : "（正常）"));
    }

    /* ---------- 订单 ---------- */

    /**
     * 管理端全量订单列表。
     *
     * <p>补 addressText：原来直接返回实体，前端表格绑 address_snapshot 会把
     * 一整段 JSON 显示出来（用户端 / 商户端早就改成读 addressText，这里口径不一致）。
     * 保留 addressSnapshot 原值供检索与调试。
     */
    public Map<String, Object> orders(String keyword, String status, Long merchantId,
                                      String startDate, String endDate, int page, int size) {
        String kw = keyword == null ? "" : keyword.trim();
        Set<Long> kwMerchantIds = Collections.emptySet();
        Set<Long> kwUserIds = Collections.emptySet();
        if (!kw.isEmpty()) {
            kwMerchantIds = merchantMapper.selectList(new QueryWrapper<Merchant>()
                            .like("shop_name", kw).or().like("address", kw))
                    .stream().map(Merchant::getId).collect(Collectors.toSet());
            kwUserIds = userMapper.selectList(new QueryWrapper<User>()
                            .like("nickname", kw).or().like("phone", kw))
                    .stream().map(User::getId).collect(Collectors.toSet());
        }

        final Set<Long> fMids = kwMerchantIds;
        final Set<Long> fUids = kwUserIds;
        QueryWrapper<Orders> qw = new QueryWrapper<Orders>()
                .eq(status != null && !status.isBlank(), "status", status)
                .eq(merchantId != null, "merchant_id", merchantId);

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
        if (!kw.isEmpty()) {
            qw.and(w -> {
                w.like("order_no", kw).or().like("address_snapshot", kw);
                if (!fMids.isEmpty()) w.or().in("merchant_id", fMids);
                if (!fUids.isEmpty()) w.or().in("user_id", fUids);
            });
        }
        qw.orderByDesc("created_at");

        int safePage = clampPage(page);
        int safeSize = Math.min(Math.max(1, size), 100);
        long total = ordersMapper.selectCount(qw);
        long offset = (long) (safePage - 1) * safeSize;
        List<Orders> list = ordersMapper.selectList(qw.last("limit " + offset + "," + safeSize));

        Set<Long> mIds = list.stream().map(Orders::getMerchantId).filter(Objects::nonNull).collect(Collectors.toSet());
        Set<Long> uIds = list.stream().map(Orders::getUserId).filter(Objects::nonNull).collect(Collectors.toSet());
        Set<Long> rIds = list.stream().map(Orders::getRiderId).filter(Objects::nonNull).collect(Collectors.toSet());

        Map<Long, Merchant> mMap = mIds.isEmpty() ? Collections.emptyMap()
                : merchantMapper.selectBatchIds(mIds).stream()
                .collect(Collectors.toMap(Merchant::getId, m -> m, (a, b) -> a));
        Map<Long, User> uMap = uIds.isEmpty() ? Collections.emptyMap()
                : userMapper.selectBatchIds(uIds).stream()
                .collect(Collectors.toMap(User::getId, u -> u, (a, b) -> a));
        Map<Long, Rider> rMap = rIds.isEmpty() ? Collections.emptyMap()
                : riderMapper.selectBatchIds(rIds).stream()
                .collect(Collectors.toMap(Rider::getId, r -> r, (a, b) -> a));
        Map<Long, String> itemSummaryMap = buildOrderItemsSummary(list);

        List<Map<String, Object>> records = new ArrayList<>(list.size());
        Map<Long, Map<String, Object>> groupsMap = new LinkedHashMap<>();

        for (Orders o : list) {
            Merchant m = mMap.get(o.getMerchantId());
            User u = uMap.get(o.getUserId());
            Rider r = rMap.get(o.getRiderId());
            String shopName = m != null ? m.getShopName() : ("商家#" + o.getMerchantId());

            Map<String, Object> vo = new LinkedHashMap<>();
            vo.put("id", o.getId());
            vo.put("orderNo", o.getOrderNo());
            vo.put("userId", o.getUserId());
            vo.put("userNickname", u != null ? u.getNickname() : ("用户#" + o.getUserId()));
            vo.put("userPhone", u != null ? u.getPhone() : "");
            vo.put("merchantId", o.getMerchantId());
            vo.put("shopName", shopName);
            vo.put("merchantAddress", m != null && m.getAddress() != null ? m.getAddress() : "");
            vo.put("merchantLogo", m != null ? m.getLogo() : null);
            vo.put("riderId", o.getRiderId());
            vo.put("riderName", r != null ? r.getRealName() : null);
            vo.put("itemsSummary", itemSummaryMap.getOrDefault(o.getId(), "—"));
            vo.put("addressText", addressTextOf(o.getAddressSnapshot()));
            vo.put("payAmount", o.getPayAmount());
            vo.put("dishAmount", o.getDishAmount());
            vo.put("deliveryFee", o.getDeliveryFee());
            vo.put("merchantIncome", o.getMerchantIncome());
            vo.put("status", o.getStatus());
            vo.put("createdAt", o.getCreatedAt());
            records.add(vo);

            Long gid = o.getMerchantId() == null ? -1L : o.getMerchantId();
            Map<String, Object> grp = groupsMap.computeIfAbsent(gid, k -> {
                Map<String, Object> g = new LinkedHashMap<>();
                g.put("merchantId", o.getMerchantId());
                g.put("shopName", shopName);
                g.put("address", m != null && m.getAddress() != null ? m.getAddress() : "");
                g.put("logo", m != null ? m.getLogo() : null);
                g.put("phone", m != null ? m.getPhone() : "");
                g.put("orderCount", 0);
                g.put("activeCount", 0);
                g.put("validGmv", BigDecimal.ZERO);
                g.put("latestOrderAt", o.getCreatedAt());
                g.put("orders", new ArrayList<Map<String, Object>>());
                return g;
            });
            grp.put("orderCount", ((Number) grp.get("orderCount")).intValue() + 1);
            if (!List.of("DELIVERED", "CANCELLED", "REFUNDED").contains(o.getStatus())) {
                grp.put("activeCount", ((Number) grp.get("activeCount")).intValue() + 1);
            }
            if (SETTLED_STATUS.contains(o.getStatus()) && o.getPayAmount() != null) {
                BigDecimal cur = (BigDecimal) grp.get("validGmv");
                grp.put("validGmv", cur.add(o.getPayAmount()).setScale(2, RoundingMode.HALF_UP));
            }
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> gOrders = (List<Map<String, Object>>) grp.get("orders");
            gOrders.add(vo);
        }

        // 商户下拉选项（供筛选栏选择商户）
        List<Map<String, Object>> merchantOptions = merchantMapper.selectList(
                        new QueryWrapper<Merchant>().orderByAsc("id"))
                .stream().map(m -> {
                    Map<String, Object> opt = new LinkedHashMap<>();
                    opt.put("id", m.getId());
                    opt.put("shopName", m.getShopName());
                    return opt;
                }).toList();

        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("total", total);
        resp.put("records", records);
        resp.put("groups", new ArrayList<>(groupsMap.values()));
        resp.put("merchantOptions", merchantOptions);
        return resp;
    }

    /** 订单详情：全量订单字段 + 商户/点单人/骑手 + 菜品明细 + 状态流转日志 */
    public Map<String, Object> orderDetail(Long orderId) {
        Orders o = ordersMapper.selectById(orderId);
        if (o == null) throw new BizException("订单不存在");

        Merchant m = o.getMerchantId() == null ? null : merchantMapper.selectById(o.getMerchantId());
        User u = o.getUserId() == null ? null : userMapper.selectById(o.getUserId());
        Rider r = o.getRiderId() == null ? null : riderMapper.selectById(o.getRiderId());
        List<OrderItem> items = orderItemMapper.selectList(new QueryWrapper<OrderItem>().eq("order_id", orderId));
        List<OrderStatusLog> logs = orderStatusLogMapper.selectList(
                new QueryWrapper<OrderStatusLog>().eq("order_id", orderId).orderByAsc("created_at"));

        Map<String, Object> address = new LinkedHashMap<>();
        if (o.getAddressSnapshot() != null && !o.getAddressSnapshot().isBlank()) {
            try {
                @SuppressWarnings("unchecked")
                Map<String, Object> parsed = JsonUtil.fromJson(o.getAddressSnapshot(), Map.class);
                if (parsed != null) address.putAll(parsed);
            } catch (Exception ignored) { }
        }
        address.put("detail", addressTextOf(o.getAddressSnapshot()));

        Map<String, Object> orderMap = new LinkedHashMap<>();
        orderMap.put("id", o.getId());
        orderMap.put("orderNo", o.getOrderNo());
        orderMap.put("status", o.getStatus());
        orderMap.put("dishAmount", o.getDishAmount());
        orderMap.put("deliveryFee", o.getDeliveryFee());
        orderMap.put("packageFee", o.getPackageFee());
        orderMap.put("discountAmount", o.getDiscountAmount());
        orderMap.put("payAmount", o.getPayAmount());
        orderMap.put("merchantIncome", o.getMerchantIncome());
        orderMap.put("riderIncome", o.getRiderIncome());
        orderMap.put("platformIncome", o.getPlatformIncome());
        orderMap.put("distanceKm", o.getDistanceKm());
        orderMap.put("remark", o.getRemark());
        orderMap.put("cancelReason", o.getCancelReason());
        orderMap.put("cancelBy", o.getCancelBy());
        orderMap.put("createdAt", o.getCreatedAt());
        orderMap.put("payTime", o.getPayTime());
        orderMap.put("acceptTime", o.getAcceptTime());
        orderMap.put("pickupTime", o.getPickupTime());
        orderMap.put("deliveredTime", o.getDeliveredTime());

        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("order", orderMap);
        resp.put("address", address);
        if (m != null) {
            resp.put("merchant", Map.of(
                    "id", m.getId(),
                    "shopName", m.getShopName() == null ? "" : m.getShopName(),
                    "phone", m.getPhone() == null ? "" : m.getPhone(),
                    "address", m.getAddress() == null ? "" : m.getAddress()
            ));
        }
        if (u != null) {
            resp.put("user", Map.of(
                    "id", u.getId(),
                    "nickname", u.getNickname() == null ? "" : u.getNickname(),
                    "phone", u.getPhone() == null ? "" : u.getPhone()
            ));
        }
        if (r != null) {
            resp.put("rider", Map.of(
                    "id", r.getId(),
                    "realName", r.getRealName() == null ? "" : r.getRealName(),
                    "phone", r.getPhone() == null ? "" : r.getPhone(),
                    "vehicle", r.getVehicle() == null ? "" : r.getVehicle()
            ));
        }
        resp.put("items", items);
        resp.put("logs", logs);
        return resp;
    }

    /** 从 address_snapshot 取出拼好的地址文本；自动折叠历史重复的省市区前缀，解析失败退回原文 */
    private String addressTextOf(String snapshot) {
        if (snapshot == null || snapshot.isBlank()) return "";
        try {
            Map<String, Object> m = JsonUtil.fromJson(snapshot, Map.class);
            Object detail = m == null ? null : m.get("detail");
            String text = detail == null ? snapshot : String.valueOf(detail);
            return dedupRegionPrefix(text);
        } catch (Exception e) {
            return dedupRegionPrefix(snapshot);
        }
    }

    /** 循环折叠开头及相邻重复的省/市/区/自治区行政区前缀（支持最长 24 字民族自治区与多层嵌套重复） */
    public static String dedupRegionPrefix(String raw) {
        if (raw == null || raw.length() < 4) return raw == null ? "" : raw;
        String cur = raw.trim();
        for (int i = 0; i < 4; i++) {
            String next = cur.replaceFirst("^([\\u4e00-\\u9fa5]{2,24}?(?:自治区|特别行政区|省|市|区|县|旗))\\1", "$1");
            next = next.replaceAll("([\\u4e00-\\u9fa5]{2,8}(?:市|区|县|旗))\\1", "$1");
            if (next.equals(cur)) break;
            cur = next;
        }
        return cur;
    }

    public void refund(Long orderId) {
        Orders o = ordersMapper.selectById(orderId);
        if (o == null) throw new BizException("订单不存在");
        // 平台管理员强退允许对已送达（DELIVERED）订单发起强制退款
        orderService.refundOrder(orderId, "ADMIN", "ADMIN", "平台退款", true);
        operationLogService.record("REFUND_ORDER", "ORDER", orderId,
                "平台退款 " + o.getOrderNo() + "，金额 " + o.getPayAmount());
    }

    /* ---------- 评价治理 ---------- */

    private static List<String> sentimentVariants(String raw) {
        if (raw == null || raw.isBlank()) return List.of();
        String s = raw.trim().toUpperCase();
        return switch (s) {
            case "NEG", "NEGATIVE" -> List.of("NEG", "NEGATIVE");
            case "NEU", "NEUTRAL" -> List.of("NEU", "NEUTRAL");
            case "POS", "POSITIVE" -> List.of("POS", "POSITIVE");
            default -> List.of(s);
        };
    }

    private static String normalizeSentiment(String raw) {
        if (raw == null || raw.isBlank()) return "NEU";
        String s = raw.trim().toUpperCase();
        if ("NEG".equals(s) || "NEGATIVE".equals(s)) return "NEG";
        if ("POS".equals(s) || "POSITIVE".equals(s)) return "POS";
        if ("NEU".equals(s) || "NEUTRAL".equals(s)) return "NEU";
        return s;
    }

    public Map<String, Object> reviews(Long merchantId, String sentiment, String keyword, Integer rating, int page, int size) {
        QueryWrapper<Review> qw = new QueryWrapper<Review>()
                .eq(merchantId != null, "merchant_id", merchantId);

        List<String> variants = sentimentVariants(sentiment);
        if (!variants.isEmpty()) {
            qw.in("sentiment", variants);
        }
        if (rating != null && rating >= 1 && rating <= 5) {
            qw.eq("rating", rating);
        }
        if (keyword != null && !keyword.isBlank()) {
            String kw = keyword.trim();
            List<Long> matchedMerchantIds = merchantMapper.selectList(
                    new QueryWrapper<Merchant>().like("shop_name", kw).select("id"))
                    .stream().map(Merchant::getId).toList();
            if (matchedMerchantIds.isEmpty()) {
                qw.like("content", kw);
            } else {
                qw.and(w -> w.like("content", kw).or().in("merchant_id", matchedMerchantIds));
            }
        }
        qw.orderByDesc("created_at");

        long total = reviewMapper.selectCount(qw);
        int safePage = clampPage(page);
        int safeSize = Math.max(1, Math.min(size, 100));
        long offset = (long) (safePage - 1) * safeSize;
        List<Review> list = reviewMapper.selectList(qw.last("limit " + offset + "," + safeSize));

        // 情感分布概览（兼容 NEG/NEGATIVE、NEU/NEUTRAL、POS/POSITIVE 历史与实时双口径）
        long allCnt = reviewMapper.selectCount(new QueryWrapper<Review>().eq(merchantId != null, "merchant_id", merchantId));
        long negCnt = reviewMapper.selectCount(new QueryWrapper<Review>().eq(merchantId != null, "merchant_id", merchantId).in("sentiment", List.of("NEG", "NEGATIVE")));
        long neuCnt = reviewMapper.selectCount(new QueryWrapper<Review>().eq(merchantId != null, "merchant_id", merchantId).in("sentiment", List.of("NEU", "NEUTRAL")));
        long posCnt = reviewMapper.selectCount(new QueryWrapper<Review>().eq(merchantId != null, "merchant_id", merchantId).in("sentiment", List.of("POS", "POSITIVE")));

        // 关联查询店铺名
        Set<Long> mids = new HashSet<>();
        for (Review r : list) if (r.getMerchantId() != null) mids.add(r.getMerchantId());
        Map<Long, String> nameMap = new HashMap<>();
        if (!mids.isEmpty()) {
            merchantMapper.selectBatchIds(mids).forEach(m -> nameMap.put(m.getId(), m.getShopName()));
        }

        List<Map<String, Object>> records = new ArrayList<>();
        for (Review r : list) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id",           r.getId());
            row.put("merchantId",   r.getMerchantId());
            row.put("shopName",     nameMap.getOrDefault(r.getMerchantId(), "未知店铺"));
            row.put("rating",       r.getRating());
            row.put("content",      r.getContent());
            row.put("images",       r.getImages());
            row.put("sentiment",    normalizeSentiment(r.getSentiment()));
            row.put("sentimentScore", r.getSentimentScore());
            row.put("reply",        r.getReply());
            row.put("createdAt",    r.getCreatedAt());
            records.add(row);
        }
        Map<String, Object> res = new LinkedHashMap<>();
        res.put("total", total);
        res.put("records", records);
        res.put("stats", Map.of("all", allCnt, "neg", negCnt, "neu", neuCnt, "pos", posCnt));
        return res;
    }

    public void deleteReview(Long id) {
        Review r = reviewMapper.selectById(id);
        reviewMapper.deleteById(id);
        if (r != null && r.getMerchantId() != null) {
            recalcMerchantRating(r.getMerchantId());
        }
        operationLogService.record("DELETE_REVIEW", "REVIEW", id,
                r == null ? "删除评价" : "删除违规评价（评分 " + r.getRating() + "）");
    }

    /** 删评后重算商家平均评分（保留 1 位小数，无剩余评价回落 5.0） */
    private void recalcMerchantRating(Long merchantId) {
        List<Review> remain = reviewMapper.selectList(new QueryWrapper<Review>()
                .eq("merchant_id", merchantId).select("rating"));
        BigDecimal avg;
        if (remain == null || remain.isEmpty()) {
            avg = BigDecimal.valueOf(5.0).setScale(1, RoundingMode.HALF_UP);
        } else {
            double sum = 0.0;
            int cnt = 0;
            for (Review rv : remain) {
                if (rv.getRating() != null) {
                    sum += rv.getRating();
                    cnt++;
                }
            }
            avg = cnt > 0
                    ? BigDecimal.valueOf(sum / cnt).setScale(1, RoundingMode.HALF_UP)
                    : BigDecimal.valueOf(5.0).setScale(1, RoundingMode.HALF_UP);
        }
        merchantMapper.update(null, new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<Merchant>()
                .eq(Merchant::getId, merchantId)
                .set(Merchant::getRating, avg));
    }

    /* ---------- 竞价审核 ---------- */

    public Map<String, Object> bidCampaigns(Integer status, String keyword) {
        QueryWrapper<BidCampaign> qw = new QueryWrapper<BidCampaign>()
                .eq(status != null, "status", status)
                .like(keyword != null && !keyword.isBlank(), "keyword", keyword == null ? "" : keyword.trim())
                .orderByDesc("created_at");
        List<BidCampaign> list = bidCampaignMapper.selectList(qw);
        Set<Long> mids = list.stream().map(BidCampaign::getMerchantId).filter(Objects::nonNull).collect(Collectors.toSet());
        Map<Long, String> shopMap = new HashMap<>();
        if (!mids.isEmpty()) {
            for (Merchant m : merchantMapper.selectBatchIds(mids)) {
                shopMap.put(m.getId(), m.getShopName());
            }
        }
        List<Map<String, Object>> records = new ArrayList<>();
        for (BidCampaign c : list) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", c.getId());
            row.put("merchantId", c.getMerchantId());
            row.put("shopName", shopMap.getOrDefault(c.getMerchantId(), "商户 #" + c.getMerchantId()));
            row.put("keyword", c.getKeyword());
            row.put("bid", c.getBid());
            row.put("dailyBudget", c.getDailyBudget());
            row.put("todaySpent", c.getTodaySpent());
            row.put("startDate", c.getStartDate());
            row.put("endDate", c.getEndDate());
            row.put("status", c.getStatus());
            row.put("createdAt", c.getCreatedAt());
            records.add(row);
        }
        return Map.of("records", records, "total", records.size());
    }

    public void auditCampaign(Long id, boolean pass) {
        BidCampaign c = bidCampaignMapper.selectById(id);
        if (c == null) throw new BizException("投放计划不存在");
        c.setStatus(pass ? 1 : 0);
        bidCampaignMapper.updateById(c);
        operationLogService.record("AUDIT_CAMPAIGN", "BID_CAMPAIGN", id, pass ? "审核通过" : "审核驳回");
    }

    /* ---------- 数据大屏 ---------- */

    public Map<String, Object> dashboard() {
        LocalDate today = LocalDate.now();
        LocalDateTime dayStart = today.atStartOfDay();
        // 与 incomeOverview() 统一近 7 天窗口口径：含今日在内共 7 天（today - 6d）
        LocalDateTime weekStart = today.minusDays(6).atStartOfDay();
        LocalDateTime monthStart = today.withDayOfMonth(1).atStartOfDay();

        // GMV（按 payAmount 统计已支付/已完成订单）
        Map<String, Object> gmv = new LinkedHashMap<>();
        gmv.put("today", sumPayAmount(dayStart, LocalDateTime.now()));
        gmv.put("week", sumPayAmount(weekStart, LocalDateTime.now()));
        gmv.put("month", sumPayAmount(monthStart, LocalDateTime.now()));

        // 订单量趋势（近7天）
        List<Map<String, Object>> trend = new ArrayList<>();
        for (int i = 6; i >= 0; i--) {
            LocalDate d = today.minusDays(i);
            Long cnt = ordersMapper.selectCount(new QueryWrapper<Orders>()
                    .ge("created_at", d.atStartOfDay())
                    .lt("created_at", d.plusDays(1).atStartOfDay()));
            Map<String, Object> p = new LinkedHashMap<>();
            p.put("date", d.toString());
            p.put("count", cnt);
            trend.add(p);
        }

        Long newUsers = userMapper.selectCount(new QueryWrapper<User>()
                .ge("created_at", weekStart));
        Long merchantCount = merchantMapper.selectCount(new QueryWrapper<Merchant>().eq("audit_status", 1));

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("gmv", gmv);
        result.put("orderTrend", trend);
        result.put("newUsers", newUsers);
        result.put("merchantCount", merchantCount);
        // 骑手上线情况：0 休息 / 1 空闲 / 2 配送中。
        // 「上线」按 work_status>=1 统计，并单列在途单数供交叉核对 ——
        // 自助注册的骑手 work_status 停在默认 0，所以这个数只反映「已在接单/空闲」，
        // 真正「此刻在线」的口径在 RiderService#riderProfile 里按 WS 在线派生。
        result.put("riderTotal", riderMapper.selectCount(null));
        result.put("riderOnline", riderMapper.selectCount(new QueryWrapper<Rider>().ge("work_status", 1)));
        result.put("riderIdle", riderMapper.selectCount(new QueryWrapper<Rider>().eq("work_status", 1)));
        result.put("riderBusy", riderMapper.selectCount(new QueryWrapper<Rider>().eq("work_status", 2)));
        result.put("riderResting", riderMapper.selectCount(new QueryWrapper<Rider>().eq("work_status", 0)));
        result.put("riderInFlight", ordersMapper.selectCount(new QueryWrapper<Orders>()
                .isNotNull("rider_id").in("status", "ACCEPTED", "WAITING_PICKUP", "DELIVERING")));
        result.put("userCount", userMapper.selectCount(null));
        result.put("orderCount", ordersMapper.selectCount(null));
        // 收入构成（平台/商家/骑手），大屏与「收入结算」页共用同一套口径
        result.put("income", incomeOverview());
        return result;
    }

    /* ---------- 收入结算 ---------- */

    /**
     * 收入总览：GMV 与三方收入（今日 / 近7天 / 本月 / 累计）。
     * 收入取订单上的快照字段（下单时锁定费率），所以在这里改抽成比例不会篡改历史账目。
     */
    public Map<String, Object> incomeOverview() {
        LocalDate today = LocalDate.now();
        LocalDateTime now = LocalDateTime.now();
        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("today", incomeIn(today.atStartOfDay(), now));
        resp.put("week", incomeIn(today.minusDays(6).atStartOfDay(), now));
        resp.put("month", incomeIn(today.withDayOfMonth(1).atStartOfDay(), now));
        resp.put("total", incomeIn(null, null));
        // 当前生效的费率与计价规则，管理端页面直接展示，避免「数字对不上」的疑问
        Map<String, Object> rate = new LinkedHashMap<>();
        rate.put("merchantRate", pricingService.merchantRate());
        rate.put("riderRate", pricingService.riderRate());
        resp.put("rate", rate);
        Map<String, Object> rule = new LinkedHashMap<>();
        rule.put("baseFee", pricingService.baseFee());
        rule.put("perKmFee", pricingService.perKmFee());
        rule.put("freeDistanceKm", pricingService.freeDistanceKm());
        rule.put("maxFee", pricingService.maxFee());
        rule.put("radiusKm", pricingService.defaultRadiusKm());
        resp.put("rule", rule);
        return resp;
    }

    /** 单个时间窗口内的收入汇总 */
    private Map<String, Object> incomeIn(LocalDateTime from, LocalDateTime to) {
        QueryWrapper<Orders> qw = new QueryWrapper<Orders>().in("status", SETTLED_STATUS);
        if (from != null) qw.ge("created_at", from);
        if (to != null) qw.lt("created_at", to);
        List<Orders> list = ordersMapper.selectList(qw);

        BigDecimal gmv = BigDecimal.ZERO, merchant = BigDecimal.ZERO,
                rider = BigDecimal.ZERO, platform = BigDecimal.ZERO;
        for (Orders o : list) {
            gmv = gmv.add(nz(o.getPayAmount()));
            merchant = merchant.add(nz(o.getMerchantIncome()));
            rider = rider.add(nz(o.getRiderIncome()));
            platform = platform.add(nz(o.getPlatformIncome()));
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("gmv", gmv);
        m.put("platformIncome", platform);
        m.put("merchantIncome", merchant);
        m.put("riderIncome", rider);
        m.put("orderCount", list.size());
        return m;
    }

    /** 按商家汇总收入（管理端「收入结算」页表格），按 GMV 倒序分页 */
    public Map<String, Object> incomeByMerchant(int page, int size) {
        List<Orders> all = ordersMapper.selectList(new QueryWrapper<Orders>()
                .select("merchant_id", "pay_amount", "dish_amount", "package_fee", "discount_amount",
                        "delivery_fee", "merchant_income", "rider_income", "platform_income")
                .in("status", SETTLED_STATUS));

        Map<Long, Map<String, Object>> agg = new LinkedHashMap<>();
        for (Orders o : all) {
            Map<String, Object> row = agg.computeIfAbsent(o.getMerchantId(), k -> {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("merchantId", k);
                m.put("orderCount", 0);
                m.put("gmv", BigDecimal.ZERO);
                m.put("dishAmount", BigDecimal.ZERO);
                m.put("deliveryFee", BigDecimal.ZERO);
                m.put("merchantIncome", BigDecimal.ZERO);
                m.put("riderIncome", BigDecimal.ZERO);
                m.put("platformIncome", BigDecimal.ZERO);
                return m;
            });
            add(row, "orderCount", 1);
            add(row, "gmv", nz(o.getPayAmount()));
            add(row, "dishAmount", nz(o.getDishAmount()).add(nz(o.getPackageFee())).subtract(nz(o.getDiscountAmount())));
            add(row, "deliveryFee", nz(o.getDeliveryFee()));
            add(row, "merchantIncome", nz(o.getMerchantIncome()));
            add(row, "riderIncome", nz(o.getRiderIncome()));
            add(row, "platformIncome", nz(o.getPlatformIncome()));
        }

        List<Map<String, Object>> rows = new ArrayList<>(agg.values());
        rows.sort((a, b) -> ((BigDecimal) b.get("gmv")).compareTo((BigDecimal) a.get("gmv")));

        // 补商家名
        if (!rows.isEmpty()) {
            List<Long> ids = rows.stream().map(r -> (Long) r.get("merchantId")).toList();
            Map<Long, String> names = new HashMap<>();
            for (Merchant m : merchantMapper.selectBatchIds(ids)) names.put(m.getId(), m.getShopName());
            for (Map<String, Object> r : rows) {
                r.put("shopName", names.getOrDefault((Long) r.get("merchantId"), "商家#" + r.get("merchantId")));
            }
        }

        int safePage = clampPage(page);
        int safeSize = Math.min(Math.max(size, 1), 100);
        int total = rows.size();
        long offset = (long) (safePage - 1) * safeSize;
        int from = (int) Math.min(Math.max(0L, offset), total);
        int to = (int) Math.min((long) from + safeSize, total);
        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("records", rows.subList(from, to));
        resp.put("total", total);
        resp.put("pages", (total + safeSize - 1) / safeSize);
        return resp;
    }

    private void add(Map<String, Object> row, String key, Object delta) {
        if (delta instanceof Integer i) {
            row.put(key, ((Integer) row.get(key)) + i);
        } else {
            row.put(key, ((BigDecimal) row.get(key)).add((BigDecimal) delta));
        }
    }

    private static BigDecimal nz(BigDecimal v) {
        return v == null ? BigDecimal.ZERO : v;
    }

    private BigDecimal sumPayAmount(LocalDateTime from, LocalDateTime to) {
        List<Orders> list = ordersMapper.selectList(new QueryWrapper<Orders>()
                .ge("created_at", from).lt("created_at", to)
                .in("status", "PAID", "ACCEPTED", "WAITING_PICKUP", "DELIVERING", "DELIVERED"));
        return list.stream().map(Orders::getPayAmount)
                .filter(Objects::nonNull)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    /* ---------- 推荐系统监控 ---------- */

    public List<Map<String, Object>> recommendSourceStats() {
        LocalDateTime since = LocalDateTime.now().minusDays(7);
        // 从 recommend_log 按来源分组统计曝光数
        List<RecommendLog> logs = recommendLogMapper.selectList(
                new QueryWrapper<RecommendLog>()
                        .ge("created_at", since).eq("is_exposed", 1));
        Map<String, Long> countBySource = new LinkedHashMap<>();
        for (RecommendLog log : logs) {
            String src = log.getSource() == null ? "UNKNOWN" : log.getSource();
            // 历史 ITEMCF 通道已升级为近 7 天「最近常点」(RECENT)，统计层面平滑归并
            if ("ITEMCF".equalsIgnoreCase(src)) src = "RECENT";
            countBySource.merge(src, 1L, Long::sum);
        }
        List<Map<String, Object>> result = new ArrayList<>();
        countBySource.forEach((source, count) -> {
            Map<String, Object> row = new HashMap<>();
            row.put("source", source);
            row.put("count", count);
            result.add(row);
        });
        result.sort((a, b) -> Long.compare((Long) b.get("count"), (Long) a.get("count")));
        return result;
    }

    public Map<String, Object> recommendFunnel() {
        LocalDateTime since = LocalDateTime.now().minusDays(7);
        List<RecommendLog> logs = recommendLogMapper.selectList(
                new QueryWrapper<RecommendLog>().ge("created_at", since));
        long expose = logs.stream().filter(l -> Integer.valueOf(1).equals(l.getIsExposed())).count();
        long click  = logs.stream().filter(l -> Integer.valueOf(1).equals(l.getIsClicked())).count();
        long order  = logs.stream().filter(l -> Integer.valueOf(1).equals(l.getIsOrdered())).count();
        return Map.of("expose", expose, "click", click, "order", order);
    }
}
