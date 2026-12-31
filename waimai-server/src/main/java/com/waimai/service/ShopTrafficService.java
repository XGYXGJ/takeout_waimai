package com.waimai.service;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.waimai.common.cache.HotCache;
import com.waimai.dto.WebDTO;
import com.waimai.entity.*;
import com.waimai.mapper.*;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.WeekFields;
import java.util.*;
import java.util.stream.Collectors;

/**
 * 店铺流量与转化分析服务：
 * 1) 埋点采集：店外曝光(IMPRESSION) / 点进店铺(ENTER) / 加购(CART_ADD) / 下单转化(ORDER)
 * 2) 来源归因：大厅列表、星选竞价位、搜索进入、搜索竞价广告、爆品推荐、AI助手、其他直达
 * 3) 商家端 & 管理端可视化面板数据聚合（漏斗、渠道分布、趋势、菜品购买率、竞价投流 ROI）
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ShopTrafficService {

    public static final Set<String> VALID_EVENTS = Set.of("IMPRESSION", "ENTER", "CART_ADD", "ORDER");
    public static final Set<String> PAID_SOURCES = Set.of("STAR_HALL", "SEARCH_AD");
    public static final List<String> ORDERED_SOURCES = List.of(
            "HOME_HALL", "STAR_HALL", "SEARCH", "SEARCH_AD", "RECOMMEND", "AI_CHAT", "DIRECT"
    );

    private static final Map<String, String> SOURCE_LABELS = Map.of(
            "HOME_HALL", "大厅列表进入",
            "STAR_HALL", "本周星选(竞价)",
            "SEARCH", "自然搜索进入",
            "SEARCH_AD", "搜索广告(竞价)",
            "RECOMMEND", "爆品推荐进入",
            "AI_CHAT", "AI 助手进入",
            "DIRECT", "直接/其他进入"
    );

    /** 与管理端大屏口径一致：排除未支付、已取消、已退款订单 */
    private static final Set<String> EXCLUDED_ORDER_STATUS = Set.of("PENDING_PAYMENT", "CANCELLED", "REFUNDED");
    private static final DateTimeFormatter MD_FMT = DateTimeFormatter.ofPattern("MM-dd");

    private final ShopTrafficEventMapper trafficMapper;
    private final MerchantMapper merchantMapper;
    private final DishMapper dishMapper;
    private final OrdersMapper ordersMapper;
    private final OrderItemMapper orderItemMapper;
    private final BidCampaignMapper bidCampaignMapper;
    private final BidLogMapper bidLogMapper;
    private final HallOfferMapper hallOfferMapper;

    @Autowired(required = false)
    private HallWinnerMapper hallWinnerMapper;

    @Autowired(required = false)
    private HotCache hotCache;

    /* ================= 1. 埋点采集 ================= */

    /** 采集店铺流量埋点（单条/批量），返回通过商家合法性校验并成功入库的事件列表 */
    public List<ShopTrafficEvent> track(Long userId, String clientIp, WebDTO.TrafficTrackReq req) {
        if (req == null) return List.of();
        String visitorKey = resolveVisitorKey(userId, req.getVisitorKey(), clientIp);
        List<WebDTO.TrafficEventItem> items = new ArrayList<>();
        if (req.getEvents() != null && !req.getEvents().isEmpty()) {
            int limit = Math.min(req.getEvents().size(), 50);
            for (int i = 0; i < limit; i++) {
                items.add(req.getEvents().get(i));
            }
        } else if (req.getMerchantId() != null) {
            WebDTO.TrafficEventItem single = new WebDTO.TrafficEventItem();
            single.setMerchantId(req.getMerchantId());
            single.setEventType(req.getEventType());
            single.setSource(req.getSource());
            single.setDishId(req.getDishId());
            items.add(single);
        }

        // 批量校验商家存在性，过滤非法/伪造 merchantId 污染流量漏斗与平台日志
        Set<Long> reqMids = items.stream()
                .filter(it -> it != null && it.getMerchantId() != null && it.getMerchantId() > 0)
                .map(WebDTO.TrafficEventItem::getMerchantId)
                .collect(Collectors.toSet());
        if (reqMids.isEmpty()) return List.of();
        Set<Long> validMids = merchantMapper.selectBatchIds(reqMids).stream()
                .filter(Objects::nonNull)
                .map(Merchant::getId)
                .collect(Collectors.toSet());
        if (validMids.isEmpty()) return List.of();

        List<ShopTrafficEvent> accepted = new ArrayList<>();
        LocalDateTime now = LocalDateTime.now();
        for (WebDTO.TrafficEventItem item : items) {
            if (item == null || item.getMerchantId() == null || !validMids.contains(item.getMerchantId())) continue;
            String evType = normalizeEventType(item.getEventType());
            if ("ORDER".equals(evType)) continue; // 下单转化由服务端 OrderService 权威写入
            ShopTrafficEvent ev = new ShopTrafficEvent();
            ev.setMerchantId(item.getMerchantId());
            ev.setUserId(userId);
            ev.setVisitorKey(visitorKey);
            ev.setEventType(evType);
            ev.setSource(normalizeSource(item.getSource()));
            Long dishId = item.getDishId();
            ev.setDishId(dishId != null && dishId > 0 ? dishId : null);
            ev.setCreatedAt(now);
            trafficMapper.insert(ev);
            accepted.add(ev);
        }
        if (!accepted.isEmpty() && hotCache != null) {
            hotCache.evictPrefixAfterCommit("traffic:");
        }
        return accepted;
    }

    /** 下单成功后由 OrderService 调用，归因至进店渠道并记录转化事件 */
    public void recordOrderConversion(Orders order, String sourceHint) {
        if (order == null || order.getMerchantId() == null) return;
        try {
            String source = normalizeSource(sourceHint);
            if ("DIRECT".equals(source) && order.getUserId() != null) {
                // 若前端未带来源，回溯该用户最近 24 小时内最近一次进该店的渠道
                ShopTrafficEvent lastEnter = trafficMapper.selectOne(new QueryWrapper<ShopTrafficEvent>()
                        .eq("merchant_id", order.getMerchantId())
                        .eq("user_id", order.getUserId())
                        .eq("event_type", "ENTER")
                        .ge("created_at", LocalDateTime.now().minusHours(24))
                        .orderByDesc("id")
                        .last("LIMIT 1"));
                if (lastEnter != null && lastEnter.getSource() != null) {
                    source = normalizeSource(lastEnter.getSource());
                }
            }
            ShopTrafficEvent ev = new ShopTrafficEvent();
            ev.setMerchantId(order.getMerchantId());
            ev.setUserId(order.getUserId());
            ev.setVisitorKey(order.getUserId() != null ? "u:" + order.getUserId() : "o:" + order.getId());
            ev.setEventType("ORDER");
            ev.setSource(source);
            ev.setOrderId(order.getId());
            ev.setAmount(order.getPayAmount());
            ev.setCreatedAt(order.getCreatedAt() != null ? order.getCreatedAt() : LocalDateTime.now());
            trafficMapper.insert(ev);
            if (hotCache != null) {
                hotCache.evictPrefixAfterCommit("traffic:");
            }
        } catch (Exception e) {
            log.warn("recordOrderConversion failed for order {}: {}", order.getId(), e.getMessage());
        }
    }

    /* ================= 2. 商家端 & 管理端分析 ================= */

    public Map<String, Object> merchantOverview(Long merchantUserId, int days) {
        Merchant m = merchantMapper.selectOne(new QueryWrapper<Merchant>()
                .eq("user_id", merchantUserId).last("LIMIT 1"));
        if (m == null) {
            throw new com.waimai.common.exception.BizException("未找到对应店铺信息");
        }
        int safeDays = normalizeDays(days);
        if (hotCache != null) {
            return hotCache.getOrLoad("traffic:m:" + m.getId() + ":" + safeDays, 15_000L,
                    () -> buildOverview(m.getId(), m.getShopName(), safeDays, false));
        }
        return buildOverview(m.getId(), m.getShopName(), safeDays, false);
    }

    public Map<String, Object> adminOverview(Long merchantId, int days) {
        int safeDays = normalizeDays(days);
        if (hotCache != null) {
            String key = "traffic:admin:" + (merchantId == null ? "all" : merchantId) + ":" + safeDays;
            return hotCache.getOrLoad(key, 15_000L, () -> loadAdminOverview(merchantId, safeDays));
        }
        return loadAdminOverview(merchantId, safeDays);
    }

    private Map<String, Object> loadAdminOverview(Long merchantId, int safeDays) {
        String shopName = null;
        if (merchantId != null) {
            Merchant m = merchantMapper.selectById(merchantId);
            shopName = m != null ? m.getShopName() : ("商家#" + merchantId);
        }
        Map<String, Object> result = buildOverview(merchantId, shopName, safeDays, true);

        // 管理端附带全平台商家列表（筛选下拉用）与店铺流量排行表
        List<Merchant> allMerchants = merchantMapper.selectList(new QueryWrapper<Merchant>()
                .select("id", "shop_name").eq("audit_status", 1).orderByAsc("id"));
        List<Map<String, Object>> options = new ArrayList<>(allMerchants.size());
        Map<Long, String> nameMap = new HashMap<>(allMerchants.size());
        for (Merchant m : allMerchants) {
            nameMap.put(m.getId(), m.getShopName());
            Map<String, Object> opt = new LinkedHashMap<>();
            opt.put("id", m.getId());
            opt.put("shopName", m.getShopName());
            options.add(opt);
        }
        result.put("merchantOptions", options);
        result.put("merchantRanking", buildMerchantRanking(allMerchants, nameMap, safeDays));
        return result;
    }

    private Map<String, Object> buildOverview(Long merchantId, String merchantName, int days, boolean isAdmin) {
        LocalDate today = LocalDate.now();
        LocalDate startDate = today.minusDays(days - 1L);
        LocalDateTime since = startDate.atStartOfDay();

        // 1) 查询期间内的流量事件
        QueryWrapper<ShopTrafficEvent> evQw = new QueryWrapper<ShopTrafficEvent>().ge("created_at", since);
        if (merchantId != null) evQw.eq("merchant_id", merchantId);
        List<ShopTrafficEvent> events = trafficMapper.selectList(evQw);

        // 2) 查询期间内的真实有效订单（排除取消与退款）
        QueryWrapper<Orders> ordQw = new QueryWrapper<Orders>()
                .ge("created_at", since)
                .notIn("status", EXCLUDED_ORDER_STATUS);
        if (merchantId != null) ordQw.eq("merchant_id", merchantId);
        List<Orders> validOrders = ordersMapper.selectList(ordQw);

        // 建立 orderId -> 归因渠道 映射（从 ORDER 埋点读，缺失则回退 DIRECT）
        Map<Long, String> orderSourceMap = new HashMap<>();
        for (ShopTrafficEvent e : events) {
            if ("ORDER".equals(e.getEventType()) && e.getOrderId() != null) {
                orderSourceMap.put(e.getOrderId(), normalizeSource(e.getSource()));
            }
        }

        // 3) 汇总曝光 / 进店 / 加购 / 下单 PV & UV
        long impressions = 0;
        long enters = 0;
        long cartAdds = 0;
        Set<String> impressionUvs = new HashSet<>();
        Set<String> enterUvs = new HashSet<>();
        Set<String> cartAddUvs = new HashSet<>();

        // 按渠道桶聚合
        Map<String, ChannelAcc> channelAccs = new LinkedHashMap<>();
        for (String src : ORDERED_SOURCES) {
            channelAccs.put(src, new ChannelAcc(src));
        }

        // 菜品加购聚合
        Map<Long, Long> dishCartCount = new HashMap<>();
        Map<Long, Set<String>> dishCartUvs = new HashMap<>();

        for (ShopTrafficEvent e : events) {
            String src = normalizeSource(e.getSource());
            ChannelAcc acc = channelAccs.computeIfAbsent(src, ChannelAcc::new);
            String vk = e.getVisitorKey() != null ? e.getVisitorKey() : ("ev:" + e.getId());
            switch (e.getEventType()) {
                case "IMPRESSION" -> {
                    impressions++;
                    impressionUvs.add(vk);
                    acc.impressions++;
                    acc.impressionUvs.add(vk);
                }
                case "ENTER" -> {
                    enters++;
                    enterUvs.add(vk);
                    acc.enters++;
                    acc.enterUvs.add(vk);
                }
                case "CART_ADD" -> {
                    cartAdds++;
                    cartAddUvs.add(vk);
                    acc.cartAdds++;
                    if (e.getDishId() != null) {
                        dishCartCount.merge(e.getDishId(), 1L, Long::sum);
                        dishCartUvs.computeIfAbsent(e.getDishId(), k -> new HashSet<>()).add(vk);
                    }
                }
                default -> { /* ORDER 统计以有效订单表为准，确保与真实 GMV 对齐 */ }
            }
        }

        long orderCount = validOrders.size();
        Set<String> buyerUvs = new HashSet<>();
        BigDecimal totalGmv = BigDecimal.ZERO;
        for (Orders o : validOrders) {
            String buyerKey = o.getUserId() != null ? "u:" + o.getUserId() : "o:" + o.getId();
            buyerUvs.add(buyerKey);
            BigDecimal pay = o.getPayAmount() != null ? o.getPayAmount() : BigDecimal.ZERO;
            totalGmv = totalGmv.add(pay);

            String src = orderSourceMap.getOrDefault(o.getId(), "DIRECT");
            ChannelAcc acc = channelAccs.computeIfAbsent(src, ChannelAcc::new);
            acc.orderCount++;
            acc.buyerUvs.add(buyerKey);
            acc.gmv = acc.gmv.add(pay);
        }

        long impUv = impressionUvs.size();
        long entUv = enterUvs.size();
        long cartUv = cartAddUvs.size();
        long buyUv = buyerUvs.size();

        double enterRate = calcRate(entUv, impUv);
        double purchaseRate = calcRate(buyUv, entUv);
        double cartRate = calcRate(cartUv, entUv);
        double overallRate = calcRate(buyUv, impUv);
        BigDecimal avgOrder = orderCount > 0
                ? totalGmv.divide(BigDecimal.valueOf(orderCount), 2, RoundingMode.HALF_UP)
                : BigDecimal.ZERO;

        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("impressions", impressions);
        summary.put("impressionUv", impUv);
        summary.put("enters", enters);
        summary.put("enterUv", entUv);
        summary.put("cartAdds", cartAdds);
        summary.put("cartAddUv", cartUv);
        summary.put("orderCount", orderCount);
        summary.put("buyerUv", buyUv);
        summary.put("gmv", scale2(totalGmv));
        summary.put("enterRate", enterRate);
        summary.put("cartRate", cartRate);
        summary.put("purchaseRate", purchaseRate);
        summary.put("overallRate", overallRate);
        summary.put("avgOrderAmount", avgOrder);

        // 4) 转化漏斗
        List<Map<String, Object>> funnel = List.of(
                funnelItem("店外看到（曝光）", impUv, impressions, impUv > 0 ? 100.0 : 0.0),
                funnelItem("点进店铺", entUv, enters, enterRate),
                funnelItem("加入购物车", cartUv, cartAdds, cartRate),
                funnelItem("下单购买", buyUv, orderCount, purchaseRate)
        );

        // 5) 渠道分布（按进店人数/曝光倒序）
        List<Map<String, Object>> channels = new ArrayList<>();
        for (ChannelAcc acc : channelAccs.values()) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("source", acc.source);
            row.put("label", SOURCE_LABELS.getOrDefault(acc.source, acc.source));
            row.put("isPaid", PAID_SOURCES.contains(acc.source));
            row.put("impressions", acc.impressions);
            row.put("impressionUv", acc.impressionUvs.size());
            row.put("enters", acc.enters);
            row.put("enterUv", acc.enterUvs.size());
            row.put("enterShare", calcRate(acc.enters, enters));
            row.put("ctr", calcRate(acc.enterUvs.size(), acc.impressionUvs.size()));
            row.put("orderCount", acc.orderCount);
            row.put("buyerUv", acc.buyerUvs.size());
            row.put("purchaseRate", calcRate(acc.buyerUvs.size(), acc.enterUvs.size()));
            row.put("gmv", scale2(acc.gmv));
            channels.add(row);
        }
        channels.sort((a, b) -> {
            int c1 = Long.compare(((Number) b.get("enters")).longValue(), ((Number) a.get("enters")).longValue());
            if (c1 != 0) return c1;
            return Long.compare(((Number) b.get("impressions")).longValue(), ((Number) a.get("impressions")).longValue());
        });

        // 6) 趋势序列（days=1 按小时，否则按天）
        List<Map<String, Object>> trend = buildTrend(events, validOrders, startDate, days);

        // 7) 商品购买率排行
        List<Map<String, Object>> dishes = buildDishConversion(
                merchantId, validOrders, dishCartCount, dishCartUvs, entUv, isAdmin);

        // 8) 竞价与投流收益总览
        Map<String, Object> bidRoi = buildBidRoi(merchantId, channelAccs, since, days);

        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("days", days);
        resp.put("startDate", startDate.toString());
        resp.put("endDate", today.toString());
        resp.put("merchantId", merchantId);
        resp.put("merchantName", merchantName);
        resp.put("summary", summary);
        resp.put("funnel", funnel);
        resp.put("channels", channels);
        resp.put("trend", trend);
        resp.put("dishes", dishes);
        resp.put("bidRoi", bidRoi);
        return resp;
    }

    private List<Map<String, Object>> buildTrend(List<ShopTrafficEvent> events, List<Orders> validOrders,
                                                 LocalDate startDate, int days) {
        List<Map<String, Object>> list = new ArrayList<>();
        if (days == 1) {
            long[] imp = new long[24];
            long[] ent = new long[24];
            long[] ord = new long[24];
            BigDecimal[] gmv = new BigDecimal[24];
            Arrays.fill(gmv, BigDecimal.ZERO);

            for (ShopTrafficEvent e : events) {
                if (e.getCreatedAt() == null) continue;
                int h = e.getCreatedAt().getHour();
                if ("IMPRESSION".equals(e.getEventType())) imp[h]++;
                else if ("ENTER".equals(e.getEventType())) ent[h]++;
            }
            for (Orders o : validOrders) {
                if (o.getCreatedAt() == null) continue;
                int h = o.getCreatedAt().getHour();
                ord[h]++;
                gmv[h] = gmv[h].add(o.getPayAmount() != null ? o.getPayAmount() : BigDecimal.ZERO);
            }
            for (int h = 0; h < 24; h++) {
                Map<String, Object> pt = new LinkedHashMap<>();
                pt.put("label", String.format("%02d:00", h));
                pt.put("impressions", imp[h]);
                pt.put("enters", ent[h]);
                pt.put("orders", ord[h]);
                pt.put("gmv", scale2(gmv[h]));
                list.add(pt);
            }
            return list;
        }

        Map<LocalDate, long[]> dayCounts = new LinkedHashMap<>();
        Map<LocalDate, BigDecimal> dayGmv = new LinkedHashMap<>();
        for (int i = 0; i < days; i++) {
            LocalDate d = startDate.plusDays(i);
            dayCounts.put(d, new long[3]); // [imp, ent, ord]
            dayGmv.put(d, BigDecimal.ZERO);
        }
        for (ShopTrafficEvent e : events) {
            if (e.getCreatedAt() == null) continue;
            long[] arr = dayCounts.get(e.getCreatedAt().toLocalDate());
            if (arr == null) continue;
            if ("IMPRESSION".equals(e.getEventType())) arr[0]++;
            else if ("ENTER".equals(e.getEventType())) arr[1]++;
        }
        for (Orders o : validOrders) {
            if (o.getCreatedAt() == null) continue;
            LocalDate d = o.getCreatedAt().toLocalDate();
            long[] arr = dayCounts.get(d);
            if (arr == null) continue;
            arr[2]++;
            dayGmv.put(d, dayGmv.get(d).add(o.getPayAmount() != null ? o.getPayAmount() : BigDecimal.ZERO));
        }
        for (Map.Entry<LocalDate, long[]> en : dayCounts.entrySet()) {
            Map<String, Object> pt = new LinkedHashMap<>();
            pt.put("label", en.getKey().format(MD_FMT));
            pt.put("impressions", en.getValue()[0]);
            pt.put("enters", en.getValue()[1]);
            pt.put("orders", en.getValue()[2]);
            pt.put("gmv", scale2(dayGmv.get(en.getKey())));
            list.add(pt);
        }
        return list;
    }

    private List<Map<String, Object>> buildDishConversion(Long merchantId, List<Orders> validOrders,
                                                          Map<Long, Long> dishCartCount,
                                                          Map<Long, Set<String>> dishCartUvs,
                                                          long shopEnterUv, boolean isAdmin) {
        Map<Long, Orders> orderById = validOrders.stream()
                .collect(Collectors.toMap(Orders::getId, o -> o, (a, b) -> a));

        List<OrderItem> orderItems = orderById.isEmpty()
                ? Collections.emptyList()
                : orderItemMapper.selectList(new QueryWrapper<OrderItem>().in("order_id", orderById.keySet()));

        Map<Long, DishAcc> accMap = new HashMap<>();
        for (OrderItem oi : orderItems) {
            if (oi.getDishId() == null) continue;
            Orders o = orderById.get(oi.getOrderId());
            if (o == null) continue;
            DishAcc acc = accMap.computeIfAbsent(oi.getDishId(), id -> new DishAcc(id, oi.getDishName(), o.getMerchantId()));
            acc.orderIds.add(o.getId());
            acc.buyerUvs.add(o.getUserId() != null ? "u:" + o.getUserId() : "o:" + o.getId());
            int qty = oi.getQuantity() != null ? oi.getQuantity() : 0;
            acc.orderQty += qty;
            BigDecimal lineAmt = (oi.getPrice() != null ? oi.getPrice() : BigDecimal.ZERO).multiply(BigDecimal.valueOf(qty));
            acc.salesAmount = acc.salesAmount.add(lineAmt);
        }

        // 商家端展示本店全部菜品（即使 0 销量也能看清哪些菜加购多但转化低）
        Map<Long, Dish> dishMeta = new HashMap<>();
        if (merchantId != null) {
            List<Dish> shopDishes = dishMapper.selectList(new QueryWrapper<Dish>().eq("merchant_id", merchantId));
            for (Dish d : shopDishes) {
                dishMeta.put(d.getId(), d);
                accMap.computeIfAbsent(d.getId(), id -> new DishAcc(id, d.getName(), d.getMerchantId()));
            }
        } else {
            // 平台全局：把仅加购未下单的菜品也纳入
            Set<Long> missingIds = new HashSet<>(dishCartCount.keySet());
            missingIds.addAll(accMap.keySet());
            if (!missingIds.isEmpty()) {
                for (Dish d : dishMapper.selectBatchIds(missingIds)) {
                    dishMeta.put(d.getId(), d);
                    accMap.computeIfAbsent(d.getId(), id -> new DishAcc(id, d.getName(), d.getMerchantId()));
                }
            }
        }

        Map<Long, String> merchantNames = new HashMap<>();
        if (isAdmin && merchantId == null) {
            Set<Long> mIds = accMap.values().stream()
                    .map(a -> a.merchantId).filter(Objects::nonNull).collect(Collectors.toSet());
            if (!mIds.isEmpty()) {
                for (Merchant m : merchantMapper.selectBatchIds(mIds)) {
                    merchantNames.put(m.getId(), m.getShopName());
                }
            }
        }

        List<Map<String, Object>> rows = new ArrayList<>();
        for (DishAcc acc : accMap.values()) {
            Dish meta = dishMeta.get(acc.dishId);
            long cartCnt = dishCartCount.getOrDefault(acc.dishId, 0L);
            long cartUv = dishCartUvs.getOrDefault(acc.dishId, Collections.emptySet()).size();
            long buyUv = acc.buyerUvs.size();

            Map<String, Object> row = new LinkedHashMap<>();
            row.put("dishId", acc.dishId);
            row.put("dishName", meta != null ? meta.getName() : acc.dishName);
            if (isAdmin && merchantId == null) {
                row.put("merchantName", merchantNames.getOrDefault(acc.merchantId, "-"));
            }
            row.put("price", meta != null && meta.getPrice() != null ? scale2(meta.getPrice()) : BigDecimal.ZERO);
            row.put("status", meta != null ? meta.getStatus() : 1);
            row.put("cartAddCount", cartCnt);
            row.put("cartAddUv", cartUv);
            row.put("orderCount", acc.orderIds.size());
            row.put("orderQty", acc.orderQty);
            row.put("buyerUv", buyUv);
            row.put("salesAmount", scale2(acc.salesAmount));
            row.put("shopPurchaseRate", calcRate(buyUv, shopEnterUv));
            row.put("cartToOrderRate", cartUv > 0 ? calcRate(buyUv, cartUv) : null);
            rows.add(row);
        }

        rows.sort((a, b) -> {
            int c1 = Long.compare(((Number) b.get("orderQty")).longValue(), ((Number) a.get("orderQty")).longValue());
            if (c1 != 0) return c1;
            return Long.compare(((Number) b.get("cartAddCount")).longValue(), ((Number) a.get("cartAddCount")).longValue());
        });

        if (merchantId == null && rows.size() > 20) {
            return new ArrayList<>(rows.subList(0, 20));
        }
        return rows;
    }

    private Map<String, Object> buildBidRoi(Long merchantId, Map<String, ChannelAcc> channelAccs,
                                            LocalDateTime since, int days) {
        ChannelAcc star = channelAccs.getOrDefault("STAR_HALL", new ChannelAcc("STAR_HALL"));
        ChannelAcc ad = channelAccs.getOrDefault("SEARCH_AD", new ChannelAcc("SEARCH_AD"));

        long paidImp = star.impressions + ad.impressions;
        Set<String> paidImpUv = new HashSet<>(star.impressionUvs);
        paidImpUv.addAll(ad.impressionUvs);

        long paidEnt = star.enters + ad.enters;
        Set<String> paidEntUv = new HashSet<>(star.enterUvs);
        paidEntUv.addAll(ad.enterUvs);

        long paidOrders = star.orderCount + ad.orderCount;
        Set<String> paidBuyerUv = new HashSet<>(star.buyerUvs);
        paidBuyerUv.addAll(ad.buyerUvs);
        BigDecimal paidGmv = star.gmv.add(ad.gmv);

        // 1) CPC 竞价投放实际消耗（bid_log.cost）
        BigDecimal cpcSpend = BigDecimal.ZERO;
        try {
            List<Long> campaignIds = null;
            if (merchantId != null) {
                List<BidCampaign> cs = bidCampaignMapper.selectList(
                        new QueryWrapper<BidCampaign>().eq("merchant_id", merchantId));
                campaignIds = cs.stream().map(BidCampaign::getId).toList();
            }
            if (merchantId == null || !campaignIds.isEmpty()) {
                QueryWrapper<BidLog> logQw = new QueryWrapper<BidLog>()
                        .ge("created_at", since)
                        .eq("clicked", 1);
                if (campaignIds != null) logQw.in("campaign_id", campaignIds);
                for (BidLog bl : bidLogMapper.selectList(logQw)) {
                    if (bl.getCost() != null) cpcSpend = cpcSpend.add(bl.getCost());
                }
            }
        } catch (Exception e) {
            log.debug("bid_log spend query skipped: {}", e.getMessage());
        }

        // 2) 本周星选实际中标成本（仅统计 hall_winner 中标金额，不计入落选 hall_offer）
        BigDecimal hallWinnerCost = BigDecimal.ZERO;
        try {
            if (hallWinnerMapper != null) {
                String weekKey = currentWeekKey();
                QueryWrapper<HallWinner> hQw = new QueryWrapper<HallWinner>().eq("week_key", weekKey);
                if (merchantId != null) hQw.eq("merchant_id", merchantId);
                for (HallWinner hw : hallWinnerMapper.selectList(hQw)) {
                    if (hw.getAmount() != null) hallWinnerCost = hallWinnerCost.add(hw.getAmount());
                }
            }
        } catch (Exception e) {
            log.debug("hall_winner query skipped: {}", e.getMessage());
        }

        // 投流估算成本：CPC 实耗 + 本周实际中标星选费用按周期折算（最多按整周计）
        BigDecimal hallCostInPeriod = hallWinnerCost.compareTo(BigDecimal.ZERO) > 0
                ? hallWinnerCost.multiply(BigDecimal.valueOf(Math.min(days, 7)))
                .divide(BigDecimal.valueOf(7), 2, RoundingMode.HALF_UP)
                : BigDecimal.ZERO;
        BigDecimal totalBidCost = cpcSpend.add(hallCostInPeriod);

        Double roi = totalBidCost.compareTo(BigDecimal.ZERO) > 0
                ? paidGmv.divide(totalBidCost, 2, RoundingMode.HALF_UP).doubleValue()
                : null;

        Map<String, Object> m = new LinkedHashMap<>();
        m.put("paidImpressions", paidImp);
        m.put("paidImpressionUv", paidImpUv.size());
        m.put("paidEnters", paidEnt);
        m.put("paidEnterUv", paidEntUv.size());
        m.put("paidOrders", paidOrders);
        m.put("paidBuyerUv", paidBuyerUv.size());
        m.put("paidGmv", scale2(paidGmv));
        m.put("paidCtr", calcRate(paidEntUv.size(), paidImpUv.size()));
        m.put("paidPurchaseRate", calcRate(paidBuyerUv.size(), paidEntUv.size()));
        m.put("cpcSpend", scale2(cpcSpend));
        m.put("hallCurrentOffer", scale2(hallWinnerCost));
        m.put("estimatedCost", scale2(totalBidCost));
        m.put("roi", roi);
        return m;
    }

    private List<Map<String, Object>> buildMerchantRanking(List<Merchant> merchants, Map<Long, String> nameMap, int days) {
        LocalDateTime since = LocalDate.now().minusDays(days - 1L).atStartOfDay();
        List<ShopTrafficEvent> events = trafficMapper.selectList(
                new QueryWrapper<ShopTrafficEvent>().ge("created_at", since));
        List<Orders> orders = ordersMapper.selectList(
                new QueryWrapper<Orders>().ge("created_at", since).notIn("status", EXCLUDED_ORDER_STATUS));

        Map<Long, MerchantRankAcc> map = new LinkedHashMap<>();
        for (Merchant m : merchants) {
            map.put(m.getId(), new MerchantRankAcc(m.getId(), m.getShopName()));
        }

        for (ShopTrafficEvent e : events) {
            if (e.getMerchantId() == null) continue;
            MerchantRankAcc acc = map.computeIfAbsent(e.getMerchantId(),
                    id -> new MerchantRankAcc(id, nameMap.getOrDefault(id, "商家#" + id)));
            String vk = e.getVisitorKey() != null ? e.getVisitorKey() : ("ev:" + e.getId());
            if ("IMPRESSION".equals(e.getEventType())) {
                acc.impressions++;
                acc.impUvs.add(vk);
            } else if ("ENTER".equals(e.getEventType())) {
                acc.enters++;
                acc.entUvs.add(vk);
                acc.sourceEnters.merge(normalizeSource(e.getSource()), 1L, Long::sum);
            }
        }
        for (Orders o : orders) {
            if (o.getMerchantId() == null) continue;
            MerchantRankAcc acc = map.computeIfAbsent(o.getMerchantId(),
                    id -> new MerchantRankAcc(id, nameMap.getOrDefault(id, "商家#" + id)));
            acc.orderCount++;
            acc.buyerUvs.add(o.getUserId() != null ? "u:" + o.getUserId() : "o:" + o.getId());
            acc.gmv = acc.gmv.add(o.getPayAmount() != null ? o.getPayAmount() : BigDecimal.ZERO);
        }

        List<Map<String, Object>> rows = new ArrayList<>();
        for (MerchantRankAcc acc : map.values()) {
            String topSrc = acc.sourceEnters.entrySet().stream()
                    .max(Map.Entry.comparingByValue())
                    .map(en -> SOURCE_LABELS.getOrDefault(en.getKey(), en.getKey()))
                    .orElse("—");
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("merchantId", acc.merchantId);
            r.put("shopName", acc.shopName);
            r.put("impressions", acc.impressions);
            r.put("impressionUv", acc.impUvs.size());
            r.put("enters", acc.enters);
            r.put("enterUv", acc.entUvs.size());
            r.put("enterRate", calcRate(acc.entUvs.size(), acc.impUvs.size()));
            r.put("orderCount", acc.orderCount);
            r.put("buyerUv", acc.buyerUvs.size());
            r.put("purchaseRate", calcRate(acc.buyerUvs.size(), acc.entUvs.size()));
            r.put("gmv", scale2(acc.gmv));
            r.put("topSource", topSrc);
            rows.add(r);
        }

        rows.sort((a, b) -> {
            int c1 = Long.compare(((Number) b.get("enters")).longValue(), ((Number) a.get("enters")).longValue());
            if (c1 != 0) return c1;
            return ((BigDecimal) b.get("gmv")).compareTo((BigDecimal) a.get("gmv"));
        });
        return rows;
    }

    /* ================= 辅助工具 ================= */

    private Map<String, Object> funnelItem(String step, long uv, long pv, double rate) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("step", step);
        m.put("uv", uv);
        m.put("pv", pv);
        m.put("rate", rate);
        return m;
    }

    private int normalizeDays(int days) {
        if (days <= 1) return 1;
        if (days <= 7) return 7;
        return 30;
    }

    private String normalizeEventType(String t) {
        if (t == null) return "IMPRESSION";
        String up = t.trim().toUpperCase(Locale.ROOT);
        return VALID_EVENTS.contains(up) ? up : "IMPRESSION";
    }

    private String normalizeSource(String s) {
        if (s == null || s.isBlank()) return "DIRECT";
        String up = s.trim().toUpperCase(Locale.ROOT);
        return SOURCE_LABELS.containsKey(up) ? up : "DIRECT";
    }

    private String resolveVisitorKey(Long userId, String clientKey, String clientIp) {
        if (userId != null) return "u:" + userId;
        if (clientKey != null && !clientKey.isBlank()) {
            String trimmed = clientKey.trim();
            // 匿名访客标识统一加 anon: 前缀，防止伪造 u:{userId} 污染已登录用户归因与 UV
            String prefixed = trimmed.startsWith("anon:") ? trimmed : ("anon:" + trimmed);
            return prefixed.length() > 60 ? prefixed.substring(0, 60) : prefixed;
        }
        return "ip:" + (clientIp != null ? clientIp : "anon");
    }

    private double calcRate(long num, long den) {
        if (den <= 0 || num <= 0) return 0.0;
        double pct = (double) num * 100.0 / (double) den;
        if (pct > 100.0) pct = 100.0;
        return Math.round(pct * 10.0) / 10.0;
    }

    private BigDecimal scale2(BigDecimal v) {
        return (v == null ? BigDecimal.ZERO : v).setScale(2, RoundingMode.HALF_UP);
    }

    private String currentWeekKey() {
        LocalDate now = LocalDate.now();
        WeekFields wf = WeekFields.ISO;
        return String.format("%d-W%02d", now.get(wf.weekBasedYear()), now.get(wf.weekOfWeekBasedYear()));
    }

    private static class ChannelAcc {
        final String source;
        long impressions;
        long enters;
        long cartAdds;
        long orderCount;
        BigDecimal gmv = BigDecimal.ZERO;
        final Set<String> impressionUvs = new HashSet<>();
        final Set<String> enterUvs = new HashSet<>();
        final Set<String> buyerUvs = new HashSet<>();

        ChannelAcc(String source) {
            this.source = source;
        }
    }

    private static class DishAcc {
        final Long dishId;
        final String dishName;
        final Long merchantId;
        long orderQty;
        BigDecimal salesAmount = BigDecimal.ZERO;
        final Set<Long> orderIds = new HashSet<>();
        final Set<String> buyerUvs = new HashSet<>();

        DishAcc(Long dishId, String dishName, Long merchantId) {
            this.dishId = dishId;
            this.dishName = dishName;
            this.merchantId = merchantId;
        }
    }

    private static class MerchantRankAcc {
        final Long merchantId;
        final String shopName;
        long impressions;
        long enters;
        long orderCount;
        BigDecimal gmv = BigDecimal.ZERO;
        final Set<String> impUvs = new HashSet<>();
        final Set<String> entUvs = new HashSet<>();
        final Set<String> buyerUvs = new HashSet<>();
        final Map<String, Long> sourceEnters = new HashMap<>();

        MerchantRankAcc(Long merchantId, String shopName) {
            this.merchantId = merchantId;
            this.shopName = shopName;
        }
    }
}
