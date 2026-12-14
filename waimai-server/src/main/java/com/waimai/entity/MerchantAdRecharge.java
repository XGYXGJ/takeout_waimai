package com.waimai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

@Data
@TableName("merchant_ad_recharge")
public class MerchantAdRecharge {
    @TableId(value = "id", type = IdType.AUTO)
    private Long id;

    private Long merchantId;

    private BigDecimal amount;

    private BigDecimal balanceAfter;

    private String remark;

    private LocalDateTime createdAt;
}
