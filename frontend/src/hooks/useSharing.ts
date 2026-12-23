import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useEffect, useRef } from 'react'
import { sharingService } from '../services/sharingService'
import { useAuthStore } from '../store/authStore'
import { useSettingsStore } from '../store/settingsStore'
import type {
  CreateInvitationLinkPayload,
  CreateInvitationPayload,
  NotificationItem,
  NotificationPage,
  UnreadNotificationCount,
} from '../types/sharing'
import { playSubtleNotificationTone } from '../utils/theme'
import { webSocketManager, type WsEnvelope, type WsMessageType } from '../websocket'
import { activityKeys } from './useActivity'
import { workspaceKeys } from './useWorkspaces'

export const sharingKeys = {
  all: ['sharing'] as const,
  userSearch: (query: string, workspaceId?: string) =>
    [...sharingKeys.all, 'user-search', workspaceId ?? '', query] as const,
  myInvitations: () => [...sharingKeys.all, 'my-invitations'] as const,
  workspaceInvitations: (workspaceId: string) =>
    [...sharingKeys.all, 'workspace-invitations', workspaceId] as const,
  workspaceLinks: (workspaceId: string) =>
    [...sharingKeys.all, 'workspace-links', workspaceId] as const,
  notificationsAll: () => [...sharingKeys.all, 'notifications'] as const,
  notifications: (unreadOnly: boolean) =>
    [...sharingKeys.all, 'notifications', { unreadOnly }] as const,
  unreadCount: () => [...sharingKeys.all, 'unread-count'] as const,
}

const SHARING_WS_EVENTS = new Set<WsMessageType>([
  'WORKSPACE_SHARED',
  'WORKSPACE_INVITATION_RECEIVED',
  'WORKSPACE_INVITATION_ACCEPTED',
  'WORKSPACE_INVITATION_REJECTED',
  'WORKSPACE_INVITATION_REVOKED',
  'WORKSPACE_MEMBER_ADDED',
  'WORKSPACE_MEMBER_REMOVED',
  'WORKSPACE_MEMBER_ROLE_CHANGED',
  'WORKSPACE_MEMBER_LEFT',
  'WORKSPACE_UPDATED',
  'WORKSPACE_DELETED',
  'NOTIFICATION_CREATED',
  'NOTIFICATION_READ',
  'NOTIFICATION_ALL_READ',
])

const MAX_SEEN_REALTIME_NOTIFICATIONS = 200

function parseIncomingNotification(payload: Record<string, unknown>): NotificationItem | null {
  const raw = payload.notification
  if (!raw || typeof raw !== 'object') return null
  const candidate = raw as Partial<NotificationItem>
  if (!candidate.id || !candidate.type || !candidate.title) {
    return null
  }
  return candidate as NotificationItem
}

export function useUserSearchQuery(
  query: string,
  workspaceId?: string,
  enabled = true,
) {
  const trimmed = query.trim()
  return useQuery({
    queryKey: sharingKeys.userSearch(trimmed, workspaceId),
    queryFn: () => sharingService.searchUsers(trimmed, workspaceId, 8),
    enabled: enabled && trimmed.length >= 2,
    staleTime: 10_000,
  })
}

export function useMyInvitationsQuery(enabled = true) {
  return useQuery({
    queryKey: sharingKeys.myInvitations(),
    queryFn: () => sharingService.listMyInvitations(),
    enabled,
  })
}

export function useWorkspaceInvitationsQuery(
  workspaceId: string | undefined,
  enabled = true,
) {
  return useQuery({
    queryKey: sharingKeys.workspaceInvitations(workspaceId ?? ''),
    queryFn: () => sharingService.listWorkspaceInvitations(workspaceId!),
    enabled: Boolean(workspaceId) && enabled,
  })
}

export function useCreateInvitationMutation(workspaceId: string) {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: (payload: CreateInvitationPayload) =>
      sharingService.createInvitation(workspaceId, payload),
    onSuccess: () => {
      void queryClient.invalidateQueries({
        queryKey: sharingKeys.workspaceInvitations(workspaceId),
      })
      void queryClient.invalidateQueries({
        queryKey: sharingKeys.all,
        predicate: (q) => q.queryKey[1] === 'user-search',
      })
    },
  })
}

export function useRevokeInvitationMutation(workspaceId: string) {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: (invitationId: string) =>
      sharingService.revokeInvitation(workspaceId, invitationId),
    onSuccess: () => {
      void queryClient.invalidateQueries({
        queryKey: sharingKeys.workspaceInvitations(workspaceId),
      })
    },
  })
}

export function useResendInvitationMutation(workspaceId: string) {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: (invitationId: string) =>
      sharingService.resendInvitation(workspaceId, invitationId),
    onSuccess: () => {
      void queryClient.invalidateQueries({
        queryKey: sharingKeys.workspaceInvitations(workspaceId),
      })
    },
  })
}

export function useWorkspaceInvitationLinksQuery(
  workspaceId: string | undefined,
  enabled = true,
) {
  return useQuery({
    queryKey: sharingKeys.workspaceLinks(workspaceId ?? ''),
    queryFn: () => sharingService.listInvitationLinks(workspaceId!),
    enabled: Boolean(workspaceId) && enabled,
  })
}

export function useCreateInvitationLinkMutation(workspaceId: string) {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: (payload: CreateInvitationLinkPayload) =>
      sharingService.createInvitationLink(workspaceId, payload),
    onSuccess: () => {
      void queryClient.invalidateQueries({
        queryKey: sharingKeys.workspaceLinks(workspaceId),
      })
    },
  })
}

export function useRegenerateInvitationLinkMutation(workspaceId: string) {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: ({
      invitationId,
      payload,
    }: {
      invitationId: string
      payload?: CreateInvitationLinkPayload
    }) => sharingService.regenerateInvitationLink(workspaceId, invitationId, payload),
    onSuccess: () => {
      void queryClient.invalidateQueries({
        queryKey: sharingKeys.workspaceLinks(workspaceId),
      })
    },
  })
}

export function useRevokeInvitationLinkMutation(workspaceId: string) {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: (invitationId: string) =>
      sharingService.revokeInvitationLink(workspaceId, invitationId),
    onSuccess: () => {
      void queryClient.invalidateQueries({
        queryKey: sharingKeys.workspaceLinks(workspaceId),
      })
    },
  })
}

export function useAcceptInvitationMutation() {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: (invitationId: string) =>
      sharingService.acceptInvitation(invitationId),
    onSuccess: () => {
      void queryClient.invalidateQueries({ queryKey: sharingKeys.myInvitations() })
      void queryClient.invalidateQueries({ queryKey: workspaceKeys.sharedAll() })
      void queryClient.invalidateQueries({ queryKey: workspaceKeys.list() })
      void queryClient.invalidateQueries({ queryKey: sharingKeys.notificationsAll() })
      void queryClient.invalidateQueries({ queryKey: sharingKeys.unreadCount() })
      void queryClient.invalidateQueries({ queryKey: activityKeys.all })
    },
  })
}

export function useRejectInvitationMutation() {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: (invitationId: string) =>
      sharingService.rejectInvitation(invitationId),
    onSuccess: () => {
      void queryClient.invalidateQueries({ queryKey: sharingKeys.myInvitations() })
      void queryClient.invalidateQueries({ queryKey: workspaceKeys.sharedAll() })
      void queryClient.invalidateQueries({ queryKey: sharingKeys.notificationsAll() })
      void queryClient.invalidateQueries({ queryKey: sharingKeys.unreadCount() })
      void queryClient.invalidateQueries({ queryKey: activityKeys.all })
    },
  })
}

export function useNotificationsQuery(unreadOnly = false, enabled = true) {
  return useQuery({
    queryKey: sharingKeys.notifications(unreadOnly),
    queryFn: () => sharingService.listNotifications(0, 20, unreadOnly),
    enabled,
  })
}

export function useUnreadNotificationCountQuery(enabled = true) {
  return useQuery({
    queryKey: sharingKeys.unreadCount(),
    queryFn: () => sharingService.getUnreadCount(),
    enabled,
  })
}

export function useMarkNotificationReadMutation() {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: (notificationId: string) =>
      sharingService.markNotificationRead(notificationId),
    onSuccess: () => {
      void queryClient.invalidateQueries({ queryKey: sharingKeys.notificationsAll() })
      void queryClient.invalidateQueries({ queryKey: sharingKeys.unreadCount() })
      void queryClient.invalidateQueries({ queryKey: activityKeys.all })
    },
  })
}

export function useMarkAllNotificationsReadMutation() {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: () => sharingService.markAllNotificationsRead(),
    onSuccess: () => {
      void queryClient.invalidateQueries({ queryKey: sharingKeys.notificationsAll() })
      void queryClient.invalidateQueries({ queryKey: sharingKeys.unreadCount() })
      void queryClient.invalidateQueries({ queryKey: activityKeys.all })
    },
  })
}

/**
 * Maintains an active shared WebSocket connection across authenticated pages so
 * Shared with me, Pending Invitations, Workspace Details, and Notification Center
 * stay synchronized in real time via STOMP + Redis Pub/Sub without polling.
 */
export function useRealtimeSharingSync(options?: {
  onWorkspaceAccessLost?: (workspaceId: string, reason: 'REMOVED' | 'DELETED') => void
  onWorkspaceRoleChanged?: (workspaceId: string) => void
}) {
  const queryClient = useQueryClient()
  const userId = useAuthStore((s) => s.user?.id ?? null)
  const accessToken = useAuthStore((s) => s.accessToken)
  const previousConnectionStateRef = useRef<string | null>(null)
  const accessLostRef = useRef(options?.onWorkspaceAccessLost)
  const roleChangedRef = useRef(options?.onWorkspaceRoleChanged)
  const seenNotifIdsRef = useRef<Set<string>>(new Set())

  useEffect(() => {
    accessLostRef.current = options?.onWorkspaceAccessLost
  }, [options?.onWorkspaceAccessLost])

  useEffect(() => {
    roleChangedRef.current = options?.onWorkspaceRoleChanged
  }, [options?.onWorkspaceRoleChanged])

  useEffect(() => {
    const client = webSocketManager.getClient()
    if (!userId || !accessToken) {
      if (import.meta.env.MODE !== 'test') {
        client.disconnect()
      }
      return
    }

    if (import.meta.env.MODE !== 'test') {
      client.connect()
    }

    const reconcileAuthoritativeState = () => {
      void queryClient.invalidateQueries({ queryKey: workspaceKeys.sharedAll() })
      void queryClient.invalidateQueries({ queryKey: workspaceKeys.list() })
      void queryClient.invalidateQueries({ queryKey: sharingKeys.myInvitations() })
      void queryClient.invalidateQueries({ queryKey: sharingKeys.notificationsAll() })
      void queryClient.invalidateQueries({ queryKey: sharingKeys.unreadCount() })
      void queryClient.invalidateQueries({ queryKey: activityKeys.all })
    }

    const unsubscribeSnapshot = client.subscribeSnapshot((snapshot) => {
      const prev = previousConnectionStateRef.current
      previousConnectionStateRef.current = snapshot.connectionState
      // On reconnection (after temporary disconnect/offline), reconcile authoritative server state
      if (
        snapshot.connectionState === 'CONNECTED' &&
        prev !== null &&
        prev !== 'CONNECTED'
      ) {
        reconcileAuthoritativeState()
      }
    })

    const unsubscribeMessages = client.subscribeMessages((envelope: WsEnvelope) => {
      if (!SHARING_WS_EVENTS.has(envelope.type)) {
        return
      }
      const payload = envelope.payload ?? {}
      const eventWorkspaceId =
        typeof payload.workspaceId === 'string'
          ? payload.workspaceId
          : (envelope.roomId ?? '')
      const targetUserId =
        typeof payload.targetUserId === 'string' ? payload.targetUserId : null

      const incomingNotif = parseIncomingNotification(payload)
      if (
        (envelope.type === 'NOTIFICATION_CREATED' || SHARING_WS_EVENTS.has(envelope.type)) &&
        incomingNotif
      ) {
        const seenSet = seenNotifIdsRef.current
        const isFirstArrival = !seenSet.has(incomingNotif.id)
        if (isFirstArrival) {
          seenSet.add(incomingNotif.id)
          if (seenSet.size > MAX_SEEN_REALTIME_NOTIFICATIONS) {
            const oldest = seenSet.values().next().value
            if (oldest) seenSet.delete(oldest)
          }
        }
        for (const unreadFilter of [false, true]) {
          queryClient.setQueryData<NotificationPage>(
            sharingKeys.notifications(unreadFilter),
            (prev) => {
              if (!prev) return prev
              if (unreadFilter && incomingNotif.read) return prev
              if (prev.items.some((item) => item.id === incomingNotif.id)) {
                return prev
              }
              const nextUnread = incomingNotif.read ? prev.unreadCount : prev.unreadCount + 1
              return {
                ...prev,
                unreadCount: nextUnread,
                total: prev.total + 1,
                items: [incomingNotif, ...prev.items].slice(0, prev.size || 20),
              }
            },
          )
        }
        if (isFirstArrival && !incomingNotif.read) {
          queryClient.setQueryData<UnreadNotificationCount>(
            sharingKeys.unreadCount(),
            (prev) => (prev ? { unreadCount: prev.unreadCount + 1 } : { unreadCount: 1 }),
          )
          const notifPrefs = useSettingsStore.getState().notifications
          if (notifPrefs.inAppNotificationsEnabled && notifPrefs.soundEffectsEnabled) {
            playSubtleNotificationTone()
          }
          if (
            notifPrefs.inAppNotificationsEnabled &&
            notifPrefs.browserDesktopNotifications &&
            typeof Notification !== 'undefined' &&
            Notification.permission === 'granted' &&
            typeof document !== 'undefined' &&
            document.hidden
          ) {
            new Notification(incomingNotif.title, {
              body: incomingNotif.message || incomingNotif.workspaceName || 'Sync Engine',
            })
          }
        }
      } else if (envelope.type === 'NOTIFICATION_READ') {
        const notifId =
          typeof payload.notificationId === 'string' ? payload.notificationId : null
        const serverUnread =
          typeof payload.unreadCount === 'number' ? payload.unreadCount : null
        if (notifId) {
          for (const unreadFilter of [false, true]) {
            queryClient.setQueryData<NotificationPage>(
              sharingKeys.notifications(unreadFilter),
              (prev) => {
                if (!prev) return prev
                const nextItems = unreadFilter
                  ? prev.items.filter((i) => i.id !== notifId)
                  : prev.items.map((i) => (i.id === notifId ? { ...i, read: true } : i))
                return {
                  ...prev,
                  unreadCount: serverUnread ?? prev.unreadCount,
                  items: nextItems,
                }
              },
            )
          }
        }
        if (serverUnread !== null) {
          queryClient.setQueryData<UnreadNotificationCount>(sharingKeys.unreadCount(), {
            unreadCount: serverUnread,
          })
        }
      } else if (envelope.type === 'NOTIFICATION_ALL_READ') {
        queryClient.setQueryData<UnreadNotificationCount>(sharingKeys.unreadCount(), {
          unreadCount: 0,
        })
        queryClient.setQueryData<NotificationPage>(sharingKeys.notifications(false), (prev) =>
          prev
            ? {
                ...prev,
                unreadCount: 0,
                items: prev.items.map((i) => ({ ...i, read: true })),
              }
            : prev,
        )
        queryClient.setQueryData<NotificationPage>(sharingKeys.notifications(true), (prev) =>
          prev ? { ...prev, unreadCount: 0, total: 0, items: [] } : prev,
        )
      }

      if (
        envelope.type !== 'NOTIFICATION_CREATED' &&
        envelope.type !== 'NOTIFICATION_READ' &&
        envelope.type !== 'NOTIFICATION_ALL_READ'
      ) {
        reconcileAuthoritativeState()
      } else if (envelope.type === 'NOTIFICATION_CREATED' && incomingNotif) {
        // Authoritative persisted notification arrived over STOMP/Redis; keep cache in sync without racing unreadCount
        queryClient.setQueryData<UnreadNotificationCount>(
          sharingKeys.unreadCount(),
          (prev) => prev ?? { unreadCount: incomingNotif.read ? 0 : 1 },
        )
      }

      if (eventWorkspaceId) {
        void queryClient.invalidateQueries({
          queryKey: workspaceKeys.detail(eventWorkspaceId),
        })
        void queryClient.invalidateQueries({
          queryKey: sharingKeys.workspaceInvitations(eventWorkspaceId),
        })
      }

      if (
        !incomingNotif &&
        (envelope.type === 'WORKSPACE_INVITATION_RECEIVED' ||
          envelope.type === 'WORKSPACE_SHARED')
      ) {
        const notifPrefs = useSettingsStore.getState().notifications
        if (notifPrefs.inAppNotificationsEnabled && notifPrefs.soundEffectsEnabled) {
          playSubtleNotificationTone()
        }
        if (
          notifPrefs.inAppNotificationsEnabled &&
          notifPrefs.browserDesktopNotifications &&
          typeof Notification !== 'undefined' &&
          Notification.permission === 'granted' &&
          typeof document !== 'undefined' &&
          document.hidden
        ) {
          const title =
            envelope.type === 'WORKSPACE_INVITATION_RECEIVED'
              ? 'New workspace invitation'
              : 'Workspace shared with you'
          const wsName =
            typeof payload.workspaceName === 'string'
              ? payload.workspaceName
              : 'Sync Engine workspace'
          new Notification(title, { body: wsName })
        }
      }

      if (envelope.type === 'WORKSPACE_DELETED' && eventWorkspaceId) {
        accessLostRef.current?.(eventWorkspaceId, 'DELETED')
      } else if (
        envelope.type === 'WORKSPACE_MEMBER_REMOVED' &&
        eventWorkspaceId &&
        targetUserId === userId
      ) {
        accessLostRef.current?.(eventWorkspaceId, 'REMOVED')
      } else if (
        envelope.type === 'WORKSPACE_MEMBER_ROLE_CHANGED' &&
        eventWorkspaceId &&
        targetUserId === userId
      ) {
        roleChangedRef.current?.(eventWorkspaceId)
      }
    })

    return () => {
      unsubscribeMessages()
      unsubscribeSnapshot()
    }
  }, [userId, accessToken, queryClient])
}
