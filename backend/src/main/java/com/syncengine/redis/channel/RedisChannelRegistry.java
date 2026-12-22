package com.syncengine.redis.channel;

import com.syncengine.redis.config.RedisDistributedProperties;
import com.syncengine.redis.event.DistributedEventType;
import java.util.List;
import org.springframework.stereotype.Component;

/**
 * Central registry of versioned Redis Pub/Sub channel names and key prefixes used across
 * all distributed Sync Engine backend instances.
 */
@Component
public class RedisChannelRegistry {

	private final String channelPrefix;
	private final String keyPrefix;

	public RedisChannelRegistry(RedisDistributedProperties properties) {
		this.channelPrefix = properties.channelPrefix().trim();
		this.keyPrefix = properties.keyPrefix().trim();
	}

	public String crdtChannel() {
		return channelPrefix + ":crdt";
	}

	public String presenceChannel() {
		return channelPrefix + ":presence";
	}

	public String cursorChannel() {
		return channelPrefix + ":cursor";
	}

	public String selectionChannel() {
		return channelPrefix + ":selection";
	}

	public String roomChannel() {
		return channelPrefix + ":room";
	}

	public String chatChannel() {
		return channelPrefix + ":chat";
	}

	public String sharingChannel() {
		return channelPrefix + ":sharing";
	}

	public String activityChannel() {
		return channelPrefix + ":activity";
	}

	public List<String> allPubSubChannels() {
		return List.of(
				crdtChannel(),
				presenceChannel(),
				cursorChannel(),
				selectionChannel(),
				roomChannel(),
				chatChannel(),
				sharingChannel(),
				activityChannel());
	}

	public String channelForEventType(DistributedEventType type) {
		return switch (type) {
			case CRDT_OPERATION, YJS_DOCUMENT_EVENT -> crdtChannel();
			case PRESENCE_JOIN,
					PRESENCE_LEAVE,
					PRESENCE_ACTIVITY,
					DOCUMENT_VIEW_CHANGED,
					INSTANCE_HEARTBEAT_SYNC -> presenceChannel();
			case CURSOR_UPDATE -> cursorChannel();
			case SELECTION_UPDATE -> selectionChannel();
			case ROOM_JOINED, ROOM_LEFT, ROOM_BROADCAST -> roomChannel();
			case CHAT_MESSAGE_CREATED,
					CHAT_MESSAGE_UPDATED,
					CHAT_MESSAGE_DELETED,
					CHAT_TYPING,
					CHAT_READ_RECEIPT -> chatChannel();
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
					NOTIFICATION_ALL_READ -> sharingChannel();
			case ACTIVITY_CREATED,
					ACTIVITY_UPDATED -> activityChannel();
			case USER_SETTINGS_UPDATED,
					SESSION_REVOKED -> sharingChannel();
		};
	}

	public String instanceKey(String instanceId) {
		return keyPrefix + ":instance:" + instanceId;
	}

	public String connectionKey(String connectionId) {
		return keyPrefix + ":conn:" + connectionId;
	}

	public String roomConnectionsKey(String roomId) {
		return keyPrefix + ":room:" + roomId + ":conns";
	}

	public String documentConnectionsKey(String roomId, String documentId) {
		return keyPrefix + ":doc:" + roomId + ":" + documentId + ":conns";
	}

	public String documentCursorsKey(String roomId, String documentId) {
		return keyPrefix + ":cursor:" + roomId + ":" + documentId;
	}

	public String documentSelectionsKey(String roomId, String documentId) {
		return keyPrefix + ":selection:" + roomId + ":" + documentId;
	}
}
