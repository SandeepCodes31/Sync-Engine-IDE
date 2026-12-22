import { NavLink } from 'react-router-dom'
import type { NavItem } from '../../types/navigation'
import { Badge } from '../ui/Badge'

interface SidebarNavItemProps {
  item: NavItem
  onNavigate?: () => void
}

export function SidebarNavItem({ item, onNavigate }: SidebarNavItemProps) {
  const Icon = item.icon

  return (
    <NavLink
      to={item.to}
      onClick={onNavigate}
      className={({ isActive }) =>
        `group flex min-h-9 items-center justify-between gap-2.5 rounded-md px-2.5 py-1.5 text-sm font-medium transition-colors ${
          isActive
            ? 'bg-surface-elevated text-ink border border-border-strong'
            : 'border border-transparent text-ink-muted hover:bg-surface-elevated/60 hover:text-ink'
        }`
      }
    >
      <span className="flex min-w-0 items-center gap-2.5">
        <Icon className="h-4 w-4 shrink-0 text-ink-subtle group-hover:text-ink-muted" aria-hidden="true" />
        <span className="truncate">{item.label}</span>
      </span>
      {item.planned && <Badge variant="planned">Soon</Badge>}
    </NavLink>
  )
}
