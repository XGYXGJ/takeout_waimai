package com.waimai.client;

import com.waimai.common.util.OrderNoUtil;
import com.waimai.entity.Payment;
import com.waimai.service.SysConfigService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.Enumeration;
import java.util.concurrent.ThreadLocalRandom;

/**
 * 模拟支付网关：本地生成流水号与收银台地址，验签按 pay.mock.fail_rate 概率失败。
 * 收银台地址 = 前端 /pay/cashier/{tradeNo}，任何人访问该地址即触发支付确认
 * （对应真实支付的「当面付二维码」模式）。接入真实渠道时替换本实现即可。
 */
@Slf4j
@Component
@ConditionalOnProperty(name = "pay.channel", havingValue = "MOCK", matchIfMissing = true)
@RequiredArgsConstructor
public class MockPaymentClient implements PaymentClient {

    /** 开发环境 user-h5 dev server 端口（vite host:true 已允许局域网访问） */
    private static final int DEFAULT_FRONTEND_PORT = 5173;

    private final SysConfigService sysConfigService;
    private final OrderNoUtil orderNoUtil;

    @Value("${waimai.pay.mock-notify-enabled:true}")
    private boolean mockNotifyEnabled = true;

    @Override
    public String precreate(Payment payment) {
        return "MOCK" + orderNoUtil.next();
    }

    @Override
    public String payUrl(String tradeNo) {
        return cashierUrl(tradeNo);
    }

    /** 模拟网关验签：受生产开关门控保护，并按 pay.mock.delay_ms / fail_rate 模拟处理 */
    @Override
    public boolean verifyNotify(String tradeNo, String sign) {
        if (!mockNotifyEnabled) {
            log.warn("[MockPay] 生产环境已禁用模拟支付验签，已拒绝 tradeNo={}", tradeNo);
            return false;
        }
        int delayMs = Math.max(0, Math.min(5000, sysConfigService.getInt("pay.mock.delay_ms", 0)));
        if (delayMs > 0) {
            try {
                Thread.sleep(delayMs);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        double failRate = sysConfigService.getDouble("pay.mock.fail_rate", 0);
        if (failRate > 0 && ThreadLocalRandom.current().nextDouble() < failRate) {
            log.warn("[MockPay] 模拟支付失败（fail_rate={}）tradeNo={}", failRate, tradeNo);
            return false;
        }
        return true;
    }

    @Override
    public RefundResult refund(Payment payment) {
        log.info("[MockPay] 模拟退款成功 tradeNo={} amount={}", payment.getTradeNo(), payment.getAmount());
        return new RefundResult(true, "RF" + payment.getTradeNo(), "ok");
    }

    /**
     * 收银台地址：sys_config pay.cashier.base_url 优先（部署服务器后配固定地址）；
     * 留空则自动探测本机局域网 IP + 前端端口（手机扫码需与服务器同一局域网）。
     */
    private String cashierUrl(String tradeNo) {
        String base = sysConfigService.get("pay.cashier.base_url");
        if (base == null || base.isBlank()) {
            base = "http://" + lanIp() + ":" + DEFAULT_FRONTEND_PORT;
        }
        return base.replaceAll("/+$", "") + "/pay/cashier/" + tradeNo;
    }

    /** 遍历网卡取第一个 192.168/10. 开头的 IPv4 地址，取不到回退 127.0.0.1 */
    private String lanIp() {
        try {
            Enumeration<NetworkInterface> nis = NetworkInterface.getNetworkInterfaces();
            while (nis.hasMoreElements()) {
                NetworkInterface ni = nis.nextElement();
                if (!ni.isUp() || ni.isLoopback() || ni.isVirtual()) continue;
                Enumeration<InetAddress> addrs = ni.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    InetAddress a = addrs.nextElement();
                    if (a instanceof Inet4Address && a.isSiteLocalAddress()) {
                        return a.getHostAddress();
                    }
                }
            }
        } catch (Exception e) {
            log.warn("[MockPay] 局域网 IP 探测失败，回退 127.0.0.1", e);
        }
        return "127.0.0.1";
    }
}
