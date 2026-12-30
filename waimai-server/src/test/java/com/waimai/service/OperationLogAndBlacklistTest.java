package com.waimai.service;

import com.waimai.entity.OperationLog;
import com.waimai.mapper.OperationLogMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.time.Duration;
import java.util.Date;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * 审计操作日志与 Token 黑名单/吊销服务单元测试。
 */
@ExtendWith(MockitoExtension.class)
class OperationLogAndBlacklistTest {

    @Mock private OperationLogMapper operationLogMapper;
    @Mock private StringRedisTemplate redis;
    @Mock private ValueOperations<String, String> valueOps;

    @Test
    @DisplayName("操作日志超长详情自动截断到 500 字符且写库异常不影响主流程")
    void operationLog_truncatesAndSwallowsFailure() {
        OperationLogService svc = new OperationLogService(operationLogMapper);
        String longDetail = "A".repeat(800);
        svc.record("AUDIT_MERCHANT", "MERCHANT", 2003L, longDetail);

        ArgumentCaptor<OperationLog> cap = ArgumentCaptor.forClass(OperationLog.class);
        verify(operationLogMapper).insert(cap.capture());
        assertEquals(500, cap.getValue().getDetail().length());

        doThrow(new RuntimeException("db down")).when(operationLogMapper).insert(any());
        assertDoesNotThrow(() -> svc.record("REFUND_ORDER", "ORDER", 5001L, "人工退款"));
    }

    @Test
    @DisplayName("Token 黑名单与改密时间戳吊销逻辑准确生效")
    void tokenBlacklist_andPasswordRevocation() {
        when(redis.opsForValue()).thenReturn(valueOps);
        TokenBlacklistService bl = new TokenBlacklistService(redis);

        Date future = new Date(System.currentTimeMillis() + 600_000L);
        bl.blacklist("jwt-token-xyz", future);
        verify(valueOps).set(startsWith("auth:bl:"), eq("1"), any(Duration.class));

        assertTrue(bl.isBlacklisted("jwt-token-xyz"));
        when(redis.hasKey(startsWith("auth:bl:"))).thenReturn(true);
        assertTrue(bl.isBlacklisted("jwt-token-from-peer"));

        long changedAt = System.currentTimeMillis();
        when(valueOps.get("auth:pwd_changed:88")).thenReturn(String.valueOf(changedAt));
        assertTrue(bl.isRevokedByPasswordChange(88L, new Date(changedAt - 5_000L)));
        assertFalse(bl.isRevokedByPasswordChange(88L, new Date(changedAt + 5_000L)));
    }
}
