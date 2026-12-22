import { ArrowLeft, Compass } from 'lucide-react'
import { useEffect } from 'react'
import { Link } from 'react-router-dom'
import { Badge } from '../components/ui/Badge'
import { Card } from '../components/ui/Card'
import { EmptyState } from '../components/ui/EmptyState'

export function NotFoundPage() {
  useEffect(() => {
    document.title = 'Sync Engine'
  }, [])

  return (
    <div className="mx-auto max-w-xl py-8">
      <Card>
        <div className="mb-4 flex justify-center">
          <Badge variant="neutral">404 &middot; Route Not Found</Badge>
        </div>
        <EmptyState
          icon={<Compass className="h-5 w-5" />}
          title="Page not found"
          description="The route you requested does not exist in the current Phase 3 frontend shell."
          action={
            <Link
              to="/dashboard"
              className="inline-flex min-h-9 items-center gap-2 rounded-md bg-accent-strong px-3.5 py-2 text-sm font-medium text-white transition-colors hover:bg-accent hover:text-canvas"
            >
              <ArrowLeft className="h-4 w-4" aria-hidden="true" />
              Go to Dashboard
            </Link>
          }
        />
      </Card>
    </div>
  )
}
