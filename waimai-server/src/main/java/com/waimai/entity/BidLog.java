package com.waimai.entity;

import java.math.BigDecimal;
import java.time.LocalDateTime;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

@Data
@TableName("bid_log")
public class BidLog {
    @TableId(value = "id", type = IdType.AUTO)
    private Long id;

    private Long campaignId;

    private Long userId;

    private Integer position;

    private Integer clicked;

    private BigDecimal cost;

    /** 访客标识（用于未登录匿名点击归因与停留时长归属校验） */
    private String visitorKey;

    /** 本次点击进店后的累计页面停留秒数（上限 1800s，老日志未采集时为 null） */
    private Integer staySeconds;

    private LocalDateTime createdAt;
}