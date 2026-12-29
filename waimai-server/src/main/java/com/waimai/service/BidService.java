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

    /** 跨自然日懒补偿：确保今日花费不会残留昨日或历史演示数据（同日内零 DB/Redis 开销） */
    private void ensureTodayBudgetFresh() {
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

    /** 记录一次广告曝光/点击（计费）。点击时按平台统一单价原子扣减商家推广余额与日预算。 */
    @org.springframework.transaction.annotation.Transactional(rollbackFor = Exception.class)
    public void log(Long campaignId, Long userId, Integer position, Integer clicked) {
        ensureTodayBudgetFresh();
        BidCampaign c = campaignMapper.selectById(campaignId);
        if (c == null || c.getStatus() == null || c.getStatus() != 1) return;
        // 校验商家处于审核通过且营业中状态，避免已打烊/封禁商家被刷广告费
        Merchant m = merchantMapper.selectById(c.getMerchantId());
        if (m == null || !Integer.valueOf(1).equals(m.getAuditStatus()) || !Integer.valueOf(1).equals(m.getOpenStatus())) {
            return;
        }
        LocalDate today = LocalDate.now();
        if (c.getStartDate() != null && today.isBefore(c.getStartDate())) return;
        if (c.getEndDate() != null && today.isAfter(c.getEndDate())) return;

        BigDecimal cost = (clicked != null && clicked == 1) ? platformUnitBid() : BigDecimal.ZERO;
        if (cost.compareTo(BigDecimal.ZERO) > 0) {
            // 1) 先原子抢占计划当日预算
            int updated = campaignMapper.update(null,
                    new UpdateWrapper<BidCampaign>()
                            .setSql("today_spent = IFNULL(today_spent, 0) + " + cost.toPlainString())
                            .eq("id", campaignId)
                            .eq("status", 1)
                            .apply("IFNULL(today_spent, 0) + " + cost.toPlainString() + " <= daily_budget"));
            if (updated == 0) return;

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
                return;
            }
        }
        BidLog log = new BidLog();
        log.setCampaignId(campaignId);
        log.setUserId(userId);
        log.setPosition(position);
        log.setClicked(clicked == null ? 0 : clicked);
        log.setCost(cost);
        bidLogMapper.insert(log);
    }
}
