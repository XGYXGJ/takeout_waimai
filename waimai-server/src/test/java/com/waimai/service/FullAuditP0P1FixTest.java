package com.waimai.service;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.waimai.client.PaymentClient;
import com.waimai.common.context.UserContext;
import com.waimai.common.util.JwtUtil;
import com.waimai.common.util.OrderNoUtil;
import com.waimai.entity.*;
import com.waimai.interceptor.AuthInterceptor;
import com.waimai.mapper.*;
import com.waimai.websocket.WsPusher;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.servlet.AsyncHandlerInterceptor;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * 覆盖 2026-12-26 全系统白盒深查第 1 批 P0/P1 修复回归测试：
 * - P0-1: AuthInterceptor 实现 AsyncHandlerInterceptor 并在 SSE 异步挂起及 preHandle 入口清理 UserContext；
 * - P0-2: WalletService.handleNotify 在持 wallet_account 行锁后二次当前读复核订单退赔上限，防与管理端强退双扣；
 * - P1-B1: WalletService.cancelTrade 统一 wallet_account -> wallet_trade 加锁顺序消除 AB-BA 死锁；
 * - P1-B2: BidHallService.settleLastWeek 仅结算 currentWeekKey，绝不回溯扣款已过期的 lastWeekKey；
 * - P1-B3: ImService.handleTicket 驳回工单时立即关闭并解冻遗留补缴单；
 * - P1-B4: OrderService 在活跃事务内把 WS 推送延迟到 afterCommit 执行，回滚绝不推送脏消息。
 */
@ExtendWith(MockitoExtension.class)
class FullAuditP0P1FixTest {

    @AfterEach
    void cleanup() {
        UserContext.clear();
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    @DisplayName("P0-1: AuthInterceptor 实现 AsyncHandlerInterceptor，SSE 挂起与入口均清空 UserContext 防止跨用户串号")
    void authInterceptorClearsUserContextOnAsyncSuspendAndEntry() {
        AuthInterceptor interceptor = new AuthInterceptor(mock(JwtUtil.class), mock(TokenBlacklistService.class));
        assertTrue(interceptor instanceof AsyncHandlerInterceptor);

        UserContext.set(101L, "USER");
        interceptor.afterConcurrentHandlingStarted(new MockHttpServletRequest(), new MockHttpServletResponse(), new Object());
        assertNull(UserContext.userId(), "SSE 挂起归还 Tomcat 线程时必须立即清空 UserContext");

        // 即使上一线程残留了 ThreadLocal，下一次 preHandle 入口也必须先清空
        UserContext.set(202L, "MERCHANT");
        assertTrue(interceptor.preHandle(new MockHttpServletRequest(), new MockHttpServletResponse(), new Object()));
        assertNull(UserContext.userId(), "preHandle 入口必须无条件清空残留 UserContext");
    }

    @Test
    @DisplayName("P0-2: 补差回调在获取 wallet_account 行锁后二次复核订单已超限/已强退，退回钱包且绝不双扣")
    @SuppressWarnings("unchecked")
    void refundMakeupNotifyRechecksOrderCapAfterLockingWalletAccount() {
        WalletAccountMapper accMapper = mock(WalletAccountMapper.class);
        WalletLedgerMapper ledgerMapper = mock(WalletLedgerMapper.class);
        WalletTradeMapper tradeMapper = mock(WalletTradeMapper.class);
        MerchantMapper merchantMapper = mock(MerchantMapper.class);
        RiderMapper riderMapper = mock(RiderMapper.class);
        SysConfigService sysConfigService = mock(SysConfigService.class);
        OrderNoUtil orderNoUtil = mock(OrderNoUtil.class);
        PaymentClient paymentClient = mock(PaymentClient.class);
        NotificationService notificationService = mock(NotificationService.class);
        ObjectProvider<ImService> imProvider = mock(ObjectProvider.class);
        ImService imService = mock(ImService.class);

        ObjectProvider<WalletService> selfProvider = mock(ObjectProvider.class);
        WalletService walletService = new WalletService(
                accMapper, ledgerMapper, tradeMapper, merchantMapper, riderMapper,
                paymentClient, orderNoUtil, sysConfigService, notificationService, imProvider, selfProvider);

        WalletTrade trade = new WalletTrade();
        trade.setId(501L);
        trade.setTradeNo("WT_MAKEUP_501");
        trade.setAccountId(11L);
        trade.setOwnerType("MERCHANT");
        trade.setOwnerId(20L);
        trade.setUserId(200L);
        trade.setBizType(WalletService.BIZ_REFUND_MAKEUP);
        trade.setAmount(new BigDecimal("30.00"));
        trade.setActualAmount(new BigDecimal("40.00"));
        trade.setWalletDeductAmount(new BigDecimal("10.00"));
        trade.setRefId(900L);
        trade.setRefNo("ORD900");
        trade.setStatus("CREATED");
        trade.setExpireAt(LocalDateTime.now().plusMinutes(10));

        WalletAccount acc = new WalletAccount();
        acc.setId(11L);
        acc.setOwnerType("MERCHANT");
        acc.setOwnerId(20L);
        acc.setUserId(200L);
        acc.setBalance(new BigDecimal("0.00"));
        acc.setFrozenBalance(new BigDecimal("10.00"));

        when(tradeMapper.selectOne(any(QueryWrapper.class))).thenReturn(trade);
        when(paymentClient.verifyNotify("WT_MAKEUP_501", null)).thenReturn(true);
        when(imProvider.getObject()).thenReturn(imService);
        when(imService.lockAndCheckTicketRefundable(900L)).thenReturn(true);
        when(accMapper.selectOne(any(QueryWrapper.class))).thenReturn(acc);
        // 关键：在拿到 wallet_account 行锁后二次当前读发现管理员已强退，返回 false
        when(imService.lockOrderAndCheckTicketRefundCap(900L, new BigDecimal("40.00"))).thenReturn(false);
        when(tradeMapper.update(isNull(), any())).thenReturn(1);

        walletService.handleNotify("WT_MAKEUP_501");

        // 绝不再次扣款，也不调用 completeApprovedTicketAfterMakeup；仅解冻+将补缴 30 元作为 RECHARGE 退回钱包
        verify(imService, never()).completeApprovedTicketAfterMakeup(any(), any(), any(), any());
        verify(ledgerMapper, times(1)).insert(argThat(l -> "RECHARGE".equals(l.getBizType())
                && new BigDecimal("30.00").compareTo(l.getAmount()) == 0));
    }

    @Test
    @DisplayName("P1-B1: WalletService.cancelTrade 先锁 wallet_account 再更新 wallet_trade，消除 AB-BA 死锁")
    @SuppressWarnings("unchecked")
    void cancelTradeLocksAccountBeforeUpdatingTrade() {
        WalletAccountMapper accMapper = mock(WalletAccountMapper.class);
        WalletTradeMapper tradeMapper = mock(WalletTradeMapper.class);
        WalletService walletService = new WalletService(
                accMapper, mock(WalletLedgerMapper.class), tradeMapper, mock(MerchantMapper.class),
                mock(RiderMapper.class), mock(PaymentClient.class), mock(OrderNoUtil.class),
                mock(SysConfigService.class), mock(NotificationService.class),
                mock(ObjectProvider.class), mock(ObjectProvider.class));

        WalletTrade trade = new WalletTrade();
        trade.setId(601L);
        trade.setTradeNo("WT_WD_601");
        trade.setAccountId(12L);
        trade.setUserId(300L);
        trade.setBizType(WalletService.BIZ_WALLET_WITHDRAW);
        trade.setAmount(new BigDecimal("50.00"));
        trade.setStatus("CREATED");

        when(tradeMapper.selectOne(any(QueryWrapper.class))).thenReturn(trade);
        when(tradeMapper.update(isNull(), any())).thenReturn(1);
        when(tradeMapper.selectById(601L)).thenReturn(trade);

        walletService.cancelTrade("WT_WD_601", 300L);

        InOrder order = inOrder(accMapper, tradeMapper);
        order.verify(accMapper).selectOne(any(QueryWrapper.class)); // lockAccount
        order.verify(tradeMapper).update(isNull(), any());          // CAS update wallet_trade
    }

    @Test
    @DisplayName("P1-B2: BidHallService.settleLastWeek 仅结算 currentWeekKey，不回溯扣款已过期的 lastWeekKey")
    void bidHallSettleLastWeekDoesNotChargeExpiredLastWeek() {
        HallOfferMapper offerMapper = mock(HallOfferMapper.class);
        BidHallService svc = new BidHallService(
                offerMapper, mock(HallWinnerMapper.class), mock(MerchantMapper.class),
                mock(DishMapper.class), mock(ShopTrafficEventMapper.class),
                mock(OrdersMapper.class), mock(SysConfigService.class));
        when(offerMapper.selectList(any())).thenReturn(List.of());

        svc.settleLastWeek();

        // 只查询一次（currentWeekKey），绝不额外查 lastWeekKey
        verify(offerMapper, times(1)).selectList(any());
    }

    @Test
    @DisplayName("P1-B3: ImService 驳回工单时立即释放该工单遗留的未完成补缴冻结单")
    @SuppressWarnings("unchecked")
    void handleTicketRejectClosesPendingMakeupTrades() {
        ImTicketMapper ticketMapper = mock(ImTicketMapper.class);
        ImSessionMapper sessionMapper = mock(ImSessionMapper.class);
        MerchantMapper merchantMapper = mock(MerchantMapper.class);
        WalletService walletService = mock(WalletService.class);

        ImService imSvc = new ImService(
                sessionMapper, mock(ImMessageMapper.class), ticketMapper, mock(OrdersMapper.class),
                mock(OrderItemMapper.class), merchantMapper, mock(RiderMapper.class), mock(UserMapper.class),
                mock(NotificationService.class), mock(WsPusher.class), mock(SysConfigService.class),
                mock(ObjectProvider.class));
        ReflectionTestUtils.setField(imSvc, "walletService", walletService);

        Merchant m = new Merchant();
        m.setId(20L);
        m.setUserId(200L);
        when(merchantMapper.selectOne(any())).thenReturn(m);

        ImTicket t = new ImTicket();
        t.setId(701L);
        t.setMerchantId(20L);
        t.setSessionId(80L);
        t.setUserId(2L);
        t.setType("REFUND");
        t.setStatus("PENDING");
        when(ticketMapper.selectOne(any())).thenReturn(t);
        when(ticketMapper.update(isNull(), any())).thenReturn(1);

        com.waimai.dto.WebDTO.ImTicketHandleReq handleReq = new com.waimai.dto.WebDTO.ImTicketHandleReq();
        handleReq.setAction("REJECTED");
        handleReq.setReply("凭证不足驳回");
        imSvc.handleTicket(200L, 701L, handleReq);

        verify(walletService).closePendingMakeupTradesForTicket(eq(20L), eq(701L), contains("驳回"));
    }

    @Test
    @DisplayName("P1-B4: OrderService 在活跃事务内把 WS 推送注册到 afterCommit，未提交前绝不推送")
    void orderServiceDefersWsPushUntilAfterCommit() {
        OrdersMapper ordersMapper = mock(OrdersMapper.class);
        MerchantMapper merchantMapper = mock(MerchantMapper.class);
        WsPusher wsPusher = mock(WsPusher.class);
        OrderService svc = new OrderService(
                ordersMapper, mock(OrderItemMapper.class), mock(OrderStatusLogMapper.class),
                merchantMapper, mock(DishMapper.class), mock(AddressMapper.class),
                mock(UserMapper.class), mock(RiderMapper.class), mock(PaymentMapper.class),
                mock(UserBehaviorMapper.class), mock(ReviewMapper.class),
                mock(ChatSessionMapper.class), mock(ChatMessageMapper.class),
                mock(CartService.class), mock(CouponService.class), mock(UserService.class),
                mock(PricingService.class), mock(NotificationService.class), mock(ImService.class),
                wsPusher, mock(OrderNoUtil.class), mock(PaymentClient.class),
                mock(org.springframework.data.redis.core.StringRedisTemplate.class),
                mock(org.springframework.amqp.rabbit.core.RabbitTemplate.class),
                mock(ShopTrafficService.class), mock(SysConfigService.class));

        Orders ord = new Orders();
        ord.setId(801L);
        ord.setOrderNo("ORD801");
        ord.setUserId(10L);
        ord.setMerchantId(20L);
        ord.setPayAmount(new BigDecimal("38.00"));
        when(ordersMapper.selectById(801L)).thenReturn(ord);

        Merchant m = new Merchant();
        m.setId(20L);
        m.setUserId(200L);
        when(merchantMapper.selectById(20L)).thenReturn(m);

        TransactionSynchronizationManager.initSynchronization();
        svc.afterPaid(801L);

        // 事务未提交前，WS 不得提前推送
        verify(wsPusher, never()).pushNewOrder(anyLong(), anyLong(), anyString(), anyDouble());
        verify(wsPusher, never()).pushOrderStatus(anyLong(), anyLong(), anyString(), anyString(), anyString());

        // 触发 afterCommit 回调后，准确推送给商户与顾客
        for (TransactionSynchronization sync : TransactionSynchronizationManager.getSynchronizations()) {
            sync.afterCommit();
        }
        verify(wsPusher).pushNewOrder(200L, 801L, "ORD801", 38.0);
        verify(wsPusher).pushOrderStatus(10L, 801L, "ORD801", "PENDING_PAYMENT", "PAID");
    }

    @Test
    @DisplayName("跨自然日补偿清零: 错过凌晨 0:00 定时任务后自动清空历史 today_spent 并按当日真实 bid_log 回填，同日二次调用零查询")
    void scheduleJobsEnsureDailyResetForTodayClearsStaleAndPreservesTodayLogs() {
        BidCampaignMapper bidCampaignMapper = mock(BidCampaignMapper.class);
        BidLogMapper bidLogMapper = mock(BidLogMapper.class);
        RiderMapper riderMapper = mock(RiderMapper.class);
        OrdersMapper ordersMapper = mock(OrdersMapper.class);
        SysConfigService sysConfigService = mock(SysConfigService.class);

        com.waimai.job.ScheduleJobs jobs = new com.waimai.job.ScheduleJobs(
                mock(UserBehaviorMapper.class), mock(DishMapper.class), mock(DishSalesDailyMapper.class),
                mock(OrderItemMapper.class), ordersMapper, riderMapper, bidCampaignMapper,
                mock(UserCouponMapper.class), mock(CouponMapper.class), null,
                mock(OrderService.class), mock(TrackService.class), mock(BidHallService.class),
                mock(WsPusher.class), mock(com.waimai.ai.engine.BehaviorStatsService.class),
                sysConfigService);
        ReflectionTestUtils.setField(jobs, "bidLogMapper", bidLogMapper);

        when(sysConfigService.get(com.waimai.job.ScheduleJobs.LAST_DAILY_RESET_DATE_KEY)).thenReturn("2026-12-14");
        BidLog todayLog = new BidLog();
        todayLog.setCampaignId(1007L);
        todayLog.setCost(new BigDecimal("0.30"));
        todayLog.setCreatedAt(LocalDateTime.now());
        when(bidLogMapper.selectList(any())).thenReturn(List.of(todayLog));
        when(ordersMapper.selectList(any())).thenReturn(List.of());

        jobs.ensureDailyResetForToday();
        // 同日第二次调用命中内存日期缓存，不应再次触发数据库清零或查配置
        jobs.ensureDailyResetForToday();

        // 1 次全表清零过期 today_spent + 1 次按今日真实 bid_log 回填 campaignId=1007
        verify(bidCampaignMapper, times(2)).update(isNull(), any());
        verify(riderMapper, times(1)).update(isNull(), any());
        verify(sysConfigService, times(1)).set(
                eq(com.waimai.job.ScheduleJobs.LAST_DAILY_RESET_DATE_KEY),
                eq(java.time.LocalDate.now(java.time.ZoneId.of("Asia/Shanghai")).toString()));
    }
}
