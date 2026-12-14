package com.waimai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 统一扫码交易单（完全复用用户端 /pay/cashier/{tradeNo} 模拟收银台）：
 * 支持钱包充值、推广充值、钱包扫码提现、售后退款余额不足扫码补缴、欠款扫码还款。
 */
@Data
@TableName("wallet_trade")
public class WalletTrade {
    @TableId(type = IdType.AUTO)
    private Long id;
    /** 流水号，统一以 WT 开头，便于网关回调与收银台路由区分普通订单支付 */
    private String tradeNo;
    private Long accountId;
    /** MERCHANT / RIDER */
    private String ownerType;
    private Long ownerId;
    private Long userId;
    /**
     * WALLET_RECHARGE(钱包充值) / AD_RECHARGE(推广充值) /
     * WALLET_WITHDRAW(钱包扫码提现) / REFUND_MAKEUP(退款差额扫码补缴) / DEBT_REPAY(欠款扫码还款)
     */
    private String bizType;
    /** 本次扫码收银台金额 */
    private BigDecimal amount;
    /** 手续费（如提现手续费） */
    private BigDecimal feeAmount;
    /** 实际到账/扣除总额 */
    private BigDecimal actualAmount;
    /** 差额补缴场景：同时从钱包扣除的可用余额部分 */
    private BigDecimal walletDeductAmount;
    /** 关联业务 ID（例如售后工单 ticketId） */
    private Long refId;
    /** 关联业务单号 */
    private String refNo;
    /** 收银台展示标题 */
    private String title;
    /** 附加参数（如售后审批回复文本） */
    private String extraNote;
    /** CREATED / SUCCESS / CLOSED / CANCELLED */
    private String status;
    private String failReason;
    private LocalDateTime payTime;
    private LocalDateTime expireAt;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
