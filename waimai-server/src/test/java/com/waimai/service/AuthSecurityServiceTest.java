package com.waimai.service;

import com.waimai.common.exception.BizException;
import com.waimai.common.result.ResultCode;
import com.waimai.common.util.JwtUtil;
import com.waimai.entity.Merchant;
import com.waimai.entity.Rider;
import com.waimai.entity.User;
import com.waimai.mapper.MerchantMapper;
import com.waimai.mapper.RiderMapper;
import com.waimai.mapper.UserMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Duration;
import java.util.Date;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * 账号安全闭环与若依风格验证码开关单元测试：
 * 覆盖开关启停、math/char 双模式、连续失败锁定、改密吊销全端历史 Token、主动登出拉黑及刷新拒收。
 */
@ExtendWith(MockitoExtension.class)
class AuthSecurityServiceTest {

    @Mock private UserMapper userMapper;
    @Mock private MerchantMapper merchantMapper;
    @Mock private RiderMapper riderMapper;
    @Mock private TokenBlacklistService tokenBlacklistService;
    @Mock private SysConfigService sysConfigService;
    @Mock private StringRedisTemplate redis;
    @Mock private ValueOperations<String, String> valueOps;

    private JwtUtil jwtUtil;
    private AuthService authService;
    private final BCryptPasswordEncoder encoder = new BCryptPasswordEncoder();

    @BeforeEach
    void setUp() {
        jwtUtil = new JwtUtil();
        ReflectionTestUtils.setField(jwtUtil, "secret", "unit-test-jwt-secret-key-0123456789abcdef0123456789");
        ReflectionTestUtils.setField(jwtUtil, "accessTtlHours", 2L);
        ReflectionTestUtils.setField(jwtUtil, "refreshTtlDays", 7L);

        lenient().when(redis.opsForValue()).thenReturn(valueOps);
        lenient().when(sysConfigService.get(AuthService.KEY_CAPTCHA_ENABLED)).thenReturn("true");
        lenient().when(sysConfigService.get(AuthService.KEY_CAPTCHA_TYPE)).thenReturn("math");
        authService = new AuthService(
                userMapper, merchantMapper, riderMapper, jwtUtil,
                tokenBlacklistService, sysConfigService, redis
        );
    }

    @Test
    @DisplayName("开启验证码时生成若依风格 math 与 char 两种 SVG 验证码并写入 Redis")
    void generateCaptcha_mathAndChar() {
        Map<String, Object> mathCap = authService.generateCaptcha();
        assertEquals(Boolean.TRUE, mathCap.get("captchaEnabled"));
        assertEquals("math", mathCap.get("captchaType"));
        assertNotNull(mathCap.get("captchaId"));
        assertTrue(String.valueOf(mathCap.get("image")).startsWith("data:image/svg+xml;base64,"));

        when(sysConfigService.get(AuthService.KEY_CAPTCHA_TYPE)).thenReturn("char");
        Map<String, Object> charCap = authService.generateCaptcha();
        assertEquals(Boolean.TRUE, charCap.get("captchaEnabled"));
        assertEquals("char", charCap.get("captchaType"));
        assertTrue(String.valueOf(charCap.get("image")).startsWith("data:image/svg+xml;base64,"));
        verify(valueOps, times(2)).set(startsWith("auth:captcha:"), anyString(), eq(Duration.ofMinutes(5)));
    }

    @Test
    @DisplayName("管理端关闭验证码开关时返回 captchaEnabled=false 且登录免验证码")
    void captchaDisabled_skipsVerification() {
        when(sysConfigService.get(AuthService.KEY_CAPTCHA_ENABLED)).thenReturn("false");
        Map<String, Object> cap = authService.generateCaptcha();
        assertEquals(Boolean.FALSE, cap.get("captchaEnabled"));
        assertNull(cap.get("image"));

        // 预览模式（preview=true）即使关闭开关也返回样式图供管理端预览
        Map<String, Object> preview = authService.generateCaptcha(true);
        assertEquals(Boolean.FALSE, preview.get("captchaEnabled"));
        assertTrue(String.valueOf(preview.get("image")).startsWith("data:image/svg+xml;base64,"));

        User u = new User();
        u.setId(101L);
        u.setPhone("13800000001");
        u.setRole("USER");
        u.setStatus(1);
        u.setPasswordHash(encoder.encode("123456"));
        when(userMapper.selectOne(any())).thenReturn(u);

        Map<String, Object> res = authService.login("13800000001", "123456", false, null, null);
        assertNotNull(res.get("accessToken"));
    }

    @Test
    @DisplayName("开启验证码开关时未传验证码直接拒绝登录")
    void login_requiresCaptchaWhenEnabled() {
        BizException ex = assertThrows(BizException.class,
                () -> authService.login("13800000001", "123456", false, null, null));
        assertTrue(ex.getMessage().contains("验证码"));
    }

    @Test
    @DisplayName("连续密码错误达到 5 次后账号锁定 10 分钟")
    void login_lockedAfterFiveFailures() {
        when(valueOps.get("auth:fail:13800000001")).thenReturn("5");
        BizException ex = assertThrows(BizException.class,
                () -> authService.login("13800000001", "wrong", false, null, null));
        assertEquals(ResultCode.TOO_MANY_REQUESTS, ex.getCode());
        assertTrue(ex.getMessage().contains("锁定"));
        verifyNoInteractions(userMapper);
    }

    @Test
    @DisplayName("错误验证码一次性消费并拒绝登录")
    void login_wrongCaptchaRejected() {
        when(valueOps.get("auth:captcha:cid-1")).thenReturn("9");
        BizException ex = assertThrows(BizException.class,
                () -> authService.login("13800000001", "123456", false, "cid-1", "10"));
        assertTrue(ex.getMessage().contains("验证码错误"));
        verify(redis).delete("auth:captcha:cid-1");
    }

    @Test
    @DisplayName("修改密码校验原密码、更新哈希并吊销历史全部 Token")
    void changePassword_successAndRevokesTokens() {
        User u = new User();
        u.setId(101L);
        u.setPhone("13800000001");
        u.setStatus(1);
        u.setPasswordHash(encoder.encode("oldPass123"));
        when(userMapper.selectById(101L)).thenReturn(u);

        String access = jwtUtil.genAccessToken(101L, "USER");
        authService.changePassword(101L, "oldPass123", "newPass456", access);

        ArgumentCaptor<User> cap = ArgumentCaptor.forClass(User.class);
        verify(userMapper).updateById(cap.capture());
        assertTrue(encoder.matches("newPass456", cap.getValue().getPasswordHash()));
        verify(tokenBlacklistService).revokeUserBeforeNow(101L);
        verify(tokenBlacklistService).blacklist(eq(access), any(Date.class));
        verify(redis).delete("auth:fail:13800000001");
    }

    @Test
    @DisplayName("主动登出将 Access 与 Refresh Token 同步写入黑名单")
    void logout_blacklistsBothTokens() {
        String access = jwtUtil.genAccessToken(101L, "USER");
        String refresh = jwtUtil.genRefreshToken(101L, "USER");
        authService.logout(access, refresh);
        verify(tokenBlacklistService).blacklist(eq(access), any(Date.class));
        verify(tokenBlacklistService).blacklist(eq(refresh), any(Date.class));
    }

    @Test
    @DisplayName("已拉黑的 Refresh Token 无法换发新凭证")
    void refresh_rejectsBlacklistedToken() {
        String refresh = jwtUtil.genRefreshToken(101L, "USER");
        when(tokenBlacklistService.isBlacklisted(refresh)).thenReturn(true);
        BizException ex = assertThrows(BizException.class, () -> authService.refresh(refresh));
        assertEquals(ResultCode.UNAUTHORIZED, ex.getCode());
    }

    @Test
    @DisplayName("审核驳回闭环: 已驳回(auditStatus=2)商家与骑手调用 refresh 返回 401 且不轮换签发新 Token")
    void refresh_rejectsRejectedMerchantAndRiderWithoutRotatingToken() {
        // 1) 已驳回商家
        String merchantRefresh = jwtUtil.genRefreshToken(201L, "MERCHANT");
        User merchantUser = new User();
        merchantUser.setId(201L);
        merchantUser.setRole("MERCHANT");
        merchantUser.setStatus(1);
        Merchant rejectedMerchant = new Merchant();
        rejectedMerchant.setId(21L);
        rejectedMerchant.setUserId(201L);
        rejectedMerchant.setAuditStatus(2);
        rejectedMerchant.setAuditRemark("证照过期");

        when(tokenBlacklistService.isBlacklisted(merchantRefresh)).thenReturn(false);
        when(tokenBlacklistService.isRevokedByPasswordChange(eq(201L), any())).thenReturn(false);
        when(userMapper.selectById(201L)).thenReturn(merchantUser);
        when(merchantMapper.selectOne(any())).thenReturn(rejectedMerchant);

        BizException mEx = assertThrows(BizException.class, () -> authService.refresh(merchantRefresh));
        assertEquals(ResultCode.UNAUTHORIZED, mEx.getCode());
        verify(tokenBlacklistService, never()).blacklist(eq(merchantRefresh), any());

        // 2) 已驳回骑手
        String riderRefresh = jwtUtil.genRefreshToken(301L, "RIDER");
        User riderUser = new User();
        riderUser.setId(301L);
        riderUser.setRole("RIDER");
        riderUser.setStatus(1);
        Rider rejectedRider = new Rider();
        rejectedRider.setId(31L);
        rejectedRider.setUserId(301L);
        rejectedRider.setAuditStatus(2);

        when(tokenBlacklistService.isBlacklisted(riderRefresh)).thenReturn(false);
        when(tokenBlacklistService.isRevokedByPasswordChange(eq(301L), any())).thenReturn(false);
        when(userMapper.selectById(301L)).thenReturn(riderUser);
        when(riderMapper.selectOne(any())).thenReturn(rejectedRider);

        BizException rEx = assertThrows(BizException.class, () -> authService.refresh(riderRefresh));
        assertEquals(ResultCode.UNAUTHORIZED, rEx.getCode());
        verify(tokenBlacklistService, never()).blacklist(eq(riderRefresh), any());
    }
}
