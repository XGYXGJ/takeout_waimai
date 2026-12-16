package com.waimai.service;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.waimai.common.exception.BizException;
import com.waimai.common.util.GeoUtil;
import com.waimai.entity.Dish;
import com.waimai.entity.HallOffer;
import com.waimai.entity.HallWinner;
import com.waimai.entity.Merchant;
import com.waimai.mapper.DishMapper;
import com.waimai.mapper.HallOfferMapper;
import com.waimai.mapper.HallWinnerMapper;
import com.waimai.mapper.MerchantMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.WeekFields;
import java.util.*;
import java.util.stream.Collectors;

/**
 * 竞价大厅：首页「本周星选」每周固定展示位，商户按自然周出价。
 * 排序规则：出价高者上榜（价高者得），同价按首次出价时间先后（先到先得）。
 * 榜单实时生效：商户改价立刻影响排名；上榜商户可自选最多 3 道招牌菜展示（默认按月销量最高 3 道）；
 * 用户端按定位配送半径过滤附近门店；每周一凌晨把上一周最终榜单结算存档到 hall_winner。
 */
@Service
@RequiredArgsConstructor
public class BidHallService {

    /** 每周展示位数（首页星选位数量） */
    public static final int SLOTS = 3;

    /** 招牌菜展示数量上限 */
    public static final int MAX_SHOWCASE_DISHES = 3;

    /** 单次出价上限（元/周） */
    private static final double MAX_AMOUNT = 99999;

    private final HallOfferMapper offerMapper;
    private final HallWinnerMapper winnerMapper;
    private final MerchantMapper merchantMapper;
    private final DishMapper dishMapper;
    private final SysConfigService sysConfigService;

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

    /** 当前自然周标识，ISO 周（周一为一周开始），如 2026-W41 */
    public String currentWeekKey() {
        return weekKeyOf(LocalDate.now());
    }

    public String lastWeekKey() {
        return weekKeyOf(LocalDate.now().minusWeeks(1));
    }

    private String weekKeyOf(LocalDate date) {
        int year = date.get(WeekFields.ISO.weekBasedYear());
        int week = date.get(WeekFields.ISO.weekOfWeekBasedYear());
        return String.format("%d-W%02d", year, week);
    }

    /* ---------- 商户端 ---------- */

    /** 商户视角：本周标识 + 实时榜单 + 我的出价、排名与招牌菜展示配置 */
    public Map<String, Object> merchantView(Long merchantUserId) {
        Merchant m = merchantOf(merchantUserId);
        String week = currentWeekKey();
        int slots = currentSlots();
        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("weekKey", week);
        resp.put("slots", slots);
        resp.put("minAmount", minOfferAmount());
        resp.put("maxAmount", maxOfferAmount());
        resp.put("board", board(week, null));
        HallOffer mine = offerMapper.selectOne(new QueryWrapper<HallOffer>()
                .eq("merchant_id", m.getId()).eq("week_key", week));
        Integer myRank = mine == null ? null : rankOf(week, m.getId());
        boolean onSlot = myRank != null && myRank <= slots;
        resp.put("myAmount", mine == null ? null : mine.getAmount());
        resp.put("myRank", myRank);
        resp.put("onSlot", onSlot);

        List<Long> customIds = parseDishIds(mine == null ? null : mine.getShowcaseDishIds());
        List<Dish> onSaleDishes = dishMapper.selectList(new QueryWrapper<Dish>()
                .eq("merchant_id", m.getId())
                .eq("status", 1)
                .orderByDesc("monthly_sales")
                .orderByDesc("is_recommend")
                .orderByAsc("id"));
        resp.put("myShowcaseDishIds", customIds);
        resp.put("myEffectiveDishes", resolveShowcaseDishes(onSaleDishes, customIds));
        resp.put("myAvailableDishes", onSaleDishes.stream().map(this::toDishVo).toList());
        return resp;
    }

    /**
     * 出价 / 改价：同一自然周内只保留一条出价；改价只更新金额，
     * 首次出价时间保留不变（作为同价「先到先得」的排序依据）。
     */
    public void offer(Long merchantUserId, Double amount) {
        Merchant m = merchantOf(merchantUserId);
        if (m.getAuditStatus() == null || m.getAuditStatus() != 1) {
            throw new BizException("商家未通过平台审核，暂不能参与竞价");
        }
        double minAmt = minOfferAmount();
        double maxAmt = maxOfferAmount();
        if (amount == null || amount < minAmt) throw new BizException(String.format("出价不能低于平台门槛 ¥%.2f", minAmt));
        if (amount > maxAmt) throw new BizException(String.format("出价不能超过平台上限 ¥%.2f", maxAmt));

        String week = currentWeekKey();
        HallOffer exist = offerMapper.selectOne(new QueryWrapper<HallOffer>()
                .eq("merchant_id", m.getId()).eq("week_key", week));
        LocalDateTime now = LocalDateTime.now();
        if (exist == null) {
            HallOffer o = new HallOffer();
            o.setMerchantId(m.getId());
            o.setWeekKey(week);
            o.setAmount(BigDecimal.valueOf(amount));
            o.setOfferTime(now);
            o.setUpdatedAt(now);
            offerMapper.insert(o);
        } else {
            exist.setAmount(BigDecimal.valueOf(amount));
            exist.setUpdatedAt(now);
            offerMapper.updateById(exist);
        }
    }

    /**
     * 竞价上榜商户配置「本周星选」展示招牌菜（最多 3 道；传空数组则恢复默认按月销量最高 3 道）。
     */
    public void updateShowcaseDishes(Long merchantUserId, List<Long> dishIds) {
        Merchant m = merchantOf(merchantUserId);
        String week = currentWeekKey();
        HallOffer mine = offerMapper.selectOne(new QueryWrapper<HallOffer>()
                .eq("merchant_id", m.getId()).eq("week_key", week));
        Integer myRank = mine == null ? null : rankOf(week, m.getId());
        if (mine == null || myRank == null || myRank > currentSlots()) {
            throw new BizException("仅当前竞价上榜「本周星选」的商户可配置展示招牌菜");
        }

        List<Long> clean = dishIds == null ? List.of()
                : dishIds.stream().filter(Objects::nonNull).distinct().toList();
        if (clean.size() > MAX_SHOWCASE_DISHES) {
            throw new BizException("最多只能选择 " + MAX_SHOWCASE_DISHES + " 道招牌菜展示");
        }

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
            mine.setShowcaseDishIds(clean.stream().map(String::valueOf).collect(Collectors.joining(",")));
        } else {
            mine.setShowcaseDishIds(null);
        }
        mine.setUpdatedAt(LocalDateTime.now());
        offerMapper.updateById(mine);
    }

    /* ---------- 用户端 ---------- */

    public List<Map<String, Object>> winnersView() {
        return winnersView(null, null);
    }

    /**
     * 首页「本周星选」：当前周实时出价按名次排序（价高者得）。
     * - 仅展示营业中且已过审门店；
     * - 若用户端传了定位坐标 (lng, lat)，严格按门店配送半径过滤，避免出现超距外地门店；
     * - 每家附带店铺照片与最多 3 道招牌菜（商户自选优先，未选或不足默认按月销量最高补足）。
     */
    public List<Map<String, Object>> winnersView(Double lng, Double lat) {
        int slots = currentSlots();
        double defaultRadius = sysConfigService.getDouble("delivery.radius_km", 5.0);
        List<HallOffer> offers = offerMapper.selectList(new QueryWrapper<HallOffer>()
                .eq("week_key", currentWeekKey())
                .orderByDesc("amount")
                .orderByAsc("offer_time"));

        List<Map<String, Object>> result = new ArrayList<>();
        int displayRank = 0;
        for (HallOffer o : offers) {
            Merchant m = merchantMapper.selectById(o.getMerchantId());
            if (m == null || m.getAuditStatus() == null || m.getAuditStatus() != 1
                    || m.getOpenStatus() == null || m.getOpenStatus() != 1) {
                continue;
            }
            Double distKm = null;
            if (lng != null && lat != null && m.getLng() != null && m.getLat() != null) {
                double dist = GeoUtil.distanceKm(lng, lat, m.getLng().doubleValue(), m.getLat().doubleValue());
                double radius = (m.getDeliveryRadiusKm() != null && m.getDeliveryRadiusKm().doubleValue() > 0)
                        ? m.getDeliveryRadiusKm().doubleValue()
                        : defaultRadius;
                if (dist > radius) {
                    continue;
                }
                distKm = Math.round(dist * 10.0) / 10.0;
            }

            displayRank++;
            List<Dish> onSaleDishes = dishMapper.selectList(new QueryWrapper<Dish>()
                    .eq("merchant_id", m.getId())
                    .eq("status", 1)
                    .orderByDesc("monthly_sales")
                    .orderByDesc("is_recommend")
                    .orderByAsc("id"));
            List<Map<String, Object>> showcaseDishes = resolveShowcaseDishes(
                    onSaleDishes, parseDishIds(o.getShowcaseDishIds()));

            Map<String, Object> vo = new LinkedHashMap<>();
            vo.put("rank", displayRank);
            vo.put("merchantId", m.getId());
            vo.put("shopName", m.getShopName());
            vo.put("logo", m.getLogo());
            vo.put("cover", m.getCover());
            vo.put("rating", m.getRating() == null ? 4.6 : m.getRating().doubleValue());
            vo.put("monthlySales", m.getMonthlySales() == null ? 0 : m.getMonthlySales());
            vo.put("minOrderAmount", m.getMinOrderAmount() == null ? 0 : m.getMinOrderAmount());
            vo.put("deliveryFee", m.getDeliveryFee() == null ? 0 : m.getDeliveryFee());
            vo.put("distanceKm", distKm);
            vo.put("etaMinutes", distKm == null ? 28 : Math.max(18, (int) Math.round(15 + distKm * 6)));
            vo.put("amount", o.getAmount());
            vo.put("showcaseDishes", showcaseDishes);
            result.add(vo);
            if (result.size() >= slots) break;
        }
        return result;
    }

    /* ---------- 管理端 ---------- */

    /** 本周实时出价榜（全量商户） */
    public Map<String, Object> adminBoard() {
        String week = currentWeekKey();
        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("weekKey", week);
        resp.put("slots", currentSlots());
        resp.put("board", board(week, null));
        return resp;
    }

    /** 历史周中标存档（最近的在前，最多 12 周 × 3 席） */
    public List<Map<String, Object>> history() {
        List<HallWinner> list = winnerMapper.selectList(new QueryWrapper<HallWinner>()
                .orderByDesc("week_key").orderByAsc("rank_no")
                .last("limit " + (SLOTS * 12)));
        List<Map<String, Object>> result = new ArrayList<>();
        for (HallWinner w : list) {
            Map<String, Object> vo = new LinkedHashMap<>();
            vo.put("weekKey", w.getWeekKey());
            vo.put("rankNo", w.getRankNo());
            vo.put("merchantId", w.getMerchantId());
            vo.put("shopName", shopName(w.getMerchantId()));
            vo.put("amount", w.getAmount());
            vo.put("settledAt", w.getSettledAt());
            result.add(vo);
        }
        return result;
    }

    /* ---------- 每周结算存档（周一 00:05 由定时任务触发） ---------- */

    /** 把上一周的最终榜单固化到 hall_winner（幂等：已结算过则跳过） */
    @Transactional
    public void settleLastWeek() {
        String week = lastWeekKey();
        Long exists = winnerMapper.selectCount(new QueryWrapper<HallWinner>().eq("week_key", week));
        if (exists != null && exists > 0) return;
        List<HallOffer> topOffers = offerMapper.selectList(new QueryWrapper<HallOffer>()
                .eq("week_key", week)
                .orderByDesc("amount")
                .orderByAsc("offer_time")
                .last("limit " + currentSlots()));
        for (int i = 0; i < topOffers.size(); i++) {
            HallOffer o = topOffers.get(i);
            HallWinner w = new HallWinner();
            w.setWeekKey(week);
            w.setMerchantId(o.getMerchantId());
            w.setAmount(o.getAmount());
            w.setRankNo(i + 1);
            w.setSettledAt(LocalDateTime.now());
            w.setShowcaseDishIds(o.getShowcaseDishIds());
            winnerMapper.insert(w);
        }
    }

    /* ---------- 内部 ---------- */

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
        // 未选或不足 3 道时，默认按月销量最高补足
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

    /**
     * 某一周的出价榜：出价降序，同价按首次出价时间升序（先到先得）。
     * limit 非空时截取前 N 条；每条带商家营业状态（open = 已过审且营业中）。
     */
    private List<Map<String, Object>> board(String week, Integer limit) {
        QueryWrapper<HallOffer> qw = new QueryWrapper<HallOffer>()
                .eq("week_key", week)
                .orderByDesc("amount")
                .orderByAsc("offer_time");
        if (limit != null) qw.last("limit " + limit);
        List<HallOffer> offers = offerMapper.selectList(qw);

        List<Map<String, Object>> result = new ArrayList<>();
        int rank = 0;
        for (HallOffer o : offers) {
            rank++;
            Merchant m = merchantMapper.selectById(o.getMerchantId());
            Map<String, Object> vo = new LinkedHashMap<>();
            vo.put("rank", rank);
            vo.put("merchantId", o.getMerchantId());
            vo.put("shopName", m == null ? "商家" : m.getShopName());
            vo.put("amount", o.getAmount());
            vo.put("offerTime", o.getOfferTime());
            vo.put("onSlot", rank <= currentSlots());
            vo.put("open", m != null && m.getAuditStatus() != null && m.getAuditStatus() == 1
                    && m.getOpenStatus() != null && m.getOpenStatus() == 1);
            vo.put("rating", m == null || m.getRating() == null ? 4.5 : m.getRating().doubleValue());
            vo.put("monthlySales", m == null || m.getMonthlySales() == null ? 0 : m.getMonthlySales());
            result.add(vo);
        }
        return result;
    }

    /** 商户在本周出价榜中的排名（1 起）；未出价返回 null */
    private Integer rankOf(String week, Long merchantId) {
        List<HallOffer> offers = offerMapper.selectList(new QueryWrapper<HallOffer>()
                .eq("week_key", week)
                .orderByDesc("amount")
                .orderByAsc("offer_time"));
        int rank = 1;
        for (HallOffer o : offers) {
            if (o.getMerchantId().equals(merchantId)) return rank;
            rank++;
        }
        return null;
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
}
