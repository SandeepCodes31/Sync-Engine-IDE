package com.syncengine.security;

import com.syncengine.model.User;
import java.util.Collection;
import java.util.List;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.userdetails.UserDetails;

public class UserPrincipal implements UserDetails {

	private final String id;
	private final String username;
	private final String email;
	private final String passwordHash;
	private final boolean enabled;
	private final int tokenVersion;

	public UserPrincipal(User user) {
		this.id = user.getId();
		this.username = user.getUsername();
		this.email = user.getEmail();
		this.passwordHash = user.getPasswordHash();
		this.enabled = user.isEnabled();
		this.tokenVersion = user.getTokenVersion();
	}

	public int getTokenVersion() {
		return tokenVersion;
	}

	public String getId() {
		return id;
	}

	public String getDisplayUsername() {
		return username;
	}

	public String getEmail() {
		return email;
	}

	@Override
	public Collection<? extends GrantedAuthority> getAuthorities() {
		return List.of(new SimpleGrantedAuthority("ROLE_USER"));
	}

	@Override
	public String getPassword() {
		return passwordHash;
	}

	@Override
	public String getUsername() {
		return email;
	}

	@Override
	public boolean isAccountNonExpired() {
		return true;
	}

	@Override
	public boolean isAccountNonLocked() {
		return true;
	}

	@Override
	public boolean isCredentialsNonExpired() {
		return true;
	}

	@Override
	public boolean isEnabled() {
		return enabled;
	}
}
