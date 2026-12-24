package com.waimai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 全平台用户行为与操作日志：记录四端（用户/商户/骑手/管理员/访客）
 * 点击了什么、执行了什么业务动作、耗时、结果与来源 IP。
 */
@Data
@TableName("platform_log")
public class PlatformLog {

    @TableId(value = "id", type = IdType.AUTO)
    private Long id;

    /** 操作人 user.id（匿名访客可空） */
    private Long userId;

    /** 操作人展示名（昵称 + 手机号，匿名访客为「匿名访客」） */
    private String actorName;

    /** 角色：USER / MERCHANT / RIDER / ADMIN / GUEST */
    private String actorRole;

    /** 业务模块：AUTH / BROWSE / ORDER / DELIVERY / WALLET / MARKETING / IM_AI / ADMIN */
    private String module;

    /** 动作码，如 LOGIN / VIEW_MERCHANT / SEARCH / ADD_CART / CREATE_ORDER / GRAB_ORDER / AUDIT_MERCHANT */
    private String action;

    /** 可读中文摘要：谁点击了什么、干了什么 */
    private String summary;

    /** HTTP 方法：GET / POST / PUT / DELETE */
    private String method;

    /** 请求路径 */
    private String path;

    /** 目标对象类型：MERCHANT / DISH / ORDER / USER / RIDER / CAMPAIGN / CONFIG / ANNOUNCEMENT 等 */
    private String targetType;

    /** 目标对象 ID（字符串以兼容订单号/配置键） */
    private String targetId;

    /** HTTP/业务状态码（200 表示成功，>=400 表示异常或失败） */
    private Integer statusCode;

    /** 请求耗时（毫秒） */
    private Long durationMs;

    /** 来源 IP */
    private String ip;

    private LocalDateTime createdAt;
}
