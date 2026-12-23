export type ExecutionStatus =
  | 'QUEUED'
  | 'STARTING'
  | 'COMPILING'
  | 'RUNNING'
  | 'COMPLETED'
  | 'COMPILATION_ERROR'
  | 'RUNTIME_ERROR'
  | 'TIMEOUT'
  | 'CANCELLED'
  | 'FAILED'

export interface ExecutionLimits {
  maxExecutionTimeMs: number
  maxCompileTimeMs: number
  maxSourceBytes: number
  maxStdinBytes: number
  maxOutputBytes: number
  cpus: number
  pidsLimit: number
}

export interface LanguageCapability {
  id: string
  label: string
  fileExtension: string
  compiles: boolean
  stdinSupported: boolean
  available: boolean
  memoryLimitMb: number
  unavailableReason: string | null
}

export type SandboxHealthStatus =
  | 'READY'
  | 'CHECKING'
  | 'DEGRADED'
  | 'DOCKER_UNAVAILABLE'
  | 'EXECUTION_SERVICE_UNAVAILABLE'
  | 'DISABLED'
  | 'UNAVAILABLE'

export interface ExecutionCapabilities {
  sandboxAvailable: boolean
  sandboxMessage: string
  sandboxStatus?: SandboxHealthStatus
  limits: ExecutionLimits
  languages: LanguageCapability[]
}

export interface SubmitExecutionPayload {
  workspaceId: string
  fileId?: string | null
  fileName?: string | null
  language: string
  sourceCode: string
  stdin?: string
  interactive?: boolean
  compileOnly?: boolean
}

export interface ExecutionResult {
  executionId: string
  workspaceId: string
  fileId: string | null
  status: ExecutionStatus
  language: string
  stdout: string
  stderr: string
  compileOutput: string
  exitCode: number | null
  executionTimeMs: number
  timedOut: boolean
  outputTruncated: boolean
  errorMessage: string | null
  createdAt: string
  completedAt: string | null
}

export interface ExecutionStatusPoll {
  executionId: string
  status: ExecutionStatus
  language: string
  executionTimeMs: number
  timedOut: boolean
  terminal: boolean
  updatedAt: string
}

export interface ExecutionStreamEvent {
  executionId: string
  workspaceId: string
  fileId: string | null
  type: 'STATUS' | 'STDOUT' | 'STDERR' | 'COMPILE' | 'COMPLETE'
  status: ExecutionStatus
  chunk: string | null
  exitCode: number | null
  executionTimeMs: number
  timedOut: boolean
  outputTruncated: boolean
  errorMessage: string | null
  timestamp: string
}

export interface ExecutionHistoryItem {
  executionId: string
  workspaceId: string
  fileId: string | null
  fileName: string | null
  language: string
  status: ExecutionStatus
  exitCode: number | null
  executionTimeMs: number
  actorUsername: string
  createdAt: string
  completedAt: string | null
}

export interface EditorProblemItem {
  id: string
  fileId: string
  fileName: string
  severity: 'error' | 'warning' | 'info'
  message: string
  line: number
  column: number
  source: string
}

export function isTerminalExecutionStatus(status: ExecutionStatus | null | undefined): boolean {
  if (!status) return false
  return (
    status === 'COMPLETED' ||
    status === 'COMPILATION_ERROR' ||
    status === 'RUNTIME_ERROR' ||
    status === 'TIMEOUT' ||
    status === 'CANCELLED' ||
    status === 'FAILED'
  )
}

export function formatExecutionStatusLabel(
  status: ExecutionStatus | null | undefined,
): string {
  switch (status) {
    case 'QUEUED':
      return 'Queued'
    case 'STARTING':
      return 'Starting'
    case 'COMPILING':
      return 'Compiling'
    case 'RUNNING':
      return 'Running'
    case 'COMPLETED':
      return 'Completed'
    case 'COMPILATION_ERROR':
      return 'Compilation Error'
    case 'RUNTIME_ERROR':
      return 'Runtime Error'
    case 'TIMEOUT':
      return 'Timed Out'
    case 'CANCELLED':
      return 'Cancelled'
    case 'FAILED':
      return 'Failed'
    default:
      return 'Ready'
  }
}

export function formatSandboxStatusLabel(
  status?: SandboxHealthStatus | null,
  isLoading?: boolean,
  available?: boolean,
): string {
  if (isLoading || status === 'CHECKING') {
    return 'Checking Docker daemon...'
  }
  if (status === 'READY' || (available && !status)) {
    return 'Sandbox ready'
  }
  if (status === 'DOCKER_UNAVAILABLE') {
    return 'Docker daemon unavailable'
  }
  if (status === 'EXECUTION_SERVICE_UNAVAILABLE') {
    return 'Execution service unavailable'
  }
  return 'Sandbox unavailable'
}
