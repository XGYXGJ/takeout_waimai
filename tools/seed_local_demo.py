#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
围绕当前真实定位（广东省阳江市江城区·富和海岸城 / 建设路 / 观光北路 / 御景豪园核心圈）
生成全面、真实、幂等的全链路演示数据：
- 18 家真实周边商户（覆盖 6 大分类）+ 54 个菜品分类 + 108 道带多规格菜品
- 24 位周边小区用户 + 34 条真实收货地址 + 主演示用户默认阳江地址
- 14 位阳江骑手（空闲/配送中/休息/待审核）+ 实时 GPS 配送轨迹
- 120 笔全状态订单（含最近 14 天已送达、待商家接单、待骑手抢单、配送中、已取消/退款）
- 60 条带情感分析评价、26 张有效优惠券、16 条搜索 CPC 竞价、阳江市本周星选 Top3 + 下周竞价
- 14 天 dish_sales_daily、shop_traffic_event（含 STAR_HALL 转化漏斗）、user_behavior、收藏、搜索历史、IM 会话、钱包与流水

所有新增数据均使用独立 ID 段（3001+ / 6001+），可重复运行且不破坏旧数据。
"""

import datetime
import json
import math
import os
import random
from decimal import Decimal
import pymysql

random.seed(20261219)

ENV_PATH = r'e:\BiSHe\waimai\.env'
PWD_HASH_123456 = '$2a$10$hTQEy9P8TDieMk0cZ1GZmOrSplCpd7cMFSL/lsVuLzO5DcegIMz.2'

NOW = datetime.datetime.now().replace(microsecond=0)
TODAY = NOW.date()
ISO_YEAR, ISO_WEEK, _ = TODAY.isocalendar()
CUR_WEEK_KEY = f'{ISO_YEAR}-W{ISO_WEEK:02d}'
NEXT_WEEK_DATE = TODAY + datetime.timedelta(days=7)
NY, NW, _ = NEXT_WEEK_DATE.isocalendar()
NEXT_WEEK_KEY = f'{NY}-W{NW:02d}'

# 中心坐标（高德 GCJ-02：广东省阳江市江城区城北街道 观光北路/建设路 富和·海岸城）
CENTER_LNG = 111.942799
CENTER_LAT = 21.878056


def load_env():
    env = {}
    if os.path.exists(ENV_PATH):
        with open(ENV_PATH, encoding='utf-8') as f:
            for line in f:
                line = line.strip()
                if line and not line.startswith('#') and '=' in line:
                    k, v = line.split('=', 1)
                    env[k.strip()] = v.strip().strip('"').strip("'")
    return env


def haversine_km(lng1, lat1, lng2, lat2):
    r = 6371.0
    p1, p2 = math.radians(lat1), math.radians(lat2)
    dp = math.radians(lat2 - lat1)
    dl = math.radians(lng2 - lng1)
    a = math.sin(dp / 2) ** 2 + math.cos(p1) * math.cos(p2) * math.sin(dl / 2) ** 2
    return round(2 * r * math.asin(math.sqrt(a)), 2)


# 通用菜品规格模板
SPEC_RICE = json.dumps([
    {"name": "份量", "options": [{"label": "标准份", "delta": 0}, {"label": "加量装", "delta": 5}]},
    {"name": "加料", "options": [{"label": "原味", "delta": 0}, {"label": "加卤蛋", "delta": 2.5}, {"label": "加老火例汤", "delta": 6}]},
], ensure_ascii=False)

SPEC_SPICY = json.dumps([
    {"name": "辣度", "options": [{"label": "不辣/原味", "delta": 0}, {"label": "微辣", "delta": 0}, {"label": "中辣", "delta": 0}, {"label": "特辣", "delta": 1}]},
    {"name": "份量", "options": [{"label": "单人份", "delta": 0}, {"label": "双人共享", "delta": 12}]},
], ensure_ascii=False)

SPEC_DRINK = json.dumps([
    {"name": "甜度", "options": [{"label": "五分糖(推荐)", "delta": 0}, {"label": "三分糖", "delta": 0}, {"label": "不另外加糖", "delta": 0}, {"label": "标准糖", "delta": 0}]},
    {"name": "温度", "options": [{"label": "少冰", "delta": 0}, {"label": "去冰", "delta": 0}, {"label": "温热", "delta": 0}]},
    {"name": "杯型", "options": [{"label": "中杯", "delta": 0}, {"label": "大杯", "delta": 3}]},
], ensure_ascii=False)

SPEC_BURGER = json.dumps([
    {"name": "套餐", "options": [{"label": "单品", "delta": 0}, {"label": "加薯条+可乐", "delta": 9}]},
    {"name": "口味", "options": [{"label": "标准口味", "delta": 0}, {"label": "免沙拉酱", "delta": 0}]},
], ensure_ascii=False)

SPEC_NOODLE = json.dumps([
    {"name": "加料", "options": [{"label": "标准配料", "delta": 0}, {"label": "加滑蛋", "delta": 3}, {"label": "加鲜虾", "delta": 6}]},
    {"name": "酱料", "options": [{"label": "传统豉油", "delta": 0}, {"label": "花生酱+甜酱", "delta": 0}, {"label": "加辣椒圈", "delta": 0}]},
], ensure_ascii=False)


# 18 家阳江市江城区真实周边商户（全部复用已验证存在的高清实拍图片，零裂图）
MERCHANTS = [
    {
        'id': 3001, 'phone': '13900004001', 'shop_name': '永佳鹅乸饭·阳江老字号(金郊店)', 'cat': 1,
        'logo': '/uploads/demo/shop-2003-logo.jpg', 'cover': '/uploads/demo/shop-2003-cover.jpg',
        'notice': '阳江非遗风味！每日现炒黄鬃鹅乸饭，满35减6，满60减12~',
        'address': '广东省阳江市江城区江春路与金山路交叉口北侧金郊集贸城A12铺',
        'lng': 111.944977, 'lat': 21.881287, 'hours': '09:30-21:30',
        'min_order': 18.0, 'delivery_fee': 2.5, 'radius': 7.0, 'pkg': 1.5,
        'rating': 4.9, 'monthly_sales': 3180, 'ad_balance': 320.0,
        'full_red': '[{"threshold":35,"reduce":6},{"threshold":60,"reduce":12}]',
        'cats': ['招牌鹅乸饭', '烧腊双拼', '老火炖汤'],
        'dishes': [
            (0, '招牌黄鬃鹅乸饭', '精选阳江本地黄鬃鹅肉切粒，配秘制豉油与腊味大火现炒，粒粒焦香', '/uploads/demo/dish-3001.jpg', 26.0, 30.0, '招牌,阳江特色,热销', 1, '黄鬃鹅肉、丝苗米、广式腊肠、葱花', '约450g', '咸香鲜美', SPEC_RICE, 920),
            (0, '古法白切鹅饭', '皮爽肉滑，配现捣沙姜蒜蓉蘸料，解馋下饭', '/uploads/demo/dish-3003.jpg', 28.0, 32.0, '招牌,粤味', 1, '本地草鹅、沙姜、青菜、丝苗米', '约460g', '清鲜原味', SPEC_RICE, 640),
            (1, '深井烧鹅拼叉烧饭', '脆皮烧鹅搭蜜汁梅头叉烧，双倍满足', '/uploads/demo/dish-3002.jpg', 32.0, 38.0, '双拼,热销', 1, '脆皮烧鹅、蜜汁叉烧、菜心、米饭', '约500g', '焦香微甜', SPEC_RICE, 780),
            (1, '豉油皇鸡爪例牌', '软糯脱骨，卤香浓郁，佐餐必点', '/uploads/demo/dish-3005.jpg', 18.0, 22.0, '卤味,小吃', 0, '鸡爪、头抽豉油、八角桂皮', '约260g', '咸甜浓香', None, 410),
            (2, '猪骨菜干老火例汤', '慢火熬足4小时，清润降火', '/uploads/demo/dish-3006.jpg', 10.0, 12.0, '老火汤,养生', 0, '筒骨、白菜干、蜜枣、南北杏', '约380ml', '清甜鲜醇', None, 520),
            (2, '烧鸭例牌(半份)', '皮脆肉嫩，配酸梅酱解腻', '/uploads/demo/dish-3004.jpg', 34.0, 39.0, '烧腊,加菜', 0, '樱桃谷鸭、酸梅酱', '约350g', '香脆鲜嫩', None, 310),
        ],
    },
    {
        'id': 3002, 'phone': '13900004002', 'shop_name': '冲口现炒快餐(嘉怡大厦店)', 'cat': 1,
        'logo': '/uploads/demo/shop-1-logo.jpg', 'cover': '/uploads/demo/shop-1-cover.jpg',
        'notice': '拒绝预制菜！明厨猛火现炒，午晚高峰15分钟极速出餐',
        'address': '广东省阳江市江城区建设路嘉怡大厦A106号商铺',
        'lng': 111.943722, 'lat': 21.879506, 'hours': '09:00-21:00',
        'min_order': 15.0, 'delivery_fee': 2.0, 'radius': 6.0, 'pkg': 1.0,
        'rating': 4.8, 'monthly_sales': 2650, 'ad_balance': 180.0,
        'full_red': '[{"threshold":25,"reduce":4},{"threshold":45,"reduce":9}]',
        'cats': ['现炒盖饭', '炒饭粉面', '解腻饮品'],
        'dishes': [
            (0, '招牌红烧肉盖饭', '肥而不腻五花肉慢炖收汁，汤汁拌饭一绝', '/uploads/demo/dish-1.jpg', 24.0, 28.0, '招牌,下饭,热销', 1, '带皮五花肉、鹌鹑蛋、西兰花、米饭', '约480g', '咸甜浓郁', SPEC_RICE, 830),
            (0, '农家小炒肉盖饭', '螺丝椒大火爆炒土猪肉，锅气十足', '/uploads/demo/dish-3209.jpg', 22.0, 26.0, '微辣,现炒', 1, '土猪前腿肉、螺丝椒、豆豉、米饭', '约460g', '微辣咸香', SPEC_SPICY, 710),
            (0, '宫保鸡丁盖饭', '鲜嫩鸡腿丁配酥脆花生米，经典下饭', '/uploads/demo/dish-2.jpg', 20.0, 24.0, '微辣,性价比', 1, '鸡腿肉、花生米、胡萝卜、黄瓜', '约450g', '酸甜微辣', SPEC_RICE, 560),
            (1, '金沙扬州炒饭', '隔夜丝苗米配虾仁火腿蛋液翻炒，粒粒分明', '/uploads/demo/dish-3.jpg', 18.0, 21.0, '主食,不辣', 0, '丝苗米、虾仁、火腿丁、鸡蛋', '约420g', '咸鲜清香', SPEC_RICE, 490),
            (1, '番茄滑蛋手工面', '现熬番茄浓汤配嫩滑炒蛋，酸甜开胃', '/uploads/demo/dish-4.jpg', 16.0, 19.0, '面食,清淡', 0, '新疆番茄、土鸡蛋、碱水面', '约500g', '酸甜鲜美', SPEC_NOODLE, 380),
            (2, '冰镇老北京酸梅汤', '乌梅山楂现煮冰镇，爽口解腻', '/uploads/demo/dish-5.jpg', 6.0, 8.0, '饮品,解腻', 0, '乌梅、山楂、甘草、冰糖', '450ml', '酸甜冰爽', None, 620),
        ],
    },
    {
        'id': 3003, 'phone': '13900004003', 'shop_name': '老班长隆江猪脚饭(建设一路店)', 'cat': 1,
        'logo': '/uploads/demo/shop-2003-logo.jpg', 'cover': '/uploads/demo/shop-1-cover.jpg',
        'notice': '潮汕卤水老汤每天现卤，肥而不腻、软糯Q弹，加饭免费！',
        'address': '广东省阳江市江城区建设一路243号华兴雅苑首层08铺',
        'lng': 111.944649, 'lat': 21.875662, 'hours': '09:30-22:30',
        'min_order': 16.0, 'delivery_fee': 2.0, 'radius': 6.0, 'pkg': 1.0,
        'rating': 4.8, 'monthly_sales': 2890, 'ad_balance': 210.0,
        'full_red': '[{"threshold":28,"reduce":5},{"threshold":50,"reduce":10}]',
        'cats': ['招牌猪脚饭', '烧腊拼盘', '卤味例汤'],
        'dishes': [
            (0, '招牌四点金猪脚饭', '猪脚最精华部位，软糯胶质满满，配酸菜卤豆腐', '/uploads/demo/dish-1.jpg', 25.0, 29.0, '招牌,热销,胶原满满', 1, '隆江卤猪脚、酸菜、卤豆干、米饭', '约500g', '卤香醇厚', SPEC_RICE, 960),
            (0, '猪脚拼白切鸡双拼饭', '猪脚软糯+白切鸡鲜嫩，一次尝遍双美味', '/uploads/demo/dish-3003.jpg', 29.0, 34.0, '双拼,人气', 1, '卤猪脚、白切鸡、菜心、米饭', '约520g', '咸香鲜嫩', SPEC_RICE, 740),
            (1, '蜜汁叉烧拼烧鸭饭', '广式经典烧腊双拼，配特调烧汁', '/uploads/demo/dish-3002.jpg', 27.0, 31.0, '烧腊,不辣', 1, '叉烧、脆皮烧鸭、酸菜、米饭', '约490g', '咸甜焦香', SPEC_RICE, 610),
            (1, '卤水五花腩肉饭', '肥瘦相间三层腩，入口即化', '/uploads/demo/dish-1003.jpg', 23.0, 26.0, '卤味,下饭', 0, '卤五花肉、青菜、米饭', '约470g', '酱香浓厚', SPEC_RICE, 480),
            (2, '苦瓜排骨老火汤', '清热解暑，回甘清甜', '/uploads/demo/dish-3006.jpg', 9.0, 12.0, '例汤', 0, '排骨、苦瓜、黄豆', '360ml', '清甜微苦', None, 430),
            (2, '手打柠檬绿茶', '清爽解腻好搭档', '/uploads/demo/dish-6.jpg', 8.0, 10.0, '饮品', 0, '香水柠檬、绿茶', '500ml', '酸甜清香', SPEC_DRINK, 510),
        ],
    },
    {
        'id': 3004, 'phone': '13900004004', 'shop_name': '莫大厨·阳江海鲜家宴(富和海岸城店)', 'cat': 2,
        'logo': '/uploads/demo/shop-1003-logo.jpg', 'cover': '/uploads/demo/shop-2003-cover.jpg',
        'notice': '闸坡直供鲜活海鲜！招牌阳江豆豉炒花甲、白灼海虾现点现做',
        'address': '广东省阳江市江城区观光北路8号富和·海岸城首层108铺',
        'lng': 111.941182, 'lat': 21.876089, 'hours': '10:30-22:30',
        'min_order': 35.0, 'delivery_fee': 3.5, 'radius': 8.0, 'pkg': 2.0,
        'rating': 4.9, 'monthly_sales': 1960, 'ad_balance': 260.0,
        'full_red': '[{"threshold":58,"reduce":8},{"threshold":98,"reduce":18}]',
        'cats': ['闸坡海鲜', '粤式热炒', '主食汤品'],
        'dishes': [
            (0, '阳江豆豉紫苏炒花甲', '地道阳江黑豆豉配新鲜紫苏猛火爆炒，鲜香无沙', '/uploads/demo/dish-3210.jpg', 36.0, 42.0, '招牌,阳江特色,海鲜', 1, '鲜活花甲、阳江黑豆豉、紫苏叶、红椒', '约500g', '鲜香微辣', SPEC_SPICY, 720),
            (0, '鲜嫩三文鱼刺身拼盘', '厚切冰鲜挪威三文鱼，附现磨芥末与日式酱油', '/uploads/demo/dish-1013.jpg', 58.0, 68.0, '海鲜,招牌', 1, '挪威三文鱼、北极贝、青芥末', '约260g', '鲜甜嫩滑', None, 540),
            (0, '日式照烧鳗鱼海鲜饭', '整片蒲烧厚鳗盖在热米饭上，浓汁拌饭超满足', '/uploads/demo/dish-1016.jpg', 46.0, 52.0, '主食,人气', 1, '蒲烧活鳗、玉子烧、越光米、海苔丝', '约450g', '咸甜鲜香', SPEC_RICE, 490),
            (1, '鲜炒黄牛肉配彩椒', '鲜切黄牛肉滑嫩入味，下饭神器', '/uploads/demo/dish-3208.jpg', 48.0, 56.0, '粤菜,热炒', 0, '黄牛肉、彩椒、蒜薹、姜丝', '约380g', '鲜香微辣', SPEC_SPICY, 430),
            (2, '海鲜蒸蛋茶碗蒸', '嫩滑如布丁，内含虾仁蟹柳与蛤蜊鲜汁', '/uploads/demo/dish-1018.jpg', 18.0, 22.0, '鲜美,不辣', 0, '土鸡蛋、鲜虾仁、蛤蜊高汤', '约260g', '清鲜嫩滑', None, 370),
            (2, '海带豆腐鲜味噌汤', '鲜美暖胃海鲜例汤', '/uploads/demo/dish-1017.jpg', 12.0, 15.0, '汤品', 0, '嫩豆腐、裙带菜、昆布汤底', '350ml', '清鲜暖胃', None, 310),
        ],
    },
    {
        'id': 3005, 'phone': '13900004005', 'shop_name': '海岸城兄弟烤鱼(富和海岸城1期店)', 'cat': 2,
        'logo': '/uploads/demo/shop-1001-logo.jpg', 'cover': '/uploads/demo/shop-1001-cover.jpg',
        'notice': '活鱼现杀炭火烤制！铝箔保温配送，到家依然滚烫焦香~',
        'address': '广东省阳江市江城区滨江东路10号富和海岸城1期102商铺',
        'lng': 111.941114, 'lat': 21.875456, 'hours': '11:00-01:30',
        'min_order': 45.0, 'delivery_fee': 4.0, 'radius': 8.0, 'pkg': 3.0,
        'rating': 4.8, 'monthly_sales': 1840, 'ad_balance': 240.0,
        'full_red': '[{"threshold":68,"reduce":10},{"threshold":118,"reduce":22}]',
        'cats': ['招牌炭火烤鱼', '川味硬菜', '解辣小吃'],
        'dishes': [
            (0, '青花椒现烤清江鱼(单/双人)', '鲜活清江鱼少刺肉嫩，青花椒麻香四溢，配千页豆腐娃娃菜', '/uploads/demo/dish-1001.jpg', 68.0, 78.0, '招牌,夜宵,热销', 1, '清江鱼约1.8斤、青花椒、藕片、宽粉', '约1100g', '鲜麻微辣', SPEC_SPICY, 690),
            (0, '阳江豆豉蒜香烤凌波鱼', '不辣也能吃得很过瘾，满满金银蒜与阳江豆豉香气', '/uploads/demo/dish-1004.jpg', 62.0, 72.0, '不辣,招牌', 1, '无骨凌波鱼、金银蒜、阳江豆豉、金针菇', '约980g', '蒜香浓醇', SPEC_SPICY, 580),
            (1, '川味水煮嫩牛肉', '大片滑嫩牛肉配豆芽莴笋，麻辣鲜香', '/uploads/demo/dish-1001.jpg', 46.0, 52.0, '川菜,麻辣', 1, '牛里脊、黄豆芽、干辣椒、花椒', '约550g', '麻辣过瘾', SPEC_SPICY, 460),
            (1, '川香麻婆嫩豆腐', '豆腐滑嫩入味，一勺能拌半碗饭', '/uploads/demo/dish-1002.jpg', 22.0, 26.0, '下饭,川味', 0, '嫩豆腐、牛肉末、郫县豆瓣', '约420g', '麻辣鲜香', SPEC_SPICY, 510),
            (2, '现炸椒盐小酥肉', '外酥里嫩，撒上秘制椒盐越嚼越香', '/uploads/demo/dish-3829.jpg', 20.0, 24.0, '小吃,必点', 0, '猪里脊、花椒粉、红薯淀粉', '约240g', '酥香微麻', None, 620),
            (2, '红糖糍粑冰粉', '手工冰粉配红糖醪糟花生碎，烤鱼解辣绝配', '/uploads/demo/dish-1006.jpg', 11.0, 14.0, '解辣,甜品', 0, '手搓冰粉、古法红糖、葡萄干、山楂碎', '380g', '清凉甘甜', None, 730),
        ],
    },
    {
        'id': 3006, 'phone': '13900004006', 'shop_name': '湘聚小厨·现炒湘菜(御景豪园店)', 'cat': 2,
        'logo': '/uploads/demo/shop-2004-logo.jpg', 'cover': '/uploads/demo/shop-2004-cover.jpg',
        'notice': '湘菜大师掌勺，鲜辣椒猛火现炒，送五常香米饭~',
        'address': '广东省阳江市江城区创业北路263号御景豪园24幢1层102铺',
        'lng': 111.947077, 'lat': 21.877269, 'hours': '10:30-22:00',
        'min_order': 25.0, 'delivery_fee': 3.0, 'radius': 7.0, 'pkg': 2.0,
        'rating': 4.8, 'monthly_sales': 1720, 'ad_balance': 190.0,
        'full_red': '[{"threshold":45,"reduce":7},{"threshold":80,"reduce":15}]',
        'cats': ['招牌湘菜', '风味小炒', '主食煲仔'],
        'dishes': [
            (0, '鲜椒小炒黄牛肉', '30秒猛火爆炒嫩黄牛，泡椒小米辣提鲜', '/uploads/demo/dish-3208.jpg', 46.0, 52.0, '招牌,热销,香辣', 1, '湘西黄牛肉、杭椒、小米辣、野山椒', '约380g', '香辣鲜嫩', SPEC_SPICY, 670),
            (0, '湘西土匪鸭(招牌)', '农家土鸭干香入味，越啃越香', '/uploads/demo/dish-3207.jpg', 48.0, 55.0, '招牌,硬菜', 1, '农家麻鸭、生姜、干辣椒、啤酒', '约500g', '香辣醇厚', SPEC_SPICY, 510),
            (1, '农家辣椒炒土猪肉', '湖南下饭王，肥肉煸出猪油香气扑鼻', '/uploads/demo/dish-3209.jpg', 34.0, 39.0, '下饭,招牌', 1, '土猪五花肉、螺丝椒、浏阳豆豉', '约400g', '香辣咸鲜', SPEC_SPICY, 740),
            (1, '川湘回锅肉', '灯盏窝五花肉配蒜苗爆炒', '/uploads/demo/dish-1003.jpg', 36.0, 42.0, '下饭', 0, '五花肉、青蒜苗、红椒、豆瓣酱', '约380g', '咸香微辣', SPEC_SPICY, 430),
            (2, '腊味紫砂煲仔饭', '锅巴金黄酥脆，腊肠腊肉油润鲜香', '/uploads/demo/dish-3211.jpg', 28.0, 32.0, '主食,锅巴', 0, '广式腊肠、湘西腊肉、丝苗米、青菜', '约480g', '咸香焦脆', SPEC_RICE, 560),
            (2, '五常现蒸白米饭', '东北五常稻花香，颗粒饱满', '/uploads/demo/dish-3212.jpg', 3.0, 4.0, '主食', 0, '五常大米', '约220g', '清甜米香', None, 1280),
        ],
    },
    {
        'id': 3007, 'phone': '13900004007', 'shop_name': '日日照·荔枝木炭烧鸡(金郊店)', 'cat': 2,
        'logo': '/uploads/demo/shop-2003-logo.jpg', 'cover': '/uploads/demo/shop-2004-cover.jpg',
        'notice': '现烤荔枝木烧鸡，金黄酥脆爆汁！附一次性手套与秘制蘸料',
        'address': '广东省阳江市江城区江春路与金山路交叉口北150米金郊美食街6号',
        'lng': 111.944632, 'lat': 21.881818, 'hours': '11:00-23:30',
        'min_order': 28.0, 'delivery_fee': 3.0, 'radius': 7.0, 'pkg': 2.0,
        'rating': 4.9, 'monthly_sales': 2110, 'ad_balance': 170.0,
        'full_red': '[{"threshold":50,"reduce":8},{"threshold":88,"reduce":16}]',
        'cats': ['招牌烧鸡', '夜宵烧烤', '配餐主食'],
        'dishes': [
            (0, '招牌荔枝木炭烧鸡(整只)', '阳江走地三黄鸡现烤，外皮脆如纸、撕开飙汁', '/uploads/demo/dish-3004.jpg', 56.0, 65.0, '招牌,爆汁,夜宵', 1, '三黄走地鸡约2斤、秘制香料', '整只约900g', '焦香鲜嫩', None, 810),
            (0, '炭烧鸡单人解馋餐(半只+饭)', '半只脆皮烧鸡配米饭与例汤，一人吃超爽', '/uploads/demo/dish-3001.jpg', 32.0, 38.0, '单人餐,热销', 1, '炭烧鸡半只、丝苗米、紫菜汤', '约650g', '香脆多汁', SPEC_RICE, 760),
            (1, '蜜汁炭烤猪排骨', '秘制蜂蜜腌制炭火慢烤，外焦里嫩', '/uploads/demo/dish-3002.jpg', 38.0, 45.0, '炭烤,人气', 1, '精选肋排、蜂蜜、白芝麻', '约380g', '焦甜咸香', None, 540),
            (1, '香辣炭烤鸡翅(4只)', '外皮微焦，鲜嫩多汁', '/uploads/demo/dish-4031.jpg', 22.0, 26.0, '夜宵,微辣', 0, '鸡中翅4只、秘制孜然辣椒面', '约240g', '香辣焦香', SPEC_SPICY, 630),
            (2, '腊味炒饭', '铁锅猛火翻炒，焦香弹牙', '/uploads/demo/dish-3.jpg', 19.0, 22.0, '主食', 0, '丝苗米、广式腊肠、鸡蛋、青豆', '约430g', '咸香锅气', SPEC_RICE, 420),
            (2, '冰镇酸梅解腻茶', '烧烤好拍档，清凉解腻', '/uploads/demo/dish-5.jpg', 7.0, 9.0, '饮品', 0, '乌梅、陈皮、山楂', '480ml', '酸甜爽口', None, 580),
        ],
    },
    {
        'id': 3008, 'phone': '13900004008', 'shop_name': '霞姐砂锅海鲜粥档(富和海岸城店)', 'cat': 6,
        'logo': '/uploads/demo/shop-2005-logo.jpg', 'cover': '/uploads/demo/shop-2005-cover.jpg',
        'notice': '阳江深夜暖胃食堂！生米现煲潮汕海鲜砂锅粥，暖心又鲜甜',
        'address': '广东省阳江市江城区观光北路富和·海岸城维多利亚A10商铺',
        'lng': 111.941170, 'lat': 21.875989, 'hours': '07:00-02:00',
        'min_order': 18.0, 'delivery_fee': 2.5, 'radius': 7.0, 'pkg': 1.5,
        'rating': 4.9, 'monthly_sales': 3040, 'ad_balance': 290.0,
        'full_red': '[{"threshold":30,"reduce":5},{"threshold":55,"reduce":10}]',
        'cats': ['生滚海鲜粥', '阳江特色小吃', '广式粉面'],
        'dishes': [
            (0, '招牌鲜虾干贝砂锅粥', '生米明火现熬，活虾配瑶柱冬菜，米粒开花鲜掉眉毛', '/uploads/demo/dish-3417.jpg', 32.0, 38.0, '招牌,暖胃,热销', 1, '东北珍珠米、鲜活基围虾、瑶柱、冬菜', '约650g', '清鲜甘甜', None, 980),
            (0, '传统荔湾艇仔粥', '鱼片、浮皮、花生、蛋丝满满一碗，料足暖心', '/uploads/demo/dish-3417.jpg', 18.0, 22.0, '经典,早餐夜宵', 1, '鲩鱼片、油条段、花生、葱花、瘦肉', '约550g', '鲜滑绵密', None, 860),
            (1, '阳江地道猪肠碌(3条装)', '粉皮卷入豆芽炒河粉，浇上特调牛腩汁与白芝麻', '/uploads/demo/dish-3416.jpg', 15.0, 18.0, '阳江特色,招牌', 1, '手工拉肠皮、绿豆芽、细河粉、牛腩汁', '约360g', '咸香爽滑', SPEC_NOODLE, 1120),
            (1, '鲜虾滑蛋肠粉', '现磨米浆现蒸，每口都有弹牙大虾仁', '/uploads/demo/dish-3413.jpg', 16.0, 19.0, '早茶,热门', 0, '晚造米浆、鲜虾仁、土鸡蛋、生菜', '约340g', '滑嫩鲜甜', SPEC_NOODLE, 740),
            (2, '港式鲜虾云吞面', '大地鱼熬汤配竹升面，云吞皮薄馅大', '/uploads/demo/dish-3418.jpg', 20.0, 24.0, '面食,汤面', 0, '竹升面、鲜虾猪肉云吞6颗、韭黄', '约520g', '鲜香弹牙', SPEC_NOODLE, 620),
            (2, '老火猪骨养生汤', '清润滋补配粥小菜', '/uploads/demo/dish-3006.jpg', 11.0, 14.0, '炖汤', 0, '猪筒骨、胡萝卜、玉米', '380ml', '清甜鲜美', None, 390),
        ],
    },
    {
        'id': 3009, 'phone': '13900004009', 'shop_name': '江春老字号·簸箕肠粉(江春路店)', 'cat': 6,
        'logo': '/uploads/demo/shop-2005-logo.jpg', 'cover': '/uploads/demo/shop-2005-cover.jpg',
        'notice': '石磨现磨早造米浆！竹编簸箕蒸制，薄透爽滑有米香',
        'address': '广东省阳江市江城区江春路一街与建设路交叉口东北240米',
        'lng': 111.947244, 'lat': 21.876648, 'hours': '06:30-14:30',
        'min_order': 12.0, 'delivery_fee': 2.0, 'radius': 6.0, 'pkg': 1.0,
        'rating': 4.8, 'monthly_sales': 2560, 'ad_balance': 150.0,
        'full_red': '[{"threshold":20,"reduce":3},{"threshold":35,"reduce":6}]',
        'cats': ['石磨簸箕肠', '特色猪肠碌', '生滚粥面'],
        'dishes': [
            (0, '石磨鲜虾簸箕肠粉', '薄如蝉翼，内卷整颗鲜虾与脆生菜，浇花生油与自熬豉油', '/uploads/demo/dish-3413.jpg', 15.0, 18.0, '招牌,早餐,热销', 1, '石磨米浆、鲜虾仁、生菜、自制豉油', '约350g', '爽滑鲜香', SPEC_NOODLE, 910),
            (0, '嫩滑牛肉簸箕肠粉', '现切牛里脊腌制入味，滑嫩爽口', '/uploads/demo/dish-3414.jpg', 14.0, 17.0, '招牌,人气', 1, '石磨米浆、鲜牛肉、鸡蛋、葱花', '约350g', '鲜嫩弹滑', SPEC_NOODLE, 820),
            (0, '鸡蛋瘦肉传统肠粉', '经典广式早茶标配，百吃不厌', '/uploads/demo/dish-3415.jpg', 11.0, 13.0, '经典,高性价比', 1, '石磨米浆、土鸡蛋、鲜瘦肉', '约340g', '清鲜嫩滑', SPEC_NOODLE, 790),
            (1, '阳江牛腩汁猪肠碌', '地道江城风味，一口回到童年', '/uploads/demo/dish-3416.jpg', 12.0, 15.0, '阳江必吃', 0, '米皮、炒粉、芽菜、牛腩汁、白芝麻', '约320g', '咸香软糯', SPEC_NOODLE, 680),
            (2, '生滚皮蛋瘦肉粥', '绵稠顺滑，现点现滚热气腾腾', '/uploads/demo/dish-3417.jpg', 12.0, 15.0, '粥品,暖胃', 0, '松花皮蛋、咸瘦肉、丝苗米、姜丝', '约480g', '咸鲜绵密', None, 570),
            (2, '鲜虾竹升云吞面', '汤鲜面爽，早午餐首选', '/uploads/demo/dish-3418.jpg', 17.0, 20.0, '面食', 0, '竹升面、鲜虾云吞、生菜', '约480g', '鲜美爽弹', SPEC_NOODLE, 460),
        ],
    },
    {
        'id': 3010, 'phone': '13900004010', 'shop_name': '民悦早茶点心·鲜肉包(御景豪园店)', 'cat': 6,
        'logo': '/uploads/demo/shop-2005-logo.jpg', 'cover': '/uploads/demo/shop-2006-cover.jpg',
        'notice': '手工现包现蒸，广式点心全天供应！早起不用排队~',
        'address': '广东省阳江市江城区城北街道创业北路263号御景豪园3期100铺',
        'lng': 111.947332, 'lat': 21.876921, 'hours': '06:30-20:30',
        'min_order': 15.0, 'delivery_fee': 2.0, 'radius': 6.0, 'pkg': 1.0,
        'rating': 4.8, 'monthly_sales': 2240, 'ad_balance': 140.0,
        'full_red': '[{"threshold":25,"reduce":4},{"threshold":42,"reduce":8}]',
        'cats': ['广式手工点心', '粥粉套餐', '茶饮甜点'],
        'dishes': [
            (0, '手工鲜肉大包拼流沙包(4只)', '老面发酵松软宣弹，咸甜双拼一口爆浆', '/uploads/demo/dish-3415.jpg', 14.0, 17.0, '招牌,早餐,热销', 1, '老面粉、鲜土猪肉、咸蛋黄流沙馅', '4只约320g', '鲜香甜润', None, 760),
            (0, '豉油皇虎皮凤爪', '酥烂入味，早茶桌必点名菜', '/uploads/demo/dish-3005.jpg', 20.0, 24.0, '早茶,招牌', 1, '凤爪、豆豉、红椒、秘制酱汁', '约240g', '咸甜软糯', None, 650),
            (1, '状元及第生滚粥', '猪肝粉肠瘦肉现滚，配脆油条超香', '/uploads/demo/dish-3417.jpg', 16.0, 19.0, '粥品,经典', 1, '鲜猪肝、粉肠、瘦肉、油条', '约500g', '鲜香醇滑', None, 590),
            (1, '现拉鲜虾肠粉', '嫩滑米皮包大虾仁，鲜香不腻', '/uploads/demo/dish-3413.jpg', 15.0, 18.0, '肠粉', 0, '米浆、虾仁、生菜', '约330g', '清鲜滑嫩', SPEC_NOODLE, 510),
            (2, '葡式焦糖芝士蛋挞(2只)', '酥皮层层起酥，蛋液香浓嫩滑', '/uploads/demo/dish-1012.jpg', 10.0, 12.0, '甜点,烘焙', 0, '黄油酥皮、淡奶油、鲜鸡蛋', '2只约120g', '奶香酥甜', None, 680),
            (2, '冰摇茉莉绿茶', '清爽解腻配点心刚刚好', '/uploads/demo/dish-3619.jpg', 11.0, 14.0, '饮品', 0, '茉莉花茶、冰糖浆', '500ml', '清香回甘', SPEC_DRINK, 430),
        ],
    },
    {
        'id': 3011, 'phone': '13900004011', 'shop_name': '青屿精品咖啡(建设路店)', 'cat': 4,
        'logo': '/uploads/demo/shop-1002-logo.jpg', 'cover': '/uploads/demo/shop-1002-cover.jpg',
        'notice': 'IIAC金奖意式拼配豆现磨！双杯更划算，写字楼下午茶专送',
        'address': '广东省阳江市江城区建设路与江春路一街交叉口东南40米',
        'lng': 111.945675, 'lat': 21.875175, 'hours': '08:00-22:00',
        'min_order': 15.0, 'delivery_fee': 2.0, 'radius': 6.0, 'pkg': 1.0,
        'rating': 4.9, 'monthly_sales': 3420, 'ad_balance': 260.0,
        'full_red': '[{"threshold":25,"reduce":5},{"threshold":45,"reduce":10}]',
        'cats': ['人气咖啡', '果咖特调', '手作甜品'],
        'dishes': [
            (0, '招牌冰厚乳生椰拿铁', '冷榨厚椰乳遇上现萃意式浓缩，丝滑回甘', '/uploads/demo/dish-1008.jpg', 16.0, 24.0, '招牌,热销,提神', 1, 'IIAC拼配咖啡豆、冷榨厚椰乳', '480ml', '椰香醇厚', SPEC_DRINK, 1420),
            (0, '京都宇治抹茶拿铁', '微苦抹茶清香与鲜奶交织，颜值口感双在线', '/uploads/demo/dish-3621.jpg', 18.0, 25.0, '人气,轻甜', 1, '宇治抹茶粉、鲜牛乳', '480ml', '茶香丝滑', SPEC_DRINK, 890),
            (1, '鲜橙VC冰美式', '现榨脐橙汁叠加清爽美式，午后醒神首选', '/uploads/demo/dish-1010.jpg', 15.0, 22.0, '低卡,清爽', 1, '现榨橙汁、意式浓缩、冰块', '480ml', '果香微酸', SPEC_DRINK, 960),
            (1, '青柠鸭屎香冷萃', '潮汕凤凰单丛冷萃配手打香水柠檬', '/uploads/demo/dish-3624.jpg', 15.0, 20.0, '清爽,果茶', 0, '鸭屎香单丛、香水柠檬', '500ml', '花香酸爽', SPEC_DRINK, 710),
            (2, '意式经典提拉米苏', '马斯卡彭芝士搭配浓缩咖啡酒手指饼干', '/uploads/demo/dish-1011.jpg', 22.0, 28.0, '甜品,下午茶', 0, '马斯卡彭、可可粉、咖啡液', '约140g', '绵密微苦甜', None, 620),
            (2, '现烤焦糖芝士蛋挞(2枚)', '外酥内嫩，配美式咖啡绝配', '/uploads/demo/dish-1012.jpg', 12.0, 15.0, '烘焙', 0, '淡奶油、芝士、黄油酥皮', '2枚', '酥香浓醇', None, 540),
        ],
    },
    {
        'id': 3012, 'phone': '13900004012', 'shop_name': '喜茶·灵感之茶(新达城店)', 'cat': 4,
        'logo': '/uploads/demo/shop-2006-logo.jpg', 'cover': '/uploads/demo/shop-2006-cover.jpg',
        'notice': '真牛乳、真原茶、真水果！多肉葡萄现剥现捣，满30减5~',
        'address': '广东省阳江市江城区建设一路333号新达城商圈首层L105',
        'lng': 111.941953, 'lat': 21.879518, 'hours': '09:30-23:00',
        'min_order': 18.0, 'delivery_fee': 2.5, 'radius': 7.0, 'pkg': 1.5,
        'rating': 4.9, 'monthly_sales': 4360, 'ad_balance': 380.0,
        'full_red': '[{"threshold":30,"reduce":5},{"threshold":55,"reduce":10}]',
        'cats': ['鲜果茶王牌', '牛乳波波', '芝士纯茶'],
        'dishes': [
            (0, '多肉葡萄(真果肉)', '严选巨峰葡萄手工去皮去籽，搭配清幽绿妍与醇厚芝士云顶', '/uploads/demo/dish-3623.jpg', 19.0, 22.0, '招牌,销量王,鲜果', 1, '巨峰葡萄、绿妍茶底、脆波波、芝士奶盖', '500ml', '清甜果香', SPEC_DRINK, 1680),
            (0, '满杯百香果鲜果茶', '新鲜百香果肉配青桔柠檬，维C满满', '/uploads/demo/dish-3622.jpg', 17.0, 20.0, '清爽,热销', 1, '黄金百香果、小青桔、绿妍茶', '500ml', '酸甜爽口', SPEC_DRINK, 1120),
            (1, '烤黑糖波波真牛乳', '古法黑糖熬煮软糯木薯珍珠，挂壁浓郁不甜腻', '/uploads/demo/dish-3620.jpg', 19.0, 22.0, '招牌,波波', 1, '鲜牛乳、黑糖波波、烤布蕾', '500ml', '焦糖奶香', SPEC_DRINK, 1340),
            (1, '芋泥波波鲜奶茶', '每日现蒸荔浦芋头手捣成泥，绵密厚实', '/uploads/demo/dish-1007.jpg', 18.0, 21.0, '人气,暖饮', 0, '荔浦芋泥、脆波波、鲜牛乳、红茶', '500ml', '绵密清甜', SPEC_DRINK, 980),
            (2, '清香茉莉奶绿(大杯)', '七窨茉莉鲜花茶底融合丝滑鲜奶', '/uploads/demo/dish-3619.jpg', 15.0, 18.0, '低负担,茶香', 0, '茉莉绿茶、鲜牛乳', '600ml', '清幽花香', SPEC_DRINK, 1050),
            (2, '杨枝甘露鲜果冰', '台农芒果肉配红西柚粒与爽滑西米', '/uploads/demo/dish-1009.jpg', 19.0, 23.0, '甜品饮品', 0, '鲜芒果、红西柚、椰浆、西米', '500ml', '清爽香甜', SPEC_DRINK, 890),
        ],
    },
    {
        'id': 3013, 'phone': '13900004013', 'shop_name': '霸王茶姬·东方茶铺(海岸城店)', 'cat': 4,
        'logo': '/uploads/demo/shop-2006-logo.jpg', 'cover': '/uploads/demo/shop-1002-cover.jpg',
        'notice': '原叶鲜奶茶0奶精0反式脂肪酸！招牌伯牙绝弦限时特惠',
        'address': '广东省阳江市江城区观光北路8号富和·海岸城商业街103号',
        'lng': 111.942357, 'lat': 21.875481, 'hours': '10:00-23:00',
        'min_order': 16.0, 'delivery_fee': 2.0, 'radius': 7.0, 'pkg': 1.0,
        'rating': 4.8, 'monthly_sales': 3890, 'ad_balance': 310.0,
        'full_red': '[{"threshold":28,"reduce":4},{"threshold":50,"reduce":9}]',
        'cats': ['原叶鲜奶茶', '手打柠檬茶', '茶点甜品'],
        'dishes': [
            (0, '伯牙绝弦(茉莉雪芽)', '经典招牌！茉莉雪芽原叶现萃，清香淡雅回甘悠长', '/uploads/demo/dish-3619.jpg', 16.0, 20.0, '招牌,热销,原叶鲜奶', 1, '茉莉雪芽原叶、优质冰勃朗牛乳', '500ml', '清雅花香', SPEC_DRINK, 1850),
            (0, '青青糯山(宇治抹茶风味)', '山林糯香遇上鲜奶，顺滑轻盈', '/uploads/demo/dish-3621.jpg', 18.0, 22.0, '新品,人气', 1, '糯香绿茶、鲜牛乳', '500ml', '清甜醇滑', SPEC_DRINK, 1020),
            (1, '暴打鸭屎香柠檬茶', '潮汕凤凰单丛现萃+手捶香水柠檬，香气爆棚', '/uploads/demo/dish-3624.jpg', 15.0, 18.0, '清爽,解腻', 1, '鸭屎香单丛、广东香水柠檬', '650ml', '鲜爽酸甜', SPEC_DRINK, 1210),
            (1, '多肉青提果茶', '清脆阳光玫瑰青提果肉打底，清爽无负担', '/uploads/demo/dish-3623.jpg', 18.0, 21.0, '果茶,低卡', 0, '阳光青提、高山乌龙茶', '500ml', '清甜爽脆', SPEC_DRINK, 760),
            (2, '法式提拉米苏方砖', '轻盈绵密，配原叶奶茶绝佳', '/uploads/demo/dish-1011.jpg', 20.0, 25.0, '甜品', 0, '马斯卡彭、可可粉、淡奶油', '130g', '香浓丝滑', None, 520),
            (2, '鲜椰冰拿铁', '茶咖跨界风味，丝滑提神', '/uploads/demo/dish-1008.jpg', 17.0, 21.0, '咖啡', 0, '厚椰乳、阿拉比卡浓缩', '480ml', '椰香微苦', SPEC_DRINK, 640),
        ],
    },
    {
        'id': 3014, 'phone': '13900004014', 'shop_name': '温氏鲜奶·广式糖水铺(御景豪园店)', 'cat': 4,
        'logo': '/uploads/demo/shop-1002-logo.jpg', 'cover': '/uploads/demo/shop-2006-cover.jpg',
        'notice': '阳江鲜水牛奶直供！每日现炖双皮奶、杨枝甘露，冷热皆宜',
        'address': '广东省阳江市江城区城北街道创业北路263号御景豪园3期89铺',
        'lng': 111.947259, 'lat': 21.877099, 'hours': '10:30-23:30',
        'min_order': 15.0, 'delivery_fee': 2.0, 'radius': 6.5, 'pkg': 1.0,
        'rating': 4.8, 'monthly_sales': 2480, 'ad_balance': 160.0,
        'full_red': '[{"threshold":25,"reduce":4},{"threshold":45,"reduce":8}]',
        'cats': ['广式糖水', '水牛奶系列', '手作甜点'],
        'dishes': [
            (0, '招牌台农杨枝甘露', '鲜芒果泥配红柚果粒、西米与椰浆，清甜消暑', '/uploads/demo/dish-1009.jpg', 16.0, 19.0, '招牌,热销,糖水', 1, '台农芒果、红心西柚、西米、椰浆', '380g', '清甜果香', None, 940),
            (0, '古法红糖手搓冰粉', 'Q弹透亮冰粉配红糖醪糟糍粑，清爽解腻', '/uploads/demo/dish-3828.jpg', 11.0, 14.0, '解腻,冰爽', 1, '手搓冰粉、红糖浆、花生碎、葡萄干', '360g', '清凉甘甜', None, 720),
            (1, '水牛奶芋泥啵啵', '温氏头道水牛奶融合手捣香芋泥，奶香超浓', '/uploads/demo/dish-1007.jpg', 15.0, 18.0, '水牛奶,招牌', 1, '鲜水牛奶、荔浦芋泥、黑糖啵啵', '420ml', '奶香绵密', SPEC_DRINK, 830),
            (1, '黑糖珍珠鲜水牛奶', '温润醇厚，老少皆宜', '/uploads/demo/dish-3620.jpg', 14.0, 17.0, '水牛奶', 0, '鲜水牛奶、手工黑糖珍珠', '420ml', '香浓顺滑', SPEC_DRINK, 640),
            (2, '现烤水牛奶蛋挞(2只)', '水牛奶烤制更嫩滑，奶味十足', '/uploads/demo/dish-1012.jpg', 10.0, 13.0, '烘焙,热卖', 0, '水牛奶、鲜鸡蛋、黄油酥皮', '2只', '香酥嫩滑', None, 780),
            (2, '可可提拉米苏杯', '绵密醇香，饭后小确幸', '/uploads/demo/dish-1011.jpg', 19.0, 23.0, '甜点', 0, '淡奶油、芝士、可可粉', '150g', '微苦甜香', None, 410),
        ],
    },
    {
        'id': 3015, 'phone': '13900004015', 'shop_name': '塔斯汀·中国汉堡(金桥新城店)', 'cat': 3,
        'logo': '/uploads/demo/shop-1004-logo.jpg', 'cover': '/uploads/demo/shop-1004-cover.jpg',
        'notice': '手擀现烤中国汉堡胚！外酥里韧，现炸鸡腿肉鲜嫩爆汁~',
        'address': '广东省阳江市江城区建设路金桥新城首层临街06铺',
        'lng': 111.942816, 'lat': 21.879197, 'hours': '09:00-23:30',
        'min_order': 20.0, 'delivery_fee': 2.5, 'radius': 7.0, 'pkg': 1.5,
        'rating': 4.8, 'monthly_sales': 3520, 'ad_balance': 280.0,
        'full_red': '[{"threshold":35,"reduce":6},{"threshold":60,"reduce":12}]',
        'cats': ['现烤中国汉堡', '现炸小食', '冰爽饮品'],
        'dishes': [
            (0, '招牌香辣鸡腿中国汉堡', '现烤虎皮堡胚夹整块酥脆多汁香辣鸡腿排', '/uploads/demo/dish-1022.jpg', 18.0, 22.0, '招牌,热销,现烤', 1, '手擀烤堡胚、香辣鸡腿排、生菜、秘制酱', '约230g', '香辣酥脆', SPEC_BURGER, 1480),
            (0, '双层安格斯牛肉中国堡', '双层多汁牛肉饼配融化车打芝士，肉食控最爱', '/uploads/demo/dish-1021.jpg', 26.0, 32.0, '双层肉,人气', 1, '安格斯牛肉饼×2、芝士片、生菜、黑椒酱', '约280g', '焦香多汁', SPEC_BURGER, 940),
            (1, '香辣炸鸡分享桶(6件)', '翅根+鸡块+鸡米花一次吃够，追剧夜宵神器', '/uploads/demo/dish-1019.jpg', 39.0, 48.0, '分享桶,夜宵', 1, '香辣翅根、黄金鸡块、鸡米花', '约520g', '香辣酥脆', None, 860),
            (1, '黄金酥脆鸡块(6块)', '外酥里嫩，附甜辣酱与番茄酱', '/uploads/demo/dish-1020.jpg', 13.0, 16.0, '小吃,不辣', 0, '优选鸡胸肉、面包糠', '6块约150g', '鲜嫩咸香', None, 1020),
            (1, '黄金粗薯条(大份)', '外脆内粉，撒海盐现炸出锅', '/uploads/demo/dish-1024.jpg', 11.0, 14.0, '必点,不辣', 0, '马铃薯、海盐、番茄酱', '约140g', '酥脆咸香', None, 1180),
            (2, '冰镇百事可乐(大杯)', '气泡满满，汉堡绝配', '/uploads/demo/dish-1023.jpg', 7.0, 9.0, '饮品', 0, '冰镇可乐、柠檬片', '500ml', '冰爽畅快', None, 1290),
        ],
    },
    {
        'id': 3016, 'phone': '13900004016', 'shop_name': '韩式蜂蜜炸鸡·轻食屋(富和海岸城2期店)', 'cat': 3,
        'logo': '/uploads/demo/shop-2008-logo.jpg', 'cover': '/uploads/demo/shop-2008-cover.jpg',
        'notice': '现点现炸双层复炸更酥脆！同步供应低卡健身沙拉~',
        'address': '广东省阳江市江城区建设路富和·海岸城2期底商112号',
        'lng': 111.942703, 'lat': 21.875697, 'hours': '10:00-00:30',
        'min_order': 22.0, 'delivery_fee': 2.5, 'radius': 7.0, 'pkg': 1.5,
        'rating': 4.8, 'monthly_sales': 2390, 'ad_balance': 200.0,
        'full_red': '[{"threshold":38,"reduce":6},{"threshold":68,"reduce":13}]',
        'cats': ['韩式炸鸡', '低卡轻食沙拉', '佐餐小吃'],
        'dishes': [
            (0, '蜂蜜芥末酥脆炸鸡(半只)', '酸甜蜂蜜芥末酱包裹金黄脆皮，咬开锁汁', '/uploads/demo/dish-4030.jpg', 34.0, 40.0, '招牌,韩式,热销', 1, '鲜嫩鸡块、蜂蜜芥末酱、年糕条、腌萝卜', '约450g', '香甜酥脆', None, 890),
            (0, '无骨脆皮炸鸡双拼桶', '芝士撒粉+甜辣双拼，大口吃肉不用吐骨', '/uploads/demo/dish-4032.jpg', 42.0, 49.0, '无骨,分享', 1, '无骨鸡腿肉、芝士粉、韩式甜辣酱', '约500g', '甜辣芝香', None, 720),
            (0, '香辣奥尔良炸鸡翅(4只)', '现炸酥香，微辣过瘾', '/uploads/demo/dish-4031.jpg', 21.0, 25.0, '夜宵,微辣', 0, '鲜鸡中翅4只', '约230g', '微辣酥嫩', None, 650),
            (1, '鸡胸肉牛油果能量沙拉', '低温慢煮嫩鸡胸+成熟牛油果+温泉蛋，健身减脂优选', '/uploads/demo/dish-4033.jpg', 28.0, 33.0, '低卡,减脂,健康', 1, '鸡胸肉、牛油果、圣女果、羽衣甘蓝、焙煎芝麻酱', '约380g', '清爽鲜香', None, 780),
            (1, '经典凯撒鲜蔬沙拉', '罗马生菜配香煎培根碎与帕玛森芝士', '/uploads/demo/dish-4034.jpg', 24.0, 28.0, '轻食,清爽', 0, '罗马生菜、面包丁、鸡蛋、凯撒酱', '约350g', '清爽浓郁', None, 540),
            (2, '黄金波浪薯条+可乐', '下午茶快乐组合', '/uploads/demo/dish-1024.jpg', 14.0, 18.0, '小食', 0, '粗薯条、冰可乐', '约480g', '酥香冰爽', None, 610),
        ],
    },
    {
        'id': 3017, 'phone': '13900004017', 'shop_name': '济公潮汕牛肉火锅·一人食(观光北路店)', 'cat': 5,
        'logo': '/uploads/demo/shop-2007-logo.jpg', 'cover': '/uploads/demo/shop-2007-cover.jpg',
        'notice': '每日新鲜现切黄牛肉！牛骨清汤一人食火锅，热气腾腾送到家',
        'address': '广东省阳江市江城区观光北路13号富和海岸城1期沿街铺',
        'lng': 111.941260, 'lat': 21.874909, 'hours': '11:00-01:00',
        'min_order': 32.0, 'delivery_fee': 3.5, 'radius': 7.5, 'pkg': 2.5,
        'rating': 4.9, 'monthly_sales': 1890, 'ad_balance': 230.0,
        'full_red': '[{"threshold":48,"reduce":7},{"threshold":88,"reduce":16}]',
        'cats': ['牛肉一人食锅', '潮汕特色小食', '爽口饮品'],
        'dishes': [
            (0, '吊龙嫩肉单人牛骨锅', '现切吊龙+手打牛肉丸+娃娃菜腐竹+牛骨清汤，附沙茶酱', '/uploads/demo/dish-3826.jpg', 45.0, 52.0, '招牌,热销,鲜切牛肉', 1, '吊龙牛肉150g、手打牛丸4颗、玉米萝卜、潮汕沙茶酱', '约780g', '鲜甜醇厚', SPEC_SPICY, 740),
            (0, '匙柄肥牛双拼奢享锅', '双份鲜肉大满足，牛骨汤鲜甜暖胃', '/uploads/demo/dish-3825.jpg', 56.0, 64.0, '双肉,人气', 1, '匙柄肉、精品肥牛、潮汕炸腐皮、粿条', '约880g', '鲜嫩醇香', SPEC_SPICY, 580),
            (0, '潮汕鲜蔬菌菇素锅', '清淡养生，配玉米竹笙金针菇腐竹', '/uploads/demo/dish-3827.jpg', 26.0, 30.0, '清淡,素食', 0, '金针菇、玉米、白萝卜、炸腐皮、生菜', '约650g', '清甜鲜美', None, 390),
            (1, '现炸椒盐小酥肉', '外酥里嫩，蘸辣椒面更香', '/uploads/demo/dish-3829.jpg', 18.0, 22.0, '小吃', 0, '鲜猪里脊、花椒、胡椒粉', '约220g', '酥香微麻', None, 520),
            (1, '川渝红糖冰粉', '吃完火锅来一碗超舒爽', '/uploads/demo/dish-3828.jpg', 9.0, 12.0, '解腻,甜品', 0, '手搓冰粉、红糖、芝麻花生', '340g', '冰甜清爽', None, 610),
            (2, '暴打香水柠檬茶', '潮汕火锅灵魂拍档', '/uploads/demo/dish-3624.jpg', 13.0, 16.0, '饮品', 0, '鸭屎香茶底、香水柠檬', '500ml', '清香解腻', SPEC_DRINK, 680),
        ],
    },
    {
        'id': 3018, 'phone': '13900004018', 'shop_name': '杨国福麻辣烫·川香冒菜(御景豪园店)', 'cat': 5,
        'logo': '/uploads/demo/shop-2007-logo.jpg', 'cover': '/uploads/demo/shop-1001-cover.jpg',
        'notice': '单锅现煮更卫生！经典牛骨汤/番茄汤/川香干拌三大汤底任选',
        'address': '广东省阳江市江城区城北街道创业北路263号御景豪园3期南门18铺',
        'lng': 111.948503, 'lat': 21.877223, 'hours': '10:00-01:30',
        'min_order': 20.0, 'delivery_fee': 2.5, 'radius': 7.0, 'pkg': 1.5,
        'rating': 4.8, 'monthly_sales': 2940, 'ad_balance': 220.0,
        'full_red': '[{"threshold":30,"reduce":5},{"threshold":50,"reduce":10}]',
        'cats': ['招牌麻辣烫', '川香冒菜', '解辣搭档'],
        'dishes': [
            (0, '经典骨汤荤素自选套餐', '12种人气荤素搭配浓醇牛骨汤，麻酱蒜泥香到舔碗', '/uploads/demo/dish-3825.jpg', 28.0, 34.0, '招牌,热销,麻酱浓', 1, '肥牛卷、撒尿牛丸、响铃卷、宽粉、油麦菜、金针菇', '约680g', '醇厚微麻', SPEC_SPICY, 1140),
            (0, '川香红油肥牛冒菜', '成都牛油底料现冒，肥牛卷裹满红油超下饭', '/uploads/demo/dish-3826.jpg', 32.0, 38.0, '香辣,招牌', 1, '精品肥牛、毛肚、藕片、土豆片、魔芋结', '约650g', '麻辣鲜香', SPEC_SPICY, 880),
            (1, '轻食全素鲜蔬麻辣烫', '高纤维低热量，减脂期也能放肆吃', '/uploads/demo/dish-3827.jpg', 21.0, 25.0, '减脂,素食', 0, '西兰花、娃娃菜、冬瓜、冻豆腐、玉米、木耳', '约580g', '清香鲜美', SPEC_SPICY, 630),
            (1, '川味担担拌面', '肉臊碎配红油芝麻酱，香浓劲道', '/uploads/demo/dish-1005.jpg', 16.0, 19.0, '面食,川味', 0, '碱水面、肉臊、碎米芽菜、花生碎', '约380g', '香辣麻香', SPEC_SPICY, 510),
            (2, '现炸椒盐小酥肉', '蘸汤吃更入味', '/uploads/demo/dish-3829.jpg', 16.0, 20.0, '小吃', 0, '猪里脊、花椒粉', '约200g', '焦香酥脆', None, 690),
            (2, '红糖山楂冰粉', '解辣降温必点', '/uploads/demo/dish-3828.jpg', 8.0, 10.0, '解辣,甜品', 0, '冰粉、红糖、山楂碎、葡萄干', '320g', '冰甜爽滑', None, 810),
        ],
    },
]

# 阳江市江城区真实小区/地标坐标池（用于 24 位模拟用户和订单地址）
YANGJIANG_SPOTS = [
    ('富和·海岸城2期6幢1202', '广东省阳江市江城区观光北路8号富和·海岸城2期6幢1202', 111.942703, 21.875697, '家'),
    ('富和·海岸城1期3幢805', '广东省阳江市江城区观光北路富和·海岸城1期3幢805', 111.941706, 21.875077, '家'),
    ('金桥新城A座903', '广东省阳江市江城区建设路金桥新城A座903', 111.942816, 21.879197, '家'),
    ('金侨小区5栋402', '广东省阳江市江城区建设路与观光北路交叉口金侨小区5栋402', 111.942625, 21.878675, '家'),
    ('贤福居小区B幢601', '广东省阳江市江城区建设路贤福居小区B幢601', 111.943655, 21.879165, '家'),
    ('嘉怡大厦A座806', '广东省阳江市江城区建设路与金山路交叉口嘉怡大厦A座806', 111.943752, 21.879487, '公司'),
    ('金穗小区6号楼502', '广东省阳江市江城区金山路金穗小区6号楼502', 111.944308, 21.879548, '家'),
    ('天海湾2幢1504', '广东省阳江市江城区金山路与建设路交叉口天海湾2幢1504', 111.942139, 21.879636, '家'),
    ('华兴雅苑3栋701', '广东省阳江市江城区建设一路243号华兴雅苑3栋701', 111.944649, 21.875662, '家'),
    ('江春住宅小区8号302', '广东省阳江市江城区江春路二街江春住宅小区8号302', 111.946175, 21.877247, '家'),
    ('翠波湾5幢1102', '广东省阳江市江城区观光北路翠波湾5幢1102', 111.940932, 21.874984, '家'),
    ('御景豪园3期18幢1603', '广东省阳江市江城区城北街道创业北路263号御景豪园3期18幢1603', 111.948503, 21.877223, '家'),
    ('御景豪园2期9幢501', '广东省阳江市江城区城北街道创业北路263号御景豪园2期9幢501', 111.948038, 21.875120, '家'),
    ('沙岗新村二巷12号', '广东省阳江市江城区金山路沙岗新村二巷12号', 111.941675, 21.880525, '家'),
    ('宋岗山小区3街8号', '广东省阳江市江城区金山路宋岗山小区3街8号', 111.943475, 21.880925, '家'),
    ('阳江自来水公司综合大楼5楼', '广东省阳江市江城区建设路阳江市自来水公司综合大楼5楼', 111.941702, 21.880417, '公司'),
    ('兰丽百合酒店(新达城店)608房', '广东省阳江市江城区建设一路333号兰丽百合酒店608房', 111.941953, 21.879518, '公司'),
    ('金郊社区金山路A2栋304', '广东省阳江市江城区金山路A2栋金郊社区304', 111.942280, 21.882517, '家'),
    ('江城御景小学门卫室旁', '广东省阳江市江城区江春路86号江城御景小学门卫室旁', 111.947411, 21.874324, '学校'),
    ('金沙社区三街16号', '广东省阳江市江城区江春路金沙社区三街16号', 111.945115, 21.882520, '家'),
]

DEMO_USERS = [
    (3101, '13900004101', '陈思敏', 2), (3102, '13900004102', '林俊杰', 1),
    (3103, '13900004103', '黄婉怡', 2), (3104, '13900004104', '梁家明', 1),
    (3105, '13900004105', '周雨晴', 2), (3106, '13900004106', '吴浩然', 1),
    (3107, '13900004107', '郑嘉欣', 2), (3108, '13900004108', '许子轩', 1),
    (3109, '13900004109', '何佩珊', 2), (3110, '13900004110', '罗志豪', 1),
    (3111, '13900004111', '谢晓彤', 2), (3112, '13900004112', '蔡文博', 1),
    (3113, '13900004113', '冯诗涵', 2), (3114, '13900004114', '潘伟健', 1),
    (3115, '13900004115', '邓美玲', 2), (3116, '13900004116', '钟宇航', 1),
    (3117, '13900004117', '谭欣怡', 2), (3118, '13900004118', '陆振华', 1),
    (3119, '13900004119', '叶芷晴', 2), (3120, '13900004120', '黎耀祥', 1),
    (3121, '13900004121', '苏婉清', 2), (3122, '13900004122', '关锦荣', 1),
    (3123, '13900004123', '莫嘉琪', 2), (3124, '13900004124', '区志远', 1),
]

# (rider_id & user_id, phone, real_name, vehicle, audit_status, work_status, today_orders)
DEMO_RIDERS = [
    (3201, '13900004201', '莫志强', '电动车', 1, 1, 18),
    (3202, '13900004202', '区建国', '电动车', 1, 1, 22),
    (3203, '13900004203', '邝伟明', '摩托车', 1, 2, 16),
    (3204, '13900004204', '黎永健', '电动车', 1, 2, 19),
    (3205, '13900004205', '麦志豪', '电动车', 1, 1, 14),
    (3206, '13900004206', '温俊杰', '电动车', 1, 1, 11),
    (3207, '13900004207', '招志勇', '摩托车', 1, 2, 24),
    (3208, '13900004208', '冼家伟', '电动车', 1, 1, 9),
    (3209, '13900004209', '霍启明', '电动车', 1, 1, 15),
    (3210, '13900004210', '关俊豪', '电动车', 1, 1, 13),
    (3211, '13900004211', '游文杰', '电动车', 1, 1, 8),
    (3212, '13900004212', '庞志聪', '电动车', 1, 1, 12),
    (3213, '13900004213', '阮建华', '电动车', 1, 0, 5),   # 休息中
    (3214, '13900004214', '岑小康', '电动车', 0, 0, 0),   # 待审核（方便管理端演示审批）
]

POSITIVE_REVIEWS = [
    '味道非常正宗！鹅乸饭锅气十足，送到海岸城还热乎乎的，以后还会常点！',
    '配送超快，不到20分钟就到金桥新城门口了，包装严实一点都没洒，满分好评！',
    '分量给得很足，性价比很高，食材吃得出来很新鲜，家里人都夸好吃。',
    '猪肠碌和砂锅粥太地道了，就是记忆里阳江老字号的味道，强烈推荐！',
    '少冰五分糖刚好不腻，果肉超级多，骑手小哥态度也特别好！',
    '炸鸡送到居然还是脆的！蜂蜜芥末酱给得很大方，配可乐简直绝配。',
    '牛肉很嫩一点不柴，沙茶酱很香，一人食火锅包装讲究，上班午休点太幸福了。',
    '现炒锅气很足，绝不是预制菜！微辣刚刚好超级下饭，已经回购第三回了。',
    '包装保温做得特别好，备注不要香菜店家也仔细看到了，非常贴心！',
    '性价比无敌，用完平台满减券才二十出头，吃得饱饱的！',
]
NEUTRAL_REVIEWS = [
    '味道整体不错，就是午高峰出餐稍微慢了十来分钟，希望高峰期能更快些。',
    '菜品挺好吃的，分量适中，要是能多给点蘸料就更完美了。',
    '口味偏淡一点，不过食材新鲜，配送员态度很好。',
]
NEGATIVE_REVIEWS = [
    '高峰期配送比预计晚了十几分钟，汤稍微有点凉了，但味道本身还可以。',
    '少放了一双筷子，幸好家里有，希望打包时多检查一下。',
]
MERCHANT_REPLIES = [
    '感谢亲的五星好评和认可！我们会一直坚持现点现做，期待您下次光临~',
    '谢谢街坊支持！阳江老味道用心做好每一份餐，祝您用餐愉快！',
    '非常感谢您的宝贵反馈，我们已经提醒后厨和打包岗注意细节，期待再次为您服务！',
]
ORDER_REMARKS = [
    '不要香菜和葱花，麻烦放门口鞋柜拍个照谢谢',
    '微辣即可，多要一双筷子',
    '少冰五分糖，吸管和纸巾请带齐',
    '到楼下放保安室外卖架就行，不用打电话',
    '汤和饭麻烦分开打包，辛苦骑手慢点骑注意安全',
    '加辣多点蒜蓉，谢谢老板！',
    '准时送到即可，放门口挂钩上',
    '',
]


def main():
    env = load_env()
    conn = pymysql.connect(
        host='127.0.0.1',
        port=3306,
        user=env.get('MYSQL_USERNAME', 'root'),
        password=env.get('MYSQL_PASSWORD', ''),
        database='waimai',
        charset='utf8mb4',
        autocommit=False,
    )
    cur = conn.cursor(pymysql.cursors.DictCursor)

    print(f'>>> 开始写入阳江市江城区（中心 {CENTER_LNG}, {CENTER_LAT}）全链路模拟数据...')
    print(f'    当前周={CUR_WEEK_KEY}，下周={NEXT_WEEK_KEY}')

    # ================================================================
    # 0. 先清理本脚本历史生成的 3000+/6000+ 段数据，确保 100% 幂等可重跑
    # ================================================================
    cur.execute('DELETE FROM im_message WHERE session_id >= 3001')
    cur.execute('DELETE FROM im_session WHERE id >= 3001')
    cur.execute('DELETE FROM review WHERE id >= 3001')
    cur.execute('DELETE FROM rider_location WHERE id >= 3001')
    cur.execute('DELETE FROM order_status_log WHERE order_id >= 6001')
    cur.execute('DELETE FROM order_item WHERE order_id >= 6001')
    cur.execute('DELETE FROM payment WHERE order_id >= 6001')
    cur.execute('DELETE FROM orders WHERE id >= 6001')
    cur.execute('DELETE FROM user_coupon WHERE id >= 3001')
    cur.execute('DELETE FROM coupon WHERE id >= 3001')
    cur.execute('DELETE FROM bid_campaign WHERE id >= 3001')
    cur.execute("DELETE FROM hall_winner WHERE city = '阳江市' AND week_key IN (%s, %s)", (CUR_WEEK_KEY, NEXT_WEEK_KEY))
    cur.execute("DELETE FROM hall_offer WHERE city = '阳江市' AND week_key IN (%s, %s)", (CUR_WEEK_KEY, NEXT_WEEK_KEY))
    cur.execute('DELETE FROM dish_sales_daily WHERE merchant_id >= 3001')
    cur.execute('DELETE FROM shop_traffic_event WHERE id >= 6001 OR merchant_id >= 3001')
    cur.execute('DELETE FROM user_behavior WHERE id >= 6001 OR merchant_id >= 3001')
    cur.execute('DELETE FROM favorite WHERE merchant_id >= 3001 OR user_id >= 3101')
    cur.execute('DELETE FROM dish_favorite WHERE merchant_id >= 3001 OR user_id >= 3101')
    cur.execute('DELETE FROM search_history WHERE user_id >= 3101')
    cur.execute('DELETE FROM wallet_ledger WHERE id >= 3001')
    cur.execute('DELETE FROM wallet_account WHERE id >= 3001')
    cur.execute('DELETE FROM dish WHERE id >= 5001')
    cur.execute('DELETE FROM dish_category WHERE id >= 3001')
    cur.execute('DELETE FROM merchant WHERE id >= 3001')
    cur.execute('DELETE FROM rider WHERE id >= 3201')
    cur.execute('DELETE FROM address WHERE id >= 3001')
    cur.execute('DELETE FROM user WHERE id >= 3001')

    # ================================================================
    # 1. 插入 18 家商户账号 + 商户记录 + 菜品分类 + 108 道菜品 + 商户钱包
    # ================================================================
    merchant_dishes = {}  # mid -> list of dicts
    dish_id_seq = 5001
    cat_id_seq = 3001
    wallet_id_seq = 3001

    for idx, m in enumerate(MERCHANTS):
        mid = m['id']
        created = NOW - datetime.timedelta(days=random.randint(35, 180))
        cur.execute(
            """INSERT INTO user (id, phone, password_hash, nickname, role, status, created_at, updated_at)
               VALUES (%s, %s, %s, %s, 'MERCHANT', 1, %s, %s)""",
            (mid, m['phone'], PWD_HASH_123456, m['shop_name'], created, created),
        )
        cur.execute(
            """INSERT INTO merchant (id, user_id, shop_name, category_id, logo, cover, notice, phone, address,
                lng, lat, business_hours, min_order_amount, delivery_fee, delivery_radius_km, package_fee,
                rating, monthly_sales, open_status, audit_status, created_at, full_reduction_json, ad_balance)
               VALUES (%s, %s, %s, %s, %s, %s, %s, %s, %s, %s, %s, %s, %s, %s, %s, %s, %s, %s, 1, 1, %s, %s, %s)""",
            (
                mid, mid, m['shop_name'], m['cat'], m['logo'], m['cover'], m['notice'], m['phone'],
                m['address'], m['lng'], m['lat'], m['hours'], m['min_order'], m['delivery_fee'],
                m['radius'], m['pkg'], m['rating'], m['monthly_sales'], created, m['full_red'], m['ad_balance'],
            ),
        )
        # 商户钱包
        m_income = round(random.uniform(3600, 18500), 2)
        m_bal = round(m_income * random.uniform(0.35, 0.72), 2)
        cur.execute(
            """INSERT INTO wallet_account (id, owner_type, owner_id, user_id, balance, frozen_balance,
                total_income, total_expense, total_recharge, total_withdraw, created_at, updated_at)
               VALUES (%s, 'MERCHANT', %s, %s, %s, 0.00, %s, %s, %s, %s, %s, %s)""",
            (wallet_id_seq, mid, mid, m_bal, m_income, round(m['ad_balance'] * 0.6, 2),
             m['ad_balance'], round(m_income - m_bal, 2), created, NOW),
        )
        wallet_id_seq += 1

        # 菜品分类
        cat_ids = []
        for s_i, cname in enumerate(m['cats'], start=1):
            cur.execute(
                'INSERT INTO dish_category (id, merchant_id, name, sort) VALUES (%s, %s, %s, %s)',
                (cat_id_seq, mid, cname, s_i),
            )
            cat_ids.append(cat_id_seq)
            cat_id_seq += 1

        # 6 道菜品
        merchant_dishes[mid] = []
        for d_tuple in m['dishes']:
            c_idx, dname, desc, img, price, orig, tags, is_rec, ingr, portion, flavor, specs, msales = d_tuple
            did = dish_id_seq
            dish_id_seq += 1
            cur.execute(
                """INSERT INTO dish (id, merchant_id, category_id, name, description, image, price, original_price,
                    unit, stock, monthly_sales, rating, tags, is_recommend, status, created_at,
                    ingredients, portion, flavor, specs_json)
                   VALUES (%s, %s, %s, %s, %s, %s, %s, %s, '份', %s, %s, %s, %s, %s, 1, %s, %s, %s, %s, %s)""",
                (
                    did, mid, cat_ids[c_idx], dname, desc, img, price, orig,
                    random.randint(120, 999), msales, round(random.uniform(4.7, 5.0), 1),
                    tags, is_rec, created, ingr, portion, flavor, specs,
                ),
            )
            merchant_dishes[mid].append({
                'id': did, 'name': dname, 'image': img, 'price': price, 'monthly_sales': msales, 'merchant_id': mid,
            })

    # ================================================================
    # 2. 更新主演示用户 (user_id=2, 13800000001) 默认地址至阳江富和·海岸城
    #    + 插入 24 位阳江用户、34 条阳江地址及用户钱包
    # ================================================================
    cur.execute('UPDATE address SET is_default = 0 WHERE user_id = 2')
    addr_id_seq = 3001
    # 主演示用户 2 条阳江地址（默认：富和·海岸城2期）
    cur.execute(
        """INSERT INTO address (id, user_id, contact, phone, gender, province, city, district, detail, lng, lat, tag, is_default, created_at)
           VALUES (%s, 2, '张伟', '13800000001', 1, '广东省', '阳江市', '江城区', %s, %s, %s, '家', 1, %s)""",
        (addr_id_seq, '广东省阳江市江城区观光北路8号富和·海岸城2期6幢1202', 111.942703, 21.875697, NOW),
    )
    addr_id_seq += 1
    cur.execute(
        """INSERT INTO address (id, user_id, contact, phone, gender, province, city, district, detail, lng, lat, tag, is_default, created_at)
           VALUES (%s, 2, '张伟', '13800000001', 1, '广东省', '阳江市', '江城区', %s, %s, %s, '公司', 0, %s)""",
        (addr_id_seq, '广东省阳江市江城区建设路嘉怡大厦A座806', 111.943752, 21.879487, NOW),
    )
    addr_id_seq += 1

    user_primary_addr = {
        2: ('张伟', '13800000001', '广东省阳江市江城区观光北路8号富和·海岸城2期6幢1202', 111.942703, 21.875697),
    }

    for i, (uid, phone, nick, gender) in enumerate(DEMO_USERS):
        created = NOW - datetime.timedelta(days=random.randint(15, 120))
        cur.execute(
            """INSERT INTO user (id, phone, password_hash, nickname, role, status, created_at, updated_at)
               VALUES (%s, %s, %s, %s, 'USER', 1, %s, %s)""",
            (uid, phone, PWD_HASH_123456, nick, created, created),
        )
        # 用户钱包
        bal = round(random.uniform(35.0, 480.0), 2)
        cur.execute(
            """INSERT INTO wallet_account (id, owner_type, owner_id, user_id, balance, frozen_balance,
                total_income, total_expense, total_recharge, total_withdraw, created_at, updated_at)
               VALUES (%s, 'USER', %s, %s, %s, 0.00, 0.00, %s, %s, 0.00, %s, %s)""",
            (wallet_id_seq, uid, uid, bal, round(random.uniform(80, 600), 2), round(bal + 200, 2), created, NOW),
        )
        wallet_id_seq += 1

        spot = YANGJIANG_SPOTS[i % len(YANGJIANG_SPOTS)]
        cur.execute(
            """INSERT INTO address (id, user_id, contact, phone, gender, province, city, district, detail, lng, lat, tag, is_default, created_at)
               VALUES (%s, %s, %s, %s, %s, '广东省', '阳江市', '江城区', %s, %s, %s, %s, 1, %s)""",
            (addr_id_seq, uid, nick, phone, gender, spot[1], spot[2], spot[3], spot[4], created),
        )
        user_primary_addr[uid] = (nick, phone, spot[1], spot[2], spot[3])
        addr_id_seq += 1

        # 前 10 位用户加第二条公司/学校地址
        if i < 10:
            spot2 = YANGJIANG_SPOTS[(i + 5) % len(YANGJIANG_SPOTS)]
            cur.execute(
                """INSERT INTO address (id, user_id, contact, phone, gender, province, city, district, detail, lng, lat, tag, is_default, created_at)
                   VALUES (%s, %s, %s, %s, %s, '广东省', '阳江市', '江城区', %s, %s, %s, '公司', 0, %s)""",
                (addr_id_seq, uid, nick, phone, gender, spot2[1], spot2[2], spot2[3], created),
            )
            addr_id_seq += 1

    # ================================================================
    # 3. 插入 14 位阳江骑手 + 骑手钱包，并让演示骑手(id=1, 13800000003) 保持在线
    # ================================================================
    cur.execute('UPDATE rider SET work_status = 1, today_orders = 6 WHERE id = 1')

    active_rider_ids = [1]
    for rid, phone, rname, vehicle, audit, work, today_ord in DEMO_RIDERS:
        created = NOW - datetime.timedelta(days=random.randint(20, 150))
        cur.execute(
            """INSERT INTO user (id, phone, password_hash, nickname, role, status, created_at, updated_at)
               VALUES (%s, %s, %s, %s, 'RIDER', 1, %s, %s)""",
            (rid, phone, PWD_HASH_123456, rname, created, created),
        )
        cur.execute(
            """INSERT INTO rider (id, user_id, real_name, phone, vehicle, audit_status, work_status, today_orders, created_at)
               VALUES (%s, %s, %s, %s, %s, %s, %s, %s, %s)""",
            (rid, rid, rname, phone, vehicle, audit, work, today_ord, created),
        )
        if audit == 1 and work in (1, 2):
            active_rider_ids.append(rid)

        r_inc = round(random.uniform(420, 3280), 2) if audit == 1 else 0.0
        r_bal = round(r_inc * 0.48, 2)
        cur.execute(
            """INSERT INTO wallet_account (id, owner_type, owner_id, user_id, balance, frozen_balance,
                total_income, total_expense, total_recharge, total_withdraw, created_at, updated_at)
               VALUES (%s, 'RIDER', %s, %s, %s, 0.00, %s, 0.00, 0.00, %s, %s, %s)""",
            (wallet_id_seq, rid, rid, r_bal, r_inc, round(r_inc - r_bal, 2), created, NOW),
        )
        wallet_id_seq += 1

    # ================================================================
    # 4. 插入 26 张有效优惠券（有效期至 2027-06-30）+ 给演示用户 13800000001 发券
    # ================================================================
    coupon_id_seq = 3001
    start_c = NOW - datetime.timedelta(days=10)
    end_c = datetime.datetime(2027, 6, 30, 23, 59, 59)

    platform_coupons = [
        (0, '阳江同城吃货节·满25减6', 1, 25.0, 6.0, None, 5000, 1420, 2),
        (0, '阳江午晚高峰·满40减10', 1, 40.0, 10.0, None, 3000, 890, 2),
        (0, '新人专享·无门槛立减5元', 3, 0.0, 5.0, None, 10000, 3810, 1),
        (0, '全城美食通用·85折神券', 2, 30.0, None, 0.85, 2000, 640, 1),
    ]
    created_coupons = []
    for mid, cname, ctype, thresh, disc, rate, total, rec, limit_u in platform_coupons:
        cur.execute(
            """INSERT INTO coupon (id, merchant_id, name, type, threshold_amount, discount_amount, discount_rate,
                total_count, received_count, per_user_limit, start_time, end_time, status, created_at)
               VALUES (%s, %s, %s, %s, %s, %s, %s, %s, %s, %s, %s, %s, 1, %s)""",
            (coupon_id_seq, mid, cname, ctype, thresh, disc, rate, total, rec, limit_u, start_c, end_c, start_c),
        )
        created_coupons.append(coupon_id_seq)
        coupon_id_seq += 1

    for m in MERCHANTS:
        mid = m['id']
        short_name = m['shop_name'].split('(')[0][:8]
        if m['cat'] == 4:
            cname, ctype, thresh, disc, rate = f'{short_name} 满20减4', 1, 20.0, 4.0, None
        elif m['cat'] in (2, 5):
            cname, ctype, thresh, disc, rate = f'{short_name} 满50减9', 1, 50.0, 9.0, None
        else:
            cname, ctype, thresh, disc, rate = f'{short_name} 满30减5', 1, 30.0, 5.0, None
        cur.execute(
            """INSERT INTO coupon (id, merchant_id, name, type, threshold_amount, discount_amount, discount_rate,
                total_count, received_count, per_user_limit, start_time, end_time, status, created_at)
               VALUES (%s, %s, %s, %s, %s, %s, %s, 800, %s, 2, %s, %s, 1, %s)""",
            (coupon_id_seq, mid, cname, ctype, thresh, disc, rate, random.randint(120, 420), start_c, end_c, start_c),
        )
        created_coupons.append(coupon_id_seq)
        coupon_id_seq += 1

    # 额外 4 张精选折扣券
    for mid, label, rate in [(3001, '永佳鹅乸饭 88折尝鲜券', 0.88), (3008, '霞姐海鲜粥 85折夜宵券', 0.85),
                             (3012, '喜茶 满35减7甜蜜券', None), (3015, '塔斯汀 满28减6汉堡券', None)]:
        ctype = 2 if rate else 1
        thresh = 25.0 if rate else (35.0 if mid == 3012 else 28.0)
        disc = None if rate else (7.0 if mid == 3012 else 6.0)
        cur.execute(
            """INSERT INTO coupon (id, merchant_id, name, type, threshold_amount, discount_amount, discount_rate,
                total_count, received_count, per_user_limit, start_time, end_time, status, created_at)
               VALUES (%s, %s, %s, %s, %s, %s, %s, 600, %s, 1, %s, %s, 1, %s)""",
            (coupon_id_seq, mid, label, ctype, thresh, disc, rate, random.randint(90, 280), start_c, end_c, start_c),
        )
        created_coupons.append(coupon_id_seq)
        coupon_id_seq += 1

    # 给演示用户 13800000001 (user_id=2) 预发 8 张未使用的阳江好券，下单直接立减
    uc_id_seq = 3001
    for cid in created_coupons[:8]:
        cur.execute(
            """INSERT INTO user_coupon (id, coupon_id, user_id, status, received_at)
               VALUES (%s, %s, 2, 0, %s)""",
            (uc_id_seq, cid, NOW - datetime.timedelta(hours=random.randint(2, 48))),
        )
        uc_id_seq += 1

    # ================================================================
    # 5. 生成 120 笔全状态真实阳江订单 + 订单项 + 状态日志 + 支付 + 轨迹 + 评价
    # ================================================================
    order_id_seq = 6001
    rider_loc_seq = 3001
    review_id_seq = 3001
    all_user_ids = [2] + [u[0] for u in DEMO_USERS]
    merchant_map = {m['id']: m for m in MERCHANTS}

    # 规划 120 笔订单状态：
    # - 90 DELIVERED（含 16 笔今天、8 笔归演示用户 user_id=2 最近 7 天 -> 点亮「最近常点」）
    # - 8 PAID（刚下单待商家接单，含 2 笔到张记小厨/永佳鹅乸饭）
    # - 10 ACCEPTED（商家已接单待骑手抢单 -> 骑手端抢单大厅满屏鲜活单！）
    # - 6 DELIVERING（配送中，含 1 笔 user_id=2 & 1 笔 rider_id=1，附实时 GPS 轨迹）
    # - 4 CANCELLED + 2 REFUNDED
    order_specs = []
    for i in range(90):
        if i < 8:
            # 演示用户最近 7 天常点订单
            uid = 2
            mid = [3001, 3008, 3012, 3015, 3002, 3011, 3018, 3001][i]
            days_ago = random.randint(0, 6)
        elif i < 24:
            # 今日已送达 16 笔（拉满今日数据大屏！）
            uid = random.choice(all_user_ids)
            mid = MERCHANTS[i % len(MERCHANTS)]['id']
            days_ago = 0
        else:
            uid = random.choice(all_user_ids)
            mid = random.choice(MERCHANTS)['id']
            days_ago = random.randint(1, 13)
        order_specs.append(('DELIVERED', uid, mid, None, days_ago))

    # 8 笔 PAID（3~14 分钟前下单，待商家接单）
    for i, mid in enumerate([3001, 3002, 3004, 3008, 3012, 3015, 3017, 3018]):
        uid = 2 if i == 0 else DEMO_USERS[i][0]
        order_specs.append(('PAID', uid, mid, None, 0))

    # 10 笔 ACCEPTED（商家刚接单，正在骑手抢单大厅等待抢单！）
    for i, mid in enumerate([3001, 3002, 3003, 3005, 3008, 3009, 3011, 3012, 3015, 3018]):
        uid = DEMO_USERS[(i + 8) % len(DEMO_USERS)][0]
        order_specs.append(('ACCEPTED', uid, mid, None, 0))

    # 6 笔 DELIVERING（配送中，含 1 笔演示用户 & 1 笔演示骑手）
    delivering_pairs = [
        (2, 3001, 1),          # 演示用户下单 + 演示骑手(13800000003)正在送 -> 双模拟器直接联动！
        (3101, 3008, 3203),
        (3102, 3012, 3204),
        (3103, 3015, 3207),
        (3104, 3005, 3203),
        (3105, 3017, 3204),
    ]
    for uid, mid, rid in delivering_pairs:
        order_specs.append(('DELIVERING', uid, mid, rid, 0))

    # 4 笔 CANCELLED + 2 笔 REFUNDED
    for i in range(4):
        order_specs.append(('CANCELLED', DEMO_USERS[i + 12][0], MERCHANTS[i + 2]['id'], None, random.randint(1, 7)))
    for i in range(2):
        order_specs.append(('REFUNDED', DEMO_USERS[i + 16][0], MERCHANTS[i + 6]['id'], None, random.randint(1, 5)))

    delivered_orders_for_review = []
    daily_sales_acc = {}  # (mid, did, date_str) -> [qty, amount]

    for seq_i, (status, uid, mid, fixed_rider, days_ago) in enumerate(order_specs):
        oid = order_id_seq
        order_id_seq += 1
        m = merchant_map[mid]
        contact, uphone, udetail, ulng, ulat = user_primary_addr[uid]
        dist_km = max(0.25, haversine_km(m['lng'], m['lat'], ulng, ulat))

        # 时间戳
        if status == 'PAID':
            created_at = NOW - datetime.timedelta(minutes=random.randint(3, 12))
        elif status == 'ACCEPTED':
            created_at = NOW - datetime.timedelta(minutes=random.randint(6, 18))
        elif status == 'DELIVERING':
            created_at = NOW - datetime.timedelta(minutes=random.randint(12, 24))
        elif days_ago == 0:
            # 今天早些时候
            max_mins = max(40, NOW.hour * 60 + NOW.minute - 30)
            mins_ago = random.randint(35, min(max_mins, 420))
            created_at = NOW - datetime.timedelta(minutes=mins_ago)
        else:
            hour = random.choice([11, 12, 12, 13, 17, 18, 18, 19, 20, 21])
            minute = random.randint(0, 59)
            d = TODAY - datetime.timedelta(days=days_ago)
            created_at = datetime.datetime(d.year, d.month, d.day, hour, minute, random.randint(0, 59))

        # 挑选 1~3 道菜
        d_pool = merchant_dishes[mid]
        chosen = random.sample(d_pool, k=random.choices([1, 2, 3], weights=[2, 5, 3])[0])
        items = []
        dish_amt = 0.0
        for d in chosen:
            qty = random.choices([1, 2], weights=[8, 2])[0]
            dish_amt += d['price'] * qty
            items.append((d, qty))

        dish_amt = round(dish_amt, 2)
        deliv_fee = float(m['delivery_fee'])
        pkg_fee = float(m['pkg'])
        discount = 5.0 if dish_amt >= 35 else (3.0 if dish_amt >= 25 else 0.0)
        pay_amt = round(max(1.0, dish_amt + deliv_fee + pkg_fee - discount), 2)

        m_rate = 0.1200
        r_rate = 0.1000
        rider_inc = round(max(3.5, deliv_fee + dist_km * 1.1), 2)
        plat_inc = round(dish_amt * m_rate, 2)
        merch_inc = round(max(0.0, pay_amt - rider_inc - plat_inc), 2)

        rid = fixed_rider
        if status == 'DELIVERED':
            rid = random.choice(active_rider_ids)

        pay_time = created_at + datetime.timedelta(seconds=25) if status != 'CANCELLED' else None
        accept_time = created_at + datetime.timedelta(minutes=2) if status in ('ACCEPTED', 'DELIVERING', 'DELIVERED') else None
        pickup_time = created_at + datetime.timedelta(minutes=11) if status in ('DELIVERING', 'DELIVERED') else None
        delivered_time = created_at + datetime.timedelta(minutes=random.randint(22, 36)) if status == 'DELIVERED' else None
        cancel_reason = '临时有事不需要了' if status == 'CANCELLED' else ('商家高峰期出餐慢协商退款' if status == 'REFUNDED' else None)
        cancel_by = 'USER' if status in ('CANCELLED', 'REFUNDED') else None
        order_no = f"YJ{created_at.strftime('%Y%m%d')}{oid:06d}"
        addr_snap = json.dumps({
            'contact': contact, 'phone': uphone, 'detail': udetail,
            'lng': ulng, 'lat': ulat,
        }, ensure_ascii=False)
        remark = ORDER_REMARKS[seq_i % len(ORDER_REMARKS)]

        cur.execute(
            """INSERT INTO orders (id, order_no, user_id, merchant_id, rider_id, address_snapshot,
                dish_amount, delivery_fee, package_fee, discount_amount, pay_amount, distance_km,
                merchant_rate, rider_rate, merchant_income, rider_income, platform_income,
                status, remark, pay_time, accept_time, pickup_time, delivered_time,
                cancel_reason, cancel_by, created_at, updated_at)
               VALUES (%s, %s, %s, %s, %s, %s, %s, %s, %s, %s, %s, %s, %s, %s, %s, %s, %s,
                       %s, %s, %s, %s, %s, %s, %s, %s, %s, %s)""",
            (
                oid, order_no, uid, mid, rid, addr_snap,
                dish_amt, deliv_fee, pkg_fee, discount, pay_amt, dist_km,
                m_rate, r_rate, merch_inc, rider_inc, plat_inc,
                status, remark, pay_time, accept_time, pickup_time, delivered_time,
                cancel_reason, cancel_by, created_at, delivered_time or pickup_time or accept_time or created_at,
            ),
        )

        # order_item + 日销量累计
        d_date = created_at.date().isoformat()
        for d, qty in items:
            cur.execute(
                """INSERT INTO order_item (order_id, dish_id, dish_name, image, price, quantity, spec_text)
                   VALUES (%s, %s, %s, %s, %s, %s, %s)""",
                (oid, d['id'], d['name'], d['image'], d['price'], qty, '标准份'),
            )
            if status in ('DELIVERED', 'DELIVERING', 'ACCEPTED', 'PAID'):
                key = (mid, d['id'], d_date)
                prev = daily_sales_acc.get(key, [0, 0.0])
                prev[0] += qty
                prev[1] = round(prev[1] + d['price'] * qty, 2)
                daily_sales_acc[key] = prev

        # order_status_log
        logs = [(None, 'PENDING_PAYMENT', f'USER:{uid}', created_at)]
        if pay_time:
            logs.append(('PENDING_PAYMENT', 'PAID', f'USER:{uid}', pay_time))
        if accept_time:
            logs.append(('PAID', 'ACCEPTED', f'MERCHANT:{mid}', accept_time))
        if pickup_time and rid:
            logs.append(('ACCEPTED', 'DELIVERING', f'RIDER:{rid}', pickup_time))
        if delivered_time and rid:
            logs.append(('DELIVERING', 'DELIVERED', f'RIDER:{rid}', delivered_time))
        if status == 'CANCELLED':
            logs.append(('PENDING_PAYMENT', 'CANCELLED', f'USER:{uid}', created_at + datetime.timedelta(minutes=4)))
        if status == 'REFUNDED':
            logs.append(('PAID', 'REFUNDED', f'USER:{uid}', created_at + datetime.timedelta(minutes=9)))
        for f_s, t_s, op, ts in logs:
            cur.execute(
                'INSERT INTO order_status_log (order_id, from_status, to_status, operator, created_at) VALUES (%s, %s, %s, %s, %s)',
                (oid, f_s, t_s, op, ts),
            )

        # 配送中订单写入 6 个真实插值 GPS 轨迹点（从商家位置 -> 80% 接近顾客位置）
        if status == 'DELIVERING' and rid:
            for step in range(6):
                ratio = 0.12 + step * 0.13
                rlng = round(m['lng'] + (ulng - m['lng']) * ratio + random.uniform(-0.0003, 0.0003), 6)
                rlat = round(m['lat'] + (ulat - m['lat']) * ratio + random.uniform(-0.0003, 0.0003), 6)
                rts = pickup_time + datetime.timedelta(minutes=step * 2)
                if rts > NOW:
                    rts = NOW - datetime.timedelta(seconds=(6 - step) * 20)
                cur.execute(
                    'INSERT INTO rider_location (id, rider_id, order_id, lng, lat, created_at) VALUES (%s, %s, %s, %s, %s, %s)',
                    (rider_loc_seq, rid, oid, rlng, rlat, rts),
                )
                rider_loc_seq += 1

        if status == 'DELIVERED':
            delivered_orders_for_review.append((oid, uid, mid, delivered_time))

    # ================================================================
    # 6. 写入 60 条真实评价（review）
    # ================================================================
    random.shuffle(delivered_orders_for_review)
    for idx, (oid, uid, mid, dtime) in enumerate(delivered_orders_for_review[:60]):
        if idx < 48:
            rating = random.choices([5, 4], weights=[78, 22])[0]
            content = POSITIVE_REVIEWS[idx % len(POSITIVE_REVIEWS)]
            sentiment, s_score = 'POSITIVE', round(random.uniform(0.86, 0.99), 3)
        elif idx < 56:
            rating = 3
            content = NEUTRAL_REVIEWS[idx % len(NEUTRAL_REVIEWS)]
            sentiment, s_score = 'NEUTRAL', round(random.uniform(0.45, 0.65), 3)
        else:
            rating = 2
            content = NEGATIVE_REVIEWS[idx % len(NEGATIVE_REVIEWS)]
            sentiment, s_score = 'NEGATIVE', round(random.uniform(0.12, 0.30), 3)
        reply = MERCHANT_REPLIES[idx % len(MERCHANT_REPLIES)] if idx % 3 != 2 else None
        rtime = dtime + datetime.timedelta(minutes=random.randint(15, 240))
        if rtime > NOW:
            rtime = NOW - datetime.timedelta(minutes=5)
        cur.execute(
            """INSERT INTO review (id, order_id, user_id, merchant_id, rating, content, sentiment, sentiment_score, reply, created_at)
               VALUES (%s, %s, %s, %s, %s, %s, %s, %s, %s, %s)""",
            (review_id_seq, oid, uid, mid, rating, content, sentiment, s_score, reply, rtime),
        )
        review_id_seq += 1

    # ================================================================
    # 7. 搜索 CPC 竞价推广（16 条热门阳江外卖关键词）
    # ================================================================
    bid_specs = [
        (3001, '鹅乸饭', 0.45, 50.0, 12.60),
        (3001, '烧腊', 0.35, 40.0, 8.40),
        (3002, '快餐', 0.25, 30.0, 6.25),
        (3003, '猪脚饭', 0.38, 45.0, 11.40),
        (3004, '海鲜', 0.55, 60.0, 15.40),
        (3005, '烤鱼', 0.50, 55.0, 13.50),
        (3006, '湘菜', 0.35, 40.0, 7.70),
        (3007, '烧鸡', 0.42, 45.0, 9.66),
        (3008, '砂锅粥', 0.48, 55.0, 14.88),
        (3008, '猪肠碌', 0.36, 35.0, 7.92),
        (3009, '肠粉', 0.32, 35.0, 8.96),
        (3011, '咖啡', 0.40, 50.0, 14.00),
        (3012, '奶茶', 0.58, 80.0, 24.36),
        (3013, '柠檬茶', 0.46, 60.0, 16.56),
        (3014, '糖水', 0.34, 40.0, 8.50),
        (3015, '汉堡', 0.52, 65.0, 19.24),
        (3016, '炸鸡', 0.44, 50.0, 13.20),
        (3017, '火锅', 0.50, 55.0, 12.50),
        (3018, '麻辣烫', 0.45, 55.0, 15.30),
    ]
    for i, (mid, kw, bid, budget, spent) in enumerate(bid_specs, start=3001):
        cur.execute(
            """INSERT INTO bid_campaign (id, merchant_id, keyword, bid, daily_budget, today_spent, status, start_date, end_date, created_at)
               VALUES (%s, %s, %s, %s, %s, %s, 1, %s, '2027-06-30', %s)""",
            (i, mid, kw, bid, budget, spent, (TODAY - datetime.timedelta(days=10)).isoformat(), NOW - datetime.timedelta(days=10)),
        )

    # ================================================================
    # 8. 阳江市「本周星选」Top 3 (CUR_WEEK_KEY) + 下周盲拍竞价 (NEXT_WEEK_KEY)
    # ================================================================
    cur_winners = [
        (3001, 1, 688.00),   # 永佳鹅乸饭·阳江老字号
        (3008, 2, 568.00),   # 霞姐砂锅海鲜粥档
        (3012, 3, 498.00),   # 喜茶·灵感之茶
    ]
    settled_ts = datetime.datetime(TODAY.year, TODAY.month, TODAY.day, 0, 5, 0) - datetime.timedelta(days=TODAY.weekday())
    for mid, rank_no, amt in cur_winners:
        top3_ids = ','.join(str(d['id']) for d in merchant_dishes[mid][:3])
        cur.execute(
            """INSERT INTO hall_winner (week_key, city, merchant_id, amount, rank_no, settled_at, showcase_dish_ids)
               VALUES (%s, '阳江市', %s, %s, %s, %s, %s)""",
            (CUR_WEEK_KEY, mid, amt, rank_no, settled_ts, top3_ids),
        )

    next_offers = [
        (3012, 720.00), (3001, 660.00), (3013, 590.00), (3008, 540.00),
        (3015, 480.00), (3004, 420.00), (3017, 360.00), (3011, 310.00),
    ]
    for idx, (mid, amt) in enumerate(next_offers):
        top3_ids = ','.join(str(d['id']) for d in merchant_dishes[mid][:3])
        ots = NOW - datetime.timedelta(hours=random.randint(2, 40))
        cur.execute(
            """INSERT INTO hall_offer (merchant_id, week_key, city, amount, offer_time, updated_at, showcase_dish_ids)
               VALUES (%s, %s, '阳江市', %s, %s, %s, %s)""",
            (mid, NEXT_WEEK_KEY, amt, ots, ots, top3_ids),
        )

    # ================================================================
    # 9. 14 天 dish_sales_daily（支撑销量预测 & 商家看板热销榜）
    # ================================================================
    for m in MERCHANTS:
        mid = m['id']
        for d in merchant_dishes[mid]:
            base_qty = max(3, int(d['monthly_sales'] / 35))
            for day_off in range(14):
                day_str = (TODAY - datetime.timedelta(days=day_off)).isoformat()
                acc = daily_sales_acc.get((mid, d['id'], day_str))
                qty = max(acc[0] if acc else 0, int(base_qty * random.uniform(0.72, 1.38)))
                amt = round(qty * d['price'], 2)
                cur.execute(
                    """INSERT INTO dish_sales_daily (merchant_id, dish_id, stat_date, quantity, amount)
                       VALUES (%s, %s, %s, %s, %s)
                       ON DUPLICATE KEY UPDATE quantity = VALUES(quantity), amount = VALUES(amount)""",
                    (mid, d['id'], day_str, qty, amt),
                )

    # ================================================================
    # 10. 店铺流量漏斗（含 STAR_HALL 星选渠道转化统计）+ 用户推荐行为 + 收藏 + 搜索历史
    # ================================================================
    traffic_seq = 6001
    sources = ['HOME', 'SEARCH', 'SEARCH_AD', 'STAR_HALL', 'RECOMMEND']
    for i in range(680):
        # 星选前三权重更高，让星选渠道漏斗数据饱满真实
        if i < 220:
            mid = random.choice([3001, 3008, 3012])
            src = 'STAR_HALL'
        else:
            mid = random.choice(MERCHANTS)['id']
            src = random.choices(sources, weights=[38, 22, 14, 10, 16])[0]
        uid = random.choice(all_user_ids)
        d = random.choice(merchant_dishes[mid])
        etype = random.choices(['SHOP_VIEW', 'DISH_VIEW', 'CART_ADD', 'ORDER'], weights=[48, 26, 15, 11])[0]
        ts = NOW - datetime.timedelta(hours=random.randint(0, 160), minutes=random.randint(0, 59))
        amt = round(d['price'] * random.choice([1, 2]), 2) if etype == 'ORDER' else 0.0
        cur.execute(
            """INSERT INTO shop_traffic_event (id, merchant_id, user_id, visitor_key, event_type, source, dish_id, amount, created_at)
               VALUES (%s, %s, %s, %s, %s, %s, %s, %s, %s)""",
            (traffic_seq, mid, uid, f'u:{uid}', etype, src, d['id'], amt, ts),
        )
        traffic_seq += 1

    beh_seq = 6001
    for i in range(420):
        uid = random.choice(all_user_ids)
        mid = random.choice(MERCHANTS)['id']
        d = random.choice(merchant_dishes[mid])
        act = random.choices(['VIEW', 'CART', 'ORDER', 'FAVORITE'], weights=[45, 25, 22, 8])[0]
        ts = NOW - datetime.timedelta(hours=random.randint(1, 150))
        cur.execute(
            """INSERT INTO user_behavior (id, user_id, merchant_id, dish_id, action, created_at)
               VALUES (%s, %s, %s, %s, %s, %s)""",
            (beh_seq, uid, mid, d['id'], act, ts),
        )
        beh_seq += 1

    # 收藏与搜索历史
    for uid in [2, 3101, 3102, 3103, 3104, 3105]:
        for mid in random.sample([m['id'] for m in MERCHANTS], k=4):
            cur.execute(
                'INSERT IGNORE INTO favorite (user_id, merchant_id, created_at) VALUES (%s, %s, %s)',
                (uid, mid, NOW - datetime.timedelta(days=random.randint(1, 12))),
            )
            d = merchant_dishes[mid][0]
            cur.execute(
                'INSERT IGNORE INTO dish_favorite (user_id, merchant_id, dish_id, created_at) VALUES (%s, %s, %s, %s)',
                (uid, mid, d['id'], NOW - datetime.timedelta(days=random.randint(1, 10))),
            )
    for uid in [3101, 3102, 3103, 3104, 3105]:
        for kw in random.sample(['鹅乸饭', '猪肠碌', '海鲜粥', '喜茶', '烤鱼', '潮汕牛肉火锅', '生椰拿铁', '猪脚饭', '麻辣烫', '双皮奶'], k=4):
            cur.execute(
                'INSERT INTO search_history (user_id, keyword, created_at) VALUES (%s, %s, %s)',
                (uid, kw, NOW - datetime.timedelta(hours=random.randint(1, 96))),
            )

    # ================================================================
    # 11. 补充 2 条真实 IM 订单会话（用户 13800000001 与永佳鹅乸饭 / 骑手李小骑）
    # ================================================================
    # 找演示用户那笔 DELIVERING 订单 (order_id 对应 delivering_pairs[0])
    cur.execute("SELECT id FROM orders WHERE id >= 6001 AND user_id = 2 AND status = 'DELIVERING' ORDER BY id DESC LIMIT 1")
    row_deliv = cur.fetchone()
    if row_deliv:
        deliv_oid = row_deliv['id']
        cur.execute(
            """INSERT INTO im_session (id, order_id, user_id, merchant_id, rider_id, status, last_msg, last_msg_at,
                user_unread, merchant_unread, rider_unread, created_at, updated_at)
               VALUES (3001, %s, 2, 3001, 1, 'OPEN', '骑手已取餐，正沿建设路往富和·海岸城2期配送，预计8分钟送达~', %s, 1, 0, 0, %s, %s)""",
            (deliv_oid, NOW - datetime.timedelta(minutes=2), NOW - datetime.timedelta(minutes=12), NOW - datetime.timedelta(minutes=2)),
        )
        im_msgs = [
            ('USER', 2, '老板，鹅乸饭麻烦多加点葱花，不要香菜谢谢~', 11),
            ('MERCHANT', 3001, '收到亲！已备注免香菜多葱花，刚刚现炒出锅装好保温袋啦！', 8),
            ('RIDER', 4, '骑手已取餐，正沿建设路往富和·海岸城2期配送，预计8分钟送达~', 2),
        ]
        for s_role, _s_uid, txt, mins_ago in im_msgs:
            cur.execute(
                """INSERT INTO im_message (session_id, sender_role, msg_type, content, created_at)
                   VALUES (3001, %s, 'TEXT', %s, %s)""",
                (s_role, txt, NOW - datetime.timedelta(minutes=mins_ago)),
            )

    conn.commit()
    print('✅ 阳江市江城区全链路模拟数据写入完成！')

    # 打印汇总统计
    for tbl in ['user', 'address', 'merchant', 'dish', 'rider', 'orders', 'review', 'coupon', 'bid_campaign', 'hall_winner', 'hall_offer', 'shop_traffic_event', 'dish_sales_daily']:
        cur.execute(f'SELECT COUNT(*) c FROM `{tbl}`')
        print(f'   - {tbl}: {cur.fetchone()["c"]} 条')
    conn.close()


if __name__ == '__main__':
    main()
