package com.waimai.config;

import com.waimai.websocket.WaimaiWsHandler;
import com.waimai.websocket.WsHandshakeInterceptor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;

import java.util.Arrays;

@Configuration
@EnableWebSocket
public class WebSocketConfig implements WebSocketConfigurer {

    private final WaimaiWsHandler waimaiWsHandler;
    private final WsHandshakeInterceptor handshakeInterceptor;

    @Value("${waimai.ws.allowed-origin-patterns:*}")
    private String allowedOriginPatterns = "*";

    public WebSocketConfig(WaimaiWsHandler waimaiWsHandler, WsHandshakeInterceptor handshakeInterceptor) {
        this.waimaiWsHandler = waimaiWsHandler;
        this.handshakeInterceptor = handshakeInterceptor;
    }

    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        String[] patterns = Arrays.stream((allowedOriginPatterns == null ? "" : allowedOriginPatterns).split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .toArray(String[]::new);
        var registration = registry.addHandler(waimaiWsHandler, "/ws")
                .addInterceptors(handshakeInterceptor);
        // 显式配置了允许来源时才放行对应 Origin Pattern；留空（如 prod 默认未设 WAIMAI_WS_ALLOWED_ORIGINS）时仅允许同源，不回退为 *
        if (patterns.length > 0) {
            registration.setAllowedOriginPatterns(patterns);
        }
    }
}
