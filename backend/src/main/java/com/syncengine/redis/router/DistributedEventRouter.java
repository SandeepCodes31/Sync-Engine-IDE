package com.syncengine.redis.router;

import com.syncengine.activity.service.ActivityRealtimePublisher;
import com.syncengine.chat.service.ChatRealtimeBroadcaster;
import com.syncengine.collaboration.service.DocumentCollaborationManager;
import com.syncengine.presence.router.PresenceEventRouter;
import com.syncengine.redis.event.DistributedEventEnvelope;
import com.syncengine.redis.service.InstanceIdentityService;
import com.syncengine.service.YjsDistributedRelayService;
import com.syncengine.settings.service.SettingsRealtimePublisher;
import com.syncengine.sharing.service.SharingRealtimePublisher;
import com.syncengine.websocket.protocol.WsEnvelope;
import com.syncengine.websocket.protocol.WsMessageType;
import com.syncengine.websocket.service.WebSocketMessageSender;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/**
 * Routes validated remote Redis Pub/Sub events into local WebSocket/CRDT/Presence/Chat layers while
 * ignoring self-originated events and suppressing duplicate transient event IDs.
 */
@Service
public class DistributedEventRouter {

	private static final Logger log = LoggerFactory.getLogger(DistributedEventRouter.class);
	private static final int MAX_RECENT_EVENT_IDS = 4096;

	private final InstanceIdentityService identityService;
	private final ObjectProvider<DocumentCollaborationManager> collaborationManagerProvider;
	private final ObjectProvider<PresenceEventRouter> presenceEventRouterProvider;
	private final ObjectProvider<WebSocketMessageSender> messageSenderProvider;
	private ObjectProvider<ChatRealtimeBroadcaster> chatBroadcasterProvider;
	private ObjectProvider<SharingRealtimePublisher> sharingPublisherProvider;
	private ObjectProvider<ActivityRealtimePublisher> activityPublisherProvider;
	private ObjectProvider<SettingsRealtimePublisher> settingsPublisherProvider;
	private ObjectProvider<YjsDistributedRelayService> yjsRelayServiceProvider;

	private final Set<String> seenEventIds = Collections.synchronizedSet(
			Collections.newSetFromMap(new LinkedHashMap<>(256, 0.75f, false) {
				@Override
				protected boolean removeEldestEntry(Map.Entry<String, Boolean> eldest) {
					return size() > MAX_RECENT_EVENT_IDS;
				}
			}));

	public DistributedEventRouter(
			InstanceIdentityService identityService,
			ObjectProvider<DocumentCollaborationManager> collaborationManagerProvider,
			ObjectProvider<PresenceEventRouter> presenceEventRouterProvider,
			ObjectProvider<WebSocketMessageSender> messageSenderProvider) {
		this.identityService = identityService;
		this.collaborationManagerProvider = collaborationManagerProvider;
		this.presenceEventRouterProvider = presenceEventRouterProvider;
		this.messageSenderProvider = messageSenderProvider;
	}

	@Autowired(required = false)
	public void setChatBroadcasterProvider(ObjectProvider<ChatRealtimeBroadcaster> chatBroadcasterProvider) {
		this.chatBroadcasterProvider = chatBroadcasterProvider;
	}

	@Autowired(required = false)
	public void setSharingPublisherProvider(ObjectProvider<SharingRealtimePublisher> sharingPublisherProvider) {
		this.sharingPublisherProvider = sharingPublisherProvider;
	}

	@Autowired(required = false)
	public void setActivityPublisherProvider(ObjectProvider<ActivityRealtimePublisher> activityPublisherProvider) {
		this.activityPublisherProvider = activityPublisherProvider;
	}

	@Autowired(required = false)
	public void setSettingsPublisherProvider(ObjectProvider<SettingsRealtimePublisher> settingsPublisherProvider) {
		this.settingsPublisherProvider = settingsPublisherProvider;
	}

	@Autowired(required = false)
	public void setYjsRelayServiceProvider(ObjectProvider<YjsDistributedRelayService> yjsRelayServiceProvider) {
		this.yjsRelayServiceProvider = yjsRelayServiceProvider;
	}

	public boolean route(DistributedEventEnvelope envelope) {
		if (envelope == null || envelope.sourceInstanceId() == null) {
			return false;
		}
		if (identityService.getInstanceId().equals(envelope.sourceInstanceId())) {
			return false;
		}
		if (!seenEventIds.add(envelope.eventId())) {
			return false;
		}

		try {
			switch (envelope.eventType()) {
				case CRDT_OPERATION -> collaborationManagerProvider.ifAvailable(
						manager -> manager.handleDistributedOperation(envelope));
				case YJS_DOCUMENT_EVENT -> {
					if (yjsRelayServiceProvider != null) {
						yjsRelayServiceProvider.ifAvailable(
								relay -> relay.handleDistributedEvent(envelope));
					}
				}
				case PRESENCE_JOIN,
						PRESENCE_LEAVE,
						PRESENCE_ACTIVITY,
						DOCUMENT_VIEW_CHANGED,
						INSTANCE_HEARTBEAT_SYNC -> presenceEventRouterProvider.ifAvailable(
								router -> router.handleDistributedPresenceEvent(envelope));
				case CURSOR_UPDATE -> presenceEventRouterProvider.ifAvailable(
						router -> router.handleDistributedCursorEvent(envelope));
				case SELECTION_UPDATE -> presenceEventRouterProvider.ifAvailable(
						router -> router.handleDistributedSelectionEvent(envelope));
				case ROOM_JOINED -> deliverRoomEnvelope(envelope, WsMessageType.ROOM_JOINED);
				case ROOM_LEFT -> deliverRoomEnvelope(envelope, WsMessageType.ROOM_LEFT);
				case ROOM_BROADCAST -> deliverRoomEnvelope(envelope, WsMessageType.ROOM_BROADCAST);
				case CHAT_MESSAGE_CREATED,
						CHAT_MESSAGE_UPDATED,
						CHAT_MESSAGE_DELETED,
						CHAT_TYPING,
						CHAT_READ_RECEIPT -> {
					if (chatBroadcasterProvider != null) {
						chatBroadcasterProvider.ifAvailable(
								broadcaster -> broadcaster.handleDistributedChatEvent(envelope));
					}
				}
				case WORKSPACE_SHARED,
						WORKSPACE_INVITATION_RECEIVED,
						WORKSPACE_INVITATION_ACCEPTED,
						WORKSPACE_INVITATION_REJECTED,
						WORKSPACE_INVITATION_REVOKED,
						WORKSPACE_MEMBER_ADDED,
						WORKSPACE_MEMBER_REMOVED,
						WORKSPACE_MEMBER_ROLE_CHANGED,
						WORKSPACE_MEMBER_LEFT,
						WORKSPACE_UPDATED,
						WORKSPACE_DELETED,
						NOTIFICATION_CREATED,
						NOTIFICATION_READ,
						NOTIFICATION_ALL_READ -> {
					if (sharingPublisherProvider != null) {
						sharingPublisherProvider.ifAvailable(
								pub -> pub.handleDistributedSharingEvent(envelope));
					}
				}
				case ACTIVITY_CREATED,
						ACTIVITY_UPDATED -> {
					if (activityPublisherProvider != null) {
						activityPublisherProvider.ifAvailable(
								pub -> pub.handleDistributedActivityEvent(envelope));
					}
				}
				case USER_SETTINGS_UPDATED,
						SESSION_REVOKED -> {
					if (settingsPublisherProvider != null) {
						settingsPublisherProvider.ifAvailable(
								pub -> pub.handleDistributedUserSettingsEvent(envelope));
					}
				}
			}
			return true;
		} catch (Exception ex) {
			log.warn("Error routing distributed event type={} eventId={}: {}",
					envelope.eventType(), envelope.eventId(), ex.getMessage());
			return false;
		}
	}

	private void deliverRoomEnvelope(DistributedEventEnvelope envelope, WsMessageType messageType) {
		WebSocketMessageSender sender = messageSenderProvider.getIfAvailable();
		if (sender == null || envelope.roomId() == null) {
			return;
		}
		WsEnvelope outbound = WsEnvelope.of(
				"dist-" + envelope.eventId(),
				messageType,
				envelope.roomId(),
				null,
				envelope.timestamp(),
				envelope.payload());
		sender.broadcastToRoom(envelope.roomId(), outbound, envelope.connectionId());
	}
}
