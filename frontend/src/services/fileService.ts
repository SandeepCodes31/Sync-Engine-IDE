import type { ApiResponse } from '../types/api'
import type {
  CreateFilePayload,
  CreateFolderPayload,
  ImportFilesPayload,
  ImportFilesResponse,
  MaterializeFileContentPayload,
  MoveItemPayload,
  RenameItemPayload,
  SaveFileContentPayload,
  WorkspaceFileItem,
  WorkspaceFileTreeNode,
} from '../types/editor'
import { apiRequest } from './apiClient'

export const fileService = {
  async getFileTree(workspaceId: string): Promise<WorkspaceFileTreeNode[]> {
    const result = await apiRequest<ApiResponse<WorkspaceFileTreeNode[]>>(
      `/workspaces/${encodeURIComponent(workspaceId)}/files`,
      {
        method: 'GET',
        authenticated: true,
      },
    )
    return result.data
  },

  async createFile(
    workspaceId: string,
    payload: CreateFilePayload,
  ): Promise<WorkspaceFileItem> {
    const result = await apiRequest<ApiResponse<WorkspaceFileItem>>(
      `/workspaces/${encodeURIComponent(workspaceId)}/files`,
      {
        method: 'POST',
        body: JSON.stringify(payload),
        authenticated: true,
      },
    )
    return result.data
  },

  async createFolder(
    workspaceId: string,
    payload: CreateFolderPayload,
  ): Promise<WorkspaceFileItem> {
    const result = await apiRequest<ApiResponse<WorkspaceFileItem>>(
      `/workspaces/${encodeURIComponent(workspaceId)}/folders`,
      {
        method: 'POST',
        body: JSON.stringify(payload),
        authenticated: true,
      },
    )
    return result.data
  },

  async getFile(
    workspaceId: string,
    fileId: string,
  ): Promise<WorkspaceFileItem> {
    const result = await apiRequest<ApiResponse<WorkspaceFileItem>>(
      `/workspaces/${encodeURIComponent(workspaceId)}/files/${encodeURIComponent(fileId)}`,
      {
        method: 'GET',
        authenticated: true,
      },
    )
    return result.data
  },

  async saveFileContent(
    workspaceId: string,
    fileId: string,
    payload: SaveFileContentPayload,
  ): Promise<WorkspaceFileItem> {
    const result = await apiRequest<ApiResponse<WorkspaceFileItem>>(
      `/workspaces/${encodeURIComponent(workspaceId)}/files/${encodeURIComponent(fileId)}/content`,
      {
        method: 'PUT',
        body: JSON.stringify(payload),
        authenticated: true,
      },
    )
    return result.data
  },

  async materializeFileContent(
    workspaceId: string,
    fileId: string,
    payload: MaterializeFileContentPayload,
  ): Promise<WorkspaceFileItem> {
    const result = await apiRequest<ApiResponse<WorkspaceFileItem>>(
      `/workspaces/${encodeURIComponent(workspaceId)}/files/${encodeURIComponent(fileId)}/materialize`,
      {
        method: 'PUT',
        body: JSON.stringify(payload),
        authenticated: true,
      },
    )
    return result.data
  },

  async renameItem(
    workspaceId: string,
    itemId: string,
    payload: RenameItemPayload,
  ): Promise<WorkspaceFileItem> {
    const result = await apiRequest<ApiResponse<WorkspaceFileItem>>(
      `/workspaces/${encodeURIComponent(workspaceId)}/files/${encodeURIComponent(itemId)}`,
      {
        method: 'PATCH',
        body: JSON.stringify(payload),
        authenticated: true,
      },
    )
    return result.data
  },

  async deleteItem(workspaceId: string, itemId: string): Promise<void> {
    await apiRequest<ApiResponse<null>>(
      `/workspaces/${encodeURIComponent(workspaceId)}/files/${encodeURIComponent(itemId)}`,
      {
        method: 'DELETE',
        authenticated: true,
      },
    )
  },

  async moveItem(
    workspaceId: string,
    itemId: string,
    payload: MoveItemPayload,
  ): Promise<WorkspaceFileItem> {
    const result = await apiRequest<ApiResponse<WorkspaceFileItem>>(
      `/workspaces/${encodeURIComponent(workspaceId)}/files/${encodeURIComponent(itemId)}/move`,
      {
        method: 'PATCH',
        body: JSON.stringify(payload),
        authenticated: true,
      },
    )
    return result.data
  },

  async duplicateItem(
    workspaceId: string,
    itemId: string,
  ): Promise<WorkspaceFileItem> {
    const result = await apiRequest<ApiResponse<WorkspaceFileItem>>(
      `/workspaces/${encodeURIComponent(workspaceId)}/files/${encodeURIComponent(itemId)}/duplicate`,
      {
        method: 'POST',
        authenticated: true,
      },
    )
    return result.data
  },

  async importFiles(
    workspaceId: string,
    payload: ImportFilesPayload,
  ): Promise<ImportFilesResponse> {
    const result = await apiRequest<ApiResponse<ImportFilesResponse>>(
      `/workspaces/${encodeURIComponent(workspaceId)}/files/import`,
      {
        method: 'POST',
        body: JSON.stringify(payload),
        authenticated: true,
      },
    )
    return result.data
  },
}
