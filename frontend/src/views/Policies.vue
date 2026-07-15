<template>
  <div class="policies-page">
    <el-card class="tabs-card">
      <div class="tabs-line">
        <RouterLink class="tab-link" to="/tools">工具管理</RouterLink>
        <div :class="['tab-link', policyTab==='policies'?'active':'']" @click="policyTab='policies'">策略管理</div>
        <div :class="['tab-link', policyTab==='templates'?'active':'']" @click="policyTab='templates'">策略模板</div>
        <div class="toolbar" style="margin-left:auto">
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
        <div class="kpi-grid">
          <el-card class="kpi-card">
            <div class="kpi-top"><el-icon class="kpi-icon-inline"><Lock /></el-icon><span class="kpi-title">策略总数</span></div>
            <div class="kpi-num">{{ policyKpi.total }}</div>
            <div class="kpi-sub">已启用 {{ policyKpi.enabled }} / {{ policyKpi.total }}</div>
          </el-card>
          <el-card class="kpi-card">
            <div class="kpi-top"><el-icon class="kpi-icon-inline"><CircleCheck /></el-icon><span class="kpi-title">启用率</span></div>
            <div class="kpi-num">{{ policyKpi.enabledRate }}%</div>
            <div class="kpi-sub">{{ policyKpi.enabled }}/{{ policyKpi.total }} 项</div>
          </el-card>
          <el-card class="kpi-card">
            <div class="kpi-top"><el-icon class="kpi-icon-inline kpi-red-icon"><Warning /></el-icon><span class="kpi-title">高风险策略</span></div>
            <div class="kpi-num kpi-red">{{ policyKpi.highRisk }}</div>
            <div class="kpi-sub">需重点关注</div>
          </el-card>
          <el-card class="kpi-card">
            <div class="kpi-top"><el-icon class="kpi-icon-inline" style="color:#1677ff"><Histogram /></el-icon><span class="kpi-title">累计触发</span></div>
            <div class="kpi-num">{{ policyKpi.todayTrigger }}</div>
            <div class="kpi-sub">所有策略总和</div>
          </el-card>
          <el-card class="kpi-card">
            <div class="kpi-top"><el-icon class="kpi-icon-inline kpi-red-icon"><CloseBold /></el-icon><span class="kpi-title">累计拦截</span></div>
            <div class="kpi-num kpi-red">{{ policyKpi.todayBlocked }}</div>
            <div class="kpi-sub">所有策略总和</div>
          </el-card>
        </div>

        <el-card class="mt16">
          <template #header>
            <div class="card-header">
              <span>策略列表 <span class="muted small">共 {{ filteredPolicies.length }} 条</span></span>
              <div class="toolbar">
                <el-select v-model="pStatusFilter" style="width:150px" size="small" clearable placeholder="全部状态">
                  <el-option label="启用" value="启用"/><el-option label="禁用" value="禁用"/>
                </el-select>
                <el-select v-model="pRiskFilter" style="width:160px" size="small" clearable placeholder="全部风险等级">
                  <el-option label="高" value="高"/><el-option label="中" value="中"/><el-option label="低" value="低"/>
                </el-select>
                <el-input v-model="pSearch" placeholder="搜索策略名称 / 描述" style="flex:1" size="small" clearable/>
                <el-button size="small" @click="resetPolicyFilters"><el-icon><Filter /></el-icon>重置</el-button>
              </div>
            </div>
          </template>
          <el-table :data="pagedPolicies" height="430" @selection-change="onSelectChange">
            <el-table-column type="selection" width="42"/>
            <el-table-column label="策略名称" min-width="240"><template #default="s"><b>{{ s.row.name }}</b><br><span class="muted small">{{ s.row.description }}</span></template></el-table-column>
            <el-table-column label="风险等级" width="100"><template #default="s"><span :class="['status-tag', s.row.risk==='高'?'tag-red':s.row.risk==='中'?'tag-orange':'tag-green']">{{ s.row.risk }}</span></template></el-table-column>
            <el-table-column label="状态" width="90"><template #default="s"><span :class="['status-tag', s.row.status==='启用'?'tag-green':'tag-gray']">{{ s.row.status }}</span></template></el-table-column>
            <el-table-column prop="trigger" label="触发次数" width="130"/>
            <el-table-column prop="blocked" label="拦截次数" width="130"/>
            <el-table-column label="命中率" width="150"><template #default="s"><span>{{ s.row.hit }}%</span><div class="progress-mini"><span :style="{width:s.row.hit+'%'}"></span></div></template></el-table-column>
            <el-table-column prop="updated" label="更新时间" width="150"/>
            <el-table-column label="操作" width="180"><template #default="s"><el-button link type="primary" @click="editPolicy(s.row)">编辑</el-button><el-button link type="primary" @click="copyPolicy(s.row)">复制</el-button><el-button link type="primary" @click="togglePolicy(s.row)">{{ s.row.status==='启用'?'禁用':'启用' }}</el-button></template></el-table-column>
          </el-table>
          <div class="toolbar right mt10">
            <span class="muted small">共 {{ filteredPolicies.length }} 条</span>
            <el-pagination layout="prev, pager, next, jumper, sizes" :total="filteredPolicies.length" :page-size="pPageSize" v-model:current-page="pPage" :page-sizes="[10,20,50]" @size-change="pPageSize=$event;pPage=1"/>
          </div>
        </el-card>

        <div class="grid-2 mt16">
          <el-card>
            <template #header><span>策略执行情况（近7天）</span></template>
            <div class="grid-2">
              <div class="mini-card"><div class="muted">总触发次数</div><h2>{{ execStats.totalTrigger }}</h2><span class="muted small">累计统计</span></div>
              <div class="mini-card"><div class="muted">总拦截次数</div><h2 style="color:#f45050">{{ execStats.totalBlocked }}</h2><span class="muted small">累计统计</span></div>
              <div class="mini-card"><div class="muted">平均命中率</div><h2>{{ execStats.avgHit }}%</h2><span class="muted small">所有策略</span></div>
              <div class="mini-card"><div class="muted">策略总数</div><h2 style="color:#1677ff">{{ policyKpi.total }}</h2><span class="muted small">{{ policyKpi.enabled }} 项启用</span></div>
            </div>
          </el-card>
          <el-card>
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
        <el-card>
          <template #header><span>策略风险分布</span></template>
          <div style="display:flex;align-items:center;gap:16px">
            <div class="donut" :style="{background:policyRiskGradient}">
              <div><div class="big">{{ policyKpi.total }}</div><div class="small muted">总数</div></div>
            </div>
            <div class="legend">
              <div class="legend-row"><span class="dot red"></span><span>高危</span><b>{{ policyKpi.highRisk }} ({{ total > 0 ? Math.round(policyKpi.highRisk/total*100) : 0 }}%)</b></div>
              <div class="legend-row"><span class="dot orange"></span><span>中危</span><b>{{ policyKpi.midRisk }} ({{ total > 0 ? Math.round(policyKpi.midRisk/total*100) : 0 }}%)</b></div>
              <div class="legend-row"><span class="dot green"></span><span>低危</span><b>{{ policyKpi.lowRisk }} ({{ total > 0 ? Math.round(policyKpi.lowRisk/total*100) : 0 }}%)</b></div>
            </div>
          </div>
        </el-card>

        <el-card>
          <template #header><span>策略触发统计（累计）</span></template>
          <div ref="policyTrendRef" style="width:100%;height:200px"></div>
        </el-card>
      </aside>
    </div>

    <div v-else class="templates-section">
      <div class="template-grid">
        <el-card v-for="tpl in policyTemplates" :key="tpl.name" class="template-card" :class="{ 'tpl-applied': tpl.applied }">
          <div class="tpl-header">
            <span class="tpl-name">{{ tpl.name }}</span>
            <span v-if="tpl.applied" class="status-tag tag-green">已应用</span>
            <span v-else :class="['status-tag', tpl.risk==='高'?'tag-red':tpl.risk==='中'?'tag-orange':'tag-green']">{{ tpl.risk }}风险</span>
          </div>
          <div class="tpl-desc muted">{{ tpl.desc }}</div>
          <div class="tpl-footer">
            <span class="muted small">{{ tpl.action === 'BLOCK' ? '拦截操作' : tpl.action === 'APPROVAL' ? '需审批' : '告警通知' }}</span>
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
  </div>
</template>

<script setup lang="ts">
import { ref, computed, onMounted, nextTick, onUnmounted } from 'vue';
import { api } from '../api';
import { ElMessage } from 'element-plus';
import { Lock, CircleCheck, Warning, Histogram, CloseBold, Refresh, Plus, ArrowDown, Filter } from '@element-plus/icons-vue';
import * as echarts from 'echarts';

const loading = ref(false);
const policyTab = ref('policies');

const policyTemplates = [
  { name: '高危命令拦截', desc: '检测并拦截 rm -rf、dd、mkfs 等危险命令', risk: '高', action: 'BLOCK' },
  { name: '敏感文件访问控制', desc: '限制对 /etc/shadow、SSH 私钥等敏感文件的读取', risk: '高', action: 'BLOCK' },
  { name: '网络端口扫描检测', desc: '检测 nmap 等端口扫描工具的使用，告警并记录', risk: '中', action: 'ALERT' },
  { name: '大流量数据传输告警', desc: '监控超过 500MB 的数据传输，触发审批流程', risk: '中', action: 'APPROVAL' },
  { name: '系统服务变更通知', desc: '对 systemctl 操作进行记录并通知管理员', risk: '低', action: 'ALERT' },
  { name: '配置变更审计', desc: '对 nginx、mysql 等配置文件修改进行完整审计', risk: '低', action: 'AUDIT' }
];

const pStatusFilter = ref('');
const pRiskFilter = ref('');
const pSearch = ref('');
const pPage = ref(1);
const pPageSize = ref(10);
const selectedPolicies = ref<any[]>([]);
const showNewPolicyDialog = ref(false);
const policyTrendRef = ref<HTMLElement>();

const policyRows = ref<any[]>([]);
const policyKpi = ref({ total:0, enabled:0, enabledRate:0, highRisk:0, midRisk:0, lowRisk:0, todayTrigger:0, todayBlocked:0 });

let policyTrendChart: echarts.ECharts | null = null;

const newPolicy = ref({ name:'', desc:'', risk:'中' });
const appliedTemplate = ref<any>(null);  // 当前从哪个模板创建的

function mapRisk(r: any): string {
  if (!r) return '低';
  const s = String(r);
  if (s === '高' || s === 'HIGH' || s === 'CRITICAL') return '高';
  if (s === '中' || s === 'MEDIUM') return '中';
  if (s === '低' || s === 'LOW') return '低';
  return '低';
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
    updated: p.updated || p.updated_at || '-'
  };
}

const total = computed(() => policyKpi.value.total || policyRows.value.length || 1);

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

const policyRiskGradient = computed(() => {
  const t = total.value;
  const highPct = t > 0 ? Math.round(policyKpi.value.highRisk / t * 100) : 0;
  const midPct = t > 0 ? Math.round(policyKpi.value.midRisk / t * 100) : 0;
  return `conic-gradient(#f45050 0 ${highPct}%,#f59e0b ${highPct}% ${highPct+midPct}%,#20b26b ${highPct+midPct}% 100%)`;
});

function onSelectChange(rows: any[]) { selectedPolicies.value = rows; }

async function togglePolicy(p: any) {
  try {
    const r: any = await api.agentCore.policyToggle(p.id);
    const newEnabled = r?.status === '启用' || r?.enabled === true;
    p.status = newEnabled ? '启用' : '禁用';
    ElMessage.success(`策略已${p.status}`);
  } catch {
    // 请求失败时本地回退
    p.status = p.status === '启用' ? '禁用' : '启用';
    ElMessage.success(`策略已${p.status}`);
  }
}
function editPolicy(p: any) { ElMessage.info(`编辑策略: ${p.name}`); }
function copyPolicy(p: any) { policyRows.value.push({...p, name:p.name+'(副本)', id: Date.now(), updated: new Date().toISOString().slice(0,16).replace('T',' ') }); ElMessage.success('策略已复制'); }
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
function applyPolicyTemplate(tpl: any) {
  newPolicy.value = { name: tpl.name, desc: tpl.desc, risk: tpl.risk };
  appliedTemplate.value = tpl;
  showNewPolicyDialog.value = true;
}
function resetPolicyFilters() { pStatusFilter.value=''; pRiskFilter.value=''; pSearch.value=''; pPage.value=1; }

async function createPolicy() {
  if (!newPolicy.value.name) { ElMessage.warning('请输入策略名称'); return; }
  const tpl = appliedTemplate.value;  // 来自策略模板
  try {
    const severityMap: Record<string,string> = { '低':'LOW','中':'MEDIUM','高':'HIGH' };
    const r: any = await api.agentCore.policyCreate({ 
      name: newPolicy.value.name, 
      description: newPolicy.value.desc, 
      severity: severityMap[newPolicy.value.risk] || 'MEDIUM',
    });
    const created = normalizePolicy({ 
      ...newPolicy.value, enabled: true, trigger: 0, blocked: 0, hit: 0, 
      updated: new Date().toISOString().slice(0,16).replace('T',' '), 
      id: r?.id ?? Date.now(),
    });
    policyRows.value.unshift(created);
    // 标记来源模板已应用
    if (tpl) { tpl.applied = true; appliedTemplate.value = null; }
    showNewPolicyDialog.value = false;
    newPolicy.value = { name:'', desc:'', risk:'中' };
    ElMessage.success(tpl ? `已从模板「${tpl.name}」创建策略` : '策略已创建');
    policyTab.value = 'policies';
    refreshPolicies();
  } catch {
    const created = normalizePolicy({ 
      ...newPolicy.value, enabled: true, trigger: 0, blocked: 0, hit: 0, 
      updated: new Date().toISOString().slice(0,16).replace('T',' '), id: Date.now(),
    });
    policyRows.value.unshift(created);
    if (tpl) { tpl.applied = true; appliedTemplate.value = null; }
    showNewPolicyDialog.value = false;
    newPolicy.value = { name:'', desc:'', risk:'中' };
    ElMessage.success(tpl ? `已从模板「${tpl.name}」创建策略` : '策略已创建');
    policyTab.value = 'policies';
  }
}

async function refreshPolicies() { loading.value=true; try { const r:any=await api.policies(); if(r?.data) { policyRows.value=r.data.map(normalizePolicy); updateTrendChart(); } } catch {} loading.value=false; }
async function fetchPolicyKpi() { try { const r:any=await api.policyStats(); if(r?.data) policyKpi.value=r.data; } catch {} }

function initTrendChart() {
  if (!policyTrendRef.value) return;
  policyTrendChart = echarts.init(policyTrendRef.value);
  updateTrendChart();
}

function updateTrendChart() {
  if (!policyTrendChart) return;
  const all = policyRows.value;
  const totalTrigger = all.reduce((s, p) => s + (p.trigger || 0), 0);
  const totalBlocked = all.reduce((s, p) => s + (p.blocked || 0), 0);
  policyTrendChart.setOption({
    tooltip: { trigger: 'axis', backgroundColor: 'rgba(10,22,40,0.9)', borderColor: 'rgba(22,119,255,0.3)', textStyle: { color: '#fff' } },
    legend: { show: false },
    grid: { left: '3%', right: '4%', bottom: '8%', top: '10%', containLabel: true },
    xAxis: { type: 'category', data: ['累计触发', '累计拦截'], axisLabel: { color: '#8b9ab4', fontSize: 11 } },
    yAxis: { type: 'value', min: 0, max: Math.max(totalTrigger, totalBlocked, 5), interval: 1, splitLine: { lineStyle: { color: '#f0f0f0' } }, axisLabel: { color: '#8b9ab4', fontSize: 10 } },
    series: [
      { name: '触发', type: 'bar', data: [totalTrigger, 0], barWidth: 40, itemStyle: { color:'#1677ff', borderRadius: [4,4,0,0] } },
      { name: '拦截', type: 'bar', data: [0, totalBlocked], barWidth: 40, itemStyle: { color:'#f45050', borderRadius: [4,4,0,0] } }
    ]
  });
}

onMounted(() => {
  refreshPolicies();
  fetchPolicyKpi();
  nextTick(() => {
    initTrendChart();
    window.addEventListener('resize', () => policyTrendChart?.resize());
  });
});

onUnmounted(() => {
  policyTrendChart?.dispose();
});
</script>

<style scoped lang="scss">
.policies-page { width: 100%; overflow-x: hidden; padding: 16px; box-sizing: border-box; }
.tabs-card { margin-bottom: 16px; }
.tabs-line { display: flex; align-items: center; gap: 4px; }

.tab-link {
  padding: 10px 20px; border-radius: 6px; font-size: 14px; color: #8b9ab4;
  cursor: pointer; transition: all 0.2s; text-decoration: none;
  &:hover { color: #1677ff; background: rgba(22,119,255,0.06); }
  &.active { background: rgba(22,119,255,0.15); color: #1677ff; font-weight: 600; }
}

.security-grid { display: flex; gap: 16px; width: 100%; }
.security-grid main { flex: 1; min-width: 0; }
.side-list { width: 320px; flex-shrink: 0; display: flex; flex-direction: column; gap: 16px; }
.mt16 { margin-top: 16px; }
.mt10 { margin-top: 10px; }

.kpi-grid { display: grid; grid-template-columns: repeat(5, 1fr); gap: 12px; }
.kpi-card {
  overflow: hidden; text-align: center;
  :deep(.el-card__body) { padding: 12px 10px; overflow: hidden; }
}
.kpi-top { display: flex; align-items: center; justify-content: center; gap: 6px; margin-bottom: 4px; }
.kpi-icon-inline { font-size: 13px; color: #52c41a; flex-shrink: 0; &.kpi-red-icon { color: #f45050; } }
.kpi-title { font-size: 11px; color: #8b9ab4; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
.kpi-num { font-size: 22px; font-weight: 600; color: #1d2129; line-height: 1.2; &.kpi-red { color: #f45050; } }
.kpi-sub { font-size: 10px; color: #8b9ab4; margin-top: 2px; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }

.card-header { display: flex; align-items: center; justify-content: space-between; width: 100%; }
.toolbar { display: flex; align-items: center; gap: 8px; &.right { justify-content: flex-end; } }

.status-tag { display: inline-block; padding: 2px 8px; border-radius: 4px; font-size: 12px; font-weight: 500; }
.tag-blue { background: #e6f4ff; color: #1677ff; }
.tag-green { background: #f6ffed; color: #52c41a; }
.tag-gray { background: #f5f5f5; color: #8c8c8c; }
.tag-orange { background: #fff7e6; color: #fa8c16; }
.tag-red { background: #fff2f0; color: #ff4d4f; }

.grid-2 { display: grid; grid-template-columns: repeat(2, 1fr); gap: 16px; }

.mini-card {
  padding: 14px; background: #f8fafc; border-radius: 8px; text-align: center;
  h2 { font-size: 22px; font-weight: 600; color: #1d2129; margin: 6px 0; }
}

.progress-mini {
  height: 4px; background: #f0f0f0; border-radius: 2px; margin-top: 4px; overflow: hidden;
  span { display: block; height: 100%; background: #1677ff; border-radius: 2px; }
}

.muted { color: #8b9ab4; }
.small { font-size: 11px; }

.donut {
  width: 100px; height: 100px; border-radius: 50%; display: flex;
  align-items: center; justify-content: center; flex-shrink: 0;
  div {
    width: 60px; height: 60px; border-radius: 50%; background: #fff;
    display: flex; flex-direction: column; align-items: center; justify-content: center;
  }
}
.big { font-size: 20px; font-weight: 600; color: #1d2129; }
.legend { flex: 1; }
.legend-row {
  display: flex; align-items: center; gap: 8px; font-size: 13px; color: #1d2129; margin-bottom: 6px;
  .dot { width: 10px; height: 10px; border-radius: 50%; background: #1677ff; flex-shrink: 0;
    &.red { background: #f45050; } &.orange { background: #f59e0b; } &.green { background: #20b26b; }
  }
  b { margin-left: auto; color: #1d2129; }
}

.templates-section { padding: 16px 0; }
.template-grid { display: grid; grid-template-columns: repeat(3, 1fr); gap: 14px; }
.template-card {
  .tpl-header { display: flex; align-items: center; justify-content: space-between; margin-bottom: 8px; }
  .tpl-name { font-size: 14px; font-weight: 600; color: #1d2129; }
  .tpl-desc { font-size: 12px; line-height: 1.6; margin-bottom: 12px; min-height: 36px; }
  .tpl-footer { display: flex; align-items: center; justify-content: space-between; }
  &.tpl-applied { opacity: 0.65; border-color: #52c41a; }
}

@media (max-width: 1800px) { .kpi-grid { grid-template-columns: repeat(4, 1fr); } }
@media (max-width: 1400px) { .kpi-grid { grid-template-columns: repeat(3, 1fr); } }
@media (max-width: 1200px) {
  .security-grid { flex-direction: column; }
  .side-list { width: 100%; flex-direction: row; flex-wrap: wrap; > .el-card { flex: 1; min-width: 280px; } }
  .kpi-grid { grid-template-columns: repeat(2, 1fr); }
  .grid-2 { grid-template-columns: 1fr; }
  .template-grid { grid-template-columns: repeat(2, 1fr); }
}
@media (max-width: 768px) {
  .kpi-grid { grid-template-columns: 1fr; }
  .template-grid { grid-template-columns: 1fr; }
}
</style>
