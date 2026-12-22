import { BellRing, ShieldAlert, Volume2 } from 'lucide-react'
import { useState } from 'react'
import type { NotificationPreferences } from '../../types/settings'
import { playSubtleNotificationTone } from '../../utils/theme'
import { Badge } from '../ui/Badge'
import { Button } from '../ui/Button'
import { SettingToggleRow, SettingsSectionShell } from './SettingsSectionShell'

interface NotificationSettingsSectionProps {
  draft: NotificationPreferences
  onChange: (next: NotificationPreferences) => void
  onSave: () => void
  onReset: () => void
  hasChanges: boolean
  isSaving: boolean
  saveError: string | null
  saveSuccess: string | null
}

function getBrowserNotificationPermission(): NotificationPermission | 'unsupported' {
  if (typeof window === 'undefined' || typeof Notification === 'undefined') {
    return 'unsupported'
  }
  return Notification.permission
}

export function NotificationSettingsSection({
  draft,
  onChange,
  onSave,
  onReset,
  hasChanges,
  isSaving,
  saveError,
  saveSuccess,
}: NotificationSettingsSectionProps) {
  const [browserPermission, setBrowserPermission] = useState<
    NotificationPermission | 'unsupported'
  >(() => getBrowserNotificationPermission())

  const handleRequestBrowserPermission = async () => {
    if (typeof Notification === 'undefined') {
      setBrowserPermission('unsupported')
      return
    }
    try {
      const next = await Notification.requestPermission()
      setBrowserPermission(next)
      if (next === 'granted') {
        onChange({ ...draft, browserDesktopNotifications: true })
      }
    } catch {
      setBrowserPermission(getBrowserNotificationPermission())
    }
  }

  return (
    <SettingsSectionShell
      title="Notifications"
      description="Choose how Sync Engine notifies you about workspace invitations, membership changes, chat messages, and live activity."
      hasChanges={hasChanges}
      isSaving={isSaving}
      saveError={saveError}
      saveSuccess={saveSuccess}
      onSave={onSave}
      onReset={onReset}
      saveLabel="Save notification preferences"
    >
      <SettingToggleRow
        id="toggle-notif-master"
        label="In-app notification center"
        description="Deliver workspace sharing and collaboration alerts to the top navigation bell menu."
        checked={draft.inAppNotificationsEnabled}
        onChange={(inAppNotificationsEnabled) =>
          onChange({ ...draft, inAppNotificationsEnabled })
        }
      />

      <div className="space-y-3">
        <SettingToggleRow
          id="toggle-notif-invitations"
          label="Workspace invitations & responses"
          description="Notify when developers invite you to a workspace or accept/decline an invitation."
          checked={draft.workspaceInvitations}
          disabled={!draft.inAppNotificationsEnabled}
          onChange={(workspaceInvitations) =>
            onChange({ ...draft, workspaceInvitations })
          }
        />

        <SettingToggleRow
          id="toggle-notif-membership"
          label="Role & membership updates"
          description="Notify when you are added, removed, or assigned a new role in a shared workspace."
          checked={draft.roleAndMembershipChanges}
          disabled={!draft.inAppNotificationsEnabled}
          onChange={(roleAndMembershipChanges) =>
            onChange({ ...draft, roleAndMembershipChanges })
          }
        />

        <SettingToggleRow
          id="toggle-notif-chat"
          label="Chat messages & unread indicators"
          description="Show unread chat badges and sound alerts when collaborators post messages in workspace chat."
          checked={draft.chatMentionsAndMessages}
          onChange={(chatMentionsAndMessages) =>
            onChange({ ...draft, chatMentionsAndMessages })
          }
        />

        <SettingToggleRow
          id="toggle-notif-activity"
          label="Recent activity real-time updates"
          description="Highlight live edits, revisions, and workspace changes in your activity timeline."
          checked={draft.activityFeedEvents}
          onChange={(activityFeedEvents) =>
            onChange({ ...draft, activityFeedEvents })
          }
        />
      </div>

      <div className="space-y-3 border-t border-border pt-4">
        <SettingToggleRow
          id="toggle-notif-browser"
          label="Browser desktop notifications"
          description="Display OS-level browser alerts when new invitations or sharing notifications arrive while this tab is backgrounded."
          checked={draft.browserDesktopNotifications}
          disabled={browserPermission === 'denied' || browserPermission === 'unsupported'}
          onChange={(browserDesktopNotifications) => {
            if (browserDesktopNotifications && browserPermission === 'default') {
              void handleRequestBrowserPermission()
              return
            }
            onChange({ ...draft, browserDesktopNotifications })
          }}
        />

        <div className="flex flex-wrap items-center justify-between gap-2 rounded-lg border border-border bg-canvas/50 px-3.5 py-2.5 text-xs">
          <div className="flex items-center gap-2 text-ink-muted">
            <BellRing className="h-3.5 w-3.5 text-accent" aria-hidden="true" />
            <span>Browser permission status:</span>
            <Badge variant={browserPermission === 'granted' ? 'accent' : 'neutral'}>
              {browserPermission}
            </Badge>
          </div>
          {browserPermission === 'default' && (
            <Button
              type="button"
              variant="secondary"
              size="sm"
              onClick={() => void handleRequestBrowserPermission()}
            >
              Allow desktop alerts
            </Button>
          )}
          {browserPermission === 'denied' && (
            <span className="text-[11px] text-amber-300">
              Blocked in browser site settings
            </span>
          )}
        </div>

        <SettingToggleRow
          id="toggle-notif-sound"
          label="Subtle notification sound"
          description="Play a gentle chime when unread workspace alerts or chat messages arrive."
          checked={draft.soundEffectsEnabled}
          onChange={(soundEffectsEnabled) =>
            onChange({ ...draft, soundEffectsEnabled })
          }
        />

        <div className="flex items-center justify-between gap-2 rounded-lg border border-border bg-canvas/40 px-3.5 py-2 text-xs text-ink-subtle">
          <span className="flex items-center gap-1.5">
            <ShieldAlert className="h-3.5 w-3.5 text-ink-subtle" aria-hidden="true" />
            Critical security notices (such as password changes and revoked sessions) cannot be muted.
          </span>
          {draft.soundEffectsEnabled && (
            <Button
              type="button"
              variant="ghost"
              size="sm"
              leadingIcon={<Volume2 className="h-3.5 w-3.5" />}
              onClick={playSubtleNotificationTone}
            >
              Test tone
            </Button>
          )}
        </div>
      </div>
    </SettingsSectionShell>
  )
}
