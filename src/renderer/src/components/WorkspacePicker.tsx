import { useEffect, useId, useLayoutEffect, useRef, useState } from 'react'
import { Check, ChevronDown, HardDrive, LayoutTemplate, Map, Mountain, PanelLeft, Route, Smartphone } from 'lucide-react'
import { controlsMoved } from './movable-panel'
import { workspaces, type WorkspaceLayout } from './workspace-layout'

const symbols = { atlas: Map, roadbook: Route, summit: Mountain, expedition: HardDrive, relay: Smartphone, classic: PanelLeft }

export function WorkspacePicker({ value, onChange }: {
  value: WorkspaceLayout; onChange: (layout: WorkspaceLayout) => void
}) {
  const root = useRef<HTMLDivElement>(null)
  const trigger = useRef<HTMLButtonElement>(null)
  const id = useId()
  const [active, setActive] = useState<number | null>(null)
  const selected = workspaces.findIndex(w => w.id === value)
  const open = active !== null
  const close = () => {
    setActive(null)
    trigger.current?.focus({ preventScroll: true })
  }

  useEffect(() => {
    if (!open) return
    const outside = (e: PointerEvent) => {
      if (!root.current?.contains(e.target as Node)) setActive(null)
    }
    document.addEventListener('pointerdown', outside, true)
    return () => document.removeEventListener('pointerdown', outside, true)
  }, [open])

  useLayoutEffect(() => {
    root.current?.closest('[data-map-surface]')?.dispatchEvent(new Event(controlsMoved))
  }, [open])
  useLayoutEffect(() => {
    if (active !== null) document.getElementById(id + '-' + active)?.focus()
  }, [active, id])

  return <div className="workspace-picker" ref={root}
    onBlur={e => { if (!e.currentTarget.contains(e.relatedTarget)) setActive(null) }}
    onKeyDown={e => {
      if (e.nativeEvent.isComposing || e.altKey || e.ctrlKey || e.metaKey) return
      const n = workspaces.length
      switch (e.key) {
        case 'ArrowDown': setActive(active === null ? selected : (active + 1) % n); break
        case 'ArrowUp': setActive(active === null ? selected : (active + n - 1) % n); break
        case 'Home': if (!open) return; setActive(0); break
        case 'End': if (!open) return; setActive(n - 1); break
        case 'Escape': if (!open) return; close(); break
        default: return
      }
      e.preventDefault()
      e.stopPropagation()
    }}>
    <button type="button" ref={trigger} className="ui-glass ui-map-tool" data-testid="workspace-layout"
      aria-haspopup="menu" aria-expanded={open} aria-label="切换工作台布局"
      title={'工作台布局 · ' + workspaces[selected].name} aria-controls={open ? id : undefined}
      onClick={() => setActive(open ? null : selected)}>
      <LayoutTemplate size={18} aria-hidden="true" />
      <span aria-hidden="true">{value === 'classic' ? '布局' : workspaces[selected].name}<ChevronDown size={13} /></span>
    </button>
    {open && <div id={id} className="workspace-menu island-enter" role="menu" data-map-toolbar="" aria-label="工作台布局">
      {workspaces.map(({ id: layout, name, hint }, index) => {
        const Icon = symbols[layout]
        return <button key={layout} type="button" id={id + '-' + index} role="menuitemradio" data-testid={'layout-' + layout}
          aria-checked={layout === value} tabIndex={index === active ? 0 : -1}
          onClick={() => { close(); if (layout !== value) onChange(layout) }}>
          <Icon size={19} aria-hidden="true" />
          <span>{name}<small>{hint}</small></span>
          {value === layout && <Check size={16} aria-hidden="true" />}
        </button>
      })}
    </div>}
  </div>
}
