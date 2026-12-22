export interface AuthUser {
  id: string
  username: string
  email: string
  createdAt: string
  displayName?: string
  bio?: string
  avatarId?: string
  profilePhotoUrl?: string | null
}

export interface AuthResponseData {
  accessToken: string
  tokenType: string
  expiresIn: number
  user: AuthUser
}

export interface RegisterRequestPayload {
  username: string
  email: string
  password: string
  confirmPassword: string
}

export interface LoginRequestPayload {
  email: string
  password: string
}

export interface BackendErrorResponse {
  success: boolean
  status: number
  error: string
  message: string
  path?: string
  validationErrors?: Record<string, string>
  timestamp?: string
}
