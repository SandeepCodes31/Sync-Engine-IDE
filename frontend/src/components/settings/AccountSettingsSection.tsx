import { Camera, Lock, ShieldCheck, Trash2, Upload } from 'lucide-react'
import { useEffect, useId, useRef, useState, type ChangeEvent } from 'react'
import type {
  AccountProfile,
  UpdateProfilePayload,
} from '../../types/settings'
import { formatShortDate } from '../../utils/date'
import { Avatar } from '../ui/Avatar'
import { Badge } from '../ui/Badge'
import { Button } from '../ui/Button'
import { Input } from '../ui/Input'
import { SettingsSectionShell } from './SettingsSectionShell'

const MAX_PHOTO_BYTES = 2 * 1024 * 1024
const ALLOWED_MIME_TYPES = new Set(['image/jpeg', 'image/jpg', 'image/png', 'image/webp'])
const ALLOWED_EXTENSION_RE = /\.(jpe?g|png|webp)$/i

interface AccountSettingsSectionProps {
  profile: AccountProfile
  draft: UpdateProfilePayload
  onChange: (next: UpdateProfilePayload) => void
  onSave: () => void
  onReset: () => void
  onUploadPhoto: (file: File) => Promise<void>
  onRemovePhoto: () => Promise<void>
  hasChanges: boolean
  isSaving: boolean
  isPhotoSaving: boolean
  saveError: string | null
  saveSuccess: string | null
  photoError: string | null
  photoSuccess: string | null
  validationErrors?: Record<string, string>
}

export function AccountSettingsSection({
  profile,
  draft,
  onChange,
  onSave,
  onReset,
  onUploadPhoto,
  onRemovePhoto,
  hasChanges,
  isSaving,
  isPhotoSaving,
  saveError,
  saveSuccess,
  photoError,
  photoSuccess,
  validationErrors = {},
}: AccountSettingsSectionProps) {
  const bioId = useId()
  const bioErrorId = useId()
  const fileInputRef = useRef<HTMLInputElement>(null)
  const [stagedPhoto, setStagedPhoto] = useState<{
    file: File
    previewUrl: string
  } | null>(null)
  const [localPhotoError, setLocalPhotoError] = useState<string | null>(null)

  const selectedFile = stagedPhoto?.file ?? null
  const previewUrl = stagedPhoto?.previewUrl ?? null

  useEffect(() => {
    return () => {
      if (previewUrl) {
        URL.revokeObjectURL(previewUrl)
      }
    }
  }, [previewUrl])

  const previewLabel = (draft.displayName.trim() || profile.username || 'U')
    .slice(0, 2)
    .toUpperCase()

  const handleFileSelected = (event: ChangeEvent<HTMLInputElement>) => {
    const file = event.target.files?.[0] ?? null
    event.target.value = ''
    if (!file) return

    const hasAllowedType = file.type ? ALLOWED_MIME_TYPES.has(file.type.toLowerCase()) : false
    const hasAllowedExt = ALLOWED_EXTENSION_RE.test(file.name)
    if (!hasAllowedType && !hasAllowedExt) {
      setStagedPhoto(null)
      setLocalPhotoError('Please choose a valid JPG, JPEG, PNG, or WebP image.')
      return
    }
    if (file.type && !hasAllowedType) {
      setStagedPhoto(null)
      setLocalPhotoError('Unsupported file format. Allowed formats: JPG, JPEG, PNG, WebP.')
      return
    }
    if (file.size > MAX_PHOTO_BYTES) {
      setStagedPhoto(null)
      setLocalPhotoError('Profile photo must be 2 MB or smaller.')
      return
    }

    setLocalPhotoError(null)
    setStagedPhoto({ file, previewUrl: URL.createObjectURL(file) })
  }

  const handleConfirmUpload = async () => {
    if (!selectedFile || isPhotoSaving) return
    try {
      await onUploadPhoto(selectedFile)
      setStagedPhoto(null)
      setLocalPhotoError(null)
    } catch {
      // Error surfaced via photoError prop
    }
  }

  const handleRemoveExisting = async () => {
    if (isPhotoSaving) return
    setLocalPhotoError(null)
    try {
      await onRemovePhoto()
      setStagedPhoto(null)
    } catch {
      // Error surfaced via photoError prop
    }
  }

  const effectivePhotoError = localPhotoError || photoError

  return (
    <div className="space-y-5">
      <SettingsSectionShell
        title="Profile Information"
        description="Customize your developer display name, profile photo, and short bio shown in workspaces and profile surfaces."
        hasChanges={hasChanges}
        isSaving={isSaving}
        saveError={saveError}
        saveSuccess={saveSuccess}
        onSave={onSave}
        onReset={onReset}
        saveLabel="Save profile"
      >
        <div className="space-y-3 rounded-lg border border-border bg-canvas/50 p-4">
          <div className="flex flex-col gap-4 sm:flex-row sm:items-center sm:justify-between">
            <div className="flex items-center gap-3.5">
              <Avatar
                label={previewLabel}
                size="lg"
                avatarId={draft.avatarId}
                src={previewUrl ?? profile.profilePhotoUrl}
                alt={`${draft.displayName.trim() || profile.displayName} profile photo`}
              />
              <div className="min-w-0">
                <p className="truncate text-sm font-semibold text-ink">
                  {draft.displayName.trim() || profile.displayName}
                </p>
                <p className="truncate font-mono text-xs text-ink-subtle">
                  @{profile.username}
                </p>
                <p className="mt-0.5 text-[11px] text-ink-subtle">
                  {selectedFile
                    ? `Previewing: ${selectedFile.name}`
                    : 'JPG, JPEG, PNG, or WebP · Max 2 MB'}
                </p>
              </div>
            </div>

            <div className="flex flex-wrap items-center gap-2">
              <input
                ref={fileInputRef}
                type="file"
                accept="image/jpeg,image/png,image/webp,.jpg,.jpeg,.png,.webp"
                aria-label="Select profile photo"
                onChange={handleFileSelected}
                className="hidden"
              />
              <Button
                type="button"
                variant="secondary"
                size="sm"
                disabled={isPhotoSaving}
                leadingIcon={<Camera className="h-3.5 w-3.5" />}
                onClick={() => fileInputRef.current?.click()}
              >
                {profile.profilePhotoUrl ? 'Change photo' : 'Choose photo'}
              </Button>

              {selectedFile && (
                <>
                  <Button
                    type="button"
                    variant="primary"
                    size="sm"
                    disabled={isPhotoSaving}
                    leadingIcon={<Upload className="h-3.5 w-3.5" />}
                    onClick={() => void handleConfirmUpload()}
                  >
                    {isPhotoSaving
                      ? 'Uploading...'
                      : profile.profilePhotoUrl
                        ? 'Update photo'
                        : 'Upload photo'}
                  </Button>
                  <Button
                    type="button"
                    variant="ghost"
                    size="sm"
                    disabled={isPhotoSaving}
                    onClick={() => {
                      setStagedPhoto(null)
                      setLocalPhotoError(null)
                    }}
                  >
                    Cancel
                  </Button>
                </>
              )}

              {!selectedFile && profile.profilePhotoUrl && (
                <Button
                  type="button"
                  variant="ghost"
                  size="sm"
                  disabled={isPhotoSaving}
                  leadingIcon={<Trash2 className="h-3.5 w-3.5" />}
                  onClick={() => void handleRemoveExisting()}
                  className="text-red-300 hover:bg-red-500/10 hover:text-red-200"
                >
                  Remove photo
                </Button>
              )}
            </div>
          </div>

          {effectivePhotoError && (
            <p role="alert" className="text-xs text-red-400">
              {effectivePhotoError}
            </p>
          )}
          {photoSuccess && !effectivePhotoError && (
            <p role="status" className="text-xs text-emerald-300">
              {photoSuccess}
            </p>
          )}
        </div>

        <div className="grid grid-cols-1 gap-4 sm:grid-cols-2">
          <Input
            label="Display name"
            type="text"
            value={draft.displayName}
            maxLength={50}
            error={validationErrors.displayName}
            hint="2 to 50 characters"
            onChange={(e) =>
              onChange({
                ...draft,
                displayName: e.target.value,
              })
            }
          />

          <div className="flex flex-col gap-1.5">
            <label className="text-xs font-medium text-ink-muted">
              Username handle
            </label>
            <div className="flex h-9 items-center justify-between rounded-md border border-border bg-surface/60 px-3 text-sm text-ink-muted">
              <span className="truncate font-mono">@{profile.username}</span>
              <Lock className="h-3.5 w-3.5 shrink-0 text-ink-subtle" aria-hidden="true" />
            </div>
            <p className="text-xs text-ink-subtle">
              Immutable unique handle used for mentions & invitations
            </p>
          </div>
        </div>

        <div className="flex flex-col gap-1.5">
          <div className="flex items-center justify-between">
            <label htmlFor={bioId} className="text-xs font-medium text-ink-muted">
              Developer bio <span className="text-ink-subtle">(optional)</span>
            </label>
            <span className="font-mono text-[11px] text-ink-subtle">
              {draft.bio.length}/200
            </span>
          </div>
          <textarea
            id={bioId}
            rows={3}
            maxLength={200}
            value={draft.bio}
            placeholder="Distributed systems developer working with CRDTs and real-time tools"
            aria-invalid={validationErrors.bio ? 'true' : undefined}
            aria-describedby={validationErrors.bio ? bioErrorId : undefined}
            onChange={(e) =>
              onChange({
                ...draft,
                bio: e.target.value,
              })
            }
            className={`w-full rounded-md border bg-canvas px-3 py-2 text-sm text-ink placeholder:text-ink-subtle transition-colors ${
              validationErrors.bio
                ? 'border-red-500/80 focus:border-red-400'
                : 'border-border focus:border-accent'
            }`}
          />
          {validationErrors.bio && (
            <p id={bioErrorId} className="text-xs text-red-400">
              {validationErrors.bio}
            </p>
          )}
        </div>
      </SettingsSectionShell>

      <SettingsSectionShell
        title="Account Identity"
        description="Read-only verified account metadata stored safely on Sync Engine."
        showFooterActions={false}
      >
        <dl className="grid grid-cols-1 gap-3 text-xs sm:grid-cols-2">
          <div className="rounded-lg border border-border bg-canvas/50 p-3">
            <dt className="text-ink-subtle">Verified email</dt>
            <dd className="mt-1 flex items-center justify-between gap-2 font-mono text-ink">
              <span className="truncate">{profile.email}</span>
              <Badge variant="accent">Verified</Badge>
            </dd>
          </div>

          <div className="rounded-lg border border-border bg-canvas/50 p-3">
            <dt className="text-ink-subtle">Account status</dt>
            <dd className="mt-1 flex items-center gap-1.5 font-medium text-emerald-300">
              <ShieldCheck className="h-3.5 w-3.5" aria-hidden="true" />
              <span>{profile.status}</span>
            </dd>
          </div>

          <div className="rounded-lg border border-border bg-canvas/50 p-3">
            <dt className="text-ink-subtle">Account ID</dt>
            <dd className="mt-1 truncate font-mono text-ink-muted">{profile.id}</dd>
          </div>

          <div className="rounded-lg border border-border bg-canvas/50 p-3">
            <dt className="text-ink-subtle">Member since</dt>
            <dd className="mt-1 text-ink-muted">
              {formatShortDate(profile.createdAt)}
            </dd>
          </div>
        </dl>
      </SettingsSectionShell>
    </div>
  )
}
