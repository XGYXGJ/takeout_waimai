package com.waimai.service;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.waimai.client.PaymentClient;
import com.waimai.common.exception.BizException;
import com.waimai.common.result.ResultCode;
import com.waimai.common.util.OrderNoUtil;
import com.waimai.entity.Merchant;
import com.waimai.entity.Orders;
import com.waimai.entity.Rider;
import com.waimai.entity.WalletAccount;
import com.waimai.entity.WalletLedger;
import com.waimai.entity.WalletTrade;
import com.waimai.mapper.MerchantMapper;
import com.waimai.mapper.RiderMapper;
import com.waimai.mapper.WalletAccountMapper;
import com.waimai.mapper.WalletLedgerMapper;
import com.waimai.mapper.WalletTradeMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 商家与骑手统一钱包服务（方案 B：单钱包合一 + 复用用户端扫码收银台）。
 * <ul>
 *   <li>订单送达自动入账（幂等防重）；</li>
 *   <li>商家推广点击扣费直接扣商家钱包；</li>
 *   <li>售后退款/赔付优先扣商家钱包，不足时生成差额扫码补缴单，扫码完成后自动完结工单退款；</li>
 *   <li>扫码提现采用 balance → frozen_balance 原子冻结防双花，扫码确认扣冻结、取消/超时自动解冻。</li>
 * </ul>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class WalletService {

    public static final String OWNER_MERCHANT = "MERCHANT";
    public static final String OWNER_RIDER = "RIDER";
    public static final String TRADE_PREFIX = "WT";

    public static final String BIZ_WALLET_RECHARGE = "WALLET_RECHARGE";
    public static final String BIZ_AD_RECHARGE = "AD_RECHARGE";
    public static final String BIZ_WALLET_WITHDRAW = "WALLET_WITHDRAW";
    public static final String BIZ_REFUND_MAKEUP = "REFUND_MAKEUP";
    public static final String BIZ_DEBT_REPAY = "DEBT_REPAY";

    private final WalletAccountMapper accountMapper;
    private final WalletLedgerMapper ledgerMapper;
    private final WalletTradeMapper tradeMapper;
    private final MerchantMapper merchantMapper;
    private final RiderMapper riderMapper;
    private final PaymentClient paymentClient;
    private final OrderNoUtil orderNoUtil;
    private final SysConfigService sysConfigService;
    private final NotificationService notificationService;
    private final ObjectProvider<ImService> imServiceProvider;
    private final ObjectProvider<WalletService> selfProvider;

    /* ==================== 账户获取 ==================== */

    public Merchant requireMerchantByUser(Long userId) {
        Merchant m = merchantMapper.selectOne(new QueryWrapper<Merchant>().eq("user_id", userId));
        if (m == null) throw new BizException("当前账号未绑定商家");
        return m;
    }

    public Rider requireRiderByUser(Long userId) {
        Rider r = riderMapper.selectOne(new QueryWrapper<Rider>().eq("user_id", userId));
        if (r == null) throw new BizException("当前账号未绑定骑手");
        return r;
    }

    public WalletAccount getOrCreateMerchantWallet(Long merchantId) {
        Merchant m = merchantMapper.selectById(merchantId);
        if (m == null) throw new BizException("商家不存在");
        return getOrCreateAccount(OWNER_MERCHANT, merchantId, m.getUserId());
    }

    /** 查询商户统一钱包当前可用余额 */
    public BigDecimal getMerchantBalance(Long merchantId) {
        if (merchantId == null) return BigDecimal.ZERO;
        WalletAccount acc = getOrCreateMerchantWallet(merchantId);
        return safe(acc.getBalance());
    }

    /**
     * 每周星选（竞价大厅）结算扣款：
     * - 幂等键 HALL_WIN:{merchantId}:{weekKey} 防止重复结算二次扣款；
     * - 先加 FOR UPDATE 行锁再校验余额，余额不足返回 false（调用方顺延给下一名）。
     */
    @Transactional(rollbackFor = Exception.class)
    public boolean deductHallWin(Long merchantId, BigDecimal amount, String weekKey, String city, int rankNo) {
        if (merchantId == null || amount == null || amount.compareTo(BigDecimal.ZERO) <= 0) return true;
        String idemKey = "HALL_WIN:" + merchantId + ":" + weekKey;
        Long exists = ledgerMapper.selectCount(new QueryWrapper<WalletLedger>().eq("idempotent_key", idemKey));
        if (exists != null && exists > 0) return true;

        WalletAccount accRef = getOrCreateMerchantWallet(merchantId);
        WalletAccount acc = lockAccount(accRef.getId());
        if (acc == null) acc = accRef;

        BigDecimal amt = amount.setScale(2, RoundingMode.HALF_UP);
        BigDecimal before = safe(acc.getBalance());
        if (before.compareTo(amt) < 0) {
            return false;
        }
        BigDecimal after = before.subtract(amt);
        try {
            insertLedger(acc, "HALL_WIN", "OUT", amt, before, after, null, weekKey,
                    "本周星选当选扣款（" + weekKey + " · " + (city == null ? "" : city) + " 第" + rankNo + "名）",
                    idemKey);
        } catch (DuplicateKeyException dup) {
            log.info("[Wallet] 重复星选结算扣款被唯一索引拦截，幂等返回 idemKey={}", idemKey);
            return true;
        }

        accountMapper.update(null, new UpdateWrapper<WalletAccount>()
                .setSql("balance = balance - " + amt.toPlainString()
                        + ", total_expense = total_expense + " + amt.toPlainString())
                .eq("id", acc.getId()));
        syncMerchantBalanceShadow(OWNER_MERCHANT, merchantId, after);
        if (acc.getUserId() != null && acc.getUserId() > 0) {
            notificationService.notify(acc.getUserId(), "WALLET", "本周星选当选扣款成功",
                    "恭喜入围 " + weekKey + "（" + (city == null ? "" : city) + "）本周星选第 " + rankNo
                            + " 名，已从统一钱包扣款 ¥" + amt.toPlainString() + "。");
        }
        return true;
    }

    /**
     * 汇总该商家针对某订单已发生的售后退款/赔付扣款总额（普通非锁定读，供锁外前置预判使用，避免在获取 wallet_account 锁之前锁 wallet_ledger）。
     */
    public BigDecimal sumRefundDeductedForOrder(Long merchantId, String orderNo) {
        return queryRefundDeductedForOrder(merchantId, orderNo, false);
    }

    /**
     * 当前读版汇总该订单已发生的退赔扣款总额（FOR UPDATE）。
     * 仅允许在已持有 wallet_account 行锁后调用，严格保持 wallet_account -> wallet_ledger 单向锁序，防止间隙锁 AB-BA 死锁。
     */
    public BigDecimal sumRefundDeductedForOrderLocked(Long merchantId, String orderNo) {
        return queryRefundDeductedForOrder(merchantId, orderNo, true);
    }

    private BigDecimal queryRefundDeductedForOrder(Long merchantId, String orderNo, boolean forUpdate) {
        if (merchantId == null || orderNo == null || orderNo.isBlank()) return BigDecimal.ZERO;
        QueryWrapper<WalletLedger> qw = new QueryWrapper<WalletLedger>()
                .eq("owner_type", OWNER_MERCHANT)
                .eq("owner_id", merchantId)
                .eq("biz_type", "REFUND_DEDUCT")
                .eq("ref_no", orderNo);
        if (forUpdate) {
            qw.last("FOR UPDATE");
        }
        List<WalletLedger> rows = ledgerMapper.selectList(qw);
        BigDecimal sum = BigDecimal.ZERO;
        if (rows != null) {
            for (WalletLedger r : rows) {
                sum = sum.add(safe(r.getAmount()));
            }
        }
        return sum.setScale(2, RoundingMode.HALF_UP);
    }

    public WalletAccount getOrCreateRiderWallet(Long riderId) {
        Rider r = riderMapper.selectById(riderId);
        if (r == null) throw new BizException("骑手不存在");
        return getOrCreateAccount(OWNER_RIDER, riderId, r.getUserId());
    }

    public WalletAccount getOrCreateAccount(String ownerType, Long ownerId, Long userId) {
        WalletAccount acc = accountMapper.selectOne(new QueryWrapper<WalletAccount>()
                .eq("owner_type", ownerType)
                .eq("owner_id", ownerId));
        if (acc != null) return acc;

        WalletAccount created = new WalletAccount();
        created.setOwnerType(ownerType);
        created.setOwnerId(ownerId);
        created.setUserId(userId == null ? 0L : userId);
        created.setBalance(BigDecimal.ZERO);
        created.setFrozenBalance(BigDecimal.ZERO);
        created.setTotalIncome(BigDecimal.ZERO);
        created.setTotalExpense(BigDecimal.ZERO);
        created.setTotalRecharge(BigDecimal.ZERO);
        created.setTotalWithdraw(BigDecimal.ZERO);
        try {
            accountMapper.insert(created);
            return created;
        } catch (DuplicateKeyException dup) {
            return accountMapper.selectOne(new QueryWrapper<WalletAccount>()
                    .eq("owner_type", ownerType)
                    .eq("owner_id", ownerId));
        }
    }

    /* ==================== 钱包概览 & 流水查询 ==================== */

    public Map<String, Object> overview(String ownerType, Long ownerId, Long userId) {
        WalletAccount acc = getOrCreateAccount(ownerType, ownerId, userId);
        expireStaleTrades(acc.getId());
        acc = accountMapper.selectById(acc.getId());

        BigDecimal bal = safe(acc.getBalance());
        BigDecimal frozen = safe(acc.getFrozenBalance());
        BigDecimal debt = bal.compareTo(BigDecimal.ZERO) < 0 ? bal.abs() : BigDecimal.ZERO;

        BigDecimal minWithdraw = getConfigDecimal("wallet.withdraw.min_amount", new BigDecimal("1.00"), new BigDecimal("0.01"));
        BigDecimal feeRate = getConfigDecimal("wallet.withdraw.fee_rate", BigDecimal.ZERO, BigDecimal.ZERO);
        if (feeRate.compareTo(new BigDecimal("0.10")) > 0) feeRate = new BigDecimal("0.10");
        BigDecimal dailyLimit = getConfigDecimal("wallet.withdraw.daily_limit", new BigDecimal("5000.00"), new BigDecimal("1.00"));
        BigDecimal todayWithdrawn = todayWithdrawSumReadOnly(acc.getId());

        List<WalletTrade> pending = tradeMapper.selectList(new QueryWrapper<WalletTrade>()
                .eq("account_id", acc.getId())
                .eq("status", "CREATED")
                .orderByDesc("id")
                .last("LIMIT 5"));

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("accountId", acc.getId());
        out.put("ownerType", acc.getOwnerType());
        out.put("ownerId", acc.getOwnerId());
        out.put("balance", bal);
        out.put("frozenBalance", frozen);
        out.put("debtAmount", debt);
        out.put("inDebt", debt.compareTo(BigDecimal.ZERO) > 0);
        out.put("totalIncome", safe(acc.getTotalIncome()));
        out.put("totalExpense", safe(acc.getTotalExpense()));
        out.put("totalRecharge", safe(acc.getTotalRecharge()));
        out.put("totalWithdraw", safe(acc.getTotalWithdraw()));
        out.put("minWithdrawAmount", minWithdraw);
        out.put("withdrawFeeRate", feeRate);
        out.put("dailyWithdrawLimit", dailyLimit);
        out.put("todayWithdrawn", todayWithdrawn);
        out.put("todayWithdrawRemain", dailyLimit.subtract(todayWithdrawn).max(BigDecimal.ZERO));
        out.put("pendingTrades", pending.stream().map(this::tradeVo).toList());
        return out;
    }

    public Map<String, Object> ledgers(String ownerType, Long ownerId, Long userId,
                                       String bizType, String direction, int page, int size) {
        WalletAccount acc = getOrCreateAccount(ownerType, ownerId, userId);
        int safePage = Math.max(1, page);
        int safeSize = Math.max(1, Math.min(50, size));
        QueryWrapper<WalletLedger> qw = new QueryWrapper<WalletLedger>()
                .eq("account_id", acc.getId());
        if (bizType != null && !bizType.isBlank()) {
            qw.eq("biz_type", bizType.trim().toUpperCase());
        }
        if (direction != null && !direction.isBlank()) {
            qw.eq("direction", direction.trim().toUpperCase());
        }
        qw.orderByDesc("id");
        Page<WalletLedger> p = ledgerMapper.selectPage(new Page<>(safePage, safeSize), qw);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("total", p.getTotal());
        out.put("page", safePage);
        out.put("size", safeSize);
        out.put("records", p.getRecords().stream().map(this::ledgerVo).toList());
        return out;
    }

    public List<Map<String, Object>> recentTrades(String ownerType, Long ownerId, Long userId, int limit) {
        WalletAccount acc = getOrCreateAccount(ownerType, ownerId, userId);
        expireStaleTrades(acc.getId());
        int n = Math.max(1, Math.min(50, limit));
        return tradeMapper.selectList(new QueryWrapper<WalletTrade>()
                        .eq("account_id", acc.getId())
                        .orderByDesc("id")
                        .last("LIMIT " + n))
                .stream().map(this::tradeVo).toList();
    }

    /* ==================== 业务资金入账 / 扣款 ==================== */

    /**
     * 订单送达（DELIVERED）自动结算收入至商家与骑手钱包（按 refId 幂等防重）。
     */
    @Transactional
    public void settleOrderIncome(Orders order) {
        if (order == null || order.getId() == null) return;
        if (!"DELIVERED".equals(order.getStatus())) {
            log.warn("[Wallet] 拒绝为非 DELIVERED 订单结算收入 orderId={} status={}", order.getId(), order.getStatus());
            return;
        }
        if (order.getMerchantId() != null && order.getMerchantIncome() != null
                && order.getMerchantIncome().compareTo(BigDecimal.ZERO) > 0) {
            creditOrderIncome(OWNER_MERCHANT, order.getMerchantId(), order.getMerchantIncome(), order);
        }
        if (order.getRiderId() != null && order.getRiderIncome() != null
                && order.getRiderIncome().compareTo(BigDecimal.ZERO) > 0) {
            creditOrderIncome(OWNER_RIDER, order.getRiderId(), order.getRiderIncome(), order);
        }
    }

    private void creditOrderIncome(String ownerType, Long ownerId, BigDecimal income, Orders order) {
        String idemKey = "ORDER_INCOME:" + ownerType + ":" + ownerId + ":" + order.getId();
        WalletAccount accRef = OWNER_MERCHANT.equals(ownerType)
                ? getOrCreateMerchantWallet(ownerId)
                : getOrCreateRiderWallet(ownerId);
        // 对账户行加悲观锁后再判重 + 结算 + 写幂等流水，杜绝并发重复入账及余额快照失真
        WalletAccount acc = lockAccount(accRef.getId());
        if (acc == null) acc = accRef;

        Long exists = ledgerMapper.selectCount(new QueryWrapper<WalletLedger>()
                .eq("idempotent_key", idemKey));
        if (exists != null && exists > 0) return;

        BigDecimal amt = income.setScale(2, RoundingMode.HALF_UP);
        BigDecimal before = safe(acc.getBalance());
        BigDecimal after = before.add(amt);

        String remark = OWNER_MERCHANT.equals(ownerType)
                ? "订单 " + order.getOrderNo() + " 送达结算收入"
                : "订单 " + order.getOrderNo() + " 配送完成收入";
        if (before.compareTo(BigDecimal.ZERO) < 0) {
            remark += "（已自动抵扣历史欠款）";
        }
        try {
            insertLedger(acc, "ORDER_INCOME", "IN", amt, before, after,
                    order.getId(), order.getOrderNo(), remark, idemKey);
        } catch (DuplicateKeyException dup) {
            log.info("[Wallet] 重复结算被唯一索引拦截，幂等返回 idemKey={}", idemKey);
            return;
        }

        accountMapper.update(null, new UpdateWrapper<WalletAccount>()
                .setSql("balance = balance + " + amt.toPlainString()
                        + ", total_income = total_income + " + amt.toPlainString())
                .eq("id", acc.getId()));
        syncMerchantBalanceShadow(ownerType, ownerId, after);
    }

    /**
     * 商家搜索推广点击原子扣费（方案 B 直接扣商家统一钱包）。
     * 先加 FOR UPDATE 行锁，确保并发扣费时 balance_before / balance_after 流水快照严格连续不失真。
     */
    @Transactional(rollbackFor = Exception.class)
    public boolean deductAdClick(Long merchantId, BigDecimal amount, Long campaignId, String keyword) {
        if (merchantId == null || amount == null || amount.compareTo(BigDecimal.ZERO) <= 0) return false;
        WalletAccount accRef = getOrCreateMerchantWallet(merchantId);
        WalletAccount acc = lockAccount(accRef.getId());
        if (acc == null) acc = accRef;

        BigDecimal amt = amount.setScale(2, RoundingMode.HALF_UP);
        BigDecimal before = safe(acc.getBalance());
        if (before.compareTo(amt) < 0) return false;

        int affected = accountMapper.update(null, new UpdateWrapper<WalletAccount>()
                .setSql("balance = balance - " + amt.toPlainString()
                        + ", total_expense = total_expense + " + amt.toPlainString())
                .eq("id", acc.getId())
                .ge("balance", amt));
        if (affected == 0) return false;

        BigDecimal after = before.subtract(amt);
        insertLedger(acc, "AD_CLICK", "OUT", amt, before, after, campaignId, null,
                "搜索推广点击扣费（关键词：" + (keyword == null ? "" : keyword) + "）");
        syncMerchantBalanceShadow(OWNER_MERCHANT, merchantId, after);
        return true;
    }

    /**
     * 商家同意售后退款/赔付工单时优先从商家钱包原子扣款。
     * 余额足够扣成功返回 true；不足返回 false（调用方据此转入扫码补缴差额流程）。
     */
    @Transactional(rollbackFor = Exception.class)
    public boolean tryDeductMerchantRefund(Long merchantId, BigDecimal amount, Long refId, String refNo, String remark) {
        return tryDeductMerchantRefund(merchantId, amount, null, false, refId, refNo, remark);
    }

    /**
     * 带订单累计退赔封顶二次校验的售后扣款：先锁 wallet_account，再以当前读复核 wallet_ledger 累计已扣总额，
     * 严格遵守 wallet_account -> wallet_ledger 单向锁序并防止并发双扣。
     */
    @Transactional(rollbackFor = Exception.class)
    public boolean tryDeductMerchantRefund(Long merchantId, BigDecimal amount, BigDecimal maxOrderCap, boolean strictCap,
                                           Long refId, String refNo, String remark) {
        if (amount == null || amount.compareTo(BigDecimal.ZERO) <= 0) return true;
        String idemKey = "REFUND_DEDUCT_TICKET:" + merchantId + ":" + refId;

        WalletAccount accRef = getOrCreateMerchantWallet(merchantId);
        WalletAccount acc = lockAccount(accRef.getId());
        if (acc == null) acc = accRef;

        // 幂等检查必须在钱包行锁内执行，避免并发重复调用穿透后撞唯一键报 500
        Long exists = ledgerMapper.selectCount(new QueryWrapper<WalletLedger>()
                .eq("idempotent_key", idemKey));
        if (exists != null && exists > 0) return true;

        BigDecimal amt = amount.setScale(2, RoundingMode.HALF_UP);
        if (maxOrderCap != null && refNo != null && !refNo.isBlank()) {
            BigDecimal already = sumRefundDeductedForOrderLocked(merchantId, refNo);
            BigDecimal remaining = maxOrderCap.max(BigDecimal.ZERO).subtract(already).max(BigDecimal.ZERO)
                    .setScale(2, RoundingMode.HALF_UP);
            if (strictCap && amt.compareTo(remaining) > 0) {
                throw new BizException("该订单累计退赔金额不能超过上限 ¥" + maxOrderCap
                        + "（已退赔 ¥" + already + "，当前最多可赔付 ¥" + remaining + "）");
            }
            amt = amt.min(remaining);
            if (amt.compareTo(BigDecimal.ZERO) <= 0) {
                return true;
            }
        }
        int affected = accountMapper.update(null, new UpdateWrapper<WalletAccount>()
                .setSql("balance = balance - " + amt.toPlainString()
                        + ", total_expense = total_expense + " + amt.toPlainString())
                .eq("id", acc.getId())
                .ge("balance", amt));
        if (affected == 0) return false;

        WalletAccount latest = accountMapper.selectById(acc.getId());
        BigDecimal after = safe(latest.getBalance());
        BigDecimal before = after.add(amt);
        insertLedger(acc, "REFUND_DEDUCT", "OUT", amt, before, after, refId, refNo, remark, idemKey);
        syncMerchantBalanceShadow(OWNER_MERCHANT, merchantId, after);
        return true;
    }

    /**
     * 管理员强制退款（已送达订单）扣减商家钱包，余额不足时允许转为负余额（欠款）并通知商家扫码还款。
     */
    @Transactional(rollbackFor = Exception.class)
    public void deductMerchantRefundAllowNegative(Long merchantId, BigDecimal amount, Long refId, String refNo, String remark) {
        deductMerchantRefundAllowNegative(merchantId, amount, null, refId, refNo, remark);
    }

    /**
     * 带订单累计退赔封顶二次校验的强退扣款：在持有 wallet_account 行锁后以当前读复核该订单已扣退赔总额，
     * 将本次实扣金额裁剪在剩余可扣上限内，彻底消除与售后赔付工单并发时的超额双扣风险。
     */
    @Transactional(rollbackFor = Exception.class)
    public void deductMerchantRefundAllowNegative(Long merchantId, BigDecimal amount, BigDecimal maxOrderCap,
                                                  Long refId, String refNo, String remark) {
        if (merchantId == null || amount == null || amount.compareTo(BigDecimal.ZERO) <= 0) return;
        String idemKey = "REFUND_DEDUCT_ORDER:" + merchantId + ":" + refId;
        WalletAccount accRef = getOrCreateMerchantWallet(merchantId);
        WalletAccount acc = lockAccount(accRef.getId());
        if (acc == null) acc = accRef;

        // 幂等检查
        Long exists = ledgerMapper.selectCount(new QueryWrapper<WalletLedger>()
                .eq("idempotent_key", idemKey));
        if (exists != null && exists > 0) return;

        BigDecimal amt = amount.setScale(2, RoundingMode.HALF_UP);
        if (maxOrderCap != null && refNo != null && !refNo.isBlank()) {
            BigDecimal already = sumRefundDeductedForOrderLocked(merchantId, refNo);
            BigDecimal remaining = maxOrderCap.max(BigDecimal.ZERO).subtract(already).max(BigDecimal.ZERO)
                    .setScale(2, RoundingMode.HALF_UP);
            amt = amt.min(remaining);
            if (amt.compareTo(BigDecimal.ZERO) <= 0) {
                log.info("[Wallet] 订单 {} 已达累计退赔扣款上限 cap={}, already={}, 跳过重复扣款", refNo, maxOrderCap, already);
                return;
            }
        }
        BigDecimal before = safe(acc.getBalance());
        BigDecimal after = before.subtract(amt);

        try {
            insertLedger(acc, "REFUND_DEDUCT", "OUT", amt, before, after, refId, refNo, remark, idemKey);
        } catch (DuplicateKeyException dup) {
            log.info("[Wallet] 重复强退扣款被唯一索引拦截，幂等返回 idemKey={}", idemKey);
            return;
        }

        accountMapper.update(null, new UpdateWrapper<WalletAccount>()
                .setSql("balance = balance - " + amt.toPlainString()
                        + ", total_expense = total_expense + " + amt.toPlainString())
                .eq("id", acc.getId()));
        syncMerchantBalanceShadow(OWNER_MERCHANT, merchantId, after);

        if (after.compareTo(BigDecimal.ZERO) < 0 && acc.getUserId() != null && acc.getUserId() > 0) {
            notificationService.notify(acc.getUserId(), "WALLET", "钱包已产生欠款，请及时扫码结清",
                    "因订单 " + refNo + " 平台售后退款扣款 ¥" + amt.toPlainString()
                            + "，您当前钱包欠款 ¥" + after.abs().toPlainString()
                            + "，请前往「我的钱包」扫码还款（推广投放将暂停直至余额恢复）。");
        }
    }

    /* ==================== 统一扫码交易单（复用用户端收银台） ==================== */

    /** 创建扫码充值 / 推广充值 / 欠款还款单 */
    @Transactional
    public Map<String, Object> createRechargeTrade(String ownerType, Long ownerId, Long userId,
                                                   BigDecimal amount, String bizType, String remark) {
        if (amount == null || amount.compareTo(new BigDecimal("0.01")) < 0) {
            throw new BizException("充值金额不能低于 ¥0.01");
        }
        if (amount.compareTo(new BigDecimal("100000.00")) > 0) {
            throw new BizException("单笔充值金额不能超过 ¥100,000");
        }
        BigDecimal amt = amount.setScale(2, RoundingMode.HALF_UP);
        WalletAccount acc = getOrCreateAccount(ownerType, ownerId, userId);

        String type = BIZ_WALLET_RECHARGE;
        if (BIZ_AD_RECHARGE.equalsIgnoreCase(bizType)) type = BIZ_AD_RECHARGE;
        else if (BIZ_DEBT_REPAY.equalsIgnoreCase(bizType)) type = BIZ_DEBT_REPAY;

        String title = switch (type) {
            case BIZ_AD_RECHARGE -> "商家推广与钱包扫码充值";
            case BIZ_DEBT_REPAY -> "钱包欠款扫码还款";
            default -> OWNER_MERCHANT.equals(ownerType) ? "商家钱包扫码充值" : "骑手钱包扫码充值";
        };

        WalletTrade trade = new WalletTrade();
        trade.setTradeNo(TRADE_PREFIX + orderNoUtil.next());
        trade.setAccountId(acc.getId());
        trade.setOwnerType(ownerType);
        trade.setOwnerId(ownerId);
        trade.setUserId(userId);
        trade.setBizType(type);
        trade.setAmount(amt);
        trade.setFeeAmount(BigDecimal.ZERO);
        trade.setActualAmount(amt);
        trade.setWalletDeductAmount(BigDecimal.ZERO);
        trade.setTitle(title);
        trade.setExtraNote(remark == null ? null : remark.trim());
        trade.setStatus("CREATED");
        trade.setExpireAt(LocalDateTime.now().plusMinutes(15));
        tradeMapper.insert(trade);

        return tradeVo(trade);
    }

    /** 创建扫码提现单：事务内原子将提现金额从 balance 冻结到 frozen_balance，杜绝并发双花 */
    @Transactional
    public Map<String, Object> createWithdrawTrade(String ownerType, Long ownerId, Long userId, BigDecimal amount) {
        if (amount == null || amount.compareTo(BigDecimal.ZERO) <= 0) {
            throw new BizException("请输入有效的提现金额");
        }
        BigDecimal amt = amount.setScale(2, RoundingMode.HALF_UP);
        BigDecimal minWithdraw = getConfigDecimal("wallet.withdraw.min_amount", new BigDecimal("1.00"), new BigDecimal("0.01"));
        if (amt.compareTo(minWithdraw) < 0) {
            throw new BizException("单笔提现金额不能低于 ¥" + minWithdraw.toPlainString());
        }

        WalletAccount accRef = getOrCreateAccount(ownerType, ownerId, userId);
        // 先在未持 wallet_account 行锁时用 REQUIRES_NEW 释放超时提现单，避免与外层事务形成同行自死锁
        expireStaleTrades(accRef.getId());
        // 再加悲观行锁串行化同账户并发提现，彻底杜绝单日提现限额 TOCTOU 竞态
        WalletAccount acc = lockAccount(accRef.getId());
        if (acc == null) acc = accRef;

        BigDecimal dailyLimit = getConfigDecimal("wallet.withdraw.daily_limit", new BigDecimal("5000.00"), new BigDecimal("1.00"));
        BigDecimal todaySum = todayWithdrawSum(acc.getId());
        if (todaySum.add(amt).compareTo(dailyLimit) > 0) {
            BigDecimal remain = dailyLimit.subtract(todaySum).max(BigDecimal.ZERO);
            throw new BizException("超出单日提现上限 ¥" + dailyLimit.toPlainString()
                    + "，今日剩余可提现 ¥" + remain.toPlainString());
        }

        BigDecimal feeRate = getConfigDecimal("wallet.withdraw.fee_rate", BigDecimal.ZERO, BigDecimal.ZERO);
        if (feeRate.compareTo(new BigDecimal("0.10")) > 0) feeRate = new BigDecimal("0.10");
        BigDecimal fee = amt.multiply(feeRate).setScale(2, RoundingMode.HALF_UP);
        BigDecimal actual = amt.subtract(fee);
        if (actual.compareTo(BigDecimal.ZERO) <= 0) {
            throw new BizException("扣除手续费后实际到账金额需大于 0");
        }

        // 原子冻结：可用余额必须 >= 提现金额
        int affected = accountMapper.update(null, new UpdateWrapper<WalletAccount>()
                .setSql("balance = balance - " + amt.toPlainString()
                        + ", frozen_balance = frozen_balance + " + amt.toPlainString())
                .eq("id", acc.getId())
                .ge("balance", amt));
        if (affected == 0) {
            throw new BizException("钱包可用余额不足，无法发起提现");
        }

        WalletAccount latest = accountMapper.selectById(acc.getId());
        syncMerchantBalanceShadow(ownerType, ownerId, safe(latest.getBalance()));

        WalletTrade trade = new WalletTrade();
        trade.setTradeNo(TRADE_PREFIX + orderNoUtil.next());
        trade.setAccountId(acc.getId());
        trade.setOwnerType(ownerType);
        trade.setOwnerId(ownerId);
        trade.setUserId(userId);
        trade.setBizType(BIZ_WALLET_WITHDRAW);
        trade.setAmount(amt);
        trade.setFeeAmount(fee);
        trade.setActualAmount(actual);
        trade.setWalletDeductAmount(BigDecimal.ZERO);
        trade.setTitle(OWNER_MERCHANT.equals(ownerType) ? "商家钱包扫码提现" : "骑手钱包扫码提现");
        trade.setStatus("CREATED");
        trade.setExpireAt(LocalDateTime.now().plusMinutes(15));
        tradeMapper.insert(trade);

        return tradeVo(trade);
    }

    /**
     * 商家同意售后退款/赔付工单但钱包余额不足时，创建「扫码补缴差额」交易单。
     * 若已有同一工单的未完成补缴单，直接关闭旧单并按最新钱包余额重新计算差额。
     */
    @Transactional(rollbackFor = Exception.class)
    public Map<String, Object> createRefundMakeupTrade(Long merchantId, Long userId,
                                                       Long ticketId, String orderNo,
                                                       BigDecimal totalAmount, String reply) {
        WalletAccount accRef = getOrCreateMerchantWallet(merchantId);
        // 加行锁后统一关闭同工单旧补缴单并按最新可用余额冻结 walletPart，保持 wallet_account -> wallet_trade 锁序
        WalletAccount acc = lockAccount(accRef.getId());
        if (acc == null) acc = accRef;
        closePendingMakeupTradesForAccount(acc.getId(), ticketId, "已重新生成最新补缴码");
        acc = accountMapper.selectById(acc.getId());
        if (acc == null) acc = accRef;

        BigDecimal total = totalAmount.setScale(2, RoundingMode.HALF_UP);
        BigDecimal bal = safe(acc.getBalance());
        BigDecimal walletPart = bal.compareTo(BigDecimal.ZERO) > 0 ? bal.min(total) : BigDecimal.ZERO;
        BigDecimal makeupAmt = total.subtract(walletPart).setScale(2, RoundingMode.HALF_UP);
        if (makeupAmt.compareTo(BigDecimal.ZERO) <= 0) {
            throw new BizException("钱包余额已足够，可直接扣款审批");
        }

        if (walletPart.compareTo(BigDecimal.ZERO) > 0) {
            int frozenRows = accountMapper.update(null, new UpdateWrapper<WalletAccount>()
                    .setSql("balance = balance - " + walletPart.toPlainString()
                            + ", frozen_balance = frozen_balance + " + walletPart.toPlainString())
                    .eq("id", acc.getId())
                    .ge("balance", walletPart));
            if (frozenRows == 0) {
                throw new BizException("钱包余额变动，请重试生成补缴码");
            }
            syncMerchantBalanceShadow(OWNER_MERCHANT, merchantId, bal.subtract(walletPart));
        }

        WalletTrade trade = new WalletTrade();
        trade.setTradeNo(TRADE_PREFIX + orderNoUtil.next());
        trade.setAccountId(acc.getId());
        trade.setOwnerType(OWNER_MERCHANT);
        trade.setOwnerId(merchantId);
        trade.setUserId(userId);
        trade.setBizType(BIZ_REFUND_MAKEUP);
        trade.setAmount(makeupAmt);
        trade.setFeeAmount(BigDecimal.ZERO);
        trade.setActualAmount(total);
        trade.setWalletDeductAmount(walletPart);
        trade.setRefId(ticketId);
        trade.setRefNo(orderNo);
        trade.setTitle("售后退款差额扫码补缴");
        trade.setExtraNote(reply == null ? "" : reply.trim());
        trade.setStatus("CREATED");
        trade.setExpireAt(LocalDateTime.now().plusMinutes(15));
        tradeMapper.insert(trade);

        return tradeVo(trade);
    }

    /** 关闭并解冻指定商户与售后工单关联的所有待扫码补缴单（工单驳回/关闭/充值后直接同意时调用） */
    @Transactional(rollbackFor = Exception.class)
    public int closePendingMakeupTradesForTicket(Long merchantId, Long ticketId, String reason) {
        if (merchantId == null || ticketId == null) return 0;
        WalletAccount accRef = accountMapper.selectOne(new QueryWrapper<WalletAccount>()
                .eq("owner_type", OWNER_MERCHANT)
                .eq("owner_id", merchantId));
        if (accRef == null) return 0;
        lockAccount(accRef.getId());
        return closePendingMakeupTradesForAccount(accRef.getId(), ticketId,
                (reason == null || reason.isBlank()) ? "原工单已关闭，自动释放冻结余额" : reason);
    }

    private int closePendingMakeupTradesForAccount(Long accountId, Long ticketId, String reason) {
        List<WalletTrade> oldPending = tradeMapper.selectList(new QueryWrapper<WalletTrade>()
                .eq("account_id", accountId)
                .eq("biz_type", BIZ_REFUND_MAKEUP)
                .eq("ref_id", ticketId)
                .eq("status", "CREATED"));
        int closedTotal = 0;
        for (WalletTrade old : oldPending) {
            int closed = tradeMapper.update(null, new UpdateWrapper<WalletTrade>()
                    .set("status", "CLOSED")
                    .set("fail_reason", reason)
                    .eq("id", old.getId())
                    .eq("status", "CREATED"));
            if (closed > 0) {
                closedTotal++;
                if (safe(old.getWalletDeductAmount()).compareTo(BigDecimal.ZERO) > 0) {
                    unfreezeAmount(old.getAccountId(), safe(old.getWalletDeductAmount()));
                }
            }
        }
        return closedTotal;
    }

    /** 定时任务全局扫描超时未支付的钱包扫码单（提现/补缴），主动关单并释放冻结资金 */
    public int expireAllStaleTradesBatch(int limit) {
        int safeLimit = Math.min(Math.max(limit, 1), 200);
        List<WalletTrade> stale = tradeMapper.selectList(new QueryWrapper<WalletTrade>()
                .eq("status", "CREATED")
                .isNotNull("expire_at")
                .lt("expire_at", LocalDateTime.now())
                .orderByAsc("id")
                .last("LIMIT " + safeLimit));
        int closed = 0;
        for (WalletTrade t : stale) {
            try {
                invokeCloseExpiredTradeTx(t);
                closed++;
            } catch (Exception e) {
                log.warn("[WalletTrade] 定时关单解冻失败 tradeNo={}: {}", t.getTradeNo(), e.getMessage());
            }
        }
        return closed;
    }

    /** 取消未完成的扫码交易单（统一 wallet_account -> wallet_trade 锁序，消除 AB-BA 死锁） */
    @Transactional
    public Map<String, Object> cancelTrade(String tradeNo, Long userId) {
        WalletTrade trade = tradeMapper.selectOne(new QueryWrapper<WalletTrade>().eq("trade_no", tradeNo));
        if (trade == null) throw new BizException(ResultCode.PAY_TRADE_NOT_FOUND, "交易单不存在");
        if (!Objects.equals(trade.getUserId(), userId)) {
            throw new BizException(ResultCode.FORBIDDEN, "无权操作该交易单");
        }
        if ("SUCCESS".equals(trade.getStatus())) {
            throw new BizException("该交易已完成，无法取消");
        }
        if (!"CREATED".equals(trade.getStatus())) {
            return tradeVo(trade);
        }
        lockAccount(trade.getAccountId());
        int affected = tradeMapper.update(null, new UpdateWrapper<WalletTrade>()
                .set("status", "CANCELLED")
                .set("fail_reason", "用户主动取消")
                .eq("id", trade.getId())
                .eq("status", "CREATED"));
        if (affected > 0) {
            if (BIZ_WALLET_WITHDRAW.equals(trade.getBizType())) {
                unfreezeWithdraw(trade);
            } else if (BIZ_REFUND_MAKEUP.equals(trade.getBizType())
                    && safe(trade.getWalletDeductAmount()).compareTo(BigDecimal.ZERO) > 0) {
                unfreezeAmount(trade.getAccountId(), safe(trade.getWalletDeductAmount()));
            }
        }
        return tradeVo(tradeMapper.selectById(trade.getId()));
    }

    /* ==================== 收银台匿名查询 & 模拟网关回调（供 PaymentController 路由） ==================== */

    /** 收银台匿名查单（自动检查是否过期并解冻超时提现） */
    @Transactional
    public Map<String, Object> byTradeNo(String tradeNo) {
        WalletTrade trade = tradeMapper.selectOne(new QueryWrapper<WalletTrade>().eq("trade_no", tradeNo));
        if (trade == null) {
            throw new BizException(ResultCode.PAY_TRADE_NOT_FOUND, "交易单不存在");
        }
        if ("CREATED".equals(trade.getStatus()) && trade.getExpireAt() != null
                && trade.getExpireAt().isBefore(LocalDateTime.now())) {
            invokeCloseExpiredTradeTx(trade);
            trade = tradeMapper.selectById(trade.getId());
        }
        return tradeVo(trade);
    }

    /** 统一扫码回调（幂等）：完成充值 / 提现 / 欠款还款 / 售后退款差额补缴 */
    @Transactional(rollbackFor = Exception.class)
    public void handleNotify(String tradeNo) {
        WalletTrade trade = tradeMapper.selectOne(new QueryWrapper<WalletTrade>().eq("trade_no", tradeNo));
        if (trade == null) {
            throw new BizException(ResultCode.PAY_TRADE_NOT_FOUND, "交易单不存在");
        }
        if ("SUCCESS".equals(trade.getStatus())) {
            log.info("[WalletTrade] 重复回调，幂等返回 tradeNo={}", tradeNo);
            return;
        }
        if (!"CREATED".equals(trade.getStatus())) {
            throw new BizException(ResultCode.PAY_STATUS_INVALID, "交易单已关闭或已取消");
        }
        if (trade.getExpireAt() != null && trade.getExpireAt().isBefore(LocalDateTime.now())) {
            // 独立新事务提交关单+解冻，确保随后抛出 BizException 不会回滚关单操作
            invokeCloseExpiredTradeTx(trade);
            throw new BizException(ResultCode.PAY_STATUS_INVALID, "交易单已超时关闭，请重新发起");
        }
        if (!paymentClient.verifyNotify(tradeNo, null)) {
            throw new BizException(ResultCode.BIZ_ERROR, "模拟收银台处理失败，请重试");
        }

        String biz = trade.getBizType();
        BigDecimal amt = safe(trade.getAmount());

        // 统一锁序（严格偏序，彻底消灭 AB-BA 死锁）：
        // - BIZ_REFUND_MAKEUP: im_ticket(FOR UPDATE) -> orders(FOR UPDATE) -> wallet_account(FOR UPDATE) -> wallet_trade(CAS)
        // - 其他交易单: wallet_account(FOR UPDATE) -> wallet_trade(CAS)
        // 与 OrderService.refundOrder(orders -> wallet_account)、ImService.handleTicket(im_ticket -> orders -> wallet_account)、
        // cancelTrade / closeExpiredTradeTx(wallet_account -> wallet_trade) 保持完全同向
        boolean ticketRefundable = true;
        ImService imService = null;
        if (BIZ_REFUND_MAKEUP.equals(biz)) {
            imService = imServiceProvider.getObject();
            // 按 im_ticket -> orders 顺序加锁并校验终态/可退状态
            ticketRefundable = imService.lockAndCheckTicketRefundable(trade.getRefId());
        }

        WalletAccount acc = lockAccount(trade.getAccountId());
        if (acc == null) acc = accountMapper.selectById(trade.getAccountId());

        if (BIZ_REFUND_MAKEUP.equals(biz) && ticketRefundable) {
            // 拿到 wallet_account 行锁后（im_ticket 与 orders 均已锁定），仅做当前读累计退赔上限复核，不再回头锁 orders
            ticketRefundable = imService.lockOrderAndCheckTicketRefundCap(trade.getRefId(), safe(trade.getActualAmount()));
        }

        // CAS 抢占单据状态，防止并发重复回调重复入账
        LocalDateTime now = LocalDateTime.now();
        int updated = tradeMapper.update(null, new UpdateWrapper<WalletTrade>()
                .set("status", "SUCCESS")
                .set("pay_time", now)
                .eq("id", trade.getId())
                .eq("status", "CREATED"));
        if (updated == 0) {
            log.info("[WalletTrade] 并发回调已被其他请求处理 tradeNo={}", tradeNo);
            return;
        }

        if (BIZ_REFUND_MAKEUP.equals(biz)) {
            BigDecimal before = safe(acc.getBalance());
            BigDecimal frozenPart = safe(trade.getWalletDeductAmount());

            // 若扫码期间原售后工单已终态或关联订单已不可退款，严禁扣除退款金：解冻锁定的 walletPart 并将商家已付金额按 RECHARGE 退回钱包
            if (!ticketRefundable) {
                BigDecimal unlockedBase = before.add(frozenPart);
                BigDecimal finalBal = unlockedBase.add(amt);
                if (frozenPart.compareTo(BigDecimal.ZERO) > 0) {
                    accountMapper.update(null, new UpdateWrapper<WalletAccount>()
                            .setSql("balance = balance + " + amt.add(frozenPart).toPlainString()
                                    + ", frozen_balance = GREATEST(0, frozen_balance - " + frozenPart.toPlainString() + ")"
                                    + ", total_recharge = total_recharge + " + amt.toPlainString())
                            .eq("id", acc.getId()));
                } else {
                    accountMapper.update(null, new UpdateWrapper<WalletAccount>()
                            .setSql("balance = balance + " + amt.toPlainString()
                                    + ", total_recharge = total_recharge + " + amt.toPlainString())
                            .eq("id", acc.getId()));
                }
                // 流水记账按「解冻后基数 -> 最终余额」对齐，保证 balance_after - balance_before == amt 且与账户最终余额一致
                insertLedger(acc, "RECHARGE", "IN", amt, unlockedBase, finalBal, trade.getId(), trade.getTradeNo(),
                        "原售后工单已关闭或订单不可退款，扫码补缴金额已退回钱包余额", "RECHARGE:" + trade.getId());
                syncMerchantBalanceShadow(acc.getOwnerType(), acc.getOwnerId(), finalBal);
                if (trade.getUserId() != null && trade.getUserId() > 0) {
                    notificationService.notify(trade.getUserId(), "WALLET", "补缴金额已退回钱包",
                            "原售后工单已处理或订单已不可退款，您扫码支付的 ¥" + amt.toPlainString() + " 已自动退回钱包可用余额。");
                }
                log.warn("[WalletTrade] 工单已终态或订单不可退款，补缴金额已退回商家钱包 tradeNo={} ticketId={}",
                        tradeNo, trade.getRefId());
                return;
            }

            // 差额补缴：优先核销创建补款单时已冻结的 walletPart + 本次扫码补缴 amt；
            // 若历史旧单未冻结（frozen_balance < frozenPart），差额再从 balance 补扣并在产生欠款时发欠费告警。
            BigDecimal totalRefund = safe(trade.getActualAmount());
            BigDecimal actualFrozen = safe(acc.getFrozenBalance()).min(frozenPart);
            BigDecimal extraBalDeduct = totalRefund.subtract(amt).subtract(actualFrozen);
            BigDecimal after = before.subtract(extraBalDeduct);

            StringBuilder setSql = new StringBuilder();
            if (extraBalDeduct.compareTo(BigDecimal.ZERO) != 0) {
                setSql.append("balance = balance - (").append(extraBalDeduct.toPlainString()).append("), ");
            }
            if (actualFrozen.compareTo(BigDecimal.ZERO) > 0) {
                setSql.append("frozen_balance = GREATEST(0, frozen_balance - ").append(actualFrozen.toPlainString()).append("), ");
            }
            setSql.append("total_recharge = total_recharge + ").append(amt.toPlainString())
                    .append(", total_expense = total_expense + ").append(totalRefund.toPlainString());

            accountMapper.update(null, new UpdateWrapper<WalletAccount>()
                    .setSql(setSql.toString())
                    .eq("id", acc.getId()));

            // 流水展示与提现核销保持统一口径：将已核销的冻结额还原入记账基数 preTotal，
            // 使 RECHARGE (preTotal -> midTotal, +amt) 与 REFUND_DEDUCT (midTotal -> after, -totalRefund) 严格满足 before ± amount == after
            BigDecimal preTotal = before.add(actualFrozen);
            BigDecimal midTotal = preTotal.add(amt);
            insertLedger(acc, "RECHARGE", "IN", amt, preTotal, midTotal, trade.getId(), trade.getTradeNo(),
                    "售后退款差额扫码补缴（订单 " + (trade.getRefNo() == null ? "" : trade.getRefNo()) + "）",
                    "RECHARGE:" + trade.getId());
            insertLedger(acc, "REFUND_DEDUCT", "OUT", totalRefund, midTotal, after, trade.getRefId(), trade.getRefNo(),
                    "售后工单同意退款/赔付扣款（钱包 ¥" + frozenPart.toPlainString()
                            + " + 扫码补缴 ¥" + amt.toPlainString() + "）",
                    "REFUND_DEDUCT_TICKET:" + acc.getOwnerId() + ":" + trade.getRefId());
            syncMerchantBalanceShadow(acc.getOwnerType(), acc.getOwnerId(), after);

            if (after.compareTo(BigDecimal.ZERO) < 0 && acc.getUserId() != null && acc.getUserId() > 0) {
                notificationService.notify(acc.getUserId(), "WALLET", "钱包已产生欠款，请及时扫码结清",
                        "售后补缴完成退款后，您当前钱包欠款 ¥" + after.abs().toPlainString()
                                + "，请前往「我的钱包」扫码还款（推广投放将暂停直至余额恢复）。");
            }

            // 回调完结售后工单审批与订单退款（本事务已持有 im_ticket 行锁，异常直接回滚）
            imService.completeApprovedTicketAfterMakeup(
                    trade.getRefId(), trade.getUserId(), trade.getExtraNote(), trade.getTradeNo());
            log.info("[WalletTrade] 售后差额补缴成功并已自动完成退款 tradeNo={} ticketId={}", tradeNo, trade.getRefId());
            return;
        }

        if (BIZ_WALLET_RECHARGE.equals(biz) || BIZ_AD_RECHARGE.equals(biz) || BIZ_DEBT_REPAY.equals(biz)) {
            BigDecimal before = safe(acc.getBalance());
            BigDecimal after = before.add(amt);
            accountMapper.update(null, new UpdateWrapper<WalletAccount>()
                    .setSql("balance = balance + " + amt.toPlainString()
                            + ", total_recharge = total_recharge + " + amt.toPlainString())
                    .eq("id", acc.getId()));
            String ledgerBiz = BIZ_DEBT_REPAY.equals(biz) ? "DEBT_REPAY" : "RECHARGE";
            String remark = BIZ_AD_RECHARGE.equals(biz)
                    ? "扫码充值到统一钱包（可用于搜索推广与日常经营）"
                    : BIZ_DEBT_REPAY.equals(biz)
                    ? "扫码结清钱包欠款"
                    : "扫码充值到钱包";
            if (trade.getExtraNote() != null && !trade.getExtraNote().isBlank()) {
                remark += " · " + trade.getExtraNote();
            }
            insertLedger(acc, ledgerBiz, "IN", amt, before, after,
                    trade.getId(), trade.getTradeNo(), remark, ledgerBiz + ":" + trade.getId());
            syncMerchantBalanceShadow(acc.getOwnerType(), acc.getOwnerId(), after);
            log.info("[WalletTrade] 扫码充值成功 tradeNo={} owner={}:{} amount={}",
                    tradeNo, acc.getOwnerType(), acc.getOwnerId(), amt);

        } else if (BIZ_WALLET_WITHDRAW.equals(biz)) {
            BigDecimal curBal = safe(acc.getBalance());
            // 提现金额已在发起时从 balance 冻入 frozen_balance，这里仅扣减 frozen_balance 并累加 total_withdraw
            accountMapper.update(null, new UpdateWrapper<WalletAccount>()
                    .setSql("frozen_balance = GREATEST(0, frozen_balance - " + amt.toPlainString() + ")"
                            + ", total_withdraw = total_withdraw + " + amt.toPlainString())
                    .eq("id", acc.getId()));
            String remark = "钱包扫码提现（实到 ¥" + safe(trade.getActualAmount()).toPlainString()
                    + (safe(trade.getFeeAmount()).compareTo(BigDecimal.ZERO) > 0
                    ? "，手续费 ¥" + safe(trade.getFeeAmount()).toPlainString() : "，免手续费") + "）";
            insertLedger(acc, "WITHDRAW", "OUT", amt, curBal.add(amt), curBal,
                    trade.getId(), trade.getTradeNo(), remark, "WITHDRAW:" + trade.getId());
            if (trade.getUserId() != null && trade.getUserId() > 0) {
                notificationService.notify(trade.getUserId(), "WALLET", "钱包提现已到账",
                        "您发起的 ¥" + amt.toPlainString() + " 扫码提现已完成，实际到账 ¥"
                                + safe(trade.getActualAmount()).toPlainString());
            }
            log.info("[WalletTrade] 扫码提现成功 tradeNo={} owner={}:{} amount={}",
                    tradeNo, acc.getOwnerType(), acc.getOwnerId(), amt);
        }
    }

    /* ==================== 内部辅助 ==================== */

    private WalletAccount lockAccount(Long accountId) {
        if (accountId == null) return null;
        return accountMapper.selectOne(new QueryWrapper<WalletAccount>()
                .eq("id", accountId)
                .last("FOR UPDATE"));
    }

    private void invokeCloseExpiredTradeTx(WalletTrade trade) {
        WalletService proxy = selfProvider == null ? null : selfProvider.getIfAvailable();
        if (proxy != null) {
            proxy.closeExpiredTradeTx(trade);
        } else {
            closeExpiredTradeTx(trade);
        }
    }

    private void expireStaleTrades(Long accountId) {
        List<WalletTrade> stale = tradeMapper.selectList(new QueryWrapper<WalletTrade>()
                .eq("account_id", accountId)
                .eq("status", "CREATED")
                .lt("expire_at", LocalDateTime.now()));
        for (WalletTrade t : stale) {
            invokeCloseExpiredTradeTx(t);
        }
    }

    /** 独立新事务关闭超时交易单并解冻提现资金，先锁 wallet_account 再 CAS 关单以保持统一锁序，防止与取消/回调发生 AB-BA 死锁 */
    @Transactional(propagation = Propagation.REQUIRES_NEW, rollbackFor = Exception.class)
    public void closeExpiredTradeTx(WalletTrade trade) {
        if (trade == null) return;
        if (trade.getAccountId() != null) {
            lockAccount(trade.getAccountId());
        }
        int affected = tradeMapper.update(null, new UpdateWrapper<WalletTrade>()
                .set("status", "CLOSED")
                .set("fail_reason", "超时未扫码确认，交易单自动关闭")
                .eq("id", trade.getId())
                .eq("status", "CREATED"));
        if (affected > 0) {
            if (BIZ_WALLET_WITHDRAW.equals(trade.getBizType())) {
                unfreezeWithdraw(trade);
            } else if (BIZ_REFUND_MAKEUP.equals(trade.getBizType())
                    && safe(trade.getWalletDeductAmount()).compareTo(BigDecimal.ZERO) > 0) {
                unfreezeAmount(trade.getAccountId(), safe(trade.getWalletDeductAmount()));
            }
        }
    }

    private void unfreezeWithdraw(WalletTrade trade) {
        unfreezeAmount(trade.getAccountId(), safe(trade.getAmount()));
    }

    private void unfreezeAmount(Long accountId, BigDecimal amt) {
        if (accountId == null || amt == null || amt.compareTo(BigDecimal.ZERO) <= 0) return;
        accountMapper.update(null, new UpdateWrapper<WalletAccount>()
                .setSql("balance = balance + " + amt.toPlainString()
                        + ", frozen_balance = GREATEST(0, frozen_balance - " + amt.toPlainString() + ")")
                .eq("id", accountId));
        WalletAccount latest = accountMapper.selectById(accountId);
        if (latest != null) {
            syncMerchantBalanceShadow(latest.getOwnerType(), latest.getOwnerId(), safe(latest.getBalance()));
        }
    }

    private BigDecimal todayWithdrawSum(Long accountId) {
        return queryTodayWithdrawSum(accountId, true);
    }

    /** 只读版今日提现汇总（供 overview() 无事务视图使用，不申请 FOR UPDATE 写锁） */
    private BigDecimal todayWithdrawSumReadOnly(Long accountId) {
        return queryTodayWithdrawSum(accountId, false);
    }

    private BigDecimal queryTodayWithdrawSum(Long accountId, boolean forUpdate) {
        LocalDateTime startOfDay = LocalDate.now().atStartOfDay();
        QueryWrapper<WalletTrade> qw = new QueryWrapper<WalletTrade>()
                .eq("account_id", accountId)
                .eq("biz_type", BIZ_WALLET_WITHDRAW)
                .in("status", "CREATED", "SUCCESS")
                .ge("created_at", startOfDay);
        if (forUpdate) {
            // 事务内已持 wallet_account 行锁，配合当前读避免 REPEATABLE READ 读到 REQUIRES_NEW 关闭超时单前的旧快照
            qw.last("FOR UPDATE");
        }
        List<WalletTrade> list = tradeMapper.selectList(qw);
        BigDecimal sum = BigDecimal.ZERO;
        for (WalletTrade t : list) {
            sum = sum.add(safe(t.getAmount()));
        }
        return sum;
    }

    private void insertLedger(WalletAccount acc, String bizType, String direction,
                              BigDecimal amount, BigDecimal before, BigDecimal after,
                              Long refId, String refNo, String remark) {
        insertLedger(acc, bizType, direction, amount, before, after, refId, refNo, remark, null);
    }

    private void insertLedger(WalletAccount acc, String bizType, String direction,
                              BigDecimal amount, BigDecimal before, BigDecimal after,
                              Long refId, String refNo, String remark, String idempotentKey) {
        WalletLedger l = new WalletLedger();
        l.setAccountId(acc.getId());
        l.setOwnerType(acc.getOwnerType());
        l.setOwnerId(acc.getOwnerId());
        l.setBizType(bizType);
        l.setDirection(direction);
        l.setAmount(amount.setScale(2, RoundingMode.HALF_UP));
        l.setBalanceBefore(before.setScale(2, RoundingMode.HALF_UP));
        l.setBalanceAfter(after.setScale(2, RoundingMode.HALF_UP));
        l.setRefId(refId);
        l.setRefNo(refNo);
        l.setIdempotentKey(idempotentKey);
        l.setRemark(remark);
        ledgerMapper.insert(l);
    }

    /** 同步更新 merchant.ad_balance 影子字段，保证任何旧代码读 merchant 表都不会看到陈旧数 */
    private void syncMerchantBalanceShadow(String ownerType, Long ownerId, BigDecimal balance) {
        if (!OWNER_MERCHANT.equals(ownerType) || ownerId == null) return;
        merchantMapper.update(null, new UpdateWrapper<Merchant>()
                .set("ad_balance", balance.max(BigDecimal.ZERO).setScale(2, RoundingMode.HALF_UP))
                .eq("id", ownerId));
    }

    private BigDecimal getConfigDecimal(String key, BigDecimal fallback, BigDecimal minVal) {
        try {
            String raw = sysConfigService.get(key);
            if (raw != null && !raw.isBlank()) {
                BigDecimal v = new BigDecimal(raw.trim()).setScale(2, RoundingMode.HALF_UP);
                if (v.compareTo(minVal) >= 0) return v;
            }
        } catch (Exception ignored) {
        }
        return fallback;
    }

    private BigDecimal safe(BigDecimal v) {
        return v == null ? BigDecimal.ZERO : v.setScale(2, RoundingMode.HALF_UP);
    }

    private Map<String, Object> ledgerVo(WalletLedger l) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", l.getId());
        m.put("bizType", l.getBizType());
        m.put("bizTypeText", ledgerBizText(l.getBizType()));
        m.put("direction", l.getDirection());
        m.put("amount", safe(l.getAmount()));
        m.put("balanceBefore", safe(l.getBalanceBefore()));
        m.put("balanceAfter", safe(l.getBalanceAfter()));
        m.put("refId", l.getRefId());
        m.put("refNo", l.getRefNo());
        m.put("remark", l.getRemark());
        m.put("createdAt", l.getCreatedAt());
        return m;
    }

    private Map<String, Object> tradeVo(WalletTrade t) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", t.getId());
        m.put("tradeNo", t.getTradeNo());
        m.put("bizType", t.getBizType());
        m.put("bizTypeText", tradeBizText(t.getBizType()));
        m.put("ownerType", t.getOwnerType());
        m.put("title", t.getTitle());
        m.put("orderNo", t.getRefNo() != null && !t.getRefNo().isBlank() ? t.getRefNo() : t.getTradeNo());
        m.put("amount", safe(t.getAmount()));
        m.put("payAmount", safe(t.getAmount()));
        m.put("feeAmount", safe(t.getFeeAmount()));
        m.put("actualAmount", safe(t.getActualAmount()));
        m.put("walletDeductAmount", safe(t.getWalletDeductAmount()));
        m.put("refId", t.getRefId());
        m.put("refNo", t.getRefNo());
        m.put("status", t.getStatus());
        m.put("failReason", t.getFailReason());
        m.put("payTime", t.getPayTime());
        m.put("expireAt", t.getExpireAt());
        m.put("createdAt", t.getCreatedAt());
        m.put("payUrl", paymentClient.payUrl(t.getTradeNo()));
        return m;
    }

    private String ledgerBizText(String biz) {
        if (biz == null) return "资金变动";
        return switch (biz) {
            case "ORDER_INCOME" -> "订单结算收入";
            case "AD_CLICK" -> "搜索推广扣费";
            case "REFUND_DEDUCT" -> "售后退款扣款";
            case "RECHARGE" -> "扫码充值";
            case "WITHDRAW" -> "扫码提现";
            case "DEBT_REPAY" -> "欠款扫码还款";
            case "INIT_SETTLE" -> "历史订单期初入账";
            default -> biz;
        };
    }

    private String tradeBizText(String biz) {
        if (biz == null) return "钱包交易";
        return switch (biz) {
            case BIZ_WALLET_RECHARGE -> "钱包扫码充值";
            case BIZ_AD_RECHARGE -> "推广与钱包扫码充值";
            case BIZ_WALLET_WITHDRAW -> "钱包扫码提现";
            case BIZ_REFUND_MAKEUP -> "售后退款差额扫码补缴";
            case BIZ_DEBT_REPAY -> "钱包欠款扫码还款";
            default -> biz;
        };
    }
}
