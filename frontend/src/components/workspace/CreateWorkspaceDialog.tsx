import type { FormEvent } from 'react'
import { useId, useState } from 'react'
import { useNavigate } from 'react-router-dom'
import { useCreateWorkspaceMutation } from '../../hooks/useWorkspaces'
import { ApiClientError } from '../../services/apiClient'
import { notifyError, notifySuccess } from '../../utils/toast'
import { Button } from '../ui/Button'
import { Dialog } from '../ui/Dialog'
import { Input } from '../ui/Input'

interface CreateWorkspaceDialogProps {
  open: boolean
  onClose: () => void
}

export function CreateWorkspaceDialog({
  open,
  onClose,
}: CreateWorkspaceDialogProps) {
  const navigate = useNavigate()
  const descriptionId = useId()
  const descriptionErrorId = useId()
  const createMutation = useCreateWorkspaceMutation()

  const [name, setName] = useState('')
  const [description, setDescription] = useState('')
  const [fieldErrors, setFieldErrors] = useState<Record<string, string>>({})
  const [formError, setFormError] = useState<string | null>(null)

  const resetAndClose = () => {
    if (createMutation.isPending) return
    setName('')
    setDescription('')
    setFieldErrors({})
    setFormError(null)
    onClose()
  }

  const validate = (): boolean => {
    const errors: Record<string, string> = {}
    const trimmedName = name.trim()
    const trimmedDescription = description.trim()

    if (!trimmedName) {
      errors.name = 'Workspace name is required'
    } else if (trimmedName.length < 2 || trimmedName.length > 80) {
      errors.name = 'Workspace name must be between 2 and 80 characters'
    }

    if (trimmedDescription.length > 500) {
      errors.description = 'Description must not exceed 500 characters'
    }

    setFieldErrors(errors)
    return Object.keys(errors).length === 0
  }

  const handleSubmit = async (event: FormEvent<HTMLFormElement>) => {
    event.preventDefault()
    if (createMutation.isPending) return
    setFormError(null)
    if (!validate()) return

    try {
      const created = await createMutation.mutateAsync({
        name: name.trim(),
        description: description.trim(),
      })
      setName('')
      setDescription('')
      setFieldErrors({})
      onClose()
      notifySuccess(`Workspace "${created.name}" created.`)
      navigate(`/workspaces/${created.id}`)
    } catch (error) {
      if (error instanceof ApiClientError) {
        if (error.validationErrors) {
          setFieldErrors(error.validationErrors)
        }
        setFormError(error.message)
        notifyError(error.message)
      } else {
        const msg = 'Unable to create workspace right now. Please try again.'
        setFormError(msg)
        notifyError(msg)
      }
    }
  }

  return (
    <Dialog open={open} title="Create Workspace" onClose={resetAndClose}>
      <form onSubmit={handleSubmit} noValidate className="space-y-4">
        {formError && (
          <div
            role="alert"
            className="rounded-md border border-red-500/40 bg-red-500/10 px-3 py-2 text-xs text-red-300"
          >
            {formError}
          </div>
        )}

        <Input
          label="Workspace name"
          type="text"
          name="name"
          placeholder="e.g. Distributed Sync Core"
          value={name}
          onChange={(e) => setName(e.target.value)}
          error={fieldErrors.name}
          autoFocus
          required
        />

        <div className="flex flex-col gap-1.5">
          <label
            htmlFor={descriptionId}
            className="text-xs font-medium text-ink-muted"
          >
            Description <span className="text-ink-subtle">(optional)</span>
          </label>
          <textarea
            id={descriptionId}
            name="description"
            rows={3}
            placeholder="Brief description of what your team is building"
            value={description}
            onChange={(e) => setDescription(e.target.value)}
            aria-invalid={fieldErrors.description ? 'true' : undefined}
            aria-describedby={
              fieldErrors.description ? descriptionErrorId : undefined
            }
            className={`w-full rounded-md border bg-canvas px-3 py-2 text-sm text-ink placeholder:text-ink-subtle transition-colors ${
              fieldErrors.description
                ? 'border-red-500/80 focus:border-red-400'
                : 'border-border focus:border-accent'
            }`}
          />
          {fieldErrors.description && (
            <p id={descriptionErrorId} className="text-xs text-red-400">
              {fieldErrors.description}
            </p>
          )}
        </div>

        <div className="flex items-center justify-end gap-2 pt-1">
          <Button
            variant="secondary"
            onClick={resetAndClose}
            disabled={createMutation.isPending}
          >
            Cancel
          </Button>
          <Button
            type="submit"
            variant="primary"
            disabled={createMutation.isPending}
          >
            {createMutation.isPending ? 'Creating...' : 'Create workspace'}
          </Button>
        </div>
      </form>
    </Dialog>
  )
}
