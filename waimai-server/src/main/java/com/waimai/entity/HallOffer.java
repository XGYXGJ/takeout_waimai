package com.waimai.entity;

import java.math.BigDecimal;
import java.time.LocalDateTime;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

/** 竞价大厅-商户每周出价 */
@Data
@TableName("hall_offer")
public class HallOffer {
    @TableId(value = "id", type = IdType.AUTO)
    private Long id;

    private Long merchantId;

    /** 自然周标识，如 2026-W41 */
    private String weekKey;

    /** 所属城市（按城市独立排名） */
    private String city;

    /** 本周出价（元/周） */
    private BigDecimal amount;

    /** 首次出价时间（同价排序依据，改价不更新） */
    private LocalDateTime offerTime;

    /** 最近改价时间 */
    private LocalDateTime updatedAt;

    /** 商户自选展示招牌菜 ID 列表（最多 3 道，英文逗号分隔；空则默认按月销量最高取前 3） */
    private String showcaseDishIds;
}
