// The single place that talks to the backend. Every other file imports from here.
// Default is mock mode (VITE_USE_MOCKS=true). Set VITE_USE_MOCKS=false to use the real backend at VITE_API_BASE.
import { mockTransport } from './mocks/transport'
import type {
  ApiErrorBody,
  AgentRunResult,
  AgentStatus,
  RemediationReport,
  ApprovalPayload,
  AutonomyResponse,
  AttributionView,
  ClosurePayload,
  CommandResponse,
  ExecuteActionPayload,
  HistoryResponse,
  Impact,
  Incident,
  IncidentDetail,
  IncidentPatch,
  IndicatorResponse,
  KillSwitchResponse,
  PlanResponse,
  Readyz,
  ReasonPayload,
  ReplayResult,
  Role,
  DatasetLoadResult,
  ScenariosResponse,
  ServicesResponse,
  SloConfig,
  SloPatch,
  SloPutResponse,
  VerificationPayload,
} from './types'

export const USE_MOCKS = import.meta.env.VITE_USE_MOCKS !== 'false'
export const API_BASE = (import.meta.env.VITE_API_BASE ?? 'http://localhost:8080').replace(/\/+$/, '')

/** Panels that still have no backend API endpoint (or are running under VITE_USE_MOCKS=true). */
export const MOCK_PANEL = {
  pipeline: USE_MOCKS,
}

export type Method = 'GET' | 'PUT' | 'POST' | 'PATCH'
export interface Req {
  method: Method
  path: string
  query?: Record<string, string | undefined>
  body?: unknown
  role: Role
  actor: string
}
type Transport = (req: Req) => Promise<unknown>

export interface ErrorInfo {
  error: string
  message: string
  detail?: unknown
}

export class ApiError extends Error {
  constructor(
    public status: number,
    public body: ApiErrorBody,
  ) {
    super(`${body.error}: ${body.message}`)
  }
}

export function toErrorInfo(e: unknown): ErrorInfo {
  if (e instanceof ApiError) return { error: e.body.error, message: e.body.message, detail: e.body.detail }
  if (e instanceof Error) return { error: 'CLIENT_ERROR', message: e.message }
  return { error: 'UNKNOWN_ERROR', message: String(e) }
}

const actorForRole = (r: Role) =>
  r
    .toLowerCase()
    .replace(/[^a-z0-9]+/g, '-')
    .replace(/^-|-$/g, '')

let lastOpsMode: string | null = null
export const getOpsMode = () => lastOpsMode

const httpTransport: Transport = async ({ method, path, query, body, role, actor }) => {
  const qs = new URLSearchParams(Object.entries(query ?? {}).filter((e): e is [string, string] => e[1] !== undefined && e[1] !== ''))
  const suffix = qs.size ? `${path}?${qs}` : path
  const url = API_BASE ? `${API_BASE}${suffix}` : suffix
  let res: Response
  try {
    res = await fetch(url, {
      method,
      headers: {
        'X-Role': role,
        'X-Actor': actor,
        ...(body !== undefined ? { 'Content-Type': 'application/json' } : {}),
      },
      body: body !== undefined ? JSON.stringify(body) : undefined,
    })
  } catch {
    throw new ApiError(0, { error: 'UNREACHABLE', message: `Cannot reach API at ${API_BASE || 'this host'}` })
  }
  const opsMode = res.headers.get('X-Ops-Mode')
  if (opsMode) lastOpsMode = opsMode
  else if (res.ok && path === '/readyz') lastOpsMode = null
  const json: unknown = await res.json().catch(() => null)
  if (!res.ok) {
    const e = (json && typeof json === 'object' ? json : {}) as Partial<ApiErrorBody>
    throw new ApiError(res.status, {
      error: typeof e.error === 'string' && e.error ? e.error : `HTTP_${res.status}`,
      message: typeof e.message === 'string' && e.message ? e.message : `Request failed with HTTP ${res.status}`,
      detail: e.detail,
    })
  }
  return json
}

let currentRole: Role = 'SRE on call'
export const setRole = (r: Role) => {
  currentRole = r
}
export const getRole = () => currentRole

async function call<T>(
  method: Method,
  path: string,
  opts: { query?: Req['query']; body?: unknown } = {},
): Promise<T> {
  const transport: Transport = USE_MOCKS ? mockTransport : httpTransport
  return (await transport({
    method,
    path,
    role: currentRole,
    actor: actorForRole(currentRole),
    query: opts.query,
    body: opts.body,
  })) as T
}

const enc = encodeURIComponent

export const api = {
  readyz: () => call<Readyz>('GET', '/readyz'),
  services: (scenario?: string) => call<ServicesResponse>('GET', '/services', { query: { scenario } }),
  getSlo: () => call<SloConfig>('GET', '/slo'),
  putSlo: (patch: SloPatch) => call<SloPutResponse>('PUT', '/slo', { body: patch }),
  scenarios: () => call<ScenariosResponse>('GET', '/scenarios'),
  loadDataset: (path: string) => call<DatasetLoadResult>('POST', '/admin/dataset', { body: { path } }),
  replay: (file: string) => call<ReplayResult>('POST', '/scenarios/replay', { query: { file } }),
  indicator: (datasetId: string, service?: string) =>
    call<IndicatorResponse>('GET', `/scenarios/${enc(datasetId)}/indicator`, { query: { service } }),
  scenarioAttribution: (datasetId: string) =>
    call<AttributionView>('GET', `/scenarios/${enc(datasetId)}/attribution`),
  scenarioImpact: (datasetId: string) =>
    call<Impact>('GET', `/scenarios/${enc(datasetId)}/impact`),
  observations: (scenario: string, kind: string, limit = 100) =>
    call<{ items?: unknown[] }>('GET', '/observations', { query: { scenario, kind, limit: String(limit) } }),

  // Real slice-A6 incident, timeline, severity, and lifecycle endpoints
  incidents: (filters?: { severity?: string; status?: string; service?: string }) =>
    call<Incident[]>('GET', '/incidents', { query: filters }),
  incident: (id: string) => call<IncidentDetail>('GET', `/incidents/${enc(id)}`),
  timeline: (id: string) => call<HistoryResponse>('GET', `/incidents/${enc(id)}/timeline`),
  history: (id: string) => call<HistoryResponse>('GET', `/history/${enc(id)}`),
  patchIncident: (id: string, patch: IncidentPatch) =>
    call<CommandResponse>('PATCH', `/incidents/${enc(id)}`, { body: patch }),
  proposePlan: (id: string, body: Record<string, unknown> = {}) =>
    call<PlanResponse>('POST', `/incidents/${enc(id)}/plans`, { body }),
  approveOrReject: (id: string, payload: ApprovalPayload) =>
    call<CommandResponse>('POST', `/incidents/${enc(id)}/approvals`, { body: payload }),
  executeAction: (id: string, payload: ExecuteActionPayload) =>
    call<CommandResponse>('POST', `/incidents/${enc(id)}/actions`, { body: payload }),
  verify: (id: string, payload: VerificationPayload) =>
    call<CommandResponse>('POST', `/incidents/${enc(id)}/verification`, { body: payload }),
  close: (id: string, payload: ClosurePayload) =>
    call<CommandResponse>('POST', `/incidents/${enc(id)}/closure`, { body: payload }),
  escalate: (id: string, payload: ReasonPayload) =>
    call<CommandResponse>('POST', `/incidents/${enc(id)}/escalation`, { body: payload }),
  resume: (id: string, payload: ReasonPayload) =>
    call<CommandResponse>('POST', `/incidents/${enc(id)}/resume`, { body: payload }),
  reopen: (id: string, payload: ReasonPayload) =>
    call<CommandResponse>('POST', `/incidents/${enc(id)}/reopen`, { body: payload }),

  // Agent (docs/API-CONTRACT.md C2)
  remediation: (id: string) => call<RemediationReport>('GET', `/incidents/${enc(id)}/remediation`),
  agentStatus: () => call<AgentStatus>('GET', '/agent/status'),
  agentRun: (id: string) => call<AgentRunResult>('POST', `/incidents/${enc(id)}/agent/run`, { body: {} }),
  setAutonomy: (id: string, level: string, reason: string) =>
    call<AutonomyResponse>('PUT', `/incidents/${enc(id)}/autonomy`, { body: { level, reason } }),
  setKillSwitch: (on: boolean, reason: string) => call<KillSwitchResponse>('POST', '/agent/kill-switch', { body: { on, reason } }),
}
