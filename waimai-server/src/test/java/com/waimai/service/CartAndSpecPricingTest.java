package com.waimai.service;

import com.waimai.entity.Dish;
import com.waimai.entity.Merchant;
import com.waimai.mapper.DishMapper;
import com.waimai.mapper.MerchantMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.HashOperations;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * 菜品多规格（SKU）、店铺满减计价与多店独立购物车单元测试。
 */
@ExtendWith(MockitoExtension.class)
class CartAndSpecPricingTest {

    @Mock private SysConfigService sysConfigService;
    @Mock private StringRedisTemplate redis;
    @Mock private HashOperations<String, Object, Object> hashOps;
    @Mock private DishMapper dishMapper;
    @Mock private MerchantMapper merchantMapper;
    @Mock private UserService userService;

    private PricingService pricingService;
    private CartService cartService;
    private Map<Object, Object> fakeHash;

    @BeforeEach
    void setUp() {
        pricingService = new PricingService(sysConfigService);
        lenient().when(sysConfigService.getDouble(PricingService.KEY_BASE_FEE, 3.0)).thenReturn(3.0);
        lenient().when(sysConfigService.getDouble(PricingService.KEY_PER_KM_FEE, 1.5)).thenReturn(1.5);
        lenient().when(sysConfigService.getDouble(PricingService.KEY_FREE_DISTANCE, 1.0)).thenReturn(1.0);
        lenient().when(sysConfigService.getDouble(PricingService.KEY_MAX_FEE, 15.0)).thenReturn(15.0);

        fakeHash = new LinkedHashMap<>();
        lenient().when(redis.opsForHash()).thenReturn(hashOps);
        lenient().when(hashOps.entries(anyString())).thenAnswer(inv -> new LinkedHashMap<>(fakeHash));
        lenient().when(hashOps.get(anyString(), any())).thenAnswer(inv -> fakeHash.get(inv.getArgument(1)));
        lenient().doAnswer(inv -> {
            fakeHash.put(inv.getArgument(1), inv.getArgument(2));
            return null;
        }).when(hashOps).put(anyString(), any(), any());
        lenient().when(hashOps.delete(anyString(), any())).thenAnswer(inv -> {
            Object field = inv.getArgument(1);
            return fakeHash.remove(field) != null ? 1L : 0L;
        });

        cartService = new CartService(redis, dishMapper, merchantMapper, userService, pricingService);
    }

    @Test
    @DisplayName("店铺满减：自动匹配满足条件的最高一档，未达门槛返回 0")
    void calcFullReduction_matchesHighestTier() {
        String rules = "[{\"threshold\":30,\"reduce\":5},{\"threshold\":50,\"reduce\":12},{\"threshold\":80,\"reduce\":20}]";

        PricingService.FullReductionResult r0 = pricingService.calcFullReduction(rules, new BigDecimal("25.00"));
        assertEquals(0, BigDecimal.ZERO.compareTo(r0.reduceAmount()));
        assertNull(r0.label());

        PricingService.FullReductionResult r1 = pricingService.calcFullReduction(rules, new BigDecimal("52.00"));
        assertEquals("12.00", r1.reduceAmount().toPlainString());
        assertEquals("满50减12", r1.label());

        PricingService.FullReductionResult r2 = pricingService.calcFullReduction(rules, new BigDecimal("95.00"));
        assertEquals("20.00", r2.reduceAmount().toPlainString());
        assertEquals("满80减20", r2.label());
    }

    @Test
    @DisplayName("菜品多规格加价：按服务端配置累加，未知规格自动忽略防篡改")
    void calcSpecDelta_serverSideCalculation() {
        String specs = "[{\"name\":\"份量\",\"options\":[{\"label\":\"标准\",\"delta\":0},{\"label\":\"大份\",\"delta\":5}]},"
                + "{\"name\":\"加料\",\"options\":[{\"label\":\"加卤蛋\",\"delta\":3}]}]";

        assertEquals("8.00", pricingService.calcSpecDelta(specs, "大份 / 加卤蛋").toPlainString());
        assertEquals("0.00", pricingService.calcSpecDelta(specs, "标准").toPlainString());
        assertEquals("5.00", pricingService.calcSpecDelta(specs, "大份 / 伪造负价").toPlainString());
    }

    @Test
    @DisplayName("多店独立购物车 + 同菜品不同规格分项存储 + 按店清空互不干扰")
    @SuppressWarnings("unchecked")
    void multiMerchantAndMultiSpecCart() {
        String specs = "[{\"name\":\"份量\",\"options\":[{\"label\":\"标准\",\"delta\":0},{\"label\":\"大份\",\"delta\":4}]}]";
        Dish d1 = new Dish();
        d1.setId(3001L);
        d1.setMerchantId(2003L);
        d1.setName("招牌烧鹅饭");
        d1.setPrice(new BigDecimal("32.00"));
        d1.setSpecsJson(specs);
        d1.setStock(20);
        d1.setStatus(1);

        Dish d2 = new Dish();
        d2.setId(3002L);
        d2.setMerchantId(2004L);
        d2.setName("小炒黄牛肉");
        d2.setPrice(new BigDecimal("38.00"));
        d2.setStock(20);
        d2.setStatus(1);

        Merchant m1 = new Merchant();
        m1.setId(2003L);
        m1.setShopName("粤味烧腊饭堂");
        m1.setAuditStatus(1);
        m1.setOpenStatus(1);
        m1.setMinOrderAmount(new BigDecimal("20"));
        m1.setPackageFee(new BigDecimal("1.5"));

        Merchant m2 = new Merchant();
        m2.setId(2004L);
        m2.setShopName("湘聚楼");
        m2.setAuditStatus(1);
        m2.setOpenStatus(1);
        m2.setMinOrderAmount(new BigDecimal("20"));
        m2.setPackageFee(new BigDecimal("1.5"));

        when(dishMapper.selectById(3001L)).thenReturn(d1);
        when(dishMapper.selectById(3002L)).thenReturn(d2);
        when(merchantMapper.selectById(2003L)).thenReturn(m1);
        when(merchantMapper.selectById(2004L)).thenReturn(m2);
        when(merchantMapper.selectBatchIds(anyCollection())).thenReturn(List.of(m1, m2));

        // 同一菜品加购「标准」和「大份」两种规格，外加另一家店菜品
        cartService.add(10L, 3001L, 1, "标准");
        cartService.add(10L, 3001L, 2, "大份");
        cartService.add(10L, 3002L, 1, null);

        Map<String, Object> all = cartService.list(10L);
        assertEquals(4, all.get("totalCount"));
        List<Map<String, Object>> groups = (List<Map<String, Object>>) all.get("groups");
        assertEquals(2, groups.size());
        // 2003 店：1*32 + 2*(32+4) = 104.00
        assertEquals(0, new BigDecimal("104.00").compareTo((BigDecimal) groups.get(0).get("dishAmount")));

        // 清空 2003 店后，2004 店商品不受影响
        cartService.clearMerchant(10L, 2003L);
        assertEquals(1, fakeHash.size());
        assertTrue(fakeHash.containsKey("3002"));
    }
}
