import { http } from './http';
export const api = {
  login: (d: any) => http.post('/auth/login', d), dashboard: () => http.get('/dashboard/summary'), nodes: () => http.get('/nodes'), createNode: (d: any) => http.post('/nodes', d), deleteNode: (id: any) => http.delete(`/nodes/${id}`), testNode: (id: any) => http.post(`/nodes/${id}/test`), nodeMetrics: (id: any) => http.get(`/nodes/${id}/metrics`), nodeTrends: (id: any, range?: string) => http.get(`/nodes/${id}/metrics/trends`, { params: { range: range || '1h' } }), sessions: () => http.get('/agent/sessions'), createSession: (d: any) => http.post('/agent/sessions', d), deleteSession: (id: any) => http.delete(`/agent/sessions/${id}`), send: (d: any) => http.post('/agent/messages', d), sendMultiAgent: (d: any) => http.post('/agent/messages/multi', d), sendSmart: (d: any) => http.post('/agent/messages/smart', d), clarify: (runId: any, d: any) => http.post(`/agent/runs/${runId}/clarify`, d), whitelistDecision: (runId: any, d: any) => http.post(`/agent/runs/${runId}/whitelist-decision`, d), runs: () => http.get('/agent/runs'), run: (id: any) => http.get(`/agent/runs/${id}`), messages: (id: any) => http.get(`/agent/sessions/${id}/messages`), cancel: (id: any) => http.post(`/agent/runs/${id}/cancel`), retry: (id: any) => http.post(`/agent/runs/${id}/retry`), report: (id: any) => http.get(`/agent/runs/${id}/report`), approvals: (status?: string, runId?: number) => http.get('/approvals', { params: { status, runId } }), approve: (id: any, comment: string) => http.post(`/approvals/${id}/approve`, { comment }), reject: (id: any, comment: string) => http.post(`/approvals/${id}/reject`, { comment }), tools: () => http.get('/tools'), toolStats: () => http.get('/tools/stats'), dryRun: (d: any) => http.post('/tools/dry-run', d), invocations: () => http.get('/tools/invocations'), toolRegister: (d: any) => http.post('/tools/register', d), toolUpdate: (id: any, d: any) => http.put(`/tools/${id}`, d), toolToggle: (id: any) => http.post(`/tools/${id}/toggle`), toolDelete: (id: any) => http.delete(`/tools/${id}`), whitelist: () => http.get('/tools/whitelist'), whitelistAdd: (d: any) => http.post('/tools/whitelist', d), whitelistRemove: (path: string) => http.delete('/tools/whitelist', { params: { path } }), generateCommand: (d: any) => http.post('/tools/generate-command', d), batchImportTools: (d: any) => http.post('/tools/batch-import', d), policies: () => http.get('/safety/policies'), policyStats: () => http.get('/safety/policies/stats'), policyTest: (d: any) => http.post('/safety/policies/test', d), decisions: () => http.get('/safety/decisions'), audit: (action?: string) => http.get('/audit/logs', { params: { action } }), docs: (kbId?: number) => http.get('/knowledge/docs', { params: kbId ? { kbId } : {} }), storageDetail: () => http.get('/knowledge/storage-detail'), clearVectors: (kbId: number) => http.post(`/knowledge/${kbId}/clear-vectors`), uploadDoc: (formData: FormData, onProgress?: (e: any) => void) => http.post('/knowledge/docs', formData, {
    headers: { 'Content-Type': 'multipart/form-data' },
    onUploadProgress: onProgress,
    timeout: 120000,
  }), searchKb: (q: string) => http.get('/knowledge/search', { params: { q } }),
  semanticSearch: (q: string, topK?: number, minSim?: number) => http.get('/knowledge/semantic-search', { params: { q, topK: topK || 10, minSimilarity: minSim || 0.3 } }),
  kbStats: () => http.get('/knowledge/stats'),
  vectorStats: () => http.get('/knowledge/vector-stats'), settings: () => http.get('/settings'), setSetting: (d: any) => http.put('/settings', d), users: () => http.get('/users'), createUser: (d: any) => http.post('/users', d), profile: () => http.get('/users/me'), updateProfile: (d: any) => http.put('/users/me', d), uploadAvatar: (formData: FormData) => http.post('/users/me/avatar', formData, { headers: { 'Content-Type': 'multipart/form-data' } }), avatarBlob: (id: any) => http.get(`/users/${id}/avatar`, { responseType: 'blob' }),// 智能体 API
  agentCore: {
    health: () => http.get('/agentservice/health'), agentStatus: () => http.get('/agentservice/agent-status'), sessions: () => http.get('/agentservice/sessions'), createAgent: (d: any) => http.post('/agentservice/sessions', d), deleteAgent: (id: any) => http.delete(`/agentservice/sessions/${id}`), sandboxStatus: () => http.get('/agentservice/sandbox/status'), models: () => http.get('/agentservice/models'), modelCreate: (d: any) => http.post('/agentservice/models', d), modelUpdate: (id: any, d: any) => http.put(`/agentservice/models/${id}`, d), modelDelete: (id: any) => http.delete(`/agentservice/models/${id}`), perceive: (nodeId?: any) => http.get('/agentservice/perceive', { params: { nodeId } }), inspectionReport: () => http.get('/agentservice/inspection'), memoryStats: () => http.get('/agentservice/memory/stats'), optimize: () => http.post('/agentservice/optimize'), setProactiveMode: (enabled: boolean) => http.post('/agentservice/proactive', { enabled }),
    proactiveStatus: () => http.get('/agentservice/proactive'), getHealth: (nodeId?: any) => http.get('/agentservice/health/node', { params: { nodeId } }),// 指标趋势
    metricsTrend: (range?: string) => http.get('/metrics/trend', { params: { range: range || '24h' } }),// 任务详情
    runDetail: (id: any) => http.get(`/api/v2/runs/${id}/detail`), runSteps: (id: any) => http.get(`/api/v2/runs/${id}/steps`), runInvocations: (id: any) => http.get(`/api/v2/runs/${id}/invocations`), runLogs: (id: any) => http.get(`/api/v2/runs/${id}/logs`),
    // 审批详情
    approvalDetail: (id: number | string) => http.get(`/api/v2/approvals/${id}/detail`),
    // 审计统计
    auditStats: () => http.get('/api/v2/audit/stats'),
    // 知识库管理
    kbList: () => http.get('/knowledge/list'),
    kbStats: () => http.get('/knowledge/stats'),
    kbCreate: (d: any) => http.post('/knowledge/create', d),
    kbUpdate: (d: any) => http.put('/knowledge/update', d),
    kbDelete: (id: any) => http.delete(`/knowledge/${id}`),
    kbToggle: (id: any) => http.post(`/knowledge/${id}/toggle`),
    deleteDoc: (id: any) => http.delete(`/knowledge/docs/${id}`),
    reprocessDoc: (id: any) => http.post(`/knowledge/docs/${id}/reprocess`),
    docProgress: (id: any) => http.get(`/knowledge/docs/${id}/progress`),
    // 安全策略
    policyCreate: (d: any) => http.post('/safety/policies', d),
    policyUpdate: (d: any) => http.put('/safety/policies', d),
    policyDelete: (id: any) => http.delete(`/safety/policies/${id}`),
    policyToggle: (id: any) => http.post(`/safety/policies/${id}/toggle`),
    // 用户管理
    userUpdate: (d: any) => http.put('/users', d),
    userDelete: (id: any) => http.delete(`/users/${id}`),
    userToggle: (id: any) => http.post(`/users/${id}/toggle`),
    changePassword: (d: any) => http.post('/users/password', d),
    // 系统设置
    backupNow: () => http.post('/system/backup'),
    backups: () => http.get('/system/backups'),
    getNotifySettings: () => http.get('/system/notify'),
    notifySettings: (d: any) => http.post('/system/notify', d),
    systemStats: () => http.get('/system/stats')
  }
};
