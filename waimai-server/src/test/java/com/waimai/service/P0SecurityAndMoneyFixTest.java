package com.waimai.service;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.waimai.client.PaymentClient;
import com.waimai.common.exception.BizException;
import com.waimai.common.result.ResultCode;
import com.waimai.common.util.OrderNoUtil;
import com.waimai.common.util.RateLimitUtil;
import com.waimai.controller.BidController;
import com.waimai.entity.Merchant;
import com.waimai.entity.Orders;
import com.waimai.entity.Payment;
import com.waimai.entity.WalletAccount;
import com.waimai.entity.WalletLedger;
import com.waimai.gateway.PaymentGatewayImpl;
import com.waimai.mapper.*;
import com.waimai.websocket.WsPusher;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@DisplayName("第一批 P0 止血修复单测（资金误结算/抢单竞态/支付越权/广告防刷）")
class P0SecurityAndMoneyFixTest {

    @Mock private OrdersMapper ordersMapper;
    @Mock private OrderItemMapper orderItemMapper;
    @Mock private OrderStatusLogMapper statusLogMapper;
    @Mock private MerchantMapper merchantMapper;
    @Mock private DishMapper dishMapper;
    @Mock private AddressMapper addressMapper;
    @Mock private UserMapper userMapper;
    @Mock private RiderMapper riderMapper;
    @Mock private PaymentMapper paymentMapper;
    @Mock private UserBehaviorMapper behaviorMapper;
    @Mock private ReviewMapper reviewMapper;
    @Mock private ChatSessionMapper chatSessionMapper;
    @Mock private ChatMessageMapper chatMessageMapper;
    @Mock private CartService cartService;
    @Mock private CouponService couponService;
    @Mock private UserService userService;
    @Mock private PricingService pricingService;
    @Mock private NotificationService notificationService;
    @Mock private ImService imService;
    @Mock private WsPusher wsPusher;
    @Mock private OrderNoUtil orderNoUtil;
    @Mock private PaymentClient paymentClient;
    @Mock private StringRedisTemplate redis;
    @Mock private ValueOperations<String, String> valueOps;
    @Mock private RabbitTemplate rabbitTemplate;
    @Mock private ShopTrafficService shopTrafficService;
    @Mock private SysConfigService sysConfigService;
    @Mock private WalletService mockWalletService;

    @Mock private WalletAccountMapper walletAccountMapper;
    @Mock private WalletLedgerMapper walletLedgerMapper;
    @Mock private WalletTradeMapper walletTradeMapper;
    @Mock private ObjectProvider<ImService> imServiceProvider;
    @Mock private ObjectProvider<WalletService> selfProvider;

    @Mock private BidService bidService;
    @Mock private RateLimitUtil rateLimitUtil;

    private OrderService orderService;
    private WalletService walletService;

    @BeforeEach
    void setUp() {
        orderService = new OrderService(
                ordersMapper, orderItemMapper, statusLogMapper, merchantMapper, dishMapper,
                addressMapper, userMapper, riderMapper, paymentMapper, behaviorMapper,
                reviewMapper, chatSessionMapper, chatMessageMapper, cartService, couponService,
                userService, pricingService, notificationService, imService, wsPusher,
                orderNoUtil, paymentClient, redis, rabbitTemplate, shopTrafficService, sysConfigService
        );
        ReflectionTestUtils.setField(orderService, "walletService", mockWalletService);

        walletService = new WalletService(
                walletAccountMapper, walletLedgerMapper, walletTradeMapper,
                merchantMapper, riderMapper, paymentClient, orderNoUtil,
                sysConfigService, notificationService, imServiceProvider, selfProvider
        );
    }

    @Test
    @DisplayName("P0-1: 取消未支付订单绝不调用 settleOrderIncome")
    void cancelPendingPaymentMustNotSettleIncome() {
        Orders o = new Orders();
        o.setId(901L);
        o.setOrderNo("ORD901");
        o.setUserId(10L);
        o.setMerchantId(20L);
        o.setMerchantIncome(new BigDecimal("30.00"));
        o.setStatus("PENDING_PAYMENT");

        when(ordersMapper.selectById(901L)).thenReturn(o);
        when(ordersMapper.update(isNull(), any(UpdateWrapper.class))).thenReturn(1);
        when(orderItemMapper.selectList(any(QueryWrapper.class))).thenReturn(List.of());

        orderService.cancelByUser(10L, 901L);

        verify(mockWalletService, never()).settleOrderIncome(any());
    }

    @Test
    @DisplayName("P0-1: 未送达订单退款绝不调用 settleOrderIncome")
    void refundUndeliveredMustNotSettleIncome() {
        Orders o = new Orders();
        o.setId(902L);
        o.setOrderNo("ORD902");
        o.setUserId(10L);
        o.setMerchantId(20L);
        o.setMerchantIncome(new BigDecimal("30.00"));
        o.setPayAmount(new BigDecimal("35.00"));
        o.setStatus("PAID");

        when(ordersMapper.selectById(902L)).thenReturn(o);
        when(ordersMapper.update(isNull(), any(UpdateWrapper.class))).thenReturn(1);
        when(orderItemMapper.selectList(any(QueryWrapper.class))).thenReturn(List.of());
        when(paymentMapper.selectOne(any(QueryWrapper.class))).thenReturn(null);

        orderService.refundOrder(902L, "ADMIN", "ADMIN", "测试退款", false);

        verify(mockWalletService, never()).settleOrderIncome(any());
    }

    @Test
    @DisplayName("P0-1: 正常送达时先将内存状态置为 DELIVERED 再触发钱包结算")
    void deliverSetsDeliveredStatusBeforeSettleIncome() {
        Orders o = new Orders();
        o.setId(903L);
        o.setOrderNo("ORD903");
        o.setUserId(10L);
        o.setMerchantId(20L);
        o.setRiderId(30L);
        o.setMerchantIncome(new BigDecimal("25.00"));
        o.setRiderIncome(new BigDecimal("4.00"));
        o.setStatus("DELIVERING");

        when(ordersMapper.selectById(903L)).thenReturn(o);
        when(ordersMapper.update(isNull(), any(UpdateWrapper.class))).thenReturn(1);
        when(orderItemMapper.selectList(any(QueryWrapper.class))).thenReturn(List.of());

        orderService.deliver(903L, 30L);

        ArgumentCaptor<Orders> captor = ArgumentCaptor.forClass(Orders.class);
        verify(mockWalletService, times(1)).settleOrderIncome(captor.capture());
        assertEquals("DELIVERED", captor.getValue().getStatus());
    }

    @Test
    @DisplayName("P0-1: WalletService.settleOrderIncome 拒绝非 DELIVERED 订单")
    void walletRejectsNonDeliveredOrderIncome() {
        Orders o = new Orders();
        o.setId(904L);
        o.setMerchantId(20L);
        o.setMerchantIncome(new BigDecimal("25.00"));
        o.setStatus("PENDING_PAYMENT");

        walletService.settleOrderIncome(o);

        verify(walletLedgerMapper, never()).insert(any(WalletLedger.class));
        verify(walletAccountMapper, never()).update(any(), any());
    }

    @Test
    @DisplayName("P0-7: WalletService.settleOrderIncome 撞唯一幂等键时不重复加余额")
    void walletSettleOrderIncomeIdempotentOnDuplicateKey() {
        Orders o = new Orders();
        o.setId(905L);
        o.setOrderNo("ORD905");
        o.setMerchantId(20L);
        o.setMerchantIncome(new BigDecimal("25.00"));
        o.setStatus("DELIVERED");

        Merchant m = new Merchant();
        m.setId(20L);
        m.setUserId(200L);
        when(merchantMapper.selectById(20L)).thenReturn(m);

        WalletAccount acc = new WalletAccount();
        acc.setId(500L);
        acc.setOwnerType("MERCHANT");
        acc.setOwnerId(20L);
        acc.setBalance(new BigDecimal("100.00"));
        when(walletAccountMapper.selectOne(any(QueryWrapper.class))).thenReturn(acc);
        when(walletLedgerMapper.selectCount(any(QueryWrapper.class))).thenReturn(0L);
        when(walletLedgerMapper.insert(any(WalletLedger.class)))
                .thenThrow(new DuplicateKeyException("Duplicate entry for uk_wallet_ledger_idem"));

        walletService.settleOrderIncome(o);

        verify(walletAccountMapper, never()).update(isNull(), any(UpdateWrapper.class));
    }

    @Test
    @DisplayName("P0-6: grabOrder 原子条件更新返回 0 时抛 GRAB_FAILED")
    void grabOrderThrowsWhenAtomicUpdateMisses() {
        Orders o = new Orders();
        o.setId(906L);
        o.setStatus("REFUNDED");
        when(ordersMapper.selectById(906L)).thenReturn(o);
        when(ordersMapper.update(isNull(), any(UpdateWrapper.class))).thenReturn(0);

        BizException ex = assertThrows(BizException.class, () -> orderService.grabOrder(906L, 30L));
        assertEquals(ResultCode.GRAB_FAILED, ex.getCode());
    }

    @Test
    @DisplayName("P0-3: PaymentGatewayImpl.byTradeNo 基于实体 orderId 强制校验归属，防 IDOR 越权")
    void paymentGatewayEnforcesOwnershipByEntityOrderId() {
        PaymentService paymentService = new PaymentService(paymentMapper, paymentClient, orderService);
        PaymentGatewayImpl gateway = new PaymentGatewayImpl(paymentService, orderService);

        Payment p = new Payment();
        p.setTradeNo("MOCK999");
        p.setOrderId(777L);
        p.setOrderNo("ORD777");
        p.setStatus("CREATED");
        p.setAmount(new BigDecimal("19.90"));

        Orders otherUsersOrder = new Orders();
        otherUsersOrder.setId(777L);
        otherUsersOrder.setUserId(999L);

        when(paymentMapper.selectOne(any(QueryWrapper.class))).thenReturn(p);
        when(ordersMapper.selectById(777L)).thenReturn(otherUsersOrder);

        // 其他用户查询必须抛异常拒绝
        assertThrows(BizException.class, () -> gateway.byTradeNo(100L, "MOCK999"));
        // 缺少 userId 必须拒绝
        assertThrows(BizException.class, () -> gateway.byTradeNo(null, "MOCK999"));
        // 缺少 orderId 必须拒绝
        p.setOrderId(null);
        assertThrows(BizException.class, () -> gateway.byTradeNo(999L, "MOCK999"));
        // 本人正常放行
        p.setOrderId(777L);
        Map<String, Object> vo = gateway.byTradeNo(999L, "MOCK999");
        assertEquals("MOCK999", vo.get("tradeNo"));
        assertFalse(vo.containsKey("orderId"), "safeVo 返回结构保持不变，不暴露内部 orderId");
    }

    @Test
    @DisplayName("P0-2: BidController 对同访客同计划 5 分钟重复点击与超限 IP 均不重复扣费")
    void bidControllerDedupsAndRateLimitsAdClicks() {
        BidController controller = new BidController(bidService, rateLimitUtil, redis);
        MockHttpServletRequest req = new MockHttpServletRequest();
        req.setRemoteAddr("10.0.0.5");

        // 1) IP 限流拦截 -> 不调 bidService.log
        when(rateLimitUtil.allow(eq("rl:adclick:ip:10.0.0.5"), anyInt(), eq(60))).thenReturn(false);
        controller.adClick(101L, 1, req);
        verify(bidService, never()).log(anyLong(), any(), any(), anyInt());

        // 2) 首次点击放行 -> 调用扣费
        when(rateLimitUtil.allow(eq("rl:adclick:ip:10.0.0.5"), anyInt(), eq(60))).thenReturn(true);
        when(redis.opsForValue()).thenReturn(valueOps);
        when(valueOps.setIfAbsent(eq("dedup:adclick:101:ip:10.0.0.5"), eq("1"), eq(5L), eq(TimeUnit.MINUTES)))
                .thenReturn(true, false);

        controller.adClick(101L, 1, req);
        // 3) 5 分钟内重复点击 -> 拦截不重复扣费
        controller.adClick(101L, 1, req);
        verify(bidService, times(1)).log(101L, null, 1, 1);
    }
}
