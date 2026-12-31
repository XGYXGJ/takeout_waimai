package com.waimai.controller;

import com.waimai.common.annotation.PublicApi;
import com.waimai.common.annotation.RequireRole;
import com.waimai.common.context.UserContext;
import com.waimai.common.result.R;
import com.waimai.dto.WebDTO;
import com.waimai.service.*;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
@RequestMapping("/api/merchant")
@RequiredArgsConstructor
public class MerchantController {

    private final MerchantService merchantService;
    private final DishService dishService;
    private final CouponService couponService;
    private final BidService bidService;
    private final BidHallService bidHallService;
    private final AiService aiService;
    private final ShopTrafficService shopTrafficService;
    private final ReviewService reviewService;

    /* ---------- 用户端：商家浏览（公开） ---------- */

    @PublicApi
    @GetMapping("/home")
    public R<Map<String, Object>> home(@RequestParam(required = false) Double lng,
                                       @RequestParam(required = false) Double lat) {
        return R.ok(merchantService.home(lng, lat));
    }

    @PublicApi
    @GetMapping("/list")
    public R<Map<String, Object>> list(@RequestParam(required = false) Double lng,
                                       @RequestParam(required = false) Double lat,
                                       @RequestParam(required = false) Integer categoryId,
                                       @RequestParam(required = false) String keyword,
                                       @RequestParam(required = false) String sort,
                                       @RequestParam(defaultValue = "1") int page,
                                       @RequestParam(defaultValue = "10") int size) {
        return R.ok(merchantService.list(lng, lat, categoryId, keyword, sort, page, size));
    }

    @PublicApi
    @GetMapping("/{id}")
    public R<Map<String, Object>> detail(@PathVariable Long id) {
        return R.ok(merchantService.detail(id));
    }

    @PublicApi
    @GetMapping("/search-dishes")
    public R<Map<String, Object>> searchDishes(@RequestParam String keyword) {
        return R.ok(dishService.searchDishes(keyword));
    }

    @PublicApi
    @GetMapping("/{id}/coupons")
    public R<?> coupons(@PathVariable Long id) {
        return R.ok(couponService.available(id));
    }

    /** 商户经营分类列表（公开，供商户端入驻/店铺设置选择） */
    @PublicApi
    @GetMapping("/category-options")
    public R<?> categoryOptions() {
        return R.ok(merchantService.categoryOptions());
    }

    /* ---------- 商户端：店铺管理 ---------- */

    @RequireRole("MERCHANT")
    @GetMapping("/shop/info")
    public R<Map<String, Object>> shopInfo() {
        return R.ok(merchantService.shopInfo(UserContext.userId()));
    }

    @RequireRole("MERCHANT")
    @PutMapping("/shop")
    public R<Void> updateShop(@RequestBody WebDTO.ShopUpdateReq req) {
        merchantService.updateShop(UserContext.userId(), req);
        return R.ok();
    }

    @RequireRole("MERCHANT")
    @GetMapping("/dashboard")
    public R<Map<String, Object>> dashboard() {
        return R.ok(merchantService.dashboard(UserContext.userId()));
    }

    /* ---------- 商户端：菜品分类 ---------- */

    @RequireRole("MERCHANT")
    @GetMapping("/categories")
    public R<?> categories() {
        return R.ok(dishService.categories(UserContext.userId()));
    }

    @RequireRole("MERCHANT")
    @PostMapping("/category")
    public R<Void> saveCategory(@RequestParam(required = false) Long id,
                                @RequestParam String name,
                                @RequestParam(required = false) Integer sort) {
        dishService.saveCategory(UserContext.userId(), id, name, sort);
        return R.ok();
    }

    @RequireRole("MERCHANT")
    @DeleteMapping("/category/{id}")
    public R<Void> deleteCategory(@PathVariable Long id) {
        dishService.deleteCategory(UserContext.userId(), id);
        return R.ok();
    }

    /* ---------- 商户端：菜品管理 ---------- */

    @PublicApi
    @GetMapping("/dish/{dishId}")
    public R<Map<String, Object>> dishDetail(@PathVariable Long dishId) {
        return R.ok(dishService.dishDetail(dishId));
    }

    @RequireRole("MERCHANT")
    @GetMapping("/dishes")
    public R<Map<String, Object>> dishes(@RequestParam(required = false) Long categoryId) {
        return R.ok(dishService.dishes(UserContext.userId(), categoryId));
    }

    @RequireRole("MERCHANT")
    @PostMapping("/dish")
    public R<Void> saveDish(@RequestBody WebDTO.DishReq req) {
        dishService.save(UserContext.userId(), req);
        return R.ok();
    }

    @RequireRole("MERCHANT")
    @PostMapping("/dish/{id}/status")
    public R<Void> changeDishStatus(@PathVariable Long id, @RequestParam Integer status) {
        dishService.changeStatus(UserContext.userId(), id, status);
        return R.ok();
    }

    /* ---------- 商户端：优惠券 ---------- */

    @RequireRole("MERCHANT")
    @GetMapping("/coupons")
    public R<Map<String, Object>> merchantCoupons() {
        return R.ok(couponService.merchantCoupons(merchantId()));
    }

    @RequireRole("MERCHANT")
    @PostMapping("/coupon")
    public R<Void> createCoupon(@RequestBody WebDTO.CouponReq req) {
        couponService.create(merchantId(), req);
        return R.ok();
    }

    @RequireRole("MERCHANT")
    @PostMapping("/coupon/{id}/off")
    public R<Void> offCoupon(@PathVariable Long id) {
        couponService.offShelf(merchantId(), id);
        return R.ok();
    }

    /* ---------- 商户端：评价管理（专属分页 + 全量统计 + 脱敏顾客与订单信息） ---------- */

    @RequireRole("MERCHANT")
    @GetMapping("/reviews")
    public R<Map<String, Object>> merchantReviews(@RequestParam(defaultValue = "all") String filter,
                                                  @RequestParam(required = false) Integer rating,
                                                  @RequestParam(defaultValue = "1") int page,
                                                  @RequestParam(defaultValue = "20") int size) {
        return R.ok(reviewService.merchantManageReviews(merchantId(), filter, rating, page, size));
    }

    /* ---------- 商户端：竞价排名 ---------- */

    @RequireRole("MERCHANT")
    @GetMapping("/bid/rules")
    public R<Map<String, Object>> bidRules() {
        return R.ok(bidService.bidRules());
    }

    @RequireRole("MERCHANT")
    @GetMapping("/bid/wallet")
    public R<Map<String, Object>> bidWallet() {
        return R.ok(bidService.adWallet(UserContext.userId()));
    }

    @RequireRole("MERCHANT")
    @PostMapping("/bid/recharge")
    public R<Map<String, Object>> bidRecharge(@RequestBody Map<String, Object> body) {
        Double amount = body == null || body.get("amount") == null ? null : Double.valueOf(String.valueOf(body.get("amount")));
        String remark = body == null || body.get("remark") == null ? null : String.valueOf(body.get("remark"));
        return R.ok(bidService.recharge(UserContext.userId(), amount, remark));
    }

    @RequireRole("MERCHANT")
    @GetMapping("/campaigns")
    public R<?> campaigns() {
        return R.ok(bidService.myCampaigns(UserContext.userId()));
    }

    @RequireRole("MERCHANT")
    @PostMapping("/campaign")
    public R<Void> createCampaign(@RequestBody WebDTO.BidCampaignReq req) {
        bidService.createCampaign(UserContext.userId(), req);
        return R.ok();
    }

    @RequireRole("MERCHANT")
    @PutMapping("/campaign/{id}")
    public R<Void> updateCampaign(@PathVariable Long id, @RequestBody WebDTO.BidCampaignReq req) {
        bidService.updateCampaign(UserContext.userId(), id, req);
        return R.ok();
    }

    @RequireRole("MERCHANT")
    @PostMapping("/campaign/{id}/status")
    public R<Void> campaignStatus(@PathVariable Long id, @RequestParam Integer status) {
        bidService.updateStatus(UserContext.userId(), id, status);
        return R.ok();
    }

    @RequireRole("MERCHANT")
    @GetMapping("/campaign/{id}/logs")
    public R<Map<String, Object>> campaignLogs(@PathVariable Long id,
                                               @RequestParam(defaultValue = "7") Integer days,
                                               @RequestParam(required = false) String purchased,
                                               @RequestParam(defaultValue = "1") Integer page,
                                               @RequestParam(defaultValue = "15") Integer size) {
        return R.ok(bidService.campaignLogs(UserContext.userId(), id, days, purchased, page, size));
    }

    /* ---------- 用户端：竞价大厅展示位（公开） ---------- */

    /** 首页/专场「本周星选」：严格按当前城市返回本周当选前三名，附带店铺照片与招牌菜 */
    @PublicApi
    @GetMapping("/hall/winners")
    public R<?> hallWinners(@RequestParam(required = false) Double lng,
                            @RequestParam(required = false) Double lat,
                            @RequestParam(required = false) String city) {
        return R.ok(bidHallService.winnersView(lng, lat, city));
    }

    /* ---------- 商户端：本周当选与下周密封竞选 ---------- */

    @RequireRole("MERCHANT")
    @GetMapping("/hall")
    public R<Map<String, Object>> bidHall() {
        return R.ok(bidHallService.merchantView(UserContext.userId()));
    }

    @RequireRole("MERCHANT")
    @PostMapping("/hall/offer")
    public R<Void> bidHallOffer(@RequestBody WebDTO.HallOfferReq req) {
        bidHallService.offer(UserContext.userId(), req.getAmount());
        return R.ok();
    }

    /** 本周当选/下周入围商户自选展示招牌菜（最多 3 道，传空数组恢复默认月销量最高） */
    @RequireRole("MERCHANT")
    @PostMapping("/hall/showcase")
    public R<Void> bidHallShowcase(@RequestBody(required = false) WebDTO.HallShowcaseReq req) {
        bidHallService.updateShowcaseDishes(UserContext.userId(), req == null ? null : req.getDishIds());
        return R.ok();
    }

    /** 商户端：通过星选渠道进入的人数与转化率统计 */
    @RequireRole("MERCHANT")
    @GetMapping("/hall/analytics")
    public R<Map<String, Object>> bidHallAnalytics(@RequestParam(defaultValue = "7") int days) {
        return R.ok(bidHallService.merchantStarAnalytics(UserContext.userId(), days));
    }

    /* ---------- 商户端：销量预测 ---------- */

    @RequireRole("MERCHANT")
    @GetMapping("/forecast")
    public R<Map<String, Object>> forecast() {
        return R.ok(aiService.forecast(UserContext.userId()));
    }

    /* ---------- 商户端：店铺流量与转化分析 ---------- */

    @RequireRole("MERCHANT")
    @GetMapping("/traffic/overview")
    public R<Map<String, Object>> trafficOverview(@RequestParam(defaultValue = "7") int days) {
        return R.ok(shopTrafficService.merchantOverview(UserContext.userId(), days));
    }

    private Long merchantId() {
        return merchantService.merchantOfUser(UserContext.userId()).getId();
    }
}
