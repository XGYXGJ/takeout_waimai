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
        String[] patterns = Arrays.stream((allowedOriginPatterns == null ? "*" : allowedOriginPatterns).split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .toArray(String[]::new);
        if (patterns.length == 0) patterns = new String[]{"*"};
        registry.addHandler(waimaiWsHandler, "/ws")
                .addInterceptors(handshakeInterceptor)
                .setAllowedOriginPatterns(patterns);
    }
}
