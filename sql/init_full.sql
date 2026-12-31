-- =====================================================================
-- 小饿外卖（waimai）全量数据库一键初始化脚本
-- 说明：汇总基础表与全部历史增量迁移（含 AI 工具、模型池、竞价大厅、
--       三方 IM、店铺流量归因、菜品富详情与收藏、操作审计日志等），
--       幂等执行（CREATE TABLE IF NOT EXISTS），支持全新环境与 Docker 挂载。
-- =====================================================================

CREATE DATABASE IF NOT EXISTS `waimai`
  DEFAULT CHARACTER SET utf8mb4
  COLLATE utf8mb4_unicode_ci;

USE `waimai`;

SET NAMES utf8mb4;
SET FOREIGN_KEY_CHECKS = 0;

-- ----------------------------
-- Table: address
-- ----------------------------
CREATE TABLE IF NOT EXISTS `address` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `user_id` bigint NOT NULL,
  `contact` varchar(50) COLLATE utf8mb4_general_ci NOT NULL,
  `phone` varchar(20) COLLATE utf8mb4_general_ci NOT NULL,
  `gender` tinyint NOT NULL DEFAULT '1',
  `province` varchar(50) COLLATE utf8mb4_general_ci NOT NULL DEFAULT '' COMMENT '省（可为空串）',
  `city` varchar(50) COLLATE utf8mb4_general_ci NOT NULL DEFAULT '' COMMENT '市（可为空串）',
  `district` varchar(50) COLLATE utf8mb4_general_ci NOT NULL DEFAULT '' COMMENT '区（可为空串）',
  `detail` varchar(200) COLLATE utf8mb4_general_ci NOT NULL,
  `lng` decimal(10,6) DEFAULT NULL COMMENT '经度，未选点为空',
  `lat` decimal(10,6) DEFAULT NULL COMMENT '纬度，未选点为空',
  `tag` varchar(20) COLLATE utf8mb4_general_ci DEFAULT NULL,
  `is_default` tinyint NOT NULL DEFAULT '0',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `idx_user` (`user_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='收货地址';

-- ----------------------------
-- Table: ai_model
-- ----------------------------
CREATE TABLE IF NOT EXISTS `ai_model` (
  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '主键',
  `name` varchar(50) COLLATE utf8mb4_general_ci NOT NULL COMMENT '显示名称',
  `provider` varchar(20) COLLATE utf8mb4_general_ci NOT NULL COMMENT 'zen/openai/ollama',
  `base_url` varchar(200) COLLATE utf8mb4_general_ci DEFAULT NULL COMMENT 'API 地址',
  `api_key` varchar(300) COLLATE utf8mb4_general_ci DEFAULT NULL COMMENT '密钥(zen 免密钥可留空)',
  `model_id` varchar(80) COLLATE utf8mb4_general_ci NOT NULL COMMENT '模型标识',
  `enabled` tinyint NOT NULL DEFAULT '1' COMMENT '是否启用',
  `priority` int NOT NULL DEFAULT '100' COMMENT '优先级,越小越优先',
  `timeout` int NOT NULL DEFAULT '30' COMMENT '单次调用超时(秒)',
  `remark` varchar(200) COLLATE utf8mb4_general_ci DEFAULT NULL COMMENT '备注',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `idx_model_priority` (`enabled`,`priority`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='AI 模型配置';

-- ----------------------------
-- Table: bid_campaign
-- ----------------------------
CREATE TABLE IF NOT EXISTS `bid_campaign` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `merchant_id` bigint NOT NULL,
  `keyword` varchar(50) COLLATE utf8mb4_general_ci NOT NULL,
  `bid` decimal(6,2) NOT NULL,
  `daily_budget` decimal(8,2) NOT NULL,
  `today_spent` decimal(8,2) NOT NULL DEFAULT '0.00',
  `status` tinyint NOT NULL DEFAULT '0' COMMENT '0待审核 1投放中 2暂停 3已结束',
  `start_date` date NOT NULL,
  `end_date` date NOT NULL,
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `idx_keyword_status` (`keyword`,`status`),
  KEY `idx_merchant` (`merchant_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='竞价投放';

-- ----------------------------
-- Table: bid_log
-- ----------------------------
CREATE TABLE IF NOT EXISTS `bid_log` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `campaign_id` bigint NOT NULL,
  `user_id` bigint DEFAULT NULL,
  `position` int NOT NULL,
  `clicked` tinyint NOT NULL DEFAULT '0',
  `cost` decimal(6,2) NOT NULL DEFAULT '0.00',
  `visitor_key` varchar(64) COLLATE utf8mb4_general_ci DEFAULT NULL COMMENT '匿名/访客标识',
  `stay_seconds` int DEFAULT NULL COMMENT '点击进店累计停留秒数',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `idx_campaign` (`campaign_id`,`created_at`),
  KEY `idx_created_cost` (`created_at`,`cost`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='竞价曝光/扣费';

-- ----------------------------
-- Table: chat_message
-- ----------------------------
CREATE TABLE IF NOT EXISTS `chat_message` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `session_id` bigint NOT NULL,
  `role` varchar(10) COLLATE utf8mb4_general_ci NOT NULL,
  `content` text COLLATE utf8mb4_general_ci NOT NULL,
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `cards_json` longtext COLLATE utf8mb4_general_ci COMMENT 'AI交互卡片JSON快照',
  PRIMARY KEY (`id`),
  KEY `idx_session` (`session_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='客服消息';

-- ----------------------------
-- Table: chat_session
-- ----------------------------
CREATE TABLE IF NOT EXISTS `chat_session` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `user_id` bigint NOT NULL,
  `title` varchar(100) COLLATE utf8mb4_general_ci DEFAULT NULL,
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `idx_user` (`user_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='客服会话';

-- ----------------------------
-- Table: coupon
-- ----------------------------
CREATE TABLE IF NOT EXISTS `coupon` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `merchant_id` bigint NOT NULL DEFAULT '0',
  `name` varchar(100) COLLATE utf8mb4_general_ci NOT NULL,
  `type` tinyint NOT NULL COMMENT '1满减 2折扣 3无门槛',
  `threshold_amount` decimal(10,2) NOT NULL DEFAULT '0.00',
  `discount_amount` decimal(10,2) DEFAULT NULL,
  `discount_rate` decimal(3,2) DEFAULT NULL,
  `total_count` int NOT NULL DEFAULT '0',
  `received_count` int NOT NULL DEFAULT '0',
  `per_user_limit` int NOT NULL DEFAULT '1',
  `start_time` datetime NOT NULL,
  `end_time` datetime NOT NULL,
  `status` tinyint NOT NULL DEFAULT '1',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `idx_merchant` (`merchant_id`,`status`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='优惠券模板';

-- ----------------------------
-- Table: dish
-- ----------------------------
CREATE TABLE IF NOT EXISTS `dish` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `merchant_id` bigint NOT NULL,
  `category_id` bigint NOT NULL,
  `name` varchar(100) COLLATE utf8mb4_general_ci NOT NULL,
  `description` varchar(500) COLLATE utf8mb4_general_ci DEFAULT NULL,
  `image` varchar(255) COLLATE utf8mb4_general_ci DEFAULT NULL,
  `price` decimal(10,2) NOT NULL,
  `original_price` decimal(10,2) DEFAULT NULL,
  `unit` varchar(20) COLLATE utf8mb4_general_ci DEFAULT '份',
  `stock` int NOT NULL DEFAULT '999',
  `monthly_sales` int NOT NULL DEFAULT '0',
  `rating` decimal(3,1) NOT NULL DEFAULT '4.8',
  `tags` varchar(200) COLLATE utf8mb4_general_ci DEFAULT NULL,
  `is_recommend` tinyint NOT NULL DEFAULT '0',
  `status` tinyint NOT NULL DEFAULT '1',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `ingredients` varchar(500) COLLATE utf8mb4_general_ci DEFAULT NULL COMMENT '主要用料',
  `portion` varchar(100) COLLATE utf8mb4_general_ci DEFAULT NULL COMMENT '份量规格',
  `flavor` varchar(100) COLLATE utf8mb4_general_ci DEFAULT NULL COMMENT '口味/辣度说明',
  `merchant_note` varchar(500) COLLATE utf8mb4_general_ci DEFAULT NULL COMMENT '商家注释/温馨提示',
  `detail_images` longtext COLLATE utf8mb4_general_ci COMMENT '商品实拍详情多图JSON数组',
  `combo_items` longtext COLLATE utf8mb4_general_ci COMMENT '套餐内容明细JSON数组',
  `specs_json` longtext COLLATE utf8mb4_general_ci COMMENT '可选多规格配置JSON数组',
  PRIMARY KEY (`id`),
  KEY `idx_merchant_status` (`merchant_id`,`status`),
  KEY `idx_sales` (`monthly_sales`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='菜品';

-- ----------------------------
-- Table: dish_category
-- ----------------------------
CREATE TABLE IF NOT EXISTS `dish_category` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `merchant_id` bigint NOT NULL,
  `name` varchar(50) COLLATE utf8mb4_general_ci NOT NULL,
  `sort` int NOT NULL DEFAULT '0',
  PRIMARY KEY (`id`),
  KEY `idx_merchant` (`merchant_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='菜品分类';

-- ----------------------------
-- Table: dish_favorite
-- ----------------------------
CREATE TABLE IF NOT EXISTS `dish_favorite` (
  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '主键',
  `user_id` bigint NOT NULL COMMENT '用户ID',
  `merchant_id` bigint NOT NULL COMMENT '商家ID',
  `dish_id` bigint NOT NULL COMMENT '菜品ID',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '收藏时间',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_user_dish` (`user_id`,`dish_id`),
  KEY `idx_user_time` (`user_id`,`created_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='用户菜品收藏';

-- ----------------------------
-- Table: dish_sales_daily
-- ----------------------------
CREATE TABLE IF NOT EXISTS `dish_sales_daily` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `merchant_id` bigint NOT NULL,
  `dish_id` bigint NOT NULL,
  `stat_date` date NOT NULL,
  `quantity` int NOT NULL DEFAULT '0',
  `amount` decimal(10,2) NOT NULL DEFAULT '0.00',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_dish_date` (`dish_id`,`stat_date`),
  KEY `idx_merchant_date` (`merchant_id`,`stat_date`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='菜品日销量';

-- ----------------------------
-- Table: favorite
-- ----------------------------
CREATE TABLE IF NOT EXISTS `favorite` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `user_id` bigint NOT NULL,
  `merchant_id` bigint NOT NULL,
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_user_merchant` (`user_id`,`merchant_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='收藏商家';

-- ----------------------------
-- Table: hall_offer
-- ----------------------------
CREATE TABLE IF NOT EXISTS `hall_offer` (
  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '主键',
  `merchant_id` bigint NOT NULL COMMENT '商家ID',
  `week_key` varchar(10) NOT NULL COMMENT '自然周标识，如 2026-W41',
  `city` varchar(32) NOT NULL DEFAULT '默认城市' COMMENT '所属城市',
  `amount` decimal(10,2) NOT NULL COMMENT '本周出价（元/周）',
  `showcase_dish_ids` varchar(255) DEFAULT NULL COMMENT '商户自选展示招牌菜ID列表(最多3道,逗号分隔)',
  `offer_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '首次出价时间（同价排序依据，改价不更新）',
  `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '最近改价时间',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_merchant_week` (`merchant_id`,`week_key`),
  KEY `idx_week_amount` (`week_key`,`amount`),
  KEY `idx_week_city_amount` (`week_key`,`city`,`amount`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='竞价大厅-每周出价';

-- ----------------------------
-- Table: hall_winner
-- ----------------------------
CREATE TABLE IF NOT EXISTS `hall_winner` (
  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '主键',
  `week_key` varchar(10) NOT NULL COMMENT '自然周标识',
  `city` varchar(32) NOT NULL DEFAULT '默认城市' COMMENT '所属城市',
  `merchant_id` bigint NOT NULL COMMENT '中标商家ID',
  `amount` decimal(10,2) NOT NULL COMMENT '中标出价（元/周）',
  `rank_no` int NOT NULL COMMENT '名次 1-3',
  `showcase_dish_ids` varchar(255) DEFAULT NULL COMMENT '商户自选展示招牌菜ID列表(最多3道,逗号分隔)',
  `settled_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '结算时间',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_week_city_rank` (`week_key`,`city`,`rank_no`),
  UNIQUE KEY `uk_week_merchant` (`week_key`,`merchant_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='竞价大厅-每周中标存档（每周一凌晨结算上一周）';

-- ----------------------------
-- Table: im_message
-- ----------------------------
CREATE TABLE IF NOT EXISTS `im_message` (
  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '主键',
  `session_id` bigint NOT NULL COMMENT '会话 ID',
  `sender_role` varchar(16) COLLATE utf8mb4_general_ci NOT NULL COMMENT 'USER/MERCHANT/SYSTEM',
  `msg_type` varchar(16) COLLATE utf8mb4_general_ci NOT NULL DEFAULT 'TEXT' COMMENT 'TEXT/IMAGE/ORDER/TICKET',
  `content` varchar(1000) COLLATE utf8mb4_general_ci DEFAULT NULL COMMENT '文本内容',
  `payload` json DEFAULT NULL COMMENT '结构化数据: 图片数组/订单快照/工单信息',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `idx_session` (`session_id`,`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='会话消息';

-- ----------------------------
-- Table: im_session
-- ----------------------------
CREATE TABLE IF NOT EXISTS `im_session` (
  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '主键',
  `order_id` bigint NOT NULL COMMENT '订单 ID',
  `user_id` bigint NOT NULL COMMENT '下单用户',
  `merchant_id` bigint NOT NULL COMMENT '商家 ID',
  `rider_id` bigint DEFAULT NULL COMMENT '接单骑手（rider.id），接单前为空',
  `status` varchar(20) COLLATE utf8mb4_general_ci NOT NULL DEFAULT 'OPEN' COMMENT 'OPEN/CLOSED',
  `close_at` datetime DEFAULT NULL COMMENT '会话失效时间（送达后 30 分钟）',
  `last_msg` varchar(200) COLLATE utf8mb4_general_ci DEFAULT NULL COMMENT '最后一条消息摘要',
  `last_msg_at` datetime DEFAULT NULL COMMENT '最后消息时间',
  `user_unread` int NOT NULL DEFAULT '0' COMMENT '用户未读数',
  `merchant_unread` int NOT NULL DEFAULT '0' COMMENT '商家未读数',
  `rider_unread` int NOT NULL DEFAULT '0' COMMENT '骑手未读数',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_order` (`order_id`),
  KEY `idx_user` (`user_id`,`updated_at`),
  KEY `idx_merchant` (`merchant_id`,`updated_at`),
  KEY `idx_rider` (`rider_id`,`updated_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='订单会话';

-- ----------------------------
-- Table: im_ticket
-- ----------------------------
CREATE TABLE IF NOT EXISTS `im_ticket` (
  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '主键',
  `session_id` bigint NOT NULL COMMENT '会话 ID',
  `order_id` bigint NOT NULL COMMENT '订单 ID',
  `user_id` bigint NOT NULL COMMENT '申请人',
  `merchant_id` bigint NOT NULL COMMENT '受理商家',
  `type` varchar(20) COLLATE utf8mb4_general_ci NOT NULL COMMENT 'REFUND退款/COMPENSATE赔偿/REISSUE补发/OTHER其他',
  `amount` decimal(10,2) NOT NULL DEFAULT '0.00' COMMENT '申请金额',
  `reason` varchar(500) COLLATE utf8mb4_general_ci NOT NULL COMMENT '申请原因',
  `images` json DEFAULT NULL COMMENT '凭证图片 URL 数组',
  `status` varchar(20) COLLATE utf8mb4_general_ci NOT NULL DEFAULT 'PENDING' COMMENT 'PENDING/PROCESSING/APPROVED/REJECTED/CLOSED',
  `merchant_reply` varchar(500) COLLATE utf8mb4_general_ci DEFAULT NULL COMMENT '商家处理意见',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `idx_merchant_status` (`merchant_id`,`status`),
  KEY `idx_order` (`order_id`),
  KEY `idx_user` (`user_id`,`created_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='售后工单';

-- ----------------------------
-- Table: merchant
-- ----------------------------
CREATE TABLE IF NOT EXISTS `merchant` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `user_id` bigint NOT NULL,
  `shop_name` varchar(100) COLLATE utf8mb4_general_ci NOT NULL,
  `category_id` int NOT NULL,
  `logo` varchar(255) COLLATE utf8mb4_general_ci DEFAULT NULL,
  `cover` varchar(255) COLLATE utf8mb4_general_ci DEFAULT NULL,
  `notice` varchar(500) COLLATE utf8mb4_general_ci DEFAULT NULL,
  `phone` varchar(20) COLLATE utf8mb4_general_ci NOT NULL,
  `address` varchar(200) COLLATE utf8mb4_general_ci NOT NULL,
  `lng` decimal(10,6) NOT NULL,
  `lat` decimal(10,6) NOT NULL,
  `business_hours` varchar(50) COLLATE utf8mb4_general_ci DEFAULT '09:00-21:00',
  `min_order_amount` decimal(10,2) NOT NULL DEFAULT '20.00',
  `delivery_fee` decimal(10,2) NOT NULL DEFAULT '3.00',
  `delivery_radius_km` decimal(6,2) DEFAULT NULL COMMENT '配送范围(km)，NULL=用平台默认',
  `package_fee` decimal(10,2) NOT NULL DEFAULT '1.00',
  `full_reduction_json` varchar(500) COLLATE utf8mb4_general_ci DEFAULT NULL COMMENT '店铺满减规则JSON数组',
  `ad_balance` decimal(10,2) NOT NULL DEFAULT '20.00' COMMENT '推广账户余额（元）',
  `rating` decimal(3,1) NOT NULL DEFAULT '4.8',
  `monthly_sales` int NOT NULL DEFAULT '0',
  `open_status` tinyint NOT NULL DEFAULT '1',
  `audit_status` tinyint NOT NULL DEFAULT '0',
  `audit_remark` varchar(200) COLLATE utf8mb4_general_ci DEFAULT NULL,
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_user` (`user_id`),
  KEY `idx_category_audit` (`category_id`,`audit_status`),
  KEY `idx_lnglat` (`lng`,`lat`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='商家';

-- ----------------------------
-- Table: merchant_category
-- ----------------------------
CREATE TABLE IF NOT EXISTS `merchant_category` (
  `id` int NOT NULL AUTO_INCREMENT,
  `name` varchar(50) COLLATE utf8mb4_general_ci NOT NULL,
  `icon` varchar(255) COLLATE utf8mb4_general_ci DEFAULT NULL,
  `sort` int NOT NULL DEFAULT '0',
  PRIMARY KEY (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='商家分类';

-- ----------------------------
-- Table: notification
-- ----------------------------
CREATE TABLE IF NOT EXISTS `notification` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `user_id` bigint NOT NULL,
  `type` varchar(30) COLLATE utf8mb4_general_ci NOT NULL,
  `title` varchar(100) COLLATE utf8mb4_general_ci NOT NULL,
  `content` varchar(500) COLLATE utf8mb4_general_ci DEFAULT NULL,
  `is_read` tinyint NOT NULL DEFAULT '0',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `idx_user_read` (`user_id`,`is_read`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='站内通知';

-- ----------------------------
-- Table: operation_log
-- ----------------------------
CREATE TABLE IF NOT EXISTS `operation_log` (
  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '主键',
  `admin_id` bigint DEFAULT NULL COMMENT '操作人 user.id（ADMIN）',
  `action` varchar(64) NOT NULL COMMENT '动作码：AUDIT_MERCHANT/AUDIT_RIDER/CHANGE_USER_STATUS/REFUND_ORDER/DELETE_REVIEW/AUDIT_CAMPAIGN',
  `target_type` varchar(32) DEFAULT NULL COMMENT '目标类型：MERCHANT/RIDER/USER/ORDER/REVIEW/BID_CAMPAIGN',
  `target_id` bigint DEFAULT NULL COMMENT '目标 ID',
  `detail` varchar(500) DEFAULT NULL COMMENT '详情（如审核结果、退款金额）',
  `ip` varchar(64) DEFAULT NULL COMMENT '操作来源 IP',
  `created_at` datetime DEFAULT CURRENT_TIMESTAMP COMMENT '发生时间',
  PRIMARY KEY (`id`),
  KEY `idx_admin` (`admin_id`),
  KEY `idx_action` (`action`),
  KEY `idx_created` (`created_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='管理端操作日志';

-- ----------------------------
-- Table: order_item
-- ----------------------------
CREATE TABLE IF NOT EXISTS `order_item` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `order_id` bigint NOT NULL,
  `dish_id` bigint NOT NULL,
  `dish_name` varchar(100) COLLATE utf8mb4_general_ci NOT NULL,
  `image` varchar(255) COLLATE utf8mb4_general_ci DEFAULT NULL,
  `price` decimal(10,2) NOT NULL,
  `quantity` int NOT NULL,
  `spec_text` varchar(200) COLLATE utf8mb4_general_ci DEFAULT NULL COMMENT '下单选择的规格组合文案',
  PRIMARY KEY (`id`),
  KEY `idx_order` (`order_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='订单明细';

-- ----------------------------
-- Table: order_status_log
-- ----------------------------
CREATE TABLE IF NOT EXISTS `order_status_log` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `order_id` bigint NOT NULL,
  `from_status` varchar(30) COLLATE utf8mb4_general_ci DEFAULT NULL,
  `to_status` varchar(30) COLLATE utf8mb4_general_ci NOT NULL,
  `operator` varchar(50) COLLATE utf8mb4_general_ci DEFAULT NULL,
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `idx_order` (`order_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='状态流转日志';

-- ----------------------------
-- Table: orders
-- ----------------------------
CREATE TABLE IF NOT EXISTS `orders` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `order_no` varchar(32) COLLATE utf8mb4_general_ci NOT NULL,
  `user_id` bigint NOT NULL,
  `merchant_id` bigint NOT NULL,
  `rider_id` bigint DEFAULT NULL,
  `address_snapshot` json NOT NULL,
  `dish_amount` decimal(10,2) NOT NULL,
  `delivery_fee` decimal(10,2) NOT NULL,
  `package_fee` decimal(10,2) NOT NULL DEFAULT '0.00',
  `discount_amount` decimal(10,2) NOT NULL DEFAULT '0.00',
  `pay_amount` decimal(10,2) NOT NULL,
  `user_coupon_id` bigint DEFAULT NULL,
  `client_token` varchar(64) COLLATE utf8mb4_general_ci DEFAULT NULL COMMENT '下单幂等令牌（客户端 UUID）',
  `distance_km` decimal(8,3) DEFAULT NULL COMMENT '商家到收货地址的距离(km)，下单时快照',
  `merchant_rate` decimal(5,4) DEFAULT NULL COMMENT '商家抽成比例快照(0~1)',
  `rider_rate` decimal(5,4) DEFAULT NULL COMMENT '骑手抽成比例快照(0~1)',
  `merchant_income` decimal(10,2) DEFAULT NULL COMMENT '商家实收',
  `rider_income` decimal(10,2) DEFAULT NULL COMMENT '骑手配送收入',
  `platform_income` decimal(10,2) DEFAULT NULL COMMENT '平台抽成收入',
  `status` varchar(30) COLLATE utf8mb4_general_ci NOT NULL DEFAULT 'PENDING_PAYMENT',
  `remark` varchar(200) COLLATE utf8mb4_general_ci DEFAULT NULL,
  `pay_time` datetime DEFAULT NULL,
  `accept_time` datetime DEFAULT NULL,
  `pickup_time` datetime DEFAULT NULL,
  `delivered_time` datetime DEFAULT NULL,
  `cancel_reason` varchar(200) COLLATE utf8mb4_general_ci DEFAULT NULL,
  `cancel_by` varchar(20) COLLATE utf8mb4_general_ci DEFAULT NULL,
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_order_no` (`order_no`),
  UNIQUE KEY `uk_user_client_token` (`user_id`,`client_token`),
  KEY `idx_user` (`user_id`,`status`),
  KEY `idx_merchant` (`merchant_id`,`status`),
  KEY `idx_rider` (`rider_id`,`status`),
  KEY `idx_merchant_created` (`merchant_id`,`created_at`),
  KEY `idx_status_delivered` (`status`,`delivered_time`),
  KEY `idx_status_created` (`status`,`created_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='订单主表';

-- ----------------------------
-- Table: payment
-- ----------------------------
CREATE TABLE IF NOT EXISTS `payment` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `order_id` bigint NOT NULL COMMENT '订单ID',
  `order_no` varchar(64) NOT NULL COMMENT '订单号',
  `user_id` bigint NOT NULL,
  `amount` decimal(10,2) NOT NULL COMMENT '支付金额',
  `channel` varchar(16) NOT NULL DEFAULT 'MOCK' COMMENT 'MOCK/ALIPAY/WXPAY',
  `status` varchar(16) NOT NULL DEFAULT 'CREATED' COMMENT 'CREATED/SUCCESS/CLOSED/REFUNDED',
  `trade_no` varchar(64) NOT NULL COMMENT '支付流水号（幂等键）',
  `pay_time` datetime DEFAULT NULL,
  `refund_no` varchar(64) DEFAULT NULL COMMENT '退款流水号',
  `refund_amount` decimal(10,2) DEFAULT NULL,
  `refund_time` datetime DEFAULT NULL,
  `fail_reason` varchar(255) DEFAULT NULL COMMENT 'Mock 失败开关触发时的原因',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_trade_no` (`trade_no`),
  KEY `idx_order_id` (`order_id`),
  KEY `idx_user_id` (`user_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='支付单（含模拟网关凭证与退款记录）';

-- ----------------------------
-- Table: recommend_log
-- ----------------------------
CREATE TABLE IF NOT EXISTS `recommend_log` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `user_id` bigint NOT NULL,
  `dish_id` bigint NOT NULL,
  `merchant_id` bigint NOT NULL,
  `source` varchar(20) COLLATE utf8mb4_general_ci NOT NULL,
  `score` decimal(8,4) NOT NULL,
  `is_exposed` tinyint NOT NULL DEFAULT '1',
  `is_clicked` tinyint NOT NULL DEFAULT '0',
  `is_ordered` tinyint NOT NULL DEFAULT '0',
  `reason` varchar(200) COLLATE utf8mb4_general_ci DEFAULT NULL,
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `idx_user_time` (`user_id`,`created_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='推荐结果日志';

-- ----------------------------
-- Table: review
-- ----------------------------
CREATE TABLE IF NOT EXISTS `review` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `order_id` bigint NOT NULL,
  `user_id` bigint NOT NULL,
  `merchant_id` bigint NOT NULL,
  `rating` tinyint NOT NULL,
  `content` varchar(500) COLLATE utf8mb4_general_ci DEFAULT NULL,
  `images` varchar(1000) COLLATE utf8mb4_general_ci DEFAULT NULL,
  `sentiment` varchar(10) COLLATE utf8mb4_general_ci DEFAULT NULL,
  `sentiment_score` decimal(4,3) DEFAULT NULL,
  `reply` varchar(500) COLLATE utf8mb4_general_ci DEFAULT NULL,
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_order` (`order_id`),
  KEY `idx_merchant` (`merchant_id`,`created_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='订单评价';

-- ----------------------------
-- Table: rider
-- ----------------------------
CREATE TABLE IF NOT EXISTS `rider` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `user_id` bigint NOT NULL,
  `real_name` varchar(50) COLLATE utf8mb4_general_ci NOT NULL,
  `phone` varchar(20) COLLATE utf8mb4_general_ci NOT NULL,
  `vehicle` varchar(20) COLLATE utf8mb4_general_ci NOT NULL DEFAULT '电动车',
  `audit_status` tinyint NOT NULL DEFAULT '0',
  `work_status` tinyint NOT NULL DEFAULT '0' COMMENT '0离线 1空闲 2配送中',
  `today_orders` int NOT NULL DEFAULT '0',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_user` (`user_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='骑手';

-- ----------------------------
-- Table: rider_location
-- ----------------------------
CREATE TABLE IF NOT EXISTS `rider_location` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `rider_id` bigint NOT NULL,
  `order_id` bigint DEFAULT NULL,
  `lng` decimal(10,6) NOT NULL,
  `lat` decimal(10,6) NOT NULL,
  `ts_ms` bigint DEFAULT NULL COMMENT '上报毫秒时间戳（归档水位线）',
  `created_at` datetime(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (`id`),
  KEY `idx_rider_time` (`rider_id`,`created_at`),
  KEY `idx_rider_order_ts` (`rider_id`,`order_id`,`ts_ms`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='骑手轨迹归档';

-- ----------------------------
-- Table: search_history
-- ----------------------------
CREATE TABLE IF NOT EXISTS `search_history` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `user_id` bigint NOT NULL,
  `keyword` varchar(100) COLLATE utf8mb4_general_ci NOT NULL,
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `idx_user` (`user_id`,`created_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='搜索历史';

-- ----------------------------
-- Table: shop_traffic_event
-- ----------------------------
CREATE TABLE IF NOT EXISTS `shop_traffic_event` (
  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '主键',
  `merchant_id` bigint NOT NULL COMMENT '商家ID',
  `user_id` bigint DEFAULT NULL COMMENT '登录用户ID（匿名访客可空）',
  `visitor_key` varchar(64) NOT NULL COMMENT '访客去重标识（已登录为 u:{userId}，未登录为访客ID）',
  `event_type` varchar(24) NOT NULL COMMENT '事件类型：IMPRESSION(店外曝光) / ENTER(进店浏览) / CART_ADD(加购菜品) / ORDER(下单转化)',
  `source` varchar(32) NOT NULL DEFAULT 'DIRECT' COMMENT '来源渠道：HOME_HALL(大厅列表) / STAR_HALL(星选竞价位) / SEARCH(搜索进入) / SEARCH_AD(搜索竞价广告) / RECOMMEND(爆品推荐) / AI_CHAT(AI助手) / DIRECT(其他直达)',
  `dish_id` bigint DEFAULT NULL COMMENT '关联菜品ID（加购/下单明细时记录）',
  `order_id` bigint DEFAULT NULL COMMENT '关联订单ID（下单事件记录）',
  `amount` decimal(10,2) DEFAULT NULL COMMENT '关联金额（下单实付或菜品金额）',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '发生时间',
  PRIMARY KEY (`id`),
  KEY `idx_merchant_time_type` (`merchant_id`,`created_at`,`event_type`),
  KEY `idx_time_type` (`created_at`,`event_type`),
  KEY `idx_merchant_source` (`merchant_id`,`source`,`created_at`),
  KEY `idx_visitor_merchant` (`visitor_key`,`merchant_id`,`created_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='店铺流量与转化埋点事件';

-- ----------------------------
-- Table: shopping_cart
-- ----------------------------
CREATE TABLE IF NOT EXISTS `shopping_cart` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `user_id` bigint NOT NULL,
  `merchant_id` bigint NOT NULL,
  `dish_id` bigint NOT NULL,
  `dish_name` varchar(100) COLLATE utf8mb4_general_ci NOT NULL,
  `image` varchar(255) COLLATE utf8mb4_general_ci DEFAULT NULL,
  `price` decimal(10,2) NOT NULL,
  `quantity` int NOT NULL DEFAULT '1',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_user_dish` (`user_id`,`dish_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='购物车';

-- ----------------------------
-- Table: sys_config
-- ----------------------------
CREATE TABLE IF NOT EXISTS `sys_config` (
  `config_key` varchar(50) COLLATE utf8mb4_general_ci NOT NULL,
  `config_value` varchar(500) COLLATE utf8mb4_general_ci NOT NULL,
  `description` varchar(200) COLLATE utf8mb4_general_ci DEFAULT NULL,
  PRIMARY KEY (`config_key`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='系统配置';

-- ----------------------------
-- Table: tool_call_log
-- ----------------------------
CREATE TABLE IF NOT EXISTS `tool_call_log` (
  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '日志ID',
  `tool_name` varchar(50) COLLATE utf8mb4_unicode_ci NOT NULL COMMENT '工具名称',
  `user_id` bigint DEFAULT NULL COMMENT '调用用户ID',
  `session_id` varchar(64) COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '会话ID',
  `args` longtext COLLATE utf8mb4_unicode_ci COMMENT '调用参数（JSON）',
  `result` longtext COLLATE utf8mb4_unicode_ci COMMENT '返回结果（JSON）',
  `success` tinyint(1) NOT NULL COMMENT '是否执行成功',
  `error_message` varchar(500) COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT '错误信息',
  `duration` bigint DEFAULT NULL COMMENT '执行耗时（毫秒）',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '调用时间',
  PRIMARY KEY (`id`),
  KEY `idx_tool_name` (`tool_name`),
  KEY `idx_user_id` (`user_id`),
  KEY `idx_created_at` (`created_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='AI工具调用日志表';

-- ----------------------------
-- Table: user
-- ----------------------------
CREATE TABLE IF NOT EXISTS `user` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `phone` varchar(20) COLLATE utf8mb4_general_ci NOT NULL,
  `password_hash` varchar(100) COLLATE utf8mb4_general_ci NOT NULL,
  `nickname` varchar(50) COLLATE utf8mb4_general_ci NOT NULL,
  `avatar` varchar(255) COLLATE utf8mb4_general_ci DEFAULT NULL,
  `role` varchar(20) COLLATE utf8mb4_general_ci NOT NULL COMMENT 'USER/MERCHANT/RIDER/ADMIN',
  `status` tinyint NOT NULL DEFAULT '1',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_phone` (`phone`),
  KEY `idx_role_status` (`role`,`status`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='统一账号表';

-- ----------------------------
-- Table: user_behavior
-- ----------------------------
CREATE TABLE IF NOT EXISTS `user_behavior` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `user_id` bigint NOT NULL,
  `merchant_id` bigint NOT NULL,
  `dish_id` bigint DEFAULT NULL,
  `action` varchar(20) COLLATE utf8mb4_general_ci NOT NULL COMMENT 'VIEW/CART/ORDER/FAV/REVIEW',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `idx_user` (`user_id`,`created_at`),
  KEY `idx_dish` (`dish_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='用户行为流水';

-- ----------------------------
-- Table: user_coupon
-- ----------------------------
CREATE TABLE IF NOT EXISTS `user_coupon` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `coupon_id` bigint NOT NULL,
  `user_id` bigint NOT NULL,
  `status` tinyint NOT NULL DEFAULT '0' COMMENT '0未使用 1已使用 2已过期',
  `received_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `used_at` datetime DEFAULT NULL,
  `order_id` bigint DEFAULT NULL,
  PRIMARY KEY (`id`),
  KEY `idx_user_status` (`user_id`,`status`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='用户持有的优惠券';

-- ----------------------------
-- Table: wallet_account
-- ----------------------------
CREATE TABLE IF NOT EXISTS `wallet_account` (
  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '主键',
  `owner_type` varchar(16) NOT NULL COMMENT 'MERCHANT / RIDER',
  `owner_id` bigint NOT NULL COMMENT 'merchant.id 或 rider.id',
  `user_id` bigint NOT NULL COMMENT '关联 user.id',
  `balance` decimal(12,2) NOT NULL DEFAULT '0.00' COMMENT '可用余额（允许负值表示欠款）',
  `frozen_balance` decimal(12,2) NOT NULL DEFAULT '0.00' COMMENT '冻结金额（提现扫码待确认期间冻结）',
  `total_income` decimal(12,2) NOT NULL DEFAULT '0.00' COMMENT '累计订单收入',
  `total_expense` decimal(12,2) NOT NULL DEFAULT '0.00' COMMENT '累计支出（推广扣费/售后退款）',
  `total_recharge` decimal(12,2) NOT NULL DEFAULT '0.00' COMMENT '累计扫码充值/还款',
  `total_withdraw` decimal(12,2) NOT NULL DEFAULT '0.00' COMMENT '累计扫码提现',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_owner` (`owner_type`,`owner_id`),
  KEY `idx_user_id` (`user_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='商家与骑手统一钱包账户';

-- ----------------------------
-- Table: wallet_ledger
-- ----------------------------
CREATE TABLE IF NOT EXISTS `wallet_ledger` (
  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '主键',
  `account_id` bigint NOT NULL COMMENT '钱包账户ID',
  `owner_type` varchar(16) NOT NULL COMMENT 'MERCHANT / RIDER',
  `owner_id` bigint NOT NULL COMMENT 'merchant.id 或 rider.id',
  `biz_type` varchar(32) NOT NULL COMMENT 'ORDER_INCOME/AD_CLICK/REFUND_DEDUCT/RECHARGE/WITHDRAW/DEBT_REPAY/INIT_SETTLE',
  `direction` varchar(8) NOT NULL COMMENT 'IN / OUT',
  `amount` decimal(12,2) NOT NULL COMMENT '变动金额（正数）',
  `balance_before` decimal(12,2) NOT NULL COMMENT '变动前余额',
  `balance_after` decimal(12,2) NOT NULL COMMENT '变动后余额',
  `ref_id` bigint DEFAULT NULL COMMENT '关联业务ID',
  `ref_no` varchar(64) DEFAULT NULL COMMENT '关联业务单号',
  `idempotent_key` varchar(128) DEFAULT NULL COMMENT '幂等防重键（AD_CLICK等可重复流水留NULL）',
  `remark` varchar(255) DEFAULT NULL COMMENT '备注',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_wallet_ledger_idem` (`idempotent_key`),
  KEY `idx_account_time` (`account_id`,`created_at`),
  KEY `idx_ref` (`owner_type`,`owner_id`,`biz_type`,`ref_id`),
  KEY `idx_ref_no` (`owner_type`,`owner_id`,`biz_type`,`ref_no`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='钱包资金流水明细';

-- ----------------------------
-- Table: wallet_trade
-- ----------------------------
CREATE TABLE IF NOT EXISTS `wallet_trade` (
  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '主键',
  `trade_no` varchar(64) NOT NULL COMMENT '扫码交易流水号（WT开头）',
  `account_id` bigint NOT NULL COMMENT '钱包账户ID',
  `owner_type` varchar(16) NOT NULL COMMENT 'MERCHANT / RIDER',
  `owner_id` bigint NOT NULL COMMENT 'merchant.id 或 rider.id',
  `user_id` bigint NOT NULL COMMENT '发起人 user.id',
  `biz_type` varchar(32) NOT NULL COMMENT 'WALLET_RECHARGE/AD_RECHARGE/WALLET_WITHDRAW/REFUND_MAKEUP/DEBT_REPAY',
  `amount` decimal(12,2) NOT NULL COMMENT '扫码确认金额',
  `fee_amount` decimal(12,2) NOT NULL DEFAULT '0.00' COMMENT '手续费',
  `actual_amount` decimal(12,2) NOT NULL DEFAULT '0.00' COMMENT '实际到账/扣除总额',
  `wallet_deduct_amount` decimal(12,2) NOT NULL DEFAULT '0.00' COMMENT '差额补缴时同步从钱包扣除金额',
  `ref_id` bigint DEFAULT NULL COMMENT '关联工单/业务ID',
  `ref_no` varchar(64) DEFAULT NULL COMMENT '关联订单号',
  `title` varchar(128) DEFAULT NULL COMMENT '收银台展示标题',
  `extra_note` varchar(500) DEFAULT NULL COMMENT '附加信息（如审批意见）',
  `status` varchar(16) NOT NULL DEFAULT 'CREATED' COMMENT 'CREATED/SUCCESS/CLOSED/CANCELLED',
  `fail_reason` varchar(255) DEFAULT NULL COMMENT '失败或关闭原因',
  `pay_time` datetime DEFAULT NULL,
  `expire_at` datetime DEFAULT NULL,
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_trade_no` (`trade_no`),
  KEY `idx_account_status` (`account_id`,`status`),
  KEY `idx_ref` (`biz_type`,`ref_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='商家与骑手统一钱包扫码交易单';


-- ----------------------------
-- Table: merchant_ad_recharge
-- ----------------------------
CREATE TABLE IF NOT EXISTS `merchant_ad_recharge` (
  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '主键',
  `merchant_id` bigint NOT NULL COMMENT '商家ID',
  `amount` decimal(10,2) NOT NULL COMMENT '充值金额（元）',
  `balance_after` decimal(10,2) NOT NULL COMMENT '充值后余额（元）',
  `remark` varchar(200) DEFAULT NULL COMMENT '备注',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '充值时间',
  PRIMARY KEY (`id`),
  KEY `idx_merchant_time` (`merchant_id`,`created_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='商户推广账户充值记录';

-- ----------------------------
-- Table: platform_announcement
-- ----------------------------
CREATE TABLE IF NOT EXISTS `platform_announcement` (
  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '主键',
  `title` varchar(120) NOT NULL COMMENT '公告标题',
  `content` text NOT NULL COMMENT '公告正文',
  `target_roles` varchar(64) NOT NULL DEFAULT 'ALL' COMMENT '目标受众：ALL/USER/MERCHANT/RIDER 或逗号组合',
  `level` varchar(16) NOT NULL DEFAULT 'INFO' COMMENT '级别：INFO/IMPORTANT/URGENT',
  `pinned` tinyint NOT NULL DEFAULT '0' COMMENT '是否置顶：1=置顶',
  `status` tinyint NOT NULL DEFAULT '1' COMMENT '状态：1=已发布 / 0=已下架',
  `publisher_name` varchar(64) DEFAULT '平台运营' COMMENT '发布人',
  `published_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '发布时间',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `idx_status_pub` (`status`,`pinned`,`published_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='平台系统公告';

-- ----------------------------
-- Table: announcement_read
-- ----------------------------
CREATE TABLE IF NOT EXISTS `announcement_read` (
  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '主键',
  `announcement_id` bigint NOT NULL COMMENT '公告ID',
  `user_id` bigint NOT NULL COMMENT '阅读用户ID',
  `dismiss_popup` tinyint NOT NULL DEFAULT '0' COMMENT '1=看完后勾选不再弹出',
  `read_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '阅读时间',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_ann_user` (`announcement_id`,`user_id`),
  KEY `idx_user` (`user_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='平台公告阅读与不再弹出记录';

-- ----------------------------
-- Table: platform_log
-- ----------------------------
CREATE TABLE IF NOT EXISTS `platform_log` (
  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '主键',
  `user_id` bigint DEFAULT NULL COMMENT '操作人 user.id（匿名访客可空）',
  `actor_name` varchar(80) NOT NULL DEFAULT '匿名访客' COMMENT '操作人昵称/手机号',
  `actor_role` varchar(16) NOT NULL DEFAULT 'GUEST' COMMENT 'USER/MERCHANT/RIDER/ADMIN/GUEST',
  `module` varchar(32) NOT NULL DEFAULT 'BROWSE' COMMENT '业务模块',
  `action` varchar(64) NOT NULL COMMENT '行为动作码',
  `summary` varchar(500) NOT NULL COMMENT '可读中文摘要',
  `method` varchar(12) DEFAULT NULL COMMENT 'HTTP方法',
  `path` varchar(200) DEFAULT NULL COMMENT '请求路径',
  `target_type` varchar(32) DEFAULT NULL COMMENT '目标类型',
  `target_id` varchar(64) DEFAULT NULL COMMENT '目标ID',
  `status_code` int NOT NULL DEFAULT '200' COMMENT '状态码',
  `duration_ms` bigint NOT NULL DEFAULT '0' COMMENT '耗时(ms)',
  `ip` varchar(64) DEFAULT NULL COMMENT '来源IP',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '发生时间',
  PRIMARY KEY (`id`),
  KEY `idx_created` (`created_at`),
  KEY `idx_role_module` (`actor_role`,`module`,`created_at`),
  KEY `idx_user_time` (`user_id`,`created_at`),
  KEY `idx_status_created` (`status_code`,`created_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='全平台用户点击与业务行为日志';

SET FOREIGN_KEY_CHECKS = 1;
