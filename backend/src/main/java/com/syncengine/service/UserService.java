package com.syncengine.service;

import com.syncengine.dto.request.RegisterRequest;
import com.syncengine.dto.response.UserResponse;
import com.syncengine.dto.response.UserSearchResultResponse;
import com.syncengine.exception.DuplicateResourceException;
import com.syncengine.exception.ResourceNotFoundException;
import com.syncengine.model.User;
import com.syncengine.model.Workspace;
import com.syncengine.repository.UserRepository;
import com.syncengine.repository.WorkspaceRepository;
import com.syncengine.sharing.model.WorkspaceInvitationStatus;
import com.syncengine.sharing.repository.WorkspaceInvitationRepository;
import com.syncengine.settings.service.UserPreferencesService;
import com.syncengine.util.DateTimeUtil;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.domain.PageRequest;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

@Service
public class UserService {

	private final UserRepository userRepository;
	private final PasswordEncoder passwordEncoder;
	private final DateTimeUtil dateTimeUtil;
	private ObjectProvider<WorkspaceRepository> workspaceRepositoryProvider;
	private ObjectProvider<WorkspaceInvitationRepository> invitationRepositoryProvider;
	private ObjectProvider<UserPreferencesService> preferencesServiceProvider;

	public UserService(
			UserRepository userRepository,
			PasswordEncoder passwordEncoder,
			DateTimeUtil dateTimeUtil) {
		this.userRepository = userRepository;
		this.passwordEncoder = passwordEncoder;
		this.dateTimeUtil = dateTimeUtil;
	}

	@Autowired(required = false)
	public void setWorkspaceRepositoryProvider(ObjectProvider<WorkspaceRepository> provider) {
		this.workspaceRepositoryProvider = provider;
	}

	@Autowired(required = false)
	public void setInvitationRepositoryProvider(ObjectProvider<WorkspaceInvitationRepository> provider) {
		this.invitationRepositoryProvider = provider;
	}

	@Autowired(required = false)
	public void setPreferencesServiceProvider(ObjectProvider<UserPreferencesService> provider) {
		this.preferencesServiceProvider = provider;
	}

	public User getActiveUserByIdentifier(String rawIdentifier) {
		if (rawIdentifier == null || rawIdentifier.isBlank()) {
			return null;
		}
		String trimmed = rawIdentifier.trim();
		if (trimmed.contains("@")) {
			return getActiveUserByEmail(trimmed);
		}
		String normalizedUsername = normalizeUsername(trimmed);
		return userRepository.findByUsername(normalizedUsername)
				.filter(User::isEnabled)
				.orElse(null);
	}

	public List<UserSearchResultResponse> searchUsers(
			String actorUserId,
			String rawQuery,
			String workspaceId,
			int limit) {
		String query = rawQuery == null ? "" : rawQuery.trim();
		if (query.length() < 2 || query.length() > 80) {
			return List.of();
		}
		int safeLimit = Math.min(10, Math.max(1, limit));

		Set<String> memberIds = new HashSet<>();
		Set<String> pendingInviteeIds = new HashSet<>();
		if (workspaceId != null && !workspaceId.isBlank()) {
			WorkspaceRepository wsRepo = workspaceRepositoryProvider != null
					? workspaceRepositoryProvider.getIfAvailable()
					: null;
			if (wsRepo != null) {
				Workspace ws = wsRepo.findById(workspaceId).orElse(null);
				if (ws != null && ws.hasMember(actorUserId)) {
					ws.getMembers().forEach(m -> memberIds.add(m.getUserId()));
					WorkspaceInvitationRepository invRepo = invitationRepositoryProvider != null
							? invitationRepositoryProvider.getIfAvailable()
							: null;
					if (invRepo != null) {
						invRepo.findByWorkspaceIdAndStatusOrderByCreatedAtDesc(
								workspaceId, WorkspaceInvitationStatus.PENDING)
								.forEach(inv -> {
									if (inv.getInviteeUserId() != null) {
										pendingInviteeIds.add(inv.getInviteeUserId());
									}
								});
					}
				}
			}
		}

		List<User> matches = userRepository.searchActiveUsers(
				Pattern.quote(query), PageRequest.of(0, safeLimit));
		UserPreferencesService prefs = preferencesServiceProvider != null
				? preferencesServiceProvider.getIfAvailable()
				: null;
		return matches.stream()
				.filter(u -> !u.getId().equals(actorUserId))
				.map(u -> {
					boolean emailVisible = prefs == null || prefs.isMemberEmailVisible(u.getId());
					return new UserSearchResultResponse(
							u.getId(),
							u.getUsername(),
							emailVisible ? maskEmail(u.getEmail()) : "Hidden",
							initials(u.getUsername()),
							memberIds.contains(u.getId()),
							pendingInviteeIds.contains(u.getId()));
				})
				.toList();
	}

	private static String maskEmail(String email) {
		if (email == null || email.isBlank()) {
			return "";
		}
		int atIdx = email.indexOf('@');
		if (atIdx <= 1) {
			return atIdx < 0 ? "***" : "***" + email.substring(atIdx);
		}
		String local = email.substring(0, atIdx);
		String domain = email.substring(atIdx);
		String prefix = local.substring(0, Math.min(2, local.length()));
		return prefix + "***" + domain;
	}

	private static String initials(String username) {
		if (username == null || username.isBlank()) {
			return "U";
		}
		String trimmed = username.trim();
		return trimmed.substring(0, Math.min(2, trimmed.length())).toUpperCase(Locale.ROOT);
	}

	public User createUser(RegisterRequest request) {
		String normalizedUsername = normalizeUsername(request.username());
		String normalizedEmail = normalizeEmail(request.email());

		if (request.password() != null) {
			String lowerPassword = request.password().trim().toLowerCase(Locale.ROOT);
			if (lowerPassword.equals(normalizedUsername) || lowerPassword.equals(normalizedEmail)) {
				throw new IllegalArgumentException("Password must not match your username or email");
			}
		}

		if (userRepository.existsByUsername(normalizedUsername)) {
			throw new DuplicateResourceException("Username is already taken");
		}
		if (userRepository.existsByEmail(normalizedEmail)) {
			throw new DuplicateResourceException("Email is already registered");
		}

		Instant now = dateTimeUtil.nowUtc();
		String passwordHash = passwordEncoder.encode(request.password());
		User user = new User(normalizedUsername, normalizedEmail, passwordHash, now, now, true);

		try {
			return userRepository.save(user);
		} catch (DuplicateKeyException ex) {
			throw new DuplicateResourceException("Username or email is already registered");
		}
	}

	public User getActiveUserByEmail(String rawEmail) {
		String normalizedEmail = normalizeEmail(rawEmail);
		return userRepository.findByEmail(normalizedEmail)
				.filter(User::isEnabled)
				.orElse(null);
	}

	public User getActiveUserById(String userId) {
		return userRepository.findById(userId)
				.filter(User::isEnabled)
				.orElseThrow(() -> new ResourceNotFoundException("User account was not found"));
	}

	public UserResponse getUserProfile(String userId) {
		return UserResponse.from(getActiveUserById(userId));
	}

	public String normalizeEmail(String email) {
		return email == null ? "" : email.trim().toLowerCase(Locale.ROOT);
	}

	public String normalizeUsername(String username) {
		return username == null ? "" : username.trim().toLowerCase(Locale.ROOT);
	}
}
