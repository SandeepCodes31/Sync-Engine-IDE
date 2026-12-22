package com.syncengine.security;

import com.syncengine.service.WorkspaceAuthorizationService;
import java.security.Principal;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.ChannelInterceptor;
import org.springframework.messaging.support.MessageHeaderAccessor;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.stereotype.Component;

@Component
public class StompAuthChannelInterceptor implements ChannelInterceptor {

	private static final Logger log = LoggerFactory.getLogger(StompAuthChannelInterceptor.class);
	private static final String BEARER_PREFIX = "Bearer ";
	private static final String USER_CONTROL_DESTINATION = "/user/queue/ws";
	private static final String USER_EXECUTION_DESTINATION = "/user/queue/executions";
	private static final String PROTOCOL_APP_DESTINATION = "/app/ws";
	private static final Pattern EXECUTION_STDIN_APP_PATTERN = Pattern.compile(
			"^/app/executions/([a-fA-F0-9]{32})/stdin$");
	private static final int MAX_SUBSCRIPTIONS_PER_SESSION = 32;
	private static final Pattern TOPIC_PATTERN = Pattern.compile(
			"^/topic/(?:workspaces|rooms)/([a-fA-F0-9]{24})(?:/(?:sync|presence|events|docs/[a-fA-F0-9]{24}))?$");
	private static final Pattern APP_PATTERN = Pattern.compile(
			"^/app/workspaces/([a-fA-F0-9]{24})/(?:sync|presence/join|presence/leave|crdt/[a-fA-F0-9]{24}/(?:join|update|sync-response|snapshot|awareness))$");

	private final JwtService jwtService;
	private final UserDetailsServiceImpl userDetailsService;
	private final WorkspaceAuthorizationService workspaceAuthorizationService;
	private final ConcurrentHashMap<String, Set<String>> subscriptionsBySession = new ConcurrentHashMap<>();

	public StompAuthChannelInterceptor(
			JwtService jwtService,
			UserDetailsServiceImpl userDetailsService,
			WorkspaceAuthorizationService workspaceAuthorizationService) {
		this.jwtService = jwtService;
		this.userDetailsService = userDetailsService;
		this.workspaceAuthorizationService = workspaceAuthorizationService;
	}

	@Override
	public Message<?> preSend(Message<?> message, MessageChannel channel) {
		StompHeaderAccessor accessor =
				MessageHeaderAccessor.getAccessor(message, StompHeaderAccessor.class);
		if (accessor == null || accessor.getCommand() == null) {
			return message;
		}

		StompCommand command = accessor.getCommand();
		if (StompCommand.CONNECT.equals(command)) {
			authenticateConnect(accessor);
		} else if (StompCommand.SUBSCRIBE.equals(command)) {
			authorizeWorkspaceDestination(accessor, TOPIC_PATTERN);
			trackSubscription(accessor);
		} else if (StompCommand.UNSUBSCRIBE.equals(command)) {
			removeSubscription(accessor);
		} else if (StompCommand.DISCONNECT.equals(command)) {
			clearSessionSubscriptions(accessor);
		} else if (StompCommand.SEND.equals(command)) {
			authorizeWorkspaceDestination(accessor, APP_PATTERN);
		}

		return message;
	}

	private void authenticateConnect(StompHeaderAccessor accessor) {
		String header = accessor.getFirstNativeHeader("Authorization");
		if (header == null) {
			header = accessor.getFirstNativeHeader("authorization");
		}
		if (header == null || !header.startsWith(BEARER_PREFIX)) {
			log.warn("Rejected WebSocket CONNECT due to missing Bearer token");
			throw new AccessDeniedException("Missing Bearer token for WebSocket connection");
		}

		String token = header.substring(BEARER_PREFIX.length()).trim();
		if (token.isEmpty() || !jwtService.isTokenValid(token)) {
			log.warn("Rejected WebSocket CONNECT due to invalid or expired JWT");
			throw new AccessDeniedException("Invalid or expired WebSocket JWT token");
		}

		UserPrincipal principal;
		try {
			String userId = jwtService.extractUserId(token);
			principal = userDetailsService.loadUserById(userId);
		} catch (UsernameNotFoundException ex) {
			throw new AccessDeniedException("Authenticated user no longer exists");
		}

		if (!principal.isEnabled()) {
			throw new AccessDeniedException("User account is disabled");
		}
		if (jwtService.extractTokenVersion(token) != principal.getTokenVersion()) {
			throw new AccessDeniedException("Session token has been revoked");
		}

		Authentication authentication = new UsernamePasswordAuthenticationToken(
				principal, null, principal.getAuthorities());
		accessor.setUser(authentication);
	}

	private void authorizeWorkspaceDestination(StompHeaderAccessor accessor, Pattern allowedPattern) {
		UserPrincipal principal = extractPrincipal(accessor.getUser());
		String destination = accessor.getDestination();
		if (destination == null) {
			throw new AccessDeniedException("STOMP destination is required");
		}
		if (StompCommand.SUBSCRIBE.equals(accessor.getCommand())
				&& (USER_CONTROL_DESTINATION.equals(destination)
						|| USER_EXECUTION_DESTINATION.equals(destination))) {
			return;
		}
		if (StompCommand.SEND.equals(accessor.getCommand())
				&& (PROTOCOL_APP_DESTINATION.equals(destination)
						|| EXECUTION_STDIN_APP_PATTERN.matcher(destination).matches())) {
			return;
		}
		Matcher matcher = allowedPattern.matcher(destination);
		if (!matcher.matches()) {
			log.warn("Rejected STOMP {} to disallowed destination={} user={}",
					accessor.getCommand(), destination, principal.getId());
			throw new AccessDeniedException("Destination is not permitted: " + destination);
		}
		String workspaceId = matcher.group(1);
		workspaceAuthorizationService.requireWorkspaceMember(workspaceId, principal.getId());
	}

	private void trackSubscription(StompHeaderAccessor accessor) {
		String sessionId = accessor.getSessionId();
		if (sessionId == null || sessionId.isBlank()) {
			return;
		}
		if (subscriptionsBySession.size() > 10_000) {
			subscriptionsBySession.clear();
		}
		String subKey = accessor.getSubscriptionId() != null
				? accessor.getSubscriptionId()
				: String.valueOf(accessor.getDestination());
		Set<String> subs = subscriptionsBySession.computeIfAbsent(
				sessionId, ignored -> ConcurrentHashMap.newKeySet());
		synchronized (subs) {
			if (!subs.contains(subKey) && subs.size() >= MAX_SUBSCRIPTIONS_PER_SESSION) {
				log.warn("Rejected STOMP SUBSCRIBE exceeding max subscriptions session={}", sessionId);
				throw new AccessDeniedException("Maximum STOMP subscriptions per session exceeded");
			}
			subs.add(subKey);
		}
	}

	private void removeSubscription(StompHeaderAccessor accessor) {
		String sessionId = accessor.getSessionId();
		String subId = accessor.getSubscriptionId();
		if (sessionId == null || subId == null) {
			return;
		}
		Set<String> subs = subscriptionsBySession.get(sessionId);
		if (subs != null) {
			subs.remove(subId);
		}
	}

	private void clearSessionSubscriptions(StompHeaderAccessor accessor) {
		String sessionId = accessor.getSessionId();
		if (sessionId != null) {
			subscriptionsBySession.remove(sessionId);
		}
	}

	public static UserPrincipal extractPrincipal(Principal user) {
		if (user instanceof Authentication auth && auth.getPrincipal() instanceof UserPrincipal principal) {
			return principal;
		}
		throw new AccessDeniedException("WebSocket session is not authenticated");
	}
}
