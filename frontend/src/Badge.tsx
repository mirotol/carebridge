const ICONS = {
  good: 'M3 8.5l3.5 3.5L13 4.5',
  bad: 'M4 4l8 8M12 4l-8 8',
  busy: 'M8 4v4l2.5 2.5M8 1.5a6.5 6.5 0 1 1 0 13a6.5 6.5 0 0 1 0-13',
  neutral: 'M2.5 2.5h7v7h-7zM6.5 12.5v1h7v-7h-1',
  warning: 'M8 2L1.5 13.5h13zM8 6.5v3.2M8 11.5v.2',
}

export type BadgeKind = keyof typeof ICONS

/** Says everything in words. Color and icon only make it quicker to spot. */
export function Badge({ kind, children }: { kind: BadgeKind; children: string }) {
  return (
    <span className={`badge badge-${kind}`}>
      <svg viewBox="0 0 16 16" aria-hidden="true">
        <path d={ICONS[kind]} />
      </svg>
      {children}
    </span>
  )
}
