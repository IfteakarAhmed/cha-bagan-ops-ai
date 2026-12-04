// The single place that talks to the backend. Every other file imports from here.
// Default is mock mode (VITE_USE_MOCKS=true). Set VITE_USE_MOCKS=false to use the real backend at VITE_API_BASE.
import { mockTransport } from './mocks/transport'
import type {
  ApiErrorBody,
  AttributionView,
  HistoryResponse,
  Impact,
  Incident,
  IncidentDetail,
  IncidentPatch,
  IndicatorResponse,
  Readyz,
  ReplayResult,
  Role,
  ScenariosResponse,
  ServicesResponse,
  SloConfig,
  SloPatch,
  SloPutResponse,
} from './types'

export const USE_MOCKS = import.meta.env.VITE_USE_MOCKS !== 'false'
export const API_BASE = (import.meta.env.VITE_API_BASE ?? 'http://localhost:8080').replace(/\/+$/, '')

/** Which panels currently rely on mock data (either because USE_MOCKS=true or the endpoint is not on the backend yet). */
export const MOCK_PANEL = {
  incidents: true,
  lifecycle: true,
  history: true,
  pipeline: USE_MOCKS,
  impact: USE_MOCKS,
}

export type Method = 'GET' | 'PUT' | 'POST' | 'PATCH'
export interface Req {
  method: Method
  path: string
  query?: Record<string, string | undefined>
  body?: unknown
  role: Role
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

const httpTransport: Transport = async ({ method, path, query, body, role }) => {
  const qs = new URLSearchParams(Object.entries(query ?? {}).filter((e): e is [string, string] => e[1] !== undefined))
  const suffix = qs.size ? `${path}?${qs}` : path
  const url = API_BASE ? `${API_BASE}${suffix}` : suffix
  let res: Response
  try {
    res = await fetch(url, {
      method,
      headers: { 'X-Role': role, ...(body !== undefined ? { 'Content-Type': 'application/json' } : {}) },
      body: body !== undefined ? JSON.stringify(body) : undefined,
    })
  } catch {
    throw new ApiError(0, { error: 'UNREACHABLE', message: `Cannot reach API at ${API_BASE || 'this host'}` })
  }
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

let role: Role = 'SRE on call'
export const setRole = (r: Role) => {
  role = r
}

async function call<T>(
  method: Method,
  path: string,
  opts: { query?: Req['query']; body?: unknown; mockOnly?: boolean } = {},
): Promise<T> {
  const transport: Transport = USE_MOCKS || opts.mockOnly ? mockTransport : httpTransport
  return (await transport({ method, path, role, query: opts.query, body: opts.body })) as T
}

const enc = encodeURIComponent

export const api = {
  // Real backend endpoints (on origin/main)
  readyz: () => call<Readyz>('GET', '/readyz'),
  services: (scenario?: string) => call<ServicesResponse>('GET', '/services', { query: { scenario } }),
  getSlo: () => call<SloConfig>('GET', '/slo'),
  putSlo: (patch: SloPatch) => call<SloPutResponse>('PUT', '/slo', { body: patch }),
  scenarios: () => call<ScenariosResponse>('GET', '/scenarios'),
  replay: (file: string) => call<ReplayResult>('POST', '/scenarios/replay', { query: { file } }),
  indicator: (datasetId: string, service?: string) =>
    call<IndicatorResponse>('GET', `/scenarios/${enc(datasetId)}/indicator`, { query: { service } }),
  scenarioAttribution: (datasetId: string) =>
    call<AttributionView>('GET', `/scenarios/${enc(datasetId)}/attribution`),
  scenarioImpact: (datasetId: string) =>
    call<Impact>('GET', `/scenarios/${enc(datasetId)}/impact`),
  observations: (scenario: string, kind: string, limit = 100) =>
    call<{ items?: unknown[] }>('GET', '/observations', { query: { scenario, kind, limit: String(limit) } }),

  // Mock-only endpoints (not yet on backend)
  incidents: () => call<Incident[]>('GET', '/incidents', { mockOnly: true }),
  incident: (id: string) => call<IncidentDetail>('GET', `/incidents/${enc(id)}`, { mockOnly: true }),
  history: (id: string) => call<HistoryResponse>('GET', `/history/${enc(id)}`, { mockOnly: true }),
  patchIncident: (id: string, patch: IncidentPatch) =>
    call<IncidentDetail>('PATCH', `/incidents/${enc(id)}`, { body: patch, mockOnly: true }),
}
