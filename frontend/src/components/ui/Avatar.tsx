import { useState } from 'react'
import { resolveAssetUrl } from '../../services/apiConfig'
import { getAvatarSwatchClass } from '../../utils/theme'

interface AvatarProps {
  label: string
  size?: 'sm' | 'md' | 'lg'
  avatarId?: string | null
  src?: string | null
  alt?: string
}

export function Avatar({ label, size = 'md', avatarId, src, alt }: AvatarProps) {
  const [failedSrc, setFailedSrc] = useState<string | null>(null)

  const sizeClass =
    size === 'sm'
      ? 'h-7 w-7 text-xs'
      : size === 'lg'
        ? 'h-14 w-14 text-base'
        : 'h-8 w-8 text-xs'
  const toneClass = getAvatarSwatchClass(avatarId)
  const resolvedSrc = resolveAssetUrl(src)

  if (resolvedSrc && failedSrc !== resolvedSrc) {
    return (
      <img
        src={resolvedSrc}
        alt={alt ?? label}
        onError={() => setFailedSrc(resolvedSrc)}
        className={`inline-block shrink-0 rounded-full border border-border-strong object-cover ${sizeClass}`}
      />
    )
  }

  return (
    <span
      aria-hidden="true"
      className={`inline-flex shrink-0 items-center justify-center rounded-full border font-mono font-semibold ${toneClass} ${sizeClass}`}
    >
      {label}
    </span>
  )
}
