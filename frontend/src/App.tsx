import { useState } from 'react'
import { setRole } from './api'
import { AgentProvider } from './components/agent/AgentContext'
import { KillSwitchBanner } from './components/agent/KillSwitchBanner'
import { DashboardPage } from './components/dashboard/DashboardPage'
import { IncidentDetail } from './components/incidents/IncidentDetail'
import { IncidentList } from './components/incidents/IncidentList'
import { TopBar } from './components/layout/TopBar'
import { ScenarioRunner } from './components/runner/ScenarioRunner'
import { ServicesPage } from './components/services/ServicesPage'
import { SloConfigPage } from './components/slo/SloConfigPage'
import { ROLES, type Role } from './types'

const TABS = ['Dashboard', 'Scenario Runner', 'Services', 'Incidents', 'SLO config'] as const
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

  function openIncident(id: string) {
    setIncident(id)
    setTab('Incidents')
  }

  return (
    <AgentProvider>
    <div className="min-h-screen text-slate-100">
      <div className="sticky top-0 z-30">
        <TopBar role={role} onRole={changeRole} />
        <KillSwitchBanner />
      </div>
      <nav className="flex gap-1 border-b border-white/[0.07] bg-slate-950/45 px-6 backdrop-blur-md">
        {TABS.map((t) => {
          const active = t === tab
          return (
            <button
              key={t}
              onClick={() => setTab(t)}
              className={`relative px-4 py-3 text-sm font-medium transition-colors duration-150 ${
                active ? 'text-sky-200' : 'text-slate-400 hover:text-slate-100'
              }`}
            >
              {t}
              <span
                className={`absolute inset-x-2 bottom-0 h-0.5 rounded-full bg-gradient-to-r from-sky-400 to-indigo-400 transition-all duration-200 ${
                  active ? 'scale-x-100 opacity-100 shadow-[0_0_12px_rgba(56,189,248,0.85)]' : 'scale-x-0 opacity-0'
                }`}
              />
            </button>
          )
        })}
      </nav>
      <main key={tab} className="animate-panel-in mx-auto max-w-[1440px] p-6">
        {tab === 'Dashboard' && <DashboardPage onOpenIncident={openIncident} />}
        {tab === 'Scenario Runner' && <ScenarioRunner onOpenIncident={openIncident} />}
        {tab === 'Services' && <ServicesPage />}
        {tab === 'Incidents' && (
          <div className="grid gap-5 lg:grid-cols-[23rem_1fr]">
            <IncidentList selected={incident} onSelect={setIncident} />
            {incident ? (
              <div key={incident} className="animate-panel-in">
                <IncidentDetail id={incident} />
              </div>
            ) : (
              <div className="flex items-center justify-center rounded-xl border border-dashed border-white/10 bg-slate-900/30 p-10 text-sm text-slate-400 backdrop-blur-sm">
                No incident selected. Pick one from the list, or go to Scenario Runner and click "Run scenario A end to end" to create one.
              </div>
            )}
          </div>
        )}
        {tab === 'SLO config' && <SloConfigPage />}
      </main>
    </div>
    </AgentProvider>
  )
}
