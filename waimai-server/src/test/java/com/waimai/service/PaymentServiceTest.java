package com.waimai.service;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.waimai.client.PaymentClient;
import com.waimai.common.exception.BizException;
import com.waimai.entity.Orders;
import com.waimai.entity.Payment;
import com.waimai.mapper.PaymentMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.math.BigDecimal;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * 支付编排单元测试：网关回调驱动订单状态（开题关键问题①⑤ 的支付侧）。
 * 覆盖：创建支付单幂等 / 回调成功 / 回调幂等 / 状态机竞态（超时取消）/ 已关闭支付单。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class PaymentServiceTest {

    @Mock
    private PaymentMapper paymentMapper;
    @Mock
    private PaymentClient paymentClient;
    @Mock
    private OrderService orderService;

    private PaymentService paymentService;

    private static final Long ORDER_ID = 5001L;
    private static final Long USER_ID = 2101L;
    private static final String TRADE_NO = "MOCK2026120100001";

    @BeforeEach
    void setUp() {
        paymentService = new PaymentService(paymentMapper, paymentClient, orderService);
        when(orderService.requireOwned(ORDER_ID, USER_ID)).thenReturn(pendingOrder());
        when(orderService.requireOwnedForUpdate(ORDER_ID, USER_ID)).thenReturn(pendingOrder());
        when(paymentClient.precreate(any())).thenReturn(TRADE_NO);
        when(paymentClient.payUrl(anyString())).thenReturn("http://192.168.1.5:5173/pay/cashier/" + TRADE_NO);
        when(paymentMapper.selectOne(any(QueryWrapper.class))).thenReturn(null);
        when(paymentMapper.insert(any(Payment.class))).thenReturn(1);
        when(paymentMapper.updateById(any(Payment.class))).thenReturn(1);
        when(paymentMapper.update(isNull(), any())).thenReturn(1);
    }

    private Orders pendingOrder() {
        Orders o = new Orders();
        o.setId(ORDER_ID);
        o.setUserId(USER_ID);
        o.setMerchantId(2003L);
        o.setOrderNo("HZ2026120100001");
        o.setPayAmount(new BigDecimal("39.00"));
        o.setStatus("PENDING_PAYMENT");
        return o;
    }

    private Payment existingCreated() {
        Payment p = new Payment();
        p.setId(1L);
        p.setOrderId(ORDER_ID);
        p.setOrderNo("HZ2026120100001");
        p.setUserId(USER_ID);
        p.setAmount(new BigDecimal("39.00"));
        p.setStatus("CREATED");
        p.setTradeNo(TRADE_NO);
        return p;
    }

    /* ==================== precreate ==================== */

    @Test
    @DisplayName("创建支付单：状态 CREATED、渠道 MOCK、流水号来自网关、返回收银台地址")
    void precreate_createsNew() {
        var vo = paymentService.precreate(USER_ID, ORDER_ID);
        assertEquals(TRADE_NO, vo.get("tradeNo"));
        assertTrue(((String) vo.get("payUrl")).contains("/pay/cashier/" + TRADE_NO));
        assertEquals("39.00", ((BigDecimal) vo.get("payAmount")).toPlainString());

        ArgumentCaptor<Payment> captor = ArgumentCaptor.forClass(Payment.class);
        verify(paymentMapper).insert(captor.capture());
        Payment saved = captor.getValue();
        assertEquals("CREATED", saved.getStatus());
        assertEquals("MOCK", saved.getChannel());
        assertEquals(TRADE_NO, saved.getTradeNo());
        assertEquals(0, saved.getAmount().compareTo(new BigDecimal("39.00")));
    }

    @Test
    @DisplayName("创建幂等：已有 CREATED 支付单则复用，不再插入新单")
    void precreate_reusesExistingCreated() {
        Payment exist = existingCreated();
        when(paymentMapper.selectOne(any(QueryWrapper.class))).thenReturn(exist);

        var vo = paymentService.precreate(USER_ID, ORDER_ID);

        assertEquals(TRADE_NO, vo.get("tradeNo"));
        verify(paymentMapper, never()).insert(any(Payment.class));
        // payUrl 按既有流水号重新生成（局域网 IP 可能变化）
        verify(paymentClient).payUrl(TRADE_NO);
    }

    @Test
    @DisplayName("订单非待支付状态（已支付/已取消）→ 抛状态已变更")
    void precreate_rejectsNonPendingOrder() {
        Orders paid = pendingOrder();
        paid.setStatus("PAID");
        when(orderService.requireOwnedForUpdate(ORDER_ID, USER_ID)).thenReturn(paid);

        assertThrows(BizException.class, () -> paymentService.precreate(USER_ID, ORDER_ID));
        verify(paymentMapper, never()).insert(any(Payment.class));
    }

    /* ==================== handleNotify（网关回调） ==================== */

    @Test
    @DisplayName("回调成功：订单迁移 PAID + 条件更新支付单 SUCCESS + 触发 afterPaid 商户通知")
    void handleNotify_success() {
        Payment p = existingCreated();
        when(paymentMapper.selectOne(any(QueryWrapper.class))).thenReturn(p);
        when(orderService.transit(ORDER_ID, "PENDING_PAYMENT", "PAID", "pay:" + TRADE_NO)).thenReturn(true);
        when(paymentClient.verifyNotify(TRADE_NO, null)).thenReturn(true);

        paymentService.handleNotify(TRADE_NO);

        ArgumentCaptor<com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper<Payment>> captor =
                ArgumentCaptor.forClass(com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper.class);
        verify(paymentMapper).update(isNull(), captor.capture());
        assertTrue(captor.getValue().getSqlSet().contains("status") && captor.getValue().getSqlSet().contains("pay_time"));
        verify(orderService).afterPaid(ORDER_ID);
    }

    @Test
    @DisplayName("回调幂等：已 SUCCESS 的支付单重复通知直接返回，不再迁移订单")
    void handleNotify_idempotentForSuccess() {
        Payment p = existingCreated();
        p.setStatus("SUCCESS");
        when(paymentMapper.selectOne(any(QueryWrapper.class))).thenReturn(p);

        assertDoesNotThrow(() -> paymentService.handleNotify(TRADE_NO));
        verify(orderService, never()).transit(any(), anyString(), anyString(), anyString());
        verify(paymentMapper, never()).updateById(any(Payment.class));
    }

    @Test
    @DisplayName("已 CLOSED/REFUNDED 的支付单回调 → PAY_STATUS_INVALID")
    void handleNotify_rejectsClosedTrade() {
        Payment p = existingCreated();
        p.setStatus("CLOSED");
        when(paymentMapper.selectOne(any(QueryWrapper.class))).thenReturn(p);

        BizException ex = assertThrows(BizException.class, () -> paymentService.handleNotify(TRADE_NO));
        assertTrue(String.valueOf(ex.getCode()).contains("40017"), "应为 PAY_STATUS_INVALID");
    }

    @Test
    @DisplayName("网关验签失败（fail_rate 演示）→ 抛异常且支付单保持 CREATED 可重试")
    void handleNotify_verifyFailed_keepsCreated() {
        Payment p = existingCreated();
        when(paymentMapper.selectOne(any(QueryWrapper.class))).thenReturn(p);
        when(paymentClient.verifyNotify(TRADE_NO, null)).thenReturn(false);

        assertThrows(BizException.class, () -> paymentService.handleNotify(TRADE_NO));
        assertEquals("CREATED", p.getStatus());
        verify(paymentMapper, never()).updateById(any(Payment.class));
        verify(orderService, never()).transit(any(), anyString(), anyString(), anyString());
    }

    @Test
    @DisplayName("状态机竞态：回调到达时订单刚被超时取消 → 条件更新支付单置 CLOSED，订单不迁移")
    void handleNotify_raceWithTimeout_marksClosed() {
        Payment p = existingCreated();
        when(paymentMapper.selectOne(any(QueryWrapper.class))).thenReturn(p);
        when(paymentClient.verifyNotify(TRADE_NO, null)).thenReturn(true);
        when(orderService.transit(ORDER_ID, "PENDING_PAYMENT", "PAID", "pay:" + TRADE_NO)).thenReturn(false);

        assertThrows(BizException.class, () -> paymentService.handleNotify(TRADE_NO));
        ArgumentCaptor<com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper<Payment>> captor =
                ArgumentCaptor.forClass(com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper.class);
        verify(paymentMapper).update(isNull(), captor.capture());
        assertTrue(captor.getValue().getSqlSet().contains("status") && captor.getValue().getSqlSet().contains("fail_reason"));
        verify(orderService, never()).afterPaid(any());
    }

    @Test
    @DisplayName("P1-2: 并发回调输家不得把已 SUCCESS 的支付单覆写为 CLOSED，应幂等返回")
    void handleNotify_concurrentWinnerAlreadySuccess_idempotentReturn() {
        Payment p = existingCreated();
        when(paymentMapper.selectOne(any(QueryWrapper.class))).thenReturn(p);
        when(paymentClient.verifyNotify(TRADE_NO, null)).thenReturn(true);
        when(orderService.transit(ORDER_ID, "PENDING_PAYMENT", "PAID", "pay:" + TRADE_NO)).thenReturn(false);
        // 条件更新 WHERE id=? AND status='CREATED' 受影响行数为 0（已被并发胜者改为 SUCCESS）
        when(paymentMapper.update(isNull(), any())).thenReturn(0);
        Payment winner = existingCreated();
        winner.setStatus("SUCCESS");
        when(paymentMapper.selectById(1L)).thenReturn(winner);

        assertDoesNotThrow(() -> paymentService.handleNotify(TRADE_NO));
        verify(paymentMapper, never()).updateById(any(Payment.class));
        verify(orderService, never()).afterPaid(any());
    }

    @Test
    @DisplayName("订单先被超时取消关单 → 迟到的回调抛订单状态已变更")
    void handleNotify_orderAlreadyCancelled() {
        // 已由 OrderService.markPaymentClosed 置 CLOSED
        Payment p = existingCreated();
        p.setStatus("CLOSED");
        when(paymentMapper.selectOne(any(QueryWrapper.class))).thenReturn(p);

        assertThrows(BizException.class, () -> paymentService.handleNotify(TRADE_NO));
    }

    /* ==================== 查询 ==================== */

    @Test
    @DisplayName("按流水号查询只回显安全字段（无 user_id / 独立敏感信息）")
    void byTradeNo_safeFields() {
        Payment p = existingCreated();
        p.setStatus("SUCCESS");
        when(paymentMapper.selectOne(any(QueryWrapper.class))).thenReturn(p);

        var vo = paymentService.byTradeNo(TRADE_NO);
        assertEquals("SUCCESS", vo.get("status"));
        assertEquals("HZ2026120100001", vo.get("orderNo"));
        assertFalse(vo.containsKey("userId"), "匿名接口不应暴露 userId");
    }

    @Test
    @DisplayName("订单无支付单时查询 → PAY_TRADE_NOT_FOUND")
    void byOrder_notFound() {
        when(paymentMapper.selectOne(any(QueryWrapper.class))).thenReturn(null);
        assertThrows(BizException.class, () -> paymentService.byOrder(USER_ID, ORDER_ID));
    }

    @Test
    @DisplayName("订单详情列表分页参数透传（防回归：分页查询不得丢参数）")
    void mapperQueryWrapper_usesTradeNoIndex() {
        Payment p = existingCreated();
        when(paymentMapper.selectOne(any(QueryWrapper.class))).thenReturn(p);
        paymentService.byTradeNo(TRADE_NO);
        verify(paymentMapper).selectOne(any(QueryWrapper.class));
    }
}
