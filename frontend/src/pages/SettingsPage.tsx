import {
  AlertCircle,
  Bell,
  Code2,
  FolderGit2,
  Palette,
  RefreshCw,
  Shield,
  User as UserIcon,
} from 'lucide-react'
import { useEffect, useMemo, useState } from 'react'
import { useSearchParams } from 'react-router-dom'
import { AccountSettingsSection } from '../components/settings/AccountSettingsSection'
import { AppearanceSettingsSection } from '../components/settings/AppearanceSettingsSection'
import { EditorSettingsSection } from '../components/settings/EditorSettingsSection'
import { NotificationSettingsSection } from '../components/settings/NotificationSettingsSection'
import { PrivacySecuritySection } from '../components/settings/PrivacySecuritySection'
import { WorkspaceSettingsSection } from '../components/settings/WorkspaceSettingsSection'
import { Button } from '../components/ui/Button'
import { Card } from '../components/ui/Card'
import { ConfirmDialog } from '../components/ui/ConfirmDialog'
import {
  useSettingsQuery,
  useRemoveProfilePhotoMutation,
  useUpdateAppearancePreferencesMutation,
  useUpdateEditorPreferencesMutation,
  useUpdateNotificationPreferencesMutation,
  useUpdatePrivacyPreferencesMutation,
  useUpdateProfileMutation,
  useUpdateWorkspaceDefaultsMutation,
  useUploadProfilePhotoMutation,
} from '../hooks/useSettings'
import { ApiClientError } from '../services/apiClient'
import { useSettingsStore } from '../store/settingsStore'
import type {
  AppearancePreferences,
  EditorPreferences,
  NotificationPreferences,
  PrivacyPreferences,
  SettingsBundle,
  SettingsCategory,
  UpdateProfilePayload,
  WorkspaceDefaultPreferences,
} from '../types/settings'
import { applyAppearancePreferences } from '../utils/theme'

const CATEGORIES: ReadonlyArray<{
  id: SettingsCategory
  label: string
  Icon: typeof UserIcon
}> = [
  { id: 'account', label: 'Account', Icon: UserIcon },
  { id: 'editor', label: 'Editor', Icon: Code2 },
  { id: 'workspace', label: 'Workspace', Icon: FolderGit2 },
  { id: 'notifications', label: 'Notifications', Icon: Bell },
  { id: 'appearance', label: 'Appearance', Icon: Palette },
  { id: 'privacy', label: 'Privacy & Security', Icon: Shield },
]

function parseCategory(raw: string | null): SettingsCategory {
  if (raw && CATEGORIES.some((c) => c.id === raw)) {
    return raw as SettingsCategory
  }
  return 'account'
}

export function SettingsPage() {
  const [searchParams, setSearchParams] = useSearchParams()
  const activeCategory = parseCategory(searchParams.get('tab'))

  const { data: bundle, isLoading, isError, error, refetch } = useSettingsQuery(true)

  const profileMutation = useUpdateProfileMutation()
  const uploadPhotoMutation = useUploadProfilePhotoMutation()
  const removePhotoMutation = useRemoveProfilePhotoMutation()
  const editorMutation = useUpdateEditorPreferencesMutation()
  const workspaceMutation = useUpdateWorkspaceDefaultsMutation()
  const notificationMutation = useUpdateNotificationPreferencesMutation()
  const appearanceMutation = useUpdateAppearancePreferencesMutation()
  const privacyMutation = useUpdatePrivacyPreferencesMutation()

  const [syncedBundle, setSyncedBundle] = useState<SettingsBundle | null>(null)
  const [profileDraft, setProfileDraft] = useState<UpdateProfilePayload | null>(null)
  const [editorDraft, setEditorDraft] = useState<EditorPreferences | null>(null)
  const [workspaceDraft, setWorkspaceDraft] = useState<WorkspaceDefaultPreferences | null>(null)
  const [notificationDraft, setNotificationDraft] = useState<NotificationPreferences | null>(null)
  const [appearanceDraft, setAppearanceDraft] = useState<AppearancePreferences | null>(null)
  const [privacyDraft, setPrivacyDraft] = useState<PrivacyPreferences | null>(null)

  const [sectionError, setSectionError] = useState<string | null>(null)
  const [sectionSuccess, setSectionSuccess] = useState<string | null>(null)
  const [photoError, setPhotoError] = useState<string | null>(null)
  const [photoSuccess, setPhotoSuccess] = useState<string | null>(null)
  const [profileFieldErrors, setProfileFieldErrors] = useState<Record<string, string>>({})
  const [pendingCategorySwitch, setPendingCategorySwitch] =
    useState<SettingsCategory | null>(null)

  useEffect(() => {
    document.title = 'Sync Engine'
  }, [])

  // Sync loaded server bundle into local drafts cleanly when fetched
  if (bundle && bundle !== syncedBundle) {
    setSyncedBundle(bundle)
    setProfileDraft({
      displayName: bundle.profile.displayName,
      bio: bundle.profile.bio,
      avatarId: bundle.profile.avatarId,
    })
    setEditorDraft(bundle.editor)
    setWorkspaceDraft(bundle.workspace)
    setNotificationDraft(bundle.notifications)
    setAppearanceDraft(bundle.appearance)
    setPrivacyDraft(bundle.privacy)
  }

  const dirtyByCategory = useMemo(() => {
    if (!bundle) {
      return {
        account: false,
        editor: false,
        workspace: false,
        notifications: false,
        appearance: false,
        privacy: false,
      }
    }
    return {
      account: Boolean(
        profileDraft &&
          (profileDraft.displayName !== bundle.profile.displayName ||
            profileDraft.bio !== bundle.profile.bio ||
            profileDraft.avatarId !== bundle.profile.avatarId),
      ),
      editor: Boolean(
        editorDraft && JSON.stringify(editorDraft) !== JSON.stringify(bundle.editor),
      ),
      workspace: Boolean(
        workspaceDraft &&
          JSON.stringify(workspaceDraft) !== JSON.stringify(bundle.workspace),
      ),
      notifications: Boolean(
        notificationDraft &&
          JSON.stringify(notificationDraft) !== JSON.stringify(bundle.notifications),
      ),
      appearance: Boolean(
        appearanceDraft &&
          JSON.stringify(appearanceDraft) !== JSON.stringify(bundle.appearance),
      ),
      privacy: Boolean(
        privacyDraft && JSON.stringify(privacyDraft) !== JSON.stringify(bundle.privacy),
      ),
    }
  }, [
    bundle,
    profileDraft,
    editorDraft,
    workspaceDraft,
    notificationDraft,
    appearanceDraft,
    privacyDraft,
  ])

  const anyUnsaved = Object.values(dirtyByCategory).some(Boolean)

  useEffect(() => {
    if (!anyUnsaved) return
    const handler = (event: BeforeUnloadEvent) => {
      event.preventDefault()
      event.returnValue = ''
    }
    window.addEventListener('beforeunload', handler)
    return () => window.removeEventListener('beforeunload', handler)
  }, [anyUnsaved])

  const resetCategoryDraft = (cat: SettingsCategory) => {
    if (!bundle) return
    setSectionError(null)
    setSectionSuccess(null)
    setProfileFieldErrors({})
    switch (cat) {
      case 'account':
        setProfileDraft({
          displayName: bundle.profile.displayName,
          bio: bundle.profile.bio,
          avatarId: bundle.profile.avatarId,
        })
        break
      case 'editor':
        setEditorDraft(bundle.editor)
        break
      case 'workspace':
        setWorkspaceDraft(bundle.workspace)
        break
      case 'notifications':
        setNotificationDraft(bundle.notifications)
        break
      case 'appearance':
        setAppearanceDraft(bundle.appearance)
        applyAppearancePreferences(bundle.appearance, { persistThemeCache: false })
        break
      case 'privacy':
        setPrivacyDraft(bundle.privacy)
        break
    }
  }

  const switchCategory = (next: SettingsCategory) => {
    if (next === activeCategory) return
    if (dirtyByCategory[activeCategory]) {
      setPendingCategorySwitch(next)
      return
    }
    setSectionError(null)
    setSectionSuccess(null)
    setPhotoError(null)
    setPhotoSuccess(null)
    setSearchParams({ tab: next }, { replace: true })
  }

  const handleConfirmDiscardAndSwitch = () => {
    if (!pendingCategorySwitch) return
    resetCategoryDraft(activeCategory)
    setSearchParams({ tab: pendingCategorySwitch }, { replace: true })
    setPendingCategorySwitch(null)
  }

  const handleSaveProfile = async () => {
    if (!profileDraft || profileMutation.isPending) return
    setSectionError(null)
    setSectionSuccess(null)
    const trimmedName = profileDraft.displayName.trim()
    if (trimmedName.length < 2 || trimmedName.length > 50) {
      setProfileFieldErrors({
        displayName: 'Display name must be between 2 and 50 characters',
      })
      return
    }
    if (profileDraft.bio.length > 200) {
      setProfileFieldErrors({
        bio: 'Bio must not exceed 200 characters',
      })
      return
    }
    setProfileFieldErrors({})
    try {
      const updated = await profileMutation.mutateAsync({
        ...profileDraft,
        displayName: trimmedName,
      })
      setSyncedBundle(updated)
      setProfileDraft({
        displayName: updated.profile.displayName,
        bio: updated.profile.bio,
        avatarId: updated.profile.avatarId,
      })
      setSectionSuccess('Profile information updated and synced.')
    } catch (err) {
      if (err instanceof ApiClientError) {
        if (err.validationErrors) setProfileFieldErrors(err.validationErrors)
        setSectionError(err.message)
      } else {
        setSectionError('Unable to update profile right now.')
      }
    }
  }

  const handleUploadPhoto = async (file: File) => {
    setPhotoError(null)
    setPhotoSuccess(null)
    try {
      const updated = await uploadPhotoMutation.mutateAsync(file)
      setSyncedBundle(updated)
      setPhotoSuccess('Profile photo updated.')
    } catch (err) {
      setPhotoError(
        err instanceof Error ? err.message : 'Unable to upload profile photo right now.',
      )
      throw err
    }
  }

  const handleRemovePhoto = async () => {
    setPhotoError(null)
    setPhotoSuccess(null)
    try {
      const updated = await removePhotoMutation.mutateAsync()
      setSyncedBundle(updated)
      setPhotoSuccess('Profile photo removed.')
    } catch (err) {
      setPhotoError(
        err instanceof Error ? err.message : 'Unable to remove profile photo right now.',
      )
      throw err
    }
  }

  const handleSaveEditor = async () => {
    if (!editorDraft || editorMutation.isPending) return
    setSectionError(null)
    setSectionSuccess(null)
    try {
      const saved = await editorMutation.mutateAsync(editorDraft)
      setEditorDraft(saved)
      setSectionSuccess('Editor preferences saved and applied.')
    } catch (err) {
      setSectionError(
        err instanceof Error ? err.message : 'Unable to save editor preferences.',
      )
    }
  }

  const handleSaveWorkspace = async () => {
    if (!workspaceDraft || workspaceMutation.isPending) return
    setSectionError(null)
    setSectionSuccess(null)
    try {
      const saved = await workspaceMutation.mutateAsync(workspaceDraft)
      setWorkspaceDraft(saved)
      setSectionSuccess('Workspace defaults saved for future workspaces.')
    } catch (err) {
      setSectionError(
        err instanceof Error ? err.message : 'Unable to save workspace defaults.',
      )
    }
  }

  const handleSaveNotifications = async () => {
    if (!notificationDraft || notificationMutation.isPending) return
    setSectionError(null)
    setSectionSuccess(null)
    try {
      const saved = await notificationMutation.mutateAsync(notificationDraft)
      setNotificationDraft(saved)
      setSectionSuccess('Notification preferences updated.')
    } catch (err) {
      setSectionError(
        err instanceof Error ? err.message : 'Unable to save notification preferences.',
      )
    }
  }

  const handleSaveAppearance = async () => {
    if (!appearanceDraft || appearanceMutation.isPending) return
    setSectionError(null)
    setSectionSuccess(null)
    try {
      const saved = await appearanceMutation.mutateAsync(appearanceDraft)
      setAppearanceDraft(saved)
      setSectionSuccess('Appearance settings saved and applied globally.')
    } catch (err) {
      setSectionError(
        err instanceof Error ? err.message : 'Unable to save appearance preferences.',
      )
    }
  }

  const handleSavePrivacy = async () => {
    if (!privacyDraft || privacyMutation.isPending) return
    setSectionError(null)
    setSectionSuccess(null)
    try {
      const saved = await privacyMutation.mutateAsync(privacyDraft)
      setPrivacyDraft(saved)
      setSectionSuccess('Privacy settings saved and enforced.')
    } catch (err) {
      setSectionError(
        err instanceof Error ? err.message : 'Unable to save privacy settings.',
      )
    }
  }

  const handlePreviewAppearanceChange = (next: AppearancePreferences) => {
    setAppearanceDraft(next)
    const resolvedTheme = applyAppearancePreferences(next, {
      persistThemeCache: false,
    })
    useSettingsStore.setState({ appearance: next, resolvedTheme })
  }

  return (
    <div className="space-y-6">
      <header className="border-b border-border pb-5">
        <p className="font-mono text-[11px] uppercase tracking-wider text-ink-subtle">
          Sync Engine / Settings
        </p>
        <h1 className="mt-1 text-2xl font-semibold tracking-tight text-ink">
          Settings
        </h1>
        <p className="mt-1 text-sm text-ink-muted">
          Manage your account, editor experience, workspace defaults, and security preferences.
        </p>
      </header>

      {isLoading ? (
        <div className="grid grid-cols-1 gap-6 lg:grid-cols-4" role="status">
          <div className="h-64 animate-pulse rounded-lg border border-border bg-surface" />
          <div className="h-96 animate-pulse rounded-lg border border-border bg-surface lg:col-span-3" />
          <span className="sr-only">Loading user settings...</span>
        </div>
      ) : isError || !bundle ? (
        <Card className="p-6">
          <div role="alert" className="space-y-3">
            <div className="flex items-center gap-2 text-sm font-medium text-red-300">
              <AlertCircle className="h-4 w-4 shrink-0" aria-hidden="true" />
              <span>Failed to load your settings.</span>
            </div>
            <p className="text-xs text-ink-muted">
              {error instanceof Error
                ? error.message
                : 'Unable to fetch user preferences right now.'}
            </p>
            <Button
              type="button"
              variant="secondary"
              size="sm"
              leadingIcon={<RefreshCw className="h-3.5 w-3.5" />}
              onClick={() => void refetch()}
            >
              Retry
            </Button>
          </div>
        </Card>
      ) : (
        <div className="grid grid-cols-1 gap-6 lg:grid-cols-4">
          <nav
            aria-label="Settings categories"
            className="flex gap-1.5 overflow-x-auto pb-1 lg:flex-col lg:overflow-visible lg:pb-0"
          >
            {CATEGORIES.map(({ id, label, Icon }) => {
              const selected = activeCategory === id
              const isDirty = dirtyByCategory[id]
              return (
                <button
                  key={id}
                  type="button"
                  aria-current={selected ? 'page' : undefined}
                  onClick={() => switchCategory(id)}
                  className={`flex shrink-0 items-center justify-between gap-2.5 rounded-md border px-3 py-2 text-left text-xs font-medium transition-colors ${
                    selected
                      ? 'border-accent/50 bg-accent-soft text-ink'
                      : 'border-transparent text-ink-muted hover:border-border hover:bg-surface hover:text-ink'
                  }`}
                >
                  <span className="flex items-center gap-2.5">
                    <Icon
                      className={`h-4 w-4 shrink-0 ${
                        selected ? 'text-accent' : 'text-ink-subtle'
                      }`}
                      aria-hidden="true"
                    />
                    <span className="whitespace-nowrap">{label}</span>
                  </span>
                  {isDirty && (
                    <span
                      aria-label="Unsaved changes"
                      className="h-1.5 w-1.5 shrink-0 rounded-full bg-amber-400"
                    />
                  )}
                </button>
              )
            })}
          </nav>

          <div className="min-w-0 lg:col-span-3">
            {activeCategory === 'account' && profileDraft && (
              <AccountSettingsSection
                profile={bundle.profile}
                draft={profileDraft}
                onChange={setProfileDraft}
                onSave={() => void handleSaveProfile()}
                onReset={() => resetCategoryDraft('account')}
                onUploadPhoto={handleUploadPhoto}
                onRemovePhoto={handleRemovePhoto}
                hasChanges={dirtyByCategory.account}
                isSaving={profileMutation.isPending}
                isPhotoSaving={
                  uploadPhotoMutation.isPending || removePhotoMutation.isPending
                }
                saveError={sectionError}
                saveSuccess={sectionSuccess}
                photoError={photoError}
                photoSuccess={photoSuccess}
                validationErrors={profileFieldErrors}
              />
            )}

            {activeCategory === 'editor' && editorDraft && (
              <EditorSettingsSection
                draft={editorDraft}
                onChange={setEditorDraft}
                onSave={() => void handleSaveEditor()}
                onReset={() => resetCategoryDraft('editor')}
                hasChanges={dirtyByCategory.editor}
                isSaving={editorMutation.isPending}
                saveError={sectionError}
                saveSuccess={sectionSuccess}
              />
            )}

            {activeCategory === 'workspace' && workspaceDraft && (
              <WorkspaceSettingsSection
                draft={workspaceDraft}
                onChange={setWorkspaceDraft}
                onSave={() => void handleSaveWorkspace()}
                onReset={() => resetCategoryDraft('workspace')}
                hasChanges={dirtyByCategory.workspace}
                isSaving={workspaceMutation.isPending}
                saveError={sectionError}
                saveSuccess={sectionSuccess}
              />
            )}

            {activeCategory === 'notifications' && notificationDraft && (
              <NotificationSettingsSection
                draft={notificationDraft}
                onChange={setNotificationDraft}
                onSave={() => void handleSaveNotifications()}
                onReset={() => resetCategoryDraft('notifications')}
                hasChanges={dirtyByCategory.notifications}
                isSaving={notificationMutation.isPending}
                saveError={sectionError}
                saveSuccess={sectionSuccess}
              />
            )}

            {activeCategory === 'appearance' && appearanceDraft && (
              <AppearanceSettingsSection
                draft={appearanceDraft}
                onChange={handlePreviewAppearanceChange}
                onSave={() => void handleSaveAppearance()}
                onReset={() => resetCategoryDraft('appearance')}
                hasChanges={dirtyByCategory.appearance}
                isSaving={appearanceMutation.isPending}
                saveError={sectionError}
                saveSuccess={sectionSuccess}
              />
            )}

            {activeCategory === 'privacy' && privacyDraft && (
              <PrivacySecuritySection
                draft={privacyDraft}
                onChange={setPrivacyDraft}
                onSavePrivacy={() => void handleSavePrivacy()}
                onResetPrivacy={() => resetCategoryDraft('privacy')}
                hasPrivacyChanges={dirtyByCategory.privacy}
                isSavingPrivacy={privacyMutation.isPending}
                privacyError={sectionError}
                privacySuccess={sectionSuccess}
              />
            )}
          </div>
        </div>
      )}

      <ConfirmDialog
        open={pendingCategorySwitch !== null}
        title="Discard unsaved changes?"
        description="You have unsaved edits in this settings section. Switching categories now will discard your draft changes."
        confirmLabel="Discard changes"
        onConfirm={handleConfirmDiscardAndSwitch}
        onClose={() => setPendingCategorySwitch(null)}
      />
    </div>
  )
}
