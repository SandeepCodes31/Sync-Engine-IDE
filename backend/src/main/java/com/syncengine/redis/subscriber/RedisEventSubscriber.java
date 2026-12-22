package com.syncengine.redis.subscriber;

import com.syncengine.redis.config.RedisDistributedProperties;
import com.syncengine.redis.event.DistributedEventEnvelope;
import com.syncengine.redis.event.DistributedEventValidator;
import com.syncengine.redis.health.RedisHealthTracker;
import com.syncengine.redis.router.DistributedEventRouter;
import com.syncengine.redis.serializer.DistributedEventSerializer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.connection.Message;
import org.springframework.data.redis.connection.MessageListener;
import org.springframework.stereotype.Component;

/**
 * Listens on all subscribed Redis Pub/Sub channels, performs defensive deserialization and
 * untrusted-input envelope validation, and delegates routing to {@link DistributedEventRouter}.
 */
@Component
public class RedisEventSubscriber implements MessageListener {

	private static final Logger log = LoggerFactory.getLogger(RedisEventSubscriber.class);

	private final RedisDistributedProperties properties;
	private final DistributedEventSerializer serializer;
	private final DistributedEventValidator validator;
	private final DistributedEventRouter eventRouter;
	private final RedisHealthTracker healthTracker;

	public RedisEventSubscriber(
			RedisDistributedProperties properties,
			DistributedEventSerializer serializer,
			DistributedEventValidator validator,
			DistributedEventRouter eventRouter,
			RedisHealthTracker healthTracker) {
		this.properties = properties;
		this.serializer = serializer;
		this.validator = validator;
		this.eventRouter = eventRouter;
		this.healthTracker = healthTracker;
	}

	@Override
	public void onMessage(Message message, byte[] pattern) {
		if (message == null || message.getBody() == null) {
			return;
		}
		byte[] body = message.getBody();
		if (body.length > properties.maxEventBytes()) {
			log.warn("Dropped oversized Redis Pub/Sub message bytes={}", body.length);
			return;
		}
		try {
			DistributedEventEnvelope envelope = serializer.deserialize(body);
			validator.validate(envelope, body.length);
			healthTracker.markReceiveSuccess();
			eventRouter.route(envelope);
		} catch (Exception ex) {
			log.warn("Rejected invalid incoming Redis Pub/Sub message: {}", ex.getMessage());
		}
	}
}
