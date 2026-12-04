// The single place that talks to the backend. Every other file imports from here.
// To use the real API instead of the mock layer: set VITE_USE_MOCKS=false (or change USE_MOCKS below).
import { mockTransport } from './mocks/transport'
import type {
  Attribution,
  ApiErrorBody,
  HistoryResponse,
  Incident,
  IncidentDetail,
  IncidentPatch,
  IndicatorResponse,
  ReplayResult,
  Readyz,
  Role,
  ScenariosResponse,
  ServicesResponse,
  SloConfig,
  SloPatch,
  SloPutResponse,
} from './types'

export const USE_MOCKS = import.meta.env.VITE_USE_MOCKS === 'true'

export type Method = 'GET' | 'PUT' | 'POST' | 'PATCH'
export interface Req {
  method: Method
  path: string
  query?: Record<string, string | undefined>
  body?: unknown
  role: Role
}
type Transport = (req: Req) => Promise<unknown>

export class ApiError extends Error {
  constructor(
    public status: number,
    public body: ApiErrorBody,
  ) {
    super(`${body.error}: ${body.message}`)
  }
}

const httpTransport: Transport = async ({ method, path, query, body, role }) => {
  const qs = new URLSearchParams(Object.entries(query ?? {}).filter((e): e is [string, string] => e[1] !== undefined))
  const url = qs.size ? `${path}?${qs}` : path
  let res: Response
  try {
    res = await fetch(url, {
      method,
      headers: { 'X-Role': role, ...(body !== undefined ? { 'Content-Type': 'application/json' } : {}) },
      body: body !== undefined ? JSON.stringify(body) : undefined,
    })
  } catch {
    throw new ApiError(0, { error: 'unreachable', message: 'API unreachable' })
  }
  const json: unknown = await res.json().catch(() => null)
  if (!res.ok) {
    const e = (json ?? {}) as Partial<ApiErrorBody>
    throw new ApiError(res.status, { error: e.error ?? 'http_error', message: e.message ?? `HTTP ${res.status}`, detail: e.detail })
  }
  return json
}

const transport: Transport = USE_MOCKS ? mockTransport : httpTransport

let role: Role = 'SRE on call'
export const setRole = (r: Role) => {
  role = r
}

async function call<T>(method: Method, path: string, opts: { query?: Req['query']; body?: unknown } = {}): Promise<T> {
  return (await transport({ method, path, role, ...opts })) as T
}

const enc = encodeURIComponent

export const api = {
  readyz: () => call<Readyz>('GET', '/readyz'),
  services: (scenario?: string) => call<ServicesResponse>('GET', '/services', { query: { scenario } }),
  getSlo: () => call<SloConfig>('GET', '/slo'),
  putSlo: (patch: SloPatch) => call<SloPutResponse>('PUT', '/slo', { body: patch }),
  scenarios: () => call<ScenariosResponse>('GET', '/scenarios'),
  replay: (file: string) => call<ReplayResult>('POST', '/scenarios/replay', { query: { file } }),
  indicator: (datasetId: string, service?: string) =>
    call<IndicatorResponse>('GET', `/scenarios/${enc(datasetId)}/indicator`, { query: { service } }),
  incidents: () => call<Incident[]>('GET', '/incidents'),
  incident: (id: string) => call<IncidentDetail>('GET', `/incidents/${enc(id)}`),
  history: (id: string) => call<HistoryResponse>('GET', `/history/${enc(id)}`),
  attribution: (id: string) => call<Attribution>('GET', `/incidents/${enc(id)}/attribution`),
  patchIncident: (id: string, patch: IncidentPatch) => call<IncidentDetail>('PATCH', `/incidents/${enc(id)}`, { body: patch }),
}
