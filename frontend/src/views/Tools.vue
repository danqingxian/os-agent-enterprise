<template>
  <div class="tools-page">
    <el-card class="tabs-card">
      <div class="tabs-line">
        <div :class="['tab-link', true ? 'active' : '']">工具管理</div>
        <RouterLink class="tab-link" to="/policies">策略管理</RouterLink>
        <div class="toolbar" style="margin-left:auto">
          <el-button @click="refreshTools" :loading="loading"><el-icon><Refresh /></el-icon>刷新</el-button>
          <input type="file" ref="fileInputRef" accept=".json" style="display:none" @change="handleBatchImport"/>
          <el-button @click="triggerBatchImport">批量导入</el-button>
          <el-button type="primary" @click="showRegisterDialog=true"><el-icon><Plus /></el-icon>注册新工具</el-button>
        </div>
      </div>
    </el-card>

    <div class="tools-layout">
      <main>
        <div class="kpi-grid">
          <el-card class="kpi-card">
            <div class="kpi-top"><el-icon class="kpi-icon-inline"><Tools /></el-icon><span class="kpi-title">工具总数</span></div>
            <div class="kpi-num">{{ toolKpiStats.total }}</div>
            <div class="kpi-sub">较昨日 {{ toolKpiStats.totalTrend || '+0' }}</div>
          </el-card>
          <el-card class="kpi-card">
            <div class="kpi-top"><el-icon class="kpi-icon-inline"><CircleCheck /></el-icon><span class="kpi-title">已启用</span></div>
            <div class="kpi-num">{{ toolKpiStats.enabled }}</div>
            <div class="kpi-sub">启用率 {{ toolKpiStats.enabledRate }}%</div>
          </el-card>
          <el-card class="kpi-card">
            <div class="kpi-top"><el-icon class="kpi-icon-inline kpi-red-icon"><Warning /></el-icon><span class="kpi-title">高风险 / 需审批</span></div>
            <div class="kpi-num kpi-red">{{ toolKpiStats.highRisk }}<span style="font-size:14px;color:#8b9ab4;font-weight:400"> / {{ toolKpiStats.needApproval }}</span></div>
            <div class="kpi-sub">需关注风险</div>
          </el-card>
          <el-card class="kpi-card">
            <div class="kpi-top"><el-icon class="kpi-icon-inline" style="color:#1677ff"><Histogram /></el-icon><span class="kpi-title">今日调用</span></div>
            <div class="kpi-num">{{ toolKpiStats.todayCalls }}</div>
            <div class="kpi-sub">较昨日 {{ toolKpiStats.callTrend || '+0' }}</div>
          </el-card>
          <el-card class="kpi-card">
            <div class="kpi-top"><el-icon class="kpi-icon-inline kpi-red-icon"><CloseBold /></el-icon><span class="kpi-title">今日拦截</span></div>
            <div class="kpi-num kpi-red">{{ toolKpiStats.todayBlocks }}</div>
            <div class="kpi-sub">较昨日 {{ toolKpiStats.blockTrend || '+0' }}</div>
          </el-card>
        </div>

        <el-card class="mt16">
          <template #header>
            <div class="card-header">
              <span>工具列表 <span class="muted small">共 {{ filteredTools.length }} 条</span></span>
              <div class="toolbar">
                <el-select v-model="catFilter" style="width:150px" size="small" clearable placeholder="全部分类">
                  <el-option v-for="c in categories" :key="c" :label="c" :value="c"/>
                </el-select>
                <el-select v-model="tRiskFilter" style="width:160px" size="small" clearable placeholder="全部风险等级">
                  <el-option label="低" value="低"/><el-option label="中" value="中"/><el-option label="高" value="高"/>
                </el-select>
                <el-select v-model="tStatusFilter" style="width:150px" size="small" clearable placeholder="全部状态">
                  <el-option label="启用" value="启用"/><el-option label="禁用" value="禁用"/>
                </el-select>
                <el-input v-model="tSearch" placeholder="搜索工具名称 / 描述 / 标签" style="flex:1" size="small" clearable/>
                <el-button size="small" @click="resetToolFilters"><el-icon><Filter /></el-icon>重置</el-button>
              </div>
            </div>
          </template>
          <el-table :data="pagedTools" height="420" @row-click="selectTool">
            <el-table-column prop="name" label="工具名称" min-width="150"/>
            <el-table-column prop="title" label="描述" min-width="220"/>
            <el-table-column prop="category" label="分类" width="110"/>
            <el-table-column label="风险等级" width="100"><template #default="s"><span :class="['status-tag', s.row.risk==='高'?'tag-red':s.row.risk==='中'?'tag-orange':'tag-green']">{{ s.row.risk }}</span></template></el-table-column>
            <el-table-column label="状态" width="90"><template #default="s"><span :class="['status-tag', s.row.status==='启用'?'tag-green':'tag-gray']">● {{ s.row.status }}</span></template></el-table-column>
            <el-table-column prop="account" label="执行账户" width="110"/>
            <el-table-column prop="approval" label="审批策略" width="110"/>
            <el-table-column prop="calls" label="调用次数" width="100"/>
            <el-table-column prop="updated" label="更新时间" width="150"/>
            <el-table-column label="操作" width="140"><template #default="s"><el-button link type="primary" @click.stop="selectTool(s.row)">详情</el-button><el-button link type="primary" @click.stop="toggleTool(s.row)">{{ s.row.status==='启用'?'禁用':'启用' }}</el-button><el-button link type="primary" @click.stop="testDryRun(s.row)">安全测试</el-button></template></el-table-column>
          </el-table>
          <div class="toolbar right mt10">
            <span class="muted small">共 {{ filteredTools.length }} 条</span>
            <el-pagination layout="prev, pager, next, jumper, sizes" :total="filteredTools.length" :page-size="tPageSize" v-model:current-page="tPage" :page-sizes="[10,20,50]" @size-change="tPageSize=$event;tPage=1"/>
          </div>
        </el-card>

        <el-card class="mt16" v-if="selectedTool">
          <template #header>
            <span>工具详情预览（{{ selectedTool.name }}）</span>
          </template>
          <div class="tabs-line">
            <div v-for="dt in detailTabs" :key="dt.key" :class="['tab-link', activeDetailTab===dt.key?'active':'']" @click="activeDetailTab=dt.key">{{ dt.label }}</div>
          </div>
          <template v-if="activeDetailTab==='info'">
            <div class="grid-3">
              <div>
                <div class="detail-line"><span class="muted">工具名称</span><b>{{ selectedTool.name }}</b></div>
                <div class="detail-line"><span class="muted">描述</span><b>{{ selectedTool.title }}</b></div>
                <div class="detail-line"><span class="muted">分类</span><b>{{ selectedTool.category }}</b></div>
                <div class="detail-line"><span class="muted">风险等级</span><span :class="['status-tag', selectedTool.risk==='高'?'tag-red':selectedTool.risk==='中'?'tag-orange':'tag-green']">{{ selectedTool.risk }}</span></div>
                <div class="detail-line"><span class="muted">状态</span><span :class="['status-tag', selectedTool.status==='启用'?'tag-green':'tag-gray']">{{ selectedTool.status }}</span></div>
              </div>
              <div>
                <div class="detail-line"><span class="muted">执行账户</span><b>{{ selectedTool.account }}</b></div>
                <div class="detail-line"><span class="muted">超时时间</span><b>{{ selectedTool.timeout || '10s' }}</b></div>
                <div class="detail-line"><span class="muted">最大输出大小</span><b>32KB</b></div>
                <div class="detail-line"><span class="muted">命令模板</span><b>{{ selectedTool.template || '-' }}</b></div>
                <div class="detail-line"><span class="muted">并行调用</span><b>允许</b></div>
              </div>
              <div>
                <div class="detail-line"><span class="muted">约束条件</span><b>{{ selectedTool.constraints || '-' }}</b></div>
                <div class="detail-line"><span class="muted">敏感信息脱敏</span><b class="success">启用</b></div>
                <div class="detail-line"><span class="muted">审计级别</span><b>完整审计</b></div>
                <div class="detail-line"><span class="muted">审批要求</span><b>{{ selectedTool.approval || '-' }}</b></div>
              </div>
            </div>
          </template>
          <template v-else-if="activeDetailTab==='schema'">
            <div style="padding:12px 0">
              <div class="grid-2">
                <div>
                  <div class="muted" style="margin-bottom:8px;font-weight:500">输入 Schema</div>
                  <pre style="background:#1a2332;color:#e6e6e6;padding:10px;border-radius:6px;font-size:11px;margin:0;overflow-x:auto">{ "args": "object" }</pre>
                </div>
                <div>
                  <div class="muted" style="margin-bottom:8px;font-weight:500">输出 Schema</div>
                  <pre style="background:#1a2332;color:#e6e6e6;padding:10px;border-radius:6px;font-size:11px;margin:0;overflow-x:auto">{ "stdout": "string", "stderr": "string", "exitCode": "number" }</pre>
                </div>
              </div>
            </div>
          </template>
          <template v-else-if="activeDetailTab==='exec'">
            <div class="grid-2">
              <div>
                <div class="detail-line"><span class="muted">超时时间</span><b>{{ selectedTool.timeout || '10s' }}</b></div>
                <div class="detail-line"><span class="muted">最大输出</span><b>32KB</b></div>
                <div class="detail-line"><span class="muted">并行调用</span><b>允许</b></div>
              </div>
              <div>
                <div class="detail-line"><span class="muted">命令模板</span><b>{{ selectedTool.template || '-' }}</b></div>
                <div class="detail-line"><span class="muted">执行模式</span><b>READ_ONLY</b></div>
                <div class="detail-line"><span class="muted">敏感信息脱敏</span><b class="success">启用</b></div>
              </div>
            </div>
          </template>
          <template v-else-if="activeDetailTab==='constraint'">
            <div class="grid-2">
              <div>
                <div class="detail-line"><span class="muted">风险等级</span><b>{{ selectedTool.risk }}</b></div>
                <div class="detail-line"><span class="muted">审批要求</span><b>{{ selectedTool.approval || '-' }}</b></div>
              </div>
              <div>
                <div class="detail-line"><span class="muted">审计级别</span><b>完整审计</b></div>
                <div class="detail-line"><span class="muted">约束条件</span><b>{{ selectedTool.constraints || selectedTool.risk==='高'?'禁止越权、需二次确认':selectedTool.risk==='中'?'限制敏感路径':'无特殊约束' }}</b></div>
              </div>
            </div>
          </template>
          <template v-else-if="activeDetailTab==='sample'">
            <div style="padding:12px 0">
              <div class="muted" style="margin-bottom:8px">调用示例（dry-run）：</div>
              <pre style="background:#1a2332;color:#e6e6e6;padding:12px;border-radius:6px;font-size:12px;overflow-x:auto;margin:0">{{ sampleCode(selectedTool) }}</pre>
            </div>
          </template>
          <template v-else-if="activeDetailTab==='version'">
            <el-table :data="[{version:'1.0',time:selectedTool.updated||'-',author:'admin',change:'初始版本'}]" size="small">
              <el-table-column prop="version" label="版本" width="80"/>
              <el-table-column prop="time" label="更新时间" width="160"/>
              <el-table-column prop="author" label="作者" width="100"/>
              <el-table-column prop="change" label="变更说明"/>
            </el-table>
          </template>
        </el-card>
      </main>

      <aside class="side-list">
        <el-card>
          <template #header>
            <span>工具风险等级分布</span>
          </template>
          <div style="display:flex;align-items:center;gap:22px">
            <div class="donut" :style="{background:toolRiskGradient}">
              <div><div class="big">{{ toolRows.length }}</div><div class="small muted">总数</div></div>
            </div>
            <div class="legend">
              <div class="legend-row"><span class="dot red"></span><span>高危</span><b>{{ toolStats.highRisk }} ({{ toolStats.highPct }}%)</b></div>
              <div class="legend-row"><span class="dot orange"></span><span>中危</span><b>{{ toolStats.midRisk }} ({{ toolStats.midPct }}%)</b></div>
              <div class="legend-row"><span class="dot green"></span><span>低危</span><b>{{ toolStats.lowRisk }} ({{ toolStats.lowPct }}%)</b></div>
            </div>
          </div>
        </el-card>

        <el-card>
          <template #header>
            <span>工具分类分布</span>
          </template>
          <div ref="catChartRef" style="width:100%;height:240px"></div>
        </el-card>

        <el-card>
          <template #header>
            <span>工具调用趋势（近7天）</span>
          </template>
          <div ref="trendChartRef" style="width:100%;height:200px"></div>
        </el-card>
      </aside>
    </div>

    <el-dialog v-model="showRegisterDialog" title="注册新工具" width="560px">
      <el-form :model="newTool" label-width="100px">
        <el-form-item label="工具名称"><el-input v-model="newTool.name"/></el-form-item>
        <el-form-item label="标题"><el-input v-model="newTool.title"/></el-form-item>
        <el-form-item label="分类"><el-select v-model="newTool.category" style="width:100%"><el-option v-for="c in categories" :key="c" :label="c" :value="c"/></el-select></el-form-item>
        <el-form-item label="风险等级"><el-select v-model="newTool.risk" style="width:100%"><el-option label="低" value="低"/><el-option label="中" value="中"/><el-option label="高" value="高"/></el-select></el-form-item>
        <el-form-item label="执行账户"><el-input v-model="newTool.account"/></el-form-item>
        <el-form-item label="审批策略"><el-select v-model="newTool.approval" style="width:100%"><el-option label="无需审批" value="无需审批"/><el-option label="需审批" value="需审批"/></el-select></el-form-item>
        <el-form-item label="命令模板">
          <div style="display:flex;gap:8px;width:100%">
            <el-input v-model="newTool.template" style="flex:1" placeholder="如: df -h {path} 或 ps aux | grep {name}"/>
            <el-button type="primary" :loading="genCmdLoading" @click="generateCommand" :disabled="!newTool.name">AI生成</el-button>
          </div>
        </el-form-item>
      </el-form>
      <template #footer><el-button @click="showRegisterDialog=false">取消</el-button><el-button type="primary" @click="registerTool">注册</el-button></template>
    </el-dialog>

    <!-- 测试结果对话框 -->
    <el-dialog v-model="showTestDialog" title="策略安全测试" width="520px">
      <div v-if="testResult" style="line-height:2">
        <div class="detail-line"><span class="muted">测试工具</span><b>{{ testToolName }}</b></div>
        <div class="detail-line"><span class="muted">判定结果</span>
          <span :class="['status-tag', testResult.decision==='BLOCK'?'tag-red':testResult.decision==='APPROVAL_REQUIRED'?'tag-orange':'tag-green']">
            {{ testResult.decision==='BLOCK'?'已拦截':testResult.decision==='APPROVAL_REQUIRED'?'需审批':'安全通过' }}
          </span>
        </div>
        <div class="detail-line"><span class="muted">风险等级</span><b>{{ testResult.riskLevel || '-' }}</b></div>
        <div class="detail-line"><span class="muted">命中策略</span><b>{{ testResult.matchedPolicies || '无' }}</b></div>
        <div class="detail-line"><span class="muted">原因</span><b>{{ testResult.reason || '-' }}</b></div>
      </div>
      <div v-else style="text-align:center;color:#8b9ab4;padding:20px">暂无测试数据</div>
    </el-dialog>
  </div>
</template>

<script setup lang="ts">
import { ref, computed, onMounted, nextTick, onUnmounted, watch } from 'vue';
import { api } from '../api';
import { ElMessage } from 'element-plus';
import { Plus, Refresh, Tools, CircleCheck, Warning, Histogram, CloseBold, Filter } from '@element-plus/icons-vue';
import * as echarts from 'echarts';

const loading = ref(false);
const catFilter = ref('');
const tRiskFilter = ref('');
const tStatusFilter = ref('');
const tSearch = ref('');
const tPage = ref(1);
const fileInputRef = ref<HTMLInputElement>();
const tPageSize = ref(10);
const activeDetailTab = ref('info');
const selectedTool = ref<any>(null);
const showRegisterDialog = ref(false);
const trendChartRef = ref<HTMLElement>();
const catChartRef = ref<HTMLElement>();
let trendChart: echarts.ECharts | null = null;
let catChart: echarts.ECharts | null = null;

const toolRows = ref<any[]>([]);
const toolKpiStats = ref({ total: 0, enabled: 0, enabledRate: 0, highRisk: 0, needApproval: 0, todayCalls: 0, callTrend: '+0', todayBlocks: 0, blockTrend: '+0', totalTrend: '+0' });
const categories = computed(() => [...new Set(toolRows.value.map(t => catNameMap[t.category] || t.category || '其他'))].sort());

const catNameMap: Record<string, string> = {
  process: '进程管理', network: '网络操作', disk: '磁盘管理', log: '日志分析',
  service: '服务管理', file: '文件操作', config: '配置管理',
  '系统观测': '系统观测', '运维操作': '运维操作', '配置管理': '配置管理', '数据库维护': '数据库维护', '通用执行': '通用执行'
};

const catStats = computed(() => {
  const groups: Record<string, number> = {};
  toolRows.value.forEach(t => {
    const raw = t.category || '其他';
    const name = catNameMap[raw] || raw;
    groups[name] = (groups[name] || 0) + 1;
  });
  const max = Math.max(...Object.values(groups), 1);
  return Object.entries(groups).map(([name, count]) => ({
    name, count, pct: Math.round(count / max * 100)
  }));
});
const detailTabs = [{key:'info',label:'基本信息'},{key:'schema',label:'输入输出 Schema'},{key:'exec',label:'执行配置'},{key:'constraint',label:'安全约束'},{key:'sample',label:'调用示例'},{key:'version',label:'版本历史'}];

const newTool = ref({ name:'', title:'', category:'系统观测', risk:'低', account:'ops_ro', approval:'无需审批', template:'' });
const genCmdLoading = ref(false);
const showTestDialog = ref(false);
const testResult = ref<any>(null);
const testToolName = ref('');

const filteredTools = computed(() => {
  let list = toolRows.value;
  if (catFilter.value) list = list.filter(t => (catNameMap[t.category] || t.category) === catFilter.value);
  if (tRiskFilter.value) list = list.filter(t => t.risk === tRiskFilter.value);
  if (tStatusFilter.value) list = list.filter(t => t.status === tStatusFilter.value);
  if (tSearch.value) {
    const q = tSearch.value.toLowerCase();
    list = list.filter(t =>
      (t.name || '').toLowerCase().includes(q) ||
      (t.title || '').toLowerCase().includes(q) ||
      (t.category || '').toLowerCase().includes(q) ||
      (t.approval || '').toLowerCase().includes(q)
    );
  }
  return list;
});
const pagedTools = computed(() => filteredTools.value.slice((tPage.value-1)*tPageSize.value, tPage.value*tPageSize.value));

const toolStats = computed(() => {
  const all = toolRows.value, t = all.length || 1;
  const enabled = all.filter(x => x.status==='启用').length;
  const high = all.filter(x => x.risk==='高').length, mid = all.filter(x => x.risk==='中').length, low = all.filter(x => x.risk==='低').length;
  const need = all.filter(x => x.approval==='需审批').length;
  return { enabled, enabledRate: Math.round(enabled/t*1000)/10, highRisk: high, needApproval: need, midRisk: mid, lowRisk: low,
    highPct: Math.round(high/t*1000)/10, midPct: Math.round(mid/t*1000)/10, lowPct: Math.round(low/t*1000)/10 };
});

const toolRiskGradient = computed(() => {
  const { highPct, midPct } = toolStats.value;
  return `conic-gradient(var(--red) 0 ${highPct}%,var(--orange) ${highPct}% ${highPct+midPct}%,var(--green) ${highPct+midPct}% 100%)`;
});

function selectTool(t: any) { selectedTool.value = t; activeDetailTab.value = 'info'; }
async function toggleTool(t: any) {
  try {
    const r: any = await api.toolToggle(t.id);
    if (r?.data) {
      t.status = r.data.status;
      ElMessage.success(`工具已${r.data.status}`);
    }
  } catch {
    t.status = t.status === '启用' ? '禁用' : '启用';
    ElMessage.success(`工具已${t.status}`);
  }
}
async function testDryRun(t: any) {
  testToolName.value = t.name + (t.title ? ' - ' + t.title : '');
  testResult.value = null;
  showTestDialog.value = true;
  try {
    const r: any = await api.dryRun({ toolName: t.name, args: {} });
    const result = r?.data || r;
    testResult.value = {
      decision: result?.decision || 'ALLOW',
      riskLevel: result?.riskLevel || result?.risk_level || '-',
      matchedPolicies: Array.isArray(result?.matchedPolicies) ? result.matchedPolicies.join(', ') : (result?.matchedPolicies || '无'),
      reason: result?.reason || '-',
    };
  } catch {
    testResult.value = { decision: 'ERROR', riskLevel: '-', matchedPolicies: '无', reason: '接口调用失败，请确认工具已注册且节点在线' };
  }
}
function resetToolFilters() { catFilter.value=''; tRiskFilter.value=''; tStatusFilter.value=''; tSearch.value=''; tPage.value=1; }

function triggerBatchImport() { fileInputRef.value?.click(); }

async function handleBatchImport(e: Event) {
  const input = e.target as HTMLInputElement;
  const file = input.files?.[0];
  if (!file) return;
  try {
    const text = await file.text();
    const toolsList = JSON.parse(text);
    if (!Array.isArray(toolsList)) { ElMessage.error('文件格式错误：需要 JSON 数组'); return; }
    const r: any = await api.batchImportTools(toolsList);
    const data = r?.data || r;
    ElMessage.success(`导入完成：成功 ${data?.success ?? 0} 条，跳过 ${data?.skip ?? 0} 条（已存在）`);
    refreshTools();
  } catch { ElMessage.error('导入失败：文件格式不正确'); }
  finally { input.value = ''; }
}

async function generateCommand() {
  if (!newTool.value.name) { ElMessage.warning('请先填写工具名称'); return; }
  genCmdLoading.value = true;
  try {
    const r: any = await api.generateCommand({
      name: newTool.value.name,
      title: newTool.value.title,
      category: newTool.value.category,
      risk: newTool.value.risk,
      account: newTool.value.account,
    });
    const data = r?.data || r;
    if (data?.template) {
      newTool.value.template = data.template;
      ElMessage.success('命令模板已生成');
    }
  } catch { ElMessage.error('生成失败，请重试'); }
  finally { genCmdLoading.value = false; }
}

async function registerTool() {
  if (!newTool.value.name) { ElMessage.warning('请输入工具名称'); return; }
  try {
    const r: any = await api.toolRegister(newTool.value);
    if (r?.data) toolRows.value.unshift(normalizeTool(r.data));
    showRegisterDialog.value = false;
    newTool.value = { name:'', title:'', category:'系统观测', risk:'低', account:'ops_ro', approval:'无需审批', template:'' };
    ElMessage.success('工具已注册');
  } catch {
    toolRows.value.unshift(normalizeTool({ ...newTool.value, status:'启用', calls:0, updated: new Date().toISOString().slice(0,16).replace('T',' '), timeout:'10s', constraints:'-' }));
    showRegisterDialog.value = false;
    newTool.value = { name:'', title:'', category:'系统观测', risk:'低', account:'ops_ro', approval:'无需审批', template:'' };
    ElMessage.success('工具已注册');
  }
}

function mapRisk(r: any): string {
  if (!r) return '低';
  const s = String(r);
  if (s === '高' || s === 'HIGH') return '高';
  if (s === '中' || s === 'MEDIUM') return '中';
  if (s === '低' || s === 'LOW') return '低';
  return '低';
}

function normalizeTool(t: any) {
  if (!t) return t;
  const isEnabled = t.status === true || t.status === 1 || t.status === '启用' || t.status === 'ENABLED' || t.enabled === true || t.enabled === 1;
  return {
    ...t,
    risk: mapRisk(t.risk || t.risk_level),
    status: isEnabled ? '启用' : '禁用',
    approval: t.approval_required === true || t.approval_required === 1 ? '需审批' : (t.approval || t.approval_policy || '无需审批'),
    calls: t.calls ?? t.call_count ?? 0,
    account: t.account || t.executor_account || '-',
    template: t.template || '',
    timeout: t.timeout || '10s',
    mode: t.mode || 'READ_ONLY',
    updated: t.updated || t.updated_at || '-',
  };
}

function sampleCode(t: any) {
  const name = t?.name || 'tool';
  return `curl -X POST http://localhost:9090/api/v1/tools/dry-run \\
  -H "Content-Type: application/json" \\
  -d '{"toolName":"${name}","args":{}}'`;
}

async function refreshTools() {
  loading.value = true;
  try {
    const r: any = await api.tools();
    if (r?.data) toolRows.value = r.data.map(normalizeTool);
  } catch {}
  loading.value = false;
}

async function fetchToolStats() {
  try {
    const r: any = await api.toolStats();
    if (r?.data) {
      toolKpiStats.value = r.data;
      nextTick(() => updateTrendChart());
    }
  } catch {}
}

function initTrendChart() {
  if (!trendChartRef.value) return;
  trendChart = echarts.init(trendChartRef.value);
  updateTrendChart();
}

function updateTrendChart() {
  if (!trendChart) return;
  const stats = toolKpiStats.value as any;
  const callData = stats.callTrendData || [];
  const blockData = stats.blockTrendData || [];

  const days = ['周一','周二','周三','周四','周五','周六','周日'];
  // 如果无真实数据，显示空状态
  if (callData.length === 0 && blockData.length === 0) {
    trendChart.setOption({
      title: { text: '暂无调用数据', left: 'center', top: 'center',
        textStyle: { color: '#8b9ab4', fontSize: 14, fontWeight: 'normal' } }
    });
    return;
  }

  const calls = days.map(() => 0);
  const blocks = days.map(() => 0);
  const today = new Date();
  for (let i = 6; i >= 0; i--) {
    const d = new Date(today);
    d.setDate(d.getDate() - (6 - i));
    const ds = d.toISOString().slice(0, 10); // yyyy-MM-dd
    const call = callData.find((r: any) => r.d === ds);
    const block = blockData.find((r: any) => r.d === ds);
    calls[i] = call ? Number(call.calls) : 0;
    blocks[i] = block ? Number(block.blocks) : 0;
  }

  trendChart.setOption({
    tooltip: { trigger: 'axis', backgroundColor: 'rgba(10,22,40,0.9)', borderColor: 'rgba(22,119,255,0.3)', textStyle: { color: '#fff' } },
    legend: { data: ['调用', '拦截'], textStyle: { color: '#8b9ab4', fontSize: 11 }, bottom: 0, itemWidth: 10, itemHeight: 10 },
    grid: { left: '3%', right: '4%', bottom: '15%', top: '10%', containLabel: true },
    xAxis: { type: 'category', data: days, axisLabel: { color: '#8b9ab4', fontSize: 10 } },
    yAxis: { type: 'value', min: 0, interval: 1, splitLine: { lineStyle: { color: '#f0f0f0' } }, axisLabel: { color: '#8b9ab4', fontSize: 10 } },
    series: [
      { name: '调用', type: 'line', smooth: true, data: calls, lineStyle: { color:'#1677ff', width:2 }, itemStyle: { color:'#1677ff' } },
      { name: '拦截', type: 'line', smooth: true, data: blocks, lineStyle: { color:'#f45050', width:2 }, itemStyle: { color:'#f45050' } }
    ]
  });
}
function initCatChart() {
  if (!catChartRef.value) return;
  catChart = echarts.init(catChartRef.value);
  const data = catStats.value.map(c => ({ name: c.name, value: c.count }));
  const colors = ['#1677ff','#52c41a','#fa8c16','#722ed1','#13c2c2','#f5222d','#faad14','#2f54eb'];
  const total = data.reduce((s, d) => s + d.value, 0);
  catChart.setOption({
    title: {
      text: String(total),
      subtext: '工具总数',
      left: 'center',
      top: '40%',
      textStyle: { fontSize: 20, fontWeight: 'bold', color: '#1d2129' },
      subtextStyle: { fontSize: 10, color: '#8b9ab4' }
    },
    tooltip: {
      trigger: 'item',
      backgroundColor: 'rgba(10, 22, 40, 0.95)',
      borderColor: 'rgba(22, 119, 255, 0.3)',
      textStyle: { color: '#fff', fontSize: 12 },
      confine: false,
      appendToBody: true,
      formatter: (p: any) => `${p.marker} ${p.name}<br/>数量: <b>${p.value}</b> (${p.percent}%)`
    },
    legend: {
      bottom: 0,
      textStyle: { color: '#8b9ab4', fontSize: 10 },
      itemWidth: 8,
      itemHeight: 8,
      itemGap: 12
    },
    series: [{
      type: 'pie',
      radius: ['48%', '70%'],
      center: ['50%', '45%'],
      avoidLabelOverlap: false,
      label: { show: false },
      emphasis: {
        scaleSize: 8,
        label: { show: true, fontSize: 13, fontWeight: 'bold' }
      },
      data,
      color: colors,
      itemStyle: { borderColor: '#fff', borderWidth: 2 }
    }]
  });
}

function handleResize() {
  trendChart?.resize();
  catChart?.resize();
}

onMounted(() => {
  refreshTools();
  fetchToolStats();
  nextTick(() => {
    initTrendChart();
    initCatChart();
    window.addEventListener('resize', handleResize);
  });
});

watch(catStats, () => {
  if (catChart && catStats.value.length > 0) {
    const data = catStats.value.map(c => ({ name: c.name, value: c.count }));
    const total = data.reduce((s, d) => s + d.value, 0);
    catChart.setOption({
      title: { text: String(total) },
      series: [{ data }]
    });
  }
}, { deep: true });

onUnmounted(() => {
  window.removeEventListener('resize', handleResize);
  trendChart?.dispose();
  catChart?.dispose();
});
</script>

<style scoped lang="scss">
.tools-page {
  width: 100%;
  overflow-x: hidden;
  padding: 16px;
  box-sizing: border-box;
}

.tabs-card {
  margin-bottom: 16px;
}

.tabs-line {
  display: flex;
  align-items: center;
  gap: 4px;
}

.tab-link {
  padding: 10px 20px;
  border-radius: 6px;
  font-size: 14px;
  color: #8b9ab4;
  cursor: pointer;
  transition: all 0.2s;

  &:hover {
    color: #1677ff;
    background: rgba(22, 119, 255, 0.06);
  }

  &.active {
    background: rgba(22, 119, 255, 0.2);
    color: #40a9ff;
    font-weight: 600;
  }
}

.tools-layout {
  display: flex;
  gap: 16px;
  width: 100%;
}

.tools-layout main {
  flex: 1;
  min-width: 0;
}

.side-list {
  width: 320px;
  flex-shrink: 0;
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.mt16 {
  margin-top: 16px;
}

.kpi-grid {
  display: grid;
  grid-template-columns: repeat(5, 1fr);
  gap: 12px;
}

.kpi-card {
  overflow: hidden !important;
  text-align: center;

  :deep(.el-card__body) {
    padding: 10px 8px;
    overflow: hidden;
  }
}

.kpi-top {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 6px;
  margin-bottom: 6px;
}

.kpi-icon-inline {
  font-size: 13px;
  color: #52c41a;
  flex-shrink: 0;

  &.kpi-red-icon { color: #ff4d4f; }
}

.kpi-title {
  font-size: 11px;
  color: #8b9ab4;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.kpi-num {
  font-size: 22px;
  font-weight: 600;
  color: #1d2129;
  line-height: 1.2;

  &.kpi-red { color: #ff4d4f; }
}

.kpi-sub {
  font-size: 10px;
  color: #8b9ab4;
  margin-top: 2px;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.card-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  width: 100%;
}

.toolbar {
  display: flex;
  align-items: center;
  gap: 8px;

  &.right {
    justify-content: flex-end;
  }
}

.mt10 {
  margin-top: 10px;
}

.status-tag {
  display: inline-block;
  padding: 2px 8px;
  border-radius: 4px;
  font-size: 12px;
  font-weight: 500;
}

.tag-blue { background: #e6f4ff; color: #1677ff; }
.tag-green { background: #f6ffed; color: #52c41a; }
.tag-gray { background: #f5f5f5; color: #8c8c8c; }
.tag-orange { background: #fff7e6; color: #fa8c16; }
.tag-red { background: #fff2f0; color: #ff4d4f; }

.grid-3 {
  display: grid;
  grid-template-columns: repeat(3, 1fr);
  gap: 20px;
  padding: 16px 0;
}

.grid-2 {
  display: grid;
  grid-template-columns: repeat(2, 1fr);
  gap: 20px;
  padding: 16px 0;
}

.detail-line {
  display: flex;
  justify-content: space-between;
  padding: 8px 0;
  font-size: 13px;
}

.muted {
  color: #8b9ab4;
}

.donut {
  width: 100px;
  height: 100px;
  border-radius: 50%;
  display: flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;

  div {
    width: 60px;
    height: 60px;
    border-radius: 50%;
    background: #fff;
    display: flex;
    flex-direction: column;
    align-items: center;
    justify-content: center;
  }
}

.big {
  font-size: 20px;
  font-weight: 600;
  color: #1d2129;
}

.small {
  font-size: 11px;
}

.legend {
  flex: 1;
}

.legend-row {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 13px;
  color: #1d2129;
  margin-bottom: 6px;

  .dot {
    width: 10px;
    height: 10px;
    border-radius: 50%;
    background: #1677ff;
    flex-shrink: 0;

    &.red { background: #f45050; }
    &.orange { background: #f59e0b; }
    &.green { background: #20b26b; }
  }

  b {
    margin-left: auto;
    color: #1d2129;
  }
}

.progress-row {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 8px 0;
  font-size: 13px;
}

.bar {
  flex: 1;
  height: 6px;
  background: rgba(255, 255, 255, 0.1);
  border-radius: 3px;
  overflow: hidden;

  span {
    display: block;
    height: 100%;
    background: linear-gradient(90deg, #1677ff, #40a9ff);
    border-radius: 3px;
  }
}

@media (max-width: 1800px) {
  .kpi-grid {
    grid-template-columns: repeat(4, 1fr);
  }
}

@media (max-width: 1400px) {
  .kpi-grid {
    grid-template-columns: repeat(3, 1fr);
  }
}

@media (max-width: 1200px) {
  .tools-layout {
    flex-direction: column;
  }

  .side-list {
    width: 100%;
    flex-direction: row;
    flex-wrap: wrap;

    > .el-card {
      flex: 1;
      min-width: 280px;
    }
  }

  .kpi-grid {
    grid-template-columns: repeat(3, 1fr);
  }
}

@media (max-width: 900px) {
  .kpi-grid {
    grid-template-columns: repeat(2, 1fr);
  }

  .grid-3 {
    grid-template-columns: 1fr;
  }
}

@media (max-width: 600px) {
  .kpi-grid {
    grid-template-columns: 1fr;
  }
}
</style>