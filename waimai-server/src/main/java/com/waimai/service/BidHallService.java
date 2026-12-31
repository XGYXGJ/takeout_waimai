package com.waimai.service;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.waimai.common.cache.HotCache;
import com.waimai.common.exception.BizException;
import com.waimai.common.util.BatchLoaders;
import com.waimai.common.util.GeoUtil;
import com.waimai.entity.*;
import com.waimai.mapper.*;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.WeekFields;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * 本周当选（原竞价大厅）：以城市为单位，每周每城固定前 3 个首页/星选专场展示位。
 *
 * 规则：
 * 1. 按城市独立分榜，用户端只展示当前城市的本周当选前三名；
 * 2. 商户出价只能竞选【下周】展示位（密封竞价：商户端不展示其他商户的出价金额，只展示实时排名与是否入围前 3）；
 * 3. 本周当选商户可在展示位自由选择最多 3 道在售招牌菜（默认按月销量最高 3 道）；
 * 4. 每周一凌晨自动将新一周（上周参与下周竞选的出价）按城市 Top 3 固化为当周当选名单（hall_winner）；
 * 5. 同步提供星选渠道（STAR_HALL）点击进入人数、加购、下单转化率与分门店漏斗分析。
 */
@Service
@RequiredArgsConstructor
public class BidHallService {

    /** 每周每城展示位数 */
    public static final int SLOTS = 3;

    /** 招牌菜展示数量上限 */
    public static final int MAX_SHOWCASE_DISHES = 3;

    /** 单次出价上限（元/周） */
    private static final double MAX_AMOUNT = 99999;

    private static final String DEFAULT_CITY = "默认城市";
    /** 匹配地级市名，排除“农贸市场/市区/市民/市内/市政/市集”等误命中 */
    private static final Pattern CITY_PATTERN = Pattern.compile("(?:省|自治区)?([\\u4e00-\\u9fa5]{2,6}?市)(?![场区民内政集])");
    private static final Set<String> EXCLUDED_ORDER_STATUS = Set.of("PENDING_PAYMENT", "CANCELLED", "REFUNDED");
    private static final DateTimeFormatter MD_FMT = DateTimeFormatter.ofPattern("MM-dd");

    private final HallOfferMapper offerMapper;
    private final HallWinnerMapper winnerMapper;
    private final MerchantMapper merchantMapper;
    private final DishMapper dishMapper;
    private final ShopTrafficEventMapper trafficMapper;
    private final OrdersMapper ordersMapper;
    private final SysConfigService sysConfigService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private WalletService walletService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private NotificationService notificationService;

    @Autowired(required = false)
    private org.springframework.beans.factory.ObjectProvider<BidHallService> selfProvider;

    @Autowired(required = false)
    private HotCache hotCache;

    private void evictHallCache() {
        if (hotCache != null) hotCache.evictPrefixAfterCommit("hall:");
    }

    /** 进程内一次性标记：避免每次首页请求重复扫表补全历史空城市 */
    private volatile boolean cityBackfilled = false;
    /** 按 weekKey 维度的互斥锁，防止换周瞬间并发结算撞 uk_week_city_rank */
    private final ConcurrentHashMap<String, Object> weekSettleLocks = new ConcurrentHashMap<>();
    /** 按 weekKey:city 维度缓存已确认结算/无需结算的城市，防止单城有数据时跳过其他城市懒结算 */
    private final Set<String> settledWeekCities = ConcurrentHashMap.newKeySet();

    private int currentSlots() {
        return Math.max(1, Math.min(6, sysConfigService.getInt("bid.hall.slots", SLOTS)));
    }

    private double minOfferAmount() {
        return Math.max(1.0, sysConfigService.getDouble("bid.hall.min_amount", 50.0));
    }

    private double maxOfferAmount() {
        double min = minOfferAmount();
        return Math.max(min, sysConfigService.getDouble("bid.hall.max_amount", MAX_AMOUNT));
    }

    /* ---------- 周标识 ---------- */

    /** 当前自然周标识，ISO 周（周一为一周开始），如 2026-W51 */
    public String currentWeekKey() {
        return weekKeyOf(LocalDate.now());
    }

    /** 下一自然周标识（商户出价目标周） */
    public String nextWeekKey() {
        return weekKeyOf(LocalDate.now().plusWeeks(1));
    }

    public String lastWeekKey() {
        return weekKeyOf(LocalDate.now().minusWeeks(1));
    }

    private String weekKeyOf(LocalDate date) {
        int year = date.get(WeekFields.ISO.weekBasedYear());
        int week = date.get(WeekFields.ISO.weekOfWeekBasedYear());
        return String.format("%d-W%02d", year, week);
    }

    /* ---------- 城市解析 ---------- */

    public String normalizeCity(String raw) {
        if (raw == null || raw.isBlank()) return null;
        String s = raw.trim();
        if (DEFAULT_CITY.equals(s)) return DEFAULT_CITY;
        Matcher m = CITY_PATTERN.matcher(s);
        if (m.find()) {
            String hit = m.group(1);
            // 去除可能误粘连的省名，如 "广东省广州市" -> "广州市"
            int idx = hit.lastIndexOf('省');
            if (idx >= 0 && idx + 1 < hit.length()) hit = hit.substring(idx + 1);
            return hit;
        }
        // 纯中文 2~4 字简称才补齐“市”；普通街道地址或区/县/镇等无法识别为城市名的字符串返回 null，交由坐标推算
        if (s.matches("^[\\u4e00-\\u9fa5]{2,4}$")
                && !s.endsWith("市")
                && !s.endsWith("区")
                && !s.endsWith("县")
                && !s.endsWith("旗")
                && !s.endsWith("镇")
                && !s.endsWith("路")
                && !s.endsWith("街")
                && !s.endsWith("道")
                && !s.endsWith("村")
                && !s.endsWith("巷")
                && !s.endsWith("号")) {
            return s + "市";
        }
        return null;
    }

    /** 根据商户地址/坐标提取所属城市 */
    public String cityOf(Merchant m) {
        if (m == null) return DEFAULT_CITY;
        String byAddr = normalizeCity(m.getAddress());
        if (byAddr != null && !byAddr.isBlank()) return byAddr;
        if (m.getLng() != null && m.getLat() != null) {
            String byCoord = guessCityByCoord(m.getLng().doubleValue(), m.getLat().doubleValue());
            if (byCoord != null) return byCoord;
        }
        return DEFAULT_CITY;
    }

    private String guessCityByCoord(double lng, double lat) {
        if (lat >= 39.4 && lat <= 41.1 && lng >= 115.4 && lng <= 117.6) return "北京市";
        if (lat >= 30.6 && lat <= 31.9 && lng >= 120.8 && lng <= 122.2) return "上海市";
        if (lat >= 22.8 && lat <= 23.9 && lng >= 112.9 && lng <= 114.1) return "广州市";
        if (lat >= 22.4 && lat <= 22.85 && lng >= 113.7 && lng <= 114.65) return "深圳市";
        if (lat >= 29.9 && lat <= 30.6 && lng >= 119.7 && lng <= 120.7) return "杭州市";
        if (lat >= 30.2 && lat <= 31.1 && lng >= 103.5 && lng <= 104.6) return "成都市";
        if (lat >= 30.2 && lat <= 31.1 && lng >= 113.7 && lng <= 114.8) return "武汉市";
        if (lat >= 21.4 && lat <= 22.7 && lng >= 111.2 && lng <= 112.4) return "阳江市";
        return null;
    }

    /** 推断用户当前所在城市：优先显式传参 -> 最近营业商户所属城市 -> 坐标推算 -> 当前有星选的默认城市 */
    private String resolveUserCity(String cityParam, Double lng, Double lat) {
        String explicit = normalizeCity(cityParam);
        if (explicit != null && !explicit.isBlank()) return explicit;

        if (lng != null && lat != null) {
            List<Merchant> open = merchantMapper.selectList(
                    new QueryWrapper<Merchant>().eq("audit_status", 1).eq("open_status", 1));
            Merchant nearest = null;
            double bestDist = Double.MAX_VALUE;
            for (Merchant m : open) {
                if (m.getLng() == null || m.getLat() == null) continue;
                double d = GeoUtil.distanceKm(lng, lat, m.getLng().doubleValue(), m.getLat().doubleValue());
                if (d < bestDist) {
                    bestDist = d;
                    nearest = m;
                }
            }
            if (nearest != null && bestDist <= 60.0) {
                return cityOf(nearest);
            }
            String guessed = guessCityByCoord(lng, lat);
            if (guessed != null) return guessed;
        }

        // 无定位时取当前周当选记录最多的城市
        List<HallWinner> cur = winnerMapper.selectList(new QueryWrapper<HallWinner>()
                .eq("week_key", currentWeekKey()).orderByAsc("rank_no"));
        if (!cur.isEmpty() && cur.get(0).getCity() != null && !cur.get(0).getCity().isBlank()) {
            return cur.get(0).getCity();
        }
        return DEFAULT_CITY;
    }

    /**
     * 平滑迁移：
     * 1) 进程内仅执行一次：给历史没有填充城市的 hall_offer / hall_winner 补全所属城市；
     * 2) 仅在首次进入新自然周时检查一次：若当前周 hall_winner 尚未结算但 hall_offer 已有当前周出价，
     *    在按 weekKey 加锁的幂等保护下按城市 Top 3 固化到 hall_winner。
     */
    private void ensureCityAndCurrentWeekReady() {
        ensureCityAndCurrentWeekReady(null);
    }

    /**
     * 平滑迁移：
     * 1) 进程内仅执行一次：给历史没有填充城市的 hall_offer / hall_winner 补全所属城市；
     * 2) 按 week_key + city 维度懒结算：避免单城已有当选记录时跳过其他城市的换周结算。
     */
    private void ensureCityAndCurrentWeekReady(String targetCity) {
        if (!cityBackfilled) {
            synchronized (this) {
                if (!cityBackfilled) {
                    List<HallOffer> unTaggedOffers = offerMapper.selectList(new QueryWrapper<HallOffer>()
                            .and(w -> w.isNull("city").or().eq("city", "").or().eq("city", DEFAULT_CITY)));
                    List<HallWinner> unTaggedWinners = winnerMapper.selectList(new QueryWrapper<HallWinner>()
                            .and(w -> w.isNull("city").or().eq("city", "").or().eq("city", DEFAULT_CITY)));
                    Set<Long> backfillMids = new HashSet<>();
                    unTaggedOffers.forEach(o -> { if (o.getMerchantId() != null) backfillMids.add(o.getMerchantId()); });
                    unTaggedWinners.forEach(w -> { if (w.getMerchantId() != null) backfillMids.add(w.getMerchantId()); });
                    Map<Long, Merchant> backfillMMap = loadMerchantMap(backfillMids);
                    for (HallOffer o : unTaggedOffers) {
                        String c = cityOf(backfillMMap.get(o.getMerchantId()));
                        if (!c.equals(o.getCity())) {
                            o.setCity(c);
                            offerMapper.updateById(o);
                        }
                    }
                    for (HallWinner w : unTaggedWinners) {
                        String c = cityOf(backfillMMap.get(w.getMerchantId()));
                        if (!c.equals(w.getCity())) {
                            w.setCity(c);
                            winnerMapper.updateById(w);
                        }
                    }
                    cityBackfilled = true;
                }
            }
        }

        String curWeek = currentWeekKey();
        String cacheKey = curWeek + ":" + (targetCity == null || targetCity.isBlank() ? "*" : targetCity);
        if (!settledWeekCities.contains(cacheKey)) {
            Object lock = weekSettleLocks.computeIfAbsent(curWeek, k -> new Object());
            synchronized (lock) {
                if (!settledWeekCities.contains(cacheKey)) {
                    if (targetCity != null && !targetCity.isBlank()) {
                        Long cityWinCnt = winnerMapper.selectCount(new QueryWrapper<HallWinner>()
                                .eq("week_key", curWeek).eq("city", targetCity));
                        if (cityWinCnt == null || cityWinCnt == 0) {
                            Long cityOfferCnt = offerMapper.selectCount(new QueryWrapper<HallOffer>()
                                    .eq("week_key", curWeek).eq("city", targetCity));
                            if (cityOfferCnt != null && cityOfferCnt > 0) {
                                BidHallService self = selfProvider != null ? selfProvider.getIfAvailable() : null;
                                (self != null ? self : this).settleWeek(curWeek);
                            }
                        }
                        settledWeekCities.add(cacheKey);
                    } else {
                        // 无指定城市时，对比本周出价城市集合与已结算城市集合，只要存在漏结城市即触发结算
                        List<HallOffer> offers = offerMapper.selectList(new QueryWrapper<HallOffer>()
                                .eq("week_key", curWeek).select("city"));
                        Set<String> offerCities = offers.stream()
                                .map(HallOffer::getCity)
                                .filter(c -> c != null && !c.isBlank())
                                .collect(Collectors.toSet());
                        if (!offerCities.isEmpty()) {
                            List<HallWinner> winners = winnerMapper.selectList(new QueryWrapper<HallWinner>()
                                    .eq("week_key", curWeek).select("city"));
                            Set<String> winnerCities = winners.stream()
                                    .map(HallWinner::getCity)
                                    .filter(c -> c != null && !c.isBlank())
                                    .collect(Collectors.toSet());
                            if (!winnerCities.containsAll(offerCities)) {
                                BidHallService self = selfProvider != null ? selfProvider.getIfAvailable() : null;
                                (self != null ? self : this).settleWeek(curWeek);
                            }
                            for (String c : offerCities) {
                                settledWeekCities.add(curWeek + ":" + c);
                            }
                        }
                        settledWeekCities.add(cacheKey);
                    }
                }
            }
        }
    }

    /* ---------- 商户端 ---------- */

    /**
     * 商户视角「本周当选 + 下周公开竞选」：
     * - 严格校验调用方商户审核状态（audit_status = 1），未过审商户不可窥探同城竞品出价；
     * - 严格限定在当前商户所属城市，且统一过滤已驳回/未过审商家，保持与周结算口径完全一致。
     */
    public Map<String, Object> merchantView(Long merchantUserId) {
        Merchant m = merchantOf(merchantUserId);
        if (!Integer.valueOf(1).equals(m.getAuditStatus())) {
            throw new BizException(com.waimai.common.result.ResultCode.FORBIDDEN, "商户审核通过后方可参与或查看星选竞价大厅");
        }
        if (hotCache != null) {
            return hotCache.getOrLoad("hall:merchant:" + m.getId(), 10_000L, () -> loadMerchantView(m));
        }
        return loadMerchantView(m);
    }

    private Map<String, Object> loadMerchantView(Merchant m) {
        String city = cityOf(m);
        ensureCityAndCurrentWeekReady(city);
        String curWeek = currentWeekKey();
        String nextWeek = nextWeekKey();
        int slots = currentSlots();

        // 1) 本周本城当选名单（批量预加载商户并过滤已驳回/删除商家）
        List<HallWinner> curWinners = winnerMapper.selectList(new QueryWrapper<HallWinner>()
                .eq("week_key", curWeek)
                .eq("city", city)
                .orderByAsc("rank_no"));
        Map<Long, Merchant> winnerMerchantMap = loadMerchantMap(curWinners.stream()
                .map(HallWinner::getMerchantId).filter(Objects::nonNull).collect(Collectors.toSet()));
        HallWinner myWin = curWinners.stream()
                .filter(w -> w.getMerchantId().equals(m.getId()))
                .findFirst().orElse(null);

        List<Map<String, Object>> curWinnerVos = new ArrayList<>();
        for (HallWinner w : curWinners) {
            Merchant wm = winnerMerchantMap.get(w.getMerchantId());
            if (wm == null || !Integer.valueOf(1).equals(wm.getAuditStatus())) {
                continue;
            }
            boolean isSelf = w.getMerchantId().equals(m.getId());
            Map<String, Object> vo = new LinkedHashMap<>();
            vo.put("rankNo", w.getRankNo());
            vo.put("merchantId", w.getMerchantId());
            vo.put("shopName", wm.getShopName());
            vo.put("logo", wm.getLogo());
            vo.put("rating", wm.getRating() == null ? 4.6 : wm.getRating().doubleValue());
            vo.put("monthlySales", wm.getMonthlySales() == null ? 0 : wm.getMonthlySales());
            vo.put("isSelf", isSelf);
            vo.put("settledAt", w.getSettledAt());
            vo.put("amount", w.getAmount());
            curWinnerVos.add(vo);
        }

        // 2) 下周本城实时竞选榜（公开展示同城过审商家出价金额与排名）
        List<Map<String, Object>> nextBoard = buildOfferBoard(nextWeek, city, true, m.getId());
        HallOffer myNextOffer = offerMapper.selectOne(new QueryWrapper<HallOffer>()
                .eq("merchant_id", m.getId()).eq("week_key", nextWeek));
        Integer myNextRank = null;
        for (Map<String, Object> row : nextBoard) {
            if (Boolean.TRUE.equals(row.get("isSelf"))) {
                myNextRank = ((Number) row.get("rank")).intValue();
                break;
            }
        }
        boolean myNextOnSlot = myNextRank != null && myNextRank <= slots;

        // 3) 招牌菜展示配置（仅本周当选商户生效，若同时参与下周也回显当前配置）
        List<Long> customIds = parseDishIds(myWin != null ? myWin.getShowcaseDishIds()
                : (myNextOffer != null ? myNextOffer.getShowcaseDishIds() : null));
        List<Dish> onSaleDishes = dishMapper.selectList(new QueryWrapper<Dish>()
                .eq("merchant_id", m.getId())
                .eq("status", 1)
                .orderByDesc("monthly_sales")
                .orderByDesc("is_recommend")
                .orderByAsc("id"));

        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("city", city);
        resp.put("currentWeekKey", curWeek);
        resp.put("nextWeekKey", nextWeek);
        resp.put("weekKey", nextWeek); // 兼容旧字段
        resp.put("slots", slots);
        resp.put("minAmount", minOfferAmount());
        resp.put("maxAmount", maxOfferAmount());

        resp.put("currentWinners", curWinnerVos);
        resp.put("isCurrentWinner", myWin != null);
        resp.put("myCurrentRank", myWin == null ? null : myWin.getRankNo());

        resp.put("nextBoard", nextBoard);
        resp.put("board", nextBoard); // 兼容旧字段
        resp.put("myNextAmount", myNextOffer == null ? null : myNextOffer.getAmount());
        resp.put("myNextRank", myNextRank);
        resp.put("myNextOnSlot", myNextOnSlot);
        resp.put("myAmount", myNextOffer == null ? null : myNextOffer.getAmount());
        resp.put("myRank", myNextRank);
        resp.put("onSlot", myWin != null || myNextOnSlot);

        resp.put("myShowcaseDishIds", customIds);
        resp.put("myEffectiveDishes", resolveShowcaseDishes(onSaleDishes, customIds));
        resp.put("myAvailableDishes", onSaleDishes.stream().map(this::toDishVo).toList());
        return resp;
    }

    /**
     * 下周竞选出价 / 改价（按城市独立分榜，密封竞价）：
     * 同一自然周内每家商户只保留一条出价；改价不改变首次出价时间。
     */
    public void offer(Long merchantUserId, Double amount) {
        ensureCityAndCurrentWeekReady();
        Merchant m = merchantOf(merchantUserId);
        if (m.getAuditStatus() == null || m.getAuditStatus() != 1) {
            throw new BizException("商家未通过平台审核，暂不能参与下周竞选");
        }
        double minAmt = minOfferAmount();
        double maxAmt = maxOfferAmount();
        if (amount == null || !Double.isFinite(amount) || amount < minAmt) {
            throw new BizException(String.format("出价不能低于平台门槛 ¥%.2f", minAmt));
        }
        if (amount > maxAmt) throw new BizException(String.format("出价不能超过平台上限 ¥%.2f", maxAmt));
        // 校验商家统一钱包余额充足，杜绝零余额恶意占坑
        if (walletService != null) {
            BigDecimal bal = walletService.getMerchantBalance(m.getId());
            BigDecimal offerAmt = BigDecimal.valueOf(amount).setScale(2, RoundingMode.HALF_UP);
            if (bal.compareTo(offerAmt) < 0) {
                throw new BizException(String.format("钱包可用余额不足（当前 ¥%.2f，出价 ¥%.2f），请先充值后再参与竞选",
                        bal.doubleValue(), offerAmt.doubleValue()));
            }
        }

        String city = cityOf(m);
        String targetWeek = nextWeekKey();
        HallOffer exist = offerMapper.selectOne(new QueryWrapper<HallOffer>()
                .eq("merchant_id", m.getId()).eq("week_key", targetWeek));
        LocalDateTime now = LocalDateTime.now();
        if (exist == null) {
            HallOffer o = new HallOffer();
            o.setMerchantId(m.getId());
            o.setWeekKey(targetWeek);
            o.setCity(city);
            o.setAmount(BigDecimal.valueOf(amount));
            o.setOfferTime(now);
            o.setUpdatedAt(now);
            offerMapper.insert(o);
        } else {
            exist.setCity(city);
            exist.setAmount(BigDecimal.valueOf(amount));
            exist.setUpdatedAt(now);
            offerMapper.updateById(exist);
        }
        evictHallCache();
    }

    /**
     * 配置星选展示招牌菜（最多 3 道；传空数组恢复默认按月销量最高 3 道）。
     * 本周已当选商户直接生效到本周星选展示位，下周预计入围商户则预配置到下周竞选单。
     */
    public void updateShowcaseDishes(Long merchantUserId, List<Long> dishIds) {
        ensureCityAndCurrentWeekReady();
        Merchant m = merchantOf(merchantUserId);
        if (!Integer.valueOf(1).equals(m.getAuditStatus())) {
            throw new BizException(com.waimai.common.result.ResultCode.FORBIDDEN, "商户审核通过后方可配置星选招牌菜");
        }
        String city = cityOf(m);
        String curWeek = currentWeekKey();
        String nextWeek = nextWeekKey();

        HallWinner curWin = winnerMapper.selectOne(new QueryWrapper<HallWinner>()
                .eq("week_key", curWeek).eq("merchant_id", m.getId()));
        HallOffer nextOffer = offerMapper.selectOne(new QueryWrapper<HallOffer>()
                .eq("week_key", nextWeek).eq("merchant_id", m.getId()));
        Integer nextRank = nextOffer == null ? null : rankOf(nextWeek, city, m.getId());
        boolean nextInSlot = nextRank != null && nextRank <= currentSlots();

        if (curWin == null && !nextInSlot) {
            throw new BizException("仅本周当选或下周预计入围前 " + currentSlots() + " 名的商户可配置展示招牌菜");
        }

        List<Long> clean = dishIds == null ? List.of()
                : dishIds.stream().filter(Objects::nonNull).distinct().toList();
        if (clean.size() > MAX_SHOWCASE_DISHES) {
            throw new BizException("最多只能选择 " + MAX_SHOWCASE_DISHES + " 道招牌菜展示");
        }

        String serialized = null;
        if (!clean.isEmpty()) {
            List<Dish> valid = dishMapper.selectList(new QueryWrapper<Dish>()
                    .eq("merchant_id", m.getId())
                    .eq("status", 1)
                    .in("id", clean));
            Set<Long> validSet = valid.stream().map(Dish::getId).collect(Collectors.toSet());
            for (Long id : clean) {
                if (!validSet.contains(id)) {
                    throw new BizException("所选菜品不存在、已下架或不属于本店");
                }
            }
            serialized = clean.stream().map(String::valueOf).collect(Collectors.joining(","));
        }

        // 显式使用 LambdaUpdateWrapper 写入 null，避免 MyBatis-Plus updateById 忽略 null 导致无法清空自选招牌菜
        if (curWin != null) {
            winnerMapper.update(null, new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<HallWinner>()
                    .eq(HallWinner::getId, curWin.getId())
                    .set(HallWinner::getShowcaseDishIds, serialized));
        }
        if (nextOffer != null) {
            offerMapper.update(null, new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<HallOffer>()
                    .eq(HallOffer::getId, nextOffer.getId())
                    .set(HallOffer::getShowcaseDishIds, serialized)
                    .set(HallOffer::getUpdatedAt, LocalDateTime.now()));
        }
        evictHallCache();
    }

    /* ---------- 用户端 ---------- */

    public Map<String, Object> winnersView() {
        return winnersView(null, null, null);
    }

    /**
     * 用户端「本周星选」：
     * - 严格以当前所在城市为单位，只返回当前城市的本周当选优胜（最多前 3 名），按名次排序；
     * - 每家附带店铺照片、距离/评分/月售及最多 3 道招牌菜（商户自选优先，默认按月销量最高）。
     */
    public Map<String, Object> winnersView(Double lng, Double lat, String cityParam) {
        if (hotCache != null) {
            String gk = (lng == null || lat == null) ? "none"
                    : String.format(Locale.ROOT, "%.3f,%.3f", lng, lat);
            String key = "hall:winners:" + (cityParam == null ? "" : cityParam.trim()) + ":" + gk;
            return hotCache.getOrLoad(key, 15_000L, () -> loadWinnersView(lng, lat, cityParam));
        }
        return loadWinnersView(lng, lat, cityParam);
    }

    private Map<String, Object> loadWinnersView(Double lng, Double lat, String cityParam) {
        ensureCityAndCurrentWeekReady();
        int slots = currentSlots();
        String curWeek = currentWeekKey();
        String targetCity = resolveUserCity(cityParam, lng, lat);

        List<HallWinner> cityWinners = winnerMapper.selectList(new QueryWrapper<HallWinner>()
                .eq("week_key", curWeek)
                .eq("city", targetCity)
                .orderByAsc("rank_no"));

        // 批量预加载当选商家与在售菜品，消灭循环 N+1
        Set<Long> winMids = cityWinners.stream()
                .map(HallWinner::getMerchantId).filter(Objects::nonNull).collect(Collectors.toSet());
        Map<Long, Merchant> merchantMap = loadMerchantMap(winMids);
        Map<Long, List<Dish>> dishesByMerchant = winMids.isEmpty() ? Collections.emptyMap()
                : BatchLoaders.groupBy(dishMapper.selectList(new QueryWrapper<Dish>()
                        .in("merchant_id", winMids)
                        .eq("status", 1)
                        .orderByDesc("monthly_sales")
                        .orderByDesc("is_recommend")
                        .orderByAsc("id")), Dish::getMerchantId);

        List<Map<String, Object>> result = new ArrayList<>();
        int displayRank = 0;
        for (HallWinner w : cityWinners) {
            Merchant m = merchantMap.get(w.getMerchantId());
            if (m == null || m.getAuditStatus() == null || m.getAuditStatus() != 1
                    || m.getOpenStatus() == null || m.getOpenStatus() != 1) {
                continue;
            }
            displayRank++;
            Double distKm = null;
            if (lng != null && lat != null && m.getLng() != null && m.getLat() != null) {
                double dist = GeoUtil.distanceKm(lng, lat, m.getLng().doubleValue(), m.getLat().doubleValue());
                distKm = Math.round(dist * 10.0) / 10.0;
            }
            List<Dish> onSaleDishes = dishesByMerchant.getOrDefault(m.getId(), List.of());
            List<Map<String, Object>> showcaseDishes = resolveShowcaseDishes(
                    onSaleDishes, parseDishIds(w.getShowcaseDishIds()));

            Map<String, Object> vo = new LinkedHashMap<>();
            vo.put("rank", displayRank);
            vo.put("city", targetCity);
            vo.put("merchantId", m.getId());
            vo.put("shopName", m.getShopName());
            vo.put("logo", m.getLogo());
            vo.put("cover", m.getCover());
            vo.put("address", m.getAddress());
            vo.put("notice", m.getNotice());
            vo.put("rating", m.getRating() == null ? 4.6 : m.getRating().doubleValue());
            vo.put("monthlySales", m.getMonthlySales() == null ? 0 : m.getMonthlySales());
            vo.put("minOrderAmount", m.getMinOrderAmount() == null ? 0 : m.getMinOrderAmount());
            vo.put("deliveryFee", m.getDeliveryFee() == null ? 0 : m.getDeliveryFee());
            vo.put("distanceKm", distKm);
            vo.put("etaMinutes", distKm == null ? 28 : Math.max(18, (int) Math.round(15 + distKm * 6)));
            vo.put("showcaseDishes", showcaseDishes);
            result.add(vo);
            if (result.size() >= slots) break;
        }

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("weekKey", curWeek);
        payload.put("city", targetCity);
        payload.put("slots", slots);
        payload.put("winners", result);
        return payload;
    }

    /* ---------- 管理端 ---------- */

    /** 管理端「本周当选 + 下周竞选」总览（支持按城市筛选，展示完整出价金额） */
    public Map<String, Object> adminBoard(String cityFilter) {
        ensureCityAndCurrentWeekReady();
        String curWeek = currentWeekKey();
        String nextWeek = nextWeekKey();
        String normalizedFilter = normalizeCity(cityFilter);

        // 收集所有城市列表
        Set<String> citySet = new TreeSet<>();
        merchantMapper.selectList(new QueryWrapper<Merchant>().eq("audit_status", 1))
                .forEach(m -> citySet.add(cityOf(m)));
        offerMapper.selectList(new QueryWrapper<HallOffer>().in("week_key", List.of(curWeek, nextWeek)))
                .forEach(o -> { if (o.getCity() != null && !o.getCity().isBlank()) citySet.add(o.getCity()); });
        winnerMapper.selectList(new QueryWrapper<HallWinner>().eq("week_key", curWeek))
                .forEach(w -> { if (w.getCity() != null && !w.getCity().isBlank()) citySet.add(w.getCity()); });

        // 本周当选名单
        QueryWrapper<HallWinner> wqw = new QueryWrapper<HallWinner>()
                .eq("week_key", curWeek)
                .orderByAsc("city").orderByAsc("rank_no");
        if (normalizedFilter != null) wqw.eq("city", normalizedFilter);
        List<HallWinner> curWins = winnerMapper.selectList(wqw);
        Map<Long, Merchant> curWinMMap = loadMerchantMap(curWins.stream()
                .map(HallWinner::getMerchantId).filter(Objects::nonNull).collect(Collectors.toSet()));
        List<Map<String, Object>> curWinVos = new ArrayList<>();
        for (HallWinner w : curWins) {
            Merchant m = curWinMMap.get(w.getMerchantId());
            Map<String, Object> vo = new LinkedHashMap<>();
            vo.put("city", w.getCity());
            vo.put("rankNo", w.getRankNo());
            vo.put("merchantId", w.getMerchantId());
            vo.put("shopName", m == null ? "商家" : m.getShopName());
            vo.put("amount", w.getAmount());
            vo.put("settledAt", w.getSettledAt());
            vo.put("open", m != null && Integer.valueOf(1).equals(m.getAuditStatus()) && Integer.valueOf(1).equals(m.getOpenStatus()));
            vo.put("customShowcaseCount", parseDishIds(w.getShowcaseDishIds()).size());
            curWinVos.add(vo);
        }

        // 下周实时竞选榜（管理端可见全部出价，按城市内排名）
        List<Map<String, Object>> nextBoard = new ArrayList<>();
        if (normalizedFilter != null) {
            nextBoard.addAll(buildOfferBoard(nextWeek, normalizedFilter, true, null));
        } else {
            for (String c : citySet) {
                nextBoard.addAll(buildOfferBoard(nextWeek, c, true, null));
            }
        }

        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("currentWeekKey", curWeek);
        resp.put("nextWeekKey", nextWeek);
        resp.put("weekKey", curWeek);
        resp.put("slots", currentSlots());
        resp.put("cities", new ArrayList<>(citySet));
        resp.put("selectedCity", normalizedFilter == null ? "" : normalizedFilter);
        resp.put("currentWinners", curWinVos);
        resp.put("nextBoard", nextBoard);
        resp.put("board", nextBoard);
        return resp;
    }

    /** 历史周当选存档（支持按城市筛选） */
    public List<Map<String, Object>> history(String cityFilter) {
        ensureCityAndCurrentWeekReady();
        String normalizedFilter = normalizeCity(cityFilter);
        QueryWrapper<HallWinner> qw = new QueryWrapper<HallWinner>()
                .orderByDesc("week_key").orderByAsc("city").orderByAsc("rank_no")
                .last("limit " + (SLOTS * 24));
        if (normalizedFilter != null) qw.eq("city", normalizedFilter);
        List<HallWinner> list = winnerMapper.selectList(qw);
        Map<Long, Merchant> histMMap = loadMerchantMap(list.stream()
                .map(HallWinner::getMerchantId).filter(Objects::nonNull).collect(Collectors.toSet()));
        List<Map<String, Object>> result = new ArrayList<>();
        for (HallWinner w : list) {
            Merchant hm = histMMap.get(w.getMerchantId());
            Map<String, Object> vo = new LinkedHashMap<>();
            vo.put("weekKey", w.getWeekKey());
            vo.put("city", w.getCity());
            vo.put("rankNo", w.getRankNo());
            vo.put("merchantId", w.getMerchantId());
            vo.put("shopName", hm == null ? "商家" : hm.getShopName());
            vo.put("amount", w.getAmount());
            vo.put("settledAt", w.getSettledAt());
            result.add(vo);
        }
        return result;
    }

    /* ---------- 星选渠道点击人数与转化率统计 ---------- */

    public Map<String, Object> merchantStarAnalytics(Long merchantUserId, int days) {
        Merchant m = merchantOf(merchantUserId);
        return starAnalytics(days, null, m.getId());
    }

    /**
     * 统计通过星选渠道（source = STAR_HALL）曝光、点击进入人数、加购、下单转化率与成交额。
     * 支持按时间范围（days）、城市（cityFilter）及指定商户（merchantId）维度聚合。
     */
    public Map<String, Object> starAnalytics(int days, String cityFilter, Long merchantId) {
        int safeDays = Math.max(1, Math.min(90, days));
        String normalizedCity = normalizeCity(cityFilter);
        LocalDate today = LocalDate.now();
        LocalDate startDate = today.minusDays(safeDays - 1L);
        LocalDateTime since = startDate.atStartOfDay();

        List<Merchant> allMerchants = merchantMapper.selectList(new QueryWrapper<Merchant>().eq("audit_status", 1));
        Map<Long, Merchant> merchantMap = new HashMap<>();
        Set<Long> allowedMerchantIds = new HashSet<>();
        for (Merchant m : allMerchants) {
            merchantMap.put(m.getId(), m);
            if (merchantId != null && !m.getId().equals(merchantId)) continue;
            if (normalizedCity != null && !normalizedCity.equals(cityOf(m))) continue;
            allowedMerchantIds.add(m.getId());
        }

        QueryWrapper<ShopTrafficEvent> qw = new QueryWrapper<ShopTrafficEvent>()
                .eq("source", "STAR_HALL")
                .ge("created_at", since);
        if (merchantId != null) qw.eq("merchant_id", merchantId);
        List<ShopTrafficEvent> events = trafficMapper.selectList(qw);

        // 过滤有效订单状态（排除未支付、取消、退款）
        Set<Long> orderIds = events.stream()
                .filter(e -> "ORDER".equals(e.getEventType()) && e.getOrderId() != null)
                .map(ShopTrafficEvent::getOrderId)
                .collect(Collectors.toSet());
        Map<Long, Orders> validOrderMap = new HashMap<>();
        if (!orderIds.isEmpty()) {
            ordersMapper.selectBatchIds(orderIds).forEach(o -> {
                if (o.getStatus() != null && !EXCLUDED_ORDER_STATUS.contains(o.getStatus())) {
                    validOrderMap.put(o.getId(), o);
                }
            });
        }

        StarAcc totalAcc = new StarAcc();
        Map<Long, StarAcc> byMerchantAcc = new LinkedHashMap<>();
        Map<LocalDate, StarAcc> byDayAcc = new LinkedHashMap<>();
        for (int i = 0; i < safeDays; i++) {
            byDayAcc.put(startDate.plusDays(i), new StarAcc());
        }

        for (ShopTrafficEvent e : events) {
            if (e.getMerchantId() == null) continue;
            if (!allowedMerchantIds.isEmpty() && !allowedMerchantIds.contains(e.getMerchantId())) continue;
            if (allowedMerchantIds.isEmpty() && (merchantId != null || normalizedCity != null)) continue;

            String vk = e.getVisitorKey() != null ? e.getVisitorKey() : ("ev:" + e.getId());
            LocalDate day = e.getCreatedAt() != null ? e.getCreatedAt().toLocalDate() : today;
            StarAcc mAcc = byMerchantAcc.computeIfAbsent(e.getMerchantId(), k -> new StarAcc());
            StarAcc dAcc = byDayAcc.get(day);

            switch (String.valueOf(e.getEventType())) {
                case "IMPRESSION" -> {
                    totalAcc.addImpression(vk);
                    mAcc.addImpression(vk);
                    if (dAcc != null) dAcc.addImpression(vk);
                }
                case "ENTER" -> {
                    totalAcc.addEnter(vk);
                    mAcc.addEnter(vk);
                    if (dAcc != null) dAcc.addEnter(vk);
                }
                case "CART_ADD" -> {
                    totalAcc.addCart(vk);
                    mAcc.addCart(vk);
                    if (dAcc != null) dAcc.addCart(vk);
                }
                case "ORDER" -> {
                    Orders ord = e.getOrderId() != null ? validOrderMap.get(e.getOrderId()) : null;
                    if (ord == null) continue;
                    BigDecimal amt = ord.getPayAmount() != null ? ord.getPayAmount() : BigDecimal.ZERO;
                    totalAcc.addOrder(vk, amt);
                    mAcc.addOrder(vk, amt);
                    if (dAcc != null) dAcc.addOrder(vk, amt);
                }
                default -> { }
            }
        }

        List<Map<String, Object>> merchantRows = new ArrayList<>();
        byMerchantAcc.forEach((mid, acc) -> {
            Merchant m = merchantMap.get(mid);
            Map<String, Object> row = acc.toSummaryMap();
            row.put("merchantId", mid);
            row.put("shopName", m == null ? ("商家#" + mid) : m.getShopName());
            row.put("city", cityOf(m));
            merchantRows.add(row);
        });
        merchantRows.sort((a, b) -> {
            int cmp = Long.compare(((Number) b.get("enterUv")).longValue(), ((Number) a.get("enterUv")).longValue());
            return cmp != 0 ? cmp : Long.compare(((Number) b.get("orderCount")).longValue(), ((Number) a.get("orderCount")).longValue());
        });

        List<Map<String, Object>> trend = new ArrayList<>();
        byDayAcc.forEach((d, acc) -> {
            Map<String, Object> pt = new LinkedHashMap<>();
            pt.put("date", d.format(MD_FMT));
            pt.put("impressionUv", acc.impressionUvs.size());
            pt.put("enterUv", acc.enterUvs.size());
            pt.put("orderCount", acc.orderCount);
            pt.put("gmv", acc.gmv.setScale(2, RoundingMode.HALF_UP));
            trend.add(pt);
        });

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("days", safeDays);
        out.put("city", normalizedCity == null ? "" : normalizedCity);
        out.put("summary", totalAcc.toSummaryMap());
        out.put("byMerchant", merchantRows);
        out.put("dailyTrend", trend);
        return out;
    }

    /* ---------- 每周结算存档（周一 00:05 由定时任务触发） ---------- */

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private org.springframework.transaction.support.TransactionTemplate transactionTemplate;

    /** 兼容定时任务入口：仅结算刚进入生效期的本周，严禁回溯补扣已过期的历史周 */
    public void settleLastWeek() {
        settleWeek(currentWeekKey());
    }

    /** 按城市独立把指定周的 Top N 出价固化到 hall_winner（锁在事务边界之外 + 唯一键冲突幂等忽略；提交成功后再写内存标记防回滚污染） */
    public void settleWeek(String week) {
        if (week == null || week.isBlank()) return;
        Object lock = weekSettleLocks.computeIfAbsent(week, k -> new Object());
        synchronized (lock) {
            List<String> newlySettled = transactionTemplate != null
                    ? transactionTemplate.execute(status -> doSettleWeek(week))
                    : doSettleWeek(week);
            if (newlySettled != null && !newlySettled.isEmpty()) {
                settledWeekCities.addAll(newlySettled);
            }
            evictHallCache();
        }
    }

    private List<String> doSettleWeek(String week) {
        List<String> newlySettled = new ArrayList<>();
        List<HallOffer> offers = offerMapper.selectList(new QueryWrapper<HallOffer>()
                .eq("week_key", week)
                .orderByDesc("amount")
                .orderByAsc("offer_time"));
        if (offers.isEmpty()) return newlySettled;

        Map<Long, Merchant> offerMMap = loadMerchantMap(offers.stream()
                .map(HallOffer::getMerchantId).filter(Objects::nonNull).collect(Collectors.toSet()));
        Map<String, List<HallOffer>> byCity = new LinkedHashMap<>();
        for (HallOffer o : offers) {
            Merchant m = offerMMap.get(o.getMerchantId());
            if (m == null || !Integer.valueOf(1).equals(m.getAuditStatus())) continue;
            String c = (o.getCity() != null && !o.getCity().isBlank() && !DEFAULT_CITY.equals(o.getCity()))
                    ? o.getCity() : cityOf(m);
            byCity.computeIfAbsent(c, k -> new ArrayList<>()).add(o);
        }

        int slots = currentSlots();
        LocalDateTime now = LocalDateTime.now();
        for (Map.Entry<String, List<HallOffer>> entry : byCity.entrySet()) {
            String city = entry.getKey();
            Long exists = winnerMapper.selectCount(new QueryWrapper<HallWinner>()
                    .eq("week_key", week).eq("city", city));
            if (exists != null && exists > 0) {
                newlySettled.add(week + ":" + city);
                continue;
            }

            List<HallOffer> cityOffers = entry.getValue();
            int accepted = 0;
            for (HallOffer o : cityOffers) {
                if (accepted >= slots) break;
                int rankNo = accepted + 1;
                HallWinner w = new HallWinner();
                w.setWeekKey(week);
                w.setCity(city);
                w.setMerchantId(o.getMerchantId());
                w.setAmount(o.getAmount());
                w.setRankNo(rankNo);
                w.setSettledAt(now);
                w.setShowcaseDishIds(o.getShowcaseDishIds());
                // 先按唯一键占位再实扣钱包，杜绝并发撞唯一键时已扣款却未入围的资金错扣
                try {
                    winnerMapper.insert(w);
                } catch (DuplicateKeyException ignore) {
                    accepted++;
                    continue;
                }
                // 占位成功后再实扣商家统一钱包；余额不足则立即撤回占位并顺延下一名商户
                if (walletService != null && o.getAmount() != null && o.getAmount().compareTo(BigDecimal.ZERO) > 0) {
                    boolean paid = walletService.deductHallWin(o.getMerchantId(), o.getAmount(), week, city, rankNo);
                    if (!paid) {
                        if (w.getId() != null) {
                            winnerMapper.deleteById(w.getId());
                        } else {
                            winnerMapper.delete(new QueryWrapper<HallWinner>()
                                    .eq("week_key", week)
                                    .eq("city", city)
                                    .eq("merchant_id", o.getMerchantId()));
                        }
                        Merchant skipped = offerMMap.get(o.getMerchantId());
                        if (notificationService != null && skipped != null && skipped.getUserId() != null) {
                            notificationService.notify(skipped.getUserId(), "WALLET", "本周星选结算顺延提醒",
                                    "您在 " + week + "（" + city + "）的星选出价 ¥" + o.getAmount()
                                            + " 因钱包可用余额不足未扣款成功，名额已自动顺延。");
                        }
                        continue;
                    }
                }
                accepted++;
            }
            newlySettled.add(week + ":" + city);
        }
        return newlySettled;
    }

    /* ---------- 内部工具 ---------- */

    private Map<Long, Merchant> loadMerchantMap(Set<Long> ids) {
        if (ids == null || ids.isEmpty()) return Collections.emptyMap();
        List<Merchant> list = merchantMapper.selectBatchIds(ids);
        if (list == null || list.isEmpty()) {
            // 兼容单测仅 stub selectById 未 stub selectBatchIds 的场景
            Map<Long, Merchant> fallback = new HashMap<>();
            for (Long id : ids) {
                Merchant one = merchantMapper.selectById(id);
                if (one != null) fallback.put(id, one);
            }
            return fallback;
        }
        return list.stream()
                .filter(Objects::nonNull)
                .collect(Collectors.toMap(Merchant::getId, m -> m, (a, b) -> a));
    }

    private List<Map<String, Object>> buildOfferBoard(String week, String city, boolean revealAllAmounts, Long selfMerchantId) {
        QueryWrapper<HallOffer> qw = new QueryWrapper<HallOffer>()
                .eq("week_key", week)
                .eq("city", city)
                .orderByDesc("amount")
                .orderByAsc("offer_time");
        List<HallOffer> offers = offerMapper.selectList(qw);
        if (offers == null || offers.isEmpty()) return List.of();
        Map<Long, Merchant> merchantMap = loadMerchantMap(offers.stream()
                .map(HallOffer::getMerchantId).filter(Objects::nonNull).collect(Collectors.toSet()));
        int slots = currentSlots();
        List<Map<String, Object>> result = new ArrayList<>();
        int rank = 0;
        for (HallOffer o : offers) {
            Merchant m = merchantMap.get(o.getMerchantId());
            // 过滤未审核/已驳回/已删除商家，确保实时竞价榜与周结算口径严格一致
            if (m == null || !Integer.valueOf(1).equals(m.getAuditStatus())) {
                continue;
            }
            rank++;
            boolean isSelf = selfMerchantId != null && selfMerchantId.equals(o.getMerchantId());
            Map<String, Object> vo = new LinkedHashMap<>();
            vo.put("city", city);
            vo.put("rank", rank);
            vo.put("merchantId", o.getMerchantId());
            vo.put("shopName", m.getShopName());
            // 公开透明实时竞价（当 revealAllAmounts=false 时仅本人可见）
            if (revealAllAmounts || isSelf) {
                vo.put("amount", o.getAmount());
            }
            vo.put("offerTime", o.getOfferTime());
            vo.put("onSlot", rank <= slots);
            vo.put("isSelf", isSelf);
            vo.put("open", Integer.valueOf(1).equals(m.getOpenStatus()));
            vo.put("rating", m.getRating() == null ? 4.5 : m.getRating().doubleValue());
            vo.put("monthlySales", m.getMonthlySales() == null ? 0 : m.getMonthlySales());
            result.add(vo);
        }
        return result;
    }

    private Integer rankOf(String week, String city, Long merchantId) {
        List<HallOffer> offers = offerMapper.selectList(new QueryWrapper<HallOffer>()
                .eq("week_key", week)
                .eq("city", city)
                .orderByDesc("amount")
                .orderByAsc("offer_time"));
        if (offers == null || offers.isEmpty()) return null;
        Map<Long, Merchant> merchantMap = loadMerchantMap(offers.stream()
                .map(HallOffer::getMerchantId).filter(Objects::nonNull).collect(Collectors.toSet()));
        int rank = 0;
        for (HallOffer o : offers) {
            Merchant m = merchantMap.get(o.getMerchantId());
            if (m == null || !Integer.valueOf(1).equals(m.getAuditStatus())) {
                continue;
            }
            rank++;
            if (o.getMerchantId().equals(merchantId)) return rank;
        }
        return null;
    }

    private List<Long> parseDishIds(String raw) {
        if (raw == null || raw.isBlank()) return List.of();
        List<Long> ids = new ArrayList<>();
        for (String part : raw.split(",")) {
            try {
                String t = part.trim();
                if (!t.isEmpty()) ids.add(Long.valueOf(t));
            } catch (NumberFormatException ignore) { }
        }
        return ids.stream().distinct().limit(MAX_SHOWCASE_DISHES).toList();
    }

    private List<Map<String, Object>> resolveShowcaseDishes(List<Dish> onSaleDishes, List<Long> customIds) {
        if (onSaleDishes == null || onSaleDishes.isEmpty()) return List.of();
        Map<Long, Dish> byId = new LinkedHashMap<>();
        for (Dish d : onSaleDishes) byId.put(d.getId(), d);

        List<Dish> picked = new ArrayList<>();
        Set<Long> used = new HashSet<>();
        if (customIds != null) {
            for (Long id : customIds) {
                Dish d = byId.get(id);
                if (d != null && used.add(id)) {
                    picked.add(d);
                    if (picked.size() >= MAX_SHOWCASE_DISHES) break;
                }
            }
        }
        if (picked.size() < MAX_SHOWCASE_DISHES) {
            for (Dish d : onSaleDishes) {
                if (used.add(d.getId())) {
                    picked.add(d);
                    if (picked.size() >= MAX_SHOWCASE_DISHES) break;
                }
            }
        }
        return picked.stream().map(this::toDishVo).toList();
    }

    private Map<String, Object> toDishVo(Dish d) {
        Map<String, Object> vo = new LinkedHashMap<>();
        vo.put("id", d.getId());
        vo.put("name", d.getName());
        vo.put("image", d.getImage());
        vo.put("price", d.getPrice());
        vo.put("originalPrice", d.getOriginalPrice());
        vo.put("monthlySales", d.getMonthlySales() == null ? 0 : d.getMonthlySales());
        vo.put("isRecommend", d.getIsRecommend());
        vo.put("specsJson", d.getSpecsJson());
        return vo;
    }

    private String shopName(Long merchantId) {
        Merchant m = merchantMapper.selectById(merchantId);
        return m == null ? "商家" : m.getShopName();
    }

    private Merchant merchantOf(Long merchantUserId) {
        Merchant m = merchantMapper.selectOne(new QueryWrapper<Merchant>().eq("user_id", merchantUserId));
        if (m == null) throw new BizException("非商户账号");
        return m;
    }

    private static double pct(long num, long den) {
        if (den <= 0) return 0.0;
        return Math.round((num * 10000.0) / den) / 100.0;
    }

    private static class StarAcc {
        long impressionPv = 0;
        long enterPv = 0;
        long cartAddPv = 0;
        long orderCount = 0;
        BigDecimal gmv = BigDecimal.ZERO;
        final Set<String> impressionUvs = new HashSet<>();
        final Set<String> enterUvs = new HashSet<>();
        final Set<String> cartAddUvs = new HashSet<>();
        final Set<String> orderUvs = new HashSet<>();

        void addImpression(String vk) { impressionPv++; impressionUvs.add(vk); }
        void addEnter(String vk) { enterPv++; enterUvs.add(vk); }
        void addCart(String vk) { cartAddPv++; cartAddUvs.add(vk); }
        void addOrder(String vk, BigDecimal amt) {
            orderCount++;
            orderUvs.add(vk);
            if (amt != null) gmv = gmv.add(amt);
        }

        Map<String, Object> toSummaryMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            long impUv = impressionUvs.size();
            long entUv = enterUvs.size();
            long cartUv = cartAddUvs.size();
            long ordUv = orderUvs.size();
            m.put("impressionPv", impressionPv);
            m.put("impressionUv", impUv);
            m.put("enterPv", enterPv);
            m.put("enterUv", entUv);
            m.put("cartAddPv", cartAddPv);
            m.put("cartAddUv", cartUv);
            m.put("orderCount", orderCount);
            m.put("orderUv", ordUv);
            m.put("gmv", gmv.setScale(2, RoundingMode.HALF_UP));
            m.put("ctr", pct(entUv, impUv));
            m.put("enterToCartRate", pct(cartUv, entUv));
            m.put("enterToOrderRate", pct(ordUv, entUv));
            m.put("impressionToOrderRate", pct(ordUv, impUv));
            return m;
        }
    }
}
