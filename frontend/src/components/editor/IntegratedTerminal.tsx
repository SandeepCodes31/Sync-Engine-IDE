import { FitAddon } from '@xterm/addon-fit'
import { Terminal as XTerm } from '@xterm/xterm'
import '@xterm/xterm/css/xterm.css'
import { useEffect, useImperativeHandle, useRef, useState } from 'react'
import { useSettingsStore } from '../../store/settingsStore'

export interface IntegratedTerminalHandle {
  write: (text: string) => void
  writeln: (text: string) => void
  writeStdout: (chunk: string) => void
  writeStderr: (chunk: string) => void
  writePrompt: () => void
  clear: () => void
  focus: () => void
}

interface IntegratedTerminalProps {
  terminalRef?: React.Ref<IntegratedTerminalHandle>
  fontSize?: number
  autoScroll: boolean
  onAutoScrollChange?: (next: boolean) => void
  isVisible?: boolean
  isProcessRunning: boolean
  interactiveStdinSupported?: boolean
  promptLabel?: string
  onSendStdinLine: (line: string, eof?: boolean) => void
  onInterruptProcess: () => void
}

function canUseXtermCanvas(): boolean {
  if (typeof window === 'undefined' || typeof document === 'undefined') {
    return false
  }
  if (typeof navigator !== 'undefined' && /jsdom/i.test(navigator.userAgent)) {
    return false
  }
  try {
    const canvas = document.createElement('canvas')
    return typeof canvas.getContext === 'function' && Boolean(canvas.getContext('2d'))
  } catch {
    return false
  }
}

export function IntegratedTerminal({
  terminalRef,
  fontSize: fontSizeProp,
  autoScroll,
  onAutoScrollChange,
  isVisible = true,
  isProcessRunning,
  interactiveStdinSupported = false,
  promptLabel = 'syncengine:/$ ',
  onSendStdinLine,
  onInterruptProcess,
}: IntegratedTerminalProps) {
  const terminalPrefs = useSettingsStore((s) => s.terminal)
  const effectiveFontSize = fontSizeProp ?? terminalPrefs.fontSize
  const hostRef = useRef<HTMLDivElement | null>(null)
  const xtermRef = useRef<XTerm | null>(null)
  const fitAddonRef = useRef<FitAddon | null>(null)
  const inputBufferRef = useRef('')
  const commandHistoryRef = useRef<string[]>([])
  const historyCursorRef = useRef(-1)
  const draftBeforeHistoryRef = useRef('')
  const fallbackScrollRef = useRef<HTMLPreElement | null>(null)

  const [useXterm] = useState(() => canUseXtermCanvas())
  const [fallbackLines, setFallbackLines] = useState<string[]>([])
  const [fallbackInput, setFallbackInput] = useState('')

  const onSendStdinLineRef = useRef(onSendStdinLine)
  const onInterruptRef = useRef(onInterruptProcess)
  const isRunningRef = useRef(isProcessRunning)
  const interactiveStdinSupportedRef = useRef(interactiveStdinSupported)
  const autoScrollRef = useRef(autoScroll)
  const onAutoScrollChangeRef = useRef(onAutoScrollChange)
  const fontSizeRef = useRef(effectiveFontSize)
  const cursorStyleRef = useRef(terminalPrefs.cursorStyle)
  const cursorBlinkRef = useRef(terminalPrefs.cursorBlink)
  const promptLabelRef = useRef(promptLabel)

  useEffect(() => {
    onSendStdinLineRef.current = onSendStdinLine
    onInterruptRef.current = onInterruptProcess
    isRunningRef.current = isProcessRunning
    interactiveStdinSupportedRef.current = interactiveStdinSupported
    autoScrollRef.current = autoScroll
    onAutoScrollChangeRef.current = onAutoScrollChange
    fontSizeRef.current = effectiveFontSize
    cursorStyleRef.current = terminalPrefs.cursorStyle
    cursorBlinkRef.current = terminalPrefs.cursorBlink
    promptLabelRef.current = promptLabel
  }, [
    onSendStdinLine,
    onInterruptProcess,
    isProcessRunning,
    interactiveStdinSupported,
    autoScroll,
    onAutoScrollChange,
    effectiveFontSize,
    terminalPrefs.cursorStyle,
    terminalPrefs.cursorBlink,
    promptLabel,
  ])

  useEffect(() => {
    if (!useXterm || !hostRef.current) return

    const term = new XTerm({
      cursorBlink: cursorBlinkRef.current,
      cursorStyle: cursorStyleRef.current,
      convertEol: true,
      fontSize: fontSizeRef.current,
      fontFamily:
        "ui-monospace, SFMono-Regular, Menlo, Consolas, 'Liberation Mono', monospace",
      theme: {
        background: '#0b0d11',
        foreground: '#e2e8f0',
        cursor: '#38bdf8',
        selectionBackground: 'rgba(56, 189, 248, 0.25)',
        red: '#f87171',
        green: '#4ade80',
        yellow: '#fbbf24',
        blue: '#60a5fa',
        cyan: '#38bdf8',
      },
      scrollback: 3000,
    })

    const fitAddon = new FitAddon()
    term.loadAddon(fitAddon)
    term.open(hostRef.current)
    fitAddon.fit()

    const renderShellPrompt = () => {
      term.write(`\x1b[36m${promptLabelRef.current}\x1b[0m`)
    }

    const replaceInputLine = (nextText: string) => {
      while (inputBufferRef.current.length > 0) {
        inputBufferRef.current = inputBufferRef.current.slice(0, -1)
        term.write('\b \b')
      }
      inputBufferRef.current = nextText
      if (nextText) {
        term.write(nextText)
      }
    }

    term.writeln(
      '\x1b[36mSync Engine Integrated Terminal\x1b[0m — Type \x1b[1mhelp\x1b[0m for commands or click Run (F5).',
    )
    renderShellPrompt()

    const recordCommandHistory = (rawLine: string) => {
      const trimmed = rawLine.trim()
      if (!trimmed || isRunningRef.current) return
      const history = commandHistoryRef.current
      if (history[history.length - 1] !== trimmed) {
        history.push(trimmed)
        if (history.length > 100) {
          history.shift()
        }
      }
      historyCursorRef.current = -1
      draftBeforeHistoryRef.current = ''
    }

    const dataDisposable = term.onData((rawData) => {
      if (rawData === '\x03') {
        const selection = term.getSelection()
        if (selection && typeof navigator !== 'undefined' && navigator.clipboard) {
          void navigator.clipboard.writeText(selection)
          term.clearSelection()
          return
        }
        if (isRunningRef.current) {
          term.writeln('^C')
          inputBufferRef.current = ''
          onInterruptRef.current()
        } else {
          term.writeln('^C')
          inputBufferRef.current = ''
          historyCursorRef.current = -1
          renderShellPrompt()
        }
        return
      }

      // OnlineCompiler.io uses pre-supplied stdin: ignore mid-run typing so the terminal never fakes a live PTY.
      if (isRunningRef.current && !interactiveStdinSupportedRef.current) {
        return
      }

      if (rawData === '\x0c') {
        inputBufferRef.current = ''
        historyCursorRef.current = -1
        term.clear()
        if (!isRunningRef.current) {
          renderShellPrompt()
        }
        return
      }

      if (rawData === '\x04') {
        if (isRunningRef.current) {
          const pending = inputBufferRef.current
          inputBufferRef.current = ''
          onSendStdinLineRef.current(pending, true)
          term.writeln('^D')
        }
        return
      }

      if (rawData === '\x1b[A') {
        if (!isRunningRef.current && commandHistoryRef.current.length > 0) {
          if (historyCursorRef.current === -1) {
            draftBeforeHistoryRef.current = inputBufferRef.current
            historyCursorRef.current = commandHistoryRef.current.length - 1
          } else if (historyCursorRef.current > 0) {
            historyCursorRef.current -= 1
          }
          replaceInputLine(commandHistoryRef.current[historyCursorRef.current] ?? '')
        }
        return
      }

      if (rawData === '\x1b[B') {
        if (!isRunningRef.current && historyCursorRef.current !== -1) {
          if (historyCursorRef.current < commandHistoryRef.current.length - 1) {
            historyCursorRef.current += 1
            replaceInputLine(commandHistoryRef.current[historyCursorRef.current] ?? '')
          } else {
            historyCursorRef.current = -1
            replaceInputLine(draftBeforeHistoryRef.current)
          }
        }
        return
      }

      if (rawData.startsWith('\x1b')) {
        return
      }

      if (rawData.includes('\n') || (rawData.length > 1 && rawData.includes('\r'))) {
        const normalized = rawData.replace(/\r\n/g, '\n').replace(/\r/g, '\n')
        const lines = normalized.split('\n')
        for (let i = 0; i < lines.length; i++) {
          const part = lines[i]
          if (i < lines.length - 1) {
            const fullLine = inputBufferRef.current + part + '\n'
            inputBufferRef.current = ''
            term.writeln(part)
            recordCommandHistory(fullLine)
            onSendStdinLineRef.current(fullLine, false)
          } else if (part.length > 0) {
            inputBufferRef.current += part
            term.write(part)
          }
        }
        return
      }

      for (const ch of rawData) {
        if (ch === '\r') {
          const line = inputBufferRef.current + '\n'
          inputBufferRef.current = ''
          term.write('\r\n')
          recordCommandHistory(line)
          onSendStdinLineRef.current(line, false)
        } else if (ch === '\x7f' || ch === '\b') {
          if (inputBufferRef.current.length > 0) {
            inputBufferRef.current = inputBufferRef.current.slice(0, -1)
            term.write('\b \b')
          }
        } else if (ch >= ' ') {
          inputBufferRef.current += ch
          term.write(ch)
        }
      }
    })

    const scrollDisposable = term.onScroll((newViewportY) => {
      const baseY = term.buffer.active.baseY
      const atBottom = newViewportY >= baseY - 1
      if (atBottom !== autoScrollRef.current) {
        onAutoScrollChangeRef.current?.(atBottom)
      }
    })

    const ro =
      typeof ResizeObserver !== 'undefined'
        ? new ResizeObserver(() => {
            try {
              fitAddon.fit()
            } catch {
              // Ignore during unmount resize
            }
          })
        : null
    ro?.observe(hostRef.current)

    xtermRef.current = term
    fitAddonRef.current = fitAddon

    return () => {
      ro?.disconnect()
      scrollDisposable.dispose()
      dataDisposable.dispose()
      term.dispose()
      xtermRef.current = null
      fitAddonRef.current = null
    }
  }, [useXterm])

  useEffect(() => {
    if (isVisible && xtermRef.current) {
      try {
        fitAddonRef.current?.fit()
      } catch {
        // Ignore fit error while panel is hidden
      }
    }
  }, [isVisible])

  useEffect(() => {
    if (xtermRef.current) {
      xtermRef.current.options.fontSize = effectiveFontSize
      xtermRef.current.options.cursorStyle = terminalPrefs.cursorStyle
      xtermRef.current.options.cursorBlink = terminalPrefs.cursorBlink
      try {
        fitAddonRef.current?.fit()
      } catch {
        // Ignore fit error when panel collapsed
      }
    }
  }, [effectiveFontSize, terminalPrefs.cursorStyle, terminalPrefs.cursorBlink])

  useEffect(() => {
    if (!useXterm && autoScroll && fallbackScrollRef.current) {
      fallbackScrollRef.current.scrollTop = fallbackScrollRef.current.scrollHeight
    }
  }, [fallbackLines, useXterm, autoScroll])

  useImperativeHandle(
    terminalRef,
    () => ({
      write: (text: string) => {
        if (xtermRef.current) {
          xtermRef.current.write(text)
          if (autoScrollRef.current) {
            xtermRef.current.scrollToBottom()
          }
        } else {
          setFallbackLines((prev) => [...prev, text])
        }
      },
      writeln: (text: string) => {
        if (xtermRef.current) {
          xtermRef.current.writeln(text)
          if (autoScrollRef.current) {
            xtermRef.current.scrollToBottom()
          }
        } else {
          setFallbackLines((prev) => [...prev, `${text}\n`])
        }
      },
      writeStdout: (chunk: string) => {
        if (!chunk) return
        if (xtermRef.current) {
          xtermRef.current.write(chunk)
          if (autoScrollRef.current) {
            xtermRef.current.scrollToBottom()
          }
        } else {
          setFallbackLines((prev) => [...prev, chunk])
        }
      },
      writeStderr: (chunk: string) => {
        if (!chunk) return
        if (xtermRef.current) {
          xtermRef.current.write(`\x1b[31m${chunk}\x1b[0m`)
          if (autoScrollRef.current) {
            xtermRef.current.scrollToBottom()
          }
        } else {
          setFallbackLines((prev) => [...prev, chunk])
        }
      },
      writePrompt: () => {
        if (xtermRef.current && !isRunningRef.current) {
          xtermRef.current.write(`\x1b[36m${promptLabelRef.current}\x1b[0m`)
          if (autoScrollRef.current) {
            xtermRef.current.scrollToBottom()
          }
        }
      },
      clear: () => {
        inputBufferRef.current = ''
        historyCursorRef.current = -1
        if (xtermRef.current) {
          xtermRef.current.clear()
          if (!isRunningRef.current) {
            xtermRef.current.write(`\x1b[36m${promptLabelRef.current}\x1b[0m`)
          }
        } else {
          setFallbackLines([])
        }
      },
      focus: () => {
        xtermRef.current?.focus()
      },
    }),
    [],
  )

  const handleFallbackSubmit = (e: React.FormEvent) => {
    e.preventDefault()
    if (isProcessRunning && !interactiveStdinSupported) {
      return
    }
    const value = fallbackInput
    setFallbackInput('')
    const trimmed = value.trim()
    if (!isProcessRunning && trimmed) {
      const history = commandHistoryRef.current
      if (history[history.length - 1] !== trimmed) {
        history.push(trimmed)
        if (history.length > 100) history.shift()
      }
      historyCursorRef.current = -1
      draftBeforeHistoryRef.current = ''
    }
    if (xtermRef.current) {
      xtermRef.current.writeln(value)
    } else {
      setFallbackLines((prev) => [...prev, `${promptLabel}${value}\n`])
    }
    onSendStdinLine(`${value}\n`, false)
  }

  const handleFallbackKeyDown = (e: React.KeyboardEvent<HTMLInputElement>) => {
    if (isProcessRunning) return
    const history = commandHistoryRef.current
    if (e.key === 'ArrowUp') {
      if (history.length === 0) return
      e.preventDefault()
      if (historyCursorRef.current === -1) {
        draftBeforeHistoryRef.current = fallbackInput
        historyCursorRef.current = history.length - 1
      } else if (historyCursorRef.current > 0) {
        historyCursorRef.current -= 1
      }
      setFallbackInput(history[historyCursorRef.current] ?? '')
    } else if (e.key === 'ArrowDown') {
      if (historyCursorRef.current === -1) return
      e.preventDefault()
      if (historyCursorRef.current < history.length - 1) {
        historyCursorRef.current += 1
        setFallbackInput(history[historyCursorRef.current] ?? '')
      } else {
        historyCursorRef.current = -1
        setFallbackInput(draftBeforeHistoryRef.current)
      }
    }
  }

  return (
    <div className="flex h-full min-h-0 flex-col bg-canvas">
      {useXterm ? (
        <div
          ref={hostRef}
          data-testid="xterm-terminal-container"
          className="min-h-0 flex-1 overflow-hidden px-2 py-1"
        />
      ) : (
        <pre
          ref={fallbackScrollRef}
          data-testid="execution-stdout"
          onScroll={(e) => {
            const el = e.currentTarget
            const atBottom = el.scrollHeight - el.scrollTop - el.clientHeight <= 8
            if (atBottom !== autoScrollRef.current) {
              onAutoScrollChangeRef.current?.(atBottom)
            }
          }}
          style={{ fontSize: `${effectiveFontSize}px` }}
          className="min-h-0 flex-1 overflow-auto whitespace-pre-wrap break-words px-3 py-2 font-mono leading-relaxed text-ink"
        >
          {fallbackLines.length > 0
            ? fallbackLines.join('')
            : 'Sync Engine Integrated Terminal — Type "help" for commands, run files with node/python/javac/java/g++, or click Run (F5).'}
        </pre>
      )}

      <form
        onSubmit={handleFallbackSubmit}
        className="flex items-center gap-2 border-t border-border bg-sidebar/80 px-3 py-1"
      >
        <span className="shrink-0 font-mono text-[11px] font-semibold text-accent" aria-hidden="true">
          {isProcessRunning ? 'stdin>' : promptLabel}
        </span>
        <input
          type="text"
          aria-label="Terminal standard input"
          disabled={isProcessRunning && !interactiveStdinSupported}
          value={fallbackInput}
          onChange={(e) => setFallbackInput(e.target.value)}
          onKeyDown={handleFallbackKeyDown}
          placeholder={
            isProcessRunning
              ? interactiveStdinSupported
                ? 'Type program input and press Enter (Up/Down idle history)...'
                : 'Executing with pre-supplied stdin (live mid-run input unsupported by provider)...'
              : 'Enter command (help, ls, cd, mkdir, touch, node, python, javac, g++, run)...'
          }
          className="min-w-0 flex-1 bg-transparent font-mono text-xs text-ink placeholder:text-ink-subtle focus:outline-none disabled:cursor-not-allowed disabled:opacity-60"
        />
        {isProcessRunning && interactiveStdinSupported && (
          <button
            type="button"
            onClick={() => onSendStdinLine('', true)}
            title="Send End-of-File (Ctrl+D) to waiting input stream"
            className="rounded border border-border bg-surface px-2 py-0.5 text-[10px] font-medium text-ink-muted hover:bg-surface-elevated hover:text-ink"
          >
            Send EOF (Ctrl+D)
          </button>
        )}
      </form>
    </div>
  )
}
