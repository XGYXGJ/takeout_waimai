package com.waimai.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.waimai.ai.engine.BehaviorStatsService;
import com.waimai.client.AmapClient;
import com.waimai.common.exception.BizException;
import com.waimai.common.result.R;
import com.waimai.common.result.ResultCode;
import com.waimai.common.util.JwtUtil;
import com.waimai.controller.PaymentController;
import com.waimai.dto.WebDTO;
import com.waimai.entity.Merchant;
import com.waimai.entity.Orders;
import com.waimai.entity.Rider;
import com.waimai.entity.RiderLocation;
import com.waimai.job.ScheduleJobs;
import com.waimai.mapper.*;
import com.waimai.websocket.WaimaiWsHandler;
import com.waimai.websocket.WsPusher;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.core.task.AsyncTaskExecutor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.data.redis.core.ZSetOperations;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@DisplayName("P1 业务闭环与安全加固回归测试")
class P1BusinessAndSecurityFixTest {

    @Mock private RiderMapper riderMapper;
    @Mock private OrdersMapper ordersMapper;
    @Mock private OrderItemMapper orderItemMapper;
    @Mock private MerchantMapper merchantMapper;
    @Mock private RiderLocationMapper riderLocationMapper;
    @Mock private TrackService trackService;
    @Mock private OrderService orderService;
    @Mock private WsPusher wsPusher;
    @Mock private AmapClient amapClient;
    @Mock private StringRedisTemplate redis;
    @Mock private ValueOperations<String, String> valueOps;
    @Mock private ZSetOperations<String, String> zSetOps;
    @Mock private AsyncTaskExecutor taskExecutor;

    @Mock private HallOfferMapper hallOfferMapper;
    @Mock private HallWinnerMapper hallWinnerMapper;
    @Mock private DishMapper dishMapper;
    @Mock private ShopTrafficEventMapper trafficMapper;
    @Mock private SysConfigService sysConfigService;

    @Mock private UserMapper userMapper;
    @Mock private JwtUtil jwtUtil;
    @Mock private TokenBlacklistService tokenBlacklistService;

    @Mock private PaymentService paymentService;
    @Mock private WalletService walletService;

    @Mock private UserBehaviorMapper userBehaviorMapper;
    @Mock private DishSalesDailyMapper dishSalesDailyMapper;
    @Mock private BidCampaignMapper bidCampaignMapper;
    @Mock private UserCouponMapper userCouponMapper;
    @Mock private CouponMapper couponMapper;
    @Mock private BidHallService bidHallService;
    @Mock private BehaviorStatsService behaviorStatsService;

    @Test
    @DisplayName("P1-A.1/A.3: 骑手历史订单禁止读 Redis 重算里程，且休息中/超距 15km 禁止抢单")
    void riderHistoryUsesPersistedDistanceAndGrabGuardsEnforced() {
        RiderService svc = new RiderService(
                riderMapper, ordersMapper, orderItemMapper, merchantMapper,
                trackService, orderService, wsPusher, amapClient, redis, new ObjectMapper(), taskExecutor);

        Orders delivered = new Orders();
        delivered.setId(101L);
        delivered.setOrderNo("ORD101");
        delivered.setStatus("DELIVERED");
        delivered.setMerchantId(10L);
        delivered.setDistanceKm(new BigDecimal("3.45"));
        when(ordersMapper.selectList(any())).thenReturn(List.of(delivered));
        Merchant m = new Merchant();
        m.setId(10L);
        m.setShopName("测试饭堂");
        m.setLng(new BigDecimal("113.30"));
        m.setLat(new BigDecimal("23.10"));
        when(merchantMapper.selectBatchIds(any())).thenReturn(List.of(m));
        when(merchantMapper.selectById(10L)).thenReturn(m);

        List<Map<String, Object>> history = svc.myHistory(7L);
        assertEquals(1, history.size());
        assertNull(history.get(0).get("pickupDistanceKm"));
        assertEquals(new BigDecimal("3.45"), history.get(0).get("totalDistanceKm"));
        verify(trackService, never()).latest(any());

        // 休息状态拒绝抢单
        Rider resting = new Rider();
        resting.setId(7L);
        resting.setUserId(70L);
        resting.setAuditStatus(1);
        resting.setWorkStatus(RiderService.WORK_REST);
        when(riderMapper.selectOne(any())).thenReturn(resting);
        BizException exRest = assertThrows(BizException.class, () -> svc.grab(70L, 200L));
        assertTrue(exRest.getMessage().contains("休息"));
        verify(orderService, never()).grabOrder(anyLong(), anyLong());

        // 在线但距离商家超过 15km 拒绝抢单
        Rider idle = new Rider();
        idle.setId(8L);
        idle.setUserId(80L);
        idle.setAuditStatus(1);
        idle.setWorkStatus(RiderService.WORK_IDLE);
        when(riderMapper.selectOne(any())).thenReturn(idle);
        Orders farOrder = new Orders();
        farOrder.setId(201L);
        farOrder.setMerchantId(10L);
        when(ordersMapper.selectById(201L)).thenReturn(farOrder);
        when(merchantMapper.selectById(10L)).thenReturn(m);
        when(trackService.latest(8L)).thenReturn(Map.of("lng", 111.98, "lat", 21.86)); // 阳江 -> 广州 > 150km
        BizException exFar = assertThrows(BizException.class, () -> svc.grab(80L, 201L));
        assertTrue(exFar.getMessage().contains("超出接单范围"));
        verify(orderService, never()).grabOrder(201L, 8L);
    }

    @Test
    @DisplayName("P1-A.2 & P2: 取餐先原子推进状态再归档（防失败污染）；送达先广播最终坐标再 unwatchOrder")
    void pickupAndDeliverCallOrdering() {
        RiderService svc = new RiderService(
                riderMapper, ordersMapper, orderItemMapper, merchantMapper,
                trackService, orderService, wsPusher, amapClient, redis, new ObjectMapper(), taskExecutor);

        Rider r = new Rider();
        r.setId(9L);
        r.setUserId(90L);
        r.setWorkStatus(RiderService.WORK_BUSY);
        when(riderMapper.selectOne(any())).thenReturn(r);
        Orders ord = new Orders();
        ord.setId(301L);
        ord.setRiderId(9L);
        ord.setStatus("WAITING_PICKUP");
        when(ordersMapper.selectById(301L)).thenReturn(ord);
        when(ordersMapper.selectCount(any())).thenReturn(1L);
        when(trackService.latest(9L)).thenReturn(Map.of("lng", 113.31, "lat", 23.12));

        svc.pickup(90L, 301L);
        InOrder pickupOrder = inOrder(orderService, trackService);
        pickupOrder.verify(orderService).pickup(301L, 9L);
        pickupOrder.verify(trackService).archive(9L, 301L);

        clearInvocations(wsPusher);
        svc.deliver(90L, 301L);
        InOrder deliverOrder = inOrder(wsPusher);
        deliverOrder.verify(wsPusher).pushRiderLocation(301L, 113.31, 23.12);
        deliverOrder.verify(wsPusher).unwatchOrder(301L);
    }

    @Test
    @DisplayName("P1-A.3 & #10: TrackService 写入 TTL、Redis 缺失回退 DB、归档使用毫秒水位线")
    void trackServiceTtlAndDbFallback() {
        TrackService svc = new TrackService(redis, riderMapper, riderLocationMapper, ordersMapper, wsPusher);
        Rider r = new Rider();
        r.setId(15L);
        r.setUserId(150L);
        r.setAuditStatus(1);
        when(riderMapper.selectOne(any())).thenReturn(r);
        when(redis.opsForValue()).thenReturn(valueOps);
        when(redis.opsForZSet()).thenReturn(zSetOps);

        svc.report(150L, 113.32, 23.13, 501L);
        verify(valueOps).set(eq("rider:loc:15"), anyString(), any(Duration.class));
        verify(redis).expire(eq("rider:track:15"), any(Duration.class));
        verify(wsPusher).pushRiderLocation(501L, 113.32, 23.13);

        // Redis 缺失时回退查询 rider_location
        when(valueOps.get("rider:loc:15")).thenReturn(null);
        RiderLocation dbLoc = new RiderLocation();
        dbLoc.setRiderId(15L);
        dbLoc.setLng(new BigDecimal("113.321000"));
        dbLoc.setLat(new BigDecimal("23.131000"));
        dbLoc.setTsMs(1797000000123L);
        dbLoc.setCreatedAt(LocalDateTime.now());
        when(riderLocationMapper.selectOne(any())).thenReturn(dbLoc);

        Map<String, Object> latest = svc.latest(15L);
        assertNotNull(latest);
        assertEquals(113.321, (Double) latest.get("lng"), 1e-6);
        assertEquals(23.131, (Double) latest.get("lat"), 1e-6);
        assertEquals(1797000000123L, latest.get("ts"));
    }

    @Test
    @DisplayName("P1-A.8: 普通街道地址 normalizeCity 返回 null，cityOf 顺利走坐标推算")
    void bidHallCityExtractionFallsBackToCoords() {
        BidHallService svc = new BidHallService(
                hallOfferMapper, hallWinnerMapper, merchantMapper, dishMapper,
                trafficMapper, ordersMapper, sysConfigService);

        assertNull(svc.normalizeCity("建设路富和海岸城88号"));
        assertNull(svc.normalizeCity("农贸市场北门12号"));
        assertEquals("广州市", svc.normalizeCity("广州"));
        assertEquals("广州市", svc.normalizeCity("广东省广州市海珠区阅江路"));

        Merchant m = new Merchant();
        m.setAddress("建设路富和海岸城88号");
        m.setLng(new BigDecimal("113.32"));
        m.setLat(new BigDecimal("23.12"));
        assertEquals("广州市", svc.cityOf(m));
    }

    @Test
    @DisplayName("P1-#10: Redis 异常时验证码校验 fail-closed 拒绝放行")
    void authCaptchaFailClosedOnRedisError() {
        AuthService auth = new AuthService(
                userMapper, merchantMapper, riderMapper, jwtUtil,
                tokenBlacklistService, sysConfigService, redis);
        when(sysConfigService.get(AuthService.KEY_CAPTCHA_ENABLED)).thenReturn("true");
        when(redis.opsForValue()).thenReturn(valueOps);
        when(valueOps.get(startsWith("auth:captcha:"))).thenThrow(new RuntimeException("redis down"));

        BizException ex = assertThrows(BizException.class,
                () -> auth.login("13800000001", "123456", false, "cid-1", "ABCD"));
        assertEquals(ResultCode.SYSTEM_ERROR, ex.getCode());
    }

    @Test
    @DisplayName("P1-#10: WS 非法坐标 (0,0) 与越界坐标被丢弃")
    void wsLocationReportDropsInvalidCoordinates() throws Exception {
        WaimaiWsHandler handler = new WaimaiWsHandler(trackService, orderService, wsPusher);
        WebSocketSession session = mock(WebSocketSession.class);
        Map<String, Object> attrs = new HashMap<>();
        attrs.put("userId", 99L);
        attrs.put("role", "RIDER");
        when(session.getAttributes()).thenReturn(attrs);
        when(session.isOpen()).thenReturn(false);

        handler.handleMessage(session, new TextMessage("{\"type\":\"LOCATION_REPORT\",\"lng\":0,\"lat\":0}"));
        handler.handleMessage(session, new TextMessage("{\"type\":\"LOCATION_REPORT\",\"lng\":200,\"lat\":23.1}"));
        handler.handleMessage(session, new TextMessage("{\"type\":\"LOCATION_REPORT\",\"lng\":\"bad\",\"lat\":23.1}"));
        verify(trackService, never()).report(anyLong(), anyDouble(), anyDouble(), any());

        handler.handleMessage(session, new TextMessage("{\"type\":\"LOCATION_REPORT\",\"lng\":113.32,\"lat\":23.12}"));
        verify(trackService).report(99L, 113.32, 23.12, null);
    }

    @Test
    @DisplayName("P1-#10: 模拟支付回调在生产开关关闭时返回 403 拒绝")
    void paymentControllerBlocksMockNotifyWhenDisabled() {
        PaymentController controller = new PaymentController(paymentService, walletService);
        ReflectionTestUtils.setField(controller, "mockNotifyEnabled", false);

        R<Void> res = controller.mockNotify(Map.of("tradeNo", "MOCK12345"), null);
        assertEquals(ResultCode.FORBIDDEN, res.getCode());
        verify(paymentService, never()).handleNotify(anyString());
        verify(walletService, never()).handleNotify(anyString());
    }

    @Test
    @DisplayName("P1-#10: 定时任务未抢到 Redis 分布式锁时跳过执行")
    void scheduleJobSkipsWhenDistributedLockHeldByAnotherNode() {
        ScheduleJobs jobs = new ScheduleJobs(
                userBehaviorMapper, dishMapper, dishSalesDailyMapper, orderItemMapper,
                ordersMapper, riderMapper, bidCampaignMapper, userCouponMapper, couponMapper,
                redis, orderService, trackService, bidHallService, wsPusher,
                behaviorStatsService, sysConfigService);

        when(redis.opsForValue()).thenReturn(valueOps);
        String todayKey = "waimai:job:lock:daily_reset:" + java.time.LocalDate.now(java.time.ZoneId.of("Asia/Shanghai"));
        when(valueOps.setIfAbsent(eq(todayKey), anyString(), any(Duration.class)))
                .thenReturn(Boolean.FALSE);

        jobs.resetBidBudget();
        verify(bidCampaignMapper, never()).update(any(), any());
    }

    @Test
    @DisplayName("收尾补丁: 零点定时任务带分布式锁清零骑手今日单量")
    void resetRiderTodayOrdersUsesDistributedLockAndResetsNonZeroRows() {
        ScheduleJobs jobs = new ScheduleJobs(
                userBehaviorMapper, dishMapper, dishSalesDailyMapper, orderItemMapper,
                ordersMapper, riderMapper, bidCampaignMapper, userCouponMapper, couponMapper,
                redis, orderService, trackService, bidHallService, wsPusher,
                behaviorStatsService, sysConfigService);

        when(redis.opsForValue()).thenReturn(valueOps);
        String todayKey = "waimai:job:lock:daily_reset:" + java.time.LocalDate.now(java.time.ZoneId.of("Asia/Shanghai"));
        when(valueOps.setIfAbsent(eq(todayKey), anyString(), any(Duration.class)))
                .thenReturn(Boolean.TRUE);
        when(riderMapper.update(isNull(), any())).thenReturn(3);

        jobs.resetRiderTodayOrders();
        verify(riderMapper, times(1)).update(isNull(), any());
    }
}
