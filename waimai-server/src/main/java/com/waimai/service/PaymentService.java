package com.waimai.service;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.waimai.client.PaymentClient;
import com.waimai.common.exception.BizException;
import com.waimai.common.result.ResultCode;
import com.waimai.entity.Orders;
import com.waimai.entity.Payment;
import com.waimai.mapper.PaymentMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 支付编排：创建支付单 / 处理网关回调 / 查询支付凭证。
 * 订单状态唯一由网关回调（{@link #handleNotify}）驱动，与真实支付渠道同构。
 * 依赖方向：PaymentService → OrderService（单向，无环）。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PaymentService {

    private final PaymentMapper paymentMapper;
    private final PaymentClient paymentClient;
    private final OrderService orderService;

    /**
     * 创建支付单（同一订单已有 CREATED 支付单则复用，保证幂等）。
     * 返回 {tradeNo, payAmount, payUrl}，payUrl 为扫码收银台地址。
     */
    @Transactional
    public Map<String, Object> precreate(Long userId, Long orderId) {
        Orders order = orderService.requireOwnedForUpdate(orderId, userId);
        if (!"PENDING_PAYMENT".equals(order.getStatus())) {
            throw new BizException(ResultCode.ORDER_STATUS_CHANGED, "订单状态已变更（可能已支付或超时取消）");
        }
        // 幂等：复用已有 CREATED 支付单（用户刷新支付页 / 重复点支付不会产生多张支付单）
        Payment exist = paymentMapper.selectOne(new QueryWrapper<Payment>()
                .eq("order_id", orderId)
                .eq("status", "CREATED")
                .orderByDesc("id")
                .last("LIMIT 1"));
        Payment p;
        if (exist != null) {
            p = exist;
        } else {
            p = newPayment(order);
            p.setTradeNo(paymentClient.precreate(p));
            paymentMapper.insert(p);
        }
        // 收银台地址按既有流水号生成（局域网 IP 可能变化 / base_url 可能刚配置）
        String payUrl = paymentClient.payUrl(p.getTradeNo());
        return toVo(p, payUrl);
    }

    /**
     * 网关异步回调（模拟）：验签 → 迁移订单状态 → 支付单置 SUCCESS → 商户通知。
     * 事务内完成，回调重试天然幂等；对 BizException 显式 noRollbackFor，确保订单已超时取消时
     * 将支付单置为 CLOSED 的更新能真正落库，不被业务异常回滚。
     */
    @Transactional(noRollbackFor = BizException.class)
    public void handleNotify(String tradeNo) {
        Payment p = paymentMapper.selectOne(new QueryWrapper<Payment>().eq("trade_no", tradeNo));
        if (p == null) {
            throw new BizException(ResultCode.PAY_TRADE_NOT_FOUND, "支付单不存在");
        }
        if ("SUCCESS".equals(p.getStatus())) {
            log.info("[Pay] 重复回调，幂等返回 tradeNo={}", tradeNo);
            return;
        }
        if (!"CREATED".equals(p.getStatus())) {
            throw new BizException(ResultCode.PAY_STATUS_INVALID, "支付单已关闭或已退款");
        }
        if (!paymentClient.verifyNotify(tradeNo, null)) {
            // Mock 失败率演示：支付单保持 CREATED，收银台可重试
            throw new BizException(ResultCode.BIZ_ERROR, "模拟支付失败，请重试");
        }
        // 先抢占订单状态机：抢不到说明刚好被 MQ 超时取消，或另一并发回调已抢先支付成功
        if (!orderService.transit(p.getOrderId(), "PENDING_PAYMENT", "PAID", "pay:" + tradeNo)) {
            int closed = paymentMapper.update(null,
                    new com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper<Payment>()
                            .set("status", "CLOSED")
                            .set("fail_reason", "订单已超时取消或状态变更")
                            .eq("id", p.getId())
                            .eq("status", "CREATED"));
            if (closed == 0) {
                // 使用 FOR UPDATE 当前读，避免 REPEATABLE READ 下快照读看不到并发回调已提交的 SUCCESS
                Payment latest = paymentMapper.selectOne(new QueryWrapper<Payment>()
                        .eq("id", p.getId())
                        .last("FOR UPDATE"));
                if (latest == null) {
                    latest = paymentMapper.selectById(p.getId());
                }
                if (latest != null && "SUCCESS".equals(latest.getStatus())) {
                    log.info("[Pay] 并发回调对方已成功，幂等返回 tradeNo={}", tradeNo);
                    return;
                }
            }
            throw new BizException(ResultCode.ORDER_STATUS_CHANGED, "订单已超时取消");
        }
        int updated = paymentMapper.update(null,
                new com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper<Payment>()
                        .set("status", "SUCCESS")
                        .set("pay_time", LocalDateTime.now())
                        .eq("id", p.getId())
                        .eq("status", "CREATED"));
        if (updated == 0) {
            log.info("[Pay] 支付单状态已被并发更新，幂等返回 tradeNo={}", tradeNo);
            return;
        }
        orderService.afterPaid(p.getOrderId());
        log.info("[Pay] 支付成功 tradeNo={} orderId={}", tradeNo, p.getOrderId());
    }

    /** 支付凭证查询（只回显安全字段）：按流水号（收银台匿名场景） */
    public Map<String, Object> byTradeNo(String tradeNo) {
        Payment p = paymentMapper.selectOne(new QueryWrapper<Payment>().eq("trade_no", tradeNo));
        if (p == null) {
            throw new BizException(ResultCode.PAY_TRADE_NOT_FOUND, "支付单不存在");
        }
        return safeVo(p);
    }

    /** 支付凭证查询（严格校验归属）：直接基于实体 orderId 校验，不依赖展示字段 */
    public Map<String, Object> byTradeNoForUser(Long userId, String tradeNo) {
        if (userId == null) {
            throw new BizException(ResultCode.FORBIDDEN, "无权访问该支付单");
        }
        Payment p = paymentMapper.selectOne(new QueryWrapper<Payment>().eq("trade_no", tradeNo));
        if (p == null) {
            throw new BizException(ResultCode.PAY_TRADE_NOT_FOUND, "支付单不存在");
        }
        if (p.getOrderId() == null) {
            throw new BizException(ResultCode.FORBIDDEN, "无权访问该支付单");
        }
        orderService.requireOwned(p.getOrderId(), userId);
        return safeVo(p);
    }

    /** 支付凭证查询：按订单号（用户支付页轮询，校验归属） */
    public Map<String, Object> byOrder(Long userId, Long orderId) {
        orderService.requireOwned(orderId, userId);
        Payment p = paymentMapper.selectOne(new QueryWrapper<Payment>()
                .eq("order_id", orderId)
                .orderByDesc("id")
                .last("LIMIT 1"));
        if (p == null) {
            throw new BizException(ResultCode.PAY_TRADE_NOT_FOUND, "支付单不存在");
        }
        return safeVo(p);
    }

    private Payment newPayment(Orders order) {
        Payment p = new Payment();
        p.setOrderId(order.getId());
        p.setOrderNo(order.getOrderNo());
        p.setUserId(order.getUserId());
        p.setAmount(order.getPayAmount());
        p.setChannel("MOCK");
        p.setStatus("CREATED");
        return p;
    }

    private Map<String, Object> toVo(Payment p, String payUrl) {
        Map<String, Object> m = safeVo(p);
        m.put("payAmount", p.getAmount());
        m.put("payUrl", payUrl);
        return m;
    }

    private Map<String, Object> safeVo(Payment p) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("tradeNo", p.getTradeNo());
        m.put("status", p.getStatus());
        m.put("orderNo", p.getOrderNo());
        m.put("channel", p.getChannel());
        m.put("amount", p.getAmount());
        m.put("payTime", p.getPayTime());
        m.put("failReason", p.getFailReason());
        return m;
    }
}
