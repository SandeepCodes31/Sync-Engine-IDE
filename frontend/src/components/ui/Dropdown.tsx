import type { ReactNode } from 'react'
import { useEffect, useId, useRef, useState } from 'react'

interface DropdownProps {
  trigger: (props: {
    isOpen: boolean
    toggle: () => void
    controlsId: string
  }) => ReactNode
  children: (close: () => void) => ReactNode
  align?: 'left' | 'right'
  menuWidthClass?: string
  onOpenChange?: (open: boolean) => void
}

export function Dropdown({
  trigger,
  children,
  align = 'right',
  menuWidthClass = 'w-72',
  onOpenChange,
}: DropdownProps) {
  const [isOpen, setIsOpen] = useState(false)
  const containerRef = useRef<HTMLDivElement>(null)
  const menuId = useId()

  useEffect(() => {
    onOpenChange?.(isOpen)
  }, [isOpen, onOpenChange])

  useEffect(() => {
    if (!isOpen) return

    const handlePointerDown = (event: MouseEvent) => {
      if (!containerRef.current?.contains(event.target as Node)) {
        setIsOpen(false)
      }
    }

    const handleKeyDown = (event: KeyboardEvent) => {
      if (event.key === 'Escape') {
        setIsOpen(false)
      }
    }

    document.addEventListener('mousedown', handlePointerDown)
    document.addEventListener('keydown', handleKeyDown)
    return () => {
      document.removeEventListener('mousedown', handlePointerDown)
      document.removeEventListener('keydown', handleKeyDown)
    }
  }, [isOpen])

  const alignClass = align === 'right' ? 'right-0' : 'left-0'

  return (
    <div ref={containerRef} className="relative">
      {trigger({
        isOpen,
        toggle: () => setIsOpen((prev) => !prev),
        controlsId: menuId,
      })}
      {isOpen && (
        <div
          id={menuId}
          className={`absolute top-full z-30 mt-2 ${menuWidthClass} rounded-lg border border-border-strong bg-surface p-3 shadow-xl ${alignClass}`}
        >
          {children(() => setIsOpen(false))}
        </div>
      )}
    </div>
  )
}
