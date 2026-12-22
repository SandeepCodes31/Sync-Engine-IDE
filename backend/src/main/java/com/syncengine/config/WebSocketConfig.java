package com.syncengine.config;

import com.syncengine.security.StompAuthChannelInterceptor;
import com.syncengine.websocket.session.WebSocketSessionTerminator;
import jakarta.annotation.PreDestroy;
import jakarta.websocket.server.ServerContainer;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.boot.web.servlet.ServletContextInitializer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.messaging.Message;
import org.springframework.messaging.simp.SimpMessageHeaderAccessor;
import org.springframework.messaging.simp.config.ChannelRegistration;
import org.springframework.messaging.simp.config.MessageBrokerRegistry;
import org.springframework.messaging.support.MessageHandlingRunnable;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.web.socket.config.annotation.EnableWebSocketMessageBroker;
import org.springframework.web.socket.config.annotation.StompEndpointRegistry;
import org.springframework.web.socket.config.annotation.WebSocketMessageBrokerConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketTransportRegistration;

@Configuration
@EnableWebSocketMessageBroker
public class WebSocketConfig implements WebSocketMessageBrokerConfigurer {

	private static final int MAX_MESSAGE_BYTES = 3 * 1024 * 1024;
	private static final long STOMP_BROKER_HEARTBEAT_MS = 15_000L;
	private static final int INBOUND_STRIPES = 16;

	private final CorsProperties corsProperties;
	private final StompAuthChannelInterceptor stompAuthChannelInterceptor;
	private final WebSocketSessionTerminator sessionTerminator;
	private final ExecutorService[] inboundStripeExecutors;

	public WebSocketConfig(
			CorsProperties corsProperties,
			StompAuthChannelInterceptor stompAuthChannelInterceptor,
			WebSocketSessionTerminator sessionTerminator) {
		this.corsProperties = corsProperties;
		this.stompAuthChannelInterceptor = stompAuthChannelInterceptor;
		this.sessionTerminator = sessionTerminator;
		this.inboundStripeExecutors = new ExecutorService[INBOUND_STRIPES];
		AtomicInteger stripeSeq = new AtomicInteger(1);
		for (int i = 0; i < INBOUND_STRIPES; i++) {
			final int stripeIdx = stripeSeq.getAndIncrement();
			this.inboundStripeExecutors[i] = Executors.newSingleThreadExecutor(r -> {
				Thread t = new Thread(r, "ws-inbound-stripe-" + stripeIdx);
				t.setDaemon(true);
				return t;
			});
		}
	}

	@PreDestroy
	public void shutdownInboundStripes() {
		for (ExecutorService exec : inboundStripeExecutors) {
			exec.shutdown();
		}
	}

	@Bean
	public ServletContextInitializer webSocketContainerBufferInitializer() {
		return servletContext -> {
			Object attr = servletContext.getAttribute("jakarta.websocket.server.ServerContainer");
			if (attr instanceof ServerContainer container) {
				container.setDefaultMaxTextMessageBufferSize(MAX_MESSAGE_BYTES);
				container.setDefaultMaxBinaryMessageBufferSize(MAX_MESSAGE_BYTES);
			}
		};
	}

	@Bean
	public TaskScheduler webSocketBrokerTaskScheduler() {
		ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
		scheduler.setPoolSize(2);
		scheduler.setThreadNamePrefix("ws-broker-");
		scheduler.initialize();
		return scheduler;
	}

	@Override
	public void configureMessageBroker(MessageBrokerRegistry registry) {
		registry.enableSimpleBroker("/topic", "/queue")
				.setTaskScheduler(webSocketBrokerTaskScheduler())
				.setHeartbeatValue(new long[] {STOMP_BROKER_HEARTBEAT_MS, STOMP_BROKER_HEARTBEAT_MS});
		registry.setApplicationDestinationPrefixes("/app");
		registry.setUserDestinationPrefix("/user");
		registry.setPreservePublishOrder(true);
	}

	@Override
	public void registerStompEndpoints(StompEndpointRegistry registry) {
		registry.addEndpoint("/ws")
				.setAllowedOrigins(corsProperties.allowedOrigins().toArray(String[]::new));
	}

	@Bean
	public ThreadPoolTaskExecutor clientInboundSessionOrderedExecutor() {
		ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor() {
			@Override
			public void execute(Runnable task) {
				int stripe = 0;
				if (task instanceof MessageHandlingRunnable handlingRunnable) {
					Message<?> message = handlingRunnable.getMessage();
					String sessionId = SimpMessageHeaderAccessor.getSessionId(message.getHeaders());
					if (sessionId != null) {
						stripe = Math.floorMod(sessionId.hashCode(), INBOUND_STRIPES);
					}
				}
				inboundStripeExecutors[stripe].execute(task);
			}
		};
		executor.setThreadNamePrefix("ws-inbound-fallback-");
		executor.setCorePoolSize(1);
		executor.setMaxPoolSize(2);
		executor.initialize();
		return executor;
	}

	@Override
	public void configureClientInboundChannel(ChannelRegistration registration) {
		registration.taskExecutor(clientInboundSessionOrderedExecutor());
		registration.interceptors(stompAuthChannelInterceptor);
	}

	@Override
	public void configureClientOutboundChannel(ChannelRegistration registration) {
		registration.taskExecutor()
				.corePoolSize(4)
				.maxPoolSize(16)
				.queueCapacity(2048);
	}

	@Override
	public void configureWebSocketTransport(WebSocketTransportRegistration registry) {
		registry.setMessageSizeLimit(MAX_MESSAGE_BYTES);
		registry.setSendBufferSizeLimit(MAX_MESSAGE_BYTES);
		registry.addDecoratorFactory(sessionTerminator);
	}
}
