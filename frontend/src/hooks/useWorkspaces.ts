import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { workspaceService } from '../services/workspaceService'
import type {
  AddWorkspaceMemberPayload,
  CreateWorkspacePayload,
  UpdateMemberRolePayload,
  UpdateWorkspacePayload,
} from '../types/workspace'

export const workspaceKeys = {
  all: ['workspaces'] as const,
  list: () => [...workspaceKeys.all, 'list'] as const,
  sharedAll: () => [...workspaceKeys.all, 'shared'] as const,
  shared: (params?: { search?: string; role?: string; sort?: string }) =>
    [...workspaceKeys.all, 'shared', params ?? {}] as const,
  detail: (workspaceId: string) =>
    [...workspaceKeys.all, 'detail', workspaceId] as const,
}

export function useWorkspacesQuery(enabled = true) {
  return useQuery({
    queryKey: workspaceKeys.list(),
    queryFn: () => workspaceService.listWorkspaces(),
    enabled,
  })
}

export function useSharedWorkspacesQuery(params?: {
  search?: string
  role?: string
  sort?: string
}) {
  return useQuery({
    queryKey: workspaceKeys.shared(params),
    queryFn: () => workspaceService.listSharedWorkspaces(params),
  })
}

export function useWorkspaceQuery(workspaceId: string | undefined) {
  return useQuery({
    queryKey: workspaceKeys.detail(workspaceId ?? ''),
    queryFn: () => workspaceService.getWorkspace(workspaceId!),
    enabled: Boolean(workspaceId),
    retry: false,
  })
}

export function useCreateWorkspaceMutation() {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: (payload: CreateWorkspacePayload) =>
      workspaceService.createWorkspace(payload),
    onSuccess: () => {
      void queryClient.invalidateQueries({ queryKey: workspaceKeys.list() })
    },
  })
}

export function useUpdateWorkspaceMutation(workspaceId: string) {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: (payload: UpdateWorkspacePayload) =>
      workspaceService.updateWorkspace(workspaceId, payload),
    onSuccess: () => {
      void queryClient.invalidateQueries({ queryKey: workspaceKeys.list() })
      void queryClient.invalidateQueries({
        queryKey: workspaceKeys.detail(workspaceId),
      })
    },
  })
}

export function useDeleteWorkspaceMutation() {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: (workspaceId: string) =>
      workspaceService.deleteWorkspace(workspaceId),
    onSuccess: () => {
      void queryClient.invalidateQueries({ queryKey: workspaceKeys.list() })
      void queryClient.invalidateQueries({ queryKey: workspaceKeys.sharedAll() })
    },
  })
}

export function useAddMemberMutation(workspaceId: string) {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: (payload: AddWorkspaceMemberPayload) =>
      workspaceService.addMember(workspaceId, payload),
    onSuccess: () => {
      void queryClient.invalidateQueries({ queryKey: workspaceKeys.list() })
      void queryClient.invalidateQueries({ queryKey: workspaceKeys.sharedAll() })
      void queryClient.invalidateQueries({
        queryKey: workspaceKeys.detail(workspaceId),
      })
    },
  })
}

export function useUpdateMemberRoleMutation(workspaceId: string) {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: ({
      userId,
      payload,
    }: {
      userId: string
      payload: UpdateMemberRolePayload
    }) => workspaceService.updateMemberRole(workspaceId, userId, payload),
    onSuccess: () => {
      void queryClient.invalidateQueries({ queryKey: workspaceKeys.sharedAll() })
      void queryClient.invalidateQueries({
        queryKey: workspaceKeys.detail(workspaceId),
      })
    },
  })
}

export function useRemoveMemberMutation(workspaceId: string) {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: (userId: string) =>
      workspaceService.removeMember(workspaceId, userId),
    onSuccess: () => {
      void queryClient.invalidateQueries({ queryKey: workspaceKeys.list() })
      void queryClient.invalidateQueries({ queryKey: workspaceKeys.sharedAll() })
      void queryClient.invalidateQueries({
        queryKey: workspaceKeys.detail(workspaceId),
      })
    },
  })
}

export function useLeaveWorkspaceMutation() {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: (workspaceId: string) =>
      workspaceService.leaveWorkspace(workspaceId),
    onSuccess: () => {
      void queryClient.invalidateQueries({ queryKey: workspaceKeys.list() })
      void queryClient.invalidateQueries({ queryKey: workspaceKeys.sharedAll() })
    },
  })
}
