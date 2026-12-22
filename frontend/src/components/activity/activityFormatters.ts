import type { ActivityItem } from '../../types/activity'

export function formatExactTimestamp(isoTimestamp: string): string {
  const date = new Date(isoTimestamp)
  if (Number.isNaN(date.getTime())) {
    return isoTimestamp
  }
  return new Intl.DateTimeFormat(undefined, {
    dateStyle: 'medium',
    timeStyle: 'medium',
  }).format(date)
}

export function resolveNavigationLabel(item: ActivityItem): string | null {
  if (item.eventType === 'WORKSPACE_DELETED' || item.eventType === 'MEMBER_LEFT') {
    return null
  }
  if (item.category === 'REVISION' && item.resourceId) {
    return 'View history'
  }
  if (
    item.resourceId &&
    (item.category === 'DOCUMENT' ||
      (item.category === 'FILE' &&
        item.resourceType === 'FILE' &&
        item.eventType !== 'FILE_DELETED'))
  ) {
    return 'Open file'
  }
  if (item.category === 'SHARING' || item.category === 'WORKSPACE') {
    return 'View workspace'
  }
  return 'Open editor'
}
