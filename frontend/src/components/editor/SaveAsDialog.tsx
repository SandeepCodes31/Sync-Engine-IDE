import type { FormEvent } from 'react'
import { useState } from 'react'
import { Button } from '../ui/Button'
import { Dialog } from '../ui/Dialog'
import { Input } from '../ui/Input'

interface SaveAsDialogProps {
  open: boolean
  defaultName: string
  parentPath: string | null
  isPending: boolean
  errorMessage: string | null
  onSubmit: (newName: string) => Promise<void>
  onClose: () => void
}

export function SaveAsDialog({
  open,
  defaultName,
  parentPath,
  isPending,
  errorMessage,
  onSubmit,
  onClose,
}: SaveAsDialogProps) {
  return (
    <Dialog open={open} title="Save File As" onClose={onClose}>
      {open ? (
        <SaveAsForm
          key={defaultName}
          defaultName={defaultName}
          parentPath={parentPath}
          isPending={isPending}
          errorMessage={errorMessage}
          onSubmit={onSubmit}
          onClose={onClose}
        />
      ) : null}
    </Dialog>
  )
}

function SaveAsForm({
  defaultName,
  parentPath,
  isPending,
  errorMessage,
  onSubmit,
  onClose,
}: Omit<SaveAsDialogProps, 'open'>) {
  const [name, setName] = useState(() => {
    const dot = defaultName.lastIndexOf('.')
    return dot > 0
      ? `${defaultName.slice(0, dot)}-copy${defaultName.slice(dot)}`
      : `${defaultName}-copy`
  })
  const [localError, setLocalError] = useState<string | null>(null)

  const handleSubmit = async (e: FormEvent) => {
    e.preventDefault()
    const trimmed = name.trim()
    if (!trimmed) {
      setLocalError('File name is required.')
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
        Target folder:{' '}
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
        label="New file name"
        value={name}
        onChange={(e) => setName(e.target.value)}
        autoFocus
        required
      />
      <div className="flex items-center justify-end gap-2">
        <Button type="button" variant="secondary" onClick={onClose} disabled={isPending}>
          Cancel
        </Button>
        <Button type="submit" variant="primary" disabled={isPending}>
          {isPending ? 'Saving...' : 'Save As'}
        </Button>
      </div>
    </form>
  )
}
