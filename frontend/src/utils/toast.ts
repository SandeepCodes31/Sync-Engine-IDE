import { toast, type Id, type ToastOptions } from 'react-toastify'

export const DEFAULT_TOAST_AUTO_CLOSE_MS = 10_000

const baseOptions: ToastOptions = {
  position: 'top-right',
  autoClose: DEFAULT_TOAST_AUTO_CLOSE_MS,
  hideProgressBar: false,
  closeOnClick: true,
  pauseOnHover: true,
  pauseOnFocusLoss: true,
  draggable: true,
  theme: 'dark',
}

function resolveToastId(variant: string, message: string, explicitId?: Id): Id {
  if (explicitId !== undefined) {
    return explicitId
  }
  const normalized = message.trim().slice(0, 120)
  return `${variant}:${normalized}`
}

function emitToast(
  variant: 'success' | 'error' | 'warning' | 'info',
  message: string,
  options?: ToastOptions,
): Id | undefined {
  const trimmed = message.trim()
  if (!trimmed) {
    return undefined
  }

  const toastId = resolveToastId(variant, trimmed, options?.toastId)
  const mergedOptions: ToastOptions = {
    ...baseOptions,
    ...options,
    toastId,
  }

  if (toast.isActive(toastId)) {
    toast.update(toastId, {
      ...mergedOptions,
      render: trimmed,
      type: variant,
      isLoading: false,
    })
    return toastId
  }

  return toast[variant](trimmed, mergedOptions)
}

export function notifySuccess(message: string, options?: ToastOptions): Id | undefined {
  return emitToast('success', message, options)
}

export function notifyError(message: string, options?: ToastOptions): Id | undefined {
  return emitToast('error', message, options)
}

export function notifyWarning(message: string, options?: ToastOptions): Id | undefined {
  return emitToast('warning', message, options)
}

export function notifyInfo(message: string, options?: ToastOptions): Id | undefined {
  return emitToast('info', message, options)
}

export function dismissToast(id?: Id): void {
  toast.dismiss(id)
}
