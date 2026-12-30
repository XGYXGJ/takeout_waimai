package com.waimai.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.waimai.client.AmapClient;
import com.waimai.client.PaymentClient;
import com.waimai.common.context.UserContext;
import com.waimai.common.exception.BizException;
import com.waimai.common.util.OrderNoUtil;
import com.waimai.dto.WebDTO;
import com.waimai.entity.*;
import com.waimai.mapper.*;
import com.waimai.websocket.WaimaiWsHandler;
import com.waimai.websocket.WsPusher;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.task.AsyncTaskExecutor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.WebSocketSession;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@DisplayName("深度审计 P0/P1 资金、权限与业务边界回归测试")
class DeepAuditSecurityAndMoneyFixTest {

    @Mock private HallOfferMapper hallOfferMapper;
    @Mock private HallWinnerMapper hallWinnerMapper;
    @Mock private MerchantMapper merchantMapper;
    @Mock private DishMapper dishMapper;
    @Mock private ShopTrafficEventMapper trafficMapper;
    @Mock private OrdersMapper ordersMapper;
    @Mock private SysConfigService sysConfigService;
    @Mock private WalletService walletService;
    @Mock private NotificationService notificationService;

    @Mock private WalletAccountMapper walletAccountMapper;
    @Mock private WalletLedgerMapper walletLedgerMapper;
    @Mock private WalletTradeMapper walletTradeMapper;
    @Mock private RiderMapper riderMapper;
    @Mock private OrderNoUtil orderNoUtil;
    @Mock private ObjectProvider<ImService> imServiceProvider;
    @Mock private ObjectProvider<WalletService> walletSelfProvider;

    @Mock private BidCampaignMapper bidCampaignMapper;
    @Mock private BidLogMapper bidLogMapper;

    @Mock private OrderItemMapper orderItemMapper;
    @Mock private TrackService trackService;
    @Mock private OrderService orderService;
    @Mock private WsPusher wsPusher;
    @Mock private AmapClient amapClient;
    @Mock private StringRedisTemplate redis;
    @Mock private AsyncTaskExecutor taskExecutor;

    @Mock private UserMapper userMapper;
    @Mock private RiderLocationMapper riderLocationMapper;
    @Mock private OrderStatusLogMapper orderStatusLogMapper;
    @Mock private ReviewMapper reviewMapper;
    @Mock private AddressMapper addressMapper;
    @Mock private FavoriteMapper favoriteMapper;
    @Mock private DishFavoriteMapper dishFavoriteMapper;
    @Mock private PricingService pricingService;
    @Mock private RecommendLogMapper recommendLogMapper;
    @Mock private OperationLogService operationLogService;
    @Mock private TokenBlacklistService tokenBlacklistService;

    @Mock private PaymentMapper paymentMapper;
    @Mock private PaymentClient paymentClient;
    @Mock private CouponService couponService;

    @Mock private ImSessionMapper imSessionMapper;
    @Mock private ImMessageMapper imMessageMapper;
    @Mock private ImTicketMapper imTicketMapper;
    @Mock private ObjectProvider<OrderService> orderServiceProvider;

    @AfterEach
    void tearDown() {
        UserContext.clear();
        WaimaiWsHandler.USER_SESSIONS.clear();
        WaimaiWsHandler.ORDER_SUBSCRIBERS.clear();
    }

    @Test
    @DisplayName("P0-1: 星选出价校验钱包余额，结算扣款不足时顺延给下一名商户")
    void bidHallChecksWalletBalanceAndSkipsInsufficientMerchantOnSettle() {
        BidHallService svc = new BidHallService(
                hallOfferMapper, hallWinnerMapper, merchantMapper, dishMapper,
                trafficMapper, ordersMapper, sysConfigService);
        ReflectionTestUtils.setField(svc, "walletService", walletService);
        ReflectionTestUtils.setField(svc, "notificationService", notificationService);
        ReflectionTestUtils.setField(svc, "cityBackfilled", true);

        Merchant broke = new Merchant();
        broke.setId(10L);
        broke.setUserId(100L);
        broke.setAuditStatus(1);
        broke.setAddress("广东省广州市天河区体育西路1号");

        when(sysConfigService.getDouble("bid.hall.min_amount", 50.0)).thenReturn(50.0);
        when(sysConfigService.getDouble("bid.hall.max_amount", 99999.0)).thenReturn(99999.0);
        when(merchantMapper.selectOne(any())).thenReturn(broke);
        when(walletService.getMerchantBalance(10L)).thenReturn(BigDecimal.ZERO);

        // 余额不足直接拦截出价
        assertThrows(BizException.class, () -> svc.offer(100L, 500.0));
        verify(hallOfferMapper, never()).insert(any());

        // 结算时第 1 名余额不足顺延给第 2 名
        Merchant rich = new Merchant();
        rich.setId(11L);
        rich.setUserId(101L);
        rich.setAuditStatus(1);
        rich.setAddress("广东省广州市天河区体育西路2号");

        HallOffer o1 = new HallOffer();
        o1.setMerchantId(10L);
        o1.setCity("广州市");
        o1.setAmount(new BigDecimal("500.00"));
        HallOffer o2 = new HallOffer();
        o2.setMerchantId(11L);
        o2.setCity("广州市");
        o2.setAmount(new BigDecimal("300.00"));

        when(sysConfigService.getInt("bid.hall.slots", 3)).thenReturn(1);
        when(hallOfferMapper.selectList(any())).thenReturn(List.of(o1, o2));
        when(merchantMapper.selectById(10L)).thenReturn(broke);
        when(merchantMapper.selectById(11L)).thenReturn(rich);
        when(hallWinnerMapper.selectCount(any())).thenReturn(0L);
        when(walletService.deductHallWin(10L, new BigDecimal("500.00"), "2026-W52", "广州市", 1)).thenReturn(false);
        when(walletService.deductHallWin(11L, new BigDecimal("300.00"), "2026-W52", "广州市", 1)).thenReturn(true);

        svc.settleWeek("2026-W52");

        ArgumentCaptor<HallWinner> cap = ArgumentCaptor.forClass(HallWinner.class);
        verify(hallWinnerMapper, times(2)).insert(cap.capture());
        // 第 1 名余额不足占位后立即被撤回，最终顺延由第 2 名（11L）以第 1 席位入围
        verify(hallWinnerMapper, times(1)).delete(any());
        HallWinner finalWin = cap.getAllValues().get(1);
        assertEquals(11L, finalWin.getMerchantId());
        assertEquals(1, finalWin.getRankNo());
    }

    @Test
    @DisplayName("P1-1: REFUND 整单退款工单拦截部分金额申请（引导走赔付）")
    void partialRefundTicketIsRejectedToPreventFullOrderRefundOnPartialDeduction() {
        ImService imService = new ImService(
                imSessionMapper, imMessageMapper, imTicketMapper, ordersMapper, orderItemMapper,
                merchantMapper, riderMapper, userMapper, notificationService, wsPusher,
                sysConfigService, orderServiceProvider);

        ImSession s = new ImSession();
        s.setId(1L);
        s.setUserId(20L);
        s.setOrderId(300L);
        s.setMerchantId(10L);
        s.setStatus("OPEN");
        when(imSessionMapper.selectById(1L)).thenReturn(s);
        when(imTicketMapper.selectCount(any())).thenReturn(0L);

        Orders ord = new Orders();
        ord.setId(300L);
        ord.setStatus("DELIVERED");
        ord.setPayAmount(new BigDecimal("100.00"));
        when(ordersMapper.selectById(300L)).thenReturn(ord);

        WebDTO.ImTicketReq req = new WebDTO.ImTicketReq();
        req.setType("REFUND");
        req.setAmount(new BigDecimal("10.00"));
        req.setReason("菜少了一点");

        BizException ex = assertThrows(BizException.class, () -> imService.createTicket(20L, 1L, req));
        assertTrue(ex.getMessage().contains("申请赔付"));
        verify(imTicketMapper, never()).insert(any());
    }

    @Test
    @DisplayName("P1-2 & P1-8: 补款单创建时冻结 walletPart，取消时解冻；广告扣费先加行锁再扣款")
    void refundMakeupFreezesWalletPartAndAdClickLocksAccount() {
        WalletService svc = new WalletService(
                walletAccountMapper, walletLedgerMapper, walletTradeMapper,
                merchantMapper, riderMapper, paymentClient, orderNoUtil, sysConfigService,
                notificationService, imServiceProvider, walletSelfProvider);

        Merchant m = new Merchant();
        m.setId(10L);
        m.setUserId(100L);
        when(merchantMapper.selectById(10L)).thenReturn(m);

        WalletAccount acc = new WalletAccount();
        acc.setId(5L);
        acc.setOwnerType(WalletService.OWNER_MERCHANT);
        acc.setOwnerId(10L);
        acc.setUserId(100L);
        acc.setBalance(new BigDecimal("10.00"));
        acc.setFrozenBalance(BigDecimal.ZERO);

        when(walletAccountMapper.selectOne(any())).thenReturn(acc);
        when(walletTradeMapper.selectList(any())).thenReturn(List.of());
        when(walletAccountMapper.update(isNull(), any())).thenReturn(1);
        when(orderNoUtil.next()).thenReturn("202612210001");

        Map<String, Object> tradeVo = svc.createRefundMakeupTrade(
                10L, 100L, 77L, "ORD100", new BigDecimal("50.00"), "同意退款");
        assertEquals(new BigDecimal("40.00"), tradeVo.get("amount"));
        assertEquals(new BigDecimal("10.00"), tradeVo.get("walletDeductAmount"));
        // 冻结 10 元调用过一次 accountMapper.update
        verify(walletAccountMapper, times(1)).update(isNull(), any());

        // 取消补款单时自动解冻 walletDeductAmount
        WalletTrade created = new WalletTrade();
        created.setId(88L);
        created.setTradeNo("WT202612210001");
        created.setAccountId(5L);
        created.setUserId(100L);
        created.setBizType(WalletService.BIZ_REFUND_MAKEUP);
        created.setStatus("CREATED");
        created.setAmount(new BigDecimal("40.00"));
        created.setWalletDeductAmount(new BigDecimal("10.00"));
        when(walletTradeMapper.selectOne(any())).thenReturn(created);
        when(walletTradeMapper.update(isNull(), any())).thenReturn(1);
        when(walletTradeMapper.selectById(88L)).thenReturn(created);
        when(walletAccountMapper.selectById(5L)).thenReturn(acc);

        svc.cancelTrade("WT202612210001", 100L);
        verify(walletAccountMapper, times(2)).update(isNull(), any());

        // P1-8: deductAdClick 先 lockAccount (selectOne) 再 update 写流水
        clearInvocations(walletAccountMapper, walletLedgerMapper);
        when(walletAccountMapper.selectOne(any())).thenReturn(acc);
        when(walletAccountMapper.update(isNull(), any())).thenReturn(1);

        boolean ok = svc.deductAdClick(10L, new BigDecimal("0.50"), 1L, "奶茶");
        assertTrue(ok);
        InOrder inOrder = inOrder(walletAccountMapper, walletLedgerMapper);
        inOrder.verify(walletAccountMapper, times(2)).selectOne(any()); // getOrCreate + lockAccount(FOR UPDATE)
        inOrder.verify(walletAccountMapper).update(isNull(), any());
        inOrder.verify(walletLedgerMapper).insert(any());
    }

    @Test
    @DisplayName("P1-3: 管理端强退已送达订单扣除此前售后已扣额，且 0 收入单不误扣 payAmount")
    void adminRefundDeliveredOrderRespectsMerchantIncomeAndPriorDeductions() {
        OrderService svc = new OrderService(
                ordersMapper, orderItemMapper, orderStatusLogMapper, merchantMapper, dishMapper,
                addressMapper, userMapper, riderMapper, paymentMapper, null, reviewMapper,
                null, null, null, couponService, null, pricingService, notificationService,
                null, wsPusher, orderNoUtil, paymentClient, redis, null, null, sysConfigService);
        ReflectionTestUtils.setField(svc, "walletService", walletService);

        // 场景 A: 全额券导致 merchantIncome == 0.00，但 payAmount == 0.01，不应误扣 payAmount
        Orders zeroIncomeOrder = new Orders();
        zeroIncomeOrder.setId(501L);
        zeroIncomeOrder.setOrderNo("ORD501");
        zeroIncomeOrder.setUserId(1L);
        zeroIncomeOrder.setMerchantId(10L);
        zeroIncomeOrder.setStatus("DELIVERED");
        zeroIncomeOrder.setPayAmount(new BigDecimal("0.01"));
        zeroIncomeOrder.setMerchantIncome(BigDecimal.ZERO);

        when(ordersMapper.selectById(501L)).thenReturn(zeroIncomeOrder);
        when(ordersMapper.update(isNull(), any())).thenReturn(1);
        when(paymentMapper.selectOne(any())).thenReturn(null);
        when(walletService.sumRefundDeductedForOrder(10L, "ORD501")).thenReturn(BigDecimal.ZERO);

        svc.refundOrder(501L, "admin:1", "ADMIN", "强制退款", true);
        verify(walletService, never()).deductMerchantRefundAllowNegative(any(), any(), any(), any(), any(), any());
        verify(walletService, never()).deductMerchantRefundAllowNegative(any(), any(), any(), any(), any());

        // 场景 B: merchantIncome = 85.00，但此前售后工单已扣 30.00，管理员强退只补扣剩余 55.00
        Orders partialOrder = new Orders();
        partialOrder.setId(502L);
        partialOrder.setOrderNo("ORD502");
        partialOrder.setUserId(1L);
        partialOrder.setMerchantId(10L);
        partialOrder.setStatus("DELIVERED");
        partialOrder.setPayAmount(new BigDecimal("100.00"));
        partialOrder.setMerchantIncome(new BigDecimal("85.00"));

        when(ordersMapper.selectById(502L)).thenReturn(partialOrder);
        when(walletService.sumRefundDeductedForOrder(10L, "ORD502")).thenReturn(new BigDecimal("30.00"));

        svc.refundOrder(502L, "admin:1", "ADMIN", "强制退款", true);
        verify(walletService, times(1)).deductMerchantRefundAllowNegative(
                eq(10L), eq(new BigDecimal("55.00")), eq(new BigDecimal("85.00")), eq(502L), eq("ORD502"), anyString());
    }

    @Test
    @DisplayName("P1-4: 打烊或未过审商家的 CPC 广告点击不扣费也不记账")
    void adClickSkipsClosedOrUnapprovedMerchant() {
        BidService bidService = new BidService(
                bidCampaignMapper, bidLogMapper, merchantMapper, null, pricingService, sysConfigService);
        ReflectionTestUtils.setField(bidService, "walletService", walletService);

        BidCampaign camp = new BidCampaign();
        camp.setId(9L);
        camp.setMerchantId(10L);
        camp.setStatus(1);
        camp.setStartDate(LocalDate.now().minusDays(1));
        camp.setEndDate(LocalDate.now().plusDays(1));
        when(bidCampaignMapper.selectById(9L)).thenReturn(camp);

        Merchant closed = new Merchant();
        closed.setId(10L);
        closed.setAuditStatus(1);
        closed.setOpenStatus(0);
        when(merchantMapper.selectById(10L)).thenReturn(closed);

        bidService.log(9L, 1L, 1, 1);
        verify(bidCampaignMapper, never()).update(any(), any());
        verify(walletService, never()).deductAdClick(any(), any(), any(), any());
        verify(bidLogMapper, never()).insert(any());
    }

    @Test
    @DisplayName("P1-5 & P1-6: 骑手坐标校验、最大在途单数上限、取餐前校验状态防轨迹污染")
    void riderLocationValidationInFlightCapAndPickupStateGuard() {
        RiderService svc = new RiderService(
                riderMapper, ordersMapper, orderItemMapper, merchantMapper,
                trackService, orderService, wsPusher, amapClient, redis, new ObjectMapper(), taskExecutor);

        // 非法坐标直接拒绝
        assertThrows(BizException.class, () -> svc.reportLocation(1L, Double.NaN, 23.1, null));
        assertThrows(BizException.class, () -> svc.reportLocation(1L, 0.0, 0.0, null));
        verify(trackService, never()).report(any(), anyDouble(), anyDouble(), any());

        // 达到在途单上限禁止抢单
        Rider r = new Rider();
        r.setId(7L);
        r.setUserId(1L);
        r.setAuditStatus(1);
        r.setWorkStatus(RiderService.WORK_BUSY);
        when(riderMapper.selectOne(any())).thenReturn(r);
        when(ordersMapper.selectCount(any())).thenReturn((long) RiderService.DEFAULT_MAX_IN_FLIGHT_ORDERS);

        assertThrows(BizException.class, () -> svc.grab(1L, 999L));
        verify(orderService, never()).grabOrder(any(), any());

        // pickup 订单已不是 WAITING_PICKUP 时直接拒绝且不污染轨迹归档
        Orders delivering = new Orders();
        delivering.setId(888L);
        delivering.setRiderId(7L);
        delivering.setStatus("DELIVERING");
        when(ordersMapper.selectById(888L)).thenReturn(delivering);

        assertThrows(BizException.class, () -> svc.pickup(1L, 888L));
        verify(trackService, never()).archive(any(), any());
        verify(orderService, never()).pickup(any(), any());
    }

    @Test
    @DisplayName("P1-7: 匿名埋点强制加 anon: 前缀防伪造 u:，且过滤不存在商家")
    void trafficTrackPrefixesAnonymousVisitorAndDropsUnknownMerchant() {
        ShopTrafficService svc = new ShopTrafficService(
                trafficMapper, merchantMapper, dishMapper, ordersMapper,
                orderItemMapper, bidCampaignMapper, bidLogMapper, hallOfferMapper);

        Merchant valid = new Merchant();
        valid.setId(10L);
        when(merchantMapper.selectBatchIds(any())).thenReturn(List.of(valid));

        WebDTO.TrafficEventItem e1 = new WebDTO.TrafficEventItem();
        e1.setMerchantId(10L);
        e1.setEventType("ENTER");
        e1.setSource("STAR_HALL");
        WebDTO.TrafficEventItem e2 = new WebDTO.TrafficEventItem();
        e2.setMerchantId(99999L);
        e2.setEventType("ENTER");
        e2.setSource("STAR_HALL");

        WebDTO.TrafficTrackReq req = new WebDTO.TrafficTrackReq();
        req.setVisitorKey("u:1"); // 试图伪造已登录用户
        req.setEvents(List.of(e1, e2));

        svc.track(null, "1.2.3.4", req);

        ArgumentCaptor<ShopTrafficEvent> cap = ArgumentCaptor.forClass(ShopTrafficEvent.class);
        verify(trafficMapper, times(1)).insert(cap.capture());
        assertEquals(10L, cap.getValue().getMerchantId());
        assertEquals("anon:u:1", cap.getValue().getVisitorKey());
    }

    @Test
    @DisplayName("P1-9: 封禁用户校验状态枚举、防封禁管理员、并主动踢出在线 WebSocket 会话")
    void banUserValidatesInputBlocksAdminAndKicksWebSocket() throws Exception {
        AdminService adminService = new AdminService(
                userMapper, merchantMapper, riderMapper, riderLocationMapper,
                ordersMapper, orderItemMapper, orderStatusLogMapper, reviewMapper,
                bidCampaignMapper, addressMapper, favoriteMapper, dishFavoriteMapper,
                dishMapper, trafficMapper, orderService, pricingService,
                recommendLogMapper, operationLogService, tokenBlacklistService);

        // 非法状态值拦截
        assertThrows(BizException.class, () -> adminService.changeUserStatus(2L, 9));

        // 禁止封禁管理员账号
        User admin = new User();
        admin.setId(1L);
        admin.setRole("ADMIN");
        admin.setStatus(1);
        when(userMapper.selectById(1L)).thenReturn(admin);
        UserContext.set(1L, "ADMIN");
        assertThrows(BizException.class, () -> adminService.changeUserStatus(1L, 0));

        // 封禁普通用户时零延迟吊销 Token、下发 FORCE_LOGOUT 帧并踢出在线 WS
        User normal = new User();
        normal.setId(2L);
        normal.setRole("RIDER");
        normal.setStatus(1);
        when(userMapper.selectById(2L)).thenReturn(normal);

        WebSocketSession wsSession = mock(WebSocketSession.class);
        when(wsSession.isOpen()).thenReturn(true);
        WaimaiWsHandler.registerSession(2L, wsSession);

        adminService.changeUserStatus(2L, 0);

        verify(tokenBlacklistService, times(1)).revokeUserImmediately(2L);
        verify(riderMapper, times(1)).update(isNull(), any());
        ArgumentCaptor<org.springframework.web.socket.TextMessage> msgCap =
                ArgumentCaptor.forClass(org.springframework.web.socket.TextMessage.class);
        verify(wsSession, times(1)).sendMessage(msgCap.capture());
        assertTrue(msgCap.getValue().getPayload().contains("FORCE_LOGOUT"));
        verify(wsSession, times(1)).close(any(CloseStatus.class));
        assertFalse(WaimaiWsHandler.isUserOnline(2L));
    }

    @Test
    @DisplayName("补款回调流水口径: 冻结10元+扫码补缴40元+退款50元，两条流水前后余额严格满足 before±amount==after")
    void refundMakeupLedgerBalanceMatchesFrozenAndRechargeAmounts() {
        WalletService svc = new WalletService(
                walletAccountMapper, walletLedgerMapper, walletTradeMapper,
                merchantMapper, riderMapper, paymentClient, orderNoUtil, sysConfigService,
                notificationService, imServiceProvider, walletSelfProvider);

        ImService imSvc = mock(ImService.class);
        when(imServiceProvider.getObject()).thenReturn(imSvc);
        when(imSvc.lockAndCheckTicketRefundable(77L)).thenReturn(true);

        WalletTrade trade = new WalletTrade();
        trade.setId(901L);
        trade.setTradeNo("WT202612219001");
        trade.setAccountId(5L);
        trade.setOwnerType(WalletService.OWNER_MERCHANT);
        trade.setOwnerId(10L);
        trade.setUserId(100L);
        trade.setBizType(WalletService.BIZ_REFUND_MAKEUP);
        trade.setStatus("CREATED");
        trade.setAmount(new BigDecimal("40.00"));
        trade.setActualAmount(new BigDecimal("50.00"));
        trade.setWalletDeductAmount(new BigDecimal("10.00"));
        trade.setRefId(77L);
        trade.setRefNo("ORD777");
        trade.setExtraNote("同意退款");

        // 创建补款单后，原 10 元已转入 frozen_balance，可用 balance=0
        WalletAccount acc = new WalletAccount();
        acc.setId(5L);
        acc.setOwnerType(WalletService.OWNER_MERCHANT);
        acc.setOwnerId(10L);
        acc.setUserId(100L);
        acc.setBalance(BigDecimal.ZERO);
        acc.setFrozenBalance(new BigDecimal("10.00"));

        when(imSvc.lockOrderAndCheckTicketRefundCap(77L, new BigDecimal("50.00"))).thenReturn(true);
        when(walletTradeMapper.selectOne(any())).thenReturn(trade);
        when(paymentClient.verifyNotify("WT202612219001", null)).thenReturn(true);
        when(walletTradeMapper.update(isNull(), any())).thenReturn(1);
        when(walletAccountMapper.selectOne(any())).thenReturn(acc);
        when(walletAccountMapper.update(isNull(), any())).thenReturn(1);

        svc.handleNotify("WT202612219001");

        ArgumentCaptor<WalletLedger> cap = ArgumentCaptor.forClass(WalletLedger.class);
        verify(walletLedgerMapper, times(2)).insert(cap.capture());
        List<WalletLedger> ledgers = cap.getAllValues();

        WalletLedger recharge = ledgers.get(0);
        assertEquals("RECHARGE", recharge.getBizType());
        assertEquals(0, new BigDecimal("40.00").compareTo(recharge.getAmount()));
        assertEquals(0, new BigDecimal("10.00").compareTo(recharge.getBalanceBefore()));
        assertEquals(0, new BigDecimal("50.00").compareTo(recharge.getBalanceAfter()));

        WalletLedger deduct = ledgers.get(1);
        assertEquals("REFUND_DEDUCT", deduct.getBizType());
        assertEquals(0, new BigDecimal("50.00").compareTo(deduct.getAmount()));
        assertEquals(0, new BigDecimal("50.00").compareTo(deduct.getBalanceBefore()));
        assertEquals(0, BigDecimal.ZERO.compareTo(deduct.getBalanceAfter()));
    }

    @Test
    @DisplayName("审核驳回闭环: auditMerchant 与 auditRider 驳回后下线业务状态、吊销 Token 并下发 FORCE_LOGOUT 断开 WS")
    void auditRejectForcesOfflineRevokesTokenAndKicksWebSocket() throws Exception {
        AdminService adminService = new AdminService(
                userMapper, merchantMapper, riderMapper, riderLocationMapper,
                ordersMapper, orderItemMapper, orderStatusLogMapper, reviewMapper,
                bidCampaignMapper, addressMapper, favoriteMapper, dishFavoriteMapper,
                dishMapper, trafficMapper, orderService, pricingService,
                recommendLogMapper, operationLogService, tokenBlacklistService);

        // 1) 驳回已过审且营业中的商家
        Merchant m = new Merchant();
        m.setId(21L);
        m.setUserId(201L);
        m.setAuditStatus(1);
        m.setOpenStatus(1);
        when(merchantMapper.selectById(21L)).thenReturn(m);
        WebSocketSession mWs = mock(WebSocketSession.class);
        when(mWs.isOpen()).thenReturn(true);
        WaimaiWsHandler.registerSession(201L, mWs);

        adminService.auditMerchant(21L, false, "违规");

        assertEquals(2, m.getAuditStatus());
        assertEquals(0, m.getOpenStatus());
        verify(merchantMapper, times(1)).updateById(m);
        verify(tokenBlacklistService, times(1)).revokeUserImmediately(201L);
        ArgumentCaptor<org.springframework.web.socket.TextMessage> mMsg =
                ArgumentCaptor.forClass(org.springframework.web.socket.TextMessage.class);
        verify(mWs, times(1)).sendMessage(mMsg.capture());
        assertTrue(mMsg.getValue().getPayload().contains("FORCE_LOGOUT"));
        verify(mWs, times(1)).close(any(CloseStatus.class));
        assertFalse(WaimaiWsHandler.isUserOnline(201L));

        // 2) 驳回已过审且在线的骑手
        Rider r = new Rider();
        r.setId(31L);
        r.setUserId(301L);
        r.setAuditStatus(1);
        r.setWorkStatus(1);
        when(riderMapper.selectById(31L)).thenReturn(r);
        WebSocketSession rWs = mock(WebSocketSession.class);
        when(rWs.isOpen()).thenReturn(true);
        WaimaiWsHandler.registerSession(301L, rWs);

        adminService.auditRider(31L, false);

        assertEquals(2, r.getAuditStatus());
        assertEquals(0, r.getWorkStatus());
        verify(riderMapper, times(1)).updateById(r);
        verify(tokenBlacklistService, times(1)).revokeUserImmediately(301L);
        ArgumentCaptor<org.springframework.web.socket.TextMessage> rMsg =
                ArgumentCaptor.forClass(org.springframework.web.socket.TextMessage.class);
        verify(rWs, times(1)).sendMessage(rMsg.capture());
        assertTrue(rMsg.getValue().getPayload().contains("FORCE_LOGOUT"));
        verify(rWs, times(1)).close(any(CloseStatus.class));
        assertFalse(WaimaiWsHandler.isUserOnline(301L));
    }

    @Test
    @DisplayName("WS多连接共存: 同账号多标签不互踢、广播送达全部活跃连接、单连接断开不误清订阅、kickUser全端踢出")
    void wsMultiSessionCoexistsBroadcastsAndKicksAllSessions() throws Exception {
        WaimaiWsHandler handler = new WaimaiWsHandler(trackService, orderService, wsPusher);
        WsPusher realPusher = new WsPusher();

        WebSocketSession s1 = mock(WebSocketSession.class);
        WebSocketSession s2 = mock(WebSocketSession.class);
        when(s1.getAttributes()).thenReturn(Map.of("userId", 501L, "role", "USER"));
        when(s2.getAttributes()).thenReturn(Map.of("userId", 501L, "role", "USER"));
        when(s1.isOpen()).thenReturn(true);
        when(s2.isOpen()).thenReturn(true);

        // 1) 同账号连上两条连接，彼此不互踢
        handler.afterConnectionEstablished(s1);
        handler.afterConnectionEstablished(s2);
        verify(s1, never()).close(any());
        verify(s2, never()).close(any());
        assertTrue(WaimaiWsHandler.isUserOnline(501L));
        assertEquals(2, WaimaiWsHandler.USER_SESSIONS.get(501L).size());

        // 2) WsPusher 广播推送同时送达两条连接
        realPusher.pushNotification(501L, "测试标题", "测试内容");
        verify(s1, times(1)).sendMessage(any(org.springframework.web.socket.TextMessage.class));
        verify(s2, times(1)).sendMessage(any(org.springframework.web.socket.TextMessage.class));

        // 3) 仅断开 s1 时 s2 仍在线，且订单订阅不被误清
        WaimaiWsHandler.ORDER_SUBSCRIBERS.computeIfAbsent(8001L, k -> java.util.concurrent.ConcurrentHashMap.newKeySet()).add(501L);
        handler.afterConnectionClosed(s1, CloseStatus.NORMAL);
        assertTrue(WaimaiWsHandler.isUserOnline(501L));
        assertTrue(WaimaiWsHandler.ORDER_SUBSCRIBERS.get(8001L).contains(501L));
        verify(wsPusher, never()).unwatchAll(501L);

        // 4) 重新建立 s3 后执行 kickUser，全部活跃连接收到 FORCE_LOGOUT 并被关闭，订阅清空
        WebSocketSession s3 = mock(WebSocketSession.class);
        when(s3.getAttributes()).thenReturn(Map.of("userId", 501L, "role", "USER"));
        when(s3.isOpen()).thenReturn(true);
        handler.afterConnectionEstablished(s3);
        clearInvocations(s2, s3);

        WaimaiWsHandler.kickUser(501L, "账号已被管理员封禁");
        verify(s2, times(1)).sendMessage(any(org.springframework.web.socket.TextMessage.class));
        verify(s3, times(1)).sendMessage(any(org.springframework.web.socket.TextMessage.class));
        verify(s2, times(1)).close(any(CloseStatus.class));
        verify(s3, times(1)).close(any(CloseStatus.class));
        assertFalse(WaimaiWsHandler.isUserOnline(501L));
        assertNull(WaimaiWsHandler.ORDER_SUBSCRIBERS.get(8001L));
        verify(wsPusher, times(1)).unwatchAll(501L);
    }

    @Test
    @DisplayName("备餐与抢单解耦: ACCEPTED 订单被骑手抢单后保持 ACCEPTED 仅绑 riderId，商家点 ready 正常进 WAITING_PICKUP 并推送骑手")
    void grabOrderDecouplesMerchantPrepAndReadyNotifiesRider() {
        OrderService svc = new OrderService(
                ordersMapper, orderItemMapper, orderStatusLogMapper, merchantMapper, dishMapper,
                addressMapper, userMapper, riderMapper, paymentMapper, null, reviewMapper,
                null, null, null, couponService, null, pricingService, notificationService,
                null, wsPusher, orderNoUtil, paymentClient, redis, null, null, sysConfigService);

        Orders accepted = new Orders();
        accepted.setId(901L);
        accepted.setOrderNo("ORD901");
        accepted.setUserId(1001L);
        accepted.setMerchantId(10L);
        accepted.setStatus("ACCEPTED");
        when(ordersMapper.selectById(901L)).thenReturn(accepted);
        when(ordersMapper.update(isNull(), any())).thenReturn(1);

        // 1) 骑手抢单：保持 ACCEPTED 不虚报 WAITING_PICKUP
        svc.grabOrder(901L, 77L);
        verify(wsPusher, times(1)).pushOrderStatus(1001L, 901L, "ORD901", "ACCEPTED", "ACCEPTED");
        verify(notificationService, times(1)).notify(eq(1001L), eq("ORDER_STATUS"), eq("骑手已接单"), anyString());

        // 2) 商家随后点「备餐完成」：正常 ACCEPTED -> WAITING_PICKUP，并通知顾客与已抢单骑手
        Merchant m = new Merchant();
        m.setId(10L);
        m.setUserId(2001L);
        when(merchantMapper.selectOne(any())).thenReturn(m);
        accepted.setRiderId(77L);
        Rider r = new Rider();
        r.setId(77L);
        r.setUserId(3001L);
        when(riderMapper.selectById(77L)).thenReturn(r);

        svc.ready(2001L, 901L);
        verify(wsPusher, times(1)).pushOrderStatus(1001L, 901L, "ORD901", "ACCEPTED", "WAITING_PICKUP");
        verify(wsPusher, times(1)).pushOrderStatus(3001L, 901L, "ORD901", "ACCEPTED", "WAITING_PICKUP");
    }

    @Test
    @DisplayName("取餐兜底自动出餐: ACCEPTED 订单已绑骑手且商家未点 ready 时，骑手 pickup 原子推进至 DELIVERING 并记 pickupTime")
    void pickupAllowsAcceptedAutoReadyFallbackAndWritesPickupTime() {
        OrderService svc = new OrderService(
                ordersMapper, orderItemMapper, orderStatusLogMapper, merchantMapper, dishMapper,
                addressMapper, userMapper, riderMapper, paymentMapper, null, reviewMapper,
                null, null, null, couponService, null, pricingService, notificationService,
                null, wsPusher, orderNoUtil, paymentClient, redis, null, null, sysConfigService);

        Orders acceptedWithRider = new Orders();
        acceptedWithRider.setId(902L);
        acceptedWithRider.setOrderNo("ORD902");
        acceptedWithRider.setUserId(1002L);
        acceptedWithRider.setMerchantId(10L);
        acceptedWithRider.setRiderId(77L);
        acceptedWithRider.setStatus("ACCEPTED");
        when(ordersMapper.selectById(902L)).thenReturn(acceptedWithRider);
        when(ordersMapper.update(isNull(), any())).thenReturn(1);

        svc.pickup(902L, 77L);

        ArgumentCaptor<com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper<Orders>> uwCap =
                ArgumentCaptor.forClass(com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper.class);
        verify(ordersMapper, times(1)).update(isNull(), uwCap.capture());
        String setSql = uwCap.getValue().getSqlSet();
        assertTrue(setSql.contains("status") && setSql.contains("pickup_time"));
        verify(orderStatusLogMapper, times(2)).insert(any());
        verify(wsPusher, times(1)).pushOrderStatus(1002L, 902L, "ORD902", "ACCEPTED", "DELIVERING");
    }

    @Test
    @DisplayName("P1-3: COMPENSATE 赔付工单受订单累计退赔上限约束，防止超额扣减商家钱包")
    void compensateTicketRespectsCumulativeRefundCap() {
        ImService imService = new ImService(
                imSessionMapper, imMessageMapper, imTicketMapper, ordersMapper, orderItemMapper,
                merchantMapper, riderMapper, userMapper, notificationService, wsPusher,
                sysConfigService, orderServiceProvider);
        ReflectionTestUtils.setField(imService, "walletService", walletService);

        Merchant m = new Merchant();
        m.setId(10L);
        m.setUserId(20L);
        when(merchantMapper.selectOne(any())).thenReturn(m);

        ImTicket ticket = new ImTicket();
        ticket.setId(601L);
        ticket.setOrderId(701L);
        ticket.setMerchantId(10L);
        ticket.setType("COMPENSATE");
        ticket.setAmount(new BigDecimal("40.00"));
        ticket.setStatus("PENDING");
        when(imTicketMapper.selectOne(any())).thenReturn(ticket);

        Orders ord = new Orders();
        ord.setId(701L);
        ord.setOrderNo("ORD701");
        ord.setStatus("DELIVERED");
        ord.setPayAmount(new BigDecimal("100.00"));
        ord.setMerchantIncome(new BigDecimal("85.00"));
        when(ordersMapper.selectById(701L)).thenReturn(ord);
        // 历史已退赔 60 元，剩余可赔付上限仅 25 元，本次请求 40 元应被拦截
        when(walletService.sumRefundDeductedForOrder(10L, "ORD701")).thenReturn(new BigDecimal("60.00"));

        com.waimai.dto.WebDTO.ImTicketHandleReq req = new com.waimai.dto.WebDTO.ImTicketHandleReq();
        req.setAction("APPROVED");
        req.setReply("同意赔付");

        BizException ex = assertThrows(BizException.class, () -> imService.handleTicket(20L, 601L, req));
        assertTrue(ex.getMessage().contains("累计退赔金额不能超过上限"));
        verify(walletService, never()).tryDeductMerchantRefund(any(), any(), any(), any(), any());
    }

    @Test
    @DisplayName("P1-5: 在途订单退款后自动重算骑手 work_status 为空闲(1)并推送取消通知")
    void refundInFlightOrderResetsRiderWorkStatusAndNotifiesRider() {
        OrderService svc = new OrderService(
                ordersMapper, orderItemMapper, orderStatusLogMapper, merchantMapper, dishMapper,
                addressMapper, userMapper, riderMapper, paymentMapper, null, reviewMapper,
                null, null, null, couponService, null, pricingService, notificationService,
                null, wsPusher, orderNoUtil, paymentClient, redis, null, null, sysConfigService);

        Orders delivering = new Orders();
        delivering.setId(910L);
        delivering.setOrderNo("ORD910");
        delivering.setUserId(1010L);
        delivering.setMerchantId(10L);
        delivering.setRiderId(88L);
        delivering.setPayAmount(new BigDecimal("32.00"));
        delivering.setStatus("DELIVERING");
        when(ordersMapper.selectById(910L)).thenReturn(delivering);
        when(ordersMapper.update(isNull(), any())).thenReturn(1);
        when(orderItemMapper.selectList(any())).thenReturn(List.of());
        when(paymentMapper.selectOne(any())).thenReturn(null);

        Rider busyRider = new Rider();
        busyRider.setId(88L);
        busyRider.setUserId(3088L);
        busyRider.setWorkStatus(2); // WORK_BUSY
        when(riderMapper.selectById(88L)).thenReturn(busyRider);
        when(ordersMapper.selectCount(any())).thenReturn(0L);

        svc.refundOrder(910L, "admin:1", "ADMIN", "异常取消", true);

        ArgumentCaptor<Rider> riderCap = ArgumentCaptor.forClass(Rider.class);
        verify(riderMapper, times(1)).updateById(riderCap.capture());
        assertEquals(1, riderCap.getValue().getWorkStatus());
        verify(wsPusher, times(1)).pushOrderStatus(3088L, 910L, "ORD910", "DELIVERING", "REFUNDED");
        verify(notificationService, times(1)).notify(eq(3088L), eq("ORDER_STATUS"), eq("配送订单已退款取消"), anyString());
    }

    @Test
    @DisplayName("P1-8: cancelOnTimeout 对照动态 sys_config 复核，未达最新超时阈值时忽略提前到达的 MQ 死信")
    void cancelOnTimeoutRespectsDynamicSysConfigPayTimeout() {
        OrderService svc = new OrderService(
                ordersMapper, orderItemMapper, orderStatusLogMapper, merchantMapper, dishMapper,
                addressMapper, userMapper, riderMapper, paymentMapper, null, reviewMapper,
                null, null, null, couponService, null, pricingService, notificationService,
                null, wsPusher, orderNoUtil, paymentClient, redis, null, null, sysConfigService);

        Orders recent = new Orders();
        recent.setId(920L);
        recent.setOrderNo("ORD920");
        recent.setUserId(1020L);
        recent.setStatus("PENDING_PAYMENT");
        // 下单仅 16 分钟，管理员把超时配置调大到了 30 分钟
        recent.setCreatedAt(java.time.LocalDateTime.now().minusMinutes(16));
        when(ordersMapper.selectById(920L)).thenReturn(recent);
        when(sysConfigService.getInt(eq("order.pay_timeout_minutes"), anyInt())).thenReturn(30);

        svc.cancelOnTimeout(920L);

        verify(ordersMapper, never()).update(isNull(), any());
        verify(wsPusher, never()).pushOrderStatus(any(), any(), any(), any(), any());
    }

    @Test
    @DisplayName("P2 避坑验证: TrackService.archive 在 pickupTime 已写入后仍按 acceptTime 保留取餐前轨迹")
    void trackArchivePreservesPrePickupPointsAfterPickupTimeWritten() {
        com.waimai.mapper.RiderLocationMapper locMapper = mock(com.waimai.mapper.RiderLocationMapper.class);
        org.springframework.data.redis.core.ZSetOperations<String, String> zsetOps = mock(org.springframework.data.redis.core.ZSetOperations.class);
        when(redis.opsForZSet()).thenReturn(zsetOps);

        TrackService trackSvc = new TrackService(redis, riderMapper, locMapper, ordersMapper, wsPusher);
        java.time.LocalDateTime acceptAt = java.time.LocalDateTime.now().minusMinutes(10);
        java.time.LocalDateTime pickupAt = java.time.LocalDateTime.now();
        Orders order = new Orders();
        order.setId(930L);
        order.setAcceptTime(acceptAt);
        order.setPickupTime(pickupAt);
        when(ordersMapper.selectById(930L)).thenReturn(order);
        when(locMapper.selectOne(any())).thenReturn(null);

        // 取餐前 3 分钟上报的轨迹点（位于 acceptTime 与 pickupTime 之间）
        long prePickupMs = pickupAt.minusMinutes(3).atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli();
        org.springframework.data.redis.core.ZSetOperations.TypedTuple<String> pt =
                new org.springframework.data.redis.core.DefaultTypedTuple<>("113.3100,23.1200", (double) prePickupMs);
        when(zsetOps.rangeWithScores("rider:track:55", 0, -1)).thenReturn(java.util.Set.of(pt));

        int archived = trackSvc.archive(55L, 930L);
        assertEquals(1, archived);
        verify(locMapper, times(1)).insert(any(com.waimai.entity.RiderLocation.class));
    }

    @Test
    @DisplayName("平台日志: PlatformLogService 写入时自动富化操作人昵称手机号与店铺名称，并支持过滤查询")
    void platformLogEnrichesActorAndMerchantName() {
        com.waimai.mapper.PlatformLogMapper logMapper = mock(com.waimai.mapper.PlatformLogMapper.class);
        com.waimai.mapper.ShopTrafficEventMapper trafficMapper = mock(com.waimai.mapper.ShopTrafficEventMapper.class);
        com.waimai.mapper.UserBehaviorMapper behaviorMapper = mock(com.waimai.mapper.UserBehaviorMapper.class);
        com.waimai.mapper.OperationLogMapper opLogMapper = mock(com.waimai.mapper.OperationLogMapper.class);

        User u = new User();
        u.setId(101L);
        u.setNickname("张伟");
        u.setPhone("13800000001");
        u.setRole("USER");
        when(userMapper.selectById(101L)).thenReturn(u);

        Merchant m = new Merchant();
        m.setId(2003L);
        m.setShopName("张记小厨");
        when(merchantMapper.selectById(2003L)).thenReturn(m);

        PlatformLogService svc = new PlatformLogService(
                logMapper, userMapper, merchantMapper, dishMapper,
                trafficMapper, behaviorMapper, opLogMapper);
        svc.saveEnriched(101L, "USER", "BROWSE", "VIEW_MERCHANT",
                "点击查看店铺 #2003", "GET", "/api/merchant/2003",
                "MERCHANT", "2003", 200, 12L, "127.0.0.1");

        ArgumentCaptor<com.waimai.entity.PlatformLog> cap = ArgumentCaptor.forClass(com.waimai.entity.PlatformLog.class);
        verify(logMapper, times(1)).insert(cap.capture());
        com.waimai.entity.PlatformLog saved = cap.getValue();
        assertEquals("张伟 (138****0001)", saved.getActorName());
        assertEquals("USER", saved.getActorRole());
        assertEquals("点击查看店铺 「张记小厨」", saved.getSummary());
    }

    @Test
    @DisplayName("平台日志拦截器: 准确记录业务异常失败、登录真实操作人，并屏蔽 /api/traffic/track 曝光刷屏")
    void platformLogInterceptorCapturesBizErrorLoginActorAndSkipsTrafficSpam() {
        PlatformLogService logSvc = mock(PlatformLogService.class);
        com.waimai.interceptor.PlatformLogInterceptor interceptor =
                new com.waimai.interceptor.PlatformLogInterceptor(logSvc);

        // 1) /api/traffic/track 不应被拦截器兜底刷屏（已由 TrafficController 按非曝光事件精准记录）
        org.springframework.mock.web.MockHttpServletRequest trackReq =
                new org.springframework.mock.web.MockHttpServletRequest("POST", "/api/traffic/track");
        org.springframework.mock.web.MockHttpServletResponse trackResp =
                new org.springframework.mock.web.MockHttpServletResponse();
        interceptor.preHandle(trackReq, trackResp, new Object());
        interceptor.afterCompletion(trackReq, trackResp, new Object(), null);
        verify(logSvc, never()).recordAsync(any(), any(), any(), any(), any(), any(), eq("/api/traffic/track"),
                any(), any(), anyInt(), anyLong(), any());

        // 2) /api/auth/login 成功时从请求属性取到真实登录人，不再记为匿名访客
        org.springframework.mock.web.MockHttpServletRequest loginReq =
                new org.springframework.mock.web.MockHttpServletRequest("POST", "/api/auth/login");
        loginReq.setRemoteAddr("127.0.0.1");
        loginReq.setAttribute("_wm_plog_user_id", 1L);
        loginReq.setAttribute("_wm_plog_user_role", "ADMIN");
        org.springframework.mock.web.MockHttpServletResponse loginResp =
                new org.springframework.mock.web.MockHttpServletResponse();
        interceptor.preHandle(loginReq, loginResp, new Object());
        interceptor.afterCompletion(loginReq, loginResp, new Object(), null);
        verify(logSvc, times(1)).recordAsync(eq(1L), eq("ADMIN"), eq("AUTH"), eq("LOGIN"),
                eq("登录系统"), eq("POST"), eq("/api/auth/login"), eq("AUTH"), isNull(), eq(200), anyLong(), eq("127.0.0.1"));

        // 3) BizException（HTTP 200 + _wm_plog_biz_error）应被记为失败并附带原因
        org.springframework.mock.web.MockHttpServletRequest failReq =
                new org.springframework.mock.web.MockHttpServletRequest("POST", "/api/order/88/accept");
        failReq.setRemoteAddr("127.0.0.1");
        failReq.setAttribute("_wm_plog_biz_error", 40001);
        failReq.setAttribute("_wm_plog_biz_msg", "订单状态已变更");
        org.springframework.mock.web.MockHttpServletResponse failResp =
                new org.springframework.mock.web.MockHttpServletResponse();
        interceptor.preHandle(failReq, failResp, new Object());
        interceptor.afterCompletion(failReq, failResp, new Object(), null);
        verify(logSvc, times(1)).recordAsync(isNull(), isNull(), eq("ORDER"), eq("MERCHANT_ACCEPT"),
                eq("商户接单 #88（失败：订单状态已变更）"), eq("POST"), eq("/api/order/88/accept"),
                eq("ORDER"), eq("88"), eq(40001), anyLong(), eq("127.0.0.1"));

        // 4) 菜品详情 / CPC 推广计划 / 菜品分类 / 清空 AI 历史均应精确匹配对应业务模块
        org.springframework.mock.web.MockHttpServletRequest dishReq =
                new org.springframework.mock.web.MockHttpServletRequest("GET", "/api/merchant/dish/5061");
        dishReq.setRemoteAddr("127.0.0.1");
        interceptor.preHandle(dishReq, new org.springframework.mock.web.MockHttpServletResponse(), new Object());
        interceptor.afterCompletion(dishReq, new org.springframework.mock.web.MockHttpServletResponse(), new Object(), null);
        verify(logSvc, times(1)).recordAsync(isNull(), isNull(), eq("BROWSE"), eq("VIEW_DISH"),
                eq("点击查看菜品 #5061"), eq("GET"), eq("/api/merchant/dish/5061"),
                eq("DISH"), eq("5061"), eq(200), anyLong(), eq("127.0.0.1"));

        org.springframework.mock.web.MockHttpServletRequest campReq =
                new org.springframework.mock.web.MockHttpServletRequest("POST", "/api/merchant/campaign");
        campReq.setRemoteAddr("127.0.0.1");
        interceptor.preHandle(campReq, new org.springframework.mock.web.MockHttpServletResponse(), new Object());
        interceptor.afterCompletion(campReq, new org.springframework.mock.web.MockHttpServletResponse(), new Object(), null);
        verify(logSvc, times(1)).recordAsync(isNull(), isNull(), eq("MARKETING"), eq("CPC_BID"),
                eq("商户创建/调整搜索 CPC 推广计划"), eq("POST"), eq("/api/merchant/campaign"),
                eq("BID_CAMPAIGN"), isNull(), eq(200), anyLong(), eq("127.0.0.1"));

        org.springframework.mock.web.MockHttpServletRequest aiClearReq =
                new org.springframework.mock.web.MockHttpServletRequest("DELETE", "/api/ai/history");
        aiClearReq.setRemoteAddr("127.0.0.1");
        interceptor.preHandle(aiClearReq, new org.springframework.mock.web.MockHttpServletResponse(), new Object());
        interceptor.afterCompletion(aiClearReq, new org.springframework.mock.web.MockHttpServletResponse(), new Object(), null);
        verify(logSvc, times(1)).recordAsync(isNull(), isNull(), eq("IM_AI"), eq("AI_CLEAR_HISTORY"),
                eq("清空 AI 智能客服对话历史"), eq("DELETE"), eq("/api/ai/history"),
                eq("AI"), isNull(), eq(200), anyLong(), eq("127.0.0.1"));
    }

    @Test
    @DisplayName("评价治理: AdminService.reviews 同时兼容 NEG/NEGATIVE 与 POS/POSITIVE 双口径并规范化返回")
    void adminReviewsSupportsBothShortAndFullSentimentEnums() {
        com.waimai.mapper.ReviewMapper revMapper = mock(com.waimai.mapper.ReviewMapper.class);
        AdminService adminSvc = new AdminService(
                userMapper, merchantMapper, riderMapper,
                mock(com.waimai.mapper.RiderLocationMapper.class),
                ordersMapper, orderItemMapper,
                mock(com.waimai.mapper.OrderStatusLogMapper.class),
                revMapper, mock(com.waimai.mapper.BidCampaignMapper.class),
                mock(com.waimai.mapper.AddressMapper.class),
                mock(com.waimai.mapper.FavoriteMapper.class),
                mock(com.waimai.mapper.DishFavoriteMapper.class),
                dishMapper, mock(com.waimai.mapper.ShopTrafficEventMapper.class),
                mock(OrderService.class), mock(PricingService.class),
                mock(com.waimai.mapper.RecommendLogMapper.class),
                mock(OperationLogService.class), mock(TokenBlacklistService.class));

        com.waimai.entity.Review r1 = new com.waimai.entity.Review();
        r1.setId(1L);
        r1.setMerchantId(10L);
        r1.setRating(1);
        r1.setContent("送太慢凉了");
        r1.setSentiment("NEGATIVE");
        r1.setSentimentScore(new BigDecimal("0.22"));

        com.waimai.entity.Review r2 = new com.waimai.entity.Review();
        r2.setId(2L);
        r2.setMerchantId(10L);
        r2.setRating(5);
        r2.setContent("很好吃");
        r2.setSentiment("POSITIVE");
        r2.setSentimentScore(new BigDecimal("0.95"));

        when(revMapper.selectCount(any())).thenReturn(2L, 2L, 1L, 0L, 1L);
        when(revMapper.selectList(any())).thenReturn(List.of(r1, r2));
        Merchant m = new Merchant();
        m.setId(10L);
        m.setShopName("测试好店");
        when(merchantMapper.selectBatchIds(any())).thenReturn(List.of(m));

        Map<String, Object> res = adminSvc.reviews(null, "NEG", null, null, 1, 20);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> recs = (List<Map<String, Object>>) res.get("records");
        assertEquals(2, recs.size());
        assertEquals("NEG", recs.get(0).get("sentiment"));
        assertEquals("POS", recs.get(1).get("sentiment"));
    }
}
