package com.waimai.service;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.waimai.common.cache.HotCache;
import com.waimai.common.exception.BizException;
import com.waimai.common.result.ResultCode;
import com.waimai.common.util.BatchLoaders;
import com.waimai.common.util.GeoUtil;
import com.waimai.common.util.SensitiveWordUtil;
import com.waimai.dto.WebDTO;
import com.waimai.entity.*;
import com.waimai.mapper.*;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class MerchantService {

    private final MerchantMapper merchantMapper;
    private final MerchantCategoryMapper categoryMapper;
    private final DishMapper dishMapper;
    private final DishCategoryMapper dishCategoryMapper;
    private final OrdersMapper ordersMapper;
    private final OrderItemMapper orderItemMapper;
    private final UserService userService;
    private final BidService bidService;
    private final PricingService pricingService;
    private final CouponMapper couponMapper;

    @Autowired(required = false)
    private HotCache hotCache;

    private static String gridKey(Double lng, Double lat) {
        if (lng == null || lat == null) return "none";
        return String.format(Locale.ROOT, "%.3f,%.3f", lng, lat);
    }

    public void evictMerchantCache() {
        if (hotCache != null) hotCache.evictPrefixAfterCommit("merchant:");
    }

    /* ---------- 用户侧 ---------- */

    /** 首页：分类 + 附近商家（15s 网格级 L1 缓存） */
    public Map<String, Object> home(Double lng, Double lat) {
        String key = "merchant:home:" + gridKey(lng, lat);
        if (hotCache != null) {
            return hotCache.getOrLoad(key, 15_000L, () -> loadHome(lng, lat));
        }
        return loadHome(lng, lat);
    }

    private Map<String, Object> loadHome(Double lng, Double lat) {
        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("categories", categoryOptions());
        resp.put("merchants", nearbyList(lng, lat, null, "综合", 1, 20));
        return resp;
    }

    /** 商户经营分类列表（供店铺设置选择，5 分钟 L1 缓存） */
    public List<MerchantCategory> categoryOptions() {
        if (hotCache != null) {
            return hotCache.getOrLoad("merchant:categories", 300_000L,
                    () -> categoryMapper.selectList(new QueryWrapper<MerchantCategory>().orderByAsc("sort")));
        }
        return categoryMapper.selectList(new QueryWrapper<MerchantCategory>().orderByAsc("sort"));
    }

    /** 商家列表（含竞价广告位，sortType=keyword 时启用竞价） */
    public Map<String, Object> list(Double lng, Double lat, Integer categoryId, String keyword,
                                    String sortType, int page, int size) {
        boolean hasKeyword = keyword != null && !keyword.isBlank();
        if (hasKeyword) {
            Long uid = UserContextUserId();
            if (uid != null) userService.saveSearch(uid, keyword);
        } else if (hotCache != null) {
            int safePage = Math.min(Math.max(1, page), 100_000);
            int safeSize = Math.min(Math.max(1, size), 100);
            String key = "merchant:list:" + gridKey(lng, lat) + ":" + categoryId + ":"
                    + (sortType == null ? "" : sortType) + ":" + safePage + ":" + safeSize;
            return hotCache.getOrLoad(key, 10_000L, () -> computeList(lng, lat, categoryId, null, sortType, safePage, safeSize));
        }
        return computeList(lng, lat, categoryId, keyword, sortType, page, size);
    }

    private Map<String, Object> computeList(Double lng, Double lat, Integer categoryId, String keyword,
                                            String sortType, int page, int size) {
        QueryWrapper<Merchant> qw = new QueryWrapper<Merchant>()
                .eq("audit_status", 1)
                .eq("open_status", 1)
                .eq(categoryId != null, "category_id", categoryId);
        if (keyword != null && !keyword.isBlank()) {
            // 商家名或菜品名匹配
            List<Long> dishMerchantIds = dishMapper.selectList(new QueryWrapper<Dish>()
                            .eq("status", 1).like("name", keyword))
                    .stream().map(Dish::getMerchantId).distinct().toList();
            qw.and(w -> w.like("shop_name", keyword)
                    .or(dishMerchantIds.size() > 0, w2 -> w2.in("id", dishMerchantIds)));
        }
        // 地理范围粗筛：包围盒半径取「平台默认范围」与「商家可设上限」的较大者，
        // 保证自定义了更大配送范围的商家不会被粗筛提前筛掉（精确过滤在下面按各自半径做）
        if (lng != null && lat != null) {
            double boxKm = Math.max(pricingService.defaultRadiusKm(), PricingService.MAX_RADIUS_KM);
            double dLat = boxKm / 111.0;
            double dLng = boxKm / (111.0 * Math.max(0.2, Math.cos(Math.toRadians(lat))));
            qw.between("lng", lng - dLng, lng + dLng)
              .between("lat", lat - dLat, lat + dLat);
        }
        List<Merchant> all = merchantMapper.selectList(qw);
        Map<Integer, String> catNameMap = loadCategoryNameMap();

        // 计算距离与排序
        List<Map<String, Object>> natural = new ArrayList<>();
        double maxSales = all.stream().mapToDouble(Merchant::getMonthlySales).max().orElse(1);
        for (Merchant m : all) {
            // 超出配送范围的商家：首页/列表都不展示（服务端统一把关，前端不用再判）
            if (!inDeliveryRange(m, lng, lat)) continue;
            Map<String, Object> vo = toVo(m, lng, lat, catNameMap);
            double quality = 0.6 * GeoUtil.normalize(m.getMonthlySales(), 0, maxSales)
                    + 0.4 * (m.getRating().doubleValue() / 5.0);
            double decay = lng == null || lat == null ? 1.0
                    : GeoUtil.distanceDecay(((Number) vo.get("distanceKm")).doubleValue());
            double score = quality * decay;
            vo.put("score", score);
            natural.add(vo);
        }
        if ("rating".equals(sortType)) {
            natural.sort((a, b) -> Double.compare(
                    ((Number) b.getOrDefault("rating", 0)).doubleValue(),
                    ((Number) a.getOrDefault("rating", 0)).doubleValue()));
        }
        else if ("sales".equals(sortType)) natural.sort((a, b) -> Long.compare(((Number) b.get("monthlySales")).longValue(), ((Number) a.get("monthlySales")).longValue()));
        else if ("distance".equals(sortType)) natural.sort(Comparator.comparingDouble(a -> ((Number) a.get("distanceKm")).doubleValue()));
        else natural.sort((a, b) -> Double.compare(((Number) b.get("score")).doubleValue(), ((Number) a.get("score")).doubleValue()));

        // 竞价广告位：仅关键词搜索（批量查商户避免 N+1）
        List<Map<String, Object>> ads = new ArrayList<>();
        if (keyword != null && !keyword.isBlank()) {
            List<Map<String, Object>> rawAds = bidService.adsForKeyword(keyword, lng, lat, UserContextUserId());
            Set<Long> adMids = rawAds.stream()
                    .map(a -> ((Number) a.get("merchantId")).longValue())
                    .collect(Collectors.toSet());
            Map<Long, Merchant> adMerchantMap = BatchLoaders.mapById(merchantMapper, adMids, Merchant::getId);
            for (Map<String, Object> ad : rawAds) {
                Long mid = ((Number) ad.get("merchantId")).longValue();
                Merchant am = adMerchantMap.get(mid);
                if (am == null) continue;
                // 广告位同样受配送范围约束：超出范围强行展示会导致点进去也下不了单
                if (!inDeliveryRange(am, lng, lat)) continue;
                Map<String, Object> vo = toVo(am, lng, lat, catNameMap);
                vo.put("isAd", true);
                vo.put("adCampaignId", ad.get("campaignId"));
                vo.put("bid", ad.get("bid"));
                ads.add(vo);
            }
        }

        // 合并：广告插入第1/4/7位（0-based 0/3/6）
        List<Map<String, Object>> merged = new ArrayList<>();
        Set<Long> adMerchantIds = new HashSet<>();
        for (Map<String, Object> ad : ads) adMerchantIds.add(((Number) ad.get("id")).longValue());
        natural.removeIf(n -> adMerchantIds.contains(((Number) n.get("id")).longValue()));

        int[] adPositions = {0, 3, 6};
        int ai = 0, ni = 0;
        int maxLen = natural.size() + ads.size();
        for (int pos = 0; pos < maxLen; pos++) {
            if (ai < ads.size() && contains(adPositions, pos)) {
                merged.add(ads.get(ai++));
            } else if (ni < natural.size()) {
                merged.add(natural.get(ni++));
            } else if (ai < ads.size()) {
                merged.add(ads.get(ai++));
            }
        }

        // 分页（边界钳制，防止 page<=0、超大页码 int 溢出或 size<=0 导致负下标 / 除零异常）
        int safePage = Math.min(Math.max(1, page), 100_000);
        int safeSize = Math.min(Math.max(1, size), 100);
        int total = merged.size();
        long fromL = (long) (safePage - 1) * safeSize;
        int from = (int) Math.min(fromL, total);
        int to = (int) Math.min(fromL + safeSize, total);
        List<Map<String, Object>> pageRecords = new ArrayList<>(merged.subList(from, to));

        // 记录本页竞价广告曝光（clicked=0，不扣费，仅用于曝光留痕与统计）
        Long uid = UserContextUserId();
        for (int i = 0; i < pageRecords.size(); i++) {
            Map<String, Object> item = pageRecords.get(i);
            if (Boolean.TRUE.equals(item.get("isAd")) && item.get("adCampaignId") != null) {
                try {
                    long cid = ((Number) item.get("adCampaignId")).longValue();
                    bidService.log(cid, uid, from + i + 1, 0);
                } catch (Exception ignored) { }
            }
        }
        attachFeedExtras(pageRecords, keyword);
        return Map.of("records", pageRecords, "total", total, "pages", (total + safeSize - 1) / safeSize);
    }

    /**
     * 为列表页的商家批量补齐预览菜品（每店 Top 4）与生效优惠券（每店 Top 2），
     * 仅发起 2 次批量查询避免 N+1，支撑用户端首页与搜索页卡片流。
     * 当带搜索关键词时，确保命中关键词的菜品必选并放在最右侧展示。
     */
    private void attachFeedExtras(List<Map<String, Object>> records, String keyword) {
        if (records == null || records.isEmpty()) return;
        List<Long> ids = records.stream()
                .map(r -> r.get("id"))
                .filter(Objects::nonNull)
                .map(v -> ((Number) v).longValue())
                .distinct()
                .toList();
        if (ids.isEmpty()) return;

        String kw = keyword == null ? "" : keyword.trim().toLowerCase();

        // 1. 批量拉取上架菜品（按推荐与月销降序）
        List<Dish> dishes = dishMapper.selectList(new QueryWrapper<Dish>()
                .eq("status", 1)
                .in("merchant_id", ids)
                .orderByDesc("is_recommend")
                .orderByDesc("monthly_sales"));
        Map<Long, List<Dish>> allDishesByMerchant = new HashMap<>();
        for (Dish d : dishes) {
            allDishesByMerchant.computeIfAbsent(d.getMerchantId(), k -> new ArrayList<>()).add(d);
        }

        Map<Long, List<Map<String, Object>>> dishMap = new HashMap<>();
        for (Map.Entry<Long, List<Dish>> entry : allDishesByMerchant.entrySet()) {
            List<Dish> list = entry.getValue();
            List<Dish> matched = new ArrayList<>();
            List<Dish> others = new ArrayList<>();
            for (Dish d : list) {
                boolean hit = !kw.isEmpty() && d.getName() != null && d.getName().toLowerCase().contains(kw);
                if (hit) matched.add(d);
                else others.add(d);
            }
            // 每店最多展示 4 道：有命中词时优先保留命中菜品，并把命中菜品排在最左侧（命中在左、非命中在右）
            List<Dish> pickedMatched = matched.size() > 4 ? matched.subList(0, 4) : matched;
            int remain = 4 - pickedMatched.size();
            List<Dish> pickedOthers = others.size() > remain ? others.subList(0, remain) : others;

            List<Map<String, Object>> bucket = new ArrayList<>(4);
            for (Dish d : pickedMatched) bucket.add(toPreviewDish(d, true));
            for (Dish d : pickedOthers) bucket.add(toPreviewDish(d, false));
            dishMap.put(entry.getKey(), bucket);
        }

        // 2. 批量拉取生效中的店铺优惠券，每家最多取 2 张
        LocalDateTime now = LocalDateTime.now();
        List<Coupon> coupons = couponMapper.selectList(new QueryWrapper<Coupon>()
                .eq("status", 1)
                .in("merchant_id", ids)
                .le("start_time", now)
                .ge("end_time", now)
                .orderByDesc("discount_amount"));
        Map<Long, List<Map<String, Object>>> couponMap = new HashMap<>();
        for (Coupon c : coupons) {
            List<Map<String, Object>> bucket = couponMap.computeIfAbsent(c.getMerchantId(), k -> new ArrayList<>());
            if (bucket.size() >= 2) continue;
            Map<String, Object> cm = new LinkedHashMap<>();
            cm.put("id", c.getId());
            cm.put("name", c.getName());
            cm.put("type", c.getType());
            cm.put("thresholdAmount", c.getThresholdAmount());
            cm.put("discountAmount", c.getDiscountAmount());
            cm.put("discountRate", c.getDiscountRate());
            bucket.add(cm);
        }

        for (Map<String, Object> rec : records) {
            Long mid = ((Number) rec.get("id")).longValue();
            rec.put("previewDishes", dishMap.getOrDefault(mid, List.of()));
            rec.put("coupons", couponMap.getOrDefault(mid, List.of()));
        }
    }

    private Map<String, Object> toPreviewDish(Dish d, boolean matched) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("id", d.getId());
        item.put("name", d.getName());
        item.put("image", d.getImage());
        item.put("price", d.getPrice());
        item.put("monthlySales", d.getMonthlySales());
        item.put("isRecommend", d.getIsRecommend());
        item.put("tags", d.getTags());
        item.put("stock", d.getStock());
        item.put("specsJson", d.getSpecsJson());
        item.put("matched", matched);
        return item;
    }

    private boolean contains(int[] arr, int v) {
        for (int a : arr) if (a == v) return true;
        return false;
    }

    private List<Map<String, Object>> nearbyList(Double lng, Double lat, Integer categoryId, String sortType, int page, int size) {
        return (List<Map<String, Object>>) list(lng, lat, categoryId, null, sortType, page, size).get("records");
    }

    private Long UserContextUserId() {
        return com.waimai.common.context.UserContext.userId();
    }

    /** 用户坐标是否落在商家配送范围内；无坐标时不做限制（否则没定位就看不到任何商家） */
    private boolean inDeliveryRange(Merchant m, Double lng, Double lat) {
        Double km = rawDistanceKm(m, lng, lat);
        return pricingService.inRange(m.getDeliveryRadiusKm(), km);
    }

    /** 商家 → 用户坐标的直线距离（km）；任一方缺坐标返回 null */
    private Double rawDistanceKm(Merchant m, Double lng, Double lat) {
        if (lng == null || lat == null || m.getLng() == null || m.getLat() == null) return null;
        return GeoUtil.distanceKm(lng, lat, m.getLng().doubleValue(), m.getLat().doubleValue());
    }

    /** 商家详情：商家 + 菜品分类 + 菜品（10s L1 缓存） */
    public Map<String, Object> detail(Long merchantId) {
        if (hotCache != null) {
            return hotCache.getOrLoad("merchant:detail:" + merchantId, 10_000L, () -> loadDetail(merchantId));
        }
        return loadDetail(merchantId);
    }

    private Map<String, Object> loadDetail(Long merchantId) {
        Merchant m = merchantMapper.selectById(merchantId);
        if (m == null || m.getAuditStatus() != 1) throw new BizException("商家不存在或未过审");
        Map<String, Object> vo = toVo(m, null, null, loadCategoryNameMap());
        List<DishCategory> cats = dishCategoryMapper.selectList(
                new QueryWrapper<DishCategory>().eq("merchant_id", merchantId).orderByAsc("sort"));
        List<Dish> dishes = dishMapper.selectList(new QueryWrapper<Dish>()
                .eq("merchant_id", merchantId).eq("status", 1).orderByDesc("is_recommend").orderByDesc("monthly_sales"));
        vo.put("categories", cats);
        vo.put("dishes", dishes);
        vo.put("coupons", couponBrief(merchantId));
        return vo;
    }

    private List<Map<String, Object>> couponBrief(Long merchantId) {
        LocalDateTime now = LocalDateTime.now();
        List<Coupon> list = couponMapper.selectList(new QueryWrapper<Coupon>()
                .eq("status", 1).in("merchant_id", 0L, merchantId)
                .le("start_time", now).ge("end_time", now));
        List<Map<String, Object>> result = new ArrayList<>(list.size());
        for (Coupon c : list) {
            result.add(Map.of("couponId", c.getId(), "name", c.getName(),
                    "type", c.getType(), "thresholdAmount", c.getThresholdAmount(),
                    "discountAmount", c.getDiscountAmount() == null ? 0 : c.getDiscountAmount(),
                    "discountRate", c.getDiscountRate() == null ? 0 : c.getDiscountRate()));
        }
        return result;
    }

    /* ---------- 商户侧 ---------- */

    public Map<String, Object> shopInfo(Long merchantUserId) {
        Merchant m = merchantOfUser(merchantUserId);
        return toVo(m, null, null);
    }

    public void updateShop(Long merchantUserId, WebDTO.ShopUpdateReq req) {
        Merchant m = merchantOfUser(merchantUserId);
        if (req.getShopName() != null) m.setShopName(req.getShopName());
        if (req.getNotice() != null) m.setNotice(SensitiveWordUtil.filter(req.getNotice()));
        if (req.getPhone() != null) m.setPhone(req.getPhone());
        if (req.getAddress() != null) m.setAddress(req.getAddress());
        if (req.getLogo() != null) m.setLogo(req.getLogo());
        if (req.getCategoryId() != null) m.setCategoryId(req.getCategoryId());
        if (req.getLng() != null) m.setLng(BigDecimal.valueOf(req.getLng()));
        if (req.getLat() != null) m.setLat(BigDecimal.valueOf(req.getLat()));
        if (req.getBusinessHours() != null) m.setBusinessHours(req.getBusinessHours());
        if (req.getMinOrderAmount() != null) {
            if (req.getMinOrderAmount() < 0) throw new BizException("起送价不能为负数");
            m.setMinOrderAmount(BigDecimal.valueOf(req.getMinOrderAmount()));
        }
        if (req.getDeliveryFee() != null) {
            if (req.getDeliveryFee() < 0) throw new BizException("配送费不能为负数");
            m.setDeliveryFee(BigDecimal.valueOf(req.getDeliveryFee()));
        }
        // 配送范围：<=0 视为「清空」，回落到平台默认值（MyBatis-Plus updateById 默认忽略 null，需显式清空）
        boolean clearDeliveryRadius = false;
        if (req.getDeliveryRadiusKm() != null) {
            double r = req.getDeliveryRadiusKm();
            if (r <= 0) {
                m.setDeliveryRadiusKm(null);
                clearDeliveryRadius = true;
            } else if (r < PricingService.MIN_RADIUS_KM || r > PricingService.MAX_RADIUS_KM) {
                throw new BizException("配送范围需在 " + PricingService.MIN_RADIUS_KM
                        + " ~ " + PricingService.MAX_RADIUS_KM + " km 之间");
            } else {
                m.setDeliveryRadiusKm(BigDecimal.valueOf(r));
            }
        }
        if (req.getPackageFee() != null) {
            if (req.getPackageFee() < 0) throw new BizException("打包费不能为负数");
            m.setPackageFee(BigDecimal.valueOf(req.getPackageFee()));
        }
        if (req.getFullReductionJson() != null) m.setFullReductionJson(req.getFullReductionJson());
        if (req.getOpenStatus() != null) {
            if (req.getOpenStatus() == 1 && (m.getAuditStatus() == null || m.getAuditStatus() != 1)) {
                throw new BizException(ResultCode.FORBIDDEN, "店铺尚未通过平台审核，暂不能切换为营业中");
            }
            m.setOpenStatus(req.getOpenStatus());
        }
        merchantMapper.updateById(m);
        if (clearDeliveryRadius) {
            merchantMapper.update(null, new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<Merchant>()
                    .eq(Merchant::getId, m.getId())
                    .set(Merchant::getDeliveryRadiusKm, null));
        }
        evictMerchantCache();
        if (hotCache != null) {
            hotCache.evictPrefixAfterCommit("hall:", "coupon:");
        }
    }

    public Map<String, Object> dashboard(Long merchantUserId) {
        Merchant m = merchantOfUser(merchantUserId);
        if (hotCache != null) {
            return hotCache.getOrLoad("merchant:dash:" + m.getId(), 10_000L, () -> loadDashboard(m));
        }
        return loadDashboard(m);
    }

    private Map<String, Object> loadDashboard(Merchant m) {
        LocalDate today = LocalDate.now();
        LocalDateTime sevenDaysStart = today.minusDays(6).atStartOfDay();
        // 单次轻投影查询取代原先 1+7=8 次逐日扫表，仅取统计所需 3 列
        List<Orders> recent = ordersMapper.selectList(new QueryWrapper<Orders>()
                .select("pay_amount", "created_at", "status")
                .eq("merchant_id", m.getId())
                .ge("created_at", sevenDaysStart)
                .in("status", "PAID", "ACCEPTED", "WAITING_PICKUP", "DELIVERING", "DELIVERED"));

        Map<LocalDate, double[]> dayStats = new LinkedHashMap<>();
        for (int i = 6; i >= 0; i--) {
            dayStats.put(today.minusDays(i), new double[]{0.0, 0.0});
        }
        for (Orders o : recent) {
            if (o.getCreatedAt() == null) continue;
            double[] bucket = dayStats.get(o.getCreatedAt().toLocalDate());
            if (bucket != null) {
                bucket[0] += o.getPayAmount() == null ? 0.0 : o.getPayAmount().doubleValue();
                bucket[1] += 1;
            }
        }
        double[] todayStat = dayStats.get(today);
        double gmv = todayStat[0];
        int todayCount = (int) todayStat[1];

        long pending = ordersMapper.selectCount(new QueryWrapper<Orders>()
                .eq("merchant_id", m.getId()).eq("status", "PAID"));

        List<Map<String, Object>> trend = new ArrayList<>(7);
        dayStats.forEach((d, stat) -> trend.add(Map.of(
                "date", d.toString(), "amount", stat[0], "count", (int) stat[1])));

        // 热销菜品 Top5：SQL GROUP BY 下推，不再把历史全量 order_item 拉进 JVM 内存
        List<Map<String, Object>> hotRows = orderItemMapper.selectMaps(new QueryWrapper<OrderItem>()
                .select("dish_name AS dishName", "SUM(quantity) AS cnt")
                .inSql("order_id", "SELECT id FROM orders WHERE merchant_id=" + m.getId()
                        + " AND status IN ('PAID','ACCEPTED','WAITING_PICKUP','DELIVERING','DELIVERED')")
                .groupBy("dish_name")
                .orderByDesc("cnt")
                .last("LIMIT 5"));
        List<Map<String, Object>> hot = new ArrayList<>(hotRows == null ? 0 : hotRows.size());
        if (hotRows != null) {
            for (Map<String, Object> row : hotRows) {
                if (row == null) continue;
                Object name = row.get("dishName") != null ? row.get("dishName")
                        : (row.get("dishname") != null ? row.get("dishname") : row.get("dish_name"));
                Object cnt = row.get("cnt");
                if (name != null) {
                    hot.add(Map.of("dishName", String.valueOf(name),
                            "count", cnt instanceof Number n ? n.intValue() : 0));
                }
            }
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("todayGmv", gmv);
        out.put("todayOrders", todayCount);
        out.put("pendingOrders", pending);
        out.put("rating", m.getRating() == null ? 5.0 : m.getRating().doubleValue());
        out.put("openStatus", m.getOpenStatus());
        out.put("trend", trend);
        out.put("hotDishes", hot);
        return out;
    }

    public Merchant merchantOfUser(Long merchantUserId) {
        Merchant m = merchantMapper.selectOne(new QueryWrapper<Merchant>().eq("user_id", merchantUserId));
        if (m == null) throw new BizException(ResultCode.FORBIDDEN, "非商户账号");
        return m;
    }

    private Map<Integer, String> loadCategoryNameMap() {
        List<MerchantCategory> cats = categoryOptions();
        if (cats == null || cats.isEmpty()) return Collections.emptyMap();
        Map<Integer, String> map = new HashMap<>(cats.size());
        for (MerchantCategory c : cats) {
            if (c.getId() != null) map.put(c.getId(), c.getName() == null ? "" : c.getName());
        }
        return map;
    }

    private Map<String, Object> toVo(Merchant m, Double lng, Double lat) {
        return toVo(m, lng, lat, null);
    }

    private Map<String, Object> toVo(Merchant m, Double lng, Double lat, Map<Integer, String> catNameMap) {
        Map<String, Object> vo = new LinkedHashMap<>();
        vo.put("id", m.getId());
        vo.put("shopName", m.getShopName());
        vo.put("categoryId", m.getCategoryId());
        String catName;
        if (catNameMap != null) {
            catName = m.getCategoryId() == null ? "" : catNameMap.getOrDefault(m.getCategoryId(), "");
        } else {
            MerchantCategory cat = m.getCategoryId() == null ? null : categoryMapper.selectById(m.getCategoryId());
            catName = cat == null ? "" : cat.getName();
        }
        vo.put("categoryName", catName);
        vo.put("logo", m.getLogo());
        vo.put("cover", m.getCover());
        vo.put("notice", m.getNotice());
        vo.put("phone", m.getPhone());
        vo.put("address", m.getAddress());
        vo.put("lng", m.getLng());
        vo.put("lat", m.getLat());
        vo.put("businessHours", m.getBusinessHours());
        vo.put("minOrderAmount", m.getMinOrderAmount());
        // 配送费按「当前用户 → 商家」的距离动态算；没有坐标时退回起步费
        Double km = rawDistanceKm(m, lng, lat);
        vo.put("deliveryFee", pricingService.deliveryFee(km == null ? 0 : km));
        vo.put("deliveryRadiusKm", pricingService.radiusOf(m.getDeliveryRadiusKm()));
        vo.put("packageFee", m.getPackageFee());
        vo.put("fullReductionJson", m.getFullReductionJson());
        vo.put("rating", m.getRating());
        vo.put("monthlySales", m.getMonthlySales());
        vo.put("openStatus", m.getOpenStatus());
        vo.put("auditStatus", m.getAuditStatus());
        if (km != null) {
            vo.put("distanceKm", Math.round(km * 10) / 10.0);
            vo.put("etaMinutes", Math.max(18, (int) Math.round(18 + km * 6)));
            vo.put("inRange", pricingService.inRange(m.getDeliveryRadiusKm(), km));
        } else {
            vo.put("distanceKm", 0);
            vo.put("etaMinutes", 25);
            vo.put("inRange", true);
        }
        return vo;
    }
}
