package com.syncengine.redis.config;

import com.syncengine.redis.channel.RedisChannelRegistry;
import com.syncengine.redis.health.RedisDiagnosticClassifier;
import com.syncengine.redis.health.RedisHealthTracker;
import com.syncengine.redis.subscriber.RedisEventSubscriber;
import io.lettuce.core.ClientOptions;
import io.lettuce.core.SocketOptions;
import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.data.redis.autoconfigure.LettuceClientConfigurationBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.core.task.SimpleAsyncTaskExecutor;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;

/**
 * Configures Lettuce client resilience options and the Spring Data Redis Pub/Sub listener
 * container with bounded recovery and non-fatal startup so local WebSocket collaboration
 * remains functional if Redis is temporarily unavailable.
 */
@Configuration
@ConditionalOnProperty(prefix = "app.redis", name = "enabled", havingValue = "true")
public class RedisConfiguration {

	private static final Logger log = LoggerFactory.getLogger(RedisConfiguration.class);

	@Bean
	public LettuceClientConfigurationBuilderCustomizer syncEngineLettuceCustomizer() {
		return builder -> builder.clientOptions(
				ClientOptions.builder()
						.autoReconnect(true)
						.pingBeforeActivateConnection(true)
						.socketOptions(SocketOptions.builder()
								.connectTimeout(Duration.ofSeconds(3))
								.keepAlive(true)
								.build())
						.build());
	}

	@Bean(name = "syncEngineRedisListenerContainer")
	@Primary
	public RedisMessageListenerContainer syncEngineRedisListenerContainer(
			RedisConnectionFactory connectionFactory,
			RedisEventSubscriber subscriber,
			RedisChannelRegistry channelRegistry,
			RedisHealthTracker healthTracker) {
		RedisMessageListenerContainer container = new RedisMessageListenerContainer();
		container.setConnectionFactory(connectionFactory);
		container.setAutoStartup(false);
		container.setRecoveryInterval(3000L);

		SimpleAsyncTaskExecutor taskExecutor = new SimpleAsyncTaskExecutor("redis-pubsub-");
		taskExecutor.setConcurrencyLimit(4);
		container.setTaskExecutor(taskExecutor);

		SimpleAsyncTaskExecutor subscriptionExecutor = new SimpleAsyncTaskExecutor("redis-sub-");
		subscriptionExecutor.setConcurrencyLimit(2);
		container.setSubscriptionExecutor(subscriptionExecutor);

		container.setErrorHandler(error -> {
			String diagnosed = RedisDiagnosticClassifier.format(error);
			log.warn("Redis Pub/Sub listener container error: {}", diagnosed);
			healthTracker.markSubscriberError(diagnosed);
		});

		for (String channelName : channelRegistry.allPubSubChannels()) {
			container.addMessageListener(subscriber, new ChannelTopic(channelName));
		}
		return container;
	}
}
