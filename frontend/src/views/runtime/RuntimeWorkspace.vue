<template>
  <div class="runtime-page">
    <div class="rt-toolbar">
      <nav aria-label="巡检工作台">
        <RouterLink v-for="tab in tabs" :key="tab.id" :class="{ current: page === tab.id }"
          :to="{ path: '/runtime', query: tab.id === 'runs' ? (selectedId ? { run: selectedId } : {}) : { tab: tab.id } }">
          <el-icon><component :is="tab.icon" /></el-icon>{{ tab.name }}
        </RouterLink>
      </nav>
      <el-button :icon="Refresh" :loading="refreshing" @click="refresh">刷新</el-button>
    </div>

    <el-alert v-if="catalogError" type="error" :closable="false" show-icon
      title="无法载入巡检目录" :description="catalogError" />
    <div v-if="!catalog && !catalogError" class="rt-panel"><el-skeleton :rows="5" animated /></div>

    <div v-if="page === 'runs'" class="rt-workspace">
      <div class="rt-column">
        <section v-if="catalog" class="rt-panel rt-composer">
          <div class="rt-between">
            <h2>新建巡检</h2>
            <span class="rt-counter">{{ activeServers.length }} 个插件在线</span>
          </div>
          <label for="rt-node">目标节点</label>
          <el-select id="rt-node" v-model="nodeId" placeholder="暂无可用节点" :disabled="!nodes.length">
            <el-option v-for="id in nodes" :key="id" :value="id" :label="id" />
          </el-select>
          <div class="rt-segment" aria-label="巡检模式">
            <button type="button" :aria-pressed="mode === 'workflow'" @click="mode = 'workflow'">工作流</button>
            <button type="button" :aria-pressed="mode === 'agent'" @click="mode = 'agent'">智能体</button>
          </div>
          <template v-if="mode === 'workflow'">
            <el-select v-model="workflowId" aria-label="巡检工作流" placeholder="该节点暂无工作流" :disabled="!workflows.length">
              <el-option v-for="item in workflows" :key="item.id" :label="item.name" :value="item.id" />
            </el-select>
            <p v-if="workflow?.description" class="rt-note">{{ workflow.description }}</p>
          </template>
          <p v-else class="rt-note">智能体会根据你的问题选择工具，并参考每一步的结果继续检查。</p>
          <el-input v-model="input" maxlength="4000" type="textarea" :autosize="{ minRows: 2, maxRows: 6 }"
            :aria-label="mode === 'agent' ? '巡检问题' : '巡检备注'"
            :placeholder="mode === 'agent' ? '哪些分区快满了？找出占用空间最大的文件。' : '添加备注（可选）'" />
          <div v-if="unavailable" class="rt-note rt-warning">{{ unavailable }}
            <RouterLink v-if="!activeServers.length" to="/runtime?tab=plugins">查看插件</RouterLink>
          </div>
          <el-button type="primary" class="rt-start" :loading="starting" :disabled="!canStart"
            :icon="VideoPlay" @click="start">开始巡检</el-button>
        </section>

        <section class="rt-panel rt-history">
          <div class="rt-between">
            <h2>最近任务</h2>
            <el-checkbox v-model="pendingOnly" size="small">待审批 ({{ pendingCount }})</el-checkbox>
          </div>
          <p v-if="listError" class="rt-warning" role="alert">{{ listError }}</p>
          <p v-if="!history.length && !listError" class="rt-note">{{ pendingOnly ? '没有待审批的任务' : '暂无任务记录' }}</p>
          <div class="rt-history-list">
            <button v-for="item in history" :key="item.id" type="button" class="rt-history-item"
              :aria-pressed="selectedId === item.id" @click="openRun(item.id)">
              <div class="rt-between">
                <strong :title="runTitle(item)">{{ runTitle(item) }}</strong>
                <span class="rt-status" :class="item.status">{{ statusNames[item.status] }}</span>
              </div>
              <div class="rt-between rt-meta"><span>{{ item.nodeId }}</span><time>{{ localTime(item.createdAt) }}</time></div>
            </button>
          </div>
        </section>
      </div>

      <section class="rt-panel rt-detail">
        <el-alert v-if="detailError" type="warning" :closable="false" :title="detailError" show-icon />
        <RunDetail v-if="selected" :key="selected.id" :run="selected" :title="runTitle(selected)"
          :can-approve="has('approval:approve')" :can-export="has('report:export')"
          :can-cancel="isOwner" :stale="!!detailError || !!catalogError"
          @changed="reloadSelected" />
        <el-skeleton v-else-if="selectedId && !detailError" :rows="6" animated />
        <div v-else-if="!selectedId && catalog" class="rt-preview">
          <div class="rt-hero">
            <el-icon><DataAnalysis /></el-icon>
            <div><h2>{{ mode === 'agent' ? '智能体巡检' : workflow?.name || '工作流巡检' }}</h2>
              <p>{{ mode === 'agent' ? '输入目标，启动后可查看每次工具调用和返回结果。' : workflow?.description || '选择节点和工作流，开始巡检。' }}</p>
            </div>
          </div>
          <template v-if="mode === 'workflow' && workflow?.steps?.length">
            <h3>计划步骤</h3>
            <ol class="rt-steps">
              <li v-for="(step, i) in workflow.steps" :key="i">
                <span>{{ i + 1 }}</span><div><strong>{{ step.tool }}</strong><p>{{ step.serverId }}</p></div>
              </li>
            </ol>
          </template>
          <h3>节点插件</h3>
          <div v-for="server in servers" :key="server.id" class="rt-plugin-summary rt-between">
            <div><strong>{{ server.name }}</strong><p>{{ server.transport }} · {{ server.tools.length }} 个工具</p></div>
            <span class="rt-status" :class="server.status">{{ server.status === 'ONLINE' ? '在线' : server.enabled ? '离线' : '已停用' }}</span>
          </div>
          <p v-if="!servers.length" class="rt-note">暂无插件，请联系管理员检查受信插件目录。</p>
          <RouterLink to="/runtime?tab=plugins">查看插件及工具 →</RouterLink>
        </div>
      </section>
    </div>
    <PluginCatalog v-else-if="page === 'plugins' && catalog" :servers="catalog.servers" :can-manage="canManage"
      @changed="loadCatalog" />
    <WorkflowManager v-else-if="catalog" :catalog="catalog" :can-manage="canManage"
      @changed="loadCatalog" @select="chooseWorkflow" />
  </div>
</template>

<script setup lang="ts">
import { computed, ref, watch, onMounted, onBeforeUnmount } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { DataAnalysis, Operation, Refresh, SetUp, VideoPlay } from '@element-plus/icons-vue'
import { runtime, RuntimeError, statusNames, localTime, isActive, type Catalog, type Run, type Mode, type Workflow } from '../../api/runtime'
import { useAuth } from '../../stores/auth'
import RunDetail from './RunDetail.vue'
import PluginCatalog from './PluginCatalog.vue'
import WorkflowManager from './WorkflowManager.vue'
import './runtime.scss'

const route = useRoute()
const router = useRouter()
const tabs = [
  { id: 'runs', name: '巡检任务', icon: DataAnalysis },
  { id: 'plugins', name: '插件目录', icon: SetUp },
  { id: 'workflows', name: '工作流', icon: Operation },
]
const page = computed(() => tabs.find(t => t.id === route.query.tab)?.id || 'runs')
const catalog = ref<Catalog>()
const runs = ref<Run[]>([])
const selected = ref<Run>()
const auth = useAuth()
const isOwner = computed(() => {
  const initial = selected.value?.events?.find(e => e.kind === 'queued')?.data
  return Boolean(auth.user?.userId && initial && typeof initial === 'object'
    && 'actor' in initial && String(initial.actor) === String(auth.user.userId))
})
const selectedId = ref('')
const pendingOnly = ref(false)
const catalogError = ref('')
const listError = ref('')
const detailError = ref('')
const refreshing = ref(false)
const starting = ref(false)
const mode = ref<Mode>('workflow')
const input = ref('')
const nodeId = ref('')
const workflowId = ref('')
const has = (permission: string) => Boolean(catalog.value?.permissions.includes(permission))
const canManage = computed(() => has('tool:manage') && !catalogError.value)
const nodes = computed(() => [...new Set([
  ...(catalog.value?.servers.map(s => s.nodeId) ?? []),
  ...(catalog.value?.workflows.map(w => w.nodeId) ?? []),
])])
const servers = computed(() => catalog.value?.servers.filter(s => s.nodeId === nodeId.value) || [])
const activeServers = computed(() => servers.value.filter(s => s.enabled && s.status === 'ONLINE'))
const workflows = computed(() => catalog.value?.workflows.filter(w => w.nodeId === nodeId.value) || [])
const workflow = computed(() => workflows.value.find(w => w.id === workflowId.value))
const pendingCount = computed(() => runs.value.filter(r => r.status === 'WAITING_APPROVAL').length)
const history = computed(() => pendingOnly.value ? runs.value.filter(r => r.status === 'WAITING_APPROVAL') : runs.value)
const unavailable = computed(() => {
  if (catalogError.value) return '目录已失去连接，请刷新后再试。'
  if (!has('tool:exec:read') || !has('chat:send')) return '当前账号没有巡检执行权限。'
  if (!activeServers.value.length) return '该节点没有在线插件。'
  if (mode.value === 'agent') {
    if (!catalog.value?.modelAvailable) return '未配置可用模型，仍可使用工作流巡检。'
    return activeServers.value.some(s => s.tools.some(t => t.risk === 'read')) ? '' : '当前节点没有可用的只读工具。'
  }
  if (!workflow.value) return '请在工作流页添加该节点的巡检步骤。'
  if (workflow.value.id === 'save-report' && !has('tool:exec:change')) return '保存快照需要变更执行权限。'
  const missing = workflow.value.steps?.find(step => !activeServers.value.some(
    s => s.id === step.serverId && s.tools.some(t => t.name === step.tool),
  ))
  return missing ? '当前工作流需要可用的 ' + missing.serverId + ' / ' + missing.tool + ' 工具。' : ''
})
const canStart = computed(() => !starting.value && !unavailable.value && (mode.value === 'workflow' || !!input.value.trim()))

watch(nodes, list => {
  if (!list.includes(nodeId.value)) nodeId.value = catalog.value?.servers.find(s => s.status === 'ONLINE')?.nodeId || list[0] || ''
})
watch(workflows, list => {
  if (!list.some(w => w.id === workflowId.value)) workflowId.value = list[0]?.id ?? ''
})
function runTitle(run: Run) {
  const name = catalog.value?.workflows.find(w => w.id === run.workflowId && w.nodeId === run.nodeId)?.name
  return run.input || name || run.workflowId || (run.mode === 'agent' ? '智能体巡检' : '工作流巡检')
}
function chooseWorkflow(item: Workflow) {
  mode.value = 'workflow'
  nodeId.value = item.nodeId
  workflowId.value = item.id
  input.value = ''
  void router.push('/runtime')
}

let catalogRequest = 0
let listRequest = 0
let detailRequest = 0
let poll: number | undefined
let listTimer: number | undefined
let disposed = false

async function loadCatalog() {
  const n = ++catalogRequest
  try {
    const result = await runtime.catalog()
    if (n !== catalogRequest) return
    catalog.value = result
    catalogError.value = ''
  } catch (e) {
    if (n === catalogRequest) catalogError.value = (e as Error).message
  }
}
async function loadList() {
  const n = ++listRequest
  clearTimeout(listTimer)
  try {
    const result = await runtime.list()
    if (n !== listRequest) return
    runs.value = result
    listError.value = ''
  } catch (e) {
    if (n === listRequest) listError.value = (e as Error).message
  } finally {
    if (!disposed && n === listRequest && page.value === 'runs') listTimer = window.setTimeout(loadList, 15000)
  }
}

// Poll snapshots, never restart a task. A late response cannot replace a newer selection.
async function loadDetail() {
  const id = selectedId.value
  const n = ++detailRequest
  clearTimeout(poll)
  if (!id || page.value !== 'runs' || disposed) return
  try {
    const detail = await runtime.detail(id)
    if (n !== detailRequest) return
    selected.value = detail
    detailError.value = ''
    const i = runs.value.findIndex(r => r.id === id)
    if (i !== -1) runs.value[i] = detail
    if (isActive(detail.status)) poll = window.setTimeout(loadDetail, detail.status === 'WAITING_APPROVAL' ? 4000 : 1500)
  } catch (e) {
    if (n !== detailRequest) return
    if (e instanceof RuntimeError && [401, 403, 404, 422].includes(e.status)) {
      selected.value = undefined
      detailError.value = '任务不存在或当前账号已无权查看。其他用户的待审批任务在处理后可能移出列表。'
      void loadList()
      return
    }
    detailError.value = (e as Error).message + '。稍后自动重试，也可手动刷新。'
    poll = window.setTimeout(loadDetail, 6000)
  }
}
function openRun(id: string) {
  if (selectedId.value === id) void loadDetail()
  else void router.push({ path: '/runtime', query: { run: id } })
}
function reloadSelected() {
  void loadList()
  void loadDetail()
}
watch(() => [page.value, route.query.run], () => {
  ++detailRequest
  clearTimeout(poll)
  clearTimeout(listTimer)
  if (page.value !== 'runs') return
  selectedId.value = typeof route.query.run === 'string' ? route.query.run : ''
  selected.value = undefined
  detailError.value = ''
  reloadSelected()
}, { immediate: true })

async function refresh() {
  refreshing.value = true
  try {
    await Promise.all([loadCatalog(), ...(page.value === 'runs' ? [loadList(), loadDetail()] : [])])
  } finally {
    refreshing.value = false
  }
}
async function start() {
  if (!canStart.value) return
  starting.value = true
  try {
    const run = await runtime.start({
      nodeId: nodeId.value, mode: mode.value, input: input.value.trim(),
      ...(mode.value === 'workflow' ? { workflowId: workflowId.value } : {}),
    })
    pendingOnly.value = false
    input.value = ''
    openRun(run.id)
  } catch (e) {
    ElMessage.error((e as Error).message)
    void loadList()
  } finally {
    starting.value = false
  }
}
onMounted(loadCatalog)
onBeforeUnmount(() => {
  disposed = true
  ++detailRequest
  ++listRequest
  ++catalogRequest
  clearTimeout(poll)
  clearTimeout(listTimer)
})
</script>
