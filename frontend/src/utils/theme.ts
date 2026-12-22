import {
  AVATAR_PRESETS,
  type AppearancePreferences,
  type AvatarPresetId,
  type EditorThemePreference,
} from '../types/settings'

const THEME_CACHE_KEY = 'sync_engine_theme_prefs'

export function resolveSystemTheme(): 'dark' | 'light' {
  if (typeof window === 'undefined' || typeof window.matchMedia !== 'function') {
    return 'dark'
  }
  return window.matchMedia('(prefers-color-scheme: light)').matches ? 'light' : 'dark'
}

export function resolveEffectiveTheme(theme: AppearancePreferences['theme']): 'dark' | 'light' {
  if (theme === 'light') return 'light'
  if (theme === 'system') return resolveSystemTheme()
  return 'dark'
}

export function resolveMonacoTheme(
  editorTheme: EditorThemePreference,
  resolvedAppTheme: 'dark' | 'light',
): 'vs-dark' | 'vs' | 'hc-black' {
  if (editorTheme === 'vs-dark' || editorTheme === 'vs' || editorTheme === 'hc-black') {
    return editorTheme
  }
  return resolvedAppTheme === 'light' ? 'vs' : 'vs-dark'
}

export function applyAppearancePreferences(
  appearance: AppearancePreferences,
  options: { persistThemeCache?: boolean } = {},
): 'dark' | 'light' {
  const resolved = resolveEffectiveTheme(appearance.theme)
  if (typeof document !== 'undefined') {
    const root = document.documentElement
    root.dataset.theme = resolved
    root.dataset.density = appearance.uiDensity
    root.dataset.reducedMotion = appearance.reducedMotion ? 'true' : 'false'

    const colorSchemeMeta = document.querySelector('meta[name="color-scheme"]')
    if (colorSchemeMeta) {
      colorSchemeMeta.setAttribute('content', resolved)
    }
  }

  if (options.persistThemeCache && typeof localStorage !== 'undefined') {
    try {
      localStorage.setItem(
        THEME_CACHE_KEY,
        JSON.stringify({
          theme: appearance.theme,
          resolved,
          uiDensity: appearance.uiDensity,
          reducedMotion: appearance.reducedMotion,
        }),
      )
    } catch {
      // Ignore storage quota errors in restricted environments
    }
  }
  return resolved
}

export function getAvatarSwatchClass(avatarId?: string | null): string {
  const preset = AVATAR_PRESETS.find((item) => item.id === (avatarId as AvatarPresetId))
  return preset?.swatchClass ?? AVATAR_PRESETS[0].swatchClass
}

export function getPasswordStrength(password: string): {
  score: 0 | 1 | 2 | 3 | 4
  label: string
  toneClass: string
} {
  if (!password) {
    return { score: 0, label: 'Enter a password', toneClass: 'text-ink-subtle' }
  }
  let score = 0
  if (password.length >= 8) score++
  if (password.length >= 12) score++
  if (/[A-Z]/.test(password) && /[a-z]/.test(password)) score++
  if (/\d/.test(password) && /[^A-Za-z0-9]/.test(password)) score++

  const clamped = Math.min(4, Math.max(1, score)) as 1 | 2 | 3 | 4
  switch (clamped) {
    case 1:
      return { score: 1, label: 'Weak', toneClass: 'text-red-400' }
    case 2:
      return { score: 2, label: 'Fair', toneClass: 'text-amber-300' }
    case 3:
      return { score: 3, label: 'Good', toneClass: 'text-sky-300' }
    case 4:
      return { score: 4, label: 'Strong', toneClass: 'text-emerald-300' }
  }
}

export function playSubtleNotificationTone(): void {
  if (typeof window === 'undefined') return
  const AudioCtx =
    window.AudioContext ||
    (window as unknown as { webkitAudioContext?: typeof AudioContext }).webkitAudioContext
  if (!AudioCtx) return
  try {
    const ctx = new AudioCtx()
    const osc = ctx.createOscillator()
    const gain = ctx.createGain()
    osc.type = 'sine'
    osc.frequency.value = 587.33
    gain.gain.value = 0.03
    osc.connect(gain)
    gain.connect(ctx.destination)
    osc.start()
    osc.stop(ctx.currentTime + 0.09)
  } catch {
    // Browser autoplay policies may block sound without direct gesture
  }
}
