package com.waimai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 钱包资金流水明细（每一笔收入、推广扣费、售后扣款、充值、提现均留痕可对账）。
 */
@Data
@TableName("wallet_ledger")
public class WalletLedger {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long accountId;
    /** MERCHANT / RIDER */
    private String ownerType;
    private Long ownerId;
    /**
     * 业务类型：
     * ORDER_INCOME(订单收入) / AD_CLICK(推广扣费) / REFUND_DEDUCT(售后退款扣款) /
     * RECHARGE(扫码充值) / WITHDRAW(扫码提现) / DEBT_REPAY(欠款扫码还款) / INIT_SETTLE(历史期初入账)
     */
    private String bizType;
    /** IN / OUT */
    private String direction;
    /** 变动金额（恒为正数） */
    private BigDecimal amount;
    /** 变动前可用余额 */
    private BigDecimal balanceBefore;
    /** 变动后可用余额 */
    private BigDecimal balanceAfter;
    /** 关联业务 ID（订单 ID / 工单 ID / 交易单 ID / 计划 ID） */
    private Long refId;
    /** 关联业务单号（订单号 / 交易流水号） */
    private String refNo;
    /** 幂等防重键（可重复类型如 AD_CLICK 留 NULL；其余业务流水全局唯一） */
    private String idempotentKey;
    private String remark;
    private LocalDateTime createdAt;
}
