interface BrandLockupProps {
  size?: 'sm' | 'md'
  className?: string
}

/**
 * Unified top-left Sync Engine brand identity pairing the square emblem inside the
 * rounded-square container with the horizontal wordmark image.
 */
export function BrandLockup({ size = 'sm', className = '' }: BrandLockupProps) {
  const boxSizeClass = size === 'md' ? 'h-8 w-8' : 'h-7 w-7'
  const wordmarkHeightClass = size === 'md' ? 'h-[22px]' : 'h-5'

  return (
    <div className={`flex items-center gap-2.5 ${className}`.trim()}>
      <span
        className={`flex ${boxSizeClass} shrink-0 items-center justify-center overflow-hidden rounded-md border border-accent/30 bg-accent-soft p-0.5`}
        aria-hidden="true"
      >
        <img
          src="/brand-logo.png"
          alt=""
          className="h-full w-full object-contain"
        />
      </span>
      <img
        src="/brand-wordmark.png"
        alt="Sync Engine"
        className={`${wordmarkHeightClass} w-auto max-w-[140px] shrink-0 object-contain`}
      />
    </div>
  )
}
