package com.waimai.service;

import com.waimai.common.context.UserContext;
import com.waimai.common.exception.BizException;
import com.waimai.common.exception.GlobalExceptionHandler;
import com.waimai.common.result.R;
import com.waimai.common.result.ResultCode;
import com.waimai.common.util.JwtUtil;
import com.waimai.controller.RecommendController;
import com.waimai.controller.UserController;
import com.waimai.entity.BidCampaign;
import com.waimai.entity.Merchant;
import com.waimai.mapper.*;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.ResponseEntity;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.HttpRequestMethodNotSupportedException;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ExtendWith(MockitoExtension.class)
@DisplayName("P2 边界钳制、405 异常与安全/去重回归测试")
class P2BoundaryAndPerfFixTest {

    @Mock private MerchantMapper merchantMapper;
    @Mock private MerchantCategoryMapper categoryMapper;
    @Mock private DishCategoryMapper dishCategoryMapper;
    @Mock private DishMapper dishMapper;
    @Mock private CouponMapper couponMapper;
    @Mock private OrdersMapper ordersMapper;
    @Mock private OrderItemMapper orderItemMapper;
    @Mock private ReviewMapper reviewMapper;
    @Mock private UserMapper userMapper;
    @Mock private BidService bidService;
    @Mock private PricingService pricingService;
    @Mock private SysConfigService sysConfigService;
    @Mock private BidCampaignMapper bidCampaignMapper;
    @Mock private BidLogMapper bidLogMapper;
    @Mock private MerchantAdRechargeMapper rechargeMapper;
    @Mock private AiService aiService;
    @Mock private RecommendService recommendService;
    @Mock private UserService userService;
    @Mock private MerchantService merchantService;
    @Mock private org.springframework.data.redis.core.StringRedisTemplate redis;

    @AfterEach
    void clearCtx() {
        UserContext.clear();
    }

    @Test
    @DisplayName("P2-1: MerchantService.list(page=-1, size=0) 安全钳制不抛除零或负下标异常")
    void merchantListClampsNegativePageAndZeroSize() {
        MerchantService svc = new MerchantService(
                merchantMapper, categoryMapper, dishMapper, dishCategoryMapper,
                ordersMapper, orderItemMapper, userService, bidService, pricingService, couponMapper);
        when(merchantMapper.selectList(any())).thenReturn(List.of());
        when(categoryMapper.selectList(any())).thenReturn(List.of());

        Map<String, Object> res = svc.list(null, null, null, null, "score", -1, 0);
        assertNotNull(res);
        assertEquals(0, res.get("total"));
        assertEquals(0, res.get("pages"));
        assertTrue(((List<?>) res.get("records")).isEmpty());
    }

    @Test
    @DisplayName("P2-1: GET /api/user/search 触发 405 Method Not Allowed 且返回清晰 JSON 错误码")
    void methodNotAllowedReturns405WithClearPayload() throws Exception {
        GlobalExceptionHandler handler = new GlobalExceptionHandler();
        ResponseEntity<R<Void>> direct = handler.handleMethodNotSupported(
                new HttpRequestMethodNotSupportedException("GET", List.of("POST")));
        assertEquals(405, direct.getStatusCode().value());
        assertNotNull(direct.getBody());
        assertEquals(405, direct.getBody().getCode());

        // MockMvc 端到端验证 POST-only 的 /api/user/search 收到 GET 时返回 HTTP 405
        MockMvc mvc = MockMvcBuilders
                .standaloneSetup(new UserController(userService))
                .setControllerAdvice(handler)
                .build();
        mvc.perform(get("/api/user/search"))
                .andExpect(status().isMethodNotAllowed())
                .andExpect(jsonPath("$.code").value(405));
    }

    @Test
    @DisplayName("P2-1: RecommendController 参数校验与 DishService.save(null) 防护")
    void recommendAndDishParamValidation() {
        RecommendController rc = new RecommendController(aiService, recommendService);
        UserContext.set(1001L, "USER");

        assertEquals(400, rc.initPreference(null).getCode());
        assertEquals(400, rc.initPreference(Map.of("tags", "not-a-list")).getCode());
        assertEquals(400, rc.feedback(null).getCode());
        assertEquals(400, rc.feedback(Map.of("logId", "abc")).getCode());
        assertEquals(400, rc.feedback(Map.of("logId", 12, "action", "hack")).getCode());

        DishService ds = new DishService(
                dishMapper, dishCategoryMapper, merchantService, merchantMapper,
                orderItemMapper, reviewMapper, userMapper, redis);
        BizException ex = assertThrows(BizException.class, () -> ds.save(1001L, null));
        assertEquals(ResultCode.PARAM_ERROR, ex.getCode());
    }

    @Test
    @DisplayName("P2-2: JwtUtil.parseAccess 严格拒绝缺失 typ claim 的 Token")
    void jwtRejectsMissingTypClaim() {
        String secret = "p2-test-jwt-secret-key-at-least-32-bytes-long!!";
        JwtUtil jwtUtil = new JwtUtil();
        ReflectionTestUtils.setField(jwtUtil, "secret", secret);
        ReflectionTestUtils.setField(jwtUtil, "accessTtlHours", 2L);
        ReflectionTestUtils.setField(jwtUtil, "refreshTtlDays", 7L);

        // 合法 access token（带 typ=access）应通过
        String valid = jwtUtil.genAccessToken(42L, "USER");
        String[] ok = jwtUtil.parseAccess(valid);
        assertNotNull(ok);
        assertEquals("42", ok[0]);

        // 手工签发缺失 typ 的 token，parseAccess/parseRefresh 必须拒绝
        String noTyp = Jwts.builder()
                .subject("42")
                .claim("role", "USER")
                .issuedAt(new Date())
                .expiration(new Date(System.currentTimeMillis() + 60_000))
                .signWith(Keys.hmacShaKeyFor(secret.getBytes(StandardCharsets.UTF_8)))
                .compact();
        assertNull(jwtUtil.parseAccess(noTyp));
        assertNull(jwtUtil.parseRefresh(noTyp));
    }

    @Test
    @DisplayName("P2-2: BidService.adsForKeyword 按 merchantId 去重，同商家多条计划仅占 1 个广告位")
    void bidAdsDeduplicateByMerchantId() {
        BidService svc = new BidService(
                bidCampaignMapper, bidLogMapper, merchantMapper, rechargeMapper, pricingService, sysConfigService);
        when(sysConfigService.getInt("bid.cpc.max_ads_per_search", 3)).thenReturn(3);
        when(sysConfigService.getDouble("bid.cpc.min_bid", 0.01)).thenReturn(0.01);
        when(sysConfigService.getDouble("bid.cpc.max_bid", 5.00)).thenReturn(5.00);
        when(sysConfigService.getDouble("bid.cpc.default_bid", 0.30)).thenReturn(1.50);

        BidCampaign c1 = new BidCampaign();
        c1.setId(1L); c1.setMerchantId(10L); c1.setKeyword("烧腊");
        c1.setStatus(1); c1.setDailyBudget(BigDecimal.valueOf(50)); c1.setTodaySpent(BigDecimal.ZERO);
        BidCampaign c2 = new BidCampaign();
        c2.setId(2L); c2.setMerchantId(10L); c2.setKeyword("烧腊饭");
        c2.setStatus(1); c2.setDailyBudget(BigDecimal.valueOf(50)); c2.setTodaySpent(BigDecimal.ZERO);
        BidCampaign c3 = new BidCampaign();
        c3.setId(3L); c3.setMerchantId(20L); c3.setKeyword("烧腊");
        c3.setStatus(1); c3.setDailyBudget(BigDecimal.valueOf(50)); c3.setTodaySpent(BigDecimal.ZERO);
        when(bidCampaignMapper.selectList(any())).thenReturn(List.of(c1, c2, c3));

        Merchant m1 = new Merchant();
        m1.setId(10L); m1.setAuditStatus(1); m1.setOpenStatus(1);
        m1.setAdBalance(BigDecimal.valueOf(100)); m1.setRating(BigDecimal.valueOf(4.9)); m1.setMonthlySales(500);
        Merchant m2 = new Merchant();
        m2.setId(20L); m2.setAuditStatus(1); m2.setOpenStatus(1);
        m2.setAdBalance(BigDecimal.valueOf(100)); m2.setRating(BigDecimal.valueOf(4.7)); m2.setMonthlySales(300);
        when(merchantMapper.selectBatchIds(any())).thenReturn(List.of(m1, m2));

        List<Map<String, Object>> ads = svc.adsForKeyword("烧腊", null, null, null);
        assertEquals(2, ads.size(), "同商家两条计划必须去重，最终应仅返回 2 家不同商家");
        Set<Object> mids = new HashSet<>();
        ads.forEach(a -> mids.add(a.get("merchantId")));
        assertEquals(Set.of(10L, 20L), mids);
    }
}
