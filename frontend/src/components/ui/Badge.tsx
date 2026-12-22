import type { ReactNode } from 'react'

type BadgeVariant = 'neutral' | 'accent' | 'planned'

interface BadgeProps {
  variant?: BadgeVariant
  children: ReactNode
  className?: string
}

const variantClasses: Record<BadgeVariant, string> = {
  neutral: 'border-border bg-surface-elevated text-ink-muted',
  accent: 'border-accent/25 bg-accent-soft text-accent',
  planned: 'border-border bg-canvas/80 text-ink-subtle',
}

export function Badge({
  variant = 'neutral',
  children,
  className = '',
}: BadgeProps) {
  return (
    <span
      className={`inline-flex items-center gap-1 rounded-full border px-2 py-0.5 font-mono text-[11px] font-medium tracking-wide ${variantClasses[variant]} ${className}`}
    >
      {children}
    </span>
  )
}
