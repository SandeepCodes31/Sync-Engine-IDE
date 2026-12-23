import { Lock, Mail, User } from 'lucide-react'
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
}

export function RegistrationPage() {
  const navigate = useNavigate()
  const location = useLocation()
  const [searchParams] = useSearchParams()
  const state = (location.state as LocationState | null) ?? null

  const [username, setUsername] = useState('')
  const [email, setEmail] = useState('')
  const [password, setPassword] = useState('')
  const [confirmPassword, setConfirmPassword] = useState('')
  const [fieldErrors, setFieldErrors] = useState<Record<string, string>>({})
  const [formError, setFormError] = useState<string | null>(null)
  const [isSubmitting, setIsSubmitting] = useState(false)

  useEffect(() => {
    document.title = 'Sync Engine'
  }, [])

  const validate = (): boolean => {
    const errors: Record<string, string> = {}
    const trimmedUsername = username.trim()
    const trimmedEmail = email.trim()

    if (!trimmedUsername) {
      errors.username = 'Username is required'
    } else if (trimmedUsername.length < 3 || trimmedUsername.length > 30) {
      errors.username = 'Username must be between 3 and 30 characters'
    } else if (!/^[a-zA-Z0-9_-]+$/.test(trimmedUsername)) {
      errors.username =
        'Username can only contain letters, numbers, underscores, and hyphens'
    }

    if (!trimmedEmail) {
      errors.email = 'Email is required'
    } else if (!/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(trimmedEmail)) {
      errors.email = 'Enter a valid email address'
    }

    if (!password) {
      errors.password = 'Password is required'
    } else if (password.length < 8 || password.length > 72) {
      errors.password = 'Password must be between 8 and 72 characters'
    }

    if (!confirmPassword) {
      errors.confirmPassword = 'Confirm your password'
    } else if (password !== confirmPassword) {
      errors.confirmPassword = 'Passwords do not match'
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
      await authService.register({
        username: username.trim(),
        email: email.trim(),
        password,
        confirmPassword,
      })
      const redirectParam = searchParams.get('redirect')
      notifySuccess('Account created successfully. Sign in to continue.')
      navigate('/login', {
        replace: true,
        state: {
          from:
            state?.from ??
            (redirectParam && redirectParam.startsWith('/') && !redirectParam.startsWith('//')
              ? { pathname: redirectParam }
              : undefined),
          registeredMessage: 'Account created successfully. Sign in to continue.',
        },
      })
    } catch (error) {
      if (error instanceof ApiClientError) {
        if (error.validationErrors) {
          setFieldErrors(error.validationErrors)
        }
        setFormError(error.message)
      } else {
        setFormError('Unable to create account right now. Please try again.')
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
            Create your account
          </h1>
          <p className="text-xs text-ink-muted">
            Start building in your distributed collaborative workspace
          </p>
        </div>

        <Card>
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
              label="Username"
              type="text"
              name="username"
              autoComplete="username"
              hint="3-30 characters: letters, numbers, underscores, or hyphens"
              placeholder="dev_user"
              value={username}
              onChange={(e) => setUsername(e.target.value)}
              error={fieldErrors.username}
              leadingIcon={<User className="h-4 w-4" />}
              required
            />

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
              autoComplete="new-password"
              hint="Minimum 8 characters"
              placeholder="Create a password"
              value={password}
              onChange={(e) => setPassword(e.target.value)}
              error={fieldErrors.password}
              leadingIcon={<Lock className="h-4 w-4" />}
              required
            />

            <Input
              label="Confirm password"
              type="password"
              name="confirmPassword"
              autoComplete="new-password"
              placeholder="Repeat your password"
              value={confirmPassword}
              onChange={(e) => setConfirmPassword(e.target.value)}
              error={fieldErrors.confirmPassword}
              leadingIcon={<Lock className="h-4 w-4" />}
              required
            />

            <Button
              type="submit"
              variant="primary"
              className="w-full"
              disabled={isSubmitting}
            >
              {isSubmitting ? 'Creating account...' : 'Create account'}
            </Button>
          </form>
        </Card>

        <p className="text-center text-xs text-ink-muted">
          Already have an account?{' '}
          <Link
            to="/login"
            state={state ?? undefined}
            className="font-medium text-accent hover:underline"
          >
            Sign in
          </Link>
        </p>
      </div>
    </div>
  )
}
