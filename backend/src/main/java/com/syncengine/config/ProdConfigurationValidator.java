package com.syncengine.config;

import java.util.List;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/**
 * Enforces fail-fast configuration checks when running under the {@code prod} profile so
 * missing external database URIs, weak cookies, or unconfigured origins prevent insecure startup.
 */
@Component
@Profile("prod")
public class ProdConfigurationValidator implements InitializingBean {

	private final String mongoUri;
	private final List<String> allowedOrigins;
	private final CookieProperties cookieProperties;

	public ProdConfigurationValidator(
			@Value("${spring.mongodb.uri:}") String mongoUri,
			CorsProperties corsProperties,
			CookieProperties cookieProperties) {
		this.mongoUri = mongoUri;
		this.allowedOrigins = corsProperties.allowedOrigins();
		this.cookieProperties = cookieProperties;
	}

	@Override
	public void afterPropertiesSet() {
		if (mongoUri == null || mongoUri.isBlank() || mongoUri.contains("<username>") || mongoUri.contains("<password>")) {
			throw new IllegalStateException(
					"MONGODB_URI must be explicitly configured with valid Atlas/database credentials in prod profile");
		}
		if (allowedOrigins == null || allowedOrigins.isEmpty()
				|| allowedOrigins.stream().allMatch(String::isBlank)) {
			throw new IllegalStateException(
					"FRONTEND_ORIGIN must be explicitly configured in prod profile");
		}
		if (!cookieProperties.secure() && allowedOrigins.stream().anyMatch(o -> o.startsWith("https://"))) {
			throw new IllegalStateException(
					"COOKIE_SECURE must be true when serving prod over HTTPS origins");
		}
	}
}
