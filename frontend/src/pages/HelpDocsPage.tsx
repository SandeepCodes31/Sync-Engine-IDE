import {
  ArrowLeft,
  ArrowRight,
  BookOpen,
  Code2,
  FolderGit2,
  HelpCircle,
  Radio,
  Rocket,
  Search,
  UserCircle2,
  X,
} from 'lucide-react'
import { useEffect, useMemo, useState, type ReactNode } from 'react'
import { Link, useNavigate, useParams } from 'react-router-dom'
import { Badge } from '../components/ui/Badge'
import { Card } from '../components/ui/Card'
import {
  HELP_DOC_CATEGORIES,
  HELP_DOC_TOPICS,
  type HelpDocCategory,
  type HelpDocTopic,
} from '../data/helpDocsContent'

const CATEGORY_ICONS: Record<HelpDocCategory['id'], typeof Rocket> = {
  'getting-started': Rocket,
  'workspace-management': FolderGit2,
  'collaborative-development': Code2,
  'realtime-communication': Radio,
  'account-and-profile': UserCircle2,
  'troubleshooting-faq': HelpCircle,
}

function highlightDocText(text: string, query: string): ReactNode {
  const needle = query.trim()
  if (!needle) return text
  const lowerText = text.toLowerCase()
  const lowerNeedle = needle.toLowerCase()
  const idx = lowerText.indexOf(lowerNeedle)
  if (idx < 0) return text
  return (
    <>
      {text.slice(0, idx)}
      <mark className="rounded bg-accent/20 px-0.5 text-ink">
        {text.slice(idx, idx + needle.length)}
      </mark>
      {text.slice(idx + needle.length)}
    </>
  )
}

function topicMatchesQuery(topic: HelpDocTopic, query: string): boolean {
  const needle = query.trim().toLowerCase()
  if (!needle) return true
  if (topic.title.toLowerCase().includes(needle)) return true
  if (topic.summary.toLowerCase().includes(needle)) return true
  if (topic.keywords.some((kw) => kw.toLowerCase().includes(needle))) return true
  if (topic.steps?.some((step) => step.toLowerCase().includes(needle))) return true
  return topic.sections.some(
    (section) =>
      section.heading.toLowerCase().includes(needle) ||
      section.paragraphs.some((p) => p.toLowerCase().includes(needle)) ||
      (section.bullets?.some((b) => b.toLowerCase().includes(needle)) ?? false),
  )
}

export function HelpDocsPage() {
  const { topicSlug } = useParams<{ topicSlug?: string }>()
  const navigate = useNavigate()
  const [searchQuery, setSearchQuery] = useState('')
  const [selectedCategory, setSelectedCategory] = useState<
    HelpDocCategory['id'] | 'all'
  >('all')

  useEffect(() => {
    document.title = 'Sync Engine'
  }, [])

  const activeTopic = useMemo(
    () =>
      topicSlug
        ? HELP_DOC_TOPICS.find((t) => t.slug === topicSlug) ?? null
        : null,
    [topicSlug],
  )

  const trimmedQuery = searchQuery.trim()
  const matchingTopics = useMemo(() => {
    return HELP_DOC_TOPICS.filter((topic) => {
      if (selectedCategory !== 'all' && topic.categoryId !== selectedCategory) {
        return false
      }
      return topicMatchesQuery(topic, trimmedQuery)
    })
  }, [selectedCategory, trimmedQuery])

  const activeCategoryMeta = activeTopic
    ? HELP_DOC_CATEGORIES.find((c) => c.id === activeTopic.categoryId) ?? null
    : null

  const relatedTopics = useMemo(() => {
    if (!activeTopic) return []
    return activeTopic.relatedSlugs
      .map((slug) => HELP_DOC_TOPICS.find((t) => t.slug === slug))
      .filter((t): t is HelpDocTopic => Boolean(t))
  }, [activeTopic])

  return (
    <div className="space-y-6">
      <div className="flex flex-col gap-3 border-b border-border pb-5 sm:flex-row sm:items-end sm:justify-between">
        <div className="space-y-1.5">
          <div className="flex items-center gap-2">
            <BookOpen className="h-5 w-5 text-accent" aria-hidden="true" />
            <h1 className="text-2xl font-bold tracking-tight text-ink">
              Help &amp; Docs
            </h1>
          </div>
          <p className="max-w-2xl text-sm text-ink-muted">
            Practical guides for collaborative coding, workspace permissions, real-time Yjs &amp; WebSocket synchronization, profile setup, and troubleshooting in Sync Engine.
          </p>
        </div>

        <div className="relative w-full sm:w-80">
          <Search
            className="pointer-events-none absolute top-1/2 left-3 h-4 w-4 -translate-y-1/2 text-ink-subtle"
            aria-hidden="true"
          />
          <input
            type="search"
            value={searchQuery}
            onChange={(e) => {
              setSearchQuery(e.target.value)
              if (topicSlug) {
                navigate('/docs')
              }
            }}
            aria-label="Search documentation"
            placeholder="Search guides, roles, WebSocket, photo..."
            className="min-h-9 w-full rounded-md border border-border-strong bg-surface pr-8 pl-9 text-xs text-ink placeholder:text-ink-subtle focus:border-accent"
          />
          {searchQuery && (
            <button
              type="button"
              aria-label="Clear documentation search"
              onClick={() => setSearchQuery('')}
              className="absolute top-1/2 right-2 -translate-y-1/2 rounded p-1 text-ink-subtle hover:text-ink"
            >
              <X className="h-3.5 w-3.5" aria-hidden="true" />
            </button>
          )}
        </div>
      </div>

      <div className="grid grid-cols-1 gap-6 lg:grid-cols-4">
        <aside aria-label="Documentation categories" className="space-y-2">
          <button
            type="button"
            onClick={() => {
              setSelectedCategory('all')
              navigate('/docs')
            }}
            className={`flex w-full items-center justify-between rounded-md border px-3 py-2 text-left text-xs font-medium transition-colors ${
              !activeTopic && selectedCategory === 'all'
                ? 'border-accent/50 bg-accent-soft text-ink'
                : 'border-transparent text-ink-muted hover:border-border hover:bg-surface hover:text-ink'
            }`}
          >
            <span>All documentation</span>
            <Badge variant="neutral">{HELP_DOC_TOPICS.length}</Badge>
          </button>

          {HELP_DOC_CATEGORIES.map((category) => {
            const Icon = CATEGORY_ICONS[category.id]
            const count = HELP_DOC_TOPICS.filter(
              (t) => t.categoryId === category.id,
            ).length
            const isActiveCategory =
              activeTopic?.categoryId === category.id ||
              (!activeTopic && selectedCategory === category.id)

            return (
              <button
                key={category.id}
                type="button"
                onClick={() => {
                  setSelectedCategory(category.id)
                  navigate('/docs')
                }}
                className={`flex w-full items-center justify-between gap-2 rounded-md border px-3 py-2 text-left text-xs font-medium transition-colors ${
                  isActiveCategory
                    ? 'border-accent/50 bg-accent-soft text-ink'
                    : 'border-transparent text-ink-muted hover:border-border hover:bg-surface hover:text-ink'
                }`}
              >
                <span className="flex min-w-0 items-center gap-2">
                  <Icon
                    className={`h-3.5 w-3.5 shrink-0 ${
                      isActiveCategory ? 'text-accent' : 'text-ink-subtle'
                    }`}
                    aria-hidden="true"
                  />
                  <span className="truncate">
                    {category.letter}. {category.title}
                  </span>
                </span>
                <span className="font-mono text-[11px] text-ink-subtle">
                  {count}
                </span>
              </button>
            )
          })}

          <Card className="mt-4 space-y-2 border-border p-3.5">
            <p className="text-xs font-semibold text-ink">Quick Support Links</p>
            <div className="flex flex-col gap-1.5 text-xs">
              <Link to="/settings" className="text-accent hover:underline">
                Profile &amp; Account Settings
              </Link>
              <Link to="/workspaces" className="text-accent hover:underline">
                Your Workspaces &amp; Diagnostics
              </Link>
              <Link to="/shared" className="text-accent hover:underline">
                Shared with me &amp; Invitations
              </Link>
              <Link to="/activity" className="text-accent hover:underline">
                Recent Activity Feed
              </Link>
            </div>
          </Card>
        </aside>

        <div className="min-w-0 space-y-6 lg:col-span-3">
          {topicSlug && !activeTopic ? (
            <Card className="space-y-3 p-6">
              <h2 className="text-base font-semibold text-ink">
                Documentation topic not found
              </h2>
              <p className="text-xs text-ink-muted">
                The requested documentation page does not exist or may have moved.
              </p>
              <Link
                to="/docs"
                className="inline-flex items-center gap-1.5 text-xs font-medium text-accent hover:underline"
              >
                <ArrowLeft className="h-3.5 w-3.5" aria-hidden="true" />
                Back to Help &amp; Docs
              </Link>
            </Card>
          ) : activeTopic ? (
            <div className="space-y-5">
              <div className="flex flex-wrap items-center justify-between gap-2">
                <Link
                  to="/docs"
                  className="inline-flex items-center gap-1.5 text-xs font-medium text-accent hover:underline"
                >
                  <ArrowLeft className="h-3.5 w-3.5" aria-hidden="true" />
                  Back to Help &amp; Docs
                </Link>

                <div className="flex items-center gap-2">
                  {activeCategoryMeta && (
                    <Badge variant="accent">
                      {activeCategoryMeta.letter}. {activeCategoryMeta.title}
                    </Badge>
                  )}
                  <Badge variant="neutral">{activeTopic.readTime}</Badge>
                </div>
              </div>

              <Card className="space-y-6 p-6">
                <div className="space-y-2 border-b border-border pb-4">
                  <h2 className="text-xl font-bold tracking-tight text-ink">
                    {activeTopic.title}
                  </h2>
                  <p className="text-sm leading-relaxed text-ink-muted">
                    {activeTopic.summary}
                  </p>
                  {activeTopic.appLink && (
                    <div className="pt-1">
                      <Link
                        to={activeTopic.appLink.to}
                        className="inline-flex items-center gap-1.5 rounded-md border border-border-strong bg-surface-elevated px-3 py-1.5 text-xs font-medium text-ink transition-colors hover:border-accent/50 hover:text-accent"
                      >
                        <span>{activeTopic.appLink.label}</span>
                        <ArrowRight className="h-3.5 w-3.5" aria-hidden="true" />
                      </Link>
                    </div>
                  )}
                </div>

                {activeTopic.steps && activeTopic.steps.length > 0 && (
                  <div className="space-y-2.5">
                    <h3 className="text-sm font-semibold text-ink">
                      Step-by-step instructions
                    </h3>
                    <ol className="space-y-2">
                      {activeTopic.steps.map((step, index) => (
                        <li
                          key={step}
                          className="flex gap-3 rounded-md border border-border bg-canvas/50 px-3.5 py-2.5 text-xs leading-relaxed text-ink-muted"
                        >
                          <span className="flex h-5 w-5 shrink-0 items-center justify-center rounded-full bg-accent-soft font-mono text-[11px] font-semibold text-accent">
                            {index + 1}
                          </span>
                          <span>{step}</span>
                        </li>
                      ))}
                    </ol>
                  </div>
                )}

                {activeTopic.sections.map((section) => (
                  <div key={section.heading} className="space-y-2.5">
                    <h3 className="text-sm font-semibold text-ink">
                      {section.heading}
                    </h3>
                    {section.paragraphs.map((paragraph) => (
                      <p
                        key={paragraph}
                        className="text-xs leading-relaxed text-ink-muted"
                      >
                        {paragraph}
                      </p>
                    ))}
                    {section.bullets && (
                      <ul className="list-disc space-y-1.5 pl-5 text-xs leading-relaxed text-ink-muted">
                        {section.bullets.map((bullet) => (
                          <li key={bullet}>{bullet}</li>
                        ))}
                      </ul>
                    )}
                    {section.code && (
                      <div className="space-y-1 rounded-md border border-border bg-canvas p-3">
                        <p className="font-mono text-[10px] uppercase tracking-wider text-ink-subtle">
                          {section.code.label}
                        </p>
                        <pre className="overflow-x-auto font-mono text-xs text-ink">
                          {section.code.snippet}
                        </pre>
                      </div>
                    )}
                  </div>
                ))}
              </Card>

              {relatedTopics.length > 0 && (
                <Card className="space-y-3 p-5">
                  <h3 className="text-xs font-semibold uppercase tracking-wider text-ink-muted">
                    Related topics
                  </h3>
                  <div className="grid grid-cols-1 gap-2.5 sm:grid-cols-2">
                    {relatedTopics.map((rel) => (
                      <Link
                        key={rel.slug}
                        to={`/docs/${encodeURIComponent(rel.slug)}`}
                        className="group flex items-center justify-between gap-2 rounded-md border border-border bg-canvas/50 px-3 py-2.5 transition-colors hover:border-border-strong hover:bg-surface-elevated"
                      >
                        <div className="min-w-0">
                          <p className="truncate text-xs font-semibold text-ink group-hover:text-accent">
                            {rel.title}
                          </p>
                          <p className="truncate text-[11px] text-ink-subtle">
                            {rel.readTime}
                          </p>
                        </div>
                        <ArrowRight
                          className="h-3.5 w-3.5 shrink-0 text-ink-subtle group-hover:text-accent"
                          aria-hidden="true"
                        />
                      </Link>
                    ))}
                  </div>
                </Card>
              )}
            </div>
          ) : (
            <div className="space-y-6">
              {matchingTopics.length === 0 ? (
                <Card className="space-y-3 p-6 text-center">
                  <p className="text-sm font-semibold text-ink">
                    No documentation topics matched &quot;{trimmedQuery}&quot;
                  </p>
                  <p className="text-xs text-ink-muted">
                    Try searching for workspaces, Yjs, WebSocket, Redis, profile photo, or permissions.
                  </p>
                  <div className="pt-1">
                    <button
                      type="button"
                      onClick={() => {
                        setSearchQuery('')
                        setSelectedCategory('all')
                      }}
                      className="inline-flex items-center rounded-md border border-border-strong bg-surface-elevated px-3 py-1.5 text-xs font-medium text-ink hover:border-accent/50"
                    >
                      Reset filters
                    </button>
                  </div>
                </Card>
              ) : (
                HELP_DOC_CATEGORIES.filter(
                  (cat) => selectedCategory === 'all' || cat.id === selectedCategory,
                ).map((category) => {
                  const categoryTopics = matchingTopics.filter(
                    (t) => t.categoryId === category.id,
                  )
                  if (categoryTopics.length === 0) return null
                  const Icon = CATEGORY_ICONS[category.id]

                  return (
                    <section
                      key={category.id}
                      aria-labelledby={`docs-cat-${category.id}`}
                      className="space-y-3"
                    >
                      <div className="flex items-start gap-2.5">
                        <span
                          className="mt-0.5 flex h-7 w-7 shrink-0 items-center justify-center rounded-md border border-border bg-surface text-accent"
                          aria-hidden="true"
                        >
                          <Icon className="h-4 w-4" />
                        </span>
                        <div>
                          <h2
                            id={`docs-cat-${category.id}`}
                            className="text-base font-semibold tracking-tight text-ink"
                          >
                            {category.letter}. {category.title}
                          </h2>
                          <p className="text-xs text-ink-subtle">
                            {category.description}
                          </p>
                        </div>
                      </div>

                      <div className="grid grid-cols-1 gap-3 sm:grid-cols-2">
                        {categoryTopics.map((topic) => (
                          <Link
                            key={topic.slug}
                            to={`/docs/${encodeURIComponent(topic.slug)}`}
                            className="group flex flex-col justify-between gap-3 rounded-lg border border-border bg-surface p-4 transition-colors hover:border-border-strong hover:bg-surface-elevated/60"
                          >
                            <div className="space-y-1.5">
                              <div className="flex items-start justify-between gap-2">
                                <h3 className="text-sm font-semibold text-ink group-hover:text-accent">
                                  {highlightDocText(topic.title, trimmedQuery)}
                                </h3>
                                <ArrowRight
                                  className="mt-0.5 h-3.5 w-3.5 shrink-0 text-ink-subtle transition-transform group-hover:translate-x-0.5 group-hover:text-accent"
                                  aria-hidden="true"
                                />
                              </div>
                              <p className="line-clamp-2 text-xs leading-relaxed text-ink-muted">
                                {highlightDocText(topic.summary, trimmedQuery)}
                              </p>
                            </div>
                            <span className="font-mono text-[11px] text-ink-subtle">
                              {topic.readTime}
                            </span>
                          </Link>
                        ))}
                      </div>
                    </section>
                  )
                })
              )}
            </div>
          )}
        </div>
      </div>
    </div>
  )
}
