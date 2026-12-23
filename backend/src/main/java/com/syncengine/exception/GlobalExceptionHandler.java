package com.syncengine.exception;

import com.mongodb.MongoException;
import com.syncengine.chat.exception.ChatRateLimitException;
import com.syncengine.execution.exception.ExecutionProviderException;
import com.syncengine.execution.exception.ExecutionQueueFullException;
import com.syncengine.execution.exception.ExecutionUnavailableException;
import com.syncengine.util.DateTimeUtil;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.ConstraintViolationException;
import java.util.LinkedHashMap;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.DisabledException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.MultipartException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

@RestControllerAdvice
public class GlobalExceptionHandler {

	private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

	private final DateTimeUtil dateTimeUtil;

	public GlobalExceptionHandler(DateTimeUtil dateTimeUtil) {
		this.dateTimeUtil = dateTimeUtil;
	}

	@ExceptionHandler(ResourceNotFoundException.class)
	public ResponseEntity<ErrorResponse> handleResourceNotFound(
			ResourceNotFoundException ex, HttpServletRequest request) {
		log.warn("Resource not found at {}: {}", request.getRequestURI(), ex.getMessage());
		return buildErrorResponse(HttpStatus.NOT_FOUND, ex.getMessage(), request, null);
	}

	@ExceptionHandler(DuplicateResourceException.class)
	public ResponseEntity<ErrorResponse> handleDuplicateResource(
			DuplicateResourceException ex, HttpServletRequest request) {
		log.warn("Conflict at {}: {}", request.getRequestURI(), ex.getMessage());
		return buildErrorResponse(HttpStatus.CONFLICT, ex.getMessage(), request, null);
	}

	@ExceptionHandler(RevisionConflictException.class)
	public ResponseEntity<ErrorResponse> handleRevisionConflict(
			RevisionConflictException ex, HttpServletRequest request) {
		log.warn("Revision conflict at {}: {}", request.getRequestURI(), ex.getMessage());
		return buildErrorResponse(HttpStatus.CONFLICT, ex.getMessage(), request, null);
	}

	@ExceptionHandler(DuplicateKeyException.class)
	public ResponseEntity<ErrorResponse> handleDuplicateKey(
			DuplicateKeyException ex, HttpServletRequest request) {
		log.warn("Database unique constraint conflict at {}", request.getRequestURI());
		return buildErrorResponse(
				HttpStatus.CONFLICT,
				"A user with that username or email already exists",
				request,
				null);
	}

	@ExceptionHandler({DataAccessException.class, MongoException.class})
	public ResponseEntity<ErrorResponse> handleDatabaseUnavailable(
			Exception ex, HttpServletRequest request) {
		log.error("Database operation failed at {}: {}", request.getRequestURI(), ex.getMessage());
		return buildErrorResponse(
				HttpStatus.SERVICE_UNAVAILABLE,
				"Database service is temporarily unavailable. Please try again later.",
				request,
				null);
	}

	@ExceptionHandler({
		InvalidCredentialsException.class,
		BadCredentialsException.class,
		DisabledException.class,
		AuthenticationException.class
	})
	public ResponseEntity<ErrorResponse> handleAuthenticationFailure(
			Exception ex, HttpServletRequest request) {
		log.warn("Authentication failed at {}", request.getRequestURI());
		String message = ex instanceof InvalidCredentialsException
				? ex.getMessage()
				: "Invalid email or password";
		return buildErrorResponse(HttpStatus.UNAUTHORIZED, message, request, null);
	}

	@ExceptionHandler(InvalidTokenException.class)
	public ResponseEntity<ErrorResponse> handleInvalidToken(
			InvalidTokenException ex, HttpServletRequest request) {
		log.warn("Token validation failed at {}: {}", request.getRequestURI(), ex.getMessage());
		return buildErrorResponse(HttpStatus.UNAUTHORIZED, ex.getMessage(), request, null);
	}

	@ExceptionHandler(IllegalArgumentException.class)
	public ResponseEntity<ErrorResponse> handleIllegalArgument(
			IllegalArgumentException ex, HttpServletRequest request) {
		log.warn("Invalid request argument at {}: {}", request.getRequestURI(), ex.getMessage());
		return buildErrorResponse(HttpStatus.BAD_REQUEST, ex.getMessage(), request, null);
	}

	@ExceptionHandler(AccessDeniedException.class)
	public ResponseEntity<ErrorResponse> handleAccessDenied(
			AccessDeniedException ex, HttpServletRequest request) {
		log.warn("Access denied at {}: {}", request.getRequestURI(), ex.getMessage());
		String message = (ex.getMessage() != null && !ex.getMessage().isBlank())
				? ex.getMessage()
				: "Access denied";
		return buildErrorResponse(HttpStatus.FORBIDDEN, message, request, null);
	}

	@ExceptionHandler(MethodArgumentNotValidException.class)
	public ResponseEntity<ErrorResponse> handleMethodArgumentNotValid(
			MethodArgumentNotValidException ex, HttpServletRequest request) {
		Map<String, String> fieldErrors = new LinkedHashMap<>();
		for (FieldError error : ex.getBindingResult().getFieldErrors()) {
			fieldErrors.putIfAbsent(error.getField(), error.getDefaultMessage());
		}
		log.warn("Validation failed at {} ({} field error(s))", request.getRequestURI(), fieldErrors.size());
		return buildErrorResponse(HttpStatus.BAD_REQUEST, "Validation failed", request, fieldErrors);
	}

	@ExceptionHandler(ConstraintViolationException.class)
	public ResponseEntity<ErrorResponse> handleConstraintViolation(
			ConstraintViolationException ex, HttpServletRequest request) {
		Map<String, String> violations = new LinkedHashMap<>();
		ex.getConstraintViolations().forEach(violation ->
				violations.putIfAbsent(violation.getPropertyPath().toString(), violation.getMessage()));
		log.warn("Constraint violation at {} ({} violation(s))", request.getRequestURI(), violations.size());
		return buildErrorResponse(HttpStatus.BAD_REQUEST, "Constraint violation", request, violations);
	}

	@ExceptionHandler(HttpMessageNotReadableException.class)
	public ResponseEntity<ErrorResponse> handleUnreadableMessage(
			HttpMessageNotReadableException ex, HttpServletRequest request) {
		log.warn("Malformed request body at {}", request.getRequestURI());
		return buildErrorResponse(HttpStatus.BAD_REQUEST, "Malformed JSON request body", request, null);
	}

	@ExceptionHandler(MethodArgumentTypeMismatchException.class)
	public ResponseEntity<ErrorResponse> handleTypeMismatch(
			MethodArgumentTypeMismatchException ex, HttpServletRequest request) {
		String message = "Invalid parameter type for '" + ex.getName() + "'";
		log.warn("Parameter type mismatch at {}: {}", request.getRequestURI(), message);
		return buildErrorResponse(HttpStatus.BAD_REQUEST, message, request, null);
	}

	@ExceptionHandler(MaxUploadSizeExceededException.class)
	public ResponseEntity<ErrorResponse> handleMaxUploadSize(
			MaxUploadSizeExceededException ex, HttpServletRequest request) {
		log.warn("Upload exceeded max file size at {}", request.getRequestURI());
		return buildErrorResponse(
				HttpStatus.BAD_REQUEST,
				"Profile photo must not exceed 2 MB",
				request,
				null);
	}

	@ExceptionHandler(MultipartException.class)
	public ResponseEntity<ErrorResponse> handleMultipartException(
			MultipartException ex, HttpServletRequest request) {
		log.warn("Malformed multipart request at {}: {}", request.getRequestURI(), ex.getMessage());
		return buildErrorResponse(
				HttpStatus.BAD_REQUEST,
				"Invalid image upload request",
				request,
				null);
	}

	@ExceptionHandler(NoResourceFoundException.class)
	public ResponseEntity<ErrorResponse> handleNoResourceFound(
			NoResourceFoundException ex, HttpServletRequest request) {
		log.warn("Endpoint not found: {}", request.getRequestURI());
		return buildErrorResponse(HttpStatus.NOT_FOUND, "Requested endpoint was not found", request, null);
	}

	@ExceptionHandler(ExecutionUnavailableException.class)
	public ResponseEntity<ErrorResponse> handleExecutionUnavailable(
			ExecutionUnavailableException ex, HttpServletRequest request) {
		log.warn("Execution provider unavailable at {}: {}", request.getRequestURI(), ex.getMessage());
		return buildErrorResponse(HttpStatus.SERVICE_UNAVAILABLE, ex.getMessage(), request, null);
	}

	@ExceptionHandler(ExecutionProviderException.class)
	public ResponseEntity<ErrorResponse> handleExecutionProviderError(
			ExecutionProviderException ex, HttpServletRequest request) {
		log.warn("Execution provider error at {}: {}", request.getRequestURI(), ex.getMessage());
		return buildErrorResponse(ex.suggestedStatus(), ex.getMessage(), request, null);
	}

	@ExceptionHandler(ExecutionQueueFullException.class)
	public ResponseEntity<ErrorResponse> handleExecutionQueueFull(
			ExecutionQueueFullException ex, HttpServletRequest request) {
		log.warn("Execution capacity limit hit at {}: {}", request.getRequestURI(), ex.getMessage());
		return buildErrorResponse(HttpStatus.TOO_MANY_REQUESTS, ex.getMessage(), request, null);
	}

	@ExceptionHandler(ChatRateLimitException.class)
	public ResponseEntity<ErrorResponse> handleChatRateLimit(
			ChatRateLimitException ex, HttpServletRequest request) {
		log.warn("Chat rate limit hit at {}: {}", request.getRequestURI(), ex.getMessage());
		return buildErrorResponse(HttpStatus.TOO_MANY_REQUESTS, ex.getMessage(), request, null);
	}

	@ExceptionHandler(RateLimitExceededException.class)
	public ResponseEntity<ErrorResponse> handleRateLimitExceeded(
			RateLimitExceededException ex, HttpServletRequest request) {
		log.warn("Security rate limit hit at {}: {}", request.getRequestURI(), ex.getMessage());
		return buildErrorResponse(HttpStatus.TOO_MANY_REQUESTS, ex.getMessage(), request, null);
	}

	@ExceptionHandler(Exception.class)
	public ResponseEntity<ErrorResponse> handleUnexpectedException(
			Exception ex, HttpServletRequest request) {
		log.error("Unexpected error handling request {}", request.getRequestURI(), ex);
		return buildErrorResponse(
				HttpStatus.INTERNAL_SERVER_ERROR,
				"An unexpected internal error occurred",
				request,
				null);
	}

	private ResponseEntity<ErrorResponse> buildErrorResponse(
			HttpStatus status,
			String message,
			HttpServletRequest request,
			Map<String, String> validationErrors) {
		ErrorResponse body = ErrorResponse.of(
				status,
				message,
				request.getRequestURI(),
				validationErrors,
				dateTimeUtil.nowUtc());
		return ResponseEntity.status(status).body(body);
	}
}
