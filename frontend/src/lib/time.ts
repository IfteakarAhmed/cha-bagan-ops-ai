// All times arrive as ISO strings (UTC or with an offset) and are shown in BST, UTC+06:00.
const fmt = new Intl.DateTimeFormat('en-GB', {
  timeZone: 'Asia/Dhaka',
  year: 'numeric',
  month: '2-digit',
  day: '2-digit',
  hour: '2-digit',
  minute: '2-digit',
  second: '2-digit',
  hourCycle: 'h23',
})

export function bst(iso: string | null | undefined): string {
  if (!iso) return '—'
  const d = new Date(iso)
  if (Number.isNaN(d.getTime())) return iso
  const p = Object.fromEntries(fmt.formatToParts(d).map((x) => [x.type, x.value]))
  return `${p.year}-${p.month}-${p.day} ${p.hour}:${p.minute}:${p.second} +06:00`
}

export const pct = (x: number, digits = 2) => `${(x * 100).toFixed(digits)}%`
export const num = (x: number) => x.toLocaleString('en-US')
export const burn = (x: number) => `${x >= 100 ? x.toFixed(0) : x.toFixed(1)}×`
