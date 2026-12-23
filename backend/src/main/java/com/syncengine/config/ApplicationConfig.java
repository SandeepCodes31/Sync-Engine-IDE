package com.syncengine.config;

import com.syncengine.email.BrevoProperties;
import com.syncengine.execution.config.ExecutionProperties;
import com.syncengine.execution.config.OnlineCompilerProperties;
import com.syncengine.redis.config.RedisDistributedProperties;
import com.syncengine.websocket.config.WebSocketProperties;
import java.time.Clock;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

@Configuration
@EnableScheduling
@EnableConfigurationProperties({
	AppProperties.class,
	JwtProperties.class,
	CookieProperties.class,
	CorsProperties.class,
	WebSocketProperties.class,
	RedisDistributedProperties.class,
	ExecutionProperties.class,
	OnlineCompilerProperties.class,
	BrevoProperties.class
})
public class ApplicationConfig {

	@Bean
	public Clock utcClock() {
		return Clock.systemUTC();
	}
}
