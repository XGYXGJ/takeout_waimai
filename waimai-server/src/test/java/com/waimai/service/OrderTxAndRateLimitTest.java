package com.waimai.service;

import com.waimai.client.PaymentClient;
import com.waimai.common.util.OrderNoUtil;
import com.waimai.common.util.RateLimitUtil;
import com.waimai.config.RabbitMQConfig;
import com.waimai.dto.WebDTO;
import com.waimai.entity.Address;
import com.waimai.entity.Dish;
import com.waimai.entity.Merchant;
import com.waimai.entity.Orders;
import com.waimai.mapper.*;
import com.waimai.websocket.WsPusher;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.data.redis.core.HashOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@DisplayName("OrderService 事务同步器（提交发MQ/回滚防重复补Redis）与 RateLimitUtil 原子 Lua 单测")
class OrderTxAndRateLimitTest {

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
    @Mock private HashOperations<String, Object, Object> hashOps;
    @Mock private RabbitTemplate rabbitTemplate;
    @Mock private ShopTrafficService shopTrafficService;
    @Mock private SysConfigService sysConfigService;

    private OrderService orderService;

    @BeforeEach
    void setUp() {
        orderService = new OrderService(
                ordersMapper, orderItemMapper, statusLogMapper, merchantMapper, dishMapper,
                addressMapper, userMapper, riderMapper, paymentMapper, behaviorMapper,
                reviewMapper, chatSessionMapper, chatMessageMapper, cartService, couponService,
                userService, pricingService, notificationService, imService, wsPusher,
                orderNoUtil, paymentClient, redis, rabbitTemplate, shopTrafficService, sysConfigService
        );
    }

    @AfterEach
    void tearDown() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
        TransactionSynchronizationManager.setActualTransactionActive(false);
    }

    private WebDTO.OrderCreateReq stubCreateFixtures(Long userId, Long merchantId, Long dishId, String token) {
        lenient().when(redis.opsForValue()).thenReturn(valueOps);
        lenient().when(redis.opsForHash()).thenReturn(hashOps);
        lenient().when(valueOps.setIfAbsent(anyString(), anyString(), any())).thenReturn(true);

        Merchant m = new Merchant();
        m.setId(merchantId);
        m.setShopName("测试餐馆");
        m.setOpenStatus(1);
        m.setAuditStatus(1);
        m.setMinOrderAmount(new BigDecimal("10.00"));
        m.setPackageFee(new BigDecimal("1.00"));
        lenient().when(merchantMapper.selectById(merchantId)).thenReturn(m);

        Address addr = new Address();
        addr.setId(9L);
        addr.setUserId(userId);
        addr.setContact("张三");
        addr.setPhone("13800000001");
        addr.setDetail("软件园 A 座");
        lenient().when(addressMapper.selectById(9L)).thenReturn(addr);

        // 购物车包含 1 道菜（dishId，2 份）
        Map<String, Object> cartItem = new java.util.LinkedHashMap<>();
        cartItem.put("merchantId", merchantId);
        cartItem.put("dishId", dishId);
        cartItem.put("dishName", "招牌炒饭");
        cartItem.put("price", new BigDecimal("18.00"));
        cartItem.put("quantity", 2);
        cartItem.put("image", "");
        lenient().when(cartService.listItems(userId)).thenReturn(List.of(cartItem));

        Dish dish = new Dish();
        dish.setId(dishId);
        dish.setMerchantId(merchantId);
        dish.setName("招牌炒饭");
        dish.setPrice(new BigDecimal("18.00"));
        dish.setStock(10);
        dish.setStatus(1);
        lenient().when(dishMapper.selectById(dishId)).thenReturn(dish);
        lenient().when(dishMapper.update(isNull(), any())).thenReturn(1);

        // Redis Lua：扣库存返回 0（成功），回补库存返回 10
        lenient().when(redis.execute(any(RedisScript.class), eq(List.of("dish:stock:" + dishId)), eq("2")))
                .thenReturn(0L);

        lenient().when(pricingService.inRange(any(), any())).thenReturn(true);
        lenient().when(pricingService.calcSpecDelta(any(), any())).thenReturn(BigDecimal.ZERO);
        lenient().when(pricingService.calcFullReduction(any(), any()))
                .thenReturn(new PricingService.FullReductionResult(BigDecimal.ZERO, ""));
        lenient().when(pricingService.deliveryFee(anyDouble())).thenReturn(new BigDecimal("3.00"));
        lenient().when(pricingService.split(any(), any(), any(), any()))
                .thenReturn(new PricingService.IncomeSplit(
                        new BigDecimal("0.10"), new BigDecimal("0.05"),
                        new BigDecimal("33.30"), new BigDecimal("2.85"),
                        new BigDecimal("3.85"), new BigDecimal("40.00")));

        lenient().when(orderNoUtil.next()).thenReturn("WM202612160001");
        lenient().doAnswer(inv -> {
            Orders o = inv.getArgument(0);
            o.setId(888L);
            return 1;
        }).when(ordersMapper).insert(any(Orders.class));

        WebDTO.OrderCreateReq req = new WebDTO.OrderCreateReq();
        req.setMerchantId(merchantId);
        req.setAddressId(9L);
        req.setClientToken(token);
        return req;
    }

    @Test
    @DisplayName("下单事务正常提交：仅在 afterCommit 后才发 MQ 延迟消息与清空购物车，且不回补 Redis")
    void createOrder_sendsMqAndClearsCartOnlyAfterCommit() {
        WebDTO.OrderCreateReq req = stubCreateFixtures(1L, 10L, 101L, "tok-commit-1");

        TransactionSynchronizationManager.initSynchronization();
        TransactionSynchronizationManager.setActualTransactionActive(true);

        Map<String, Object> result = orderService.create(1L, req);
        assertEquals(888L, result.get("orderId"));

        // 事务尚未提交前：绝对不能提前发 MQ 或清购物车
        verify(rabbitTemplate, never()).convertAndSend(anyString(), anyString(), anyString());
        verify(cartService, never()).clearMerchant(anyLong(), anyLong());

        // 模拟 Spring 事务成功提交，依次触发 afterCommit 与 afterCompletion(STATUS_COMMITTED)
        List<TransactionSynchronization> syncs = TransactionSynchronizationManager.getSynchronizations();
        syncs.forEach(TransactionSynchronization::afterCommit);
        syncs.forEach(s -> s.afterCompletion(TransactionSynchronization.STATUS_COMMITTED));

        verify(rabbitTemplate, times(1)).convertAndSend(
                eq(RabbitMQConfig.DELAY_EXCHANGE), eq(RabbitMQConfig.DELAY_ROUTING_KEY), eq("888"));
        verify(cartService, times(1)).clearMerchant(1L, 10L);
        // 正常提交：Redis execute 仅扣减 1 次（无回补），幂等锁不释放
        verify(redis, times(1)).execute(any(RedisScript.class), eq(List.of("dish:stock:101")), eq("2"));
        verify(redis, never()).delete("order:idem:1:tok-commit-1");
    }

    @Test
    @DisplayName("下单在 COMMIT 阶段失败回滚：不发脏 MQ、不清购物车、仅回补 1 次 Redis 库存并释放幂等锁")
    void createOrder_commitRollback_restoresRedisOnceAndNoDirtyMq() {
        WebDTO.OrderCreateReq req = stubCreateFixtures(1L, 10L, 101L, "tok-rollback-commit");

        TransactionSynchronizationManager.initSynchronization();
        TransactionSynchronizationManager.setActualTransactionActive(true);

        orderService.create(1L, req);

        // 模拟 COMMIT 失败回滚：不走 afterCommit，仅触发 afterCompletion(STATUS_ROLLED_BACK)
        List<TransactionSynchronization> syncs = TransactionSynchronizationManager.getSynchronizations();
        syncs.forEach(s -> s.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK));

        // 绝不发脏 MQ、绝不误清购物车
        verify(rabbitTemplate, never()).convertAndSend(anyString(), anyString(), anyString());
        verify(cartService, never()).clearMerchant(anyLong(), anyLong());
        // dishMapper.update 仅在扣库存时调用 1 次（回滚时不额外加 DB，防止 MySQL 自动回滚后再加一次）
        verify(dishMapper, times(1)).update(isNull(), any());
        // Redis execute 总计 2 次：扣减 1 次 + 回补 1 次
        verify(redis, times(2)).execute(any(RedisScript.class), eq(List.of("dish:stock:101")), eq("2"));
        // 幂等锁被释放
        verify(redis, times(1)).delete("order:idem:1:tok-rollback-commit");
    }

    @Test
    @DisplayName("下单方法内抛异常触发事务回滚：catch 不重复回补，仅在 afterCompletion 精准回补 1 次 Redis")
    void createOrder_innerExceptionWithActiveTx_restoresRedisExactlyOnce() {
        WebDTO.OrderCreateReq req = stubCreateFixtures(1L, 10L, 101L, "tok-inner-ex");
        doThrow(new RuntimeException("模拟落库异常")).when(ordersMapper).insert(any(Orders.class));

        TransactionSynchronizationManager.initSynchronization();
        TransactionSynchronizationManager.setActualTransactionActive(true);

        assertThrows(RuntimeException.class, () -> orderService.create(1L, req));

        // 异常刚抛出、事务回调尚未执行前：Redis 仅调用过 1 次（扣减），说明没有在 catch 中提前回补
        verify(redis, times(1)).execute(any(RedisScript.class), eq(List.of("dish:stock:101")), eq("2"));
        verify(redis, never()).delete("order:idem:1:tok-inner-ex");

        // 事务管理器回滚触发 afterCompletion(STATUS_ROLLED_BACK)
        List<TransactionSynchronization> syncs = TransactionSynchronizationManager.getSynchronizations();
        syncs.forEach(s -> s.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK));

        // Redis 总计 2 次（扣减 1 次 + 回补 1 次），彻底避免重复回补
        verify(redis, times(2)).execute(any(RedisScript.class), eq(List.of("dish:stock:101")), eq("2"));
        verify(dishMapper, times(1)).update(isNull(), any());
        verify(redis, times(1)).delete("order:idem:1:tok-inner-ex");
        verify(rabbitTemplate, never()).convertAndSend(anyString(), anyString(), anyString());
    }

    @Test
    @DisplayName("RateLimitUtil 使用单条原子 Lua 脚本完成计数与 TTL 设置，并在 Redis 故障时降级放行")
    void rateLimitUtil_usesSingleAtomicLuaScript() {
        RateLimitUtil rateLimitUtil = new RateLimitUtil(redis);

        when(redis.execute(any(RedisScript.class), eq(List.of("rl:login:1.2.3.4")), eq("60")))
                .thenReturn(1L, 5L, 6L);

        assertTrue(rateLimitUtil.allow("rl:login:1.2.3.4", 5, 60));
        assertTrue(rateLimitUtil.allow("rl:login:1.2.3.4", 5, 60));
        assertFalse(rateLimitUtil.allow("rl:login:1.2.3.4", 5, 60));

        // 验证全程仅走单条 Lua execute，不调用分离的 opsForValue().increment 或 redis.expire
        verify(redis, times(3)).execute(any(RedisScript.class), eq(List.of("rl:login:1.2.3.4")), eq("60"));
        verify(redis, never()).opsForValue();
        verify(redis, never()).expire(anyString(), any());

        // Redis 不可用时降级放行
        when(redis.execute(any(RedisScript.class), eq(List.of("rl:login:err")), eq("60")))
                .thenThrow(new RuntimeException("redis down"));
        assertTrue(rateLimitUtil.allow("rl:login:err", 5, 60));
    }
}
