import type { InboundMessage } from '../api'
import { Badge } from '../Badge'
import { STATUSES, warningsOf } from './status'

export function StatusBadge({ message }: { message: InboundMessage }) {
  const { label, tone } = STATUSES[message.status]
  const warnings = warningsOf(message).length
  return (
    <span className="badges">
      <Badge kind={tone}>{label}</Badge>
      {warnings > 0 && <Badge kind="warning">{warnings === 1 ? '1 warning' : `${warnings} warnings`}</Badge>}
    </span>
  )
}
