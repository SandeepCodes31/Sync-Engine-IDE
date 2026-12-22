import { Activity, CalendarClock, FolderGit2, Users } from 'lucide-react'
import type { ActivitySummary as ActivitySummaryData } from '../../types/activity'
import { Card } from '../ui/Card'

interface ActivitySummaryProps {
  summary: ActivitySummaryData
  isLoading?: boolean
}

export function ActivitySummary({ summary, isLoading = false }: ActivitySummaryProps) {
  const cards = [
    {
      label: 'Total activity',
      value: summary.totalActivities,
      icon: Activity,
      accentClass: 'text-accent',
      borderClass: 'border-accent/25 bg-accent-soft',
    },
    {
      label: 'Today',
      value: summary.activitiesToday,
      icon: CalendarClock,
      accentClass: 'text-emerald-400',
      borderClass: 'border-emerald-500/25 bg-emerald-500/10',
    },
    {
      label: 'Active workspaces',
      value: summary.activeWorkspaces,
      icon: FolderGit2,
      accentClass: 'text-sky-400',
      borderClass: 'border-sky-500/25 bg-sky-500/10',
    },
    {
      label: 'Collaborator activity',
      value: summary.collaboratorActivities,
      icon: Users,
      accentClass: 'text-amber-300',
      borderClass: 'border-amber-500/25 bg-amber-500/10',
    },
  ]

  return (
    <section
      aria-label="Activity summary statistics"
      className="grid grid-cols-1 gap-3 sm:grid-cols-2 lg:grid-cols-4"
    >
      {cards.map((stat) => {
        const Icon = stat.icon
        return (
          <Card key={stat.label} className="flex items-center justify-between p-4">
            <div className="space-y-1">
              <p className="text-xs font-medium text-ink-muted">{stat.label}</p>
              {isLoading ? (
                <div className="h-7 w-14 animate-pulse rounded bg-surface-elevated" />
              ) : (
                <p className="font-mono text-2xl font-semibold text-ink">
                  {stat.value}
                </p>
              )}
            </div>
            <span
              className={`flex h-9 w-9 shrink-0 items-center justify-center rounded-md border ${stat.borderClass} ${stat.accentClass}`}
              aria-hidden="true"
            >
              <Icon className="h-4 w-4" />
            </span>
          </Card>
        )
      })}
    </section>
  )
}
