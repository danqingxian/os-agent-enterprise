<template>
  <div class="audit-page">
    <el-card class="audit-tabs-card">
      <div class="audit-tabs">
        <button :class="['tab-btn', auditTab === 'ops' ? 'active' : '']" @click="auditTab = 'ops'">操作审计</button>
        <button :class="['tab-btn', auditTab === 'security' ? 'active' : '']" @click="auditTab = 'security'">安全审计</button>
        <button :class="['tab-btn', auditTab === 'policy' ? 'active' : '']" @click="auditTab = 'policy'">策略审计</button>
        <button :class="['tab-btn', auditTab === 'system' ? 'active' : '']" @click="auditTab = 'system'">系统审计</button>
      </div>
    </el-card>

    <div class="audit-main">
      <main>
        <el-card class="audit-toolbar-card">
          <div class="audit-toolbar">
            <el-date-picker v-model="dateFilter" type="daterange" start-placeholder="开始日期" end-placeholder="结束日期" size="default" style="width:220px" />
            <el-select v-model="nodeFilter" style="width:130px" size="default" clearable placeholder="全部节点">
              <el-option v-for="n in nodes" :key="n" :label="n" :value="n" />
            </el-select>
            <el-select v-model="userFilter" style="width:130px" size="default" clearable placeholder="全部用户">
              <el-option v-for="u in users" :key="u" :label="u" :value="u" />
            </el-select>
            <el-select v-model="typeFilter" style="width:150px" size="default" clearable placeholder="全部操作类型">
              <el-option v-for="t in opTypes" :key="t" :label="t" :value="t" />
            </el-select>
            <el-select v-model="riskFilter" style="width:130px" size="default" clearable placeholder="全部风险">
              <el-option v-for="r in riskLevels" :key="r" :label="r" :value="r" />
            </el-select>
            <el-input v-model="searchQuery" placeholder="搜索关键词" style="width:200px" size="default" clearable />
            <el-button size="default" @click="resetFilters"><el-icon><Filter /></el-icon>筛选</el-button>
            <el-button type="primary" style="margin-left:auto" @click="refreshAudit" :loading="loading">
              <el-icon><Refresh /></el-icon>刷新
            </el-button>
            <el-button @click="exportLogs"><el-icon><Download /></el-icon>导出</el-button>
          </div>
        </el-card>

        <el-card class="audit-table-card" v-loading="loading">
          <template #header>
            <div class="card-header">
              <span>日志列表</span>
              <span class="count">({{ filteredLogs.length }} 条)</span>
            </div>
          </template>
          <el-table :data="pagedLogs" height="480" stripe>
            <el-table-column prop="time" label="时间" width="170" />
            <el-table-column prop="session" label="会话ID" min-width="140" />
            <el-table-column prop="node" label="节点" width="110" />
            <el-table-column prop="user" label="用户" width="90" />
            <el-table-column label="类型" width="100">
              <template #default="s">
                <span :class="['type-tag', typeTagClass(s.row.type)]">{{ s.row.type }}</span>
              </template>
            </el-table-column>
            <el-table-column prop="object" label="操作对象" min-width="180" show-overflow-tooltip />
            <el-table-column label="风险" width="80">
              <template #default="s">
                <span :class="['risk-tag', riskTagClass(s.row.risk)]">{{ s.row.risk }}</span>
              </template>
            </el-table-column>
            <el-table-column label="结果" width="80">
              <template #default="s">
                <span :class="['result-tag', s.row.result === '拦截' || s.row.result === '失败' ? 'fail' : 'success']">{{ s.row.result }}</span>
              </template>
            </el-table-column>
            <el-table-column prop="cost" label="耗时" width="70" />
            <el-table-column label="操作" width="70">
              <template #default="s">
                <el-button link type="primary" @click="showLogDetail(s.row)">详情</el-button>
              </template>
            </el-table-column>
          </el-table>
          <div class="audit-pagination">
            <el-pagination layout="prev, pager, next, sizes" :total="filteredLogs.length" :page-size="logPageSize" v-model:current-page="logPage" :page-sizes="[10, 20, 50]" @size-change="logPageSize = $event; logPage = 1" />
          </div>
        </el-card>

        <div class="audit-charts">
          <el-card class="chart-card" v-loading="loading">
            <template #header>
              <div class="card-title">
                <el-icon style="color:#1677ff;margin-right:6px;vertical-align:middle"><TrendCharts /></el-icon>
                操作趋势（近7天）
                <el-select v-model="trendMetric" size="small" style="width:110px;margin-left:auto">
                  <el-option label="全部" value="all" />
                  <el-option label="工具调用" value="tool" />
                  <el-option label="审批操作" value="approval" />
                  <el-option label="安全拦截" value="block" />
                </el-select>
              </div>
            </template>
            <TrendChart v-if="hasTrendData" :data="trendChartData" :height="220" />
            <div v-else style="height:220px;display:flex;align-items:center;justify-content:center;color:#627d92;font-size:13px">暂无趋势数据</div>
          </el-card>
          <el-card class="chart-card" v-loading="loading">
            <template #header>
              <div class="card-title">
                <el-icon style="color:#1677ff;margin-right:6px;vertical-align:middle"><PieChart /></el-icon>
                <span>操作类型分布（近7天）</span>
              </div>
            </template>
            <div style="display:flex;align-items:center;gap:24px">
              <DonutChart :data="typeChartData" style="width:140px;height:140px" />
              <div class="type-legend">
                <div class="legend-item"><span class="dot" style="background:#1677ff"></span>工具调用 <b>{{ auditStats.toolCalls }}</b></div>
                <div class="legend-item"><span class="dot" style="background:#20b26b"></span>审批操作 <b>{{ auditStats.approvals }}</b></div>
                <div class="legend-item"><span class="dot" style="background:#0e9cc7"></span>登录登出 <b>{{ auditStats.logins }}</b></div>
                <div class="legend-item"><span class="dot" style="background:#f59e0b"></span>配置变更 <b>{{ auditStats.configs }}</b></div>
                <div class="legend-item"><span class="dot" style="background:#f45050"></span>安全拦截 <b>{{ auditStats.blocks }}</b></div>
              </div>
            </div>
          </el-card>
        </div>
      </main>

      <aside class="audit-sidebar">
        <el-card class="stats-card" v-loading="loading">
          <template #header>
            <div style="display:flex;align-items:center">
              <el-icon style="color:#1677ff;margin-right:6px"><Histogram /></el-icon>
              <span>统计概览</span>
            </div>
          </template>
          <div class="stats-grid">
            <div class="stat-card blue">
              <div class="stat-icon"><el-icon><DataLine /></el-icon></div>
              <div class="stat-body">
                <div class="stat-label">今日日志数</div>
                <div class="stat-value">{{ auditStats.today }}</div>
                <div class="stat-trend">{{ auditStats.todayTrend }}</div>
              </div>
            </div>
            <div class="stat-card red">
              <div class="stat-icon"><el-icon><CircleCloseFilled /></el-icon></div>
              <div class="stat-body">
                <div class="stat-label">拦截事件</div>
                <div class="stat-value">{{ auditStats.blocks }}</div>
                <div class="stat-trend negative">{{ calcTrendPct(statsData.value?.trendBlocks) }}</div>
              </div>
            </div>
            <div class="stat-card orange">
              <div class="stat-icon"><el-icon><WarningFilled /></el-icon></div>
              <div class="stat-body">
                <div class="stat-label">高危操作</div>
                <div class="stat-value">{{ auditStats.highRisk }}</div>
                <div class="stat-trend">{{ highRiskRate }} 占日志</div>
              </div>
            </div>
            <div class="stat-card cyan">
              <div class="stat-icon"><el-icon><Timer /></el-icon></div>
              <div class="stat-body">
                <div class="stat-label">平均响应</div>
                <div class="stat-value">{{ auditStats.avgResponseTime }}<span class="unit">s</span></div>
                <div class="stat-trend">{{ auditStats.responseTrend }}</div>
              </div>
            </div>
          </div>
        </el-card>

        <el-card class="risk-dist-card" v-loading="loading">
          <template #header>
            <div style="display:flex;align-items:center">
              <el-icon style="color:#1677ff;margin-right:6px"><Warning /></el-icon>
              <span>风险等级分布（近7天）</span>
            </div>
          </template>
          <div :class="['risk-row', 'high']">
            <span class="risk-label">高危</span>
            <div class="risk-bar"><span :style="{ width: riskBarPct(auditStats.highRisk) + '%' }"></span></div>
            <span class="risk-value">{{ auditStats.highRisk }}</span>
          </div>
          <div :class="['risk-row', 'medium']">
            <span class="risk-label">中危</span>
            <div class="risk-bar"><span :style="{ width: riskBarPct(auditStats.midRisk) + '%' }"></span></div>
            <span class="risk-value">{{ auditStats.midRisk }}</span>
          </div>
          <div :class="['risk-row', 'low']">
            <span class="risk-label">低危</span>
            <div class="risk-bar"><span :style="{ width: riskBarPct(auditStats.lowRisk) + '%' }"></span></div>
            <span class="risk-value">{{ auditStats.lowRisk }}</span>
          </div>
        </el-card>

        <el-card class="alert-list-card" v-loading="loading">
          <template #header>
            <div class="card-title">
              <el-icon style="color:#1677ff;margin-right:6px;vertical-align:middle"><CircleCloseFilled /></el-icon>
              <span>最近安全拦截</span>
              <el-button link type="primary" @click="auditTab = 'security'">
                查看全部
                <el-icon style="font-size:12px;vertical-align:middle"><ArrowRight /></el-icon>
              </el-button>
            </div>
          </template>
          <div v-for="b in securityBlocks.slice(0, 3)" :key="b.time" class="alert-item">
            <div class="alert-content">
              {{ b.object }}
              <div class="alert-node">{{ b.node }}</div>
            </div>
            <div class="alert-time">{{ b.time }}</div>
          </div>
          <div v-if="securityBlocks.length === 0" style="text-align:center;padding:20px;color:#627d92;font-size:13px">
            暂无拦截记录
          </div>
        </el-card>

        <el-card class="storage-card" v-loading="loading">
          <template #header>
            <div style="display:flex;align-items:center">
              <el-icon style="color:#1677ff;margin-right:6px"><Folder /></el-icon>
              <span>导出与存储策略</span>
            </div>
          </template>
          <div class="storage-row">
            <span class="storage-label">日志保留周期</span>
            <span class="storage-value">{{ storageStats.retentionDays }}天</span>
          </div>
          <div class="storage-row">
            <span class="storage-label">自动归档</span>
            <span class="storage-value" :class="storageStats.autoArchive ? 'success' : ''">
              {{ storageStats.autoArchive ? '已开启' : '未开启' }}
            </span>
          </div>
          <div class="storage-row">
            <span class="storage-label">最近归档时间</span>
            <span class="storage-value">{{ storageStats.lastArchive || '-' }}</span>
          </div>
          <div class="storage-row">
            <span class="storage-label">存储使用率</span>
            <span class="storage-value" :class="storageStats.usagePercent > 80 ? 'warning' : ''">
              {{ storageStats.usagePercent }}%
            </span>
          </div>
          <div class="storage-actions">
            <el-button @click="exportAllLogs"><el-icon><Download /></el-icon>导出</el-button>
          </div>
        </el-card>
      </aside>
    </div>

    <el-dialog v-model="showDetailDialog" title="日志详情" width="600px">
      <template v-if="logDetail">
        <el-descriptions :column="2" border>
          <el-descriptions-item label="时间">{{ logDetail.time }}</el-descriptions-item>
          <el-descriptions-item label="用户">{{ logDetail.user }}</el-descriptions-item>
          <el-descriptions-item label="会话ID">{{ logDetail.session }}</el-descriptions-item>
          <el-descriptions-item label="节点">{{ logDetail.node }}</el-descriptions-item>
          <el-descriptions-item label="操作类型">
            <span :class="['type-tag', typeTagClass(logDetail.type)]">{{ logDetail.type }}</span>
          </el-descriptions-item>
          <el-descriptions-item label="风险等级">
            <span :class="['risk-tag', riskTagClass(logDetail.risk)]">{{ logDetail.risk }}</span>
          </el-descriptions-item>
          <el-descriptions-item label="操作对象" :span="2">{{ logDetail.object }}</el-descriptions-item>
          <el-descriptions-item label="结果">
            <span :class="['result-tag', logDetail.result === '拦截' || logDetail.result === '失败' ? 'fail' : 'success']">{{ logDetail.result }}</span>
          </el-descriptions-item>
          <el-descriptions-item label="耗时">{{ logDetail.cost }}</el-descriptions-item>
        </el-descriptions>
      </template>
      <template #footer>
        <el-button @click="showDetailDialog = false">关闭</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup lang="ts">
import { ref, computed, onMounted } from 'vue';
import { api } from '../api';
import { ElMessage } from 'element-plus';
import { TrendCharts, PieChart, Histogram, Warning, CircleCloseFilled, Folder, ArrowRight, Filter, Refresh, Download, DataLine, WarningFilled, Timer } from '@element-plus/icons-vue';
import TrendChart from '../components/TrendChart.vue';
import DonutChart from '../components/DonutChart.vue';

const auditTab = ref('ops');
const dateFilter = ref<any>(null);
const nodeFilter = ref('');
const userFilter = ref('');
const typeFilter = ref('');
const riskFilter = ref('');
const searchQuery = ref('');
const logPage = ref(1);
const logPageSize = ref(10);
const loading = ref(false);
const showDetailDialog = ref(false);
const logDetail = ref<any>(null);
const trendMetric = ref('all');

const statsData = ref<any>({
  today: 0,
  todayTrend: '+0%',
  avgResponseTime: 0,
  responseTrend: '-0%',
  trendDates: [],
  trendToolCalls: [],
  trendApprovals: [],
  trendBlocks: [],
  storage: {
    retentionDays: 180,
    autoArchive: true,
    lastArchive: null,
    usagePercent: 0
  }
});

const logRows = ref<any[]>([]);

const nodes = computed(() => [...new Set(logRows.value.map((l: any) => l.node))]);
const users = computed(() => [...new Set(logRows.value.map((l: any) => l.user))]);
const opTypes = computed(() => [...new Set(logRows.value.map((l: any) => l.type))]);
const riskLevels = computed(() => [...new Set(logRows.value.map((l: any) => l.risk))]);

const securityBlocks = computed(() => logRows.value.filter((l: any) => l.type === '安全拦截'));

const filteredLogs = computed(() => {
  let list = logRows.value;
  if (dateFilter.value && Array.isArray(dateFilter.value) && dateFilter.value.length === 2) {
    const start = new Date(dateFilter.value[0]).getTime();
    const end = new Date(dateFilter.value[1]).getTime() + 24 * 3600 * 1000 - 1;
    list = list.filter((l: any) => {
      const t = new Date(String(l.time).replace('T', ' ')).getTime();
      return Number.isNaN(t) || (t >= start && t <= end);
    });
  }
  if (searchQuery.value) {
    const q = searchQuery.value.toLowerCase();
    list = list.filter((l: any) => l.object.toLowerCase().includes(q) || l.session.toLowerCase().includes(q) || l.type.toLowerCase().includes(q));
  }
  if (typeFilter.value) list = list.filter((l: any) => l.type === typeFilter.value);
  if (riskFilter.value) list = list.filter((l: any) => l.risk === riskFilter.value);
  if (nodeFilter.value) list = list.filter((l: any) => l.node === nodeFilter.value);
  if (userFilter.value) list = list.filter((l: any) => l.user === userFilter.value);
  if (auditTab.value === 'security') list = list.filter((l: any) => l.type === '安全拦截' || l.risk === '高');
  if (auditTab.value === 'policy') list = list.filter((l: any) => l.type === '审批通过' || l.type === '审批驳回');
  if (auditTab.value === 'system') list = list.filter((l: any) => l.type === '配置变更' || l.type === '登录');
  return list;
});

const pagedLogs = computed(() => {
  const start = (logPage.value - 1) * logPageSize.value;
  return filteredLogs.value.slice(start, start + logPageSize.value);
});

const auditStats = computed(() => {
  const all = logRows.value;
  const total = all.length;
  const toolCalls = all.filter((l: any) => l.type === '工具调用').length;
  const approvals = all.filter((l: any) => l.type === '审批通过' || l.type === '审批驳回').length;
  const logins = all.filter((l: any) => l.type === '登录').length;
  const configs = all.filter((l: any) => l.type === '配置变更').length;
  const blocks = all.filter((l: any) => l.type === '安全拦截').length;
  const highRisk = all.filter((l: any) => l.risk === '高').length;
  const midRisk = all.filter((l: any) => l.risk === '中').length;
  const lowRisk = all.filter((l: any) => l.risk === '低').length;
  return {
    total, toolCalls, approvals, logins, configs, blocks, highRisk, midRisk, lowRisk,
    today: statsData.value.today || all.length,
    todayTrend: statsData.value.todayTrend || '+0%',
    avgResponseTime: statsData.value.avgResponseTime || 1.0,
    responseTrend: statsData.value.responseTrend || '-0%'
  };
});

const storageStats = computed(() => statsData.value.storage || {
  retentionDays: 180,
  autoArchive: true,
  lastArchive: null,
  usagePercent: 0
});

const trendChartData = computed(() => {
  const dates = statsData.value.trendDates || [];
  const datasets: { name: string; data: number[]; color: string }[] = [];
  if (trendMetric.value === 'tool') {
    datasets.push({ name: '工具调用', data: statsData.value.trendToolCalls || [], color: '#1677ff' });
  } else if (trendMetric.value === 'approval') {
    datasets.push({ name: '审批操作', data: statsData.value.trendApprovals || [], color: '#20b26b' });
  } else if (trendMetric.value === 'block') {
    datasets.push({ name: '安全拦截', data: statsData.value.trendBlocks || [], color: '#f59e0b' });
  } else {
    datasets.push(
      { name: '工具调用', data: statsData.value.trendToolCalls || [], color: '#1677ff' },
      { name: '审批操作', data: statsData.value.trendApprovals || [], color: '#20b26b' },
      { name: '安全拦截', data: statsData.value.trendBlocks || [], color: '#f59e0b' }
    );
  }
  return { dates, datasets };
});

const hasTrendData = computed(() =>
  (statsData.value.trendToolCalls?.length || 0) > 0 ||
  (statsData.value.trendApprovals?.length || 0) > 0 ||
  (statsData.value.trendBlocks?.length || 0) > 0
);

const typeChartData = computed(() => {
  const s = auditStats.value;
  const total = s.total || 1;
  return [
    { name: '工具调用', value: s.toolCalls, color: '#1677ff' },
    { name: '审批操作', value: s.approvals, color: '#20b26b' },
    { name: '登录登出', value: s.logins, color: '#0e9cc7' },
    { name: '配置变更', value: s.configs, color: '#f59e0b' },
    { name: '安全拦截', value: s.blocks, color: '#f45050' }
  ];
});

function riskBarPct(v: number) { return Math.min(100, (v / 50) * 100); }

// 高危操作在全部日志中的真实占比
const highRiskRate = computed(() => {
  const total = auditStats.value.total;
  return total ? ((auditStats.value.highRisk / total) * 100).toFixed(1) + '%' : '0.0%';
});

function calcTrendPct(series: number[] | undefined): string {
  if (!series || series.length < 2) return '-';
  const prev = series[series.length - 2];
  const last = series[series.length - 1];
  if (!prev) return '-';
  const pct = ((last - prev) / prev) * 100;
  return (pct >= 0 ? '+' : '') + pct.toFixed(1) + '%';
}

function typeTagClass(t: string) {
  if (t === '安全拦截') return 'tag-red';
  if (t === '审批通过' || t === '审批驳回') return 'tag-green';
  if (t === '登录') return 'tag-purple';
  return 'tag-blue';
}

function riskTagClass(r: string) {
  if (r === '高') return 'tag-red';
  if (r === '中') return 'tag-orange';
  if (r === '低') return 'tag-green';
  return 'tag-gray';
}

function showLogDetail(row: any) { logDetail.value = row; showDetailDialog.value = true; }
function resetFilters() {
  nodeFilter.value = '';
  userFilter.value = '';
  typeFilter.value = '';
  riskFilter.value = '';
  searchQuery.value = '';
  logPage.value = 1;
}

async function refreshAudit() {
  loading.value = true;
  try {
    const [r1, r2] = await Promise.all([
      api.audit(),
      api.agentCore.auditStats()
    ]);
    if (r1?.data) logRows.value = r1.data;
    if (r2?.data) {
      const d = r2.data;
      statsData.value = {
        today: d.today || 0,
        todayTrend: d.todayTrend || '+0%',
        avgResponseTime: d.avgResponseTime || 0,
        responseTrend: d.responseTrend || '-0%',
        trendDates: d.trendData?.dates || [],
        trendToolCalls: d.trendData?.toolCalls || [],
        trendApprovals: d.trendData?.approvals || [],
        trendBlocks: d.trendData?.blocks || [],
        storage: d.storage || statsData.value.storage
      };
    }
    ElMessage.success('日志已刷新');
  } catch { ElMessage.error('审计数据加载失败'); }
  finally { loading.value = false; }
}

function exportLogs() {
  const csv = '时间,会话ID,节点,用户,操作类型,操作对象,风险,结果,耗时\n' +
    pagedLogs.value.map((l: any) => `${l.time},${l.session},${l.node},${l.user},${l.type},${l.object},${l.risk},${l.result},${l.cost}`).join('\n');
  const blob = new Blob(['\uFEFF' + csv], { type: 'text/csv;charset=utf-8' });
  const url = URL.createObjectURL(blob);
  const a = document.createElement('a');
  a.href = url;
  a.download = `audit-logs-${Date.now()}.csv`;
  a.click();
  URL.revokeObjectURL(url);
  ElMessage.success('日志已导出');
}

function escapeCsv(v: any): string {
  const s = v == null ? '' : String(v);
  if (/[",\n\r]/.test(s)) return '"' + s.replace(/"/g, '""') + '"';
  return s;
}

function exportAllLogs() {
  const headers = ['时间', '会话ID', '节点', '用户', '操作类型', '操作对象', '风险', '结果', '耗时'];
  const rows = filteredLogs.value.map((l: any) =>
    [l.time, l.session, l.node, l.user, l.type, l.object, l.risk, l.result, l.cost].map(escapeCsv).join(',')
  );
  const csv = '\uFEFF' + headers.join(',') + '\n' + rows.join('\n');
  const blob = new Blob([csv], { type: 'text/csv;charset=utf-8' });
  const url = URL.createObjectURL(blob);
  const a = document.createElement('a');
  const d = new Date();
  a.href = url;
  a.download = `audit-logs-${d.getFullYear()}${String(d.getMonth() + 1).padStart(2, '0')}${String(d.getDate()).padStart(2, '0')}.csv`;
  a.click();
  URL.revokeObjectURL(url);
  ElMessage.success('全部日志已导出');
}

onMounted(async () => {
  loading.value = true;
  try {
    const [r1, r2] = await Promise.all([
      api.audit(),
      api.agentCore.auditStats()
    ]);
    if (r1?.data) logRows.value = r1.data;
    if (r2?.data) {
      const d = r2.data;
      statsData.value = {
        today: d.today || 0,
        todayTrend: d.todayTrend || '+0%',
        avgResponseTime: d.avgResponseTime || 0,
        responseTrend: d.responseTrend || '-0%',
        trendDates: d.trendData?.dates || [],
        trendToolCalls: d.trendData?.toolCalls || [],
        trendApprovals: d.trendData?.approvals || [],
        trendBlocks: d.trendData?.blocks || [],
        storage: d.storage || statsData.value.storage
      };
    }
  } catch { ElMessage.error('审计数据加载失败'); }
  finally { loading.value = false; }
});
</script>

<style scoped lang="scss">
.audit-page {
  width: 100%;
  overflow-x: hidden;
  padding: 16px;
  box-sizing: border-box;
}

.audit-tabs-card {
  margin-bottom: 16px;
  padding: 0;
}

.audit-tabs {
  display: flex;
  gap: 0;
  padding: 4px;
  background: #eef2f7;
  border-radius: 10px;
}

.tab-btn {
  flex: 1;
  padding: 12px 20px;
  border: none;
  background: transparent;
  color: #627d92;
  font-size: 14px;
  font-weight: 500;
  cursor: pointer;
  border-radius: 8px;
  transition: color 0.2s, background-color 0.2s, box-shadow 0.2s;
}

.tab-btn:hover {
  color: #1677ff;
}

.tab-btn.active {
  background: linear-gradient(135deg, #1677ff 0%, #2f86ff 60%, #35a7ff 100%);
  color: #fff;
  font-weight: 600;
  box-shadow: 0 4px 12px rgba(22, 119, 255, 0.3);
}

.audit-main {
  display: flex;
  gap: 16px;
  width: 100%;
  overflow-x: hidden;
}

.audit-main main {
  flex: 1;
  min-width: 0;
}

.audit-sidebar {
  width: 320px;
  flex-shrink: 0;
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.audit-toolbar-card {
  margin-bottom: 16px;
}

.audit-toolbar {
  display: flex;
  flex-wrap: wrap;
  gap: 12px;
  align-items: center;
}

.audit-table-card {
  margin-bottom: 16px;
}

.card-header {
  display: flex;
  align-items: center;
  gap: 8px;

  .count {
    color: #8b9ab4;
    font-size: 13px;
    font-weight: 400;
  }
}

.audit-pagination {
  display: flex;
  justify-content: flex-end;
  padding: 12px 0;
}

.audit-charts {
  display: grid;
  grid-template-columns: repeat(2, 1fr);
  gap: 16px;
}

.chart-card {
  .card-title {
    display: flex;
    align-items: center;
    width: 100%;
  }
}

.type-legend {
  flex: 1;

  .legend-item {
    display: flex;
    align-items: center;
    gap: 8px;
    font-size: 13px;
    color: #627d92;
    margin-bottom: 8px;

    .dot {
      width: 8px;
      height: 8px;
      border-radius: 50%;
    }

    b {
      margin-left: auto;
      color: #102a43;
      font-weight: 600;
    }
  }
}

.stats-grid {
  display: grid;
  grid-template-columns: repeat(2, 1fr);
  gap: 10px;
}

.stat-card {
  position: relative;
  display: flex;
  align-items: flex-start;
  gap: 10px;
  padding: 12px 12px 10px;
  border-radius: 12px;
  border: 1px solid #edf1f7;
  background: #fff;
  overflow: hidden;
  transition: transform 0.2s var(--ease), box-shadow 0.2s var(--ease), border-color 0.2s var(--ease);

  // 顶部语义色渐变细条
  &::before {
    content: '';
    position: absolute;
    top: 0;
    left: 0;
    right: 0;
    height: 3px;
  }

  &:hover {
    transform: translateY(-2px);
    box-shadow: 0 8px 20px rgba(30, 55, 90, 0.1);
  }

  // 语义色变体：淡底渐变 + 描边 + 细条 + 图标泡 + 数字
  &.blue   { --sc: #1677ff; --sc-rgb: 22, 119, 255; }
  &.red    { --sc: #f45050; --sc-rgb: 244, 80, 80; }
  &.orange { --sc: #d98400; --sc-rgb: 217, 132, 0; }
  &.cyan   { --sc: #0e9cc7; --sc-rgb: 14, 156, 199; }

  background: linear-gradient(180deg, rgba(var(--sc-rgb), 0.07), #fff 55%);
  border-color: rgba(var(--sc-rgb), 0.16);
  &::before { background: linear-gradient(90deg, var(--sc), rgba(var(--sc-rgb), 0.45)); }
  .stat-icon { background: rgba(var(--sc-rgb), 0.12); color: var(--sc); }
  .stat-value { color: var(--sc); }
}

.stat-icon {
  width: 34px;
  height: 34px;
  border-radius: 10px;
  display: grid;
  place-items: center;
  font-size: 17px;
  flex-shrink: 0;
}

.stat-body {
  flex: 1;
  min-width: 0;
}

.stat-label {
  font-size: 12px;
  color: #627d92;
  margin-bottom: 4px;
}

.stat-value {
  font-size: 26px;
  font-weight: 700;
  line-height: 1.1;
  letter-spacing: -0.01em;
  font-variant-numeric: tabular-nums;

  .unit {
    font-size: 13px;
    font-weight: 600;
    margin-left: 2px;
    opacity: 0.7;
  }
}

.stat-trend {
  font-size: 12px;
  color: #158a54;
  margin-top: 4px;

  &.negative {
    color: #d44545;
  }
}

@media (prefers-reduced-motion: reduce) {
  .stat-card {
    transition: none;
    &:hover {
      transform: none;
    }
  }
}

.risk-dist-card {
  padding: 12px;
}

.risk-row {
  display: flex;
  align-items: center;
  gap: 12px;
  margin-bottom: 12px;

  &:last-child {
    margin-bottom: 0;
  }
}

.risk-label {
  width: 40px;
  font-size: 13px;
  color: #8b9ab4;
}

.risk-bar {
  flex: 1;
  height: 8px;
  background: #f0f0f0;
  border-radius: 4px;
  overflow: hidden;

  span {
    display: block;
    height: 100%;
    border-radius: 4px;
    transition: width 0.3s;
  }
}

.risk-row.high .risk-bar span { background: #f45050; }
.risk-row.medium .risk-bar span { background: #d98400; }
.risk-row.low .risk-bar span { background: #20b26b; }

.risk-value {
  width: 32px;
  font-size: 13px;
  color: #1d2129;
  text-align: right;
}

.alert-list-card {
  padding: 12px;
}

.alert-item {
  display: flex;
  justify-content: space-between;
  align-items: flex-start;
  padding: 12px 0;
  border-bottom: 1px solid #edf1f7;

  &:last-child {
    border-bottom: none;
  }
}

.alert-content {
  flex: 1;
  font-size: 13px;
  color: #1f2e48;
}

.alert-node {
  font-size: 11px;
  color: #627d92;
  margin-top: 4px;
}

.alert-time {
  font-size: 11px;
  color: #627d92;
  white-space: nowrap;
}

.storage-card {
  padding: 12px;
}

.storage-row {
  display: flex;
  justify-content: space-between;
  align-items: center;
  padding: 8px 0;
}

.storage-label {
  font-size: 13px;
  color: #627d92;
}

.storage-value {
  font-size: 13px;
  color: #0f1f3d;

  &.success { color: #20b26b; }
  &.warning { color: #d98400; }
}

.storage-actions {
  display: flex;
  gap: 8px;
  margin-top: 12px;
}

.type-tag, .risk-tag, .result-tag {
  display: inline-block;
  padding: 2px 8px;
  border-radius: 4px;
  font-size: 12px;
  font-weight: 500;
}

.tag-blue { background: #eaf2ff; color: #1677ff; }
.tag-green { background: #e7f8ef; color: #20b26b; }
.tag-purple { background: #e0f2fe; color: #0e9cc7; }
.tag-orange { background: #fff6e6; color: #d98400; }
.tag-red { background: #ffecec; color: #f45050; }
.tag-gray { background: #eef2f7; color: #627d92; }

.result-tag.success { background: #e7f8ef; color: #20b26b; }
.result-tag.fail { background: #ffecec; color: #f45050; }

@media (max-width: 1200px) {
  .audit-main {
    flex-direction: column;
  }

  .audit-sidebar {
    width: 100%;
    flex-direction: row;
    flex-wrap: wrap;
  }

  .audit-sidebar > .el-card {
    flex: 1;
    min-width: 280px;
  }

  .audit-charts {
    grid-template-columns: 1fr;
  }
}
</style>