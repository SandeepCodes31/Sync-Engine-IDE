export type RevisionType = 'INITIAL' | 'AUTO' | 'MANUAL' | 'RESTORATION'
export type RevisionAuthorType = 'USER' | 'SYSTEM'

export interface RevisionSummary {
  id: string
  workspaceId: string
  fileId: string
  revisionNumber: number
  authorId: string
  authorDisplayName: string
  authorType: RevisionAuthorType
  type: RevisionType
  message: string | null
  contentSha256: string
  byteSize: number
  lineCount: number
  visibleLength: number
  crdtSequence: number
  fileRevision: number
  sourceOperationCount: number
  parentRevisionId: string | null
  restoredFromRevisionId: string | null
  restoredFromRevisionNumber: number | null
  createdAt: string
}

export interface RevisionDetail extends RevisionSummary {
  content: string
  integrityVerified: boolean
}

export interface RevisionPage {
  revisions: RevisionSummary[]
  page: number
  size: number
  totalElements: number
  totalPages: number
  hasNext: boolean
}

export type DiffChangeType = 'UNCHANGED' | 'ADDED' | 'DELETED' | 'MODIFIED'

export interface RevisionDiffLine {
  type: DiffChangeType
  baseLineNumber: number | null
  targetLineNumber: number | null
  baseLine: string | null
  targetLine: string | null
}

export interface RevisionDiff {
  baseRevision: RevisionSummary
  targetRevision: RevisionSummary
  identical: boolean
  addedLines: number
  deletedLines: number
  modifiedLines: number
  unchangedLines: number
  lines: RevisionDiffLine[]
}

export interface RestoreRevisionResult {
  restoredRevision: RevisionSummary
  preRestoreSafetyCheckpoint: RevisionSummary | null
  updatedFileRevision: number
  crdtSequence: number
  generatedOperationCount: number
  content: string
}
