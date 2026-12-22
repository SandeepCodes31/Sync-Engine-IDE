package com.syncengine.health;

import org.springframework.boot.availability.ApplicationAvailability;
import org.springframework.boot.availability.LivenessState;
import org.springframework.boot.availability.ReadinessState;
import org.springframework.stereotype.Service;

@Service
public class SystemHealthService {

	private final ApplicationAvailability applicationAvailability;

	public SystemHealthService(ApplicationAvailability applicationAvailability) {
		this.applicationAvailability = applicationAvailability;
	}

	public String getHealthStatus() {
		boolean live = applicationAvailability.getLivenessState() == LivenessState.CORRECT;
		boolean ready = applicationAvailability.getReadinessState() == ReadinessState.ACCEPTING_TRAFFIC;
		return (live && ready) ? "UP" : "DOWN";
	}
}
