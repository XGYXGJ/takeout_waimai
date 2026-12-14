package com.waimai.service;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.waimai.common.exception.BizException;
import com.waimai.common.result.ResultCode;
import com.waimai.common.util.JsonUtil;
import com.waimai.entity.Dish;
import com.waimai.entity.Merchant;
import com.waimai.mapper.DishMapper;
import com.waimai.mapper.MerchantMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 购物车存 Redis Hash：cart:{userId} → field=dishId → value=JSON{merchantId,dishName,image,price,quantity}
 */
@Service
@RequiredArgsConstructor
public class CartService {

    private final StringRedisTemplate redis;
    private final DishMapper dishMapper;
    private final MerchantMapper merchantMapper;
    private final UserService userService;
    private final PricingService pricingService;

    /** 单个菜品在购物车里的数量上限（防止误触把数量点到几千） */
    public static final int MAX_QTY = 99;

    private String key(Long userId) { return "cart:" + userId; }

    public Map<String, Object> list(Long userId) {
        return list(userId, null);
    }

    /**
     * 查询购物车：
     * - 传 merchantId 时：仅返回该店铺的商品与元信息（各店铺购物车完全独立）
     * - 不传 merchantId 时：返回全量商品 records 与按店铺分组的 groups（用于首页角标与多店购物车页）
     */
    public Map<String, Object> list(Long userId, Long merchantId) {
        var entries = redis.opsForHash().entries(key(userId));
        List<Map<String, Object>> allItems = new ArrayList<>();
        entries.forEach((k, v) -> {
            Map<String, Object> item = JsonUtil.fromJson((String) v, LinkedHashMap.class);
            if (item != null) {
                item.putIfAbsent("cartKey", String.valueOf(k));
                allItems.add(item);
            }
        });
        // 按 dishId、cartKey 升序，保证每次返回顺序一致（含多规格条目）
        allItems.sort((a, b) -> {
            int c = Long.compare(((Number) a.get("dishId")).longValue(),
                    ((Number) b.get("dishId")).longValue());
            if (c != 0) return c;
            return String.valueOf(a.getOrDefault("cartKey", "")).compareTo(
                    String.valueOf(b.getOrDefault("cartKey", "")));
        });

        if (merchantId != null) {
            List<Map<String, Object>> scoped = new ArrayList<>();
            for (Map<String, Object> it : allItems) {
                if (merchantId.equals(((Number) it.get("merchantId")).longValue())) {
                    scoped.add(it);
                }
            }
            Map<String, Object> resp = new LinkedHashMap<>();
            resp.put("records", scoped);
            resp.put("totalCount", sumQty(scoped));
            if (!scoped.isEmpty()) {
                fillMerchantMeta(resp, merchantMapper.selectById(merchantId));
            }
            return resp;
        }

        Map<Long, List<Map<String, Object>>> byMerchant = new LinkedHashMap<>();
        for (Map<String, Object> it : allItems) {
            Long mId = ((Number) it.get("merchantId")).longValue();
            byMerchant.computeIfAbsent(mId, k -> new ArrayList<>()).add(it);
        }

        List<Long> sortedMids = new ArrayList<>(byMerchant.keySet());
        sortedMids.sort(Long::compareTo);

        Map<Long, Merchant> merchantMap = new LinkedHashMap<>();
        if (!sortedMids.isEmpty()) {
            for (Merchant m : merchantMapper.selectBatchIds(sortedMids)) {
                merchantMap.put(m.getId(), m);
            }
        }

        List<Map<String, Object>> groups = new ArrayList<>();
        BigDecimal baseDeliveryFee = pricingService.deliveryFee(0);
        for (Long mId : sortedMids) {
            List<Map<String, Object>> mItems = byMerchant.get(mId);
            Merchant m = merchantMap.get(mId);
            Map<String, Object> g = new LinkedHashMap<>();
            g.put("merchantId", mId);
            g.put("merchantName", m != null ? m.getShopName() : "商家");
            String avatar = m == null ? null : (m.getLogo() != null && !m.getLogo().isBlank() ? m.getLogo() : m.getCover());
            g.put("logo", avatar);
            g.put("openStatus", m != null ? m.getOpenStatus() : 1);
            g.put("minOrderAmount", m != null && m.getMinOrderAmount() != null ? m.getMinOrderAmount() : BigDecimal.ZERO);
            g.put("deliveryFee", baseDeliveryFee);
            g.put("packageFee", m != null && m.getPackageFee() != null ? m.getPackageFee() : BigDecimal.ZERO);
            g.put("fullReductionJson", m != null ? m.getFullReductionJson() : null);
            g.put("totalQty", sumQty(mItems));
            g.put("dishAmount", sumAmount(mItems));
            g.put("items", mItems);
            groups.add(g);
        }

        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("records", allItems);
        resp.put("groups", groups);
        resp.put("totalCount", sumQty(allItems));
        // 仅当购物车只有 1 家店时保留顶层商家信息（兼容旧读取路径）
        if (groups.size() == 1) {
            fillMerchantMeta(resp, merchantMap.get(sortedMids.get(0)));
        }
        return resp;
    }

    private void fillMerchantMeta(Map<String, Object> resp, Merchant m) {
        if (m == null) return;
        resp.put("merchantId", m.getId());
        resp.put("merchantName", m.getShopName());
        resp.put("openStatus", m.getOpenStatus());
        resp.put("minOrderAmount", m.getMinOrderAmount());
        // 配送费按距离动态算；这里还没选收货地址，先给「起步费」作为购物车里的预估
        resp.put("deliveryFee", pricingService.deliveryFee(0));
        resp.put("packageFee", m.getPackageFee() == null ? BigDecimal.ZERO : m.getPackageFee());
        resp.put("fullReductionJson", m.getFullReductionJson());
    }

    private int sumQty(List<Map<String, Object>> items) {
        int total = 0;
        for (Map<String, Object> it : items) {
            Object q = it.get("quantity");
            if (q instanceof Number n) total += n.intValue();
        }
        return total;
    }

    private BigDecimal sumAmount(List<Map<String, Object>> items) {
        BigDecimal total = BigDecimal.ZERO;
        for (Map<String, Object> it : items) {
            Object p = it.get("price");
            Object q = it.get("quantity");
            if (p != null && q instanceof Number n) {
                total = total.add(new BigDecimal(String.valueOf(p)).multiply(BigDecimal.valueOf(n.intValue())));
            }
        }
        return total;
    }

    public List<Map<String, Object>> listItems(Long userId) {
        var entries = redis.opsForHash().entries(key(userId));
        List<Map<String, Object>> items = new ArrayList<>();
        entries.forEach((k, v) -> {
            Map<String, Object> item = JsonUtil.fromJson((String) v, LinkedHashMap.class);
            if (item != null) {
                item.putIfAbsent("cartKey", String.valueOf(k));
                items.add(item);
            }
        });
        return items;
    }

    public void add(Long userId, Long dishId, Integer quantity) {
        add(userId, dishId, quantity, null);
    }

    public void add(Long userId, Long dishId, Integer quantity, String specText) {
        if (quantity != null && quantity <= 0) {
            throw new BizException(ResultCode.PARAM_ERROR, "加购数量必须大于 0");
        }
        Dish dish = dishMapper.selectById(dishId);
        if (dish == null || dish.getStatus() == null || dish.getStatus() != 1) {
            throw new BizException("菜品不存在或已下架");
        }
        Merchant m = merchantMapper.selectById(dish.getMerchantId());
        if (m == null || m.getAuditStatus() == null || m.getAuditStatus() != 1) {
            throw new BizException("商家不存在或未通过审核");
        }
        if (m.getOpenStatus() == null || m.getOpenStatus() != 1) {
            throw new BizException(ResultCode.SHOP_CLOSED, "店铺已打烊");
        }
        int stock = dish.getStock() == null ? 0 : dish.getStock();
        if (stock <= 0) {
            throw new BizException(ResultCode.STOCK_NOT_ENOUGH, "该商品已售罄");
        }

        // 各店铺购物车相互独立；同一菜品不同规格通过 dishId#specText 独立成行
        String normSpec = normalizeSpec(specText);
        String field = cartField(dishId, normSpec);
        String raw = (String) redis.opsForHash().get(key(userId), field);
        int add = quantity == null ? 1 : quantity;
        int qty = raw == null ? 0 : ((Number) JsonUtil.fromJson(raw, LinkedHashMap.class).get("quantity")).intValue();
        int nextQty = Math.min(qty + add, MAX_QTY);
        if (nextQty > stock) {
            throw new BizException(ResultCode.STOCK_NOT_ENOUGH, "库存仅剩 " + stock + " 份");
        }
        writeItem(userId, field, dish, nextQty, normSpec);
        // 只有「主动加入」才算兴趣信号；stepper 调数量不算，否则推荐埋点会被稀释
        userService.logBehavior(userId, dish.getMerchantId(), dishId, "CART");
    }

    /**
     * 设置某菜品（及可选规格）的数量（绝对数量，不是增量）。
     * quantity<=0 表示移除。
     */
    public void updateQty(Long userId, Long dishId, Integer quantity) {
        updateQty(userId, dishId, quantity, null);
    }

    public void updateQty(Long userId, Long dishId, Integer quantity, String specText) {
        String normSpec = normalizeSpec(specText);
        String field = cartField(dishId, normSpec);
        if (quantity == null || quantity <= 0) {
            redis.opsForHash().delete(key(userId), field);
            return;
        }
        String raw = (String) redis.opsForHash().get(key(userId), field);
        if (raw != null) {
            Dish dish = dishMapper.selectById(dishId);
            if (dish == null || dish.getStatus() == null || dish.getStatus() != 1) {
                throw new BizException("菜品不存在或已下架");
            }
            int stock = dish.getStock() == null ? 0 : dish.getStock();
            if (stock <= 0) {
                throw new BizException(ResultCode.STOCK_NOT_ENOUGH, "该商品已售罄");
            }
            int capped = Math.min(quantity, MAX_QTY);
            if (capped > stock) {
                throw new BizException(ResultCode.STOCK_NOT_ENOUGH, "库存仅剩 " + stock + " 份");
            }
            writeItem(userId, field, dish, capped, normSpec);
            return;
        }
        add(userId, dishId, quantity, normSpec);
    }

    private String normalizeSpec(String specText) {
        if (specText == null) return null;
        String s = specText.trim();
        return s.isEmpty() ? null : (s.length() > 180 ? s.substring(0, 180) : s);
    }

    private String cartField(Long dishId, String normSpec) {
        return normSpec == null ? String.valueOf(dishId) : dishId + "#" + normSpec;
    }

    /** 写入购物车条目，并顺手刷新名称/图片/含规格加价的单价 */
    private void writeItem(Long userId, String field, Dish dish, int qty, String normSpec) {
        BigDecimal specDelta = pricingService.calcSpecDelta(dish.getSpecsJson(), normSpec);
        BigDecimal unitPrice = (dish.getPrice() == null ? BigDecimal.ZERO : dish.getPrice()).add(specDelta);
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("cartKey", field);
        item.put("dishId", dish.getId());
        item.put("merchantId", dish.getMerchantId());
        item.put("dishName", dish.getName());
        item.put("image", dish.getImage());
        item.put("price", unitPrice);
        item.put("quantity", qty);
        if (normSpec != null) {
            item.put("specText", normSpec);
            item.put("specDelta", specDelta);
        }
        redis.opsForHash().put(key(userId), field, JsonUtil.toJson(item));
    }

    public void clear(Long userId) {
        redis.delete(key(userId));
    }

    /** 移除某商家的全部菜品（下单成功后调用，兼容带规格与无规格条目） */
    public void clearMerchant(Long userId, Long merchantId) {
        for (Map<String, Object> item : listItems(userId)) {
            if (String.valueOf(item.get("merchantId")).equals(String.valueOf(merchantId))) {
                Object ck = item.get("cartKey");
                redis.opsForHash().delete(key(userId), ck != null ? String.valueOf(ck) : String.valueOf(item.get("dishId")));
            }
        }
    }
}
