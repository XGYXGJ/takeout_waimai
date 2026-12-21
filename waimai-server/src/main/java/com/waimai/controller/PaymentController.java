package com.waimai.controller;

import com.waimai.common.annotation.PublicApi;
import com.waimai.common.context.UserContext;
import com.waimai.common.result.R;
import com.waimai.common.result.ResultCode;
import com.waimai.service.PaymentService;
import com.waimai.service.WalletService;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Map;

/**
 * 支付与统一钱包扫码收银台接口。
 * /pay/mock/notify 与 /pay/trade/** 为「网关视角」接口：
 * 真实网关回调不携带用户登录态，收银台页匿名可访问，故标记 @PublicApi。
 * 生产环境默认关闭模拟回调开关（waimai.pay.mock-notify-enabled=false），或需携带内部签名密钥。
 * 流水号以 WT 开头时自动路由至 WalletService（复用同一收银台支持充值/提现/补缴）。
 */
@RestController
@RequestMapping("/api/pay")
@RequiredArgsConstructor
public class PaymentController {

    private final PaymentService paymentService;
    private final WalletService walletService;

    @Value("${waimai.pay.mock-notify-enabled:true}")
    private boolean mockNotifyEnabled = true;

    @Value("${waimai.pay.mock-notify-secret:}")
    private String mockNotifySecret = "";

    /** 模拟网关异步通知（受生产开关与可选密钥门控保护，幂等） */
    @PublicApi
    @PostMapping("/mock/notify")
    public R<Void> mockNotify(
            @RequestBody Map<String, String> body,
            @RequestHeader(value = "X-Pay-Notify-Secret", required = false) String headerSecret) {
        if (!mockNotifyEnabled) {
            return R.fail(ResultCode.FORBIDDEN, "当前环境已禁用模拟支付回调");
        }
        if (mockNotifySecret != null && !mockNotifySecret.isBlank()) {
            String provided = headerSecret == null ? "" : headerSecret.trim();
            if (!MessageDigest.isEqual(
                    mockNotifySecret.trim().getBytes(StandardCharsets.UTF_8),
                    provided.getBytes(StandardCharsets.UTF_8))) {
                return R.fail(ResultCode.FORBIDDEN, "支付回调签名校验失败");
            }
        }
        String tradeNo = body == null ? null : body.get("tradeNo");
        if (tradeNo == null || tradeNo.isBlank()) {
            return R.fail(40016, "缺少 tradeNo");
        }
        if (tradeNo.startsWith(WalletService.TRADE_PREFIX)) {
            walletService.handleNotify(tradeNo);
        } else {
            paymentService.handleNotify(tradeNo);
        }
        return R.ok();
    }

    /** 按流水号查支付/钱包扫码凭证（收银台匿名场景） */
    @PublicApi
    @GetMapping("/trade/{tradeNo}")
    public R<Map<String, Object>> byTradeNo(@PathVariable String tradeNo) {
        if (tradeNo != null && tradeNo.startsWith(WalletService.TRADE_PREFIX)) {
            return R.ok(walletService.byTradeNo(tradeNo));
        }
        return R.ok(paymentService.byTradeNo(tradeNo));
    }

    /** 按订单查支付凭证（用户支付页轮询，需登录） */
    @GetMapping("/order/{orderId}")
    public R<Map<String, Object>> byOrder(@PathVariable Long orderId) {
        return R.ok(paymentService.byOrder(UserContext.userId(), orderId));
    }
}
