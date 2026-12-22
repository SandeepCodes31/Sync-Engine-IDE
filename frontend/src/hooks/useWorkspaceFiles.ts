import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { fileService } from '../services/fileService'
import type {
  CreateFilePayload,
  CreateFolderPayload,
  ImportFilesPayload,
  MaterializeFileContentPayload,
  MoveItemPayload,
  RenameItemPayload,
  SaveFileContentPayload,
} from '../types/editor'

export const fileQueryKeys = {
  tree: (workspaceId: string) => ['workspace-files', workspaceId] as const,
}

export function useWorkspaceFileTreeQuery(workspaceId: string) {
  return useQuery({
    queryKey: fileQueryKeys.tree(workspaceId),
    queryFn: () => fileService.getFileTree(workspaceId),
    enabled: Boolean(workspaceId),
  })
}

export function useCreateFileMutation(workspaceId: string) {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: (payload: CreateFilePayload) =>
      fileService.createFile(workspaceId, payload),
    onSuccess: async () => {
      await queryClient.invalidateQueries({
        queryKey: fileQueryKeys.tree(workspaceId),
      })
    },
  })
}

export function useCreateFolderMutation(workspaceId: string) {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: (payload: CreateFolderPayload) =>
      fileService.createFolder(workspaceId, payload),
    onSuccess: async () => {
      await queryClient.invalidateQueries({
        queryKey: fileQueryKeys.tree(workspaceId),
      })
    },
  })
}

export function useRenameItemMutation(workspaceId: string) {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: ({
      itemId,
      payload,
    }: {
      itemId: string
      payload: RenameItemPayload
    }) => fileService.renameItem(workspaceId, itemId, payload),
    onSuccess: async () => {
      await queryClient.invalidateQueries({
        queryKey: fileQueryKeys.tree(workspaceId),
      })
    },
  })
}

export function useDeleteItemMutation(workspaceId: string) {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: (itemId: string) => fileService.deleteItem(workspaceId, itemId),
    onSuccess: async () => {
      await queryClient.invalidateQueries({
        queryKey: fileQueryKeys.tree(workspaceId),
      })
    },
  })
}

export function useSaveFileContentMutation(workspaceId: string) {
  return useMutation({
    mutationFn: ({
      fileId,
      payload,
    }: {
      fileId: string
      payload: SaveFileContentPayload
    }) => fileService.saveFileContent(workspaceId, fileId, payload),
  })
}

export function useMaterializeFileContentMutation(workspaceId: string) {
  return useMutation({
    mutationFn: ({
      fileId,
      payload,
    }: {
      fileId: string
      payload: MaterializeFileContentPayload
    }) => fileService.materializeFileContent(workspaceId, fileId, payload),
  })
}

export function useMoveItemMutation(workspaceId: string) {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: ({
      itemId,
      payload,
    }: {
      itemId: string
      payload: MoveItemPayload
    }) => fileService.moveItem(workspaceId, itemId, payload),
    onSuccess: async () => {
      await queryClient.invalidateQueries({
        queryKey: fileQueryKeys.tree(workspaceId),
      })
    },
  })
}

export function useDuplicateItemMutation(workspaceId: string) {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: (itemId: string) => fileService.duplicateItem(workspaceId, itemId),
    onSuccess: async () => {
      await queryClient.invalidateQueries({
        queryKey: fileQueryKeys.tree(workspaceId),
      })
    },
  })
}

export function useImportFilesMutation(workspaceId: string) {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: (payload: ImportFilesPayload) =>
      fileService.importFiles(workspaceId, payload),
    onSuccess: async () => {
      await queryClient.invalidateQueries({
        queryKey: fileQueryKeys.tree(workspaceId),
      })
    },
  })
}
