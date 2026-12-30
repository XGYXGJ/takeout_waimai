package com.waimai.service;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.waimai.common.exception.BizException;
import com.waimai.common.result.ResultCode;
import com.waimai.common.util.GeoUtil;
import com.waimai.dto.WebDTO;
import com.waimai.entity.BidCampaign;
import com.waimai.entity.BidLog;
import com.waimai.entity.Merchant;
import com.waimai.entity.MerchantAdRecharge;
import com.waimai.mapper.BidCampaignMapper;
import com.waimai.mapper.BidLogMapper;
import com.waimai.mapper.MerchantAdRechargeMapper;
import com.waimai.mapper.MerchantMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;
import java.util.stream.Collectors;

/**
 * 搜索关键词推广：
 * <ul>
 *   <li>单次点击价格由平台管理端在 sys_config（{@code bid.cpc.default_bid}）统一配置并全平台实时生效；</li>
 *   <li>商户端负责管理关键词、日预算、投放有效期、启停状态及推广账户余额充值；</li>
 *   <li>当商户推广余额低于单次点击价（欠费）或当日耗尽日预算时，自动暂停展示与扣费。</li>
 * </ul>
 */
@Service
@RequiredArgsConstructor
public class BidService {

    private final BidCampaignMapper campaignMapper;
    private final BidLogMapper bidLogMapper;
    private final MerchantMapper merchantMapper;
    private final MerchantAdRechargeMapper rechargeMapper;
    private final PricingService pricingService;
    private final SysConfigService sysConfigService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private WalletService walletService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.waimai.job.ScheduleJobs scheduleJobs;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.waimai.mapper.UserMapper userMapper;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.waimai.mapper.OrdersMapper ordersMapper;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.waimai.mapper.OrderItemMapper orderItemMapper;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.waimai.mapper.ShopTrafficEventMapper trafficMapper;

    /** 统一业务时区 */
    private static final java.time.ZoneId CN_ZONE = java.time.ZoneId.of("Asia/Shanghai");
    /** 单次停留时长上限（30 分钟），防止挂机导致平均停留失真 */
    public static final int MAX_STAY_SECONDS = 1800;
    /** 点击后归因下单窗口（小时）：外卖即点即买场景取 2 小时 */
    public static final int ATTRIBUTION_WINDOW_HOURS = 2;
    private static final Set<String> EXCLUDED_ORDER_STATUS = Set.of("PENDING_PAYMENT", "CANCELLED", "REFUNDED");

    /** 跨自然日懒补偿：确保今日花费不会残留昨日或历史演示数据（同日内零 DB/Redis 开销） */
    public void ensureTodayBudgetFresh() {
        if (scheduleJobs != null) {
            scheduleJobs.ensureDailyResetForToday();
        }
    }

    /** 平台当前统一单次点击单价（由管理端 sys_config: bid.cpc.default_bid 实时控制） */
    public BigDecimal platformUnitBid() {
        double minBid = Math.max(0.01, sysConfigService.getDouble("bid.cpc.min_bid", 0.01));
        double maxBid = Math.max(minBid, sysConfigService.getDouble("bid.cpc.max_bid", 5.00));
        double unit = sysConfigService.getDouble("bid.cpc.default_bid", 0.30);
        double clamped = Math.min(maxBid, Math.max(minBid, unit));
        return BigDecimal.valueOf(clamped).setScale(2, RoundingMode.HALF_UP);
    }

    /** 获取平台实时推广计费规则（由管理端 sys_config 控制） */
    public Map<String, Object> bidRules() {
        double minBid = Math.max(0.01, sysConfigService.getDouble("bid.cpc.min_bid", 0.01));
        double maxBid = Math.max(minBid, sysConfigService.getDouble("bid.cpc.max_bid", 5.00));
        double unitBid = platformUnitBid().doubleValue();
        double minDailyBudget = Math.max(unitBid, sysConfigService.getDouble("bid.cpc.min_daily_budget", 5.00));
        double defaultDailyBudget = Math.max(minDailyBudget, sysConfigService.getDouble("bid.cpc.default_daily_budget", 30.00));
        int maxAdsPerSearch = Math.max(0, Math.min(10, sysConfigService.getInt("bid.cpc.max_ads_per_search", 3)));
        Map<String, Object> rules = new LinkedHashMap<>();
        rules.put("unitBid", unitBid);
        rules.put("defaultBid", unitBid);
        rules.put("minBid", minBid);
        rules.put("maxBid", maxBid);
        rules.put("minDailyBudget", minDailyBudget);
        rules.put("defaultDailyBudget", defaultDailyBudget);
        rules.put("maxAdsPerSearch", maxAdsPerSearch);
        return rules;
    }

    /* ---------- 商户端：推广钱包与投放管理 ---------- */

    private Merchant merchantOf(Long merchantUserId) {
        Merchant m = merchantMapper.selectOne(new QueryWrapper<Merchant>().eq("user_id", merchantUserId));
        if (m == null) throw new BizException("非商户账号");
        return m;
    }

    private Long merchantIdOf(Long merchantUserId) {
        return merchantOf(merchantUserId).getId();
    }

    /** 商户推广钱包（方案 B：统一读取商家主钱包可用余额与充值记录） */
    public Map<String, Object> adWallet(Long merchantUserId) {
        ensureTodayBudgetFresh();
        Merchant m = merchantOf(merchantUserId);
        BigDecimal balance;
        BigDecimal frozenBalance = BigDecimal.ZERO;
        List<Map<String, Object>> rechargesView = new ArrayList<>();
        if (walletService != null) {
            com.waimai.entity.WalletAccount acc = walletService.getOrCreateMerchantWallet(m.getId());
            balance = acc.getBalance() == null ? BigDecimal.ZERO : acc.getBalance().setScale(2, RoundingMode.HALF_UP);
            frozenBalance = acc.getFrozenBalance() == null ? BigDecimal.ZERO : acc.getFrozenBalance().setScale(2, RoundingMode.HALF_UP);
            Map<String, Object> ledgerPage = walletService.ledgers(
                    WalletService.OWNER_MERCHANT, m.getId(), merchantUserId, "RECHARGE", "IN", 1, 15);
            Object recs = ledgerPage.get("records");
            if (recs instanceof List<?> l) {
                for (Object item : l) {
                    if (item instanceof Map<?, ?> map) {
                        Map<String, Object> row = new LinkedHashMap<>();
                        row.put("id", map.get("id"));
                        row.put("amount", map.get("amount"));
                        row.put("balanceAfter", map.get("balanceAfter"));
                        row.put("remark", map.get("remark"));
                        row.put("createdAt", map.get("createdAt"));
                        rechargesView.add(row);
                    }
                }
            }
        } else {
            balance = m.getAdBalance() == null ? BigDecimal.ZERO : m.getAdBalance().setScale(2, RoundingMode.HALF_UP);
        }
        BigDecimal unitBid = platformUnitBid();

        List<BidCampaign> list = campaignMapper.selectList(new QueryWrapper<BidCampaign>().eq("merchant_id", m.getId()));
        BigDecimal todayTotalSpent = BigDecimal.ZERO;
        LocalDate today = LocalDate.now();
        int activeCount = 0;
        for (BidCampaign c : list) {
            if (c.getTodaySpent() != null) todayTotalSpent = todayTotalSpent.add(c.getTodaySpent());
            boolean inDate = (c.getStartDate() == null || !today.isBefore(c.getStartDate()))
                    && (c.getEndDate() == null || !today.isAfter(c.getEndDate()));
            if (c.getStatus() != null && c.getStatus() == 1 && inDate) activeCount++;
        }

        boolean isArrears = balance.compareTo(unitBid) < 0;
        BigDecimal lowThreshold = unitBid.multiply(BigDecimal.TEN).max(BigDecimal.valueOf(5.00));
        boolean isLowBalance = !isArrears && balance.compareTo(lowThreshold) < 0;

        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("adBalance", balance);
        resp.put("frozenBalance", frozenBalance);
        resp.put("unitBid", unitBid);
        resp.put("isArrears", isArrears);
        resp.put("isLowBalance", isLowBalance);
        resp.put("lowThreshold", lowThreshold.setScale(2, RoundingMode.HALF_UP));
        resp.put("todayTotalSpent", todayTotalSpent.setScale(2, RoundingMode.HALF_UP));
        resp.put("activeCampaignCount", activeCount);
        resp.put("recharges", rechargesView);
        return resp;
    }

    /** 商户推广账户扫码充值（复用用户端统一扫码收银台，返回扫码单 tradeNo + payUrl） */
    @Transactional
    public Map<String, Object> recharge(Long merchantUserId, Double amount, String remark) {
        Merchant m = merchantOf(merchantUserId);
        if (m.getAuditStatus() == null || m.getAuditStatus() != 1) {
            throw new BizException(ResultCode.FORBIDDEN, "商家未通过平台审核，暂不能充值");
        }
        if (amount == null || !Double.isFinite(amount) || amount < 1.0 || amount > 50000.0) {
            throw new BizException("单次充值金额需在 ¥1.00 ~ ¥50,000.00 之间");
        }
        BigDecimal amt = BigDecimal.valueOf(amount).setScale(2, RoundingMode.HALF_UP);
        if (walletService != null) {
            return walletService.createRechargeTrade(
                    WalletService.OWNER_MERCHANT, m.getId(), merchantUserId, amt,
                    WalletService.BIZ_AD_RECHARGE,
                    remark == null || remark.isBlank() ? "竞价推广页扫码充值" : remark.trim());
        }
        merchantMapper.update(null, new UpdateWrapper<Merchant>()
                .setSql("ad_balance = IFNULL(ad_balance, 0) + " + amt.toPlainString())
                .eq("id", m.getId()));
        return adWallet(merchantUserId);
    }

    public List<BidCampaign> myCampaigns(Long merchantUserId) {
        ensureTodayBudgetFresh();
        Long merchantId = merchantIdOf(merchantUserId);
        BigDecimal unitBid = platformUnitBid();
        List<BidCampaign> list = campaignMapper.selectList(new QueryWrapper<BidCampaign>()
                .eq("merchant_id", merchantId).orderByDesc("created_at"));
        // 统一以平台实时单次点击单价展示，确保管理端调价后商户页立即可见
        for (BidCampaign c : list) {
            c.setBid(unitBid);
        }
        return list;
    }

    public void createCampaign(Long merchantUserId, WebDTO.BidCampaignReq req) {
        Merchant merchant = merchantOf(merchantUserId);
        if (merchant.getAuditStatus() == null || merchant.getAuditStatus() != 1) {
            throw new BizException(ResultCode.FORBIDDEN, "商家未通过平台审核，暂不能创建投放计划");
        }
        if (req == null || req.getKeyword() == null || req.getKeyword().isBlank()) {
            throw new BizException("关键词不能为空");
        }
        BigDecimal unitBid = platformUnitBid();
        double minDailyBudget = Math.max(unitBid.doubleValue(), sysConfigService.getDouble("bid.cpc.min_daily_budget", 5.00));
        double defaultDailyBudget = Math.max(minDailyBudget, sysConfigService.getDouble("bid.cpc.default_daily_budget", 30.00));
        BigDecimal dailyBudget = req.getDailyBudget() == null
                ? BigDecimal.valueOf(defaultDailyBudget)
                : BigDecimal.valueOf(req.getDailyBudget());
        if (dailyBudget.doubleValue() < minDailyBudget || dailyBudget.compareTo(unitBid) < 0) {
            throw new BizException(String.format("日预算不能低于 ¥%.2f 且不能低于平台单次点击价 ¥%.2f", minDailyBudget, unitBid.doubleValue()));
        }
        LocalDate start;
        LocalDate end;
        try {
            start = (req.getStartDate() == null || req.getStartDate().isBlank()) ? LocalDate.now() : LocalDate.parse(req.getStartDate().trim());
            end = (req.getEndDate() == null || req.getEndDate().isBlank()) ? start.plusDays(30) : LocalDate.parse(req.getEndDate().trim());
        } catch (Exception e) {
            throw new BizException("投放日期格式不正确，应为 yyyy-MM-dd");
        }
        if (end.isBefore(start)) {
            throw new BizException("结束日期不能早于开始日期");
        }

        BidCampaign c = new BidCampaign();
        c.setMerchantId(merchant.getId());
        c.setKeyword(req.getKeyword().trim());
        // 单次点击出价由平台统一控制，不采用前端传值
        c.setBid(unitBid);
        c.setDailyBudget(dailyBudget.setScale(2, RoundingMode.HALF_UP));
        c.setTodaySpent(BigDecimal.ZERO);
        c.setStatus(1);
        c.setStartDate(start);
        c.setEndDate(end);
        campaignMapper.insert(c);
    }

    public void updateStatus(Long merchantUserId, Long id, Integer status) {
        if (status == null || (status != 0 && status != 1)) {
            throw new BizException(ResultCode.PARAM_ERROR, "投放状态仅支持 0（暂停）或 1（投放中）");
        }
        Merchant merchant = merchantOf(merchantUserId);
        if (status == 1 && (merchant.getAuditStatus() == null || merchant.getAuditStatus() != 1)) {
            throw new BizException(ResultCode.FORBIDDEN, "商家未通过平台审核，暂不能开启投放计划");
        }
        BidCampaign c = campaignMapper.selectById(id);
        if (c == null || !c.getMerchantId().equals(merchant.getId())) throw new BizException("投放计划不存在");
        c.setStatus(status);
        campaignMapper.updateById(c);
    }

    /** 商户修改投放计划：仅允许调整关键词、日预算与投放有效期（单次点击价由平台统一控制） */
    public void updateCampaign(Long merchantUserId, Long id, WebDTO.BidCampaignReq req) {
        Merchant merchant = merchantOf(merchantUserId);
        if (merchant.getAuditStatus() == null || merchant.getAuditStatus() != 1) {
            throw new BizException(ResultCode.FORBIDDEN, "商家未通过平台审核，暂不能修改投放计划");
        }
        BidCampaign c = campaignMapper.selectById(id);
        if (c == null || !c.getMerchantId().equals(merchant.getId())) throw new BizException("投放计划不存在");
        if (req == null) throw new BizException("参数不能为空");

        BigDecimal unitBid = platformUnitBid();
        double minDailyBudget = Math.max(unitBid.doubleValue(), sysConfigService.getDouble("bid.cpc.min_daily_budget", 5.00));

        if (req.getKeyword() != null && !req.getKeyword().isBlank()) {
            c.setKeyword(req.getKeyword().trim());
        }
        if (req.getDailyBudget() != null) {
            BigDecimal budget = BigDecimal.valueOf(req.getDailyBudget()).setScale(2, RoundingMode.HALF_UP);
            if (budget.doubleValue() < minDailyBudget || budget.compareTo(unitBid) < 0) {
                throw new BizException(String.format("日预算不能低于 ¥%.2f 且不能低于平台单次点击价 ¥%.2f", minDailyBudget, unitBid.doubleValue()));
            }
            c.setDailyBudget(budget);
        }
        try {
            if (req.getStartDate() != null && !req.getStartDate().isBlank()) {
                c.setStartDate(LocalDate.parse(req.getStartDate().trim()));
            }
            if (req.getEndDate() != null && !req.getEndDate().isBlank()) {
                c.setEndDate(LocalDate.parse(req.getEndDate().trim()));
            }
        } catch (Exception e) {
            throw new BizException("投放日期格式不正确，应为 yyyy-MM-dd");
        }
        if (c.getStartDate() != null && c.getEndDate() != null && c.getEndDate().isBefore(c.getStartDate())) {
            throw new BizException("结束日期不能早于开始日期");
        }
        c.setBid(unitBid);
        campaignMapper.updateById(c);
    }

    /* ---------- 用户端/列表页：取广告位 ---------- */

    /**
     * 根据关键词取生效中的推广广告（按平台统一单价 × 质量分降序）。
     * 过滤掉未营业、超配送范围、当日超预算及推广账户欠费（ad_balance < unitBid）的商户。
     */
    public List<Map<String, Object>> adsForKeyword(String keyword, Double lng, Double lat, Long userId) {
        if (keyword == null || keyword.isBlank()) return List.of();
        ensureTodayBudgetFresh();
        int maxAds = Math.max(0, Math.min(10, sysConfigService.getInt("bid.cpc.max_ads_per_search", 3)));
        if (maxAds == 0) return List.of();

        String kw = keyword.trim();
        LocalDate today = LocalDate.now();
        BigDecimal unitBid = platformUnitBid();
        List<BidCampaign> list = campaignMapper.selectList(new QueryWrapper<BidCampaign>()
                .eq("status", 1)
                .le("start_date", today)
                .ge("end_date", today));
        if (list.isEmpty()) return List.of();

        // 先按关键词粗筛，再批量查商户，消除循环内 merchantMapper.selectById N+1
        List<BidCampaign> matched = new ArrayList<>();
        Set<Long> merchantIds = new HashSet<>();
        String kwLower = kw.toLowerCase(Locale.ROOT);
        for (BidCampaign c : list) {
            String ck = c.getKeyword() == null ? "" : c.getKeyword().trim();
            String ckLower = ck.toLowerCase(Locale.ROOT);
            if (ckLower.isEmpty() || !(ckLower.equals(kwLower) || kwLower.contains(ckLower) || ckLower.contains(kwLower))) continue;
            matched.add(c);
            if (c.getMerchantId() != null) merchantIds.add(c.getMerchantId());
        }
        if (matched.isEmpty()) return List.of();

        Map<Long, Merchant> merchantMap = merchantIds.isEmpty() ? Collections.emptyMap()
                : merchantMapper.selectBatchIds(merchantIds).stream()
                .collect(Collectors.toMap(Merchant::getId, x -> x, (a, b) -> a));
        Map<Long, BigDecimal> balanceCache = new HashMap<>();

        List<Map<String, Object>> candidates = new ArrayList<>();
        for (BidCampaign c : matched) {
            Merchant m = merchantMap.get(c.getMerchantId());
            if (m == null || m.getAuditStatus() == null || m.getAuditStatus() != 1
                    || m.getOpenStatus() == null || m.getOpenStatus() != 1) continue;
            // 商户统一钱包余额不足以支付单次点击时自动停止展示（同商户复用本轮缓存）
            BigDecimal balance = balanceCache.computeIfAbsent(m.getId(), mid -> {
                if (walletService != null) {
                    com.waimai.entity.WalletAccount acc = walletService.getOrCreateMerchantWallet(mid);
                    return acc.getBalance() == null ? BigDecimal.ZERO : acc.getBalance();
                }
                return m.getAdBalance() == null ? BigDecimal.ZERO : m.getAdBalance();
            });
            if (balance.compareTo(unitBid) < 0) continue;
            // 用户带坐标时仅展示配送范围内的广告商家
            if (lng != null && lat != null && m.getLng() != null && m.getLat() != null) {
                double dist = GeoUtil.distanceKm(lng, lat, m.getLng().doubleValue(), m.getLat().doubleValue());
                if (!pricingService.inRange(m.getDeliveryRadiusKm(), dist)) continue;
            }
            // 当日预算控制
            BigDecimal spent = c.getTodaySpent() == null ? BigDecimal.ZERO : c.getTodaySpent();
            if (c.getDailyBudget() != null && spent.add(unitBid).compareTo(c.getDailyBudget()) > 0) continue;

            double rating = m.getRating() == null ? 4.5 : m.getRating().doubleValue();
            double salesNorm = m.getMonthlySales() == null ? 0 : Math.min(1.0, m.getMonthlySales() / 1000.0);
            double quality = 0.4 * (rating / 5.0) + 0.3 * salesNorm + 0.3 * 0.95;
            double ecpm = unitBid.doubleValue() * quality;

            Map<String, Object> m2 = new LinkedHashMap<>();
            m2.put("campaignId", c.getId());
            m2.put("merchantId", c.getMerchantId());
            m2.put("bid", unitBid);
            m2.put("ecpm", ecpm);
            candidates.add(m2);
        }
        candidates.sort((a, b) -> Double.compare((Double) b.get("ecpm"), (Double) a.get("ecpm")));
        // 按 merchantId 去重，防止同一商家多条计划霸占全部搜索广告位
        List<Map<String, Object>> result = new ArrayList<>(maxAds);
        Set<Long> seenMerchants = new HashSet<>();
        for (Map<String, Object> item : candidates) {
            Long mid = ((Number) item.get("merchantId")).longValue();
            if (seenMerchants.add(mid)) {
                result.add(item);
                if (result.size() >= maxAds) break;
            }
        }
        return result;
    }

    /** 记录一次广告曝光/点击（计费）。兼容原有 4 参调用签名。 */
    @org.springframework.transaction.annotation.Transactional(rollbackFor = Exception.class)
    public void log(Long campaignId, Long userId, Integer position, Integer clicked) {
        log(campaignId, userId, position, clicked, null);
    }

    /** 记录一次广告曝光/点击（计费），返回新插入的 bid_log.id 供前端上报在店停留时长。 */
    @org.springframework.transaction.annotation.Transactional(rollbackFor = Exception.class)
    public Long log(Long campaignId, Long userId, Integer position, Integer clicked, String visitorKey) {
        ensureTodayBudgetFresh();
        BidCampaign c = campaignMapper.selectById(campaignId);
        if (c == null || c.getStatus() == null || c.getStatus() != 1) return null;
        // 校验商家处于审核通过且营业中状态，避免已打烊/封禁商家被刷广告费
        Merchant m = merchantMapper.selectById(c.getMerchantId());
        if (m == null || !Integer.valueOf(1).equals(m.getAuditStatus()) || !Integer.valueOf(1).equals(m.getOpenStatus())) {
            return null;
        }
        LocalDate today = LocalDate.now(CN_ZONE);
        if (c.getStartDate() != null && today.isBefore(c.getStartDate())) return null;
        if (c.getEndDate() != null && today.isAfter(c.getEndDate())) return null;

        BigDecimal cost = (clicked != null && clicked == 1) ? platformUnitBid() : BigDecimal.ZERO;
        if (cost.compareTo(BigDecimal.ZERO) > 0) {
            // 1) 先原子抢占计划当日预算
            int updated = campaignMapper.update(null,
                    new UpdateWrapper<BidCampaign>()
                            .setSql("today_spent = IFNULL(today_spent, 0) + " + cost.toPlainString())
                            .eq("id", campaignId)
                            .eq("status", 1)
                            .apply("IFNULL(today_spent, 0) + " + cost.toPlainString() + " <= daily_budget"));
            if (updated == 0) return null;

            // 2) 再从商家统一钱包原子扣款并记录 AD_CLICK 流水；余额不足则回退当日预算
            boolean deducted;
            if (walletService != null) {
                deducted = walletService.deductAdClick(c.getMerchantId(), cost, campaignId, c.getKeyword());
            } else {
                int balRows = merchantMapper.update(null,
                        new UpdateWrapper<Merchant>()
                                .setSql("ad_balance = IFNULL(ad_balance, 0) - " + cost.toPlainString())
                                .eq("id", c.getMerchantId())
                                .apply("IFNULL(ad_balance, 0) >= " + cost.toPlainString()));
                deducted = balRows > 0;
            }
            if (!deducted) {
                campaignMapper.update(null,
                        new UpdateWrapper<BidCampaign>()
                                .setSql("today_spent = GREATEST(0, IFNULL(today_spent, 0) - " + cost.toPlainString() + ")")
                                .eq("id", campaignId));
                return null;
            }
        }
        BidLog log = new BidLog();
        log.setCampaignId(campaignId);
        log.setUserId(userId);
        log.setPosition(position == null ? 1 : position);
        log.setClicked(clicked == null ? 0 : clicked);
        log.setCost(cost);
        log.setVisitorKey(visitorKey);
        bidLogMapper.insert(log);
        return log.getId();
    }

    /** 去重窗口命中时找回同访客同计划最近一次点击的 logId，便于继续累加在店停留时长 */
    public Long findRecentLogId(Long campaignId, Long userId, String visitorKey) {
        if (campaignId == null || campaignId <= 0) return null;
        QueryWrapper<BidLog> q = new QueryWrapper<BidLog>()
                .eq("campaign_id", campaignId)
                .eq("clicked", 1)
                .ge("created_at", LocalDateTime.now().minusMinutes(10))
                .orderByDesc("id")
                .last("LIMIT 1");
        if (userId != null) {
            q.eq("user_id", userId);
        } else if (visitorKey != null && !visitorKey.isBlank()) {
            q.eq("visitor_key", visitorKey);
        } else {
            return null;
        }
        BidLog latest = bidLogMapper.selectOne(q);
        return latest == null ? null : latest.getId();
    }

    /** 上报并累加某次广告点击进店后的页面停留秒数（严格校验访客归属，堵住匿名/同 IP IDOR 篡改，封顶 1800s） */
    public void recordStay(Long logId, int addSeconds, Long userId, String visitorKey) {
        if (logId == null || logId <= 0 || addSeconds <= 0) return;
        int clamped = Math.min(addSeconds, MAX_STAY_SECONDS);
        BidLog existing = bidLogMapper.selectById(logId);
        if (existing == null || !Integer.valueOf(1).equals(existing.getClicked())) return;
        if (existing.getCreatedAt() != null && existing.getCreatedAt().isBefore(LocalDateTime.now().minusHours(24))) {
            return;
        }
        // 严格归属校验：
        // 1) 已登录点击记录（existing.userId != null）必须由同一登录用户上报，不再允许凭 visitorKey 或同出口 IP 越权修改；
        // 2) 匿名点击记录仅当 existing.visitorKey 非空、非纯 IP 兜底键且与本次 visitorKey 精确一致时放行，空归属记录一律拒绝
        boolean ownerMatched;
        if (existing.getUserId() != null) {
            ownerMatched = existing.getUserId().equals(userId);
        } else {
            String storedKey = existing.getVisitorKey();
            ownerMatched = storedKey != null
                    && !storedKey.isBlank()
                    && !storedKey.startsWith("ip:")
                    && storedKey.equals(visitorKey);
        }
        if (!ownerMatched) return;

        bidLogMapper.update(null, new UpdateWrapper<BidLog>()
                .setSql("stay_seconds = LEAST(" + MAX_STAY_SECONDS + ", IFNULL(stay_seconds, 0) + " + clamped + ")")
                .eq("id", logId));
    }

    /* ---------- 商户端：关键词点击日志、转化归因与脱敏统计 ---------- */

    /**
     * 查询某条搜索关键词推广计划的点击日志、在店停留、购买明细与转化统计。
     * 姓名与手机号在服务端直接按外卖小票规则中间星号脱敏，避免明文隐私泄露。
     */
    public Map<String, Object> campaignLogs(Long merchantUserId, Long campaignId,
                                            Integer days, String purchased,
                                            Integer page, Integer size) {
        ensureTodayBudgetFresh();
        Merchant merchant = merchantOf(merchantUserId);
        BidCampaign campaign = campaignMapper.selectById(campaignId);
        if (campaign == null || !merchant.getId().equals(campaign.getMerchantId())) {
            throw new BizException(ResultCode.FORBIDDEN, "推广计划不存在或无权查看");
        }

        int p = page == null || page < 1 ? 1 : Math.min(page, 10000);
        int s = size == null || size < 1 ? 15 : Math.min(size, 100);
        // days == 0 表示查询全部，正数钳制在 [1, 90] 避免极大值导致 LocalDate.minusDays 抛 DateTimeException
        int d = days == null ? 7 : (days <= 0 ? 0 : Math.min(days, 90));
        LocalDateTime since = null;
        if (d == 1) {
            since = LocalDate.now(CN_ZONE).atStartOfDay();
        } else if (d > 1) {
            since = LocalDate.now(CN_ZONE).minusDays(d - 1L).atStartOfDay();
        }

        QueryWrapper<BidLog> logQuery = new QueryWrapper<BidLog>()
                .eq("campaign_id", campaignId)
                .eq("clicked", 1)
                .orderByDesc("created_at")
                .orderByDesc("id")
                .last("LIMIT 2000");
        if (since != null) {
            logQuery.ge("created_at", since);
        }
        List<BidLog> rawLogs = bidLogMapper.selectList(logQuery);
        if (rawLogs == null) rawLogs = List.of();

        // 1) 批量拉取点击用户信息（0 N+1）
        Set<Long> userIds = rawLogs.stream()
                .map(BidLog::getUserId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        Map<Long, com.waimai.entity.User> userMap = (userMapper == null || userIds.isEmpty())
                ? Collections.emptyMap()
                : userMapper.selectBatchIds(userIds).stream()
                .filter(Objects::nonNull)
                .collect(Collectors.toMap(com.waimai.entity.User::getId, u -> u, (a, b) -> a));

        // 2) 计算每条点击的归因窗口：从 clickTime 到 min(clickTime + 2h, 同用户下一次同计划点击时间)
        LocalDateTime minClickAt = rawLogs.stream()
                .map(BidLog::getCreatedAt).filter(Objects::nonNull)
                .min(LocalDateTime::compareTo).orElse(null);
        LocalDateTime maxClickAt = rawLogs.stream()
                .map(BidLog::getCreatedAt).filter(Objects::nonNull)
                .max(LocalDateTime::compareTo).orElse(null);

        Map<Long, List<com.waimai.entity.Orders>> ordersByUser = new HashMap<>();
        Map<Long, List<com.waimai.entity.OrderItem>> itemsByOrder = new HashMap<>();
        if (ordersMapper != null && !userIds.isEmpty() && minClickAt != null && maxClickAt != null) {
            List<com.waimai.entity.Orders> merchantOrders = ordersMapper.selectList(
                    new QueryWrapper<com.waimai.entity.Orders>()
                            .eq("merchant_id", merchant.getId())
                            .in("user_id", userIds)
                            .ge("created_at", minClickAt)
                            .le("created_at", maxClickAt.plusHours(ATTRIBUTION_WINDOW_HOURS))
                            .orderByAsc("created_at"));
            if (merchantOrders != null && !merchantOrders.isEmpty()) {
                Set<Long> orderIds = new HashSet<>();
                for (com.waimai.entity.Orders o : merchantOrders) {
                    if (o.getUserId() == null) continue;
                    ordersByUser.computeIfAbsent(o.getUserId(), k -> new ArrayList<>()).add(o);
                    if (o.getId() != null) orderIds.add(o.getId());
                }
                if (orderItemMapper != null && !orderIds.isEmpty()) {
                    List<com.waimai.entity.OrderItem> allItems = orderItemMapper.selectList(
                            new QueryWrapper<com.waimai.entity.OrderItem>().in("order_id", orderIds));
                    if (allItems != null) {
                        for (com.waimai.entity.OrderItem it : allItems) {
                            itemsByOrder.computeIfAbsent(it.getOrderId(), k -> new ArrayList<>()).add(it);
                        }
                    }
                }
            }
        }

        // 3) 批量拉取点击窗口内的加购事件，辅助判断用户进店后的互动深度
        Map<String, List<LocalDateTime>> cartAddTimesByKey = new HashMap<>();
        if (trafficMapper != null && minClickAt != null && maxClickAt != null) {
            List<com.waimai.entity.ShopTrafficEvent> cartEvents = trafficMapper.selectList(
                    new QueryWrapper<com.waimai.entity.ShopTrafficEvent>()
                            .eq("merchant_id", merchant.getId())
                            .eq("event_type", "CART_ADD")
                            .ge("created_at", minClickAt)
                            .le("created_at", maxClickAt.plusHours(ATTRIBUTION_WINDOW_HOURS)));
            if (cartEvents != null) {
                for (com.waimai.entity.ShopTrafficEvent ev : cartEvents) {
                    if (ev.getCreatedAt() == null) continue;
                    if (ev.getUserId() != null) {
                        cartAddTimesByKey.computeIfAbsent("u:" + ev.getUserId(), k -> new ArrayList<>()).add(ev.getCreatedAt());
                    }
                    if (ev.getVisitorKey() != null && !ev.getVisitorKey().isBlank()) {
                        cartAddTimesByKey.computeIfAbsent(ev.getVisitorKey(), k -> new ArrayList<>()).add(ev.getCreatedAt());
                    }
                }
            }
        }

        // 4) 预计算同用户下一次点击时间，防止同一订单被重复归因到多次连续点击
        List<BidLog> ascLogs = new ArrayList<>(rawLogs);
        ascLogs.sort(Comparator.comparing(BidLog::getCreatedAt, Comparator.nullsLast(Comparator.naturalOrder()))
                .thenComparing(BidLog::getId, Comparator.nullsLast(Comparator.naturalOrder())));
        Map<Long, LocalDateTime> nextClickByLogId = new HashMap<>();
        Map<Long, BidLog> prevLogByUser = new HashMap<>();
        for (BidLog l : ascLogs) {
            if (l.getUserId() == null) continue;
            BidLog prev = prevLogByUser.put(l.getUserId(), l);
            if (prev != null && prev.getId() != null && l.getCreatedAt() != null) {
                nextClickByLogId.put(prev.getId(), l.getCreatedAt());
            }
        }

        // 5) 逐条装配视图并汇总统计
        Set<String> uniqueVisitors = new HashSet<>();
        BigDecimal totalCost = BigDecimal.ZERO;
        long totalStaySec = 0L;
        int staySampleCount = 0;
        int cartAddCount = 0;
        int convertedClicks = 0;
        int totalValidOrders = 0;
        BigDecimal totalGmv = BigDecimal.ZERO;

        List<Map<String, Object>> allRows = new ArrayList<>(rawLogs.size());
        for (BidLog l : rawLogs) {
            BigDecimal cost = l.getCost() == null ? BigDecimal.ZERO : l.getCost();
            totalCost = totalCost.add(cost);

            String visitorToken = l.getUserId() != null
                    ? ("u:" + l.getUserId())
                    : (l.getVisitorKey() != null && !l.getVisitorKey().isBlank() ? l.getVisitorKey() : ("log:" + l.getId()));
            uniqueVisitors.add(visitorToken);

            Integer stay = l.getStaySeconds();
            if (stay != null && stay > 0) {
                totalStaySec += stay;
                staySampleCount++;
            }

            LocalDateTime clickAt = l.getCreatedAt();
            LocalDateTime winEnd = clickAt == null ? null : clickAt.plusHours(ATTRIBUTION_WINDOW_HOURS);
            LocalDateTime nextAt = l.getId() == null ? null : nextClickByLogId.get(l.getId());
            if (winEnd != null && nextAt != null && nextAt.isBefore(winEnd)) {
                winEnd = nextAt;
            }

            // 加购判断
            boolean cartAdded = false;
            if (clickAt != null && winEnd != null) {
                List<LocalDateTime> cTimes = l.getUserId() != null
                        ? cartAddTimesByKey.get("u:" + l.getUserId())
                        : (l.getVisitorKey() != null ? cartAddTimesByKey.get(l.getVisitorKey()) : null);
                if (cTimes != null) {
                    for (LocalDateTime ct : cTimes) {
                        if (!ct.isBefore(clickAt) && ct.isBefore(winEnd)) {
                            cartAdded = true;
                            break;
                        }
                    }
                }
            }

            // 订单归因
            List<com.waimai.entity.Orders> matchedOrders = new ArrayList<>();
            if (l.getUserId() != null && clickAt != null && winEnd != null) {
                List<com.waimai.entity.Orders> uOrders = ordersByUser.getOrDefault(l.getUserId(), List.of());
                for (com.waimai.entity.Orders o : uOrders) {
                    if (o.getCreatedAt() == null) continue;
                    if (!o.getCreatedAt().isBefore(clickAt) && o.getCreatedAt().isBefore(winEnd)) {
                        matchedOrders.add(o);
                    }
                }
            }
            List<com.waimai.entity.Orders> validOrders = matchedOrders.stream()
                    .filter(o -> !EXCLUDED_ORDER_STATUS.contains(o.getStatus()))
                    .toList();

            boolean purchasedValid = !validOrders.isEmpty();
            if (purchasedValid) {
                cartAdded = true;
                convertedClicks++;
                totalValidOrders += validOrders.size();
            }
            if (cartAdded) cartAddCount++;

            // 汇总本次点击带来的订单与菜品详情（优先展示有效成交单，其次展示最近一笔未支付/退款单）
            List<com.waimai.entity.Orders> displayOrders = purchasedValid ? validOrders : matchedOrders;
            BigDecimal rowOrderAmount = BigDecimal.ZERO;
            List<Map<String, Object>> dishList = new ArrayList<>();
            Long primaryOrderId = null;
            String primaryOrderNo = null;
            String primaryOrderStatus = null;
            for (com.waimai.entity.Orders o : displayOrders) {
                if (primaryOrderId == null) {
                    primaryOrderId = o.getId();
                    primaryOrderNo = o.getOrderNo();
                    primaryOrderStatus = o.getStatus();
                }
                if (!EXCLUDED_ORDER_STATUS.contains(o.getStatus()) && o.getPayAmount() != null) {
                    rowOrderAmount = rowOrderAmount.add(o.getPayAmount());
                    totalGmv = totalGmv.add(o.getPayAmount());
                }
                for (com.waimai.entity.OrderItem it : itemsByOrder.getOrDefault(o.getId(), List.of())) {
                    Map<String, Object> di = new LinkedHashMap<>();
                    di.put("dishName", it.getDishName());
                    di.put("specText", it.getSpecText());
                    di.put("quantity", it.getQuantity());
                    di.put("price", it.getPrice());
                    dishList.add(di);
                }
            }

            // 姓名与手机号严格按外卖小票规则脱敏
            com.waimai.entity.User u = l.getUserId() == null ? null : userMap.get(l.getUserId());
            String maskedName = u == null ? "匿名访客" : maskPersonName(u.getNickname());
            String maskedPhone = u == null ? "" : maskPhoneNumber(u.getPhone());

            String purchaseStatus;
            if (purchasedValid) {
                purchaseStatus = "PURCHASED";
            } else if (!matchedOrders.isEmpty()) {
                purchaseStatus = "PENDING_PAYMENT".equals(primaryOrderStatus) ? "UNPAID" : "CANCELLED_OR_REFUNDED";
            } else {
                purchaseStatus = "NONE";
            }

            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", l.getId());
            row.put("clickedAt", clickAt);
            row.put("position", l.getPosition());
            row.put("cost", cost.setScale(2, RoundingMode.HALF_UP));
            row.put("visitorName", maskedName);
            row.put("visitorPhone", maskedPhone);
            row.put("isGuest", u == null);
            row.put("staySeconds", stay);
            row.put("cartAdded", cartAdded);
            row.put("purchased", purchasedValid);
            row.put("purchaseStatus", purchaseStatus);
            row.put("orderCount", validOrders.size());
            row.put("orderId", primaryOrderId);
            row.put("orderNo", primaryOrderNo);
            row.put("orderStatus", primaryOrderStatus);
            row.put("orderAmount", rowOrderAmount.setScale(2, RoundingMode.HALF_UP));
            row.put("items", dishList);
            allRows.add(row);
        }

        // 6) 按购买状态过滤并分页
        String filterPurchased = purchased == null ? "" : purchased.trim().toUpperCase(Locale.ROOT);
        List<Map<String, Object>> filtered = allRows;
        if ("YES".equals(filterPurchased) || "TRUE".equals(filterPurchased) || "1".equals(filterPurchased)) {
            filtered = allRows.stream().filter(r -> Boolean.TRUE.equals(r.get("purchased"))).toList();
        } else if ("NO".equals(filterPurchased) || "FALSE".equals(filterPurchased) || "0".equals(filterPurchased)) {
            filtered = allRows.stream().filter(r -> !Boolean.TRUE.equals(r.get("purchased"))).toList();
        }

        int total = filtered.size();
        int from = Math.min((p - 1) * s, total);
        int to = Math.min(from + s, total);
        List<Map<String, Object>> pageRows = filtered.subList(from, to);

        int totalClicks = rawLogs.size();
        double cvr = totalClicks == 0 ? 0.0
                : BigDecimal.valueOf(convertedClicks * 100.0 / totalClicks).setScale(1, RoundingMode.HALF_UP).doubleValue();
        double roi = totalCost.compareTo(BigDecimal.ZERO) > 0
                ? totalGmv.divide(totalCost, 2, RoundingMode.HALF_UP).doubleValue() : 0.0;
        Integer avgStay = staySampleCount == 0 ? null : (int) Math.round((double) totalStaySec / staySampleCount);

        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("totalClicks", totalClicks);
        summary.put("uniqueVisitors", uniqueVisitors.size());
        summary.put("totalCost", totalCost.setScale(2, RoundingMode.HALF_UP));
        summary.put("avgStaySeconds", avgStay);
        summary.put("staySampleCount", staySampleCount);
        summary.put("cartAddCount", cartAddCount);
        summary.put("convertedClicks", convertedClicks);
        summary.put("orderCount", totalValidOrders);
        summary.put("conversionRate", cvr);
        summary.put("gmv", totalGmv.setScale(2, RoundingMode.HALF_UP));
        summary.put("roi", roi);
        summary.put("attributionHours", ATTRIBUTION_WINDOW_HOURS);

        Map<String, Object> campVo = new LinkedHashMap<>();
        campVo.put("id", campaign.getId());
        campVo.put("keyword", campaign.getKeyword());
        campVo.put("dailyBudget", campaign.getDailyBudget());
        campVo.put("todaySpent", campaign.getTodaySpent());
        campVo.put("bid", platformUnitBid());
        campVo.put("status", campaign.getStatus());

        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("campaign", campVo);
        resp.put("summary", summary);
        resp.put("records", pageRows);
        resp.put("total", total);
        resp.put("page", p);
        resp.put("size", s);
        return resp;
    }

    /** 仿外卖小票规则：姓名中间星号脱敏（1字->*，2字->张*，3字+->黄*明） */
    public static String maskPersonName(String raw) {
        if (raw == null || raw.isBlank()) return "匿名顾客";
        String s = raw.trim();
        int[] cps = s.codePoints().toArray();
        if (cps.length == 1) return "*";
        if (cps.length == 2) return new String(cps, 0, 1) + "*";
        return new String(cps, 0, 1)
                + "*".repeat(cps.length - 2)
                + new String(cps, cps.length - 1, 1);
    }

    /** 仿外卖小票规则：手机号中间星号脱敏（11位->138****0001） */
    public static String maskPhoneNumber(String raw) {
        if (raw == null || raw.isBlank()) return "";
        String digits = raw.trim().replaceAll("[\\s-]+", "").replaceFirst("^\\+?86", "");
        if (digits.length() >= 11) {
            return digits.substring(0, 3) + "****" + digits.substring(digits.length() - 4);
        }
        if (digits.length() >= 7) {
            return digits.substring(0, 3) + "*".repeat(Math.max(2, digits.length() - 5))
                    + digits.substring(digits.length() - 2);
        }
        if (digits.length() >= 3) {
            return digits.charAt(0) + "*".repeat(digits.length() - 2) + digits.charAt(digits.length() - 1);
        }
        return "***";
    }
}
