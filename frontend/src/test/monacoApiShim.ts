export const SelectionDirection = {
  LTR: 0,
  RTL: 1,
} as const

export class Position {
  public readonly lineNumber: number
  public readonly column: number

  constructor(lineNumber: number, column: number) {
    this.lineNumber = lineNumber
    this.column = column
  }
}

export class Range {
  public readonly startLineNumber: number
  public readonly startColumn: number
  public readonly endLineNumber: number
  public readonly endColumn: number

  constructor(
    startLineNumber: number,
    startColumn: number,
    endLineNumber: number,
    endColumn: number,
  ) {
    this.startLineNumber = startLineNumber
    this.startColumn = startColumn
    this.endLineNumber = endLineNumber
    this.endColumn = endColumn
  }
}

export class Selection extends Range {
  public readonly selectionStartLineNumber: number
  public readonly selectionStartColumn: number
  public readonly positionLineNumber: number
  public readonly positionColumn: number

  constructor(
    selectionStartLineNumber: number,
    selectionStartColumn: number,
    positionLineNumber: number,
    positionColumn: number,
  ) {
    const isForward =
      selectionStartLineNumber < positionLineNumber ||
      (selectionStartLineNumber === positionLineNumber &&
        selectionStartColumn <= positionColumn)
    super(
      isForward ? selectionStartLineNumber : positionLineNumber,
      isForward ? selectionStartColumn : positionColumn,
      isForward ? positionLineNumber : selectionStartLineNumber,
      isForward ? positionColumn : selectionStartColumn,
    )
    this.selectionStartLineNumber = selectionStartLineNumber
    this.selectionStartColumn = selectionStartColumn
    this.positionLineNumber = positionLineNumber
    this.positionColumn = positionColumn
  }

  public getDirection(): number {
    if (
      this.positionLineNumber < this.selectionStartLineNumber ||
      (this.positionLineNumber === this.selectionStartLineNumber &&
        this.positionColumn < this.selectionStartColumn)
    ) {
      return SelectionDirection.RTL
    }
    return SelectionDirection.LTR
  }

  public setStartPosition(lineNumber: number, column: number): Selection {
    return new Selection(
      lineNumber,
      column,
      this.positionLineNumber,
      this.positionColumn,
    )
  }

  public setEndPosition(lineNumber: number, column: number): Selection {
    return new Selection(
      this.selectionStartLineNumber,
      this.selectionStartColumn,
      lineNumber,
      column,
    )
  }
}

export const KeyMod = { CtrlCmd: 2048 }
export const KeyCode = { KeyS: 49 }
export const editor = {}
export const languages = {}
