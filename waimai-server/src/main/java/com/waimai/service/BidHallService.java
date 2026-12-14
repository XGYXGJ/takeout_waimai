package com.waimai.service;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.waimai.common.exception.BizException;
import com.waimai.entity.HallOffer;
import com.waimai.entity.HallWinner;
import com.waimai.entity.Merchant;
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
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 竞价大厅：首页「本周星选」每周固定 3 个展示位，商户按自然周出价。
 * 排序规则：出价高者上榜（价高者得），同价按首次出价时间先后（先到先得）。
 * 榜单实时生效：商户改价立刻影响排名；每周一凌晨把上一周最终榜单结算存档到 hall_winner，供管理端回溯。
 */
@Service
@RequiredArgsConstructor
public class BidHallService {

    /** 每周展示位数（首页星选位数量） */
    public static final int SLOTS = 3;

    /** 单次出价上限（元/周） */
    private static final double MAX_AMOUNT = 99999;

    private final HallOfferMapper offerMapper;
    private final HallWinnerMapper winnerMapper;
    private final MerchantMapper merchantMapper;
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

    /** 商户视角：本周标识 + 实时榜单 + 我的出价与排名 */
    public Map<String, Object> merchantView(Long merchantUserId) {
        Merchant m = merchantOf(merchantUserId);
        String week = currentWeekKey();
        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("weekKey", week);
        resp.put("slots", currentSlots());
        resp.put("minAmount", minOfferAmount());
        resp.put("maxAmount", maxOfferAmount());
        resp.put("board", board(week, null));
        HallOffer mine = offerMapper.selectOne(new QueryWrapper<HallOffer>()
                .eq("merchant_id", m.getId()).eq("week_key", week));
        resp.put("myAmount", mine == null ? null : mine.getAmount());
        resp.put("myRank", mine == null ? null : rankOf(week, m.getId()));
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

    /* ---------- 用户端 ---------- */

    /**
     * 首页「本周星选」：当前周实时出价 Top3（价高者得）。
     * 已下架/被封禁的商家不上榜，因此多取几个候选再过滤到 SLOTS 个。
     */
    public List<Map<String, Object>> winnersView() {
        int slots = currentSlots();
        List<Map<String, Object>> candidates = board(currentWeekKey(), slots * 3);
        List<Map<String, Object>> result = new ArrayList<>();
        for (Map<String, Object> vo : candidates) {
            if (Boolean.TRUE.equals(vo.get("open"))) {
                result.add(vo);
                if (result.size() >= slots) break;
            }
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
        List<Map<String, Object>> top = board(week, currentSlots());
        for (int i = 0; i < top.size(); i++) {
            Map<String, Object> vo = top.get(i);
            HallWinner w = new HallWinner();
            w.setWeekKey(week);
            w.setMerchantId(((Number) vo.get("merchantId")).longValue());
            w.setAmount(new BigDecimal(String.valueOf(vo.get("amount"))));
            w.setRankNo(i + 1);
            w.setSettledAt(LocalDateTime.now());
            winnerMapper.insert(w);
        }
    }

    /* ---------- 内部 ---------- */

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
