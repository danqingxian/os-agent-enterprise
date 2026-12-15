import router from '../router'

export type Lifecycle = 'QUEUED' | 'RUNNING' | 'WAITING_APPROVAL' | 'SUCCEEDED'
  | 'FAILED' | 'CANCELLED' | 'REJECTED' | 'EXPIRED' | 'NEEDS_REVIEW'
export type Mode = 'workflow' | 'agent'
export type PluginAction = 'enable' | 'disable' | 'refresh'
export type Decision = 'approve' | 'reject'
export interface Tool {
  name: string
  description: string
  risk: string
  inputSchema: Record<string, unknown>
}
export interface Server {
  id: string
  name: string
  nodeId: string
  transport: string
  enabled: boolean
  status: 'ONLINE' | 'OFFLINE' | 'DISABLED'
  error?: string
  tools: Tool[]
}
export interface Step {
  serverId: string
  tool: string
  args: Record<string, unknown>
}
export interface Workflow {
  id: string
  name: string
  description: string
  nodeId: string
  steps: Step[]
  builtin: boolean
}
export interface Catalog {
  permissions: string[]
  modelAvailable: boolean
  servers: Server[]
  workflows: Workflow[]
}
export interface RunInput {
  nodeId: string
  mode: Mode
  input: string
  workflowId?: string
}
export interface RunEvent {
  seq: number
  kind: string
  message: string
  at: string
  data?: unknown
}
export class RuntimeError extends Error {
  constructor(public status: number, message: string) { super(message) }
}

export interface Run extends RunInput {
  id: string
  status: Lifecycle
  createdAt: string
  updatedAt: string
  answer?: string
  error?: string
  events?: RunEvent[]
  approval?: { id: string; tool: string; args: Record<string, unknown>; expiresAt: string }
}

export const statusNames: Record<Lifecycle, string> = {
  QUEUED: '排队中', RUNNING: '执行中', WAITING_APPROVAL: '待审批',
  SUCCEEDED: '已完成', FAILED: '失败', CANCELLED: '已取消', REJECTED: '已驳回',
  EXPIRED: '已过期', NEEDS_REVIEW: '待人工核查',
}
export const isActive = (status: Lifecycle) =>
  status === 'QUEUED' || status === 'RUNNING' || status === 'WAITING_APPROVAL'

export function localTime(at: string, seconds = false) {
  const date = new Date(at)
  if (!Number.isFinite(date.getTime())) return '—'
  return date.toLocaleString('zh-CN', {
    month: '2-digit', day: '2-digit', hour: '2-digit', minute: '2-digit',
    ...(seconds ? { second: '2-digit' } : {}), hour12: false,
  })
}

// V2 uses raw JSON. The legacy Axios wrapper transforms response keys and timestamps.
async function request<T>(path: string, method = 'GET', body?: unknown): Promise<T> {
  const jwt = localStorage.getItem('token')
  const controller = new AbortController()
  const timeout = window.setTimeout(() => controller.abort(), 30_000)
  try {
    const response = await fetch('/api/v1/runtime' + path, {
      method,
      headers: {
        Authorization: 'Bearer ' + jwt,
        ...(body === undefined ? {} : { 'Content-Type': 'application/json' }),
      },
      body: body === undefined ? undefined : JSON.stringify(body),
      signal: controller.signal,
      cache: 'no-store',
    })
    if (!response.ok) {
      if (response.status === 401 && localStorage.getItem('token') === jwt) {
        localStorage.removeItem('token')
        localStorage.removeItem('user')
        void router.replace('/login')
      }
      const error = await response.json().catch(() => null)
      const detail = Array.isArray(error?.detail)
        ? error.detail.map((d: { msg?: string }) => d.msg).filter(Boolean).join('，')
        : error?.detail ?? error?.message
      throw new RuntimeError(response.status, typeof detail === 'string' && detail ? detail : `巡检服务请求失败（HTTP ${response.status}）`)
    }
    if (path.endsWith('/report')) return await response.text() as T
    const text = await response.text()
    if (!text && method !== 'DELETE') throw new Error('巡检服务未返回数据，请刷新确认最新状态')
    return (text ? JSON.parse(text) : undefined) as T
  } catch (error) {
    if (controller.signal.aborted) throw new Error('巡检服务响应超时，请刷新确认最新状态')
    if (error instanceof SyntaxError) throw new Error('巡检服务返回的格式异常，请检查后端代理')
    if (error instanceof TypeError) throw new Error('无法连接巡检服务，请检查网络和后端服务')
    throw error
  } finally {
    window.clearTimeout(timeout)
  }
}

const runPath = (id: string) => '/runs/' + encodeURIComponent(id)
export const runtime = {
  catalog: () => request<Catalog>('/catalog'),
  server: (id: string, action: PluginAction) =>
    request<Server>(`/servers/${encodeURIComponent(id)}/${action}`, 'POST'),
  createWorkflow: (workflow: Omit<Workflow, 'builtin'>) => request<Workflow>('/workflows', 'POST', workflow),
  removeWorkflow: (id: string) => request<void>('/workflows/' + encodeURIComponent(id), 'DELETE'),
  list: () => request<Run[]>('/runs'),
  start: (input: RunInput) => request<Run>('/runs', 'POST', input),
  detail: (id: string) => request<Run>(runPath(id)),
  cancel: (id: string) => request<Run>(runPath(id) + '/cancel', 'POST'),
  decide: (id: string, approvalId: string, decision: Decision, comment: string) =>
    request<Run>(runPath(id) + '/decision', 'POST', { approvalId, decision, comment }),
  report: (id: string) => request<string>(runPath(id) + '/report'),
}
