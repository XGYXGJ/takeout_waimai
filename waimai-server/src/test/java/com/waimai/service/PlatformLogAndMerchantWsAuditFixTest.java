package com.waimai.service;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.waimai.common.context.UserContext;
import com.waimai.common.util.JwtUtil;
import com.waimai.entity.*;
import com.waimai.interceptor.PlatformLogInterceptor;
import com.waimai.mapper.*;
import com.waimai.websocket.WsPusher;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.util.Date;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * 覆盖 717b20f 深度审计后的后端 P1/P2 修复回归测试：
 * 1. platform_log.actor_name 手机号脱敏落库；
 * 2. platform_log / operation_log 64 位分页偏移防 int 溢出 + 单条聚合统计 SQL；
 * 3. PlatformLogInterceptor 优先读鉴权请求属性、白名单 JWT 复核黑名单与 _wm_oplog_recorded 去重；
 * 4. OrderService 骑手抢单/送达同步向商家推送 ORDER_STATUS WS 事件；
 * 5. ImService 统一退赔上限 computeOrderRefundCap 一致性。
 */
@ExtendWith(MockitoExtension.class)
class PlatformLogAndMerchantWsAuditFixTest {

    @Test
    @DisplayName("P1-1: PlatformLogService 写入 actor_name 时对手机号星号脱敏，绝不落明文")
    void platformLogMasksPhoneInActorName() {
        PlatformLogMapper plMapper = mock(PlatformLogMapper.class);
        UserMapper userMapper = mock(UserMapper.class);
        PlatformLogService svc = new PlatformLogService(
                plMapper, userMapper, mock(MerchantMapper.class), mock(DishMapper.class),
                mock(ShopTrafficEventMapper.class), mock(UserBehaviorMapper.class), mock(OperationLogMapper.class));

        User u = new User();
        u.setId(2L);
        u.setNickname("张伟");
        u.setPhone("13800000001");
        u.setRole("USER");
        when(userMapper.selectById(2L)).thenReturn(u);

        svc.saveEnriched(2L, "USER", "ORDER", "CREATE_ORDER", "提交订单",
                "POST", "/api/order", "ORDER", "1001", 200, 15L, "127.0.0.1");

        ArgumentCaptor<PlatformLog> cap = ArgumentCaptor.forClass(PlatformLog.class);
        verify(plMapper).insert(cap.capture());
        assertEquals("张伟 (138****0001)", cap.getValue().getActorName());
        assertFalse(cap.getValue().getActorName().contains("13800000001"));
    }

    @Test
    @DisplayName("P1-3 & P1-4: PlatformLogService 使用单条聚合统计且超大页码不触发 32 位 int 溢出")
    @SuppressWarnings("unchecked")
    void platformLogUsesSingleAggStatsAndSafeLongOffset() {
        PlatformLogMapper plMapper = mock(PlatformLogMapper.class);
        PlatformLogService svc = new PlatformLogService(
                plMapper, mock(UserMapper.class), mock(MerchantMapper.class), mock(DishMapper.class),
                mock(ShopTrafficEventMapper.class), mock(UserBehaviorMapper.class), mock(OperationLogMapper.class));
        ReflectionTestUtils.setField(svc, "backfilled", true);

        when(plMapper.selectCount(any())).thenReturn(25L);
        when(plMapper.selectList(any())).thenReturn(List.of());
        when(plMapper.selectOverviewStats(any())).thenReturn(Map.of(
                "totalAll", 25L,
                "todayCount", 12L,
                "failCount", 3L,
                "userCount", 10L,
                "merchantCount", 6L,
                "riderCount", 4L,
                "adminCount", 3L,
                "guestCount", 2L
        ));

        Map<String, Object> res = svc.page(null, null, null, null, null, null, null, 5_000_000, 500);

        // 只做 1 次分页 count + 1 次单条聚合统计，彻底消除 8 次重复 COUNT(*)
        verify(plMapper, times(1)).selectCount(any());
        verify(plMapper, times(1)).selectOverviewStats(any());

        ArgumentCaptor<QueryWrapper<PlatformLog>> qwCap = ArgumentCaptor.forClass(QueryWrapper.class);
        verify(plMapper).selectList(qwCap.capture());
        String customSql = qwCap.getValue().getCustomSqlSegment();
        // 5000000 被钳制到 100000，offset=(100000-1)*500=49999500（绝不会溢出为负数）
        assertNotNull(customSql);
        assertFalse(customSql.contains("limit -"), "LIMIT offset 绝不能因 int 溢出出现负数: " + customSql);

        Map<String, Object> stats = (Map<String, Object>) res.get("stats");
        assertEquals(25L, stats.get("totalAll"));
        assertEquals(12L, stats.get("todayCount"));
        assertEquals(3L, stats.get("failCount"));
    }

    @Test
    @DisplayName("P1-4: OperationLogService 超大页码分页不发生 int 溢出")
    @SuppressWarnings("unchecked")
    void operationLogPageClampsHugePageWithoutOverflow() {
        OperationLogMapper mapper = mock(OperationLogMapper.class);
        OperationLogService svc = new OperationLogService(mapper);
        when(mapper.selectCount(any())).thenReturn(1L);
        when(mapper.selectList(any())).thenReturn(List.of());

        svc.page(null, null, null, null, 5_000_000, 500);

        ArgumentCaptor<QueryWrapper<OperationLog>> qwCap = ArgumentCaptor.forClass(QueryWrapper.class);
        verify(mapper).selectList(qwCap.capture());
        String seg = qwCap.getValue().getCustomSqlSegment();
        assertNotNull(seg);
        assertFalse(seg.contains("limit -"), "OperationLog LIMIT offset 不得为负: " + seg);
    }

    @Test
    @DisplayName("P1-2: PlatformLogInterceptor 优先使用 AuthInterceptor 写入的请求属性，并拦截已吊销 JWT 兜底与重复管理审计")
    void platformLogInterceptorUsesAuthAttrChecksBlacklistAndDedupsOpLog() {
        PlatformLogService logSvc = mock(PlatformLogService.class);
        JwtUtil jwtUtil = mock(JwtUtil.class);
        TokenBlacklistService blacklist = mock(TokenBlacklistService.class);
        PlatformLogInterceptor interceptor = new PlatformLogInterceptor(logSvc);
        ReflectionTestUtils.setField(interceptor, "jwtUtil", jwtUtil);
        ReflectionTestUtils.setField(interceptor, "tokenBlacklistService", blacklist);

        UserContext.clear();

        // 1) 普通认证接口：即使 AuthInterceptor.afterCompletion 已清空 UserContext，也直接读请求属性且不再重复解析 JWT
        MockHttpServletRequest req1 = new MockHttpServletRequest("POST", "/api/order/100/accept");
        req1.setAttribute("_wm_plog_user_id", 77L);
        req1.setAttribute("_wm_plog_user_role", "MERCHANT");
        req1.addHeader("Authorization", "Bearer should-not-reparse");
        MockHttpServletResponse resp1 = new MockHttpServletResponse();
        interceptor.preHandle(req1, resp1, new Object());
        interceptor.afterCompletion(req1, resp1, new Object(), null);

        verify(jwtUtil, never()).parseAccess(anyString());
        verify(logSvc).recordAsync(eq(77L), eq("MERCHANT"), eq("ORDER"), anyString(),
                anyString(), eq("POST"), eq("/api/order/100/accept"), any(), any(), eq(200), anyLong(), any());

        // 2) 白名单 /api/auth/logout 带已拉黑 Token：复核黑名单后不得记到被吊销用户头上
        MockHttpServletRequest req2 = new MockHttpServletRequest("POST", "/api/auth/logout");
        req2.addHeader("Authorization", "Bearer revoked-tok");
        when(jwtUtil.parseAccess("revoked-tok")).thenReturn(new String[]{"88", "USER"});
        when(blacklist.isBlacklisted("revoked-tok")).thenReturn(true);
        MockHttpServletResponse resp2 = new MockHttpServletResponse();
        interceptor.preHandle(req2, resp2, new Object());
        interceptor.afterCompletion(req2, resp2, new Object(), null);

        verify(logSvc).recordAsync(isNull(), isNull(), eq("AUTH"), eq("LOGOUT"),
                anyString(), eq("POST"), eq("/api/auth/logout"), any(), any(), eq(200), anyLong(), any());

        // 3) 管理端接口已由 OperationLogService 写入 _wm_oplog_recorded：成功时跳过，不再重复记两条
        MockHttpServletRequest req3 = new MockHttpServletRequest("PUT", "/api/admin/merchants/5/audit");
        req3.setAttribute("_wm_oplog_recorded", Boolean.TRUE);
        MockHttpServletResponse resp3 = new MockHttpServletResponse();
        interceptor.preHandle(req3, resp3, new Object());
        interceptor.afterCompletion(req3, resp3, new Object(), null);

        verify(logSvc, times(2)).recordAsync(any(), any(), any(), any(), any(), any(), any(), any(), any(), anyInt(), anyLong(), any());
    }

    @Test
    @DisplayName("P1-7: OrderService 骑手抢单与送达时同步向所属商家推送 ORDER_STATUS WS 事件")
    void orderServicePushesOrderStatusToMerchantOnGrabAndDeliver() {
        OrdersMapper ordersMapper = mock(OrdersMapper.class);
        OrderItemMapper orderItemMapper = mock(OrderItemMapper.class);
        OrderStatusLogMapper statusLogMapper = mock(OrderStatusLogMapper.class);
        MerchantMapper merchantMapper = mock(MerchantMapper.class);
        DishMapper dishMapper = mock(DishMapper.class);
        RiderMapper riderMapper = mock(RiderMapper.class);
        WsPusher wsPusher = mock(WsPusher.class);
        NotificationService notificationService = mock(NotificationService.class);

        OrderService svc = new OrderService(
                ordersMapper, orderItemMapper, statusLogMapper,
                merchantMapper, dishMapper, mock(AddressMapper.class),
                mock(UserMapper.class), riderMapper, mock(PaymentMapper.class),
                mock(UserBehaviorMapper.class), mock(ReviewMapper.class),
                mock(ChatSessionMapper.class), mock(ChatMessageMapper.class),
                mock(CartService.class), mock(CouponService.class),
                mock(UserService.class), mock(PricingService.class),
                notificationService, mock(ImService.class), wsPusher,
                mock(com.waimai.common.util.OrderNoUtil.class),
                mock(com.waimai.client.PaymentClient.class),
                mock(org.springframework.data.redis.core.StringRedisTemplate.class),
                mock(org.springframework.amqp.rabbit.core.RabbitTemplate.class),
                mock(ShopTrafficService.class), mock(SysConfigService.class));

        Merchant m = new Merchant();
        m.setId(20L);
        m.setUserId(200L);
        when(merchantMapper.selectById(20L)).thenReturn(m);

        Orders ord = new Orders();
        ord.setId(601L);
        ord.setOrderNo("ORD601");
        ord.setUserId(10L);
        ord.setMerchantId(20L);
        ord.setStatus("ACCEPTED");
        when(ordersMapper.selectById(601L)).thenReturn(ord);
        when(ordersMapper.update(isNull(), any())).thenReturn(1);

        svc.grabOrder(601L, 9L);
        verify(wsPusher).pushOrderStatus(200L, 601L, "ORD601", "ACCEPTED", "ACCEPTED");

        // 送达时同步向商家推送 DELIVERING -> DELIVERED
        ord.setStatus("DELIVERING");
        ord.setRiderId(9L);
        when(orderItemMapper.selectList(any())).thenReturn(List.of());
        svc.deliver(601L, 9L);
        verify(wsPusher).pushOrderStatus(200L, 601L, "ORD601", "DELIVERING", "DELIVERED");
    }

    @Test
    @DisplayName("P2: ImService.computeOrderRefundCap 统一处理老订单 merchantIncome 为空与双值取小")
    @SuppressWarnings("unchecked")
    void imServiceRefundCapHelperConsistent() {
        ImService imSvc = new ImService(
                mock(ImSessionMapper.class), mock(ImMessageMapper.class), mock(ImTicketMapper.class),
                mock(OrdersMapper.class), mock(OrderItemMapper.class), mock(MerchantMapper.class),
                mock(RiderMapper.class), mock(UserMapper.class), mock(NotificationService.class),
                mock(WsPusher.class), mock(SysConfigService.class), mock(ObjectProvider.class));

        Orders legacyNullIncome = new Orders();
        legacyNullIncome.setPayAmount(new BigDecimal("68.00"));
        assertEquals(new BigDecimal("68.00"), imSvc.computeOrderRefundCap(legacyNullIncome));

        Orders normal = new Orders();
        normal.setPayAmount(new BigDecimal("100.00"));
        normal.setMerchantIncome(new BigDecimal("82.00"));
        assertEquals(new BigDecimal("82.00"), imSvc.computeOrderRefundCap(normal));

        Orders zeroIncome = new Orders();
        zeroIncome.setPayAmount(new BigDecimal("40.00"));
        zeroIncome.setMerchantIncome(BigDecimal.ZERO);
        assertEquals(BigDecimal.ZERO, imSvc.computeOrderRefundCap(zeroIncome));
    }
}
