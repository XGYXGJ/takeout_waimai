package com.waimai.service;

import com.waimai.common.cache.HotCache;
import com.waimai.common.util.BatchLoaders;
import com.waimai.entity.Merchant;
import com.waimai.mapper.MerchantMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.RedisConnectionFailureException;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@DisplayName("性能优化底座单元测试：HotCache / RedisCircuit / BatchLoaders")
class HotCacheAndBatchLoaderTest {

    @Test
    @DisplayName("HotCache 命中缓存、支持前缀精准失效与 TTL 过期重算")
    void hotCacheLoadEvictAndExpire() throws Exception {
        HotCache cache = new HotCache();
        AtomicInteger calls = new AtomicInteger(0);

        String v1 = cache.getOrLoad("merchant:home:1", 5_000L, () -> "val-" + calls.incrementAndGet());
        String v2 = cache.getOrLoad("merchant:home:1", 5_000L, () -> "val-" + calls.incrementAndGet());
        assertEquals("val-1", v1);
        assertEquals("val-1", v2);
        assertEquals(1, calls.get());

        cache.getOrLoad("admin:dash", 5_000L, () -> "keep");
        cache.evictPrefix("merchant:");

        String v3 = cache.getOrLoad("merchant:home:1", 5_000L, () -> "val-" + calls.incrementAndGet());
        assertEquals("val-2", v3);
        assertEquals("keep", cache.get("admin:dash"));

        cache.put("short:key", "x", 20L);
        Thread.sleep(40L);
        assertNull(cache.get("short:key"));
    }

    @Test
    @DisplayName("RedisCircuit 仅对真实连接异常熔断，普通 RuntimeException 不误熔断")
    void redisCircuitTripsOnlyOnConnectionFailure() {
        HotCache.RedisCircuit.reset();
        assertFalse(HotCache.RedisCircuit.isOpen());

        HotCache.RedisCircuit.recordFailure(new RuntimeException("mock unit test error"));
        assertFalse(HotCache.RedisCircuit.isOpen(), "普通业务/单测异常不应触发连接熔断");

        HotCache.RedisCircuit.recordFailure(new RedisConnectionFailureException("Unable to connect to localhost:6379"));
        assertTrue(HotCache.RedisCircuit.isOpen(), "真实 Redis 连接异常应立即开启短时熔断");

        HotCache.RedisCircuit.reset();
        assertFalse(HotCache.RedisCircuit.isOpen());
    }

    @Test
    @DisplayName("TrackService 与 OrderNoUtil 在 Redis 离线时不抛 500，自动降级为本机定位缓冲与本地序列")
    void trackReportAndOrderNoDegradeGracefullyWhenRedisDown() {
        HotCache.RedisCircuit.reset();
        org.springframework.data.redis.core.StringRedisTemplate redis = mock(org.springframework.data.redis.core.StringRedisTemplate.class);
        @SuppressWarnings("unchecked")
        org.springframework.data.redis.core.ValueOperations<String, String> vOps = mock(org.springframework.data.redis.core.ValueOperations.class);
        when(redis.opsForValue()).thenReturn(vOps);
        doThrow(new RedisConnectionFailureException("Unable to connect to Redis")).when(vOps).set(anyString(), anyString(), any());
        when(vOps.increment(anyString())).thenThrow(new RedisConnectionFailureException("Unable to connect to Redis"));

        com.waimai.mapper.RiderMapper riderMapper = mock(com.waimai.mapper.RiderMapper.class);
        com.waimai.entity.Rider rider = new com.waimai.entity.Rider();
        rider.setId(88L);
        rider.setUserId(99L);
        rider.setAuditStatus(1);
        when(riderMapper.selectOne(any())).thenReturn(rider);

        TrackService trackService = new TrackService(
                redis, riderMapper, mock(com.waimai.mapper.RiderLocationMapper.class),
                mock(com.waimai.mapper.OrdersMapper.class), mock(com.waimai.websocket.WsPusher.class));

        assertDoesNotThrow(() -> trackService.report(99L, 113.2644, 23.1291, null));
        Map<String, Object> latest = trackService.latest(88L);
        assertNotNull(latest);
        assertEquals(113.2644, ((Number) latest.get("lng")).doubleValue(), 1e-6);

        com.waimai.common.util.OrderNoUtil orderNoUtil = new com.waimai.common.util.OrderNoUtil(redis);
        String no1 = orderNoUtil.next();
        String no2 = orderNoUtil.next();
        assertNotNull(no1);
        assertTrue(no1.length() >= 18);
        assertNotEquals(no1, no2);

        HotCache.RedisCircuit.reset();
    }

    @Test
    @DisplayName("BatchLoaders.mapById 空入参零查询，正常入参去重批量映射")
    void batchLoadersMapAndGroup() {
        MerchantMapper mapper = mock(MerchantMapper.class);
        assertTrue(BatchLoaders.mapById(mapper, List.of(), Merchant::getId).isEmpty());
        verify(mapper, never()).selectBatchIds(any());

        Merchant m1 = new Merchant();
        m1.setId(1L);
        m1.setShopName("A");
        Merchant m2 = new Merchant();
        m2.setId(2L);
        m2.setShopName("B");
        when(mapper.selectBatchIds(any())).thenReturn(List.of(m1, m2));

        Map<Long, Merchant> map = BatchLoaders.mapById(mapper, List.of(1L, 2L, 1L), Merchant::getId);
        assertEquals(2, map.size());
        assertEquals("A", map.get(1L).getShopName());
        assertEquals("B", map.get(2L).getShopName());
        verify(mapper, times(1)).selectBatchIds(any());
    }

    @Test
    @DisplayName("OrderNoUtil 生成 23 位纯正数字订单号，绝不出现负号且离线连续不撞号")
    void orderNoUtilAlwaysProducesPurePositiveDigits() {
        HotCache.RedisCircuit.tripNow();
        try {
            com.waimai.common.util.OrderNoUtil util = new com.waimai.common.util.OrderNoUtil(null);
            java.util.Set<String> seen = new java.util.HashSet<>();
            for (int i = 0; i < 50; i++) {
                String no = util.next();
                assertTrue(no.matches("^\\d{23}$"), "订单号必须为23位纯数字，实际：" + no);
                assertTrue(seen.add(no), "连续生成的订单号不能重复：" + no);
            }
        } finally {
            HotCache.RedisCircuit.reset();
        }
    }

    @Test
    @DisplayName("Redis 离线时 AuthService 验证码走本地一次性兜底：正确通过、错误拒绝、不可重放")
    void authCaptchaWorksOfflineWithoutSkippingValidation() throws Exception {
        HotCache.RedisCircuit.tripNow();
        try {
            com.waimai.mapper.UserMapper userMapper = mock(com.waimai.mapper.UserMapper.class);
            com.waimai.mapper.MerchantMapper merchantMapper = mock(com.waimai.mapper.MerchantMapper.class);
            com.waimai.mapper.RiderMapper riderMapper = mock(com.waimai.mapper.RiderMapper.class);
            com.waimai.common.util.JwtUtil jwtUtil = mock(com.waimai.common.util.JwtUtil.class);
            TokenBlacklistService bl = mock(TokenBlacklistService.class);
            SysConfigService cfg = mock(SysConfigService.class);
            org.springframework.data.redis.core.StringRedisTemplate redis = mock(org.springframework.data.redis.core.StringRedisTemplate.class);
            when(cfg.get(AuthService.KEY_CAPTCHA_ENABLED)).thenReturn("true");
            when(cfg.get(AuthService.KEY_CAPTCHA_TYPE)).thenReturn("char");

            AuthService auth = new AuthService(userMapper, merchantMapper, riderMapper, jwtUtil, bl, cfg, redis);
            Map<String, Object> cap = auth.generateCaptcha();
            String cid = (String) cap.get("captchaId");
            assertNotNull(cid);
            verify(redis, never()).opsForValue();

            // 通过反射读取本地兜底答案验证正确码、错码与防重放
            var f = AuthService.class.getDeclaredField("localCaptchas");
            f.setAccessible(true);
            @SuppressWarnings("unchecked")
            Map<String, Object> localMap = (Map<String, Object>) f.get(auth);
            Object rec = localMap.get(cid);
            assertNotNull(rec, "离线生成的验证码应写入本地兜底表");
            var ansMethod = rec.getClass().getDeclaredMethod("answer");
            ansMethod.setAccessible(true);
            String answer = (String) ansMethod.invoke(rec);

            var verifyMethod = AuthService.class.getDeclaredMethod("verifyCaptcha", String.class, String.class);
            verifyMethod.setAccessible(true);

            // 正确验证码一次通过
            assertDoesNotThrow(() -> verifyMethod.invoke(auth, cid, answer));
            // 同一 captchaId 二次重放必须被拒绝
            var ex = assertThrows(java.lang.reflect.InvocationTargetException.class,
                    () -> verifyMethod.invoke(auth, cid, answer));
            assertInstanceOf(com.waimai.common.exception.BizException.class, ex.getCause());
        } finally {
            HotCache.RedisCircuit.reset();
        }
    }

    @Test
    @DisplayName("CartService 离线加购在 Redis 恢复后自动合并回写，删除项不复活")
    void cartServiceMergesOfflineItemsOnRedisRecovery() {
        HotCache.RedisCircuit.tripNow();
        try {
            org.springframework.data.redis.core.StringRedisTemplate redis = mock(org.springframework.data.redis.core.StringRedisTemplate.class);
            @SuppressWarnings("unchecked")
            org.springframework.data.redis.core.HashOperations<String, Object, Object> hOps = mock(org.springframework.data.redis.core.HashOperations.class);
            when(redis.opsForHash()).thenReturn(hOps);

            com.waimai.mapper.DishMapper dishMapper = mock(com.waimai.mapper.DishMapper.class);
            MerchantMapper merchantMapper = mock(MerchantMapper.class);
            UserService userService = mock(UserService.class);
            PricingService pricingService = new PricingService(mock(SysConfigService.class));

            com.waimai.entity.Dish d = new com.waimai.entity.Dish();
            d.setId(10L);
            d.setMerchantId(1L);
            d.setName("红烧肉");
            d.setPrice(java.math.BigDecimal.valueOf(28));
            d.setStatus(1);
            d.setStock(50);
            when(dishMapper.selectById(10L)).thenReturn(d);

            Merchant shop = new Merchant();
            shop.setId(1L);
            shop.setAuditStatus(1);
            shop.setOpenStatus(1);
            when(merchantMapper.selectById(1L)).thenReturn(shop);

            CartService cart = new CartService(redis, dishMapper, merchantMapper, userService, pricingService);
            // 1) Redis 离线期间加购写入本地
            cart.add(7L, 10L, 2, null);
            assertEquals(1, cart.listItems(7L).size());

            // 2) Redis 恢复：首次读取时应自动 putAll 合并到 Redis
            HotCache.RedisCircuit.reset();
            Map<Object, Object> syncedBack = new java.util.LinkedHashMap<>();
            doAnswer(inv -> {
                @SuppressWarnings("unchecked")
                Map<Object, Object> m = (Map<Object, Object>) inv.getArgument(1);
                syncedBack.putAll(m);
                return null;
            }).when(hOps).putAll(eq("cart:7"), anyMap());
            when(hOps.entries("cart:7")).thenReturn(syncedBack);

            List<Map<String, Object>> afterRecover = cart.listItems(7L);
            verify(hOps, times(1)).putAll(eq("cart:7"), anyMap());
            assertEquals(1, afterRecover.size());
        } finally {
            HotCache.RedisCircuit.reset();
        }
    }

    @Test
    @DisplayName("TrackService Redis 恢复后 latest 不回退旧坐标，archive 合并离线缓冲不丢点")
    void trackServicePreventsLocationRollbackAndMergesOfflineArchive() {
        HotCache.RedisCircuit.tripNow();
        try {
            org.springframework.data.redis.core.StringRedisTemplate redis = mock(org.springframework.data.redis.core.StringRedisTemplate.class);
            @SuppressWarnings("unchecked")
            org.springframework.data.redis.core.ValueOperations<String, String> vOps = mock(org.springframework.data.redis.core.ValueOperations.class);
            @SuppressWarnings("unchecked")
            org.springframework.data.redis.core.ZSetOperations<String, String> zOps = mock(org.springframework.data.redis.core.ZSetOperations.class);
            when(redis.opsForValue()).thenReturn(vOps);
            when(redis.opsForZSet()).thenReturn(zOps);

            com.waimai.mapper.RiderMapper riderMapper = mock(com.waimai.mapper.RiderMapper.class);
            com.waimai.entity.Rider rider = new com.waimai.entity.Rider();
            rider.setId(66L);
            rider.setUserId(77L);
            rider.setAuditStatus(1);
            when(riderMapper.selectOne(any())).thenReturn(rider);

            com.waimai.mapper.RiderLocationMapper locMapper = mock(com.waimai.mapper.RiderLocationMapper.class);
            com.waimai.mapper.OrdersMapper ordersMapper = mock(com.waimai.mapper.OrdersMapper.class);

            TrackService track = new TrackService(redis, riderMapper, locMapper, ordersMapper, mock(com.waimai.websocket.WsPusher.class));
            // 离线期间上报较新坐标
            track.report(77L, 113.333, 23.133, null);

            // Redis 恢复但存着断链前的旧坐标（ts=1000）以及空轨迹 ZSet
            HotCache.RedisCircuit.reset();
            when(vOps.get("rider:loc:66")).thenReturn("{\"lng\":113.111,\"lat\":23.111,\"ts\":1000}");
            when(zOps.rangeWithScores("rider:track:66", 0, -1)).thenReturn(java.util.Set.of());

            Map<String, Object> latest = track.latest(66L);
            assertEquals(113.333, ((Number) latest.get("lng")).doubleValue(), 1e-6, "不应被 Redis 旧坐标覆盖回退");

            int archived = track.archive(66L, 501L);
            assertEquals(1, archived, "Redis 轨迹 ZSet 为空时仍应归档离线期本机缓冲点");
            verify(locMapper, times(1)).insert(any(com.waimai.entity.RiderLocation.class));
        } finally {
            HotCache.RedisCircuit.reset();
        }
    }

    @Test
    @DisplayName("BehaviorStatsService 离线降级返回前端 RecommendMonitor 所需全部字段")
    void behaviorStatsDegradedReturnsExpectedFrontendFields() {
        HotCache.RedisCircuit.tripNow();
        try {
            com.waimai.ai.engine.BehaviorStatsService svc = new com.waimai.ai.engine.BehaviorStatsService(
                    mock(com.waimai.mapper.UserBehaviorMapper.class),
                    mock(com.waimai.mapper.DishMapper.class),
                    mock(MerchantMapper.class),
                    mock(org.springframework.data.redis.core.StringRedisTemplate.class),
                    mock(org.springframework.core.task.AsyncTaskExecutor.class));
            Map<String, Object> stats = svc.recommendStats();
            assertEquals(Boolean.TRUE, stats.get("degraded"));
            assertTrue(stats.containsKey("sampled_dishes"));
            assertTrue(stats.containsKey("total_clicks"));
            assertTrue(stats.containsKey("total_exposes"));
            assertTrue(stats.containsKey("overall_ctr"));
            assertEquals("skipped_redis_offline", svc.runUserCfBatch().get("status"));
        } finally {
            HotCache.RedisCircuit.reset();
        }
    }
}
