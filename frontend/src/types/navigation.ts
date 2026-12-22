import type { LucideIcon } from 'lucide-react'

export interface NavItem {
  label: string
  to: string
  icon: LucideIcon
  planned?: boolean
}

export interface PlaceholderRouteMeta {
  title: string
  description: string
  plannedPhaseNote: string
}
