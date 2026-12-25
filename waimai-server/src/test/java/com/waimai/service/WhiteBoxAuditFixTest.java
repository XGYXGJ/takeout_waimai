package com.waimai.service;

import com.waimai.common.exception.BizException;
import com.waimai.common.util.JwtUtil;
import com.waimai.common.util.RateLimitUtil;
import com.waimai.controller.TrafficController;
import com.waimai.dto.WebDTO;
import com.waimai.entity.*;
import com.waimai.interceptor.PlatformLogInterceptor;
import com.waimai.mapper.*;
import com.waimai.websocket.WaimaiWsHandler;
import com.waimai.websocket.WsPusher;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * 全系统白盒深度审计回归测试：
 * 覆盖资金退赔上限、星选并发唯一键不误扣、地址去重组合矩阵、登录空格防爆破绕过、
 * 改密踢出 WS、拦截器 401/403/管理端失败与 ASYNC 耗时保真、以及批量流量埋点过滤。
 */
@ExtendWith(MockitoExtension.class)
class WhiteBoxAuditFixTest {

    @Test
    @DisplayName("白盒1: ImService 对 COMPENSATION 归一化、拦截未送达赔付，并在补差回调时校验已退款终态与退赔上限")
    @SuppressWarnings("unchecked")
    void imTicketCompensationNormalizationAndRefundCapGuard() {
        ImSessionMapper sessionMapper = mock(ImSessionMapper.class);
        ImMessageMapper messageMapper = mock(ImMessageMapper.class);
        ImTicketMapper ticketMapper = mock(ImTicketMapper.class);
        OrdersMapper ordersMapper = mock(OrdersMapper.class);
        OrderItemMapper orderItemMapper = mock(OrderItemMapper.class);
        MerchantMapper merchantMapper = mock(MerchantMapper.class);
        UserMapper userMapper = mock(UserMapper.class);
        RiderMapper riderMapper = mock(RiderMapper.class);
        NotificationService notificationService = mock(NotificationService.class);
        WsPusher wsPusher = mock(WsPusher.class);
        ObjectProvider<OrderService> orderServiceProvider = mock(ObjectProvider.class);
        SysConfigService sysConfigService = mock(SysConfigService.class);
        WalletService walletService = mock(WalletService.class);

        ImService imSvc = new ImService(
                sessionMapper, messageMapper, ticketMapper, ordersMapper, orderItemMapper,
                merchantMapper, riderMapper, userMapper, notificationService, wsPusher,
                sysConfigService, orderServiceProvider);
        ReflectionTestUtils.setField(imSvc, "walletService", walletService);

        ImSession sess = new ImSession();
        sess.setId(10L);
        sess.setOrderId(500L);
        sess.setUserId(1L);
        sess.setMerchantId(20L);
        sess.setStatus("OPEN");
        when(sessionMapper.selectById(10L)).thenReturn(sess);
        when(ticketMapper.selectCount(any())).thenReturn(0L);

        // 1) 未送达订单发起 COMPENSATION（归一化为 COMPENSATE）应被拒绝，避免未结算白扣商家余额
        Orders paidOrder = new Orders();
        paidOrder.setId(500L);
        paidOrder.setStatus("PAID");
        paidOrder.setPayAmount(new BigDecimal("50.00"));
        when(ordersMapper.selectById(500L)).thenReturn(paidOrder);
        when(ordersMapper.selectOne(any())).thenReturn(paidOrder);

        WebDTO.ImTicketReq req = new WebDTO.ImTicketReq();
        req.setType("COMPENSATION");
        req.setReason("汤洒了");
        req.setAmount(new BigDecimal("10.00"));
        BizException ex = assertThrows(BizException.class, () -> imSvc.createTicket(1L, 10L, req));
        assertTrue(ex.getMessage().contains("仅已送达订单支持发起餐损赔付"));

        // 2) 已退款订单的 COMPENSATE 工单在补差回调锁检查时必须被拦下（返回 false）
        ImTicket compTicket = new ImTicket();
        compTicket.setId(88L);
        compTicket.setOrderId(501L);
        compTicket.setType("COMPENSATE");
        compTicket.setStatus("PENDING");
        when(ticketMapper.selectOne(any())).thenReturn(compTicket);

        Orders refundedOrder = new Orders();
        refundedOrder.setId(501L);
        refundedOrder.setStatus("REFUNDED");
        when(ordersMapper.selectById(501L)).thenReturn(refundedOrder);
        assertFalse(imSvc.lockAndCheckTicketRefundable(88L));

        // 3) 已送达订单若已被扣款 ¥40（merchantIncome=¥50），再请求扣 ¥20 必须触发上限拦截
        Orders deliveredOrder = new Orders();
        deliveredOrder.setId(502L);
        deliveredOrder.setOrderNo("ORD502");
        deliveredOrder.setMerchantId(20L);
        deliveredOrder.setStatus("DELIVERED");
        deliveredOrder.setMerchantIncome(new BigDecimal("50.00"));
        ImTicket capTicket = new ImTicket();
        capTicket.setId(89L);
        capTicket.setOrderId(502L);
        capTicket.setType("COMPENSATE");
        when(ticketMapper.selectById(89L)).thenReturn(capTicket);
        when(ordersMapper.selectById(502L)).thenReturn(deliveredOrder);
        when(walletService.sumRefundDeductedForOrder(20L, "ORD502")).thenReturn(new BigDecimal("40.00"));

        assertFalse(imSvc.isTicketWithinOrderRefundCap(89L, new BigDecimal("20.00")));
        assertTrue(imSvc.isTicketWithinOrderRefundCap(89L, new BigDecimal("10.00")));
    }

    @Test
    @DisplayName("白盒2: BidHallService.settleWeek 先占位再扣款，撞唯一键时绝不误扣钱包，余额不足时立即撤回占位")
    void bidHallSettleWeekPreventsDeductOnDuplicateKeyAndRevertsSlotOnInsufficientBalance() {
        HallOfferMapper offerMapper = mock(HallOfferMapper.class);
        HallWinnerMapper winnerMapper = mock(HallWinnerMapper.class);
        MerchantMapper merchantMapper = mock(MerchantMapper.class);
        DishMapper dishMapper = mock(DishMapper.class);
        SysConfigService sysConfigService = mock(SysConfigService.class);
        ShopTrafficEventMapper trafficMapper = mock(ShopTrafficEventMapper.class);
        WalletService walletService = mock(WalletService.class);
        NotificationService notificationService = mock(NotificationService.class);

        BidHallService svc = new BidHallService(
                offerMapper, winnerMapper, merchantMapper, dishMapper,
                trafficMapper, mock(OrdersMapper.class), sysConfigService);
        ReflectionTestUtils.setField(svc, "walletService", walletService);
        ReflectionTestUtils.setField(svc, "notificationService", notificationService);

        Merchant m1 = new Merchant();
        m1.setId(101L);
        m1.setUserId(1001L);
        m1.setAuditStatus(1);
        m1.setAddress("广东省阳江市江城区建新路1号");

        Merchant m2 = new Merchant();
        m2.setId(102L);
        m2.setUserId(1002L);
        m2.setAuditStatus(1);
        m2.setAddress("广东省阳江市江城区建新路2号");

        HallOffer o1 = new HallOffer();
        o1.setMerchantId(101L);
        o1.setCity("阳江市");
        o1.setAmount(new BigDecimal("300.00"));
        o1.setOfferTime(LocalDateTime.now().minusHours(2));

        HallOffer o2 = new HallOffer();
        o2.setMerchantId(102L);
        o2.setCity("阳江市");
        o2.setAmount(new BigDecimal("200.00"));
        o2.setOfferTime(LocalDateTime.now().minusHours(1));

        when(offerMapper.selectList(any())).thenReturn(List.of(o1, o2));
        when(merchantMapper.selectById(101L)).thenReturn(m1);
        when(merchantMapper.selectById(102L)).thenReturn(m2);
        when(sysConfigService.getInt(anyString(), anyInt())).thenReturn(3);
        when(winnerMapper.selectCount(any())).thenReturn(0L);

        // o1 撞唯一键（模拟并发节点已占席位），o2 占位成功但余额不足扣款失败
        when(winnerMapper.insert(any(HallWinner.class)))
                .thenThrow(new DuplicateKeyException("uk_week_city_rank"))
                .thenAnswer(inv -> {
                    HallWinner w = inv.getArgument(0);
                    w.setId(999L);
                    return 1;
                });
        when(walletService.deductHallWin(eq(102L), any(), anyString(), anyString(), anyInt())).thenReturn(false);

        svc.settleWeek("2026-W52");

        // 断言：o1 撞唯一键时绝对不会调用 deductHallWin 误扣钱
        verify(walletService, never()).deductHallWin(eq(101L), any(), anyString(), anyString(), anyInt());
        // 断言：o2 余额不足扣款失败后立即撤回占位
        verify(winnerMapper, times(1)).deleteById(999L);
        verify(notificationService, times(1)).notify(eq(1002L), eq("WALLET"), contains("顺延"), anyString());
    }

    @Test
    @DisplayName("白盒3: 地址拼接/去重全矩阵（省市区+区名、直辖市、长自治区、多层嵌套）与分页越界保护")
    void addressJoinAndDedupMatrixAndPaginationClamp() {
        // 1) OrderService.joinAddressNoDup 全边界矩阵
        assertEquals("广东省阳江市江城区东风一路1号",
                OrderService.joinAddressNoDup("广东省", "阳江市", "江城区", "江城区东风一路1号"));
        assertEquals("北京市朝阳区建国路1号",
                OrderService.joinAddressNoDup("北京市", "", "朝阳区", "朝阳区建国路1号"));
        assertEquals("北京市朝阳区建国路1号",
                OrderService.joinAddressNoDup("北京市", "北京市", "朝阳区", "北京市朝阳区建国路1号"));
        assertEquals("广东省广州市天河路1号",
                OrderService.joinAddressNoDup("广东省", "广州市", "", "广州市天河路1号"));

        // 2) AdminService.dedupRegionPrefix 长自治区、多层嵌套、中间同级重复
        assertEquals("新疆维吾尔自治区乌鲁木齐市天山区解放南路1号",
                AdminService.dedupRegionPrefix("新疆维吾尔自治区乌鲁木齐市天山区新疆维吾尔自治区乌鲁木齐市天山区解放南路1号"));
        assertEquals("北京市朝阳区三里屯",
                AdminService.dedupRegionPrefix("北京市北京市朝阳区北京市朝阳区三里屯"));
        assertEquals("广东省广州市天河区",
                AdminService.dedupRegionPrefix("广东省广州市广州市天河区"));

        // 3) AdminService.incomeByMerchant 负 size 与极大 page 不应抛 IllegalArgumentException
        OrdersMapper ordersMapper = mock(OrdersMapper.class);
        when(ordersMapper.selectList(any())).thenReturn(List.of());
        AdminService adminSvc = new AdminService(
                mock(UserMapper.class), mock(MerchantMapper.class), mock(RiderMapper.class),
                mock(RiderLocationMapper.class), ordersMapper, mock(OrderItemMapper.class),
                mock(OrderStatusLogMapper.class), mock(ReviewMapper.class), mock(BidCampaignMapper.class),
                mock(AddressMapper.class), mock(FavoriteMapper.class), mock(DishFavoriteMapper.class),
                mock(DishMapper.class), mock(ShopTrafficEventMapper.class),
                mock(OrderService.class), mock(PricingService.class), mock(RecommendLogMapper.class),
                mock(OperationLogService.class), mock(TokenBlacklistService.class));

        Map<String, Object> negSizeResp = adminSvc.incomeByMerchant(1, -1);
        assertEquals(0, negSizeResp.get("total"));
        Map<String, Object> hugePageResp = adminSvc.incomeByMerchant(100_000_000, 100);
        assertEquals(0, hugePageResp.get("total"));
    }

    @Test
    @DisplayName("白盒4: AuthService.login 规范化 trim() 封堵空格绕过锁定，且 changePassword 立即踢出在线 WS")
    @SuppressWarnings("unchecked")
    void authLoginTrimPreventsBruteForceBypassAndChangePasswordKicksWs() throws Exception {
        UserMapper userMapper = mock(UserMapper.class);
        MerchantMapper merchantMapper = mock(MerchantMapper.class);
        RiderMapper riderMapper = mock(RiderMapper.class);
        JwtUtil jwtUtil = mock(JwtUtil.class);
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        ValueOperations<String, String> valueOps = mock(ValueOperations.class);
        SysConfigService sysConfigService = mock(SysConfigService.class);
        TokenBlacklistService blacklistService = mock(TokenBlacklistService.class);

        when(redis.opsForValue()).thenReturn(valueOps);
        when(valueOps.get("auth:fail:13800138000")).thenReturn("5");

        AuthService authSvc = new AuthService(
                userMapper, merchantMapper, riderMapper, jwtUtil, blacklistService, sysConfigService, redis);

        // 带尾随空格的手机号必须命中已锁定的 13800138000 键，无法绕过 5 次锁定
        BizException lockEx = assertThrows(BizException.class,
                () -> authSvc.login("13800138000 ", "wrong", false, null, null));
        assertTrue(lockEx.getMessage().contains("临时锁定"));
        verify(userMapper, never()).selectOne(any());

        // 改密成功后应立即下发 FORCE_LOGOUT 并关闭在线 WS 连接
        BCryptPasswordEncoder enc = new BCryptPasswordEncoder();
        User u = new User();
        u.setId(7777L);
        u.setPhone("13800137777");
        u.setStatus(1);
        u.setPasswordHash(enc.encode("oldPass123"));
        when(userMapper.selectById(7777L)).thenReturn(u);

        WebSocketSession wsSession = mock(WebSocketSession.class);
        when(wsSession.getAttributes()).thenReturn(Map.of("userId", 7777L));
        when(wsSession.isOpen()).thenReturn(true);
        WaimaiWsHandler handler = new WaimaiWsHandler(
                mock(TrackService.class), mock(OrderService.class), mock(WsPusher.class));
        handler.afterConnectionEstablished(wsSession);

        authSvc.changePassword(7777L, "oldPass123", "newPass456", null);
        verify(wsSession, atLeastOnce()).sendMessage(argThat(m -> m instanceof TextMessage tm && tm.getPayload().contains("FORCE_LOGOUT")));
        verify(wsSession, atLeastOnce()).close(any());
    }

    @Test
    @DisplayName("白盒5: PlatformLogInterceptor 捕获 401/管理端失败且 ASYNC 二次派发不重置耗时；TrafficController 过滤非法商家并记录批量事件")
    void platformLogInterceptorFailureAuditAsyncTimingAndTrafficValidation() {
        PlatformLogService logSvc = mock(PlatformLogService.class);
        PlatformLogInterceptor interceptor = new PlatformLogInterceptor(logSvc);

        // 1) 管理端高危写接口（/status）抛 BizException 时必须补记失败审计日志
        MockHttpServletRequest admFailReq = new MockHttpServletRequest("PUT", "/api/admin/users/1/status");
        admFailReq.setRemoteAddr("127.0.0.1");
        admFailReq.setAttribute("_wm_plog_biz_error", 40000);
        admFailReq.setAttribute("_wm_plog_biz_msg", "不允许封禁管理员账号");
        interceptor.preHandle(admFailReq, new MockHttpServletResponse(), new Object());
        interceptor.afterCompletion(admFailReq, new MockHttpServletResponse(), new Object(), null);
        verify(logSvc, times(1)).recordAsync(any(), any(), eq("ADMIN"), eq("ADMIN_ACTION_FAIL"),
                contains("不允许封禁管理员账号"), eq("PUT"), eq("/api/admin/users/1/status"),
                any(), any(), eq(40000), anyLong(), eq("127.0.0.1"));

        // 2) GET 受保护接口 403 越权失败必须留痕
        MockHttpServletRequest denyReq = new MockHttpServletRequest("GET", "/api/admin/dashboard");
        denyReq.setRemoteAddr("127.0.0.1");
        denyReq.setAttribute("_wm_plog_biz_error", 403);
        denyReq.setAttribute("_wm_plog_biz_msg", "无权访问");
        interceptor.preHandle(denyReq, new MockHttpServletResponse(), new Object());
        interceptor.afterCompletion(denyReq, new MockHttpServletResponse(), new Object(), null);
        verify(logSvc, times(1)).recordAsync(any(), any(), eq("ADMIN"), eq("ACCESS_DENIED"),
                contains("无权访问"), eq("GET"), eq("/api/admin/dashboard"),
                any(), any(), eq(403), anyLong(), eq("127.0.0.1"));

        // 3) ASYNC 二次 preHandle 不得覆盖首次记录的开始时间戳
        MockHttpServletRequest sseReq = new MockHttpServletRequest("POST", "/api/ai/chat/stream");
        long earlier = System.currentTimeMillis() - 1200L;
        sseReq.setAttribute("_wm_plog_start_ms", earlier);
        interceptor.preHandle(sseReq, new MockHttpServletResponse(), new Object());
        assertEquals(earlier, sseReq.getAttribute("_wm_plog_start_ms"));

        // 4) TrafficController 仅对通过 ShopTrafficService 合法校验的事件（含批量）写日志
        ShopTrafficService trafficSvc = mock(ShopTrafficService.class);
        RateLimitUtil rateLimitUtil = mock(RateLimitUtil.class);
        when(rateLimitUtil.allow(anyString(), anyInt(), anyInt())).thenReturn(true);

        ShopTrafficEvent validEnter = new ShopTrafficEvent();
        validEnter.setMerchantId(3011L);
        validEnter.setEventType("ENTER");
        validEnter.setSource("STAR_HALL");
        ShopTrafficEvent validImp = new ShopTrafficEvent();
        validImp.setMerchantId(3011L);
        validImp.setEventType("IMPRESSION");
        when(trafficSvc.track(any(), anyString(), any())).thenReturn(List.of(validEnter, validImp));

        TrafficController ctrl = new TrafficController(trafficSvc, rateLimitUtil);
        ReflectionTestUtils.setField(ctrl, "platformLogService", logSvc);

        WebDTO.TrafficTrackReq batchReq = new WebDTO.TrafficTrackReq();
        MockHttpServletRequest httpReq = new MockHttpServletRequest("POST", "/api/traffic/track");
        httpReq.setRemoteAddr("127.0.0.1");
        ctrl.track(batchReq, httpReq);

        ArgumentCaptor<String> actionCap = ArgumentCaptor.forClass(String.class);
        verify(logSvc, times(1)).recordAsync(any(), any(), eq("BROWSE"), actionCap.capture(),
                contains("本周星选"), eq("POST"), eq("/api/traffic/track"),
                eq("MERCHANT"), eq("3011"), eq(200), eq(0L), eq("127.0.0.1"));
        assertEquals("CLICK_STAR_HALL", actionCap.getValue());
    }
}
