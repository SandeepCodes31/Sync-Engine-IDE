package com.syncengine.execution.controller;

import com.syncengine.constants.ApiConstants;
import com.syncengine.dto.response.ApiResponse;
import com.syncengine.execution.dto.ExecutionCapabilitiesResponse;
import com.syncengine.execution.dto.ExecutionHistoryItemResponse;
import com.syncengine.execution.dto.ExecutionResponse;
import com.syncengine.execution.dto.ExecutionStatusResponse;
import com.syncengine.execution.dto.ExecutionStdinRequest;
import com.syncengine.execution.dto.SubmitExecutionRequest;
import com.syncengine.execution.service.CodeExecutionService;
import com.syncengine.security.SecurityUtils;
import com.syncengine.security.StompAuthChannelInterceptor;
import com.syncengine.security.UserPrincipal;
import com.syncengine.util.DateTimeUtil;
import jakarta.validation.Valid;
import java.security.Principal;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.messaging.handler.annotation.DestinationVariable;
import org.springframework.messaging.handler.annotation.MessageMapping;
import org.springframework.messaging.handler.annotation.Payload;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * REST and STOMP endpoints for sandboxed code execution, runtime capability inspection,
 * interactive STDIN forwarding, workspace execution history, status polling, and owner-scoped cancellation.
 */
@RestController
@RequestMapping(ApiConstants.EXECUTIONS_BASE_PATH)
public class CodeExecutionController {

	private final CodeExecutionService executionService;
	private final DateTimeUtil dateTimeUtil;

	public CodeExecutionController(
			CodeExecutionService executionService,
			DateTimeUtil dateTimeUtil) {
		this.executionService = executionService;
		this.dateTimeUtil = dateTimeUtil;
	}

	@GetMapping("/capabilities")
	public ResponseEntity<ApiResponse<ExecutionCapabilitiesResponse>> getCapabilities(
			@RequestParam(defaultValue = "false") boolean refresh) {
		SecurityUtils.getCurrentUserId();
		ExecutionCapabilitiesResponse capabilities = executionService.getCapabilities(refresh);
		return ResponseEntity.ok(ApiResponse.success(
				"Execution capabilities retrieved successfully",
				capabilities,
				dateTimeUtil.nowUtc()));
	}

	@GetMapping("/history")
	public ResponseEntity<ApiResponse<List<ExecutionHistoryItemResponse>>> getHistory(
			@RequestParam String workspaceId) {
		List<ExecutionHistoryItemResponse> history = executionService.listWorkspaceExecutionHistory(
				workspaceId, SecurityUtils.getCurrentUserId());
		return ResponseEntity.ok(ApiResponse.success(
				"Execution history retrieved successfully",
				history,
				dateTimeUtil.nowUtc()));
	}

	@PostMapping
	public ResponseEntity<ApiResponse<ExecutionResponse>> submitExecution(
			@Valid @RequestBody SubmitExecutionRequest request) {
		UserPrincipal principal = SecurityUtils.getCurrentPrincipal();
		ExecutionResponse submitted = executionService.submitExecution(
				request,
				principal.getId(),
				principal.getUsername(),
				principal.getDisplayUsername());
		return ResponseEntity.status(HttpStatus.ACCEPTED).body(ApiResponse.success(
				"Code execution queued successfully",
				submitted,
				dateTimeUtil.nowUtc()));
	}

	@GetMapping("/{executionId}")
	public ResponseEntity<ApiResponse<ExecutionResponse>> getExecution(
			@PathVariable String executionId) {
		ExecutionResponse result = executionService.getExecution(
				executionId, SecurityUtils.getCurrentUserId());
		return ResponseEntity.ok(ApiResponse.success(
				"Execution result retrieved successfully",
				result,
				dateTimeUtil.nowUtc()));
	}

	@GetMapping("/{executionId}/status")
	public ResponseEntity<ApiResponse<ExecutionStatusResponse>> getExecutionStatus(
			@PathVariable String executionId) {
		ExecutionStatusResponse status = executionService.getExecutionStatus(
				executionId, SecurityUtils.getCurrentUserId());
		return ResponseEntity.ok(ApiResponse.success(
				"Execution status retrieved successfully",
				status,
				dateTimeUtil.nowUtc()));
	}

	@PostMapping("/{executionId}/stdin")
	public ResponseEntity<ApiResponse<Map<String, Boolean>>> sendStdin(
			@PathVariable String executionId,
			@Valid @RequestBody ExecutionStdinRequest request) {
		boolean accepted = executionService.sendInteractiveStdin(
				executionId,
				SecurityUtils.getCurrentUserId(),
				request.input(),
				request.eof());
		return ResponseEntity.ok(ApiResponse.success(
				accepted ? "Standard input forwarded" : "Execution is no longer accepting input",
				Map.of("accepted", accepted),
				dateTimeUtil.nowUtc()));
	}

	@PostMapping("/{executionId}/cancel")
	public ResponseEntity<ApiResponse<ExecutionResponse>> cancelExecution(
			@PathVariable String executionId) {
		ExecutionResponse cancelled = executionService.cancelExecution(
				executionId, SecurityUtils.getCurrentUserId());
		return ResponseEntity.ok(ApiResponse.success(
				"Execution cancellation processed",
				cancelled,
				dateTimeUtil.nowUtc()));
	}

	@MessageMapping("/executions/{executionId}/stdin")
	public void handleStompStdin(
			@DestinationVariable String executionId,
			@Payload(required = false) ExecutionStdinRequest request,
			Principal principalUser) {
		UserPrincipal principal = StompAuthChannelInterceptor.extractPrincipal(principalUser);
		String input = request != null ? request.input() : "";
		boolean eof = request != null && request.eof();
		executionService.sendInteractiveStdin(executionId, principal.getId(), input, eof);
	}
}
