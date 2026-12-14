package com.waimai.controller;

import com.waimai.common.annotation.RequireRole;
import com.waimai.common.context.UserContext;
import com.waimai.common.result.R;
import com.waimai.entity.Merchant;
import com.waimai.entity.Rider;
import com.waimai.service.WalletService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

/**
 * 商家端 & 骑手端统一钱包接口（方案 B：单钱包合一 + 统一扫码充值/提现/还款）。
 */
@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
public class WalletController {

    private final WalletService walletService;

    /* ==================== 商家端钱包 ==================== */

    @RequireRole("MERCHANT")
    @GetMapping("/merchant/wallet")
    public R<Map<String, Object>> merchantWallet() {
        Long uid = UserContext.userId();
        Merchant m = walletService.requireMerchantByUser(uid);
        return R.ok(walletService.overview(WalletService.OWNER_MERCHANT, m.getId(), uid));
    }

    @RequireRole("MERCHANT")
    @GetMapping("/merchant/wallet/ledgers")
    public R<Map<String, Object>> merchantLedgers(
            @RequestParam(required = false) String bizType,
            @RequestParam(required = false) String direction,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        Long uid = UserContext.userId();
        Merchant m = walletService.requireMerchantByUser(uid);
        return R.ok(walletService.ledgers(WalletService.OWNER_MERCHANT, m.getId(), uid, bizType, direction, page, size));
    }

    @RequireRole("MERCHANT")
    @GetMapping("/merchant/wallet/trades")
    public R<List<Map<String, Object>>> merchantTrades(@RequestParam(defaultValue = "20") int limit) {
        Long uid = UserContext.userId();
        Merchant m = walletService.requireMerchantByUser(uid);
        return R.ok(walletService.recentTrades(WalletService.OWNER_MERCHANT, m.getId(), uid, limit));
    }

    @RequireRole("MERCHANT")
    @PostMapping("/merchant/wallet/recharge")
    public R<Map<String, Object>> merchantRecharge(@RequestBody Map<String, Object> body) {
        Long uid = UserContext.userId();
        Merchant m = walletService.requireMerchantByUser(uid);
        BigDecimal amount = parseDecimal(body == null ? null : body.get("amount"));
        String bizType = body != null && body.get("bizType") != null ? String.valueOf(body.get("bizType")) : WalletService.BIZ_WALLET_RECHARGE;
        String remark = body != null && body.get("remark") != null ? String.valueOf(body.get("remark")) : null;
        return R.ok(walletService.createRechargeTrade(WalletService.OWNER_MERCHANT, m.getId(), uid, amount, bizType, remark));
    }

    @RequireRole("MERCHANT")
    @PostMapping("/merchant/wallet/withdraw")
    public R<Map<String, Object>> merchantWithdraw(@RequestBody Map<String, Object> body) {
        Long uid = UserContext.userId();
        Merchant m = walletService.requireMerchantByUser(uid);
        BigDecimal amount = parseDecimal(body == null ? null : body.get("amount"));
        return R.ok(walletService.createWithdrawTrade(WalletService.OWNER_MERCHANT, m.getId(), uid, amount));
    }

    @RequireRole("MERCHANT")
    @PostMapping("/merchant/wallet/trade/{tradeNo}/cancel")
    public R<Map<String, Object>> merchantCancelTrade(@PathVariable String tradeNo) {
        return R.ok(walletService.cancelTrade(tradeNo, UserContext.userId()));
    }

    /* ==================== 骑手端钱包 ==================== */

    @RequireRole("RIDER")
    @GetMapping("/rider/wallet")
    public R<Map<String, Object>> riderWallet() {
        Long uid = UserContext.userId();
        Rider r = walletService.requireRiderByUser(uid);
        return R.ok(walletService.overview(WalletService.OWNER_RIDER, r.getId(), uid));
    }

    @RequireRole("RIDER")
    @GetMapping("/rider/wallet/ledgers")
    public R<Map<String, Object>> riderLedgers(
            @RequestParam(required = false) String bizType,
            @RequestParam(required = false) String direction,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        Long uid = UserContext.userId();
        Rider r = walletService.requireRiderByUser(uid);
        return R.ok(walletService.ledgers(WalletService.OWNER_RIDER, r.getId(), uid, bizType, direction, page, size));
    }

    @RequireRole("RIDER")
    @GetMapping("/rider/wallet/trades")
    public R<List<Map<String, Object>>> riderTrades(@RequestParam(defaultValue = "20") int limit) {
        Long uid = UserContext.userId();
        Rider r = walletService.requireRiderByUser(uid);
        return R.ok(walletService.recentTrades(WalletService.OWNER_RIDER, r.getId(), uid, limit));
    }

    @RequireRole("RIDER")
    @PostMapping("/rider/wallet/recharge")
    public R<Map<String, Object>> riderRecharge(@RequestBody Map<String, Object> body) {
        Long uid = UserContext.userId();
        Rider r = walletService.requireRiderByUser(uid);
        BigDecimal amount = parseDecimal(body == null ? null : body.get("amount"));
        String bizType = body != null && body.get("bizType") != null ? String.valueOf(body.get("bizType")) : WalletService.BIZ_WALLET_RECHARGE;
        String remark = body != null && body.get("remark") != null ? String.valueOf(body.get("remark")) : null;
        return R.ok(walletService.createRechargeTrade(WalletService.OWNER_RIDER, r.getId(), uid, amount, bizType, remark));
    }

    @RequireRole("RIDER")
    @PostMapping("/rider/wallet/withdraw")
    public R<Map<String, Object>> riderWithdraw(@RequestBody Map<String, Object> body) {
        Long uid = UserContext.userId();
        Rider r = walletService.requireRiderByUser(uid);
        BigDecimal amount = parseDecimal(body == null ? null : body.get("amount"));
        return R.ok(walletService.createWithdrawTrade(WalletService.OWNER_RIDER, r.getId(), uid, amount));
    }

    @RequireRole("RIDER")
    @PostMapping("/rider/wallet/trade/{tradeNo}/cancel")
    public R<Map<String, Object>> riderCancelTrade(@PathVariable String tradeNo) {
        return R.ok(walletService.cancelTrade(tradeNo, UserContext.userId()));
    }

    private BigDecimal parseDecimal(Object raw) {
        if (raw == null) return null;
        try {
            return new BigDecimal(String.valueOf(raw).trim());
        } catch (Exception e) {
            return null;
        }
    }
}
