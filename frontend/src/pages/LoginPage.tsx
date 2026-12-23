import { Lock, Mail } from 'lucide-react'
import type { FormEvent } from 'react'
import { useEffect, useState } from 'react'
import { Link, useLocation, useNavigate, useSearchParams } from 'react-router-dom'
import { BrandLockup } from '../components/ui/BrandLockup'
import { Button } from '../components/ui/Button'
import { Card } from '../components/ui/Card'
import { Input } from '../components/ui/Input'
import { ApiClientError } from '../services/apiClient'
import { authService } from '../services/authService'
import { notifySuccess } from '../utils/toast'

interface LocationState {
  from?: { pathname?: string; search?: string }
  registeredMessage?: string
}

export function LoginPage() {
  const navigate = useNavigate()
  const location = useLocation()
  const [searchParams] = useSearchParams()
  const state = (location.state as LocationState | null) ?? null

  const [email, setEmail] = useState('')
  const [password, setPassword] = useState('')
  const [fieldErrors, setFieldErrors] = useState<Record<string, string>>({})
  const [formError, setFormError] = useState<string | null>(null)
  const [isSubmitting, setIsSubmitting] = useState(false)

  useEffect(() => {
    document.title = 'Sync Engine'
  }, [])

  const validate = (): boolean => {
    const errors: Record<string, string> = {}
    const trimmedEmail = email.trim()

    if (!trimmedEmail) {
      errors.email = 'Email is required'
    } else if (!/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(trimmedEmail)) {
      errors.email = 'Enter a valid email address'
    }

    if (!password) {
      errors.password = 'Password is required'
    }

    setFieldErrors(errors)
    return Object.keys(errors).length === 0
  }

  const handleSubmit = async (event: FormEvent<HTMLFormElement>) => {
    event.preventDefault()
    setFormError(null)
    if (!validate()) return

    setIsSubmitting(true)
    try {
      await authService.login({ email: email.trim(), password })
      const rawStateTarget = state?.from?.pathname
        ? `${state.from.pathname}${state.from.search ?? ''}`
        : null
      const rawQueryRedirect = searchParams.get('redirect')
      const rawRedirect = rawStateTarget ?? rawQueryRedirect
      const safeRedirect =
        typeof rawRedirect === 'string' &&
        rawRedirect.startsWith('/') &&
        !rawRedirect.startsWith('//') &&
        !rawRedirect.includes('://')
          ? rawRedirect
          : '/dashboard'
      notifySuccess('Signed in to Sync Engine.')
      navigate(safeRedirect, { replace: true })
    } catch (error) {
      if (error instanceof ApiClientError) {
        if (error.validationErrors) {
          setFieldErrors(error.validationErrors)
        }
        setFormError(error.message)
      } else {
        setFormError('Unable to sign in right now. Please try again.')
      }
    } finally {
      setIsSubmitting(false)
    }
  }

  return (
    <div className="flex min-h-dvh flex-col items-center justify-center bg-canvas px-4 py-10 text-ink">
      <div className="w-full max-w-md space-y-6">
        <div className="flex flex-col items-center gap-2 text-center">
          <BrandLockup size="md" />
          <h1 className="mt-2 text-xl font-semibold tracking-tight text-ink">
            Sign in to Sync Engine
          </h1>
          <p className="text-xs text-ink-muted">
            Access your collaborative development workspace
          </p>
        </div>

        <Card>
          {state?.registeredMessage && !formError && (
            <div
              role="status"
              className="mb-4 rounded-md border border-emerald-500/30 bg-emerald-500/10 px-3 py-2 text-xs text-emerald-300"
            >
              {state.registeredMessage}
            </div>
          )}

          {formError && (
            <div
              role="alert"
              className="mb-4 rounded-md border border-red-500/40 bg-red-500/10 px-3 py-2 text-xs text-red-300"
            >
              {formError}
            </div>
          )}

          <form onSubmit={handleSubmit} noValidate className="space-y-4">
            <Input
              label="Email"
              type="email"
              name="email"
              autoComplete="email"
              placeholder="developer@example.com"
              value={email}
              onChange={(e) => setEmail(e.target.value)}
              error={fieldErrors.email}
              leadingIcon={<Mail className="h-4 w-4" />}
              required
            />

            <Input
              label="Password"
              type="password"
              name="password"
              autoComplete="current-password"
              placeholder="Enter your password"
              value={password}
              onChange={(e) => setPassword(e.target.value)}
              error={fieldErrors.password}
              leadingIcon={<Lock className="h-4 w-4" />}
              required
            />

            <Button
              type="submit"
              variant="primary"
              className="w-full"
              disabled={isSubmitting}
            >
              {isSubmitting ? 'Signing in...' : 'Sign in'}
            </Button>
          </form>
        </Card>

        <p className="text-center text-xs text-ink-muted">
          Don&apos;t have an account?{' '}
          <Link
            to="/register"
            state={state ?? undefined}
            className="font-medium text-accent hover:underline"
          >
            Create an account
          </Link>
        </p>
      </div>
    </div>
  )
}
