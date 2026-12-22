import type * as monaco from 'monaco-editor'
import type { EditorProblemItem } from '../../types/execution'

const registeredMonacoApis = new WeakSet<object>()

interface CompletionEntry {
  label: string
  detail: string
  insertText: string
  documentation: string
  isSnippet?: boolean
}

const SNIPPETS_BY_LANG: Record<string, CompletionEntry[]> = {
  python: [
    {
      label: 'input',
      detail: 'input(prompt)',
      insertText: 'input("${1:Enter value: }")',
      documentation: 'Read a line from standard input.',
      isSnippet: true,
    },
    {
      label: 'int_input',
      detail: 'int(input())',
      insertText: 'int(input("${1:Enter number: }"))',
      documentation: 'Read and parse an integer from standard input.',
      isSnippet: true,
    },
    {
      label: 'map_ints',
      detail: 'list(map(int, input().split()))',
      insertText: 'list(map(int, input().split()))',
      documentation: 'Read space-separated integers into a list.',
    },
    {
      label: 'def',
      detail: 'Define Python function',
      insertText: 'def ${1:solve}(${2}):\n\t${3:pass}',
      documentation: 'Function definition block.',
      isSnippet: true,
    },
    {
      label: 'ifmain',
      detail: 'Entry-point guard',
      insertText: 'if __name__ == "__main__":\n\t${1:main()}',
      documentation: 'Python script main guard.',
      isSnippet: true,
    },
  ],
  java: [
    {
      label: 'main',
      detail: 'public static void main',
      insertText: 'public static void main(String[] args) {\n\t${1}\n}',
      documentation: 'Standard Java entry point method.',
      isSnippet: true,
    },
    {
      label: 'sout',
      detail: 'System.out.println',
      insertText: 'System.out.println(${1});',
      documentation: 'Print line to standard output.',
      isSnippet: true,
    },
    {
      label: 'scanner',
      detail: 'Scanner(System.in)',
      insertText: 'Scanner ${1:sc} = new Scanner(System.in);',
      documentation: 'Create interactive Scanner for System.in.',
      isSnippet: true,
    },
    {
      label: 'br',
      detail: 'BufferedReader(InputStreamReader)',
      insertText: 'BufferedReader ${1:br} = new BufferedReader(new InputStreamReader(System.in));',
      documentation: 'Create fast buffered reader on System.in.',
      isSnippet: true,
    },
  ],
  c: [
    {
      label: 'main',
      detail: 'int main(void)',
      insertText: '#include <stdio.h>\n\nint main(void) {\n\t${1}\n\treturn 0;\n}',
      documentation: 'Standard C program template.',
      isSnippet: true,
    },
    {
      label: 'printf',
      detail: 'printf(format, ...)',
      insertText: 'printf("${1:%d\\n}", ${2});',
      documentation: 'Formatted output to stdout.',
      isSnippet: true,
    },
    {
      label: 'scanf',
      detail: 'scanf(format, &var)',
      insertText: 'scanf("${1:%d}", &${2:x});',
      documentation: 'Read formatted input from stdin.',
      isSnippet: true,
    },
    {
      label: 'fgets',
      detail: 'fgets(buf, sizeof(buf), stdin)',
      insertText: 'fgets(${1:buf}, sizeof(${1:buf}), stdin);',
      documentation: 'Read line safely from stdin.',
      isSnippet: true,
    },
  ],
  cpp: [
    {
      label: 'main',
      detail: 'C++ std::cin/cout template',
      insertText: '#include <iostream>\nusing namespace std;\n\nint main() {\n\t${1}\n\treturn 0;\n}',
      documentation: 'Standard C++ program template.',
      isSnippet: true,
    },
    {
      label: 'cout',
      detail: 'cout << ... << endl',
      insertText: 'cout << ${1} << endl;',
      documentation: 'Write to standard output and flush.',
      isSnippet: true,
    },
    {
      label: 'getline',
      detail: 'getline(cin, str)',
      insertText: 'getline(cin, ${1:line});',
      documentation: 'Read a full line from stdin.',
      isSnippet: true,
    },
  ],
}

export function registerMonacoIdeEnhancements(monacoApi: typeof monaco): void {
  if (!monacoApi || registeredMonacoApis.has(monacoApi)) {
    return
  }
  registeredMonacoApis.add(monacoApi)

  if (!monacoApi.languages || typeof monacoApi.languages.registerCompletionItemProvider !== 'function') {
    return
  }

  for (const [langId, entries] of Object.entries(SNIPPETS_BY_LANG)) {
    monacoApi.languages.registerCompletionItemProvider(langId, {
      provideCompletionItems(model, position) {
        const word = model.getWordUntilPosition(position)
        const range = {
          startLineNumber: position.lineNumber,
          endLineNumber: position.lineNumber,
          startColumn: word.startColumn,
          endColumn: word.endColumn,
        }
        return {
          suggestions: entries.map((item) => ({
            label: item.label,
            kind: item.isSnippet
              ? monacoApi.languages.CompletionItemKind.Snippet
              : monacoApi.languages.CompletionItemKind.Function,
            detail: item.detail,
            documentation: item.documentation,
            insertText: item.insertText,
            insertTextRules: item.isSnippet
              ? monacoApi.languages.CompletionItemInsertTextRule.InsertAsSnippet
              : undefined,
            range,
          })),
        }
      },
    })

    if (typeof monacoApi.languages.registerHoverProvider === 'function') {
      monacoApi.languages.registerHoverProvider(langId, {
        provideHover(model, position) {
          const word = model.getWordAtPosition(position)
          if (!word) return null
          const match = entries.find((e) => e.label === word.word)
          if (!match) return null
          return {
            range: {
              startLineNumber: position.lineNumber,
              endLineNumber: position.lineNumber,
              startColumn: word.startColumn,
              endColumn: word.endColumn,
            },
            contents: [
              { value: `**${match.detail}**` },
              { value: match.documentation },
            ],
          }
        },
      })
    }
  }
}

export function collectMonacoMarkers(
  monacoApi: typeof monaco,
  fileLookupByPath: Map<string, { fileId: string; name: string }>,
): EditorProblemItem[] {
  if (!monacoApi?.editor || typeof monacoApi.editor.getModelMarkers !== 'function') {
    return []
  }
  const markers = monacoApi.editor.getModelMarkers({})
  const items: EditorProblemItem[] = []
  for (let idx = 0; idx < markers.length; idx++) {
    const marker = markers[idx]
    const rawPath = marker.resource?.path ?? ''
    const match =
      fileLookupByPath.get(rawPath) ??
      fileLookupByPath.get(rawPath.replace(/^\/+/, '/')) ??
      null
    if (!match) continue
    const severity: EditorProblemItem['severity'] =
      marker.severity >= 8 ? 'error' : marker.severity >= 4 ? 'warning' : 'info'
    items.push({
      id: `monaco:${match.fileId}:${marker.startLineNumber}:${marker.startColumn}:${idx}`,
      fileId: match.fileId,
      fileName: match.name,
      severity,
      message: marker.message,
      line: marker.startLineNumber,
      column: marker.startColumn,
      source: marker.owner || 'monaco',
    })
  }
  return items
}
