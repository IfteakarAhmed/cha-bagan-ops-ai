import { useState } from 'react'
import { setRole } from './api'
import { IncidentDetail } from './components/incidents/IncidentDetail'
import { IncidentList } from './components/incidents/IncidentList'
import { TopBar } from './components/layout/TopBar'
import { ScenarioRunner } from './components/runner/ScenarioRunner'
import { ServicesPage } from './components/services/ServicesPage'
import { SloConfigPage } from './components/slo/SloConfigPage'
import { ROLES, type Role } from './types'

const TABS = ['Scenario Runner', 'Services', 'Incidents', 'SLO config'] as const
type Tab = (typeof TABS)[number]

function loadRole(): Role {
  const saved = localStorage.getItem('role')
  const role = ROLES.find((r) => r === saved) ?? ROLES[0]
  setRole(role)
  return role
}

export default function App() {
  const [role, setRoleState] = useState<Role>(loadRole)
  const [tab, setTab] = useState<Tab>('Scenario Runner')
  const [incident, setIncident] = useState<string | null>(null)

  function changeRole(r: Role) {
    setRole(r)
    localStorage.setItem('role', r)
    setRoleState(r)
  }

  return (
    <div className="min-h-screen bg-slate-950 text-slate-200">
      <TopBar role={role} onRole={changeRole} />
      <nav className="flex gap-1 border-b border-slate-800 px-6">
        {TABS.map((t) => (
          <button key={t} onClick={() => setTab(t)} className={`border-b-2 px-4 py-2 text-sm ${t === tab ? 'border-sky-500 text-slate-100' : 'border-transparent text-slate-400 hover:text-slate-200'}`}>
            {t}
          </button>
        ))}
      </nav>
      <main className="mx-auto max-w-7xl p-6">
        {tab === 'Scenario Runner' && <ScenarioRunner />}
        {tab === 'Services' && <ServicesPage />}
        {tab === 'Incidents' && (
          <div className="grid gap-4 lg:grid-cols-[22rem_1fr]">
            <IncidentList selected={incident} onSelect={setIncident} />
            {incident ? <IncidentDetail key={incident} id={incident} /> : <p className="p-6 text-sm text-slate-500">Select an incident.</p>}
          </div>
        )}
        {tab === 'SLO config' && <SloConfigPage />}
      </main>
    </div>
  )
}
