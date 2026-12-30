package com.waimai.service;

import com.waimai.common.exception.BizException;
import com.waimai.common.result.ResultCode;
import com.waimai.common.util.RateLimitUtil;
import com.waimai.dto.WebDTO;
import com.waimai.entity.Dish;
import com.waimai.entity.Merchant;
import com.waimai.entity.Rider;
import com.waimai.mapper.CouponMapper;
import com.waimai.mapper.DishMapper;
import com.waimai.mapper.MerchantMapper;
import com.waimai.mapper.OrdersMapper;
import com.waimai.mapper.ReviewMapper;
import com.waimai.mapper.RiderMapper;
import com.waimai.mapper.UserCouponMapper;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.HashOperations;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class Round2SecurityAndValidationTest {

    @Mock private StringRedisTemplate redis;
    @Mock private DishMapper dishMapper;
    @Mock private MerchantMapper merchantMapper;
    @Mock private PricingService pricingService;
    @InjectMocks private CartService cartService;

    @Mock private CouponMapper couponMapper;
    @Mock private UserCouponMapper userCouponMapper;
    @InjectMocks private CouponService couponService;

    @Mock private ReviewMapper reviewMapper;
    @Mock private OrdersMapper ordersMapper;
    @Mock private AiService aiService;
    @Mock private MerchantService merchantService;
    @InjectMocks private ReviewService reviewService;

    @Mock private RiderMapper riderMapper;
    @InjectMocks private RiderService riderService;

    @Test
    @DisplayName("购物车：拒绝负数加购、未审核商户加购与超库存加购")
    @SuppressWarnings("unchecked")
    void cartAdd_rejectsNegativeUnapprovedAndOverStock() {
        // 1. 负数数量拦截
        BizException neg = assertThrows(BizException.class, () -> cartService.add(1L, 10L, -3, null));
        assertEquals(ResultCode.PARAM_ERROR, neg.getCode());

        // 2. 未审核商户拦截
        Dish d = new Dish();
        d.setId(10L);
        d.setMerchantId(100L);
        d.setName("烧鹅饭");
        d.setPrice(new BigDecimal("32.00"));
        d.setStatus(1);
        d.setStock(2);
        Merchant pendingM = new Merchant();
        pendingM.setId(100L);
        pendingM.setAuditStatus(0);
        pendingM.setOpenStatus(1);
        when(dishMapper.selectById(10L)).thenReturn(d);
        when(merchantMapper.selectById(100L)).thenReturn(pendingM);
        assertThrows(BizException.class, () -> cartService.add(1L, 10L, 1, null));

        // 3. 超库存拦截
        pendingM.setAuditStatus(1);
        HashOperations<String, Object, Object> hashOps = mock(HashOperations.class);
        when(redis.opsForHash()).thenReturn(hashOps);
        when(hashOps.get(anyString(), any())).thenReturn("{\"quantity\":1}");
        BizException over = assertThrows(BizException.class, () -> cartService.add(1L, 10L, 5, null));
        assertEquals(ResultCode.STOCK_NOT_ENOUGH, over.getCode());
    }

    @Test
    @DisplayName("优惠券创建：校验非法满减/时间区间，并兼容 ISO-T 时间格式")
    void couponCreate_validatesBoundsAndParsesIsoTime() {
        WebDTO.CouponReq badDiscount = new WebDTO.CouponReq();
        badDiscount.setName("非法满减");
        badDiscount.setType(1);
        badDiscount.setThresholdAmount(20.0);
        badDiscount.setDiscountAmount(25.0);
        badDiscount.setStartTime("2026-12-01 00:00:00");
        badDiscount.setEndTime("2026-12-31 23:59:59");
        assertThrows(BizException.class, () -> couponService.create(1L, badDiscount));

        WebDTO.CouponReq badTime = new WebDTO.CouponReq();
        badTime.setName("倒挂时间");
        badTime.setType(1);
        badTime.setThresholdAmount(30.0);
        badTime.setDiscountAmount(5.0);
        badTime.setStartTime("2026-12-31 00:00:00");
        badTime.setEndTime("2026-12-01 00:00:00");
        assertThrows(BizException.class, () -> couponService.create(1L, badTime));

        WebDTO.CouponReq okReq = new WebDTO.CouponReq();
        okReq.setName("ISO格式满30减5");
        okReq.setType(1);
        okReq.setThresholdAmount(30.0);
        okReq.setDiscountAmount(5.0);
        okReq.setTotalCount(100);
        okReq.setPerUserLimit(2);
        okReq.setStartTime("2026-12-01T00:00:00");
        okReq.setEndTime("2027-03-31T23:59:59");
        couponService.create(1L, okReq);
        verify(couponMapper).insert(any());
    }

    @Test
    @DisplayName("商家回复评价：拦截空白回复")
    void reviewReply_rejectsBlankContent() {
        assertThrows(BizException.class, () -> reviewService.reply(2L, 99L, "   "));
    }

    @Test
    @DisplayName("骑手上线：未通过平台审核的骑手不能切到接单态")
    void riderSetOnline_blocksUnapprovedRider() {
        Rider r = new Rider();
        r.setId(50L);
        r.setUserId(500L);
        r.setAuditStatus(0);
        r.setWorkStatus(0);
        when(riderMapper.selectOne(any())).thenReturn(r);
        assertThrows(BizException.class, () -> riderService.setOnline(500L, true));
    }

    @Test
    @DisplayName("限流客户端 IP：公网直连忽略伪造 XFF，可信代理才采信 XFF")
    void rateLimitClientIp_onlyTrustsProxyHeadersFromPrivateOrLoopback() {
        HttpServletRequest direct = mock(HttpServletRequest.class);
        when(direct.getRemoteAddr()).thenReturn("203.0.113.9");
        assertEquals("203.0.113.9", RateLimitUtil.clientIp(direct));

        HttpServletRequest proxied = mock(HttpServletRequest.class);
        when(proxied.getRemoteAddr()).thenReturn("127.0.0.1");
        when(proxied.getHeader("X-Real-IP")).thenReturn(null);
        when(proxied.getHeader("X-Forwarded-For")).thenReturn("198.51.100.7, 10.0.0.1");
        assertEquals("198.51.100.7", RateLimitUtil.clientIp(proxied));
    }
}
