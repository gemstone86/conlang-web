package com.timewar.web;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.ViewControllerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;

/** Wires Timewar into the app: the WebSocket at /timewar/ws and the page at /timewar/. */
@Configuration
@EnableWebSocket
public class TimewarConfig implements WebSocketConfigurer, WebMvcConfigurer {
    private final TimewarRooms rooms;

    public TimewarConfig(TimewarRooms rooms) {
        this.rooms = rooms;
    }

    @Bean
    public TimewarSocketHandler timewarSocketHandler() {
        return new TimewarSocketHandler(rooms);
    }

    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        registry.addHandler(timewarSocketHandler(), "/timewar/ws");
    }

    @Override
    public void addViewControllers(ViewControllerRegistry registry) {
        registry.addRedirectViewController("/timewar", "/timewar/");
        registry.addViewController("/timewar/").setViewName("forward:/timewar/index.html");
    }
}
