package com.waimai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 统一钱包账户（商家 / 骑手各唯一一个主钱包，方案 B 单钱包合一）。
 * 商家订单收入、搜索推广扣费、售后退款扣款、扫码充值与扫码提现均统一走本账户。
 * balance 允许在管理端强制退款场景下为负（表示待结清欠款）。
 */
@Data
@TableName("wallet_account")
public class WalletAccount {
    @TableId(type = IdType.AUTO)
    private Long id;
    /** MERCHANT / RIDER */
    private String ownerType;
    /** merchant.id 或 rider.id */
    private Long ownerId;
    /** 关联登录用户 user.id */
    private Long userId;
    /** 可用余额（可为负，表示欠款） */
    private BigDecimal balance;
    /** 冻结金额（提现扫码待确认期间冻结，防止双花） */
    private BigDecimal frozenBalance;
    /** 累计收入（订单结算等） */
    private BigDecimal totalIncome;
    /** 累计支出（推广扣费、售后退款/赔付等） */
    private BigDecimal totalExpense;
    /** 累计扫码充值/还款 */
    private BigDecimal totalRecharge;
    /** 累计扫码提现 */
    private BigDecimal totalWithdraw;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
