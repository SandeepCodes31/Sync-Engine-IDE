import { ArrowLeft, Clock } from 'lucide-react'
import { useEffect } from 'react'
import { Link } from 'react-router-dom'
import { Badge } from '../components/ui/Badge'
import { Card } from '../components/ui/Card'
import { EmptyState } from '../components/ui/EmptyState'
import type { PlaceholderRouteMeta } from '../types/navigation'

interface PlaceholderPageProps {
  meta: PlaceholderRouteMeta
}

export function PlaceholderPage({ meta }: PlaceholderPageProps) {
  useEffect(() => {
    document.title = 'Sync Engine'
  }, [])

  return (
    <div className="space-y-6">
      <div className="space-y-2 border-b border-border pb-5">
        <Badge variant="planned">Not Yet Implemented</Badge>
        <h1 className="text-2xl font-semibold tracking-tight text-ink">
          {meta.title}
        </h1>
        <p className="text-sm text-ink-muted">{meta.description}</p>
      </div>

      <Card>
        <EmptyState
          icon={<Clock className="h-5 w-5" />}
          title={`${meta.title} is coming in a later phase`}
          description={meta.plannedPhaseNote}
          action={
            <Link
              to="/dashboard"
              className="inline-flex min-h-8 items-center gap-2 rounded-md border border-border-strong bg-surface-elevated px-3 py-1.5 text-xs font-medium text-ink transition-colors hover:bg-border/60"
            >
              <ArrowLeft className="h-3.5 w-3.5" aria-hidden="true" />
              Back to Dashboard
            </Link>
          }
        />
      </Card>
    </div>
  )
}
