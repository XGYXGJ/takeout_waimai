package com.waimai.controller;

import com.waimai.common.annotation.RequireRole;
import com.waimai.common.result.R;
import com.waimai.dto.WebDTO;
import com.waimai.service.AdminService;
import com.waimai.service.OperationLogService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
@RequestMapping("/api/admin")
@RequiredArgsConstructor
@RequireRole("ADMIN")
public class AdminController {

    private final AdminService adminService;
    private final OperationLogService operationLogService;
    private final com.waimai.service.BidHallService bidHallService;
    private final com.waimai.service.ShopTrafficService shopTrafficService;
    private final com.waimai.ai.engine.BehaviorStatsService behaviorStatsService;
    private final com.waimai.storage.HybridStorageService hybridStorageService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.waimai.service.PlatformLogService platformLogService;

    /* ---------- 商户 ---------- */

    @GetMapping("/merchants")
    public R<Map<String, Object>> merchants(@RequestParam(required = false) Integer auditStatus,
                                            @RequestParam(required = false) Integer openStatus,
                                            @RequestParam(required = false) String keyword,
                                            @RequestParam(required = false) String sort,
                                            @RequestParam(defaultValue = "1") int page,
                                            @RequestParam(defaultValue = "10") int size) {
        return R.ok(adminService.merchants(auditStatus, openStatus, keyword, sort, page, size));
    }

    @PutMapping("/merchants/{id}/audit")
    public R<Void> auditMerchant(@PathVariable Long id, @RequestBody WebDTO.AuditReq req) {
        adminService.auditMerchant(id, req.getPass(), req.getRemark());
        return R.ok();
    }

    @GetMapping("/merchants/{id}/detail")
    public R<Map<String, Object>> merchantDetail(@PathVariable Long id) {
        return R.ok(adminService.merchantDetail(id));
    }

    /* ---------- 骑手 ---------- */

    @GetMapping("/riders")
    public R<Map<String, Object>> riders(@RequestParam(required = false) Integer auditStatus,
                                         @RequestParam(required = false) Integer workStatus,
                                         @RequestParam(required = false) String city,
                                         @RequestParam(required = false) String keyword,
                                         @RequestParam(defaultValue = "1") int page,
                                         @RequestParam(defaultValue = "10") int size) {
        return R.ok(adminService.riders(auditStatus, workStatus, city, keyword, page, size));
    }

    @GetMapping("/riders/{id}/detail")
    public R<Map<String, Object>> riderDetail(@PathVariable Long id) {
        return R.ok(adminService.riderDetail(id));
    }

    @PutMapping("/riders/{id}/audit")
    public R<Void> auditRider(@PathVariable Long id, @RequestBody WebDTO.AuditReq req) {
        adminService.auditRider(id, req.getPass(), req.getRemark());
        return R.ok();
    }

    /* ---------- 用户 ---------- */

    @GetMapping("/users")
    public R<Map<String, Object>> users(@RequestParam(required = false) String role,
                                        @RequestParam(required = false) String keyword,
                                        @RequestParam(required = false) Integer status,
                                        @RequestParam(required = false) String orderFilter,
                                        @RequestParam(required = false) String sort,
                                        @RequestParam(defaultValue = "1") int page,
                                        @RequestParam(defaultValue = "10") int size) {
        return R.ok(adminService.users(role, keyword, status, orderFilter, sort, page, size));
    }

    @GetMapping("/users/{id}/detail")
    public R<Map<String, Object>> userDetail(@PathVariable Long id) {
        return R.ok(adminService.userDetail(id));
    }

    @PutMapping("/users/{id}/status")
    public R<Void> userStatus(@PathVariable Long id, @RequestParam Integer status) {
        adminService.changeUserStatus(id, status);
        return R.ok();
    }

    /* ---------- 订单 ---------- */

    @GetMapping("/orders")
    public R<Map<String, Object>> orders(@RequestParam(required = false) String keyword,
                                         @RequestParam(required = false) String status,
                                         @RequestParam(required = false) Long merchantId,
                                         @RequestParam(required = false) String startDate,
                                         @RequestParam(required = false) String endDate,
                                         @RequestParam(defaultValue = "1") int page,
                                         @RequestParam(defaultValue = "20") int size) {
        return R.ok(adminService.orders(keyword, status, merchantId, startDate, endDate, page, size));
    }

    @GetMapping("/orders/{id}/detail")
    public R<Map<String, Object>> orderDetail(@PathVariable Long id) {
        return R.ok(adminService.orderDetail(id));
    }

    @PutMapping("/orders/{id}/refund")
    public R<Void> refund(@PathVariable Long id) {
        adminService.refund(id);
        return R.ok();
    }

    /* ---------- 评价 ---------- */

    @GetMapping("/reviews")
    public R<Map<String, Object>> reviews(@RequestParam(required = false) Long merchantId,
                                          @RequestParam(required = false) String sentiment,
                                          @RequestParam(required = false) String keyword,
                                          @RequestParam(required = false) Integer rating,
                                          @RequestParam(defaultValue = "1") int page,
                                          @RequestParam(defaultValue = "10") int size) {
        return R.ok(adminService.reviews(merchantId, sentiment, keyword, rating, page, size));
    }

    @DeleteMapping("/reviews/{id}")
    public R<Void> deleteReview(@PathVariable Long id) {
        adminService.deleteReview(id);
        return R.ok();
    }

    /* ---------- 竞价审核 ---------- */

    @GetMapping("/bid-campaigns")
    public R<Map<String, Object>> bidCampaigns(@RequestParam(required = false) Integer status,
                                               @RequestParam(required = false) String keyword) {
        return R.ok(adminService.bidCampaigns(status, keyword));
    }

    @PutMapping("/bid-campaigns/{id}/audit")
    public R<Void> auditCampaign(@PathVariable Long id, @RequestBody WebDTO.AuditReq req) {
        adminService.auditCampaign(id, req.getPass());
        return R.ok();
    }

    /* ---------- 本周当选与下周竞选（按城市分榜） ---------- */

    /** 本周当选 + 下周实时竞选榜（支持按城市筛选） */
    @GetMapping("/hall")
    public R<Map<String, Object>> bidHall(@RequestParam(required = false) String city) {
        return R.ok(bidHallService.adminBoard(city));
    }

    /** 历史周当选存档（支持按城市筛选） */
    @GetMapping("/hall/history")
    public R<?> bidHallHistory(@RequestParam(required = false) String city) {
        return R.ok(bidHallService.history(city));
    }

    /** 星选渠道（STAR_HALL）点击进入人数、转化率与分门店明细统计 */
    @GetMapping("/hall/analytics")
    public R<Map<String, Object>> bidHallAnalytics(@RequestParam(defaultValue = "7") int days,
                                                   @RequestParam(required = false) String city) {
        return R.ok(bidHallService.starAnalytics(days, city, null));
    }

    /* ---------- 数据大屏 ---------- */

    @GetMapping("/dashboard")
    public R<Map<String, Object>> dashboard() {
        return R.ok(adminService.dashboard());
    }

    /* ---------- 收入结算 ---------- */

    /** 收入总览：今日/近7天/本月/累计 的 GMV 与平台、商家、骑手三方收入 */
    @GetMapping("/income/overview")
    public R<Map<String, Object>> incomeOverview() {
        return R.ok(adminService.incomeOverview());
    }

    /** 按商家汇总收入明细 */
    @GetMapping("/income/merchants")
    public R<Map<String, Object>> incomeByMerchant(@RequestParam(defaultValue = "1") int page,
                                                   @RequestParam(defaultValue = "10") int size) {
        return R.ok(adminService.incomeByMerchant(page, size));
    }

    /* ---------- 操作日志 & 全平台行为日志 ---------- */

    /** 管理端操作流水：审核/退款/封禁/删评的留痕（设计文档第 9 章） */
    @GetMapping("/operation-logs")
    public R<Map<String, Object>> operationLogs(@RequestParam(required = false) String action,
                                                @RequestParam(required = false) String keyword,
                                                @RequestParam(required = false) String startDate,
                                                @RequestParam(required = false) String endDate,
                                                @RequestParam(defaultValue = "1") int page,
                                                @RequestParam(defaultValue = "20") int size) {
        return R.ok(operationLogService.page(action, keyword, startDate, endDate, page, size));
    }

    /** 全平台用户点击与业务行为日志（支持关键词 / 角色 / 模块 / 结果 / 日期范围筛选与导出） */
    @GetMapping("/platform-logs")
    public R<Map<String, Object>> platformLogs(@RequestParam(required = false) String keyword,
                                               @RequestParam(required = false) String role,
                                               @RequestParam(required = false) String module,
                                               @RequestParam(required = false) String action,
                                               @RequestParam(required = false) String result,
                                               @RequestParam(required = false) String startDate,
                                               @RequestParam(required = false) String endDate,
                                               @RequestParam(defaultValue = "1") int page,
                                               @RequestParam(defaultValue = "20") int size) {
        if (platformLogService == null) {
            return R.ok(Map.of("total", 0, "records", java.util.List.of()));
        }
        return R.ok(platformLogService.page(keyword, role, module, action, result, startDate, endDate, page, size));
    }

    /* ---------- 推荐系统监控 ---------- */

    /** 近7天推荐曝光来源分布（USERCF/ITEMCF/TAG/HOT/GEO 各自占比） */
    @GetMapping("/recommend/source-stats")
    public R<?> recommendSourceStats() {
        return R.ok(adminService.recommendSourceStats());
    }

    /** 推荐转化漏斗：曝光 → 点击 → 下单（近7天） */
    @GetMapping("/recommend/funnel")
    public R<?> recommendFunnel() {
        return R.ok(adminService.recommendFunnel());
    }

    /** 手动触发一次 UserCF + ItemCF + 用户画像批处理计算（供运营与实验验证） */
    @PostMapping("/recommend/recompute")
    public R<Map<String, Object>> recommendRecompute() {
        return R.ok(behaviorStatsService.runUserCfBatch());
    }

    /* ---------- 店铺流量分析 ---------- */

    /** 全平台或指定店铺的流量、来源渠道、购买率与竞价投流 ROI 面板 */
    @GetMapping("/traffic/overview")
    public R<Map<String, Object>> trafficOverview(@RequestParam(defaultValue = "7") int days,
                                                  @RequestParam(required = false) Long merchantId) {
        return R.ok(shopTrafficService.adminOverview(merchantId, days));
    }

    /* ---------- 对象存储（OSS 优先 + 本地兜底） ---------- */

    /** 查看当前激活的存储提供方、OSS 健康状态与本地兜底文件统计（不含密钥） */
    @GetMapping("/storage/status")
    public R<Map<String, Object>> storageStatus() {
        return R.ok(hybridStorageService.status());
    }

    /** 将本地 uploads/ 目录中的素材副本一键增量同步到线上 OSS */
    @PostMapping("/storage/sync-local")
    public R<Map<String, Object>> syncLocalToOss(@RequestParam(defaultValue = "false") boolean overwrite) {
        return R.ok(hybridStorageService.syncLocalAssetsToOss(overwrite));
    }
}
