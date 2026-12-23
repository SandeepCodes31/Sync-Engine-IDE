const EXTENSION_LANGUAGE_MAP: Record<string, string> = {
  java: 'java',
  js: 'javascript',
  mjs: 'javascript',
  cjs: 'javascript',
  jsx: 'javascript',
  ts: 'typescript',
  mts: 'typescript',
  cts: 'typescript',
  tsx: 'typescript',
  py: 'python',
  c: 'c',
  h: 'c',
  cpp: 'cpp',
  cc: 'cpp',
  cxx: 'cpp',
  hpp: 'cpp',
  hxx: 'cpp',
  go: 'go',
  cs: 'csharp',
  php: 'php',
  rb: 'ruby',
  rs: 'rust',
  html: 'html',
  htm: 'html',
  css: 'css',
  json: 'json',
  sql: 'sql',
  md: 'markdown',
  markdown: 'markdown',
  yml: 'yaml',
  yaml: 'yaml',
  xml: 'xml',
  sh: 'shell',
  txt: 'plaintext',
}

export const EDITOR_LANGUAGES = [
  { id: 'plaintext', label: 'Plain Text' },
  { id: 'java', label: 'Java' },
  { id: 'javascript', label: 'JavaScript' },
  { id: 'typescript', label: 'TypeScript' },
  { id: 'python', label: 'Python' },
  { id: 'c', label: 'C' },
  { id: 'cpp', label: 'C++' },
  { id: 'go', label: 'Go' },
  { id: 'csharp', label: 'C#' },
  { id: 'php', label: 'PHP' },
  { id: 'ruby', label: 'Ruby' },
  { id: 'rust', label: 'Rust' },
  { id: 'html', label: 'HTML' },
  { id: 'css', label: 'CSS' },
  { id: 'json', label: 'JSON' },
  { id: 'sql', label: 'SQL' },
  { id: 'markdown', label: 'Markdown' },
  { id: 'yaml', label: 'YAML' },
] as const

export function detectMonacoLanguage(
  fileName: string,
  serverLanguage?: string | null,
): string {
  if (serverLanguage && serverLanguage !== 'plaintext') {
    return serverLanguage
  }
  const dotIdx = fileName.lastIndexOf('.')
  if (dotIdx === -1 || dotIdx === fileName.length - 1) {
    return serverLanguage || 'plaintext'
  }
  const ext = fileName.slice(dotIdx + 1).toLowerCase()
  return EXTENSION_LANGUAGE_MAP[ext] ?? serverLanguage ?? 'plaintext'
}

export function formatLanguageLabel(language: string | null | undefined): string {
  if (!language) return 'Plain Text'
  const match = EDITOR_LANGUAGES.find((lang) => lang.id === language)
  if (match) return match.label
  return language.toUpperCase()
}
