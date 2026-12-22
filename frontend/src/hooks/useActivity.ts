import {
  useInfiniteQuery,
  useQuery,
  useQueryClient,
  type InfiniteData,
} from '@tanstack/react-query'
import { useEffect, useState } from 'react'
import { activityService, type ActivityQueryParams } from '../services/activityService'
import { useAuthStore } from '../store/authStore'
import type { ActivityItem, ActivityPage } from '../types/activity'
import {
  webSocketManager,
  type ConnectionState,
  type WsEnvelope,
} from '../websocket'

export const activityKeys = {
  all: ['activity'] as const,
  summary: (workspaceId?: string) =>
    [...activityKeys.all, 'summary', workspaceId ?? ''] as const,
  feed: (params: Omit<ActivityQueryParams, 'page'>) =>
    [...activityKeys.all, 'feed', params] as const,
}

export function useActivitySummaryQuery(workspaceId?: string, enabled = true) {
  return useQuery({
    queryKey: activityKeys.summary(workspaceId),
    queryFn: () => activityService.getSummary(workspaceId || undefined),
    enabled,
  })
}

export function useInfiniteActivityFeedQuery(
  params: Omit<ActivityQueryParams, 'page'>,
  enabled = true,
) {
  return useInfiniteQuery<
    ActivityPage,
    Error,
    InfiniteData<ActivityPage>,
    ReturnType<typeof activityKeys.feed>,
    number
  >({
    queryKey: activityKeys.feed(params),
    queryFn: ({ pageParam }) =>
      activityService.listActivities({
        ...params,
        page: pageParam,
        size: params.size ?? 20,
      }),
    initialPageParam: 0,
    getNextPageParam: (lastPage) =>
      lastPage?.hasNext ? lastPage.page + 1 : undefined,
    enabled,
  })
}

function parseIncomingActivity(envelope: WsEnvelope): ActivityItem | null {
  const payload = envelope.payload
  if (!payload || typeof payload !== 'object') {
    return null
  }
  const raw = payload.activity
  if (!raw || typeof raw !== 'object') {
    return null
  }
  const candidate = raw as Partial<ActivityItem>
  if (!candidate.id || !candidate.workspaceId || !candidate.eventType) {
    return null
  }
  return candidate as ActivityItem
}

function matchesActiveFilters(
  item: ActivityItem,
  params: Omit<ActivityQueryParams, 'page'>,
): boolean {
  if (params.workspaceId && item.workspaceId !== params.workspaceId) {
    return false
  }
  if (params.actorId && item.actorUserId !== params.actorId) {
    return false
  }
  if (params.category && params.category !== 'ALL' && item.category !== params.category) {
    return false
  }
  if (params.eventType && item.eventType !== params.eventType) {
    return false
  }
  if (params.from && item.createdAt < params.from) {
    return false
  }
  if (params.to && item.createdAt > params.to) {
    return false
  }
  if (params.search?.trim()) {
    const q = params.search.trim().toLowerCase()
    const haystacks = [
      item.workspaceName,
      item.actorDisplayName,
      item.resourceName,
      item.previousResourceName,
      item.description,
    ]
    if (!haystacks.some((val) => val?.toLowerCase().includes(q))) {
      return false
    }
  }
  return true
}

function mergeActivityIntoInfiniteData(
  current: InfiniteData<ActivityPage> | undefined,
  incoming: ActivityItem,
  prependIfMissing: boolean,
): InfiniteData<ActivityPage> | undefined {
  if (!current || current.pages.length === 0) {
    return current
  }

  let updatedInPlace = false
  const nextPages = current.pages.map((page) => {
    const idx = page.activities.findIndex((existing) => existing.id === incoming.id)
    if (idx === -1) {
      return page
    }
    updatedInPlace = true
    const copy = [...page.activities]
    copy[idx] = incoming
    return {
      ...page,
      activities: copy,
    }
  })

  if (updatedInPlace) {
    return { ...current, pages: nextPages }
  }

  if (!prependIfMissing) {
    return current
  }

  const firstPage = nextPages[0]
  nextPages[0] = {
    ...firstPage,
    totalElements: firstPage.totalElements + 1,
    activities: [incoming, ...firstPage.activities],
  }
  return { ...current, pages: nextPages }
}

function removeWorkspaceFromInfiniteData(
  current: InfiniteData<ActivityPage> | undefined,
  revokedWorkspaceId: string,
): InfiniteData<ActivityPage> | undefined {
  if (!current || current.pages.length === 0) {
    return current
  }
  let removedTotal = 0
  const nextPages = current.pages.map((page) => {
    const filtered = page.activities.filter((a) => a.workspaceId !== revokedWorkspaceId)
    removedTotal += page.activities.length - filtered.length
    if (filtered.length === page.activities.length) {
      return page
    }
    return {
      ...page,
      activities: filtered,
    }
  })
  if (removedTotal === 0) {
    return current
  }
  nextPages[0] = {
    ...nextPages[0],
    totalElements: Math.max(0, nextPages[0].totalElements - removedTotal),
  }
  return { ...current, pages: nextPages }
}

/**
 * Listens for live {@code ACTIVITY_CREATED} / {@code ACTIVITY_UPDATED} WebSocket events and
 * access-revocation events over the shared STOMP client, updating the visible feed cleanly
 * without page refreshes, duplicates, or extra WebSocket connections.
 */
export function useRealtimeActivityStream(
  activeParams: Omit<ActivityQueryParams, 'page'>,
  onNewActivityReceived?: () => void,
): { connectionState: ConnectionState } {
  const queryClient = useQueryClient()
  const currentUserId = useAuthStore((s) => s.user?.id ?? null)
  const [connectionState, setConnectionState] = useState<ConnectionState>(
    () => webSocketManager.getClient().getSnapshot().connectionState,
  )

  useEffect(() => {
    const client = webSocketManager.getClient()
    let prevState: ConnectionState | null = null

    const unsubscribeSnapshot = client.subscribeSnapshot((snap) => {
      setConnectionState(snap.connectionState)
      if (
        snap.connectionState === 'CONNECTED' &&
        prevState !== null &&
        prevState !== 'CONNECTED'
      ) {
        void queryClient.invalidateQueries({ queryKey: activityKeys.all })
      }
      prevState = snap.connectionState
    })

    const unsubscribeMessages = client.subscribeMessages((envelope) => {
      if (envelope.type === 'ACTIVITY_CREATED' || envelope.type === 'ACTIVITY_UPDATED') {
        const item = parseIncomingActivity(envelope)
        if (!item) return

        const isNewestSort = activeParams.sort !== 'oldest'
        const matches = matchesActiveFilters(item, activeParams)
        const shouldPrepend =
          envelope.type === 'ACTIVITY_CREATED' && isNewestSort && matches

        queryClient.setQueryData<InfiniteData<ActivityPage>>(
          activityKeys.feed(activeParams),
          (old) =>
            matches
              ? mergeActivityIntoInfiniteData(old, item, shouldPrepend)
              : old,
        )
        void queryClient.invalidateQueries({
          queryKey: activityKeys.summary(activeParams.workspaceId),
        })
        onNewActivityReceived?.()
        return
      }

      if (
        envelope.type === 'WORKSPACE_DELETED' ||
        (envelope.type === 'WORKSPACE_MEMBER_REMOVED' &&
          typeof envelope.payload?.targetUserId === 'string' &&
          envelope.payload.targetUserId === currentUserId)
      ) {
        const revokedWsId =
          typeof envelope.payload?.workspaceId === 'string'
            ? envelope.payload.workspaceId
            : envelope.roomId
        if (revokedWsId) {
          queryClient.setQueryData<InfiniteData<ActivityPage>>(
            activityKeys.feed(activeParams),
            (old) => removeWorkspaceFromInfiniteData(old, revokedWsId),
          )
        }
        void queryClient.invalidateQueries({ queryKey: activityKeys.all })
      }
    })

    return () => {
      unsubscribeMessages()
      unsubscribeSnapshot()
    }
  }, [activeParams, currentUserId, onNewActivityReceived, queryClient])

  return { connectionState }
}
