import type { FormEvent } from 'react'
import { useState } from 'react'
import type { WorkspaceFileType } from '../../types/editor'
import { Button } from '../ui/Button'
import { Dialog } from '../ui/Dialog'
import { Input } from '../ui/Input'

interface CreateItemDialogProps {
  open: boolean
  itemType: WorkspaceFileType
  parentPath: string | null
  isPending: boolean
  errorMessage: string | null
  onSubmit: (name: string) => Promise<void>
  onClose: () => void
}

export function CreateItemDialog(props: CreateItemDialogProps) {
  return (
    <Dialog
      open={props.open}
      title={props.itemType === 'FILE' ? 'Create New File' : 'Create New Folder'}
      onClose={props.onClose}
    >
      {props.open ? (
        <CreateItemForm
          key={`${props.itemType}-${props.parentPath ?? 'root'}`}
          {...props}
        />
      ) : null}
    </Dialog>
  )
}

function CreateItemForm({
  itemType,
  parentPath,
  isPending,
  errorMessage,
  onSubmit,
  onClose,
}: CreateItemDialogProps) {
  const [name, setName] = useState('')
  const [localError, setLocalError] = useState<string | null>(null)

  const handleSubmit = async (e: FormEvent<HTMLFormElement>) => {
    e.preventDefault()
    const trimmed = name.trim()
    if (!trimmed) {
      setLocalError(
        `${itemType === 'FILE' ? 'File' : 'Folder'} name is required.`,
      )
      return
    }
    if (
      trimmed === '.' ||
      trimmed === '..' ||
      trimmed.includes('..') ||
      /[/\\]/.test(trimmed)
    ) {
      setLocalError('Name cannot contain path separators or "..".')
      return
    }
    setLocalError(null)
    await onSubmit(trimmed)
  }

  const displayedError = localError || errorMessage

  return (
    <form onSubmit={(e) => void handleSubmit(e)} className="space-y-4">
      <p className="text-xs text-ink-muted">
        Location:{' '}
        <code className="rounded bg-canvas px-1.5 py-0.5 font-mono text-ink">
          {parentPath || '/ (workspace root)'}
        </code>
      </p>

      {displayedError && (
        <div
          role="alert"
          className="rounded-md border border-red-500/40 bg-red-500/10 px-3 py-2 text-xs text-red-300"
        >
          {displayedError}
        </div>
      )}

      <Input
        label={itemType === 'FILE' ? 'File name' : 'Folder name'}
        placeholder={
          itemType === 'FILE' ? 'e.g., App.tsx or Main.java' : 'e.g., src'
        }
        value={name}
        onChange={(e) => setName(e.target.value)}
        autoFocus
        required
      />

      <div className="flex items-center justify-end gap-2 pt-1">
        <Button
          type="button"
          variant="secondary"
          onClick={onClose}
          disabled={isPending}
        >
          Cancel
        </Button>
        <Button type="submit" variant="primary" disabled={isPending}>
          {isPending
            ? 'Creating...'
            : itemType === 'FILE'
              ? 'Create File'
              : 'Create Folder'}
        </Button>
      </div>
    </form>
  )
}

interface RenameItemDialogProps {
  open: boolean
  currentName: string
  itemType: WorkspaceFileType
  isPending: boolean
  errorMessage: string | null
  onSubmit: (newName: string) => Promise<void>
  onClose: () => void
}

export function RenameItemDialog(props: RenameItemDialogProps) {
  return (
    <Dialog
      open={props.open}
      title={props.itemType === 'FILE' ? 'Rename File' : 'Rename Folder'}
      onClose={props.onClose}
    >
      {props.open ? (
        <RenameItemForm key={props.currentName} {...props} />
      ) : null}
    </Dialog>
  )
}

function RenameItemForm({
  currentName,
  isPending,
  errorMessage,
  onSubmit,
  onClose,
}: RenameItemDialogProps) {
  const [name, setName] = useState(currentName)
  const [localError, setLocalError] = useState<string | null>(null)

  const handleSubmit = async (e: FormEvent<HTMLFormElement>) => {
    e.preventDefault()
    const trimmed = name.trim()
    if (!trimmed) {
      setLocalError('Name is required.')
      return
    }
    if (
      trimmed === '.' ||
      trimmed === '..' ||
      trimmed.includes('..') ||
      /[/\\]/.test(trimmed)
    ) {
      setLocalError('Name cannot contain path separators or "..".')
      return
    }
    if (trimmed === currentName) {
      onClose()
      return
    }
    setLocalError(null)
    await onSubmit(trimmed)
  }

  const displayedError = localError || errorMessage

  return (
    <form onSubmit={(e) => void handleSubmit(e)} className="space-y-4">
      {displayedError && (
        <div
          role="alert"
          className="rounded-md border border-red-500/40 bg-red-500/10 px-3 py-2 text-xs text-red-300"
        >
          {displayedError}
        </div>
      )}

      <Input
        label="New name"
        value={name}
        onChange={(e) => setName(e.target.value)}
        autoFocus
        required
      />

      <div className="flex items-center justify-end gap-2 pt-1">
        <Button
          type="button"
          variant="secondary"
          onClick={onClose}
          disabled={isPending}
        >
          Cancel
        </Button>
        <Button type="submit" variant="primary" disabled={isPending}>
          {isPending ? 'Renaming...' : 'Rename'}
        </Button>
      </div>
    </form>
  )
}
