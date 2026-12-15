<template>
  <section v-if="items.length" class="rt-evidence">
    <h3>工具证据</h3>
    <article v-for="entry in items" :key="entry.id">
      <div class="rt-inline rt-wrap">
        <span class="ref-id">{{ entry.id }}</span>
        <strong>{{ entry.server }} / {{ entry.tool }}</strong>
      </div>
      <div v-if="entry.percent != null" class="usage">
        <div class="rt-between">
          <span>{{ entry.location }}</span>
          <strong>{{ entry.percent }}%</strong>
        </div>
        <el-progress :percentage="entry.percent" :stroke-width="7" :show-text="false" color="#2576e8" />
        <p v-if="entry.available" class="rt-meta">可用 {{ entry.available }}</p>
      </div>
      <div v-if="entry.files">
        <p class="rt-note">{{ entry.fileSummary }}</p>
        <div v-for="(file, i) in entry.files" :key="i" class="rt-between file-row">
          <span>{{ file.path }}</span><strong>{{ file.size }}</strong>
        </div>
      </div>
      <details>
        <summary>查看参数与返回结果</summary>
        <pre>{{ JSON.stringify(entry.data, null, 2) }}</pre>
      </details>
    </article>
  </section>
</template>

<script setup lang="ts">
import { computed } from 'vue'
import type { RunEvent } from '../../api/runtime'

const props = defineProps<{ events: RunEvent[] }>()
function bytes(value: unknown) {
  if (typeof value !== 'number' || !Number.isFinite(value) || value < 0) return ''
  const units = ['B', 'KiB', 'MiB', 'GiB', 'TiB']
  let amount = value
  let i = 0
  while (amount >= 1024 && i < units.length - 1) { amount /= 1024; i++ }
  return amount.toLocaleString('zh-CN', { maximumFractionDigits: 2 }) + ' ' + units[i]
}

const record = (value: unknown): value is Record<string, unknown> =>
  !!value && typeof value === 'object' && !Array.isArray(value)

// Only interpret the built-in Linux result schema. Other providers keep their raw JSON.
const items = computed(() => props.events.flatMap(event => {
  const data = event.data
  if (event.kind !== 'tool_result' || !record(data)) return []
  const result = data.serverId === 'linux' && record(data.result) ? data.result : {}
  const usage = ['disk_usage', 'memory_usage'].includes(String(data.tool)) ? result.usedPercent : null
  const percent = typeof usage === 'number' && usage >= 0 && usage <= 100 ? usage : null
  const files = data.tool === 'find_large_files' && Array.isArray(result.files)
    ? result.files.slice(0, 10).filter(record).map(file => ({
        path: String(file.path ?? '—'), size: bytes(file.sizeBytes) || '—',
      }))
    : null
  const fileSummary = [
    typeof result.scannedFiles === 'number' ? `已扫描 ${result.scannedFiles} 个文件` : '',
    typeof result.skipped === 'number' ? `跳过 ${result.skipped} 项` : '',
    result.truncated ? '仅覆盖部分目录' : '',
  ].filter(Boolean).join('，')
  return [{
    id: String(data.evidenceId || event.seq), server: String(data.serverId), tool: String(data.tool),
    location: data.tool === 'memory_usage' ? '内存使用率' : String(result.mountPoint || result.path || '磁盘使用率'),
    percent, available: bytes(result.freeBytes ?? result.availableBytes), files, fileSummary, data,
  }]
}))
</script>

<style scoped>
.rt-evidence { margin-top: 22px; }
article { padding: 14px 16px; margin-top: 10px; border: 1px solid var(--rt-line); border-radius: 9px; }
.ref-id { padding: 1px 7px; color: #155abf; font-size: 12px; font-weight: 650; border-radius: 5px; background: #eaf3ff; }
.usage, details { margin-top: 9px; }
.usage .rt-between { margin-bottom: 6px; }
.usage p, article .rt-note { margin-top: 7px; }
.file-row { padding: 6px 0; font-size: 13px; }
.file-row + .file-row { border-top: 1px solid var(--rt-line); }
.file-row strong { flex: none; font-variant-numeric: tabular-nums; }
</style>
