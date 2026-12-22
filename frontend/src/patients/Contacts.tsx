import type { PatientAddress, PatientContact } from '../api'
import { RecordedTime } from '../time'
import { NotRecorded } from './PatientTable'

const USES: Record<string, string> = {
  home: 'Home',
  work: 'Work',
  mobile: 'Mobile',
  temp: 'Temporary',
  old: 'Old',
  billing: 'Billing',
}

const SYSTEMS: Record<string, string> = {
  phone: 'phone',
  fax: 'fax',
  email: 'email',
  pager: 'pager',
  url: 'web address',
  sms: 'text messages',
}

/** A use is what tells an old address from a current one, so an unknown one is shown as it is. */
function label(use: string | null, what: string): string {
  const text = use === null ? what : `${USES[use] ?? use} ${what}`
  return text.charAt(0).toUpperCase() + text.slice(1)
}

export function Addresses({ addresses }: { addresses: PatientAddress[] }) {
  if (addresses.length === 0) {
    return <NotRecorded />
  }
  return (
    <ul className="contacts">
      {addresses.map((address) => (
        <li key={JSON.stringify(address)}>
          <span className="unknown">
            {label(address.use, address.type === 'postal' ? 'address, for mail only' : 'address')}
            <Validity {...address} />
          </span>
          <address>{address.lines.join('\n')}</address>
        </li>
      ))}
    </ul>
  )
}

/** Not as links: a click would hand the number to another program. */
export function Contacts({ contacts }: { contacts: PatientContact[] }) {
  if (contacts.length === 0) {
    return <NotRecorded />
  }
  return (
    <ul className="contacts">
      {contacts.map((contact) => (
        <li key={JSON.stringify(contact)}>
          <span className="unknown">
            {label(contact.use, SYSTEMS[contact.system ?? ''] ?? 'contact')}
            <Validity {...contact} />
          </span>{' '}
          {contact.value}
        </li>
      ))}
    </ul>
  )
}

function Validity({ from, until }: { from: string | null; until: string | null }) {
  return (
    <>
      {from !== null && <> from <RecordedTime value={from} /></>}
      {until !== null && <> until <RecordedTime value={until} /></>}
    </>
  )
}
