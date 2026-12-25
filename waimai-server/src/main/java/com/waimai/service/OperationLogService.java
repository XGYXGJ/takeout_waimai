package com.waimai.service;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.waimai.common.context.UserContext;
import com.waimai.common.util.RateLimitUtil;
import com.waimai.entity.OperationLog;
import com.waimai.mapper.OperationLogMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.util.List;
import java.util.Map;

/**
 * 管理端操作日志：记录「谁、什么时候、对哪个对象、做了什么」。
 *
 * <p>写日志失败只告警、不抛异常——审计留痕属于旁路能力，不能因为日志表写不进去
 * 就让审核/退款这些主流程失败。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class OperationLogService {

    private final OperationLogMapper operationLogMapper;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private PlatformLogService platformLogService;

    /** 记录一条操作日志；detail 超长截断到 500 字，并同步桥接至全平台日志 */
    public void record(String action, String targetType, Long targetId, String detail) {
        try {
            OperationLog row = new OperationLog();
            row.setAdminId(UserContext.userId());
            row.setAction(action);
            row.setTargetType(targetType);
            row.setTargetId(targetId);
            row.setDetail(detail == null ? null
                    : detail.substring(0, Math.min(detail.length(), 500)));
            row.setIp(currentIp());
            operationLogMapper.insert(row);

            if (platformLogService != null) {
                platformLogService.recordAsync(
                        row.getAdminId(),
                        "ADMIN",
                        "ADMIN",
                        action,
                        "[管理操作] " + (row.getDetail() != null ? row.getDetail() : action),
                        "PUT",
                        "/api/admin/" + (targetType == null ? "" : targetType.toLowerCase()),
                        targetType,
                        targetId == null ? null : String.valueOf(targetId),
                        200,
                        0L,
                        row.getIp()
                );
                markRequestOperationLogged();
            }
        } catch (Exception e) {
            log.warn("写操作日志失败 action={} target={}#{}", action, targetType, targetId, e);
        }
    }

    /** 分页查询（管理端），支持动作码、关键词、日期范围过滤 */
    public Map<String, Object> page(String action, int page, int size) {
        return page(action, null, null, null, page, size);
    }

    public Map<String, Object> page(String action, String keyword, String startDate, String endDate, int page, int size) {
        int p = Math.min(Math.max(page, 1), 100_000);
        int s = Math.min(Math.max(size, 1), 500);
        long offset = (long) (p - 1) * s;
        QueryWrapper<OperationLog> qw = new QueryWrapper<OperationLog>()
                .eq(action != null && !action.isBlank(), "action", action);
        if (startDate != null && !startDate.isBlank()) {
            try {
                qw.ge("created_at", java.time.LocalDate.parse(startDate.trim()).atStartOfDay());
            } catch (Exception ignored) { }
        }
        if (endDate != null && !endDate.isBlank()) {
            try {
                qw.lt("created_at", java.time.LocalDate.parse(endDate.trim()).plusDays(1).atStartOfDay());
            } catch (Exception ignored) { }
        }
        if (keyword != null && !keyword.isBlank()) {
            String kw = keyword.trim();
            qw.and(w -> w.like("detail", kw).or().like("ip", kw).or().like("action", kw).or().like("target_type", kw));
        }
        qw.orderByDesc("created_at").orderByDesc("id");
        long total = operationLogMapper.selectCount(qw);
        List<OperationLog> records = operationLogMapper.selectList(
                qw.last("limit " + offset + "," + s));
        return Map.of("total", total, "records", records);
    }

    private void markRequestOperationLogged() {
        try {
            ServletRequestAttributes attrs =
                    (ServletRequestAttributes) RequestContextHolder.getRequestAttributes();
            if (attrs != null) {
                attrs.getRequest().setAttribute("_wm_oplog_recorded", Boolean.TRUE);
            }
        } catch (Exception ignored) { }
    }

    private String currentIp() {
        ServletRequestAttributes attrs =
                (ServletRequestAttributes) RequestContextHolder.getRequestAttributes();
        return attrs == null ? null : RateLimitUtil.clientIp(attrs.getRequest());
    }
}
