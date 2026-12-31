package com.waimai.service;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.waimai.common.exception.BizException;
import com.waimai.common.result.ResultCode;
import com.waimai.common.util.JwtUtil;
import com.waimai.dto.WebDTO;
import com.waimai.entity.Merchant;
import com.waimai.entity.Rider;
import com.waimai.entity.User;
import com.waimai.mapper.MerchantMapper;
import com.waimai.mapper.RiderMapper;
import com.waimai.mapper.UserMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;

@Slf4j
@Service
@RequiredArgsConstructor
public class AuthService {

    private static final Set<String> REGISTERABLE = Set.of("USER", "MERCHANT", "RIDER");

    /** 勾选「30 天免登录」后 refresh token 的有效天数（硬过期：刷新不延长总时长） */
    private static final long REMEMBER_REFRESH_DAYS = 30;
    /** 连续密码错误 5 次锁定 10 分钟；是否启用图形验证码由 sys_config（若依规范）动态控制 */
    private static final int MAX_LOGIN_FAILS = 5;
    private static final Duration LOGIN_FAIL_TTL = Duration.ofMinutes(10);
    private static final Duration CAPTCHA_TTL = Duration.ofMinutes(5);
    private static final String PREFIX_LOGIN_FAIL = "auth:fail:";
    private static final String PREFIX_CAPTCHA = "auth:captcha:";
    public static final String KEY_CAPTCHA_ENABLED = "sys.account.captchaEnabled";
    public static final String KEY_CAPTCHA_TYPE = "sys.account.captchaType";
    /** 去混淆字符集（剔除 0/O/1/I/l），对齐若依 char 验证码规范 */
    private static final String CAPTCHA_CHARS = "23456789ABCDEFGHJKLMNPQRSTUVWXYZ";
    private static final String[] RUOYI_PALETTE = {
            "#1d4ed8", "#7c3aed", "#0f766e", "#b91c1c", "#0369a1", "#4338ca", "#c2410c"
    };

    private final UserMapper userMapper;
    private final MerchantMapper merchantMapper;
    private final RiderMapper riderMapper;
    private final JwtUtil jwtUtil;
    private final TokenBlacklistService tokenBlacklistService;
    private final SysConfigService sysConfigService;
    private final StringRedisTemplate redis;
    private final BCryptPasswordEncoder encoder = new BCryptPasswordEncoder();
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.waimai.common.cache.HotCache hotCache;
    /** Redis 异常时的进程内防爆破降级计数器（带过期时间），防止故障期间直接放行暴力破解 */
    private final ConcurrentHashMap<String, long[]> localLoginFails = new ConcurrentHashMap<>();
    /** Redis 离线时的图形验证码本地兜底存储（一次性消费 + 严格校验，不跳过验证码） */
    private final ConcurrentHashMap<String, LocalCaptcha> localCaptchas = new ConcurrentHashMap<>();
    private static final int LOCAL_MAP_MAX_SIZE = 4096;

    private record LocalCaptcha(String answer, long expireAtMs) {}

    @Transactional
    public Map<String, Object> register(WebDTO.RegisterReq req) {
        String phone = req.getPhone() == null ? "" : req.getPhone().trim();
        if (!phone.matches("^1\\d{10}$")
                || req.getPassword() == null || req.getPassword().length() < 6) {
            throw new BizException(ResultCode.PARAM_ERROR, "请输入 11 位手机号，且密码至少 6 位");
        }
        req.setPhone(phone);
        String role = req.getRole() == null ? "USER" : req.getRole();
        if (!REGISTERABLE.contains(role)) {
            throw new BizException(ResultCode.PARAM_ERROR, "不支持的注册角色");
        }
        Long cnt = userMapper.selectCount(new QueryWrapper<User>().eq("phone", req.getPhone()));
        if (cnt > 0) throw new BizException("该手机号已注册");

        User user = new User();
        user.setPhone(req.getPhone());
        user.setPasswordHash(encoder.encode(req.getPassword()));
        user.setNickname(req.getNickname() == null || req.getNickname().isBlank() ? "用户" + req.getPhone().substring(7) : req.getNickname());
        user.setRole(role);
        userMapper.insert(user);
        if (hotCache != null) {
            hotCache.evictPrefixAfterCommit("admin:dashboard", "admin:riders:");
        }

        // 商户/骑手注册需管理员审核：不直接签发正式登录 Token，待审核通过后再登录
        if ("MERCHANT".equals(role)) {
            Merchant m = new Merchant();
            m.setUserId(user.getId());
            String rawShopName = req.getNickname() == null ? "" : req.getNickname().trim();
            m.setShopName(rawShopName.isEmpty() ? user.getNickname() + "的店铺" : rawShopName);
            m.setCategoryId(1);
            m.setPhone(req.getPhone());
            m.setAddress("待完善");
            m.setLng(java.math.BigDecimal.ZERO);
            m.setLat(java.math.BigDecimal.ZERO);
            double defaultMinOrder = Math.max(0.0, sysConfigService.getDouble("shop.default_min_order", 15.0));
            double defaultPkgFee = Math.max(0.0, sysConfigService.getDouble("shop.default_package_fee", 1.0));
            m.setMinOrderAmount(java.math.BigDecimal.valueOf(defaultMinOrder));
            m.setPackageFee(java.math.BigDecimal.valueOf(defaultPkgFee));
            m.setOpenStatus(0);
            m.setAuditStatus(0);
            merchantMapper.insert(m);
            Map<String, Object> resp = new LinkedHashMap<>();
            resp.put("pendingAudit", true);
            resp.put("profile", buildProfile(user));
            return resp;
        } else if ("RIDER".equals(role)) {
            Rider r = new Rider();
            r.setUserId(user.getId());
            r.setRealName(user.getNickname());
            r.setPhone(req.getPhone());
            r.setAuditStatus(0);
            r.setWorkStatus(0);
            riderMapper.insert(r);
            Map<String, Object> resp = new LinkedHashMap<>();
            resp.put("pendingAudit", true);
            resp.put("profile", buildProfile(user));
            return resp;
        }
        return issueLoginResult(user, false);
    }

    public Map<String, Object> login(String phone, String password) {
        return login(phone, password, false, null, null);
    }

    /**
     * 登录。
     * @param remember true = 「30 天免登录」，签发长期 refresh token；false = 默认短期
     */
    public Map<String, Object> login(String phone, String password, boolean remember) {
        return login(phone, password, remember, null, null);
    }

    /** 查询管理端验证码开关（sys.account.captchaEnabled，默认 true） */
    public boolean isCaptchaEnabled() {
        String val = sysConfigService.get(KEY_CAPTCHA_ENABLED);
        if (val == null || val.isBlank()) return true;
        return "true".equalsIgnoreCase(val.trim()) || "1".equals(val.trim());
    }

    /** 查询管理端验证码类型（math=算术 / char=字符，默认 math） */
    public String getCaptchaType() {
        String val = sysConfigService.get(KEY_CAPTCHA_TYPE);
        return "char".equalsIgnoreCase(val == null ? "" : val.trim()) ? "char" : "math";
    }

    /**
     * 安全登录：
     * - 校验管理端验证码总开关（sys.account.captchaEnabled=true 时必填校验）
     * - 账号维度失败次数锁定（连续错 5 次锁定 10 分钟）
     */
    public Map<String, Object> login(String phone, String password, boolean remember,
                                     String captchaId, String captchaCode) {
        if (phone == null || phone.isBlank() || password == null || password.isBlank()) {
            throw new BizException(ResultCode.PARAM_ERROR, "请输入手机号和密码");
        }
        phone = phone.trim();
        // 预先登记脱敏后的目标登录账号，便于登录失败（密码错/锁定/封禁/驳回）时安全追溯爆破目标且不落明文手机号
        try {
            var attrs = org.springframework.web.context.request.RequestContextHolder.getRequestAttributes();
            if (attrs instanceof org.springframework.web.context.request.ServletRequestAttributes sra) {
                sra.getRequest().setAttribute("_wm_plog_login_target", PlatformLogService.maskPhone(phone));
            }
        } catch (Exception ignored) { }
        int failCount = getLoginFailCount(phone);
        if (failCount >= MAX_LOGIN_FAILS) {
            throw new BizException(ResultCode.TOO_MANY_REQUESTS, "密码连续错误次数过多，账号已临时锁定 10 分钟，请稍后再试");
        }
        boolean captchaEnabled = isCaptchaEnabled();
        boolean hasCaptchaInput = (captchaId != null && !captchaId.isBlank())
                || (captchaCode != null && !captchaCode.isBlank());
        if (captchaEnabled || hasCaptchaInput) {
            verifyCaptcha(captchaId, captchaCode);
        }

        User user = userMapper.selectOne(new QueryWrapper<User>().eq("phone", phone));
        if (user == null || !encoder.matches(password, user.getPasswordHash())) {
            int nowFails = incrLoginFailCount(phone);
            if (nowFails >= MAX_LOGIN_FAILS) {
                throw new BizException(ResultCode.TOO_MANY_REQUESTS, "密码连续错误 5 次，账号已临时锁定 10 分钟");
            }
            throw new BizException("手机号或密码错误（剩余 " + (MAX_LOGIN_FAILS - nowFails) + " 次尝试机会）");
        }
        if (user.getStatus() == 0) throw new BizException("账号已被封禁，请联系平台");

        // 商户与骑手须通过平台资质审核才可登录各自工作端
        ensureAuditPassed(user, ResultCode.FORBIDDEN);

        clearLoginFailCount(phone);
        return issueLoginResult(user, remember);
    }

    /** 校验商户/骑手资质已审核通过；login 传 FORBIDDEN，refresh 传 UNAUTHORIZED 促使前端清空登录态 */
    private void ensureAuditPassed(User user, int errorCode) {
        if ("MERCHANT".equals(user.getRole())) {
            Merchant m = merchantMapper.selectOne(new QueryWrapper<Merchant>().eq("user_id", user.getId()));
            if (m != null && (m.getAuditStatus() == null || m.getAuditStatus() == 0)) {
                throw new BizException(errorCode, "您的商户入驻申请正在审核中，请等待平台管理员通过后再登录");
            }
            if (m != null && m.getAuditStatus() == 2) {
                String reason = m.getAuditRemark() == null || m.getAuditRemark().isBlank() ? "" : "（原因：" + m.getAuditRemark() + "）";
                throw new BizException(errorCode, "您的商户入驻申请已被驳回" + reason);
            }
        } else if ("RIDER".equals(user.getRole())) {
            Rider r = riderMapper.selectOne(new QueryWrapper<Rider>().eq("user_id", user.getId()));
            if (r != null && (r.getAuditStatus() == null || r.getAuditStatus() == 0)) {
                throw new BizException(errorCode, "您的骑手入驻申请正在审核中，请等待平台管理员通过后再登录");
            }
            if (r != null && r.getAuditStatus() == 2) {
                throw new BizException(errorCode, "您的骑手入驻申请已被驳回，请联系平台客服");
            }
        }
    }

    private Map<String, Object> issueLoginResult(User user, boolean remember) {
        // 将已认证身份挂到当前请求，供 PlatformLogInterceptor 记录登录/注册日志时识别真实操作人
        try {
            var attrs = org.springframework.web.context.request.RequestContextHolder.getRequestAttributes();
            if (attrs instanceof org.springframework.web.context.request.ServletRequestAttributes sra && user != null) {
                sra.getRequest().setAttribute("_wm_plog_user_id", user.getId());
                sra.getRequest().setAttribute("_wm_plog_user_role", user.getRole());
            }
        } catch (Exception ignored) { }

        String refreshToken = remember
                ? jwtUtil.genRefreshToken(user.getId(), user.getRole(), REMEMBER_REFRESH_DAYS)
                : jwtUtil.genRefreshToken(user.getId(), user.getRole());
        java.util.Date refreshExp = jwtUtil.expiration(refreshToken);

        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("accessToken", jwtUtil.genAccessToken(user.getId(), user.getRole()));
        resp.put("refreshToken", refreshToken);
        // 前端据此知道「免登录」到什么时候，不必自己解 JWT
        resp.put("refreshExpiresAt", refreshExp == null ? null : refreshExp.getTime());
        resp.put("remember", remember);
        resp.put("profile", buildProfile(user));
        return resp;
    }

    /**
     * 生成若依（RuoYi-Vue）风格图形验证码：
     * - 当管理端关闭 sys.account.captchaEnabled 时直接返回 captchaEnabled=false（四端登录页自动隐藏）
     * - 开启时按 sys.account.captchaType（math=加减乘算术 / char=4位防混淆字符）生成高清抗噪点 SVG 验证码
     */
    public Map<String, Object> generateCaptcha() {
        return generateCaptcha(false);
    }

    /** @param forcePreview true 时即使开关关闭也生成预览图（供管理端配置页实时预览样式） */
    public Map<String, Object> generateCaptcha(boolean forcePreview) {
        boolean enabled = isCaptchaEnabled();
        String type = getCaptchaType();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("captchaEnabled", enabled);
        out.put("captchaType", type);
        if (!enabled && !forcePreview) {
            return out;
        }

        ThreadLocalRandom rnd = ThreadLocalRandom.current();
        String displayText;
        String answer;
        if ("char".equals(type)) {
            StringBuilder sb = new StringBuilder(4);
            for (int i = 0; i < 4; i++) {
                sb.append(CAPTCHA_CHARS.charAt(rnd.nextInt(CAPTCHA_CHARS.length())));
            }
            displayText = sb.toString();
            answer = displayText;
        } else {
            // 对齐若依 KaptchaTextCreator：支持加、减、乘三种整数算术
            int op = rnd.nextInt(3);
            int x, y, ans;
            String sym;
            if (op == 0) {
                x = rnd.nextInt(1, 10);
                y = rnd.nextInt(1, 10);
                ans = x + y;
                sym = "+";
            } else if (op == 1) {
                int a = rnd.nextInt(1, 10);
                int b = rnd.nextInt(1, 10);
                x = Math.max(a, b);
                y = Math.min(a, b);
                ans = x - y;
                sym = "-";
            } else {
                x = rnd.nextInt(1, 10);
                y = rnd.nextInt(1, 10);
                ans = x * y;
                sym = "×";
            }
            displayText = x + sym + y + "=?";
            answer = String.valueOf(ans);
        }

        String captchaId = UUID.randomUUID().toString().replace("-", "");
        if (!forcePreview) {
            boolean savedToRedis = false;
            if (!com.waimai.common.cache.HotCache.RedisCircuit.isOpen()) {
                try {
                    redis.opsForValue().set(PREFIX_CAPTCHA + captchaId, answer, CAPTCHA_TTL);
                    com.waimai.common.cache.HotCache.RedisCircuit.recordSuccess();
                    savedToRedis = true;
                } catch (Exception e) {
                    com.waimai.common.cache.HotCache.RedisCircuit.recordFailure(e);
                    log.warn("写入验证码到 Redis 失败，已切至本地一次性兜底表: {}", e.getMessage());
                }
            }
            if (!savedToRedis) {
                putLocalCaptcha(captchaId, answer);
            }
        }

        String svg = renderRuoYiSvg(displayText, rnd);
        String dataUrl = "data:image/svg+xml;base64,"
                + Base64.getEncoder().encodeToString(svg.getBytes(StandardCharsets.UTF_8));
        out.put("captchaId", captchaId);
        out.put("image", dataUrl);
        out.put("expireSeconds", CAPTCHA_TTL.toSeconds());
        return out;
    }

    /** 渲染若依经典质感 SVG 验证码：柔蓝底板 + 彩色噪点 + 多条干扰曲线 + 独立微倾彩色字符 */
    private String renderRuoYiSvg(String text, ThreadLocalRandom rnd) {
        int w = 128, h = 42;
        StringBuilder sb = new StringBuilder(1024);
        sb.append("<svg xmlns='http://www.w3.org/2000/svg' width='").append(w)
                .append("' height='").append(h).append("' viewBox='0 0 ").append(w).append(' ').append(h).append("'>");
        sb.append("<defs><linearGradient id='bg' x1='0%' y1='0%' x2='100%' y2='100%'>")
                .append("<stop offset='0%' stop-color='#eef4ff'/>")
                .append("<stop offset='100%' stop-color='#f8fafc'/>")
                .append("</linearGradient></defs>");
        sb.append("<rect width='").append(w).append("' height='").append(h)
                .append("' rx='6' fill='url(#bg)' stroke='#dbe4f0' stroke-width='1'/>");

        // 4 条彩色随机贝塞尔干扰曲线
        for (int i = 0; i < 4; i++) {
            String col = RUOYI_PALETTE[rnd.nextInt(RUOYI_PALETTE.length)];
            sb.append("<path d='M").append(rnd.nextInt(2, 18)).append(' ').append(rnd.nextInt(4, h - 4))
                    .append(" Q ").append(rnd.nextInt(32, w - 32)).append(' ').append(rnd.nextInt(2, h - 2))
                    .append(' ').append(rnd.nextInt(w - 18, w - 2)).append(' ').append(rnd.nextInt(4, h - 4))
                    .append("' stroke='").append(col).append("' stroke-opacity='0.28' stroke-width='1.4' fill='none'/>");
        }
        // 24 个随机小噪点
        for (int i = 0; i < 24; i++) {
            String col = RUOYI_PALETTE[rnd.nextInt(RUOYI_PALETTE.length)];
            sb.append("<circle cx='").append(rnd.nextInt(6, w - 6)).append("' cy='").append(rnd.nextInt(5, h - 5))
                    .append("' r='").append(rnd.nextBoolean() ? "1.1" : "1.6")
                    .append("' fill='").append(col).append("' fill-opacity='0.32'/>");
        }
        // 逐字符独立配色与微倾旋转（防 OCR 又保持清晰易读）
        int len = text.length();
        double step = (w - 22.0) / Math.max(len, 1);
        for (int i = 0; i < len; i++) {
            char ch = text.charAt(i);
            double cx = 11 + step * (i + 0.5);
            double cy = 27 + rnd.nextInt(-3, 4);
            int deg = rnd.nextInt(-14, 15);
            String col = RUOYI_PALETTE[rnd.nextInt(RUOYI_PALETTE.length)];
            sb.append("<text x='").append(String.format("%.1f", cx))
                    .append("' y='").append(String.format("%.1f", cy))
                    .append("' text-anchor='middle' font-family='Consolas,Menlo,monospace' font-size='21' font-weight='800' fill='")
                    .append(col).append("' transform='rotate(").append(deg).append(' ')
                    .append(String.format("%.1f", cx)).append(' ').append(String.format("%.1f", cy))
                    .append(")'>").append(escapeXml(ch)).append("</text>");
        }
        sb.append("</svg>");
        return sb.toString();
    }

    private String escapeXml(char c) {
        return switch (c) {
            case '<' -> "&lt;";
            case '>' -> "&gt;";
            case '&' -> "&amp;";
            default -> String.valueOf(c);
        };
    }

    /** 主动登出：将当前 AccessToken 与 RefreshToken 写入黑名单 */
    public void logout(String accessToken, String refreshToken) {
        if (accessToken != null && !accessToken.isBlank()) {
            tokenBlacklistService.blacklist(accessToken, jwtUtil.expiration(accessToken));
        }
        if (refreshToken != null && !refreshToken.isBlank()) {
            tokenBlacklistService.blacklist(refreshToken, jwtUtil.expiration(refreshToken));
        }
    }

    /** 登录态安全修改密码：校验旧密码 → 更新哈希 → 吊销全端历史 Token */
    @Transactional
    public void changePassword(Long userId, String oldPassword, String newPassword, String currentAccessToken) {
        if (oldPassword == null || oldPassword.isBlank()
                || newPassword == null || newPassword.length() < 6) {
            throw new BizException(ResultCode.PARAM_ERROR, "请输入原密码，且新密码至少 6 位");
        }
        if (oldPassword.equals(newPassword)) {
            throw new BizException(ResultCode.PARAM_ERROR, "新密码不能与原密码相同");
        }
        User user = userMapper.selectById(userId);
        if (user == null || user.getStatus() == 0) {
            throw new BizException(ResultCode.UNAUTHORIZED, "账号不可用");
        }
        if (!encoder.matches(oldPassword, user.getPasswordHash())) {
            throw new BizException("原密码错误");
        }
        user.setPasswordHash(encoder.encode(newPassword));
        userMapper.updateById(user);
        tokenBlacklistService.revokeUserBeforeNow(userId);
        if (currentAccessToken != null && !currentAccessToken.isBlank()) {
            tokenBlacklistService.blacklist(currentAccessToken, jwtUtil.expiration(currentAccessToken));
        }
        clearLoginFailCount(user.getPhone());
        com.waimai.websocket.WaimaiWsHandler.kickUser(userId, "密码已修改，请重新登录");
    }

    public Map<String, Object> refresh(String refreshToken) {
        String[] parsed = jwtUtil.parseRefresh(refreshToken);
        if (parsed == null) throw new BizException(ResultCode.UNAUTHORIZED, "refreshToken无效");
        Long uid = Long.valueOf(parsed[0]);
        if (tokenBlacklistService.isBlacklisted(refreshToken)
                || tokenBlacklistService.isRevokedByPasswordChange(uid, jwtUtil.issuedAt(refreshToken))) {
            throw new BizException(ResultCode.UNAUTHORIZED, "登录凭证已失效，请重新登录");
        }
        // 硬过期：沿用旧凭证的原始到期时间，刷新只换新的 access token，不把总登录时长往后推
        java.util.Date expiresAt = jwtUtil.expiration(refreshToken);
        if (expiresAt == null || expiresAt.before(new java.util.Date())) {
            throw new BizException(ResultCode.UNAUTHORIZED, "登录已过期，请重新登录");
        }
        User user = userMapper.selectById(uid);
        if (user == null || user.getStatus() == 0) throw new BizException(ResultCode.UNAUTHORIZED, "账号不可用");
        // 复核商户/骑手审核状态，防止被驳回后继续通过 refreshToken 续签长达 30 天
        ensureAuditPassed(user, ResultCode.UNAUTHORIZED);
        // 轮换作废旧 refreshToken，防止同一 refreshToken 被重复窃取重放
        tokenBlacklistService.blacklist(refreshToken, expiresAt);
        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("accessToken", jwtUtil.genAccessToken(user.getId(), user.getRole()));
        resp.put("refreshToken", jwtUtil.genRefreshTokenUntil(user.getId(), user.getRole(), expiresAt));
        resp.put("refreshExpiresAt", expiresAt.getTime());
        return resp;
    }

    private void verifyCaptcha(String captchaId, String captchaCode) {
        if (captchaId == null || captchaId.isBlank() || captchaCode == null || captchaCode.isBlank()) {
            throw new BizException(ResultCode.PARAM_ERROR, "请输入图形验证码");
        }
        // 优先核销本地兜底验证码（仅在 Redis 离线期间生成时写入；一次性 remove 防重放）
        LocalCaptcha local = localCaptchas.remove(captchaId);
        if (local != null) {
            if (System.currentTimeMillis() > local.expireAtMs()
                    || !local.answer().equalsIgnoreCase(captchaCode.trim())) {
                throw new BizException(ResultCode.PARAM_ERROR, "图形验证码错误或已过期");
            }
            return;
        }
        if (com.waimai.common.cache.HotCache.RedisCircuit.isOpen()) {
            throw new BizException(ResultCode.PARAM_ERROR, "图形验证码错误或已过期");
        }
        String key = PREFIX_CAPTCHA + captchaId;
        String expected;
        try {
            expected = redis.opsForValue().get(key);
            redis.delete(key); // 一次性消费，防重放
            com.waimai.common.cache.HotCache.RedisCircuit.recordSuccess();
        } catch (Exception e) {
            com.waimai.common.cache.HotCache.RedisCircuit.recordFailure(e);
            // Fail-Closed：验证码存储异常时禁止直接放行，防止绕过人机校验
            log.error("读取 Redis 验证码失败，拒绝放行: {}", e.getMessage());
            throw new BizException(ResultCode.SYSTEM_ERROR, "验证码服务暂不可用，请稍后重试");
        }
        if (expected == null || !expected.equalsIgnoreCase(captchaCode.trim())) {
            throw new BizException(ResultCode.PARAM_ERROR, "图形验证码错误或已过期");
        }
    }

    private void putLocalCaptcha(String captchaId, String answer) {
        long now = System.currentTimeMillis();
        if (localCaptchas.size() >= LOCAL_MAP_MAX_SIZE) {
            localCaptchas.entrySet().removeIf(e -> e.getValue().expireAtMs() <= now);
            if (localCaptchas.size() >= LOCAL_MAP_MAX_SIZE) {
                localCaptchas.clear();
            }
        }
        localCaptchas.put(captchaId, new LocalCaptcha(answer, now + CAPTCHA_TTL.toMillis()));
    }

    private int getLoginFailCount(String phone) {
        if (phone == null || phone.isBlank()) return 0;
        if (com.waimai.common.cache.HotCache.RedisCircuit.isOpen()) {
            return getLocalFailCount(phone);
        }
        try {
            String v = redis.opsForValue().get(PREFIX_LOGIN_FAIL + phone);
            com.waimai.common.cache.HotCache.RedisCircuit.recordSuccess();
            int redisCnt = v == null ? 0 : Integer.parseInt(v);
            return Math.max(redisCnt, getLocalFailCount(phone));
        } catch (Exception e) {
            com.waimai.common.cache.HotCache.RedisCircuit.recordFailure(e);
            log.warn("读取 Redis 登录失败计数失败，切换本地限流计数: {}", e.getMessage());
            return getLocalFailCount(phone);
        }
    }

    private int incrLoginFailCount(String phone) {
        int localCnt = incrLocalFailCount(phone);
        if (com.waimai.common.cache.HotCache.RedisCircuit.isOpen()) {
            return localCnt;
        }
        try {
            String key = PREFIX_LOGIN_FAIL + phone;
            Long n = redis.opsForValue().increment(key);
            redis.expire(key, LOGIN_FAIL_TTL);
            com.waimai.common.cache.HotCache.RedisCircuit.recordSuccess();
            return Math.max(localCnt, n == null ? 1 : n.intValue());
        } catch (Exception e) {
            com.waimai.common.cache.HotCache.RedisCircuit.recordFailure(e);
            log.warn("写入 Redis 登录失败计数失败，已由本地计数器接管: {}", e.getMessage());
            return localCnt;
        }
    }

    private void clearLoginFailCount(String phone) {
        if (phone == null || phone.isBlank()) return;
        localLoginFails.remove(phone);
        if (com.waimai.common.cache.HotCache.RedisCircuit.isOpen()) return;
        try {
            redis.delete(PREFIX_LOGIN_FAIL + phone);
            com.waimai.common.cache.HotCache.RedisCircuit.recordSuccess();
        } catch (Exception e) {
            com.waimai.common.cache.HotCache.RedisCircuit.recordFailure(e);
        }
    }

    private int getLocalFailCount(String phone) {
        long[] entry = localLoginFails.get(phone);
        if (entry == null) return 0;
        if (System.currentTimeMillis() > entry[1]) {
            localLoginFails.remove(phone, entry);
            return 0;
        }
        return (int) entry[0];
    }

    private int incrLocalFailCount(String phone) {
        if (phone == null || phone.isBlank()) return 1;
        long now = System.currentTimeMillis();
        if (localLoginFails.size() >= LOCAL_MAP_MAX_SIZE) {
            localLoginFails.entrySet().removeIf(e -> now > e.getValue()[1]);
            if (localLoginFails.size() >= LOCAL_MAP_MAX_SIZE) {
                localLoginFails.clear();
            }
        }
        long expireAt = now + LOGIN_FAIL_TTL.toMillis();
        long[] updated = localLoginFails.compute(phone, (k, prev) -> {
            if (prev == null || now > prev[1]) {
                return new long[]{1L, expireAt};
            }
            return new long[]{prev[0] + 1L, expireAt};
        });
        return (int) updated[0];
    }

    public Map<String, Object> me(Long userId) {
        User user = userMapper.selectById(userId);
        if (user == null) throw new BizException(ResultCode.UNAUTHORIZED, "用户不存在");
        return buildProfile(user);
    }

    private Map<String, Object> buildProfile(User user) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("userId", user.getId());
        p.put("phone", user.getPhone());
        p.put("nickname", user.getNickname());
        p.put("avatar", user.getAvatar());
        p.put("role", user.getRole());
        if ("MERCHANT".equals(user.getRole())) {
            Merchant m = merchantMapper.selectOne(new QueryWrapper<Merchant>().eq("user_id", user.getId()));
            p.put("merchantId", m == null ? null : m.getId());
            p.put("auditStatus", m == null ? null : m.getAuditStatus());
        } else if ("RIDER".equals(user.getRole())) {
            Rider r = riderMapper.selectOne(new QueryWrapper<Rider>().eq("user_id", user.getId()));
            p.put("riderId", r == null ? null : r.getId());
            p.put("auditStatus", r == null ? null : r.getAuditStatus());
        }
        return p;
    }
}
