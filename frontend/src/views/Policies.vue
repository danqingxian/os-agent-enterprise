<template>
  <div class="policies-page">
    <el-card class="tabs-card">
      <div class="tabs-line">
        <RouterLink class="tab-link" to="/tools">工具管理</RouterLink>
        <div :class="['tab-link', policyTab==='policies'?'active':'']" @click="policyTab='policies'">策略管理</div>
        <div :class="['tab-link', policyTab==='templates'?'active':'']" @click="policyTab='templates'">策略模板</div>
        <div class="toolbar tabs-toolbar">
          <el-button @click="refreshPolicies" :loading="loading"><el-icon><Refresh /></el-icon>刷新</el-button>
          <!-- 策略管理 tab：批量操作 + 新建 -->
          <template v-if="policyTab==='policies'">
            <el-dropdown>
              <el-button>批量操作 <el-icon><ArrowDown /></el-icon></el-button>
              <template #dropdown>
                <el-dropdown-menu>
                  <el-dropdown-item @click="batchEnable('启用')" :disabled="selectedPolicies.length===0">批量启用</el-dropdown-item>
                  <el-dropdown-item @click="batchEnable('禁用')" :disabled="selectedPolicies.length===0">批量禁用</el-dropdown-item>
                </el-dropdown-menu>
              </template>
            </el-dropdown>
            <el-button type="primary" @click="showNewPolicyDialog=true"><el-icon><Plus /></el-icon>新建策略</el-button>
          </template>
        </div>
      </div>
    </el-card>

    <div class="security-grid" v-if="policyTab==='policies'">
      <main>
        <div class="kpi-grid" v-loading="kpiLoading">
          <el-card class="kpi-card">
            <div class="kpi-content">
              <div class="kpi-label">策略总数</div>
              <div class="kpi-num">{{ policyKpi.total }}</div>
              <div class="kpi-sub">已启用 {{ policyKpi.enabled }} 项</div>
            </div>
            <div class="kpi-icon"><el-icon><Lock /></el-icon></div>
          </el-card>
          <el-card class="kpi-card">
            <div class="kpi-content">
              <div class="kpi-label">启用率</div>
              <div class="kpi-num">{{ policyKpi.enabledRate }}%</div>
              <div class="kpi-sub">{{ policyKpi.enabled }}/{{ policyKpi.total }} 项已启用</div>
            </div>
            <div class="kpi-icon kpi-purple-bg"><el-icon><CircleCheck /></el-icon></div>
          </el-card>
          <el-card class="kpi-card">
            <div class="kpi-content">
              <div class="kpi-label">高风险策略</div>
              <div class="kpi-num kpi-red">{{ policyKpi.highRisk }}</div>
              <div class="kpi-sub">需重点关注</div>
            </div>
            <div class="kpi-icon kpi-red-bg"><el-icon><Warning /></el-icon></div>
          </el-card>
          <el-card class="kpi-card">
            <div class="kpi-content">
              <div class="kpi-label">累计触发</div>
              <div class="kpi-num">{{ policyKpi.todayTrigger }}</div>
              <div class="kpi-sub">所有策略总和</div>
            </div>
            <div class="kpi-icon kpi-orange-bg"><el-icon><Histogram /></el-icon></div>
          </el-card>
          <el-card class="kpi-card">
            <div class="kpi-content">
              <div class="kpi-label">累计拦截</div>
              <div class="kpi-num kpi-red">{{ policyKpi.todayBlocked }}</div>
              <div class="kpi-sub">所有策略总和</div>
            </div>
            <div class="kpi-icon kpi-red-bg"><el-icon><CloseBold /></el-icon></div>
          </el-card>
        </div>

        <el-card class="mt16" v-loading="loading">
          <template #header>
            <div class="card-header">
              <span>策略列表 <span class="muted small">共 {{ filteredPolicies.length }} 条</span></span>
              <div class="toolbar">
                <el-select v-model="pStatusFilter" size="small" clearable placeholder="全部状态">
                  <el-option label="启用" value="启用"/><el-option label="禁用" value="禁用"/>
                </el-select>
                <el-select v-model="pRiskFilter" size="small" clearable placeholder="全部风险等级">
                  <el-option label="高" value="高"/><el-option label="中" value="中"/><el-option label="低" value="低"/>
                </el-select>
                <el-input v-model="pSearch" placeholder="搜索策略名称 / 描述" size="small" clearable/>
                <el-button size="small" @click="resetPolicyFilters"><el-icon><Filter /></el-icon>重置</el-button>
              </div>
            </div>
          </template>
          <el-table :data="pagedPolicies" max-height="430" @selection-change="onSelectChange">
            <el-table-column type="selection" width="42"/>
            <el-table-column label="策略名称" min-width="240"><template #default="s"><b>{{ s.row.name }}</b><br><span class="muted small">{{ s.row.description }}</span></template></el-table-column>
            <el-table-column label="风险等级" width="100"><template #default="s"><span :class="['status-tag', s.row.risk==='高'?'tag-red':s.row.risk==='中'?'tag-orange':'tag-green']">{{ s.row.risk }}</span></template></el-table-column>
            <el-table-column label="状态" width="90"><template #default="s"><span :class="['status-tag', s.row.status==='启用'?'tag-green':'tag-gray']">{{ s.row.status }}</span></template></el-table-column>
            <el-table-column prop="trigger" label="触发次数" width="130"/>
            <el-table-column prop="blocked" label="拦截次数" width="130"/>
            <el-table-column label="命中率" width="150"><template #default="s"><span>{{ s.row.hit }}%</span><div class="progress-mini"><span :style="{width:s.row.hit+'%'}"></span></div></template></el-table-column>
            <el-table-column prop="updated" label="更新时间" width="150"/>
            <el-table-column label="操作" width="230"><template #default="s"><el-button link type="primary" @click="editPolicy(s.row)"><el-icon><EditPen /></el-icon>编辑</el-button><el-button link type="primary" @click="copyPolicy(s.row)"><el-icon><CopyDocument /></el-icon>复制</el-button><el-button link type="primary" @click="togglePolicy(s.row)"><el-icon v-if="s.row.status==='启用'"><VideoPause /></el-icon><el-icon v-else><CircleCheck /></el-icon>{{ s.row.status==='启用'?'禁用':'启用' }}</el-button></template></el-table-column>
          </el-table>
          <div class="toolbar right mt10">
            <span class="muted small">共 {{ filteredPolicies.length }} 条</span>
            <el-pagination layout="prev, pager, next, jumper, sizes" :total="filteredPolicies.length" :page-size="pPageSize" v-model:current-page="pPage" :page-sizes="[10,20,50]" @size-change="pPageSize=$event;pPage=1"/>
          </div>
        </el-card>

        <div class="grid-2 mt16">
          <el-card v-loading="loading">
            <template #header><span>策略执行情况（近7天）</span></template>
            <div class="grid-2">
              <div class="mini-card"><div class="muted">总触发次数</div><h2>{{ execStats.totalTrigger }}</h2><span class="muted small">累计统计</span></div>
              <div class="mini-card"><div class="muted">总拦截次数</div><h2 class="num-red">{{ execStats.totalBlocked }}</h2><span class="muted small">累计统计</span></div>
              <div class="mini-card"><div class="muted">平均命中率</div><h2>{{ execStats.avgHit }}%</h2><span class="muted small">所有策略</span></div>
              <div class="mini-card"><div class="muted">策略总数</div><h2 class="num-blue">{{ policyKpi.total }}</h2><span class="muted small">{{ policyKpi.enabled }} 项启用</span></div>
            </div>
          </el-card>
          <el-card v-loading="loading">
            <template #header><span>最近触发的策略</span></template>
            <el-table :data="policyRows.slice(0,5)" size="small">
              <el-table-column prop="name" label="策略名称"/>
              <el-table-column prop="updated" label="更新时间"/>
              <el-table-column label="风险等级" width="90"><template #default="s"><span :class="['status-tag', s.row.risk==='高'?'tag-red':s.row.risk==='中'?'tag-orange':'tag-green']">{{ s.row.risk }}</span></template></el-table-column>
              <el-table-column label="状态" width="80"><template #default="s"><span :class="['status-tag', s.row.status==='启用'?'tag-green':'tag-gray']">{{ s.row.status }}</span></template></el-table-column>
            </el-table>
          </el-card>
        </div>
      </main>

      <aside class="side-list">
        <el-card v-loading="kpiLoading">
          <template #header><span style="display:inline-flex;align-items:center;gap:6px"><el-icon style="color:#1677ff"><Warning /></el-icon>策略风险分布</span></template>
          <div style="display:flex;align-items:center;gap:16px">
            <DonutChart :data="policyRiskData" :centerText="String(policyKpi.total)" centerSub="总数" style="width:108px;height:108px;flex-shrink:0"/>
            <div class="legend">
              <div class="legend-row"><span class="dot red"></span><span>高危</span><b>{{ policyKpi.highRisk }} ({{ total > 0 ? Math.round(policyKpi.highRisk/total*100) : 0 }}%)</b></div>
              <div class="legend-row"><span class="dot orange"></span><span>中危</span><b>{{ policyKpi.midRisk }} ({{ total > 0 ? Math.round(policyKpi.midRisk/total*100) : 0 }}%)</b></div>
              <div class="legend-row"><span class="dot green"></span><span>低危</span><b>{{ policyKpi.lowRisk }} ({{ total > 0 ? Math.round(policyKpi.lowRisk/total*100) : 0 }}%)</b></div>
            </div>
          </div>
        </el-card>

        <el-card v-loading="loading">
          <template #header><span style="display:inline-flex;align-items:center;gap:6px"><el-icon style="color:#1677ff"><Histogram /></el-icon>策略触发统计（累计）</span></template>
          <div ref="policyTrendRef" class="trend-chart"></div>
        </el-card>
      </aside>
    </div>

    <div v-else class="templates-section">
      <div class="muted small" style="margin-bottom:10px">以下为内置示例模板（仅作创建策略时的引导参考，非真实生效策略）。</div>
      <div class="template-grid">
        <el-card v-for="tpl in policyTemplates" :key="tpl.name" class="template-card" :class="{ 'tpl-applied': tpl.applied }">
          <div class="tpl-header">
            <span class="tpl-name">{{ tpl.name }}</span>
            <span style="display:inline-flex;align-items:center;gap:6px">
              <span class="status-tag tag-blue">示例模板</span>
              <span v-if="tpl.applied" class="status-tag tag-green">已应用</span>
              <span v-else :class="['status-tag', tpl.risk==='高'?'tag-red':tpl.risk==='中'?'tag-orange':'tag-green']">{{ tpl.risk }}风险</span>
            </span>
          </div>
          <div class="tpl-desc muted">{{ tpl.desc }}</div>
          <div class="tpl-footer">
            <span :class="['tpl-action', tpl.action==='BLOCK'?'act-block':tpl.action==='APPROVAL'?'act-approval':tpl.action==='ALERT'?'act-alert':'act-audit']">{{ tpl.action === 'BLOCK' ? '拦截操作' : tpl.action === 'APPROVAL' ? '需审批' : tpl.action === 'ALERT' ? '告警通知' : '审计记录' }}</span>
            <el-button size="small" :type="tpl.applied ? 'default' : 'primary'" :disabled="tpl.applied" @click="applyPolicyTemplate(tpl)">{{ tpl.applied ? '已应用' : '使用模板' }}</el-button>
          </div>
        </el-card>
      </div>
    </div>

    <el-dialog v-model="showNewPolicyDialog" :title="appliedTemplate ? `从模板「${appliedTemplate.name}」创建策略` : '新建策略'" width="560px">
      <el-form :model="newPolicy" label-width="100px">
        <el-form-item label="策略名称"><el-input v-model="newPolicy.name"/></el-form-item>
        <el-form-item label="描述"><el-input v-model="newPolicy.desc" type="textarea"/></el-form-item>
        <el-form-item label="风险等级"><el-select v-model="newPolicy.risk" style="width:100%"><el-option label="低" value="低"/><el-option label="中" value="中"/><el-option label="高" value="高"/></el-select></el-form-item>
      </el-form>
      <template #footer><el-button @click="showNewPolicyDialog=false">取消</el-button><el-button type="primary" @click="createPolicy">确认创建</el-button></template>
    </el-dialog>

    <el-dialog v-model="showEditPolicyDialog" title="编辑策略" width="560px">
      <el-form :model="editPolicyForm" label-width="100px">
        <el-form-item label="策略名称"><el-input v-model="editPolicyForm.name"/></el-form-item>
        <el-form-item label="描述"><el-input v-model="editPolicyForm.desc" type="textarea"/></el-form-item>
        <el-form-item label="风险等级"><el-select v-model="editPolicyForm.risk" style="width:100%"><el-option label="低" value="低"/><el-option label="中" value="中"/><el-option label="高" value="高"/></el-select></el-form-item>
      </el-form>
      <template #footer><el-button @click="showEditPolicyDialog=false">取消</el-button><el-button type="primary" @click="saveEditPolicy">保存</el-button></template>
    </el-dialog>
  </div>
</template>

<script setup lang="ts">
import { ref, computed, onMounted, nextTick, onUnmounted } from 'vue';
import { api } from '../api';
import { ElMessage } from 'element-plus';
import { Lock, CircleCheck, Warning, Histogram, CloseBold, Refresh, Plus, ArrowDown, Filter, EditPen, CopyDocument, VideoPause } from '@element-plus/icons-vue';
import DonutChart from '../components/DonutChart.vue';
import * as echarts from 'echarts';

const loading = ref(false);
const kpiLoading = ref(false);
const policyTab = ref('policies');

interface PolicyTemplate {
  name: string;
  desc: string;
  risk: string;
  action: string;
  applied?: boolean;
}
const policyTemplates = ref<PolicyTemplate[]>([
  { name: '高危命令拦截', desc: '检测并拦截 rm -rf、dd、mkfs 等危险命令', risk: '高', action: 'BLOCK' },
  { name: '敏感文件访问控制', desc: '限制对 /etc/shadow、SSH 私钥等敏感文件的读取', risk: '高', action: 'BLOCK' },
  { name: '网络端口扫描检测', desc: '检测 nmap 等端口扫描工具的使用，告警并记录', risk: '中', action: 'ALERT' },
  { name: '大流量数据传输告警', desc: '监控超过 500MB 的数据传输，触发审批流程', risk: '中', action: 'APPROVAL' },
  { name: '系统服务变更通知', desc: '对 systemctl 操作进行记录并通知管理员', risk: '低', action: 'ALERT' },
  { name: '配置变更审计', desc: '对 nginx、mysql 等配置文件修改进行完整审计', risk: '低', action: 'AUDIT' }
]);

const pStatusFilter = ref('');
const pRiskFilter = ref('');
const pSearch = ref('');
const pPage = ref(1);
const pPageSize = ref(10);
const selectedPolicies = ref<any[]>([]);
const showNewPolicyDialog = ref(false);
const showEditPolicyDialog = ref(false);
const editingPolicy = ref<any>(null);
const editPolicyForm = ref({ name:'', desc:'', risk:'中' });
const policyTrendRef = ref<HTMLElement>();

const policyRows = ref<any[]>([]);
const policyKpi = ref({ total:0, enabled:0, enabledRate:0, highRisk:0, midRisk:0, lowRisk:0, todayTrigger:0, todayBlocked:0 });

let policyTrendChart: echarts.ECharts | null = null;

const newPolicy = ref({ name:'', desc:'', risk:'中' });
const appliedTemplate = ref<PolicyTemplate | null>(null);  // 当前从哪个模板创建的

function mapRisk(r: any): string {
  if (!r) return '低';
  const s = String(r);
  if (s === '高' || s === 'HIGH' || s === 'CRITICAL') return '高';
  if (s === '中' || s === 'MEDIUM') return '中';
  if (s === '低' || s === 'LOW') return '低';
  return '低';
}

function formatTime(v: any): string {
  if (v == null || v === '' || v === '-' || v === 0) return '-';
  if (typeof v === 'number') {
    const d = new Date(v);
    return isNaN(d.getTime()) ? '-' : d.toLocaleString();
  }
  const s = String(v);
  // 后端已格式化为 yyyy-MM-dd HH:mm 的字符串，直接展示
  if (/^\d{4}-\d{2}-\d{2}/.test(s)) return s;
  const d = new Date(s);
  return isNaN(d.getTime()) ? '-' : d.toLocaleString();
}

function normalizePolicy(p: any) {
  if (!p) return p;
  const enabled = p.enabled === true || p.enabled === 1 || p.status === true || p.status === 1 || p.status === '启用';
  const trigger = p.trigger ?? p.trigger_count ?? 0;
  const blocked = p.blocked ?? p.blocked_count ?? 0;
  const hit = trigger > 0 ? Math.round(blocked / trigger * 100) : 0;
  return {
    ...p,
    risk: mapRisk(p.risk || p.severity),
    status: enabled ? '启用' : '禁用',
    trigger,
    blocked,
    hit,
    updated: formatTime(p.updated ?? p.updated_at)
  };
}

const total = computed(() => policyKpi.value.total || policyRows.value.length || 0);

const filteredPolicies = computed(() => {
  let list = policyRows.value;
  if (pStatusFilter.value) list = list.filter(p => p.status === pStatusFilter.value);
  if (pRiskFilter.value) list = list.filter(p => p.risk === pRiskFilter.value);
  if (pSearch.value) { const q = pSearch.value.toLowerCase(); list = list.filter(p => (p.name||'').toLowerCase().includes(q) || (p.description||'').toLowerCase().includes(q)); }
  return list;
});
const pagedPolicies = computed(() => filteredPolicies.value.slice((pPage.value-1)*pPageSize.value, pPage.value*pPageSize.value));

const execStats = computed(() => {
  const all = policyRows.value;
  const totalTrigger = all.reduce((s, p) => s + (p.trigger || 0), 0);
  const totalBlocked = all.reduce((s, p) => s + (p.blocked || 0), 0);
  const avgHit = all.length > 0 ? Math.round(all.reduce((s, p) => s + (p.hit || 0), 0) / all.length * 10) / 10 : 0;
  return { totalTrigger, totalBlocked, avgHit };
});

const policyRiskData = computed(() => [
  { name: '高危', value: policyKpi.value.highRisk, color: '#f45050' },
  { name: '中危', value: policyKpi.value.midRisk, color: '#f59e0b' },
  { name: '低危', value: policyKpi.value.lowRisk, color: '#20b26b' }
]);

function onSelectChange(rows: any[]) { selectedPolicies.value = rows; }

async function togglePolicy(p: any) {
  const prevStatus = p.status;
  try {
    const r: any = await api.agentCore.policyToggle(p.id);
    const newEnabled = r?.status === '启用' || r?.enabled === true;
    p.status = newEnabled ? '启用' : '禁用';
    ElMessage.success(`策略已${p.status}`);
  } catch {
    p.status = prevStatus; // 失败回滚状态
    ElMessage.error('操作失败');
  }
}
function editPolicy(p: any) {
  editingPolicy.value = p;
  editPolicyForm.value = { name: p.name || '', desc: p.description || p.desc || '', risk: p.risk || '中' };
  showEditPolicyDialog.value = true;
}
async function saveEditPolicy() {
  if (!editPolicyForm.value.name) { ElMessage.warning('请输入策略名称'); return; }
  const p = editingPolicy.value;
  try {
    await api.agentCore.policyUpdate({
      id: p.id,
      name: editPolicyForm.value.name,
      description: editPolicyForm.value.desc,
      risk: editPolicyForm.value.risk,
    });
    p.name = editPolicyForm.value.name;
    p.description = editPolicyForm.value.desc;
    p.risk = editPolicyForm.value.risk;
    showEditPolicyDialog.value = false;
    ElMessage.success('策略已更新');
  } catch {
    ElMessage.error('策略更新失败');
  }
}
async function copyPolicy(p: any) {
  try {
    await api.agentCore.policyCreate({
      name: `${p.name}(副本)`,
      description: p.description || p.desc || '',
      risk: p.risk || '中',
    });
    ElMessage.success('策略已复制');
    refreshPolicies();
  } catch {
    ElMessage.error('策略复制失败');
  }
}
async function batchEnable(status: string) {
  if (selectedPolicies.value.length === 0) { ElMessage.warning('请先勾选策略'); return; }
  const targetEnabled = status === '启用';
  let success = 0, fail = 0;
  for (const p of selectedPolicies.value) {
    try {
      await api.agentCore.policyToggle(p.id);
      p.status = targetEnabled ? '启用' : '禁用';
      success++;
    } catch { fail++; }
  }
  if (fail === 0) ElMessage.success(`已批量${status} ${success} 条策略`);
  else ElMessage.warning(`成功 ${success} 条，失败 ${fail} 条`);
}
function applyPolicyTemplate(tpl: PolicyTemplate) {
  newPolicy.value = { name: tpl.name, desc: tpl.desc, risk: tpl.risk };
  appliedTemplate.value = tpl;
  showNewPolicyDialog.value = true;
}
function resetPolicyFilters() { pStatusFilter.value=''; pRiskFilter.value=''; pSearch.value=''; pPage.value=1; }

async function createPolicy() {
  if (!newPolicy.value.name) { ElMessage.warning('请输入策略名称'); return; }
  const tpl = appliedTemplate.value;  // 来自策略模板
  try {
    // 后端 policyCreate 读取 risk 字段（中文值），直接入库 severity 列
    await api.agentCore.policyCreate({
      name: newPolicy.value.name,
      description: newPolicy.value.desc,
      risk: newPolicy.value.risk,
    });
    // 标记来源模板已应用
    if (tpl) { tpl.applied = true; appliedTemplate.value = null; }
    showNewPolicyDialog.value = false;
    newPolicy.value = { name:'', desc:'', risk:'中' };
    ElMessage.success(tpl ? `已从模板「${tpl.name}」创建策略` : '策略已创建');
    policyTab.value = 'policies';
    refreshPolicies();
  } catch {
    ElMessage.error('策略创建失败');
  }
}

async function refreshPolicies() { loading.value=true; try { const r:any=await api.policies(); if(r?.data) { policyRows.value=r.data.map(normalizePolicy); updateTrendChart(); } } catch(e:any) { console.error('加载策略列表失败', e); ElMessage.error('加载策略列表失败：' + (e?.message || '请检查后端服务')); } loading.value=false; }
async function fetchPolicyKpi() { kpiLoading.value=true; try { const r:any=await api.policyStats(); if(r?.data) { policyKpi.value=r.data; updateTrendChart(); } } catch(e:any) { console.error('加载策略统计失败', e); ElMessage.warning('加载策略统计失败：' + (e?.message || '请检查后端服务')); } finally { kpiLoading.value=false; } }

function initTrendChart() {
  if (!policyTrendRef.value) return;
  policyTrendChart = echarts.init(policyTrendRef.value);
  updateTrendChart();
}

function updateTrendChart() {
  if (!policyTrendChart) return;
  // 后端 policyStats 仅返回累计触发/拦截数字，真实展示这两个 KPI
  const trigger = policyKpi.value.todayTrigger || 0;
  const blocked = policyKpi.value.todayBlocked || 0;
  policyTrendChart.setOption({
    tooltip: { trigger: 'axis', backgroundColor: 'rgba(10,22,40,0.9)', borderColor: 'rgba(22,119,255,0.3)', textStyle: { color: '#fff' } },
    legend: { show: false },
    grid: { left: '3%', right: '4%', bottom: '8%', top: '12%', containLabel: true },
    xAxis: { type: 'category', data: ['累计触发', '累计拦截'], axisLabel: { color: '#8b9ab4', fontSize: 11 } },
    yAxis: { type: 'value', min: 0, max: Math.max(trigger, blocked, 5), splitLine: { lineStyle: { color: '#f0f0f0' } }, axisLabel: { color: '#8b9ab4', fontSize: 10 } },
    series: [
      {
        name: '触发/拦截', type: 'bar', barWidth: 40,
        data: [
          { value: trigger, itemStyle: { color: '#1677ff', borderRadius: [4,4,0,0] } },
          { value: blocked, itemStyle: { color: '#f45050', borderRadius: [4,4,0,0] } }
        ],
        label: { show: true, position: 'top', color: '#1d2129', fontSize: 11 }
      }
    ]
  });
}

function handleResize() {
  policyTrendChart?.resize();
}

onMounted(() => {
  refreshPolicies();
  fetchPolicyKpi();
  nextTick(() => {
    initTrendChart();
    window.addEventListener('resize', handleResize);
  });
});

onUnmounted(() => {
  window.removeEventListener('resize', handleResize);
  policyTrendChart?.dispose();
  policyTrendChart = null;
});
</script>

<style scoped lang="scss" src="./Policies.scss">
</style>
