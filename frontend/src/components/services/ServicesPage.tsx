import { api } from '../../api'
import { usePoll } from '../../hooks/usePoll'
import { Badge } from '../ui/Badge'
import { Card } from '../ui/Card'
import { ErrorNote } from '../ui/ErrorNote'

export function ServicesPage() {
  const res = usePoll(() => api.services(), 'services')
  const services = res.data?.services ?? []

  return (
    <Card
      title={`Services (${services.length})`}
      aside={res.data && <span className="font-mono text-xs text-slate-500">source: {res.data.directory_source}</span>}
    >
      <ErrorNote error={res.error} />
      {res.data && services.length === 0 && <p className="text-sm text-slate-500">No services returned by the API.</p>}
      {services.length > 0 && (
        <div className="overflow-x-auto">
          <table className="w-full text-xs">
            <thead className="text-left text-slate-500">
              <tr>
                <th className="px-2 py-1">ID</th>
                <th className="px-2">Name</th>
                <th className="px-2">Owner</th>
                <th className="px-2">Path</th>
                <th className="px-2">Directory</th>
              </tr>
            </thead>
            <tbody className="text-slate-300">
              {services.map((s) => (
                <tr key={s.id} className="border-t border-slate-800">
                  <td className="px-2 py-1.5 font-mono text-slate-100">{s.id}</td>
                  <td className="px-2">{s.name ?? '—'}</td>
                  <td className="px-2 font-mono">{s.owner ?? '—'}</td>
                  <td className="px-2">
                    {s.edge_path === true ? (
                      <Badge tone="info">edge path</Badge>
                    ) : s.edge_path === false ? (
                      <Badge>off edge</Badge>
                    ) : (
                      <Badge tone="warn">unknown</Badge>
                    )}
                  </td>
                  <td className="px-2">
                    {s.known ? (
                      <Badge tone="good">known</Badge>
                    ) : (
                      <Badge tone="warn" title={s.observed_in?.join(', ')}>
                        unlisted{s.observed_in?.length ? ` (${s.observed_in.join(', ')})` : ''}
                      </Badge>
                    )}
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
    </Card>
  )
}
