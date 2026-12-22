import type { WorkspaceFileTreeNode } from '../../types/editor'
import type { EditorProblemItem } from '../../types/execution'

export interface CompiledTargetRecord {
  fileId: string
  fileName: string
  filePath: string
  language: 'java' | 'cpp'
  outputName: string
}

export interface CompiledSessionState {
  javaByClassName: Map<string, CompiledTargetRecord>
  cppByBinaryName: Map<string, CompiledTargetRecord>
}

export function createEmptyCompiledSessionState(): CompiledSessionState {
  return {
    javaByClassName: new Map(),
    cppByBinaryName: new Map(),
  }
}

export function tokenizeCommandArgs(rawLine: string): string[] {
  const args: string[] = []
  let current = ''
  let quote: '"' | "'" | null = null
  let tokenStarted = false

  for (let i = 0; i < rawLine.length; i++) {
    const ch = rawLine[i]
    if (quote) {
      if (ch === quote) {
        quote = null
      } else {
        current += ch
      }
      tokenStarted = true
    } else if (ch === '"' || ch === "'") {
      quote = ch
      tokenStarted = true
    } else if (/\s/.test(ch)) {
      if (tokenStarted) {
        args.push(current)
        current = ''
        tokenStarted = false
      }
    } else {
      current += ch
      tokenStarted = true
    }
  }
  if (tokenStarted) {
    args.push(current)
  }
  return args
}

export function normalizeWorkspacePath(cwd: string, target?: string | null): string {
  const raw = (target ?? '').trim()
  const baseParts = raw.startsWith('/') || raw.startsWith('\\')
    ? []
    : cwd.split('/').filter(Boolean)

  const segments = raw.replace(/\\/g, '/').split('/').filter(Boolean)
  const stack = [...baseParts]

  for (const seg of segments) {
    if (seg === '.') continue
    if (seg === '..') {
      if (stack.length > 0) stack.pop()
    } else {
      stack.push(seg)
    }
  }

  return stack.length === 0 ? '/' : `/${stack.join('/')}`
}

export function flattenWorkspaceNodes(
  nodes: WorkspaceFileTreeNode[],
): WorkspaceFileTreeNode[] {
  const result: WorkspaceFileTreeNode[] = []
  const visit = (list: WorkspaceFileTreeNode[]) => {
    for (const node of list) {
      result.push(node)
      if (node.children && node.children.length > 0) {
        visit(node.children)
      }
    }
  }
  visit(nodes)
  return result
}

export function findTreeNodeByPath(
  nodes: WorkspaceFileTreeNode[],
  normalizedPath: string,
): WorkspaceFileTreeNode | null {
  if (normalizedPath === '/') return null
  const all = flattenWorkspaceNodes(nodes)
  const lower = normalizedPath.toLowerCase()
  return (
    all.find((n) => n.path.toLowerCase() === lower) ??
    null
  )
}

export function listDirectoryChildren(
  nodes: WorkspaceFileTreeNode[],
  dirPath: string,
): { found: boolean; isFolder: boolean; children: WorkspaceFileTreeNode[] } {
  if (dirPath === '/') {
    const sorted = [...nodes].sort((a, b) => {
      if (a.type !== b.type) return a.type === 'FOLDER' ? -1 : 1
      return a.name.localeCompare(b.name)
    })
    return { found: true, isFolder: true, children: sorted }
  }
  const target = findTreeNodeByPath(nodes, dirPath)
  if (!target) {
    return { found: false, isFolder: false, children: [] }
  }
  if (target.type !== 'FOLDER') {
    return { found: true, isFolder: false, children: [target] }
  }
  const sorted = [...(target.children ?? [])].sort((a, b) => {
    if (a.type !== b.type) return a.type === 'FOLDER' ? -1 : 1
    return a.name.localeCompare(b.name)
  })
  return { found: true, isFolder: true, children: sorted }
}

export function resolveFileInWorkspace(
  nodes: WorkspaceFileTreeNode[],
  cwd: string,
  targetArg: string,
  expectedExts?: string[],
): WorkspaceFileTreeNode | null {
  const cleaned = targetArg.replace(/\\/g, '/')
  const normalized = normalizeWorkspacePath(cwd, cleaned)
  const exact = findTreeNodeByPath(nodes, normalized)
  if (exact && exact.type === 'FILE') {
    return exact
  }

  // Try matching by extensionless stem inside cwd if expectedExts supplied
  if (expectedExts && !cleaned.includes('/')) {
    const dirResult = listDirectoryChildren(nodes, cwd)
    for (const ext of expectedExts) {
      const candidate = dirResult.children.find(
        (child) =>
          child.type === 'FILE' &&
          child.name.toLowerCase() === `${cleaned}${ext}`.toLowerCase(),
      )
      if (candidate) return candidate
    }
  }

  // Fallback: match unique filename across workspace when unambiguous
  if (!cleaned.includes('/')) {
    const all = flattenWorkspaceNodes(nodes).filter((n) => n.type === 'FILE')
    const lowerName = cleaned.toLowerCase()
    const exactNameMatches = all.filter((f) => f.name.toLowerCase() === lowerName)
    if (exactNameMatches.length === 1) return exactNameMatches[0]

    if (expectedExts) {
      for (const ext of expectedExts) {
        const stemMatches = all.filter(
          (f) => f.name.toLowerCase() === `${lowerName}${ext}`.toLowerCase(),
        )
        if (stemMatches.length === 1) return stemMatches[0]
      }
    }
  }

  return null
}

/**
 * Extracts clickable file/line/column diagnostics from javac, g++, python, and node errors.
 */
export function parseCompilerDiagnostics(
  compileOutput: string,
  stderr: string,
  fileId: string,
  fileName: string,
  execId: string,
): EditorProblemItem[] {
  const combined = [compileOutput, stderr].filter(Boolean).join('\n').trim()
  if (!combined) return []

  const items: EditorProblemItem[] = []
  const lines = combined.split(/\r?\n/)

  // javac & g++ patterns: /work/Main.java:12: error: ... or /work/main.cpp:8:14: error: ...
  const cStylePattern = /^(?:\/work\/)?([^:\s]+\.[A-Za-z0-9_+]+):(\d+)(?::(\d+))?:\s*(error|warning|fatal error|note)?:?\s*(.+)$/i
  // python pattern: File "/work/main.py", line 4
  const pythonLinePattern = /^\s*File\s+"(?:\/work\/)?([^"]+)",\s+line\s+(\d+)/i
  // node pattern: /work/main.js:5
  const nodeLinePattern = /^(?:\/work\/)?([^:\s]+\.[mc]?js):(\d+)(?::(\d+))?$/i

  for (let i = 0; i < lines.length; i++) {
    const line = lines[i]
    const cMatch = cStylePattern.exec(line.trim())
    if (cMatch) {
      const sevRaw = (cMatch[4] ?? 'error').toLowerCase()
      if (sevRaw === 'note') continue
      items.push({
        id: `exec:${execId}:${i}`,
        fileId,
        fileName: cMatch[1] || fileName,
        severity: sevRaw.includes('warning') ? 'warning' : 'error',
        message: cMatch[5]?.trim() || line.trim(),
        line: Math.max(1, Number(cMatch[2]) || 1),
        column: Math.max(1, Number(cMatch[3]) || 1),
        source: compileOutput ? 'compiler' : 'runtime',
      })
      continue
    }

    const pyMatch = pythonLinePattern.exec(line)
    if (pyMatch) {
      const nextErr =
        lines
          .slice(i + 1)
          .find((l) => /^[A-Za-z_][A-Za-z0-9_]*(Error|Exception):/.test(l.trim())) ??
        lines[i + 1]?.trim() ??
        line.trim()
      items.push({
        id: `exec:${execId}:py:${i}`,
        fileId,
        fileName: pyMatch[1] || fileName,
        severity: 'error',
        message: nextErr.trim(),
        line: Math.max(1, Number(pyMatch[2]) || 1),
        column: 1,
        source: 'python',
      })
      continue
    }

    const nodeMatch = nodeLinePattern.exec(line.trim())
    if (nodeMatch) {
      const errDetail =
        lines
          .slice(i + 1)
          .find((l) => /(SyntaxError|ReferenceError|TypeError|Error):/.test(l)) ??
        line.trim()
      items.push({
        id: `exec:${execId}:node:${i}`,
        fileId,
        fileName: nodeMatch[1] || fileName,
        severity: 'error',
        message: errDetail.trim(),
        line: Math.max(1, Number(nodeMatch[2]) || 1),
        column: Math.max(1, Number(nodeMatch[3]) || 1),
        source: 'node',
      })
    }
  }

  if (items.length === 0 && compileOutput.trim()) {
    items.push({
      id: `exec:${execId}:fallback`,
      fileId,
      fileName,
      severity: 'error',
      message: compileOutput.trim().split(/\r?\n/)[0] || compileOutput.trim(),
      line: 1,
      column: 1,
      source: 'compiler',
    })
  }

  return items
}

export const TERMINAL_HELP_LINES = [
  '\x1b[36mWorkspace Commands (Virtual Workspace Tree):\x1b[0m',
  '  pwd                     Print current workspace directory',
  '  cd <folder>             Change workspace directory (cd .., cd /)',
  '  ls / dir [path]         List workspace folders and files',
  '  mkdir <folder>          Create folder in current workspace directory',
  '  touch <file>            Create file in current workspace directory',
  '  echo <text>             Print text to terminal',
  '  cls / clear             Clear terminal output',
  '  exit                    Close bottom terminal panel',
  '  help                    Show this help reference',
  '',
  '\x1b[36mSandboxed Language Execution (Docker Containers):\x1b[0m',
  '  run                     Run currently active editor file (F5)',
  '  node <file.js>          Execute JavaScript file (node:22-alpine)',
  '  python <file.py>        Execute Python file (python:3.12-alpine)',
  '  python3 <file.py>       Execute Python file (python:3.12-alpine)',
  '  javac <File.java>       Compile Java source (eclipse-temurin:21-jdk-alpine)',
  '  java <ClassName>        Run compiled or matching workspace Java class',
  '  g++ <file.cpp> -o <out> Compile C++ source (.cpp/.cc) (gcc:14-bookworm)',
  '  ./<out> | .\\<out.exe>   Run compiled C++ program',
]
