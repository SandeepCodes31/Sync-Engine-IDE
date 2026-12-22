package com.syncengine.constants;

public final class ApiConstants {

	public static final String API_V1_BASE = "/api/v1";
	public static final String SYSTEM_BASE_PATH = API_V1_BASE + "/system";
	public static final String AUTH_BASE_PATH = API_V1_BASE + "/auth";
	public static final String WORKSPACES_BASE_PATH = API_V1_BASE + "/workspaces";
	public static final String EXECUTIONS_BASE_PATH = API_V1_BASE + "/executions";

	public static final String SYSTEM_STATUS_MESSAGE = "System status retrieved successfully";
	public static final String REGISTER_SUCCESS_MESSAGE = "User registered successfully";
	public static final String LOGIN_SUCCESS_MESSAGE = "Login successful";
	public static final String REFRESH_SUCCESS_MESSAGE = "Access token refreshed successfully";
	public static final String LOGOUT_SUCCESS_MESSAGE = "Logged out successfully";
	public static final String CURRENT_USER_SUCCESS_MESSAGE = "Current user retrieved successfully";

	public static final String WORKSPACE_CREATED_MESSAGE = "Workspace created successfully";
	public static final String WORKSPACES_RETRIEVED_MESSAGE = "Workspaces retrieved successfully";
	public static final String WORKSPACE_RETRIEVED_MESSAGE = "Workspace retrieved successfully";
	public static final String WORKSPACE_UPDATED_MESSAGE = "Workspace updated successfully";
	public static final String WORKSPACE_DELETED_MESSAGE = "Workspace deleted successfully";
	public static final String MEMBER_ADDED_MESSAGE = "Workspace member added successfully";
	public static final String MEMBERS_RETRIEVED_MESSAGE = "Workspace members retrieved successfully";
	public static final String MEMBER_REMOVED_MESSAGE = "Workspace member removed successfully";
	public static final String MEMBER_ROLE_UPDATED_MESSAGE = "Member role updated successfully";
	public static final String WORKSPACE_LEFT_MESSAGE = "Left workspace successfully";

	public static final String WORKSPACE_FILES_RETRIEVED_MESSAGE = "Workspace files retrieved successfully";
	public static final String FILE_CREATED_MESSAGE = "File created successfully";
	public static final String FOLDER_CREATED_MESSAGE = "Folder created successfully";
	public static final String FILE_RETRIEVED_MESSAGE = "File retrieved successfully";
	public static final String FILE_SAVED_MESSAGE = "File content saved successfully";
	public static final String FILE_RENAMED_MESSAGE = "Item renamed successfully";
	public static final String FILE_DELETED_MESSAGE = "Item deleted successfully";

	private ApiConstants() {
		throw new UnsupportedOperationException("Constants class cannot be instantiated");
	}
}
