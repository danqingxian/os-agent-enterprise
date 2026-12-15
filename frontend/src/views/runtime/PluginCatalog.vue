<template>
  <section class="rt-panel">
    <div class="rt-between rt-wrap">
      <div>
        <h2>受信插件目录</h2>
        <p class="rt-note">{{ canManage ? '启用后可发现工具。插件定义有变动时，请刷新该插件的工具清单。' : '仅展示部署方配置的插件。启停和重新发现工具需要管理权限。' }}</p>
      </div>
      <el-input v-model="query" class="rt-search" clearable :prefix-icon="Search"
        placeholder="搜索节点、插件或工具" aria-label="搜索节点、插件或工具" />
    </div>
    <article v-for="server in filtered" :key="server.id" class="rt-plugin">
      <header class="rt-between rt-wrap">
        <div class="rt-inline">
          <span class="rt-icon"><el-icon><Connection /></el-icon></span>
          <div>
            <div class="rt-inline rt-wrap">
              <h3>{{ server.name }}</h3>
              <span class="rt-status" :class="server.status">{{ status[server.status] }}</span>
            </div>
            <p class="rt-meta">节点 {{ server.nodeId }} · {{ server.transport }} · {{ server.id }}</p>
          </div>
        </div>
        <div v-if="canManage" class="rt-inline">
          <el-button v-if="server.enabled" :icon="Refresh" :disabled="!!busy" :loading="busy === server.id + '/refresh'"
            @click="update(server, 'refresh')">刷新工具</el-button>
          <el-button :type="server.enabled ? 'danger' : 'primary'" plain :disabled="!!busy"
            :loading="busy === server.id + (server.enabled ? '/disable' : '/enable')"
            @click="update(server, server.enabled ? 'disable' : 'enable')">{{ server.enabled ? '停用' : '启用' }}</el-button>
        </div>
      </header>
      <el-alert v-if="server.error" type="warning" :closable="false" :title="server.error" show-icon />
      <div v-if="server.tools.length" class="rt-tools">
        <details v-for="tool in server.tools" :key="tool.name">
          <summary>
            <strong>{{ tool.name }}</strong>
            <span class="rt-status" :class="tool.risk === 'read' ? 'SUCCEEDED' : 'WAITING_APPROVAL'">
              {{ tool.risk === 'read' ? '只读' : tool.risk === 'approval' ? '需审批' : tool.risk }}
            </span>
          </summary>
          <p>{{ tool.description || '暂无工具说明' }}</p>
          <h4>参数定义</h4>
          <pre>{{ JSON.stringify(tool.inputSchema, null, 2) }}</pre>
        </details>
      </div>
      <p v-else class="rt-note">{{ server.enabled ? '暂未发现工具' : '启用后可查看工具' }}</p>
    </article>
    <el-empty v-if="!filtered.length" :description="query ? '没有匹配的插件' : '受信目录中暂无插件'" :image-size="88" />
  </section>
</template>

<script setup lang="ts">
import { computed, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { Search, Refresh, Connection } from '@element-plus/icons-vue'
import { runtime, type PluginAction, type Server } from '../../api/runtime'

const props = defineProps<{ servers: Server[]; canManage: boolean }>()
const emit = defineEmits<{ changed: [] }>()
const status = { ONLINE: '在线', OFFLINE: '离线', DISABLED: '已停用' }
const query = ref('')
const busy = ref('')
const filtered = computed(() => {
  const key = query.value.trim().toLowerCase()
  return props.servers.filter(s =>
    [s.id, s.name, s.nodeId, ...s.tools.map(t => t.name)].some(v => v.toLowerCase().includes(key)),
  )
})
async function update(server: Server, action: PluginAction) {
  if (busy.value || !props.canManage) return
  busy.value = server.id + '/' + action
  try {
    if (action === 'disable') {
      await ElMessageBox.confirm(`停用 ${server.name} 后，依赖它的任务将无法继续调用其工具。`, '停用插件？', {
        confirmButtonText: '停用', cancelButtonText: '返回', type: 'warning',
      })
    }
    const result = await runtime.server(server.id, action)
    if (result.status === 'OFFLINE') ElMessage.warning(result.error || '插件仍处于离线状态')
    else ElMessage.success({ enable: '插件已启用', disable: '插件已停用', refresh: '工具清单已刷新' }[action])
  } catch (e) {
    if (e instanceof Error) ElMessage.error(e.message)
  } finally {
    busy.value = ''
    emit('changed')
  }
}
</script>
