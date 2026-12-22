package com.syncengine.controller;

import com.syncengine.collaboration.metrics.SyncPerformanceMetrics;
import com.syncengine.constants.ApiConstants;
import com.syncengine.dto.response.ApiResponse;
import com.syncengine.dto.response.DistributedSystemStatusResponse;
import com.syncengine.dto.response.SystemStatusResponse;
import com.syncengine.service.SystemService;
import com.syncengine.util.DateTimeUtil;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping(ApiConstants.SYSTEM_BASE_PATH)
public class SystemController {

	private final SystemService systemService;
	private final DateTimeUtil dateTimeUtil;

	public SystemController(SystemService systemService, DateTimeUtil dateTimeUtil) {
		this.systemService = systemService;
		this.dateTimeUtil = dateTimeUtil;
	}

	@GetMapping("/status")
	public ResponseEntity<ApiResponse<SystemStatusResponse>> getSystemStatus() {
		SystemStatusResponse status = systemService.getSystemStatus();
		return ResponseEntity.ok(
				ApiResponse.success(ApiConstants.SYSTEM_STATUS_MESSAGE, status, dateTimeUtil.nowUtc()));
	}

	@GetMapping("/distributed-status")
	public ResponseEntity<ApiResponse<DistributedSystemStatusResponse>> getDistributedStatus() {
		DistributedSystemStatusResponse distributed = systemService.getDistributedStatus();
		return ResponseEntity.ok(
				ApiResponse.success("Distributed status retrieved", distributed, dateTimeUtil.nowUtc()));
	}

	@GetMapping("/sync-metrics")
	public ResponseEntity<ApiResponse<SyncPerformanceMetrics.Snapshot>> getSyncMetrics() {
		SyncPerformanceMetrics.Snapshot metrics = systemService.getSyncMetrics();
		return ResponseEntity.ok(
				ApiResponse.success("Sync performance metrics retrieved", metrics, dateTimeUtil.nowUtc()));
	}
}
