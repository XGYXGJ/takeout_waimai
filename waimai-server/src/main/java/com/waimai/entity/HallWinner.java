package com.waimai.entity;

import java.math.BigDecimal;
import java.time.LocalDateTime;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

/** 竞价大厅-每周中标存档（每周一凌晨结算上一周） */
@Data
@TableName("hall_winner")
public class HallWinner {
    @TableId(value = "id", type = IdType.AUTO)
    private Long id;

    /** 自然周标识，如 2026-W41 */
    private String weekKey;

    /** 所属城市（按城市独立当选前 3） */
    private String city;

    private Long merchantId;

    /** 中标出价（元/周） */
    private BigDecimal amount;

    /** 名次 1-3 */
    private Integer rankNo;

    private LocalDateTime settledAt;

    /** 中标商户自选展示招牌菜 ID 列表（最多 3 道，英文逗号分隔） */
    private String showcaseDishIds;
}
