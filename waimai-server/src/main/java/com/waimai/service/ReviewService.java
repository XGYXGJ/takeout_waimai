package com.waimai.service;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.waimai.common.exception.BizException;
import com.waimai.common.result.ResultCode;
import com.waimai.common.util.SensitiveWordUtil;
import com.waimai.dto.WebDTO;
import com.waimai.entity.Orders;
import com.waimai.entity.Review;
import com.waimai.mapper.MerchantMapper;
import com.waimai.mapper.OrdersMapper;
import com.waimai.mapper.ReviewMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 评价：提交（完成后）、商家详情页评价列表、我的评价、商家回复。
 * 提交后异步触发情感分析，负评（NEG 且置信度高）进管理端待处理。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ReviewService {

    private final ReviewMapper reviewMapper;
    private final OrdersMapper ordersMapper;
    private final AiService aiService;
    private final MerchantService merchantService;
    private final MerchantMapper merchantMapper;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.waimai.mapper.UserMapper userMapper;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.waimai.common.cache.HotCache hotCache;

    @org.springframework.transaction.annotation.Transactional(rollbackFor = Exception.class)
    public void submit(Long userId, Long orderId, WebDTO.ReviewReq req) {
        Orders o = ordersMapper.selectOne(new QueryWrapper<Orders>()
                .eq("id", orderId)
                .last("FOR UPDATE"));
        if (o == null) o = ordersMapper.selectById(orderId);
        if (o == null || !o.getUserId().equals(userId)) throw new BizException("订单不存在");
        if (!"DELIVERED".equals(o.getStatus())) throw new BizException("订单未完成，无法评价");
        Long existing = reviewMapper.selectCount(new QueryWrapper<Review>().eq("order_id", orderId));
        if (existing != null && existing > 0) throw new BizException("该订单已评价");

        int ratingVal = req.getRating() == null ? 5 : req.getRating();
        if (ratingVal < 1 || ratingVal > 5) {
            throw new BizException("评分需在 1 ~ 5 星之间");
        }
        Review r = new Review();
        r.setOrderId(orderId);
        r.setUserId(userId);
        r.setMerchantId(o.getMerchantId());
        r.setRating(ratingVal);
        // UGC 入库前过 DFA 敏感词表（设计文档第 9 章）：违规词替换为 * 后再落库
        r.setContent(SensitiveWordUtil.filter(req.getContent()));
        r.setImages(req.getImages());
        reviewMapper.insert(r);
        refreshMerchantRating(o.getMerchantId());
        if (hotCache != null) {
            if (o.getMerchantId() != null) hotCache.evictAfterCommit("merchant:detail:" + o.getMerchantId());
            hotCache.evictPrefixAfterCommit("merchant:home:", "merchant:list:", "hall:");
        }

        // 异步情感分析（确保事务提交后再触发，避免异步线程查不到未提交的评价记录）
        Long reviewId = r.getId();
        if (org.springframework.transaction.support.TransactionSynchronizationManager.isSynchronizationActive()) {
            org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(
                    new org.springframework.transaction.support.TransactionSynchronization() {
                        @Override
                        public void afterCommit() {
                            aiService.analyzeSentimentAsync(reviewId);
                        }
                    });
        } else {
            aiService.analyzeSentimentAsync(reviewId);
        }
    }

    /** 评价落库后同步重算商家平均评分并写回 merchant.rating */
    private void refreshMerchantRating(Long merchantId) {
        if (merchantId == null) return;
        List<Review> all = reviewMapper.selectList(new QueryWrapper<Review>().eq("merchant_id", merchantId));
        if (all.isEmpty()) return;
        double avg = all.stream().filter(rv -> rv.getRating() != null)
                .mapToInt(Review::getRating).average().orElse(5.0);
        java.math.BigDecimal rounded = java.math.BigDecimal.valueOf(avg)
                .setScale(1, java.math.RoundingMode.HALF_UP);
        com.waimai.entity.Merchant upd = new com.waimai.entity.Merchant();
        upd.setId(merchantId);
        upd.setRating(rounded);
        merchantMapper.updateById(upd);
    }

    /**
     * 公开商家详情页评价（@PublicApi 匿名可访问）：
     * 严格最小化输出字段，严禁向匿名访客暴露 orderId / orderNo / orderPayAmount / userId / userPhone / 情感内部分数。
     */
    public Map<String, Object> merchantReviews(Long merchantId, int limit) {
        int safeLimit = Math.min(Math.max(1, limit), 100);
        List<Review> list = reviewMapper.selectList(new QueryWrapper<Review>()
                .eq("merchant_id", merchantId)
                .orderByDesc("created_at")
                .orderByDesc("id")
                .last("limit " + safeLimit));
        if (list == null) list = java.util.Collections.emptyList();

        // 汇总：仅查 rating 列避免拉取历史大文本，并过滤 rating==null 防 NPE
        List<Review> allRatings = reviewMapper.selectList(new QueryWrapper<Review>()
                .eq("merchant_id", merchantId)
                .select("rating"));
        if (allRatings == null) allRatings = java.util.Collections.emptyList();
        double avg = allRatings.stream()
                .filter(r -> r != null && r.getRating() != null)
                .mapToInt(Review::getRating)
                .average()
                .orElse(0);
        long posCount = allRatings.stream()
                .filter(r -> r != null && r.getRating() != null && r.getRating() >= 4)
                .count();

        java.util.Set<Long> userIds = list.stream()
                .map(Review::getUserId)
                .filter(java.util.Objects::nonNull)
                .collect(java.util.stream.Collectors.toSet());
        Map<Long, com.waimai.entity.User> userMap = (userMapper == null || userIds.isEmpty())
                ? java.util.Collections.emptyMap()
                : userMapper.selectBatchIds(userIds).stream()
                .filter(java.util.Objects::nonNull)
                .collect(java.util.stream.Collectors.toMap(com.waimai.entity.User::getId, u -> u, (a, b) -> a));

        List<Map<String, Object>> records = new java.util.ArrayList<>(list.size());
        for (Review r : list) {
            com.waimai.entity.User u = r.getUserId() == null ? null : userMap.get(r.getUserId());
            Map<String, Object> vo = new LinkedHashMap<>();
            vo.put("id", r.getId());
            vo.put("merchantId", r.getMerchantId());
            vo.put("rating", r.getRating());
            vo.put("content", r.getContent());
            vo.put("images", r.getImages());
            vo.put("reply", r.getReply());
            vo.put("createdAt", r.getCreatedAt());
            vo.put("userNickname", u == null ? "匿名顾客" : BidService.maskPersonName(u.getNickname()));
            vo.put("userAvatar", u == null ? null : u.getAvatar());
            records.add(vo);
        }

        Map<String, Long> ratingDist = buildRatingDist(allRatings);
        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("avgRating", Math.round(avg * 10) / 10.0);
        resp.put("total", allRatings.size());
        resp.put("goodRate", allRatings.isEmpty() ? 0 : Math.round((posCount * 100.0 / allRatings.size()) * 10) / 10.0);
        resp.put("ratingDist", ratingDist);
        resp.put("records", records);
        return resp;
    }

    private static Map<String, Long> buildRatingDist(List<Review> list) {
        Map<String, Long> dist = new LinkedHashMap<>();
        for (int s = 5; s >= 1; s--) dist.put(String.valueOf(s), 0L);
        if (list != null) {
            for (Review r : list) {
                if (r != null && r.getRating() != null) {
                    int s = r.getRating();
                    if (s >= 1 && s <= 5) {
                        dist.merge(String.valueOf(s), 1L, Long::sum);
                    }
                }
            }
        }
        return dist;
    }

    public Map<String, Object> merchantManageReviews(Long merchantId, String filter, int page, int size) {
        return merchantManageReviews(merchantId, filter, null, page, size);
    }

    /**
     * 商户端专属评价管理分页列表（由 @RequireRole("MERCHANT") 接口调用，严格绑定当前商户）：
     * 返回全量真实评分汇总、5~1星分布 + 分页评价明细（附带脱敏手机号、脱敏昵称、关联订单号与实付金额、情感标签）。
     */
    public Map<String, Object> merchantManageReviews(Long merchantId, String filter, Integer rating, int page, int size) {
        int safePage = Math.max(1, Math.min(page, 10000));
        int safeSize = Math.min(Math.max(1, size), 100);
        long offset = (long) (safePage - 1) * safeSize;

        // 1) 全量汇总统计（仅查轻量列，过滤 rating==null 防 NPE）
        List<Review> allMeta = reviewMapper.selectList(new QueryWrapper<Review>()
                .eq("merchant_id", merchantId)
                .select("id", "rating", "sentiment", "reply"));
        if (allMeta == null) allMeta = java.util.Collections.emptyList();
        double avg = allMeta.stream()
                .filter(r -> r != null && r.getRating() != null)
                .mapToInt(Review::getRating)
                .average()
                .orElse(0);
        long posCount = allMeta.stream()
                .filter(r -> r != null && r.getRating() != null && r.getRating() >= 4)
                .count();
        long negCount = allMeta.stream()
                .filter(r -> r != null && ((r.getRating() != null && r.getRating() <= 2)
                        || "NEG".equalsIgnoreCase(r.getSentiment())
                        || "NEGATIVE".equalsIgnoreCase(r.getSentiment())))
                .count();
        long unrepliedCount = allMeta.stream()
                .filter(r -> r != null && (r.getReply() == null || r.getReply().isBlank()))
                .count();

        // 2) 条件分页查询
        QueryWrapper<Review> q = new QueryWrapper<Review>().eq("merchant_id", merchantId);
        String f = filter == null ? "all" : filter.trim().toLowerCase();
        if ("unreplied".equals(f)) {
            q.and(w -> w.isNull("reply").or().eq("reply", ""));
        } else if ("pos".equals(f)) {
            q.ge("rating", 4);
        } else if ("neg".equals(f)) {
            q.and(w -> w.le("rating", 2).or().in("sentiment", "NEG", "NEGATIVE"));
        }
        if (rating != null && rating >= 1 && rating <= 5) {
            q.eq("rating", rating);
        }
        Long filteredTotal = reviewMapper.selectCount(q);
        List<Review> list = reviewMapper.selectList(q
                .orderByDesc("created_at")
                .orderByDesc("id")
                .last("LIMIT " + offset + "," + safeSize));
        if (list == null) list = java.util.Collections.emptyList();

        java.util.Set<Long> userIds = list.stream()
                .map(Review::getUserId)
                .filter(java.util.Objects::nonNull)
                .collect(java.util.stream.Collectors.toSet());
        Map<Long, com.waimai.entity.User> userMap = (userMapper == null || userIds.isEmpty())
                ? java.util.Collections.emptyMap()
                : userMapper.selectBatchIds(userIds).stream()
                .filter(java.util.Objects::nonNull)
                .collect(java.util.stream.Collectors.toMap(com.waimai.entity.User::getId, u -> u, (a, b) -> a));

        java.util.Set<Long> orderIds = list.stream()
                .map(Review::getOrderId)
                .filter(java.util.Objects::nonNull)
                .collect(java.util.stream.Collectors.toSet());
        Map<Long, Orders> orderMap = (ordersMapper == null || orderIds.isEmpty())
                ? java.util.Collections.emptyMap()
                : ordersMapper.selectBatchIds(orderIds).stream()
                .filter(java.util.Objects::nonNull)
                .collect(java.util.stream.Collectors.toMap(Orders::getId, o -> o, (a, b) -> a));

        List<Map<String, Object>> records = new java.util.ArrayList<>(list.size());
        for (Review r : list) {
            com.waimai.entity.User u = r.getUserId() == null ? null : userMap.get(r.getUserId());
            Orders ord = r.getOrderId() == null ? null : orderMap.get(r.getOrderId());
            Map<String, Object> vo = new LinkedHashMap<>();
            vo.put("id", r.getId());
            vo.put("orderId", r.getOrderId());
            vo.put("orderNo", ord == null ? null : ord.getOrderNo());
            vo.put("orderPayAmount", ord == null ? null : ord.getPayAmount());
            vo.put("merchantId", r.getMerchantId());
            vo.put("rating", r.getRating());
            vo.put("content", r.getContent());
            vo.put("images", r.getImages());
            vo.put("sentiment", r.getSentiment());
            vo.put("sentimentScore", r.getSentimentScore());
            vo.put("reply", r.getReply());
            vo.put("createdAt", r.getCreatedAt());
            vo.put("userNickname", u == null ? "匿名顾客" : BidService.maskPersonName(u.getNickname()));
            vo.put("userPhone", u == null ? "" : BidService.maskPhoneNumber(u.getPhone()));
            vo.put("userAvatar", u == null ? null : u.getAvatar());
            records.add(vo);
        }

        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("avgRating", Math.round(avg * 10) / 10.0);
        resp.put("total", allMeta.size());
        resp.put("goodRate", allMeta.isEmpty() ? 0 : Math.round((posCount * 100.0 / allMeta.size()) * 10) / 10.0);
        resp.put("ratingDist", buildRatingDist(allMeta));
        resp.put("unrepliedCount", unrepliedCount);
        resp.put("posCount", posCount);
        resp.put("negCount", negCount);
        resp.put("filteredTotal", filteredTotal == null ? 0L : filteredTotal);
        resp.put("page", safePage);
        resp.put("size", safeSize);
        resp.put("records", records);
        return resp;
    }

    /** 我的评价 */
    public List<Review> myReviews(Long userId) {
        return reviewMapper.selectList(new QueryWrapper<Review>()
                .eq("user_id", userId).orderByDesc("created_at"));
    }

    /** 商家回复 */
    public void reply(Long merchantUserId, Long reviewId, String reply) {
        if (reply == null || reply.trim().isEmpty()) {
            throw new BizException(ResultCode.PARAM_ERROR, "回复内容不能为空");
        }
        Long merchantId = merchantService.merchantOfUser(merchantUserId).getId();
        Review r = reviewMapper.selectById(reviewId);
        if (r == null || !r.getMerchantId().equals(merchantId)) throw new BizException("评价不存在");
        r.setReply(SensitiveWordUtil.filter(reply.trim()));
        reviewMapper.updateById(r);
    }

    /** 管理端：负面评价待处理列表 */
    public List<Review> negativeReviews(int limit) {
        int safeLimit = Math.min(Math.max(1, limit), 100);
        return reviewMapper.selectList(new QueryWrapper<Review>()
                .in("sentiment", List.of("NEG", "NEGATIVE"))
                .isNull("reply")
                .orderByDesc("created_at").last("limit " + safeLimit));
    }
}
