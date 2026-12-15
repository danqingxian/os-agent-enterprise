<template>
  <div class="rt-run">
    <div class="rt-between rt-wrap">
      <div class="rt-inline">
        <span class="rt-status" :class="run.status">{{ statusNames[run.status] }}</span>
        <span class="rt-note">{{ run.mode === 'agent' ? '智能体' : '工作流' }} · {{ run.nodeId }}</span>
      </div>
      <div class="rt-inline">
        <el-button v-if="canCancel && isActive(run.status)" size="small" :disabled="!!busy || stale" @click="cancel">
          取消任务
        </el-button>
        <el-button v-if="canExport" size="small" :icon="Download" :loading="downloading" @click="download">导出报告</el-button>
      </div>
    </div>
    <h2 class="rt-task-title">{{ title }}</h2>
    <div class="rt-meta rt-inline rt-wrap">
      <time :datetime="run.createdAt">创建于 {{ localTime(run.createdAt, true) }}</time>
      <span>任务 ID {{ run.id }}</span>
    </div>
    <el-alert v-if="run.status === 'NEEDS_REVIEW'" type="warning" show-icon :closable="false"
      title="操作结果尚未确认。请人工检查目标状态，避免重复执行。" />
    <el-alert v-if="run.error" type="error" show-icon :closable="false" :title="run.error" />

    <section v-if="pending" class="rt-approval">
      <div class="rt-between rt-wrap">
        <h3><el-icon><DocumentChecked /></el-icon> 请核对待执行的操作</h3>
        <span class="rt-meta">有效至 {{ localTime(pending.expiresAt, true) }}</span>
      </div>
      <p>目标节点 <strong>{{ run.nodeId }}</strong> · 工具 <strong>{{ pending.tool }}</strong></p>
      <pre>{{ json(pending.args) }}</pre>
      <template v-if="canApprove">
        <el-input v-model="comment" maxlength="1000" aria-label="审批意见" placeholder="审批意见（可选）" :disabled="!!busy" />
        <div class="rt-inline">
          <el-button type="primary" :loading="busy === 'approve'" :disabled="!!busy || stale" @click="decide('approve')">批准并继续</el-button>
          <el-button :loading="busy === 'reject'" :disabled="!!busy || stale" @click="decide('reject')">驳回</el-button>
        </div>
      </template>
      <p v-else>任务已暂停，等待有审批权限的用户处理。</p>
    </section>

    <section v-if="run.answer" class="rt-answer">
      <h3>{{ run.mode === 'agent' ? '模型分析 · 请结合证据复核' : '巡检结果' }}</h3>
      <div>{{ run.answer }}</div>
    </section>
    <EvidenceCards :events="events" />
    <div class="rt-between rt-evidence-title">
      <h3>执行记录 <span class="rt-counter">{{ events.length }}</span></h3>
      <el-checkbox v-if="events.length" v-model="evidenceOnly" size="small">只看有数据的记录</el-checkbox>
    </div>
    <ol v-if="visibleEvents.length" class="rt-timeline">
      <li v-for="event in visibleEvents" :key="event.seq">
        <div class="rt-between">
          <span class="rt-kind">#{{ event.seq }} · {{ event.kind }}</span>
          <time class="rt-meta" :datetime="event.at">{{ localTime(event.at, true) }}</time>
        </div>
        <p>{{ event.message }}</p>
        <details v-if="hasData(event.data)">
          <summary>查看原始数据</summary>
          <pre>{{ json(event.data) }}</pre>
        </details>
      </li>
    </ol>
    <p v-else class="rt-note">{{ evidenceOnly ? '暂无带数据的记录' : '暂无执行记录' }}</p>
  </div>
</template>

<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import EvidenceCards from './EvidenceCards.vue'
import { DocumentChecked, Download } from '@element-plus/icons-vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { isActive, localTime, runtime, statusNames, type Decision, type Run } from '../../api/runtime'

const props = defineProps<{ run: Run; title: string; canApprove: boolean; canExport: boolean; canCancel: boolean; stale: boolean }>()
const emit = defineEmits<{ changed: [] }>()
const comment = ref('')
const evidenceOnly = ref(false)
const downloading = ref(false)
const busy = ref<Decision | 'cancel' | ''>('')
const pending = computed(() => props.run.status === 'WAITING_APPROVAL' ? props.run.approval : undefined)
const events = computed(() => [...(props.run.events || [])].sort((a, b) => a.seq - b.seq))
const hasData = (data: unknown) => data != null && (typeof data !== 'object' || Object.keys(data).length > 0)
const visibleEvents = computed(() => evidenceOnly.value ? events.value.filter(e => hasData(e.data)) : events.value)
const json = (value: unknown) => JSON.stringify(value, null, 2)

watch(() => pending.value?.id, () => { comment.value = '' })

async function decide(decision: Decision) {
  const approval = pending.value
  if (busy.value || !approval || !props.canApprove || props.stale) return
  busy.value = decision
  try {
    const approve = decision === 'approve'
    await ElMessageBox.confirm(
      approve ? `继续在节点 ${props.run.nodeId} 上执行 ${approval.tool}？` : '驳回后该任务将结束。',
      approve ? '确认批准此次操作' : '确认驳回此次操作',
      { confirmButtonText: approve ? '批准并继续' : '确认驳回', cancelButtonText: '返回', type: 'warning' },
    )
    if (pending.value?.id !== approval.id || props.stale) throw new Error('审批状态已变化，请刷新任务')
    await runtime.decide(props.run.id, approval.id, decision, comment.value.trim())
    ElMessage.success(approve ? '已批准本次操作' : '已驳回本次操作')
  } catch (e) {
    if (e instanceof Error) ElMessage.error(e.message)
  } finally {
    busy.value = ''
    emit('changed')
  }
}
async function cancel() {
  if (busy.value || props.stale || !isActive(props.run.status)) return
  busy.value = 'cancel'
  try {
    await ElMessageBox.confirm('取消后将停止后续步骤，已完成的操作不会回退。', '取消本次巡检？', {
      confirmButtonText: '取消任务', cancelButtonText: '继续巡检', type: 'warning',
    })
    await runtime.cancel(props.run.id)
    ElMessage.success('已提交取消请求')
  } catch (e) {
    if (e instanceof Error) ElMessage.error(e.message)
  } finally {
    busy.value = ''
    emit('changed')
  }
}
async function download() {
  if (downloading.value) return
  downloading.value = true
  try {
    const markdown = await runtime.report(props.run.id)
    const url = URL.createObjectURL(new Blob([markdown], { type: 'text/markdown;charset=utf-8' }))
    const anchor = document.createElement('a')
    anchor.href = url
    anchor.download = `aegisos-${props.run.id}.md`
    anchor.click()
    window.setTimeout(() => URL.revokeObjectURL(url), 1000)
  } catch (e) {
    ElMessage.error((e as Error).message)
  } finally {
    downloading.value = false
  }
}
</script>
