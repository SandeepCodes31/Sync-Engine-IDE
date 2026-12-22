package com.syncengine.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.syncengine.model.User;
import com.syncengine.model.Workspace;
import com.syncengine.service.WorkspaceAuthorizationService;
import java.time.Instant;
import java.util.List;
import org.bson.types.ObjectId;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;

class StompAuthChannelInterceptorTest {

	private JwtService jwtService;
	private UserDetailsServiceImpl userDetailsService;
	private WorkspaceAuthorizationService authorizationService;
	private StompAuthChannelInterceptor interceptor;
	private MessageChannel dummyChannel;

	@BeforeEach
	void setUp() {
		jwtService = mock(JwtService.class);
		userDetailsService = mock(UserDetailsServiceImpl.class);
		authorizationService = mock(WorkspaceAuthorizationService.class);
		interceptor = new StompAuthChannelInterceptor(
				jwtService, userDetailsService, authorizationService);
		dummyChannel = mock(MessageChannel.class);
	}

	@Test
	void connectRequiresValidBearerToken() {
		StompHeaderAccessor accessor = StompHeaderAccessor.create(StompCommand.CONNECT);
		Message<byte[]> message = MessageBuilder.createMessage(new byte[0], accessor.getMessageHeaders());

		assertThatThrownBy(() -> interceptor.preSend(message, dummyChannel))
				.isInstanceOf(AccessDeniedException.class)
				.hasMessageContaining("Missing Bearer token");
	}

	@Test
	void connectAuthenticatesValidJwtAndSetsPrincipal() {
		User user = new User("collab", "collab@example.com", "hash", Instant.now(), Instant.now(), true);
		user.setId("user-123");
		UserPrincipal principal = new UserPrincipal(user);

		when(jwtService.isTokenValid("valid-jwt")).thenReturn(true);
		when(jwtService.extractUserId("valid-jwt")).thenReturn("user-123");
		when(userDetailsService.loadUserById("user-123")).thenReturn(principal);

		StompHeaderAccessor accessor = StompHeaderAccessor.create(StompCommand.CONNECT);
		accessor.setNativeHeader("Authorization", "Bearer valid-jwt");
		accessor.setLeaveMutable(true);
		Message<byte[]> message = MessageBuilder.createMessage(new byte[0], accessor.getMessageHeaders());

		interceptor.preSend(message, dummyChannel);

		assertThat(accessor.getUser()).isNotNull();
		assertThat(StompAuthChannelInterceptor.extractPrincipal(accessor.getUser()).getId())
				.isEqualTo("user-123");
	}

	@Test
	void subscribeValidatesWorkspaceMembershipAndDestination() {
		String workspaceId = new ObjectId().toHexString();
		String fileId = new ObjectId().toHexString();
		User user = new User("member", "member@example.com", "hash", Instant.now(), Instant.now(), true);
		user.setId("user-123");
		UserPrincipal principal = new UserPrincipal(user);
		UsernamePasswordAuthenticationToken auth = new UsernamePasswordAuthenticationToken(
				principal, null, principal.getAuthorities());

		when(authorizationService.requireWorkspaceMember(workspaceId, "user-123"))
				.thenReturn(new Workspace());

		StompHeaderAccessor allowedAccessor = StompHeaderAccessor.create(StompCommand.SUBSCRIBE);
		allowedAccessor.setUser(auth);
		allowedAccessor.setDestination("/topic/workspaces/" + workspaceId + "/sync");
		Message<byte[]> allowedMessage = MessageBuilder.createMessage(new byte[0], allowedAccessor.getMessageHeaders());

		assertThat(interceptor.preSend(allowedMessage, dummyChannel)).isNotNull();

		StompHeaderAccessor crdtDocAccessor = StompHeaderAccessor.create(StompCommand.SUBSCRIBE);
		crdtDocAccessor.setUser(auth);
		crdtDocAccessor.setDestination("/topic/workspaces/" + workspaceId + "/docs/" + fileId);
		Message<byte[]> crdtDocMessage = MessageBuilder.createMessage(new byte[0], crdtDocAccessor.getMessageHeaders());

		assertThat(interceptor.preSend(crdtDocMessage, dummyChannel)).isNotNull();

		// Non-member rejected
		String deniedWorkspaceId = new ObjectId().toHexString();
		when(authorizationService.requireWorkspaceMember(deniedWorkspaceId, "user-123"))
				.thenThrow(new AccessDeniedException("You do not have access to this workspace"));
		StompHeaderAccessor deniedAccessor = StompHeaderAccessor.create(StompCommand.SUBSCRIBE);
		deniedAccessor.setUser(auth);
		deniedAccessor.setDestination("/topic/workspaces/" + deniedWorkspaceId + "/presence");
		Message<byte[]> deniedMessage = MessageBuilder.createMessage(new byte[0], deniedAccessor.getMessageHeaders());

		assertThatThrownBy(() -> interceptor.preSend(deniedMessage, dummyChannel))
				.isInstanceOf(AccessDeniedException.class);

		// Invalid destination blocked
		StompHeaderAccessor badDestAccessor = StompHeaderAccessor.create(StompCommand.SUBSCRIBE);
		badDestAccessor.setUser(auth);
		badDestAccessor.setDestination("/topic/admin/secrets");
		Message<byte[]> badDestMessage = MessageBuilder.createMessage(new byte[0], badDestAccessor.getMessageHeaders());

		assertThatThrownBy(() -> interceptor.preSend(badDestMessage, dummyChannel))
				.isInstanceOf(AccessDeniedException.class);
	}

	@Test
	void sendValidatesWorkspaceMembership() {
		String workspaceId = new ObjectId().toHexString();
		User user = new User("outsider", "outsider@example.com", "hash", Instant.now(), Instant.now(), true);
		user.setId("user-999");
		UserPrincipal principal = new UserPrincipal(user);
		UsernamePasswordAuthenticationToken auth = new UsernamePasswordAuthenticationToken(
				principal, null, List.of());

		when(authorizationService.requireWorkspaceMember(workspaceId, "user-999"))
				.thenThrow(new AccessDeniedException("Denied"));

		StompHeaderAccessor accessor = StompHeaderAccessor.create(StompCommand.SEND);
		accessor.setUser(auth);
		accessor.setDestination("/app/workspaces/" + workspaceId + "/sync");
		Message<byte[]> message = MessageBuilder.createMessage(new byte[0], accessor.getMessageHeaders());

		assertThatThrownBy(() -> interceptor.preSend(message, dummyChannel))
				.isInstanceOf(AccessDeniedException.class);

		String fileId = new ObjectId().toHexString();
		StompHeaderAccessor crdtSendAccessor = StompHeaderAccessor.create(StompCommand.SEND);
		crdtSendAccessor.setUser(auth);
		crdtSendAccessor.setDestination("/app/workspaces/" + workspaceId + "/crdt/" + fileId + "/update");
		Message<byte[]> crdtSendMsg = MessageBuilder.createMessage(new byte[0], crdtSendAccessor.getMessageHeaders());

		assertThatThrownBy(() -> interceptor.preSend(crdtSendMsg, dummyChannel))
				.isInstanceOf(AccessDeniedException.class);
	}
}
