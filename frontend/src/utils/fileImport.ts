import type { ImportFileEntryPayload } from '../types/editor'

const MAX_IMPORT_FILE_BYTES = 1024 * 1024
const MAX_IMPORT_FILES_PER_ACTION = 200

const BINARY_EXTENSIONS = new Set([
  'png',
  'jpg',
  'jpeg',
  'gif',
  'webp',
  'ico',
  'bmp',
  'pdf',
  'zip',
  'gz',
  'tar',
  'jar',
  'class',
  'woff',
  'woff2',
  'ttf',
  'eot',
  'mp3',
  'mp4',
  'wav',
  'exe',
  'dll',
  'so',
  'dylib',
])

export interface PreparedImportBatch {
  entries: ImportFileEntryPayload[]
  skippedErrors: Array<{ relativePath: string; reason: string }>
}

function getExtension(name: string): string {
  const idx = name.lastIndexOf('.')
  if (idx <= 0 || idx === name.length - 1) return ''
  return name.slice(idx + 1).toLowerCase()
}

function arrayBufferToBase64(buffer: ArrayBuffer): string {
  const bytes = new Uint8Array(buffer)
  let binary = ''
  const chunkSize = 0x8000
  for (let i = 0; i < bytes.length; i += chunkSize) {
    binary += String.fromCharCode(...bytes.subarray(i, i + chunkSize))
  }
  return btoa(binary)
}

async function readBrowserFileContent(file: File): Promise<string> {
  const ext = getExtension(file.name)
  if (BINARY_EXTENSIONS.has(ext) || (file.type && !file.type.startsWith('text/') && !file.type.includes('json') && !file.type.includes('xml') && !file.type.includes('javascript') && !file.type.includes('typescript'))) {
    const buffer = await file.arrayBuffer()
    const base64 = arrayBufferToBase64(buffer)
    const mime = file.type || 'application/octet-stream'
    return `data:${mime};base64,${base64}`
  }
  if (typeof file.text === 'function') {
    const text = await file.text()
    // Strip NUL bytes if an unknown binary file slipped through
    return text.split('\0').join('')
  }
  const buffer = await file.arrayBuffer()
  return new TextDecoder('utf-8', { fatal: false }).decode(buffer).split('\0').join('')
}

async function readNamedFilesToEntries(
  items: Array<{ relativePath: string; file: File }>,
  onProgress?: (processed: number, total: number, currentPath: string) => void,
): Promise<PreparedImportBatch> {
  const entries: ImportFileEntryPayload[] = []
  const skippedErrors: Array<{ relativePath: string; reason: string }> = []
  const total = items.length

  for (let i = 0; i < items.length; i++) {
    const { relativePath, file } = items[i]
    onProgress?.(i + 1, total, relativePath)

    if (entries.length >= MAX_IMPORT_FILES_PER_ACTION) {
      skippedErrors.push({
        relativePath,
        reason: `Exceeded single-batch limit of ${MAX_IMPORT_FILES_PER_ACTION} files`,
      })
      continue
    }

    if (file.size > MAX_IMPORT_FILE_BYTES) {
      skippedErrors.push({
        relativePath,
        reason: `Exceeds 1 MB file size limit (${Math.round(file.size / 1024)} KB)`,
      })
      continue
    }

    try {
      const content = await readBrowserFileContent(file)
      if (new Blob([content]).size > MAX_IMPORT_FILE_BYTES) {
        skippedErrors.push({
          relativePath,
          reason: 'Encoded content exceeds 1 MB workspace file limit',
        })
        continue
      }
      entries.push({ relativePath, content })
    } catch (err) {
      skippedErrors.push({
        relativePath,
        reason: err instanceof Error ? err.message : 'Unable to read local file',
      })
    }
  }

  return { entries, skippedErrors }
}

export async function collectFilesFromFileList(
  fileList: FileList | File[],
  onProgress?: (processed: number, total: number, currentPath: string) => void,
): Promise<PreparedImportBatch> {
  const files = Array.from(fileList)
  const items = files.map((file) => {
    const rel =
      (file as File & { webkitRelativePath?: string }).webkitRelativePath || file.name
    return {
      relativePath: rel.replace(/^\/+/, ''),
      file,
    }
  })
  return readNamedFilesToEntries(items, onProgress)
}

interface FileSystemEntryLike {
  isFile: boolean
  isDirectory: boolean
  name: string
  fullPath?: string
  file?: (success: (f: File) => void, error?: (err: unknown) => void) => void
  createReader?: () => {
    readEntries: (
      success: (entries: FileSystemEntryLike[]) => void,
      error?: (err: unknown) => void,
    ) => void
  }
}

async function traverseEntry(
  entry: FileSystemEntryLike,
  parentRelPath: string,
  out: Array<{ relativePath: string; file: File }>,
): Promise<void> {
  const relPath = parentRelPath ? `${parentRelPath}/${entry.name}` : entry.name
  if (entry.isFile && entry.file) {
    const file = await new Promise<File>((resolve, reject) => {
      entry.file?.(resolve, reject)
    })
    out.push({ relativePath: relPath, file })
    return
  }

  if (entry.isDirectory && entry.createReader) {
    const reader = entry.createReader()
    // readEntries() only returns a chunk (commonly 100 items on Chromium); loop until empty
    while (true) {
      const batch = await new Promise<FileSystemEntryLike[]>((resolve, reject) => {
        reader.readEntries(resolve, reject)
      })
      if (!batch || batch.length === 0) break
      for (const child of batch) {
        await traverseEntry(child, relPath, out)
      }
    }
  }
}

export async function collectFilesFromDataTransfer(
  dataTransfer: DataTransfer,
  onProgress?: (processed: number, total: number, currentPath: string) => void,
): Promise<PreparedImportBatch> {
  const itemList = dataTransfer.items ? Array.from(dataTransfer.items) : []
  const collected: Array<{ relativePath: string; file: File }> = []

  let usedEntries = false
  for (const item of itemList) {
    const withEntry = item as DataTransferItem & {
      webkitGetAsEntry?: () => FileSystemEntryLike | null
    }
    if (typeof withEntry.webkitGetAsEntry === 'function') {
      const entry = withEntry.webkitGetAsEntry()
      if (entry) {
        usedEntries = true
        await traverseEntry(entry, '', collected)
      }
    }
  }

  if (!usedEntries && dataTransfer.files.length > 0) {
    return collectFilesFromFileList(dataTransfer.files, onProgress)
  }

  return readNamedFilesToEntries(collected, onProgress)
}
