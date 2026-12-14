package com.waimai.ai.tool.tools.order;

import com.waimai.ai.tool.annotation.AiParam;
import com.waimai.ai.tool.annotation.AiTool;
import com.waimai.ai.tool.dto.CardData;
import com.waimai.ai.tool.dto.ToolRequest;
import com.waimai.ai.tool.dto.ToolResponse;
import com.waimai.ai.tool.gateway.OrderGateway;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 查询我的订单列表工具
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ListMyOrdersTool {

    /** 状态码 → 中文（与 server 状态机一致） */
    private static final Map<String, String> STATUS_TEXT = Map.ofEntries(
        Map.entry("PENDING_PAYMENT", "待支付"),
        Map.entry("PAID", "已支付待接单"),
        Map.entry("ACCEPTED", "商家已接单备餐中"),
        Map.entry("WAITING_PICKUP", "备餐完成待取餐"),
        Map.entry("DELIVERING", "配送中"),
        Map.entry("DELIVERED", "已送达"),
        Map.entry("CANCELLED", "已取消"),
        Map.entry("REFUNDED", "已退款")
    );

    private final OrderGateway orderGateway;

    @AiTool(
        name = "list_my_orders",
        description = "查询当前用户的订单列表。可按状态筛选。返回订单的分页列表。",
        requiredRoles = {"USER"},
        cardType = "order_list",
        params = {
            @AiParam(name = "status", type = "string", description = "订单状态筛选：PENDING_PAYMENT/PAID/ACCEPTED/WAITING_PICKUP/DELIVERING/DELIVERED/CANCELLED/REFUNDED，不传返回全部", required = false),
            @AiParam(name = "page", type = "integer", description = "页码，从 1 开始，默认 1", required = false),
            @AiParam(name = "size", type = "integer", description = "每页条数，默认 10", required = false)
        }
    )
    public ToolResponse execute(ToolRequest request) {
        Long userId = request.getUserId();
        String status = request.getString("status");
        int page = request.getInt("page") != null ? request.getInt("page") : 1;
        int size = request.getInt("size") != null ? request.getInt("size") : 10;

        log.info("查询订单列表: userId={}, status={}, page={}, size={}", userId, status, page, size);

        Map<String, Object> pageData = orderGateway.myOrders(userId, status, page, size);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> records =
                (List<Map<String, Object>>) pageData.getOrDefault("records", List.of());

        List<Map<String, Object>> orders = new ArrayList<>();
        for (Map<String, Object> o : records) {
            Map<String, Object> m = new HashMap<>();
            m.put("id", o.get("id"));
            m.put("orderNo", o.get("orderNo"));
            m.put("status", o.get("status"));
            m.put("statusText", STATUS_TEXT.getOrDefault((String) o.get("status"), String.valueOf(o.get("status"))));
            m.put("merchantName", o.getOrDefault("merchantName", ""));
            m.put("payAmount", o.get("payAmount"));
            m.put("createdAt", o.get("createdAt"));
            m.put("items", o.getOrDefault("items", List.of()));
            orders.add(m);
        }

        Object totalObj = pageData.getOrDefault("total", orders.size());
        Map<String, Object> result = new HashMap<>();
        result.put("total", totalObj);
        result.put("page", page);
        result.put("size", size);
        result.put("orders", orders);

        CardData card = CardData.builder()
            .cardType("order_list")
            .title("我的订单")
            .subtitle("共 " + totalObj + " 笔订单")
            .data(Map.of("orders", orders, "total", totalObj))
            .actions(List.of(
                CardData.Action.builder()
                    .label("查看全部订单")
                    .url("/orders")
                    .style("primary")
                    .build()
            ))
            .timestamp(System.currentTimeMillis())
            .build();

        return ToolResponse.success(result, card);
    }
}
