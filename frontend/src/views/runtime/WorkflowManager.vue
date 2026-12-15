<template>
  <section class="rt-panel">
    <div class="rt-between rt-wrap">
      <div>
        <h2>巡检工作流</h2>
        <p class="rt-note">选择预设步骤直接运行，无需配置大模型。自定义工作流仅支持同一节点的只读工具。</p>
      </div>
      <el-button v-if="canManage" type="primary" :icon="Plus" :disabled="creating" @click="begin">新建工作流</el-button>
    </div>
    <form v-if="creating && canManage" class="rt-form" @submit.prevent="save">
      <div class="rt-between">
        <h3>新建工作流</h3>
        <el-button text :disabled="saving" @click="creating = false">取消</el-button>
      </div>
      <p v-if="!nodes.length" class="rt-warning">暂无在线的只读工具，请先在插件目录启用插件。</p>
      <div class="rt-fields">
        <label>目标节点
          <el-select v-model="node" aria-label="工作流目标节点" @change="resetSteps">
            <el-option v-for="item in nodes" :key="item" :value="item" :label="item" />
          </el-select>
        </label>
        <label>工作流名称<el-input v-model="name" maxlength="80" placeholder="例如，每日容量检查" /></label>
        <label>唯一标识<el-input v-model="id" placeholder="daily-check" maxlength="48" /></label>
      </div>
      <label>说明<el-input v-model="description" maxlength="500" placeholder="简要说明检查的内容和用途" /></label>
      <p class="rt-note">参数使用 JSON 对象。引用前面步骤的结果时，从 0 开始编号，例如 <code>{"path":"$steps.0.path"}</code>。</p>
      <section v-for="(step, i) in steps" :key="step.key" class="rt-step-editor">
        <div class="rt-between">
          <strong>步骤 {{ i + 1 }}</strong>
          <el-button link type="danger" :disabled="steps.length === 1" @click="steps.splice(i, 1)">移除步骤</el-button>
        </div>
        <div class="rt-fields rt-pair">
          <label>插件
            <el-select v-model="step.serverId" :aria-label="'步骤 ' + (i + 1) + ' 插件'" @change="step.tool = ''; step.raw = '{}'">
              <el-option v-for="server in candidates" :key="server.id" :label="server.name + ' · ' + server.id" :value="server.id" />
            </el-select>
          </label>
          <label>只读工具
            <el-select v-model="step.tool" :aria-label="'步骤 ' + (i + 1) + ' 工具'" filterable @change="step.raw = '{}'">
              <el-option v-for="tool in tools(step.serverId)" :key="tool.name" :label="tool.name" :value="tool.name" />
            </el-select>
          </label>
        </div>
        <details v-if="selectedTool(step)">
          <summary>查看工具说明和参数定义</summary>
          <p>{{ selectedTool(step)?.description }}</p>
          <pre>{{ JSON.stringify(selectedTool(step)?.inputSchema, null, 2) }}</pre>
        </details>
        <label>参数 JSON
          <el-input v-model="step.raw" type="textarea" :aria-label="'步骤 ' + (i + 1) + ' 参数'" :autosize="{minRows:2,maxRows:8}" />
        </label>
      </section>
      <div class="rt-between">
        <el-button :icon="Plus" :disabled="saving || steps.length >= 16" @click="addStep">添加步骤</el-button>
        <el-button type="primary" :disabled="!nodes.length" :loading="saving" native-type="submit">保存工作流</el-button>
      </div>
      <p v-if="error" class="rt-warning" role="alert">{{ error }}</p>
    </form>

    <article v-for="item in catalog.workflows" :key="item.id" class="rt-workflow">
      <div class="rt-between rt-wrap">
        <div>
          <div class="rt-inline rt-wrap">
            <h3>{{ item.name }}</h3>
            <span class="rt-counter">{{ item.builtin ? '内置' : '自定义' }}</span>
          </div>
          <p class="rt-meta">{{ item.nodeId }} · {{ item.id }}</p>
        </div>
        <div class="rt-inline">
          <el-button v-if="!item.builtin && canManage" :disabled="!!deleting" :loading="deleting === item.id" text type="danger"
            @click="remove(item)">删除</el-button>
          <el-button plain type="primary" @click="emit('select', item)">使用此工作流</el-button>
        </div>
      </div>
      <p class="rt-note">{{ item.description }}</p>
      <details v-if="item.steps?.length">
        <summary>查看 {{ item.steps.length }} 个步骤</summary>
        <ol class="rt-steps">
          <li v-for="(step, i) in item.steps" :key="i">
            <span>{{ i + 1 }}</span>
            <div><strong>{{ step.serverId }} / {{ step.tool }}</strong><pre>{{ JSON.stringify(step.args, null, 2) }}</pre></div>
          </li>
        </ol>
      </details>
    </article>
    <el-empty v-if="!catalog.workflows.length && !creating" description="暂无巡检工作流" :image-size="88" />
  </section>
</template>

<script setup lang="ts">
import { computed, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { Plus } from '@element-plus/icons-vue'
import { runtime, type Catalog, type Workflow } from '../../api/runtime'

interface DraftStep { key: number; serverId: string; tool: string; raw: string }
const props = defineProps<{ catalog: Catalog; canManage: boolean }>()
const emit = defineEmits<{ changed: []; select: [workflow: Workflow] }>()
const eligible = computed(() => props.catalog.servers.filter(s =>
  s.enabled && s.status === 'ONLINE' && s.tools.some(t => t.risk === 'read'),
))
const nodes = computed(() => [...new Set(eligible.value.map(s => s.nodeId))])
const candidates = computed(() => eligible.value.filter(s => s.nodeId === node.value))
const tools = (serverId: string) => candidates.value.find(s => s.id === serverId)?.tools.filter(t => t.risk === 'read') || []
const selectedTool = (step: DraftStep) => tools(step.serverId).find(t => t.name === step.tool)

const creating = ref(false)
const saving = ref(false)
const deleting = ref('')
const error = ref('')
const id = ref('')
const name = ref('')
const description = ref('')
const node = ref('')
const steps = ref<DraftStep[]>([])
let counter = 0

function begin() {
  creating.value = true
  error.value = id.value = name.value = description.value = ''
  node.value = nodes.value[0] || ''
  resetSteps()
}
function resetSteps() {
  steps.value = []
  addStep()
}
function addStep() {
  const serverId = candidates.value[0]?.id || ''
  steps.value.push({ key: ++counter, serverId, tool: tools(serverId)[0]?.name || '', raw: '{}' })
}
function parseStep(step: DraftStep, i: number) {
  if (!selectedTool(step)) throw new Error(`请为步骤 ${i + 1} 选择在线的只读工具`)
  let args
  try {
    args = JSON.parse(step.raw)
  } catch {
    throw new Error(`步骤 ${i + 1} 的参数 JSON 无法解析`)
  }
  if (!args || typeof args !== 'object' || Array.isArray(args)) {
    throw new Error(`步骤 ${i + 1} 的参数必须是 JSON 对象`)
  }
  return { serverId: step.serverId, tool: step.tool, args }
}
async function save() {
  if (saving.value || !props.canManage) return
  saving.value = true
  error.value = ''
  try {
    if (!name.value.trim()) throw new Error('请输入工作流名称')
    if (!/^[a-z][a-z0-9_-]{0,47}$/.test(id.value.trim())) {
      throw new Error('标识需以小写字母开头，仅含小写字母、数字、短横线和下划线，长度不超过 48 个字符')
    }
    await runtime.createWorkflow({
      id: id.value.trim(), name: name.value.trim(), description: description.value.trim(),
      nodeId: node.value, steps: steps.value.map(parseStep),
    })
    creating.value = false
    ElMessage.success('工作流已保存')
    emit('changed')
  } catch (e) {
    error.value = (e as Error).message
  } finally {
    saving.value = false
  }
}
async function remove(item: Workflow) {
  if (deleting.value || item.builtin || !props.canManage) return
  deleting.value = item.id
  try {
    await ElMessageBox.confirm(`确定删除工作流“${item.name}”？`, '删除工作流', {
      confirmButtonText: '删除', cancelButtonText: '返回', type: 'warning',
    })
    await runtime.removeWorkflow(item.id)
    ElMessage.success('已删除工作流')
    emit('changed')
  } catch (e) {
    if (e instanceof Error) ElMessage.error(e.message)
  } finally {
    deleting.value = ''
  }
}
</script>
