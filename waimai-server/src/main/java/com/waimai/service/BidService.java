package com.waimai.service;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.waimai.common.exception.BizException;
import com.waimai.common.result.ResultCode;
import com.waimai.common.util.GeoUtil;
import com.waimai.dto.WebDTO;
import com.waimai.entity.BidCampaign;
import com.waimai.entity.BidLog;
import com.waimai.entity.Merchant;
import com.waimai.mapper.BidCampaignMapper;
import com.waimai.mapper.BidLogMapper;
import com.waimai.mapper.MerchantMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 竞价排名：商户投放广告位，搜索/列表页按 eCPM（出价×质量分）插入广告位。
 * 广告位固定插入列表第 1/4/7 位，带"广告"标识。
 */
@Service
@RequiredArgsConstructor
public class BidService {

    private final BidCampaignMapper campaignMapper;
    private final BidLogMapper bidLogMapper;
    private final MerchantMapper merchantMapper;
    private final PricingService pricingService;

    /* ---------- 商户端：投放管理 ---------- */

    private Merchant merchantOf(Long merchantUserId) {
        Merchant m = merchantMapper.selectOne(new QueryWrapper<Merchant>().eq("user_id", merchantUserId));
        if (m == null) throw new BizException("非商户账号");
        return m;
    }

    private Long merchantIdOf(Long merchantUserId) {
        return merchantOf(merchantUserId).getId();
    }

    public List<BidCampaign> myCampaigns(Long merchantUserId) {
        Long merchantId = merchantIdOf(merchantUserId);
        return campaignMapper.selectList(new QueryWrapper<BidCampaign>()
                .eq("merchant_id", merchantId).orderByDesc("created_at"));
    }

    public void createCampaign(Long merchantUserId, WebDTO.BidCampaignReq req) {
        Merchant merchant = merchantOf(merchantUserId);
        if (merchant.getAuditStatus() == null || merchant.getAuditStatus() != 1) {
            throw new BizException(ResultCode.FORBIDDEN, "商家未通过平台审核，暂不能创建投放计划");
        }
        if (req == null || req.getKeyword() == null || req.getKeyword().isBlank()) {
            throw new BizException("关键词不能为空");
        }
        if (req.getBid() == null || req.getBid() <= 0) {
            throw new BizException("出价必须大于0");
        }
        BigDecimal bid = BigDecimal.valueOf(req.getBid());
        BigDecimal dailyBudget = req.getDailyBudget() == null ? BigDecimal.valueOf(100) : BigDecimal.valueOf(req.getDailyBudget());
        if (dailyBudget.compareTo(BigDecimal.ZERO) <= 0 || dailyBudget.compareTo(bid) < 0) {
            throw new BizException("日预算必须大于 0 且不低于单次出价");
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
        c.setBid(bid);
        c.setDailyBudget(dailyBudget);
        c.setTodaySpent(BigDecimal.ZERO);
        c.setStatus(1);
        c.setStartDate(start);
        c.setEndDate(end);
        campaignMapper.insert(c);
    }

    public void updateStatus(Long merchantUserId, Long id, Integer status) {
        Long merchantId = merchantIdOf(merchantUserId);
        BidCampaign c = campaignMapper.selectById(id);
        if (c == null || !c.getMerchantId().equals(merchantId)) throw new BizException("投放计划不存在");
        c.setStatus(status);
        campaignMapper.updateById(c);
    }

    /* ---------- 用户端/列表页：取广告位 ---------- */

    /**
     * 根据关键词取生效中的竞价广告（按 eCPM 降序）。
     * eCPM = 出价 × 质量分；质量分 = 0.4×评分 + 0.3×销量归一 + 0.3×履约率。
     * 返回：campaignId + merchantId + bid + ecpm（供列表页插入广告位）。
     */
    public List<Map<String, Object>> adsForKeyword(String keyword, Double lng, Double lat, Long userId) {
        if (keyword == null || keyword.isBlank()) return List.of();
        String kw = keyword.trim();
        LocalDate today = LocalDate.now();
        List<BidCampaign> list = campaignMapper.selectList(new QueryWrapper<BidCampaign>()
                .eq("status", 1)
                .le("start_date", today)
                .ge("end_date", today));
        List<Map<String, Object>> result = new ArrayList<>();
        for (BidCampaign c : list) {
            String ck = c.getKeyword() == null ? "" : c.getKeyword().trim();
            if (ck.isEmpty() || !(ck.equalsIgnoreCase(kw) || kw.contains(ck) || ck.contains(kw))) continue;
            Merchant m = merchantMapper.selectById(c.getMerchantId());
            if (m == null || m.getAuditStatus() == null || m.getAuditStatus() != 1
                    || m.getOpenStatus() == null || m.getOpenStatus() != 1) continue;
            // 用户带坐标时仅展示配送范围内的广告商家，避免推 1900 公里外无法下单的店铺
            if (lng != null && lat != null && m.getLng() != null && m.getLat() != null) {
                double dist = GeoUtil.distanceKm(lng, lat, m.getLng().doubleValue(), m.getLat().doubleValue());
                if (!pricingService.inRange(m.getDeliveryRadiusKm(), dist)) continue;
            }
            // 当日预算控制
            if (c.getTodaySpent() != null && c.getDailyBudget() != null
                    && c.getTodaySpent().compareTo(c.getDailyBudget()) >= 0) continue;
            double rating = m.getRating() == null ? 4.5 : m.getRating().doubleValue();
            double salesNorm = m.getMonthlySales() == null ? 0 : Math.min(1.0, m.getMonthlySales() / 1000.0);
            double quality = 0.4 * (rating / 5.0) + 0.3 * salesNorm + 0.3 * 0.95; // 履约率简化 0.95
            double ecpm = c.getBid().doubleValue() * quality;

            Map<String, Object> m2 = new LinkedHashMap<>();
            m2.put("campaignId", c.getId());
            m2.put("merchantId", c.getMerchantId());
            m2.put("bid", c.getBid());
            m2.put("ecpm", ecpm);
            result.add(m2);
        }
        result.sort((a, b) -> Double.compare((Double) b.get("ecpm"), (Double) a.get("ecpm")));
        return result;
    }

    /** 记录一次广告曝光/点击（计费）。CPC 计费：点击时原子扣减日预算，未生效计划不扣费。 */
    public void log(Long campaignId, Long userId, Integer position, Integer clicked) {
        BidCampaign c = campaignMapper.selectById(campaignId);
        if (c == null || c.getStatus() == null || c.getStatus() != 1) return;
        java.time.LocalDate today = java.time.LocalDate.now();
        if (c.getStartDate() != null && today.isBefore(c.getStartDate())) return;
        if (c.getEndDate() != null && today.isAfter(c.getEndDate())) return;

        BigDecimal cost = (clicked != null && clicked == 1 && c.getBid() != null) ? c.getBid() : BigDecimal.ZERO;
        if (cost.compareTo(BigDecimal.ZERO) > 0) {
            // 原子条件更新日消耗，防止并发超预算或丢失计费
            int updated = campaignMapper.update(null,
                    new com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper<BidCampaign>()
                            .setSql("today_spent = IFNULL(today_spent, 0) + " + cost.toPlainString())
                            .eq("id", campaignId)
                            .eq("status", 1)
                            .apply("IFNULL(today_spent, 0) + " + cost.toPlainString() + " <= daily_budget"));
            if (updated == 0) return;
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
