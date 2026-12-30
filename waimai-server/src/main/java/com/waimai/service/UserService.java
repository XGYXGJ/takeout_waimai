package com.waimai.service;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.waimai.client.AmapClient;
import com.waimai.common.exception.BizException;
import com.waimai.common.result.ResultCode;
import com.waimai.dto.WebDTO;
import com.waimai.entity.*;
import com.waimai.mapper.*;
import lombok.RequiredArgsConstructor;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.*;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class UserService {

    private final AddressMapper addressMapper;
    private final FavoriteMapper favoriteMapper;
    private final DishFavoriteMapper dishFavoriteMapper;
    private final MerchantMapper merchantMapper;
    private final DishMapper dishMapper;
    private final UserMapper userMapper;
    private final SearchHistoryMapper searchHistoryMapper;
    private final UserBehaviorMapper behaviorMapper;
    private final AmapClient amapClient;
    private final TokenBlacklistService tokenBlacklistService;

    private final BCryptPasswordEncoder passwordEncoder = new BCryptPasswordEncoder();

    /* ---------- 个人资料维护 ---------- */

    public Map<String, Object> updateProfile(Long userId, WebDTO.ProfileUpdateReq req) {
        User u = userMapper.selectById(userId);
        if (u == null) throw new BizException(ResultCode.NOT_FOUND, "用户不存在");

        if (req.getNickname() != null) {
            String nick = req.getNickname().trim();
            if (nick.isEmpty()) throw new BizException("昵称不能为空");
            if (nick.length() > 32) throw new BizException("昵称最多 32 个字符");
            u.setNickname(nick);
        }
        if (req.getAvatar() != null) {
            u.setAvatar(req.getAvatar().trim());
        }
        boolean passwordChanged = false;
        if (req.getNewPassword() != null && !req.getNewPassword().isBlank()) {
            String newPwd = req.getNewPassword().trim();
            if (newPwd.length() < 6) throw new BizException("新密码长度不能少于 6 位");
            if (req.getOldPassword() == null || !passwordEncoder.matches(req.getOldPassword(), u.getPasswordHash())) {
                throw new BizException("原密码不正确");
            }
            u.setPasswordHash(passwordEncoder.encode(newPwd));
            passwordChanged = true;
        }
        userMapper.updateById(u);
        if (passwordChanged) {
            // 与 /auth/change-password 保持一致：改密后立即吊销历史全部 Token 并踢断已有 WebSocket 长连接
            tokenBlacklistService.revokeUserBeforeNow(userId);
            com.waimai.websocket.WaimaiWsHandler.kickUser(userId, "登录密码已修改，请重新登录");
        }

        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("id", u.getId());
        resp.put("phone", u.getPhone());
        resp.put("nickname", u.getNickname());
        resp.put("avatar", u.getAvatar());
        resp.put("role", u.getRole());
        return resp;
    }

    /* ---------- 地址 ---------- */

    public Map<String, Object> addressList(Long userId) {
        return Map.of("records", addressMapper.selectList(
                new QueryWrapper<Address>().eq("user_id", userId).orderByDesc("is_default").orderByDesc("created_at")));
    }

    public Long addressSave(Long userId, WebDTO.AddressReq req) {
        if (isBlank(req.getContact())) throw new BizException("请填写联系人");
        String phone = req.getPhone() == null ? "" : req.getPhone().trim();
        if (!phone.matches("^1\\d{10}$")) throw new BizException("请填写正确的 11 位手机号");
        if (isBlank(req.getDetail())) throw new BizException("请填写详细地址（方便骑手送达）");

        Address a = req.getId() == null ? new Address() : requireOwned(req.getId(), userId);
        a.setUserId(userId);
        a.setContact(req.getContact().trim());
        a.setPhone(phone);
        a.setGender(req.getGender() == null ? 1 : req.getGender());
        a.setProvince(blankToEmpty(req.getProvince()));
        a.setCity(blankToEmpty(req.getCity()));
        a.setDistrict(blankToEmpty(req.getDistrict()));
        a.setDetail(req.getDetail().trim());

        Double lng = req.getLng();
        Double lat = req.getLat();
        // 未在地图选点时自动调用高德地理编码补全坐标（未配 Key 或失败时静默降级为 null）
        if (lng == null || lat == null) {
            String fullAddr = (a.getProvince() + a.getCity() + a.getDistrict() + a.getDetail()).trim();
            double[] coords = amapClient.geocode(fullAddr);
            if (coords != null && coords.length == 2) {
                lng = coords[0];
                lat = coords[1];
            }
        }
        a.setLng(lng == null ? null : BigDecimal.valueOf(lng));
        a.setLat(lat == null ? null : BigDecimal.valueOf(lat));
        a.setTag(req.getTag());
        if (a.getId() == null) {
            Long count = addressMapper.selectCount(new QueryWrapper<Address>().eq("user_id", userId));
            a.setIsDefault(count == null || count == 0 ? 1 : 0);
            addressMapper.insert(a);
        } else {
            addressMapper.updateById(a);
        }
        if (req.getIsDefault() != null && req.getIsDefault() == 1) {
            setDefault(userId, a.getId());
        }
        return a.getId();
    }

    public void setDefault(Long userId, Long addressId) {
        requireOwned(addressId, userId);
        Address reset = new Address();
        reset.setIsDefault(0);
        addressMapper.update(reset, new QueryWrapper<Address>().eq("user_id", userId));
        Address one = new Address();
        one.setId(addressId);
        one.setIsDefault(1);
        addressMapper.updateById(one);
    }

    public void addressDelete(Long userId, Long addressId) {
        requireOwned(addressId, userId);
        addressMapper.deleteById(addressId);
    }

    private Address requireOwned(Long id, Long userId) {
        Address a = addressMapper.selectById(id);
        if (a == null || !a.getUserId().equals(userId)) {
            throw new BizException(ResultCode.NOT_FOUND, "地址不存在");
        }
        return a;
    }

    private boolean isBlank(String s) {
        return s == null || s.isBlank();
    }

    private String blankToEmpty(String s) {
        return s == null ? "" : s.trim();
    }

    /* ---------- 收藏（店铺 + 菜品双收藏） ---------- */

    public Map<String, Object> favoriteList(Long userId) {
        List<Favorite> shopFavs = favoriteMapper.selectList(
                new QueryWrapper<Favorite>().eq("user_id", userId).orderByDesc("created_at"));
        List<DishFavorite> dishFavs = dishFavoriteMapper.selectList(
                new QueryWrapper<DishFavorite>().eq("user_id", userId).orderByDesc("created_at"));

        Set<Long> mIds = new HashSet<>();
        shopFavs.forEach(f -> { if (f.getMerchantId() != null) mIds.add(f.getMerchantId()); });
        dishFavs.forEach(f -> { if (f.getMerchantId() != null) mIds.add(f.getMerchantId()); });
        Map<Long, Merchant> mMap = mIds.isEmpty() ? Collections.emptyMap()
                : merchantMapper.selectBatchIds(mIds).stream()
                .collect(Collectors.toMap(Merchant::getId, m -> m, (a, b) -> a));

        List<Map<String, Object>> shopRecords = new ArrayList<>();
        for (Favorite f : shopFavs) {
            Merchant m = mMap.get(f.getMerchantId());
            Map<String, Object> vo = new LinkedHashMap<>();
            vo.put("id", f.getId());
            vo.put("merchantId", f.getMerchantId());
            vo.put("shopName", m != null ? m.getShopName() : ("商家#" + f.getMerchantId()));
            vo.put("logo", m != null ? m.getLogo() : null);
            vo.put("rating", m != null ? m.getRating() : null);
            vo.put("monthlySales", m != null ? m.getMonthlySales() : 0);
            vo.put("createdAt", f.getCreatedAt());
            shopRecords.add(vo);
        }

        Set<Long> dIds = dishFavs.stream().map(DishFavorite::getDishId)
                .filter(Objects::nonNull).collect(Collectors.toSet());
        Map<Long, Dish> dMap = dIds.isEmpty() ? Collections.emptyMap()
                : dishMapper.selectBatchIds(dIds).stream()
                .collect(Collectors.toMap(Dish::getId, d -> d, (a, b) -> a));

        List<Map<String, Object>> dishRecords = new ArrayList<>();
        for (DishFavorite df : dishFavs) {
            Dish d = dMap.get(df.getDishId());
            Merchant m = mMap.get(df.getMerchantId());
            Map<String, Object> vo = new LinkedHashMap<>();
            vo.put("id", df.getId());
            vo.put("dishId", df.getDishId());
            vo.put("merchantId", df.getMerchantId());
            vo.put("dishName", d != null ? d.getName() : ("菜品#" + df.getDishId()));
            vo.put("shopName", m != null ? m.getShopName() : "");
            vo.put("price", d != null ? d.getPrice() : BigDecimal.ZERO);
            vo.put("image", d != null ? d.getImage() : null);
            vo.put("createdAt", df.getCreatedAt());
            dishRecords.add(vo);
        }

        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("records", shopRecords);
        resp.put("dishes", dishRecords);
        return resp;
    }

    public Map<String, Object> favoriteToggle(Long userId, Long merchantId) {
        Favorite exist = favoriteMapper.selectOne(new QueryWrapper<Favorite>()
                .eq("user_id", userId).eq("merchant_id", merchantId));
        if (exist != null) {
            favoriteMapper.deleteById(exist.getId());
            return Map.of("favorited", false);
        }
        Favorite f = new Favorite();
        f.setUserId(userId);
        f.setMerchantId(merchantId);
        favoriteMapper.insert(f);
        logBehavior(userId, merchantId, null, "FAV");
        return Map.of("favorited", true);
    }

    public Map<String, Object> dishFavoriteToggle(Long userId, Long dishId) {
        Dish dish = dishMapper.selectById(dishId);
        if (dish == null) throw new BizException(ResultCode.NOT_FOUND, "菜品不存在");
        DishFavorite exist = dishFavoriteMapper.selectOne(new QueryWrapper<DishFavorite>()
                .eq("user_id", userId).eq("dish_id", dishId));
        if (exist != null) {
            dishFavoriteMapper.deleteById(exist.getId());
            return Map.of("favorited", false);
        }
        DishFavorite f = new DishFavorite();
        f.setUserId(userId);
        f.setMerchantId(dish.getMerchantId());
        f.setDishId(dishId);
        dishFavoriteMapper.insert(f);
        logBehavior(userId, dish.getMerchantId(), dishId, "FAV");
        return Map.of("favorited", true);
    }

    public Map<String, Object> favoriteStatus(Long userId, Long merchantId) {
        boolean merchantFav = favoriteMapper.selectCount(new QueryWrapper<Favorite>()
                .eq("user_id", userId).eq("merchant_id", merchantId)) > 0;
        List<Long> dishIds = dishFavoriteMapper.selectList(new QueryWrapper<DishFavorite>()
                        .eq("user_id", userId).eq("merchant_id", merchantId))
                .stream().map(DishFavorite::getDishId).toList();
        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("merchantFavorited", merchantFav);
        resp.put("favoritedDishIds", dishIds);
        return resp;
    }

    /* ---------- 搜索历史 ---------- */

    public void saveSearch(Long userId, String keyword) {
        if (keyword == null || keyword.isBlank()) return;
        String kw = keyword.trim();
        if (kw.length() > 64) kw = kw.substring(0, 64);
        // 去重置顶：先删同名旧记录再插新记录，避免搜索历史刷出重复标签
        searchHistoryMapper.delete(new QueryWrapper<SearchHistory>()
                .eq("user_id", userId).eq("keyword", kw));
        SearchHistory h = new SearchHistory();
        h.setUserId(userId);
        h.setKeyword(kw);
        searchHistoryMapper.insert(h);
    }

    public Map<String, Object> searchHistory(Long userId) {
        var raw = searchHistoryMapper.selectList(new QueryWrapper<SearchHistory>()
                .eq("user_id", userId).orderByDesc("created_at", "id").last("limit 30"));
        Map<String, SearchHistory> dedup = new LinkedHashMap<>();
        for (SearchHistory h : raw) {
            if (h == null || h.getKeyword() == null) continue;
            String k = h.getKeyword().trim();
            if (k.isEmpty()) continue;
            dedup.putIfAbsent(k, h);
            if (dedup.size() >= 10) break;
        }
        return Map.of("records", new ArrayList<>(dedup.values()));
    }

    /* ---------- 行为埋点（推荐数据源） ---------- */

    public void logBehavior(Long userId, Long merchantId, Long dishId, String action) {
        UserBehavior b = new UserBehavior();
        b.setUserId(userId);
        b.setMerchantId(merchantId);
        b.setDishId(dishId);
        b.setAction(action);
        behaviorMapper.insert(b);
    }
}
