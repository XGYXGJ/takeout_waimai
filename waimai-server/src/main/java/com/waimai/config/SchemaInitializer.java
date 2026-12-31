package com.waimai.config;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.CommandLineRunner;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 增量表结构自动守卫（幂等 CREATE TABLE IF NOT EXISTS）。
 * 防止新拉库或漏跑增量 SQL 时出现竞价大厅（hall_offer/hall_winner）或流量分析表缺失报错。
 */
@Slf4j
@Order(1)
@Component
@RequiredArgsConstructor
public class SchemaInitializer implements CommandLineRunner {

    private final JdbcTemplate jdbcTemplate;

    @Override
    public void run(String... args) {
        try {
            ensureBidHallTables();
            ensureShopTrafficTable();
            ensureDishFavoriteTable();
            ensureChatMessageCardsColumn();
            ensureDishRichColumns();
            ensureAdWalletAndAnnouncementTables();
            log.info("[SchemaInitializer] 增量表结构校验完成（含推广余额/充值与平台公告表）");
        } catch (Exception e) {
            log.warn("[SchemaInitializer] 自动建表校验异常（不影响已有功能启动）: {}", e.getMessage());
        }
    }

    private void ensureBidHallTables() {
        jdbcTemplate.execute("""
                CREATE TABLE IF NOT EXISTS hall_offer (
                  id BIGINT AUTO_INCREMENT PRIMARY KEY COMMENT '主键',
                  merchant_id BIGINT NOT NULL COMMENT '商家ID',
                  week_key VARCHAR(10) NOT NULL COMMENT '自然周标识，如 2026-W41',
                  amount DECIMAL(10,2) NOT NULL COMMENT '本周出价（元/周）',
                  offer_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '首次出价时间（同价排序依据，改价不更新）',
                  updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '最近改价时间',
                  UNIQUE KEY uk_merchant_week (merchant_id, week_key),
                  KEY idx_week_amount (week_key, amount)
                ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='竞价大厅-每周出价'
                """);

        jdbcTemplate.execute("""
                CREATE TABLE IF NOT EXISTS hall_winner (
                  id BIGINT AUTO_INCREMENT PRIMARY KEY COMMENT '主键',
                  week_key VARCHAR(10) NOT NULL COMMENT '自然周标识',
                  merchant_id BIGINT NOT NULL COMMENT '中标商家ID',
                  amount DECIMAL(10,2) NOT NULL COMMENT '中标出价（元/周）',
                  rank_no INT NOT NULL COMMENT '名次 1-3',
                  settled_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '结算时间',
                  UNIQUE KEY uk_week_rank (week_key, rank_no),
                  UNIQUE KEY uk_week_merchant (week_key, merchant_id)
                ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='竞价大厅-每周中标存档（每周一凌晨结算上一周）'
                """);

        ensureColumn("hall_offer", "city", "VARCHAR(32) NOT NULL DEFAULT '默认城市' COMMENT '所属城市'");
        ensureColumn("hall_offer", "showcase_dish_ids", "VARCHAR(255) DEFAULT NULL COMMENT '商户自选展示招牌菜ID列表(最多3道,逗号分隔)'");
        ensureColumn("hall_winner", "city", "VARCHAR(32) NOT NULL DEFAULT '默认城市' COMMENT '所属城市'");
        ensureColumn("hall_winner", "showcase_dish_ids", "VARCHAR(255) DEFAULT NULL COMMENT '商户自选展示招牌菜ID列表(最多3道,逗号分隔)'");
        ensureHallWinnerCityUniqueIndex();
    }

    /** 将 hall_winner 唯一键从 (week_key, rank_no) 升级为按城市分榜 (week_key, city, rank_no) */
    private void ensureHallWinnerCityUniqueIndex() {
        try {
            Integer oldIdx = jdbcTemplate.queryForObject("""
                    SELECT COUNT(*) FROM information_schema.STATISTICS
                    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'hall_winner' AND INDEX_NAME = 'uk_week_rank'
                    """, Integer.class);
            if (oldIdx != null && oldIdx > 0) {
                jdbcTemplate.execute("ALTER TABLE hall_winner DROP INDEX uk_week_rank");
            }
            Integer newIdx = jdbcTemplate.queryForObject("""
                    SELECT COUNT(*) FROM information_schema.STATISTICS
                    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'hall_winner' AND INDEX_NAME = 'uk_week_city_rank'
                    """, Integer.class);
            if (newIdx != null && newIdx == 0) {
                jdbcTemplate.execute("ALTER TABLE hall_winner ADD UNIQUE KEY uk_week_city_rank (week_key, city, rank_no)");
            }
        } catch (Exception e) {
            log.warn("[SchemaInitializer] hall_winner 城市唯一索引迁移跳过: {}", e.getMessage());
        }
    }

    private void ensureShopTrafficTable() {
        jdbcTemplate.execute("""
                CREATE TABLE IF NOT EXISTS shop_traffic_event (
                  id BIGINT AUTO_INCREMENT PRIMARY KEY COMMENT '主键',
                  merchant_id BIGINT NOT NULL COMMENT '商家ID',
                  user_id BIGINT DEFAULT NULL COMMENT '登录用户ID（匿名访客可空）',
                  visitor_key VARCHAR(64) NOT NULL COMMENT '访客去重标识（已登录为 u:{userId}，未登录为访客ID）',
                  event_type VARCHAR(24) NOT NULL COMMENT '事件类型：IMPRESSION / ENTER / CART_ADD / ORDER',
                  source VARCHAR(32) NOT NULL DEFAULT 'DIRECT' COMMENT '来源渠道：HOME_HALL / STAR_HALL / SEARCH / SEARCH_AD / RECOMMEND / AI_CHAT / DIRECT',
                  dish_id BIGINT DEFAULT NULL COMMENT '关联菜品ID',
                  order_id BIGINT DEFAULT NULL COMMENT '关联订单ID',
                  amount DECIMAL(10,2) DEFAULT NULL COMMENT '关联金额',
                  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '发生时间',
                  KEY idx_merchant_time_type (merchant_id, created_at, event_type),
                  KEY idx_time_type (created_at, event_type),
                  KEY idx_merchant_source (merchant_id, source, created_at),
                  KEY idx_visitor_merchant (visitor_key, merchant_id, created_at)
                ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='店铺流量与转化埋点事件'
                """);
    }

    private void ensureDishFavoriteTable() {
        jdbcTemplate.execute("""
                CREATE TABLE IF NOT EXISTS dish_favorite (
                  id BIGINT AUTO_INCREMENT PRIMARY KEY COMMENT '主键',
                  user_id BIGINT NOT NULL COMMENT '用户ID',
                  merchant_id BIGINT NOT NULL COMMENT '商家ID',
                  dish_id BIGINT NOT NULL COMMENT '菜品ID',
                  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '收藏时间',
                  UNIQUE KEY uk_user_dish (user_id, dish_id),
                  KEY idx_user_time (user_id, created_at)
                ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='用户菜品收藏'
                """);
    }

    private void ensureChatMessageCardsColumn() {
        Integer exists = jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FROM information_schema.COLUMNS
                WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'chat_message' AND COLUMN_NAME = 'cards_json'
                """, Integer.class);
        if (exists != null && exists == 0) {
            jdbcTemplate.execute("ALTER TABLE chat_message ADD COLUMN cards_json LONGTEXT NULL COMMENT 'AI交互卡片JSON快照'");
        }
    }

    private void ensureDishRichColumns() {
        ensureColumn("dish", "ingredients", "VARCHAR(500) NULL COMMENT '主要用料'");
        ensureColumn("dish", "portion", "VARCHAR(100) NULL COMMENT '份量规格'");
        ensureColumn("dish", "flavor", "VARCHAR(100) NULL COMMENT '口味/辣度说明'");
        ensureColumn("dish", "merchant_note", "VARCHAR(500) NULL COMMENT '商家注释/温馨提示'");
        ensureColumn("dish", "detail_images", "LONGTEXT NULL COMMENT '商品实拍详情多图JSON数组'");
        ensureColumn("dish", "combo_items", "LONGTEXT NULL COMMENT '套餐内容明细JSON数组'");
        ensureColumn("dish", "specs_json", "LONGTEXT NULL COMMENT '可选多规格配置JSON数组'");
        ensureColumn("order_item", "spec_text", "VARCHAR(200) NULL COMMENT '下单选择的规格组合文案'");
        ensureColumn("merchant", "full_reduction_json", "VARCHAR(500) NULL COMMENT '店铺满减规则JSON数组'");
        ensureColumn("merchant", "ad_balance", "DECIMAL(10,2) NOT NULL DEFAULT 20.00 COMMENT '推广账户余额（元）'");
    }

    private void ensureAdWalletAndAnnouncementTables() {
        jdbcTemplate.execute("""
                CREATE TABLE IF NOT EXISTS merchant_ad_recharge (
                  id BIGINT AUTO_INCREMENT PRIMARY KEY COMMENT '主键',
                  merchant_id BIGINT NOT NULL COMMENT '商家ID',
                  amount DECIMAL(10,2) NOT NULL COMMENT '充值金额（元）',
                  balance_after DECIMAL(10,2) NOT NULL COMMENT '充值后余额（元）',
                  remark VARCHAR(200) DEFAULT NULL COMMENT '备注',
                  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '充值时间',
                  KEY idx_merchant_time (merchant_id, created_at)
                ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='商户推广账户充值记录'
                """);

        jdbcTemplate.execute("""
                CREATE TABLE IF NOT EXISTS platform_announcement (
                  id BIGINT AUTO_INCREMENT PRIMARY KEY COMMENT '主键',
                  title VARCHAR(120) NOT NULL COMMENT '公告标题',
                  content TEXT NOT NULL COMMENT '公告正文',
                  target_roles VARCHAR(64) NOT NULL DEFAULT 'ALL' COMMENT '目标受众：ALL/USER/MERCHANT/RIDER 或逗号组合',
                  level VARCHAR(16) NOT NULL DEFAULT 'INFO' COMMENT '级别：INFO/IMPORTANT/URGENT',
                  pinned TINYINT NOT NULL DEFAULT 0 COMMENT '是否置顶：1=置顶',
                  status TINYINT NOT NULL DEFAULT 1 COMMENT '状态：1=已发布 / 0=已下架',
                  publisher_name VARCHAR(64) DEFAULT '平台运营' COMMENT '发布人',
                  published_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '发布时间',
                  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
                  updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
                  KEY idx_status_pub (status, pinned, published_at)
                ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='平台系统公告'
                """);

        jdbcTemplate.execute("""
                CREATE TABLE IF NOT EXISTS announcement_read (
                  id BIGINT AUTO_INCREMENT PRIMARY KEY COMMENT '主键',
                  announcement_id BIGINT NOT NULL COMMENT '公告ID',
                  user_id BIGINT NOT NULL COMMENT '阅读用户ID',
                  dismiss_popup TINYINT NOT NULL DEFAULT 0 COMMENT '1=看完后勾选不再弹出',
                  read_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '阅读时间',
                  UNIQUE KEY uk_ann_user (announcement_id, user_id),
                  KEY idx_user (user_id)
                ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='平台公告阅读与不再弹出记录'
                """);

        jdbcTemplate.execute("""
                CREATE TABLE IF NOT EXISTS wallet_account (
                  id BIGINT AUTO_INCREMENT PRIMARY KEY COMMENT '主键',
                  owner_type VARCHAR(16) NOT NULL COMMENT '账户角色：MERCHANT / RIDER',
                  owner_id BIGINT NOT NULL COMMENT 'merchant.id 或 rider.id',
                  user_id BIGINT NOT NULL COMMENT '关联 user.id',
                  balance DECIMAL(12,2) NOT NULL DEFAULT 0.00 COMMENT '可用余额（管理端强退时允许为负表示欠款）',
                  frozen_balance DECIMAL(12,2) NOT NULL DEFAULT 0.00 COMMENT '冻结金额（提现扫码待确认期间冻结）',
                  total_income DECIMAL(12,2) NOT NULL DEFAULT 0.00 COMMENT '累计订单收入',
                  total_expense DECIMAL(12,2) NOT NULL DEFAULT 0.00 COMMENT '累计支出（推广扣费/售后退款）',
                  total_recharge DECIMAL(12,2) NOT NULL DEFAULT 0.00 COMMENT '累计扫码充值/还款',
                  total_withdraw DECIMAL(12,2) NOT NULL DEFAULT 0.00 COMMENT '累计扫码提现',
                  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
                  updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
                  UNIQUE KEY uk_owner (owner_type, owner_id),
                  KEY idx_user_id (user_id)
                ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='商家与骑手统一钱包账户'
                """);

        jdbcTemplate.execute("""
                CREATE TABLE IF NOT EXISTS wallet_ledger (
                  id BIGINT AUTO_INCREMENT PRIMARY KEY COMMENT '主键',
                  account_id BIGINT NOT NULL COMMENT '钱包账户ID',
                  owner_type VARCHAR(16) NOT NULL COMMENT 'MERCHANT / RIDER',
                  owner_id BIGINT NOT NULL COMMENT 'merchant.id 或 rider.id',
                  biz_type VARCHAR(32) NOT NULL COMMENT 'ORDER_INCOME/AD_CLICK/REFUND_DEDUCT/RECHARGE/WITHDRAW/DEBT_REPAY/INIT_SETTLE',
                  direction VARCHAR(8) NOT NULL COMMENT 'IN / OUT',
                  amount DECIMAL(12,2) NOT NULL COMMENT '变动金额（正数）',
                  balance_before DECIMAL(12,2) NOT NULL COMMENT '变动前余额',
                  balance_after DECIMAL(12,2) NOT NULL COMMENT '变动后余额',
                  ref_id BIGINT DEFAULT NULL COMMENT '关联业务ID',
                  ref_no VARCHAR(64) DEFAULT NULL COMMENT '关联业务单号',
                  idempotent_key VARCHAR(128) DEFAULT NULL COMMENT '幂等防重键（AD_CLICK等可重复流水留NULL）',
                  remark VARCHAR(255) DEFAULT NULL COMMENT '备注',
                  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
                  UNIQUE KEY uk_wallet_ledger_idem (idempotent_key),
                  KEY idx_account_time (account_id, created_at),
                  KEY idx_ref (owner_type, owner_id, biz_type, ref_id),
                  KEY idx_ref_no (owner_type, owner_id, biz_type, ref_no)
                ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='钱包资金流水明细'
                """);
        ensureColumn("wallet_ledger", "idempotent_key",
                "VARCHAR(128) DEFAULT NULL COMMENT '幂等防重键（AD_CLICK等可重复流水留NULL）'");
        // 建唯一索引前幂等回填存量 ORDER_INCOME 流水的幂等键，防止老订单被重复结算；
        // 仅回填组内尚无任何已设置 idempotent_key 记录的分组，避免服务重启时历史重复脏行撞唯一键
        jdbcTemplate.execute("""
                UPDATE wallet_ledger wl
                JOIN (
                  SELECT MIN(id) AS min_id
                  FROM wallet_ledger
                  WHERE biz_type = 'ORDER_INCOME' AND ref_id IS NOT NULL
                  GROUP BY owner_type, owner_id, ref_id
                  HAVING SUM(CASE WHEN idempotent_key IS NOT NULL THEN 1 ELSE 0 END) = 0
                ) uniq ON wl.id = uniq.min_id
                SET wl.idempotent_key = CONCAT('ORDER_INCOME:', wl.owner_type, ':', wl.owner_id, ':', wl.ref_id)
                WHERE wl.idempotent_key IS NULL
                """);
        ensureUniqueIndex("wallet_ledger", "uk_wallet_ledger_idem", "idempotent_key");
        ensureIndex("wallet_ledger", "idx_ref_no", "owner_type, owner_id, biz_type, ref_no");

        jdbcTemplate.execute("""
                CREATE TABLE IF NOT EXISTS wallet_trade (
                  id BIGINT AUTO_INCREMENT PRIMARY KEY COMMENT '主键',
                  trade_no VARCHAR(64) NOT NULL COMMENT '扫码交易流水号（WT开头）',
                  account_id BIGINT NOT NULL COMMENT '钱包账户ID',
                  owner_type VARCHAR(16) NOT NULL COMMENT 'MERCHANT / RIDER',
                  owner_id BIGINT NOT NULL COMMENT 'merchant.id 或 rider.id',
                  user_id BIGINT NOT NULL COMMENT '发起人 user.id',
                  biz_type VARCHAR(32) NOT NULL COMMENT 'WALLET_RECHARGE/AD_RECHARGE/WALLET_WITHDRAW/REFUND_MAKEUP/DEBT_REPAY',
                  amount DECIMAL(12,2) NOT NULL COMMENT '扫码确认金额',
                  fee_amount DECIMAL(12,2) NOT NULL DEFAULT 0.00 COMMENT '手续费',
                  actual_amount DECIMAL(12,2) NOT NULL DEFAULT 0.00 COMMENT '实际到账/扣除总额',
                  wallet_deduct_amount DECIMAL(12,2) NOT NULL DEFAULT 0.00 COMMENT '差额补缴时同步从钱包扣除金额',
                  ref_id BIGINT DEFAULT NULL COMMENT '关联工单/业务ID',
                  ref_no VARCHAR(64) DEFAULT NULL COMMENT '关联订单号',
                  title VARCHAR(128) DEFAULT NULL COMMENT '收银台展示标题',
                  extra_note VARCHAR(500) DEFAULT NULL COMMENT '附加信息（如审批意见）',
                  status VARCHAR(16) NOT NULL DEFAULT 'CREATED' COMMENT 'CREATED/SUCCESS/CLOSED/CANCELLED',
                  fail_reason VARCHAR(255) DEFAULT NULL COMMENT '失败或关闭原因',
                  pay_time DATETIME DEFAULT NULL COMMENT '完成时间',
                  expire_at DATETIME DEFAULT NULL COMMENT '过期时间',
                  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
                  updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
                  UNIQUE KEY uk_trade_no (trade_no),
                  KEY idx_account_status (account_id, status, created_at)
                ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='统一钱包扫码交易单'
                """);

        // 骑手轨迹归档毫秒水位线（避免 DATETIME 秒级截断导致同秒内重复归档或漏点）
        ensureColumn("rider_location", "ts_ms",
                "BIGINT DEFAULT NULL COMMENT '上报毫秒时间戳（归档水位线）'");
        ensureIndex("rider_location", "idx_rider_order_ts", "rider_id, order_id, ts_ms");

        // 关键词搜索推广点击日志：补充访客标识与在店停留秒数，支持商户端查看点击-停留-下单归因
        ensureColumn("bid_log", "visitor_key",
                "VARCHAR(64) DEFAULT NULL COMMENT '访客标识（匿名点击归因与停留归属校验）'");
        ensureColumn("bid_log", "stay_seconds",
                "INT DEFAULT NULL COMMENT '本次点击进店累计停留秒数'");

        jdbcTemplate.execute("""
                CREATE TABLE IF NOT EXISTS platform_log (
                  id BIGINT AUTO_INCREMENT PRIMARY KEY COMMENT '主键',
                  user_id BIGINT DEFAULT NULL COMMENT '操作人 user.id（匿名访客可空）',
                  actor_name VARCHAR(80) NOT NULL DEFAULT '匿名访客' COMMENT '操作人昵称/手机号',
                  actor_role VARCHAR(16) NOT NULL DEFAULT 'GUEST' COMMENT 'USER/MERCHANT/RIDER/ADMIN/GUEST',
                  module VARCHAR(32) NOT NULL DEFAULT 'BROWSE' COMMENT '业务模块',
                  action VARCHAR(64) NOT NULL COMMENT '行为动作码',
                  summary VARCHAR(500) NOT NULL COMMENT '可读中文摘要',
                  method VARCHAR(12) DEFAULT NULL COMMENT 'HTTP方法',
                  path VARCHAR(200) DEFAULT NULL COMMENT '请求路径',
                  target_type VARCHAR(32) DEFAULT NULL COMMENT '目标类型',
                  target_id VARCHAR(64) DEFAULT NULL COMMENT '目标ID',
                  status_code INT NOT NULL DEFAULT 200 COMMENT '状态码',
                  duration_ms BIGINT NOT NULL DEFAULT 0 COMMENT '耗时(ms)',
                  ip VARCHAR(64) DEFAULT NULL COMMENT '来源IP',
                  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '发生时间',
                  KEY idx_created (created_at),
                  KEY idx_role_module (actor_role, module, created_at),
                  KEY idx_user_time (user_id, created_at),
                  KEY idx_status_created (status_code, created_at)
                ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='全平台用户点击与业务行为日志'
                """);
        ensureIndex("platform_log", "idx_status_created", "status_code, created_at");

        // 高频统计与列表核心复合索引（消除大表全表扫描，支撑 SQL 下推聚合与高并发查询；与既有索引去重）
        ensureIndex("orders", "idx_merchant_created", "merchant_id, created_at");
        ensureIndex("orders", "idx_status_delivered", "status, delivered_time");
        ensureIndex("orders", "idx_status_created", "status, created_at");
        ensureIndex("bid_log", "idx_created_cost", "created_at, cost");
        ensureIndex("hall_offer", "idx_week_city_amount", "week_key, city, amount");
    }

    private void ensureColumn(String table, String column, String definition) {
        Integer exists = jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FROM information_schema.COLUMNS
                WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = ? AND COLUMN_NAME = ?
                """, Integer.class, table, column);
        if (exists != null && exists == 0) {
            jdbcTemplate.execute("ALTER TABLE " + table + " ADD COLUMN " + column + " " + definition);
        }
    }

    private void ensureUniqueIndex(String table, String indexName, String columns) {
        try {
            Integer exists = jdbcTemplate.queryForObject("""
                    SELECT COUNT(*) FROM information_schema.STATISTICS
                    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = ? AND INDEX_NAME = ?
                    """, Integer.class, table, indexName);
            if (exists == null || exists == 0) {
                jdbcTemplate.execute("ALTER TABLE " + table + " ADD UNIQUE KEY " + indexName + " (" + columns + ")");
            }
        } catch (Exception e) {
            log.warn("[SchemaInitializer] 唯一索引 {}({}) 创建跳过: {}", table, indexName, e.getMessage());
        }
    }

    private void ensureIndex(String table, String indexName, String columns) {
        try {
            Integer exists = jdbcTemplate.queryForObject("""
                    SELECT COUNT(*) FROM information_schema.STATISTICS
                    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = ? AND INDEX_NAME = ?
                    """, Integer.class, table, indexName);
            if (exists == null || exists == 0) {
                jdbcTemplate.execute("ALTER TABLE " + table + " ADD KEY " + indexName + " (" + columns + ")");
            }
        } catch (Exception e) {
            log.warn("[SchemaInitializer] 索引 {}({}) 创建跳过: {}", table, indexName, e.getMessage());
        }
    }
}
