import { Check, Code2, Copy } from 'lucide-react'
import { useMemo, useState, type ReactNode } from 'react'

interface CodeSnippetBlockProps {
  code: string
  language: string | null
}

const KEYWORDS_BY_LANG: Record<string, Set<string>> = {
  java: new Set([
    'public', 'private', 'protected', 'class', 'interface', 'record', 'extends', 'implements',
    'return', 'if', 'else', 'for', 'while', 'switch', 'case', 'break', 'continue', 'new',
    'static', 'final', 'void', 'int', 'long', 'double', 'boolean', 'var', 'import', 'package',
    'try', 'catch', 'throw', 'throws', 'true', 'false', 'null',
  ]),
  python: new Set([
    'def', 'class', 'return', 'if', 'elif', 'else', 'for', 'while', 'in', 'not', 'and', 'or',
    'import', 'from', 'as', 'try', 'except', 'raise', 'with', 'pass', 'break', 'continue',
    'True', 'False', 'None', 'async', 'await', 'lambda', 'yield',
  ]),
  cpp: new Set([
    'int', 'long', 'double', 'char', 'bool', 'void', 'auto', 'const', 'class', 'struct',
    'public', 'private', 'return', 'if', 'else', 'for', 'while', 'switch', 'case', 'break',
    'continue', 'namespace', 'using', 'include', 'std', 'true', 'false', 'nullptr', 'template',
  ]),
  javascript: new Set([
    'const', 'let', 'var', 'function', 'return', 'if', 'else', 'for', 'while', 'switch',
    'case', 'break', 'continue', 'class', 'extends', 'import', 'export', 'from', 'default',
    'async', 'await', 'try', 'catch', 'throw', 'new', 'true', 'false', 'null', 'undefined',
  ]),
}

function formatLanguageLabel(language: string | null): string {
  switch (language) {
    case 'java':
      return 'Java'
    case 'python':
      return 'Python'
    case 'cpp':
      return 'C++'
    case 'javascript':
      return 'JavaScript'
    default:
      return 'Plain text'
  }
}

/**
 * Pure React token highlighter (zero dangerouslySetInnerHTML) preserving exact indentation.
 */
function highlightLine(line: string, language: string | null, lineIdx: number): ReactNode {
  const keywords = language ? KEYWORDS_BY_LANG[language] : undefined
  if (!keywords) {
    return line || '\u00A0'
  }
  const commentToken = language === 'python' ? '#' : '//'
  const commentIndex = line.indexOf(commentToken)
  const codePart = commentIndex >= 0 ? line.slice(0, commentIndex) : line
  const commentPart = commentIndex >= 0 ? line.slice(commentIndex) : ''

  const tokens = codePart.split(/(\s+|[()[\]{}.,;:+\-*/=<>!&|]+|"[^"]*"|'[^']*')/g)
  const rendered: ReactNode[] = tokens.map((tok, i) => {
    if (!tok) return null
    if ((tok.startsWith('"') && tok.endsWith('"')) || (tok.startsWith("'") && tok.endsWith("'"))) {
      return (
        <span key={`${lineIdx}-s-${i}`} className="text-emerald-300">
          {tok}
        </span>
      )
    }
    if (keywords.has(tok)) {
      return (
        <span key={`${lineIdx}-k-${i}`} className="font-medium text-sky-300">
          {tok}
        </span>
      )
    }
    if (/^\d+(\.\d+)?$/.test(tok)) {
      return (
        <span key={`${lineIdx}-n-${i}`} className="text-amber-300">
          {tok}
        </span>
      )
    }
    return tok
  })

  if (commentPart) {
    rendered.push(
      <span key={`${lineIdx}-c`} className="italic text-ink-subtle">
        {commentPart}
      </span>,
    )
  }
  return rendered.length > 0 ? rendered : '\u00A0'
}

export function CodeSnippetBlock({ code, language }: CodeSnippetBlockProps) {
  const [copied, setCopied] = useState(false)

  const highlightedLines = useMemo(() => {
    return code.split('\n').map((line, idx) => highlightLine(line, language, idx))
  }, [code, language])

  const handleCopy = async () => {
    try {
      await navigator.clipboard?.writeText(code)
      setCopied(true)
      setTimeout(() => setCopied(false), 1800)
    } catch {
      // Ignore clipboard permission denials cleanly
    }
  }

  return (
    <div className="mt-1.5 overflow-hidden rounded-md border border-border bg-canvas">
      <div className="flex items-center justify-between border-b border-border bg-surface/80 px-2.5 py-1 text-[10px]">
        <span className="inline-flex items-center gap-1 font-mono font-medium text-ink-muted">
          <Code2 className="h-3 w-3 text-accent" aria-hidden="true" />
          {formatLanguageLabel(language)}
        </span>
        <button
          type="button"
          onClick={() => void handleCopy()}
          aria-label="Copy code snippet"
          className="inline-flex items-center gap-1 rounded px-1.5 py-0.5 text-ink-muted hover:bg-surface-elevated hover:text-ink"
        >
          {copied ? (
            <>
              <Check className="h-3 w-3 text-emerald-400" aria-hidden="true" />
              <span>Copied</span>
            </>
          ) : (
            <>
              <Copy className="h-3 w-3" aria-hidden="true" />
              <span>Copy code</span>
            </>
          )}
        </button>
      </div>
      <pre className="max-h-60 overflow-x-auto overflow-y-auto p-2.5 font-mono text-[11px] leading-relaxed text-ink">
        <code>
          {highlightedLines.map((nodes, idx) => (
            <div key={idx}>{nodes}</div>
          ))}
        </code>
      </pre>
    </div>
  )
}
