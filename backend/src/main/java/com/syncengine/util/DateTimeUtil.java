package com.syncengine.util;

import java.time.Clock;
import java.time.Instant;
import org.springframework.stereotype.Component;

@Component
public class DateTimeUtil {

	private final Clock clock;

	public DateTimeUtil(Clock clock) {
		this.clock = clock;
	}

	public Instant nowUtc() {
		return Instant.now(clock);
	}
}
