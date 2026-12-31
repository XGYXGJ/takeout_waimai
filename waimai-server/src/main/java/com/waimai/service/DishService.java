package com.waimai.service;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.waimai.common.exception.BizException;
import com.waimai.common.result.ResultCode;
import com.waimai.dto.WebDTO;
import com.waimai.entity.Dish;
import com.waimai.entity.DishCategory;
import com.waimai.entity.Merchant;
import com.waimai.entity.OrderItem;
import com.waimai.entity.Review;
import com.waimai.entity.User;
import com.waimai.mapper.DishCategoryMapper;
import com.waimai.mapper.DishMapper;
import com.waimai.mapper.MerchantMapper;
import com.waimai.mapper.OrderItemMapper;
import com.waimai.mapper.ReviewMapper;
import com.waimai.mapper.UserMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.util.*;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class DishService {

    private final DishMapper dishMapper;
    private final DishCategoryMapper dishCategoryMapper;
    private final MerchantService merchantService;
    private final MerchantMapper merchantMapper;
    private final OrderItemMapper orderItemMapper;
    private final ReviewMapper reviewMapper;
    private final UserMapper userMapper;
    private final StringRedisTemplate redis;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.waimai.common.cache.HotCache hotCache;

    private void evictDishCaches(Long merchantId) {
        if (hotCache == null) return;
        if (merchantId != null) {
            hotCache.evictAfterCommit("merchant:detail:" + merchantId, "merchant:dash:" + merchantId);
        }
        hotCache.evictPrefixAfterCommit("merchant:home:", "merchant:list:", "hall:");
    }

    /* ---------- 菜品分类 ---------- */

    public List<DishCategory> categories(Long merchantUserId) {
        Long merchantId = merchantService.merchantOfUser(merchantUserId).getId();
        return dishCategoryMapper.selectList(new QueryWrapper<DishCategory>()
                .eq("merchant_id", merchantId).orderByAsc("sort"));
    }

    public void saveCategory(Long merchantUserId, Long id, String name, Integer sort) {
        Long merchantId = merchantService.merchantOfUser(merchantUserId).getId();
        DishCategory c = id == null ? new DishCategory() : dishCategoryMapper.selectById(id);
        if (c == null || (id != null && !c.getMerchantId().equals(merchantId))) {
            throw new BizException("分类不存在");
        }
        c.setMerchantId(merchantId);
        c.setName(name);
        c.setSort(sort == null ? 0 : sort);
        if (c.getId() == null) dishCategoryMapper.insert(c);
        else dishCategoryMapper.updateById(c);
        evictDishCaches(merchantId);
    }

    public void deleteCategory(Long merchantUserId, Long id) {
        Long merchantId = merchantService.merchantOfUser(merchantUserId).getId();
        DishCategory c = dishCategoryMapper.selectById(id);
        if (c == null || !c.getMerchantId().equals(merchantId)) throw new BizException("分类不存在");
        Long cnt = dishMapper.selectCount(new QueryWrapper<Dish>().eq("category_id", id));
        if (cnt > 0) throw new BizException("该分类下仍有菜品，请先移除");
        dishCategoryMapper.deleteById(id);
        evictDishCaches(merchantId);
    }

    /* ---------- 菜品 ---------- */

    public Map<String, Object> dishes(Long merchantUserId, Long categoryId) {
        Long merchantId = merchantService.merchantOfUser(merchantUserId).getId();
        QueryWrapper<Dish> qw = new QueryWrapper<Dish>().eq("merchant_id", merchantId)
                .eq(categoryId != null, "category_id", categoryId)
                .orderByAsc("category_id").orderByDesc("created_at");
        return Map.of("records", dishMapper.selectList(qw));
    }

    public void save(Long merchantUserId, WebDTO.DishReq req) {
        if (req == null) {
            throw new BizException(ResultCode.PARAM_ERROR, "菜品参数不能为空");
        }
        Long merchantId = merchantService.merchantOfUser(merchantUserId).getId();
        boolean isNew = req.getId() == null;
        Dish existing = isNew ? null : dishMapper.selectById(req.getId());
        if (!isNew && (existing == null || !existing.getMerchantId().equals(merchantId))) {
            throw new BizException("菜品不存在");
        }
        if (req.getPrice() != null && req.getPrice() <= 0) {
            throw new BizException("菜品价格必须大于 0");
        }
        if (req.getStock() != null && req.getStock() < 0) {
            throw new BizException("菜品库存不能小于 0");
        }
        if (req.getCategoryId() != null) {
            DishCategory cat = dishCategoryMapper.selectById(req.getCategoryId());
            if (cat == null || !merchantId.equals(cat.getMerchantId())) {
                throw new BizException("所选分类不存在或不属于当前店铺");
            }
        }

        // 编辑已有菜品时仅构造需要变更的字段，不带旧 stock/monthlySales，防止覆盖并发下单刚扣减的库存
        Dish d = isNew ? new Dish() : new Dish();
        if (!isNew) d.setId(existing.getId());
        d.setMerchantId(merchantId);
        if (req.getCategoryId() != null) d.setCategoryId(req.getCategoryId());
        if (req.getName() != null) d.setName(req.getName().trim());
        if (req.getDescription() != null) d.setDescription(req.getDescription());
        if (req.getImage() != null) d.setImage(req.getImage());
        if (req.getPrice() != null) d.setPrice(java.math.BigDecimal.valueOf(req.getPrice()));
        if (req.getOriginalPrice() != null) d.setOriginalPrice(java.math.BigDecimal.valueOf(req.getOriginalPrice()));
        if (req.getUnit() != null) d.setUnit(req.getUnit());
        if (req.getTags() != null) d.setTags(req.getTags());
        if (req.getIngredients() != null) d.setIngredients(req.getIngredients());
        if (req.getPortion() != null) d.setPortion(req.getPortion());
        if (req.getFlavor() != null) d.setFlavor(req.getFlavor());
        if (req.getMerchantNote() != null) d.setMerchantNote(req.getMerchantNote());
        if (req.getDetailImages() != null) d.setDetailImages(req.getDetailImages());
        if (req.getComboItems() != null) d.setComboItems(req.getComboItems());
        if (req.getSpecsJson() != null) d.setSpecsJson(req.getSpecsJson());
        if (req.getIsRecommend() != null) d.setIsRecommend(req.getIsRecommend());
        if (req.getStatus() != null) d.setStatus(req.getStatus());

        if (isNew) {
            int initStock = req.getStock() == null ? 999 : req.getStock();
            d.setStock(initStock);
            d.setStatus(req.getStatus() == null ? 1 : req.getStatus());
            dishMapper.insert(d);
            if (!com.waimai.common.cache.HotCache.RedisCircuit.isOpen()) {
                try {
                    redis.opsForValue().set("dish:stock:" + d.getId(), String.valueOf(initStock), java.time.Duration.ofMinutes(30));
                    com.waimai.common.cache.HotCache.RedisCircuit.recordSuccess();
                } catch (Exception e) {
                    com.waimai.common.cache.HotCache.RedisCircuit.recordFailure(e);
                    com.waimai.common.cache.HotCache.markStockDirty(d.getId());
                }
            } else {
                com.waimai.common.cache.HotCache.markStockDirty(d.getId());
            }
        } else {
            boolean stockExplicitlyChanged = req.getStock() != null && !req.getStock().equals(existing.getStock());
            if (stockExplicitlyChanged) {
                d.setStock(req.getStock());
            }
            dishMapper.updateById(d);
            if (stockExplicitlyChanged) {
                if (!com.waimai.common.cache.HotCache.RedisCircuit.isOpen()) {
                    try {
                        // 删除库存缓存让下次下单懒加载 DB 最新值，避免并发下单时直接覆盖写回旧库存
                        redis.delete("dish:stock:" + d.getId());
                        com.waimai.common.cache.HotCache.RedisCircuit.recordSuccess();
                    } catch (Exception e) {
                        com.waimai.common.cache.HotCache.RedisCircuit.recordFailure(e);
                        com.waimai.common.cache.HotCache.markStockDirty(d.getId());
                    }
                } else {
                    com.waimai.common.cache.HotCache.markStockDirty(d.getId());
                }
            }
        }
        evictDishCaches(merchantId);
    }

    /** 上架/下架 */
    public void changeStatus(Long merchantUserId, Long dishId, Integer status) {
        Long merchantId = merchantService.merchantOfUser(merchantUserId).getId();
        Dish d = dishMapper.selectById(dishId);
        if (d == null || !d.getMerchantId().equals(merchantId)) throw new BizException("菜品不存在");
        d.setStatus(status);
        dishMapper.updateById(d);
        evictDishCaches(merchantId);
    }

    /** 用户端商品详情页聚合数据：菜品富详情 + 所属商家摘要 + 关联商品评价 */
    public Map<String, Object> dishDetail(Long dishId) {
        Dish d = dishMapper.selectById(dishId);
        if (d == null || d.getStatus() == null || d.getStatus() != 1) {
            throw new BizException("菜品不存在或已下架");
        }
        Merchant m = merchantMapper.selectById(d.getMerchantId());
        if (m == null || m.getAuditStatus() == null || m.getAuditStatus() != 1) {
            throw new BizException("所属商家不存在或暂未营业");
        }

        // 1. 优先查包含该菜品的订单评价
        List<Long> orderIds = orderItemMapper.selectList(
                new QueryWrapper<OrderItem>().eq("dish_id", dishId).select("order_id").last("limit 200"))
                .stream().map(OrderItem::getOrderId).filter(Objects::nonNull).distinct().toList();
        List<Review> dishReviews = orderIds.isEmpty() ? List.of() : reviewMapper.selectList(
                new QueryWrapper<Review>().in("order_id", orderIds).orderByDesc("created_at").last("limit 20"));

        // 2. 全店评价统计 + 菜品评价不足时补同店精选评价
        List<Review> allShopReviews = reviewMapper.selectList(
                new QueryWrapper<Review>().eq("merchant_id", m.getId()).orderByDesc("created_at").last("limit 50"));

        Set<Long> matchedReviewIds = new HashSet<>();
        List<Review> merged = new ArrayList<>();
        for (Review r : dishReviews) {
            matchedReviewIds.add(r.getId());
            merged.add(r);
        }
        if (merged.size() < 5) {
            for (Review r : allShopReviews) {
                if (matchedReviewIds.add(r.getId())) {
                    merged.add(r);
                    if (merged.size() >= 10) break;
                }
            }
        }

        Set<Long> uids = new HashSet<>();
        for (Review r : merged) if (r.getUserId() != null) uids.add(r.getUserId());
        Map<Long, User> userMap = new HashMap<>();
        if (!uids.isEmpty()) {
            userMapper.selectBatchIds(uids).forEach(u -> userMap.put(u.getId(), u));
        }

        List<Map<String, Object>> reviewVos = new ArrayList<>();
        for (Review r : merged) {
            User u = userMap.get(r.getUserId());
            Map<String, Object> rv = new LinkedHashMap<>();
            rv.put("id", r.getId());
            rv.put("rating", r.getRating());
            rv.put("content", r.getContent());
            rv.put("images", r.getImages());
            rv.put("reply", r.getReply());
            rv.put("sentiment", r.getSentiment());
            rv.put("createdAt", r.getCreatedAt());
            rv.put("userName", u != null && u.getNickname() != null && !u.getNickname().isBlank() ? u.getNickname() : "匿名食客");
            rv.put("userAvatar", u == null ? null : u.getAvatar());
            rv.put("isDishReview", orderIds.contains(r.getOrderId()));
            reviewVos.add(rv);
        }

        int shopTotal = allShopReviews.size();
        double avgRating = shopTotal == 0 ? (m.getRating() == null ? 4.8 : m.getRating().doubleValue())
                : Math.round(allShopReviews.stream().mapToInt(Review::getRating).average().orElse(5.0) * 10.0) / 10.0;
        long goodCnt = allShopReviews.stream().filter(r -> r.getRating() != null && r.getRating() >= 4).count();
        int goodRate = shopTotal == 0 ? 100 : (int) Math.round(goodCnt * 100.0 / shopTotal);

        Map<String, Object> merchantSummary = new LinkedHashMap<>();
        merchantSummary.put("id", m.getId());
        merchantSummary.put("shopName", m.getShopName());
        merchantSummary.put("logo", m.getLogo());
        merchantSummary.put("rating", m.getRating());
        merchantSummary.put("monthlySales", m.getMonthlySales());
        merchantSummary.put("minOrderAmount", m.getMinOrderAmount());
        merchantSummary.put("deliveryFee", m.getDeliveryFee());
        merchantSummary.put("deliveryRadiusKm", m.getDeliveryRadiusKm());
        merchantSummary.put("openStatus", m.getOpenStatus());
        merchantSummary.put("notice", m.getNotice());

        Map<String, Object> reviewSummary = new LinkedHashMap<>();
        reviewSummary.put("total", shopTotal);
        reviewSummary.put("dishReviewCount", dishReviews.size());
        reviewSummary.put("avgRating", avgRating);
        reviewSummary.put("goodRate", goodRate);
        reviewSummary.put("records", reviewVos);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("dish", d);
        out.put("merchant", merchantSummary);
        out.put("reviews", reviewSummary);
        return out;
    }

    public Map<String, Object> searchDishes(String keyword) {
        List<Dish> list = dishMapper.selectList(new QueryWrapper<Dish>()
                .eq("status", 1).like("name", keyword).orderByDesc("monthly_sales").last("limit 30"));
        if (list.isEmpty()) {
            return Map.of("records", List.of());
        }
        Set<Long> mids = list.stream().map(Dish::getMerchantId).filter(Objects::nonNull).collect(Collectors.toSet());
        Map<Long, Merchant> merchantMap = mids.isEmpty() ? Map.of()
                : merchantMapper.selectBatchIds(mids).stream()
                        .collect(Collectors.toMap(Merchant::getId, x -> x, (a, b) -> a));

        List<Map<String, Object>> records = new ArrayList<>();
        for (Dish d : list) {
            Merchant shop = merchantMap.get(d.getMerchantId());
            if (shop != null && (shop.getAuditStatus() == null || shop.getAuditStatus() != 1)) {
                continue;
            }
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("dishId", d.getId());
            m.put("dishName", d.getName());
            m.put("image", d.getImage());
            m.put("description", d.getDescription());
            m.put("price", d.getPrice());
            m.put("originalPrice", d.getOriginalPrice());
            m.put("rating", d.getRating());
            m.put("stock", d.getStock());
            m.put("isRecommend", d.getIsRecommend());
            m.put("merchantId", d.getMerchantId());
            m.put("merchantName", shop == null ? null : shop.getShopName());
            m.put("merchantOpenStatus", shop == null ? 1 : shop.getOpenStatus());
            m.put("monthlySales", d.getMonthlySales());
            records.add(m);
        }
        return Map.of("records", records);
    }
}
