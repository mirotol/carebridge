/** A number means nothing without the system that assigned it, so both are always shown. */
export function Numbers({ numbers }: { numbers: { system: string | null; value: string }[] }) {
  if (numbers.length === 0) {
    return <span className="unknown">None</span>
  }
  return (
    <ul className="numbers">
      {numbers.map(({ system, value }) => (
        <li key={`${system}|${value}`}>
          <code>{value}</code>{' '}
          <span className="unknown">{system === null ? 'from an unknown system' : `from ${system}`}</span>
        </li>
      ))}
    </ul>
  )
}
