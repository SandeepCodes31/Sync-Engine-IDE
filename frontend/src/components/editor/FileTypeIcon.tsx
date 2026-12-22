import {
  Braces,
  Code2,
  Database,
  File,
  FileCode2,
  FileImage,
  FileText,
  FileType,
  Terminal,
} from 'lucide-react'

interface FileTypeIconProps {
  fileName: string
  className?: string
}

export function FileTypeIcon({ fileName, className = 'h-3.5 w-3.5 shrink-0' }: FileTypeIconProps) {
  const lower = fileName.toLowerCase()
  const dot = lower.lastIndexOf('.')
  const ext = dot !== -1 ? lower.slice(dot + 1) : ''

  switch (ext) {
    case 'java':
      return <FileCode2 className={`${className} text-orange-400`} aria-hidden="true" />
    case 'py':
      return <FileCode2 className={`${className} text-sky-400`} aria-hidden="true" />
    case 'c':
    case 'h':
      return <FileCode2 className={`${className} text-blue-300`} aria-hidden="true" />
    case 'cpp':
    case 'cc':
    case 'cxx':
    case 'hpp':
    case 'hxx':
      return <FileCode2 className={`${className} text-indigo-400`} aria-hidden="true" />
    case 'js':
    case 'mjs':
    case 'cjs':
    case 'jsx':
      return <FileCode2 className={`${className} text-yellow-300`} aria-hidden="true" />
    case 'ts':
    case 'mts':
    case 'cts':
    case 'tsx':
      return <FileCode2 className={`${className} text-blue-400`} aria-hidden="true" />
    case 'html':
    case 'htm':
      return <Code2 className={`${className} text-orange-500`} aria-hidden="true" />
    case 'css':
    case 'scss':
      return <FileType className={`${className} text-cyan-400`} aria-hidden="true" />
    case 'json':
      return <Braces className={`${className} text-amber-300`} aria-hidden="true" />
    case 'sql':
      return <Database className={`${className} text-emerald-400`} aria-hidden="true" />
    case 'sh':
    case 'bash':
    case 'zsh':
      return <Terminal className={`${className} text-emerald-300`} aria-hidden="true" />
    case 'md':
    case 'markdown':
    case 'txt':
    case 'yml':
    case 'yaml':
    case 'xml':
    case 'toml':
      return <FileText className={`${className} text-slate-300`} aria-hidden="true" />
    case 'png':
    case 'jpg':
    case 'jpeg':
    case 'gif':
    case 'webp':
    case 'svg':
    case 'ico':
      return <FileImage className={`${className} text-pink-400`} aria-hidden="true" />
    default:
      return <File className={`${className} text-ink-muted`} aria-hidden="true" />
  }
}
