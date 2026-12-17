package com.example.demo.unreal;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;

@Configuration
@EnableWebSocket
public class UnrealWebSocketConfig implements WebSocketConfigurer {

    private final UnrealWebSocketHandler handler;

    public UnrealWebSocketConfig(UnrealWebSocketHandler handler) {
        this.handler = handler;
    }

    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        // Unreal is not a browser; any origin is fine.
        registry.addHandler(handler, "/ws/unreal").setAllowedOrigins("*");
    }
}
