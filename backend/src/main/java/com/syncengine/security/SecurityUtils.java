package com.syncengine.security;

import com.syncengine.exception.InvalidCredentialsException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;

public final class SecurityUtils {

	private SecurityUtils() {
		throw new UnsupportedOperationException("Utility class cannot be instantiated");
	}

	public static UserPrincipal getCurrentPrincipal() {
		Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
		if (authentication == null || !(authentication.getPrincipal() instanceof UserPrincipal principal)) {
			throw new InvalidCredentialsException("Authentication is required");
		}
		return principal;
	}

	public static String getCurrentUserId() {
		return getCurrentPrincipal().getId();
	}
}
