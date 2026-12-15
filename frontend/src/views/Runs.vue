﻿<template>
  <div class="runs-container">
    <!-- 顶部标签和工具栏 -->
    <div class="runs-header">
      <div class="runs-tabs">
        <button :class="['tab-btn', mainTab==='tasks'?'active':'']" @click="mainTab='tasks'">任务管理</button>
        <button :class="['tab-btn', mainTab==='sessions'?'active':'']" @click="mainTab='sessions'">会话管理</button>
      </div>
      <div class="runs-toolbar">
        <el-date-picker v-model="dateRange" type="daterange" start-placeholder="开始日期" end-placeholder="结束日期" size="default" style="width:240px"/>
        <el-select v-model="statusFilter" style="width:140px" clearable placeholder="全部状态">
          <el-option label="全部状态" value=""/>
          <el-option label="进行中" value="进行中"/>
          <el-option label="已完成" value="已完成"/>
          <el-option label="等待审批" value="等待审批"/>
          <el-option label="失败" value="失败"/>
        </el-select>
        <el-input v-model="taskSearch" placeholder="搜索任务名称 / 会话ID / 节点IP" style="width:280px" clearable/>
        <el-button type="primary" :loading="refreshLoading" @click="refreshRuns"><el-icon><Refresh /></el-icon>刷新</el-button>
      </div>
    </div>

    <!-- KPI 卡片 -->
    <div class="runs-kpi-grid" v-loading="loadingList">
      <div class="runs-kpi-card">
        <div class="kpi-info">
          <div class="kpi-label">全部任务</div>
          <div class="kpi-value">{{ kpi.total }}</div>
          <div class="kpi-delta">会话数 {{ kpi.totalSessions }}</div>
        </div>
        <div class="kpi-icon primary"><el-icon><Document /></el-icon></div>
      </div>
      <div class="runs-kpi-card">
        <div class="kpi-info">
          <div class="kpi-label">进行中</div>
          <div class="kpi-value" style="color:#1677ff">{{ kpi.running }}</div>
          <div class="kpi-delta">运行率 {{ kpi.runningRate }}%</div>
        </div>
        <div class="kpi-icon success"><el-icon><Loading /></el-icon></div>
      </div>
      <div class="runs-kpi-card">
        <div class="kpi-info">
          <div class="kpi-label">等待审批</div>
          <div class="kpi-value" style="color:#f59e0b">{{ kpi.pending }}</div>
          <div class="kpi-delta">待处理 {{ kpi.pending }} 项</div>
        </div>
        <div class="kpi-icon warning"><el-icon><Timer /></el-icon></div>
      </div>
      <div class="runs-kpi-card">
        <div class="kpi-info">
          <div class="kpi-label">已完成</div>
          <div class="kpi-value" style="color:#20b26b">{{ kpi.done }}</div>
          <div class="kpi-delta">完成率 {{ kpi.doneRate }}%</div>
        </div>
        <div class="kpi-icon danger"><el-icon><CircleCheck /></el-icon></div>
      </div>
    </div>

    <!-- 主内容区域 -->
    <div class="runs-main">
      <div class="runs-content">
        <!-- 任务列表和详情 -->
        <div class="runs-split">
          <!-- 任务列表 -->
          <div class="runs-list-panel">
            <div class="runs-list-header">
              <span class="panel-title">{{ mainTab==='tasks'?'任务列表':'会话列表' }} ({{ filteredTasks.length }})</span>
              <div class="batch-actions">
                <el-button link size="small" @click="selectAllTasks">
                  {{ selectedTasks.size === paginatedTasks.length ? '取消全选' : '全选' }}
                </el-button>
                <el-button link size="small" type="danger" @click="batchCancel" :disabled="selectedTasks.size === 0">批量终止</el-button>
                <el-button link size="small" @click="batchExport" :disabled="selectedTasks.size === 0">批量导出</el-button>
              </div>
            </div>
            <div class="runs-list" v-loading="loadingList">
              <div v-for="(t,i) in paginatedTasks" :key="t.id" :class="['run-list-item', selectedTask?.id===t.id?'active':'']">
                <div class="item-check">
                  <el-checkbox :model-value="selectedTasks.has(t.id)" @click.stop @change="toggleTaskSelection(t.id)" />
                </div>
                <div class="item-body" @click="selectTask(t)">
                  <div class="item-title">
                    <span>{{ t.title }}</span>
                    <span class="item-time">{{ t.time }}</span>
                  </div>
                  <div class="item-meta">
                    <span :class="['status-tag', statusClass(t.status)]">{{ t.status }}</span>
                    <span>{{ t.node }}</span>
                  </div>
                </div>
              </div>
              <div v-if="paginatedTasks.length===0" class="empty-state">
                <el-icon class="empty-icon"><DocumentDelete /></el-icon>
                <span class="empty-text">暂无数据</span>
              </div>
            </div>
            <!-- 分页 -->
            <div class="runs-list-footer" v-if="totalPages > 1">
              <el-pagination
                v-model:current-page="currentPage"
                :page-size="pageSize"
                :total="filteredTasks.length"
                layout="prev, pager, next"
                size="small"
                background
              />
            </div>
          </div>

          <!-- 任务详情 -->
          <div class="runs-detail-panel" v-if="selectedTask" v-loading="loadingDetail">
            <div class="runs-detail-header">
              <div class="runs-detail-title">
                <span class="title-text">{{ selectedTask.title }}</span>
                <span :class="['status-tag', statusClass(selectedTask.status)]">{{ selectedTask.status }}</span>
              </div>
              <div class="runs-detail-actions">
                <el-button v-if="mainTab==='tasks' && selectedTask.status==='进行中'" type="danger" plain @click="cancelTask">终止任务</el-button>
                <el-button @click="exportReport">导出报告</el-button>
                <el-dropdown>
                  <el-button type="primary" plain>
                    <el-icon><MoreFilled /></el-icon>更多
                  </el-button>
                  <template #dropdown>
                    <el-dropdown-menu>
                      <el-dropdown-item v-if="mainTab==='tasks' && selectedTask.status==='失败'" @click="retryTask"><el-icon><RefreshRight /></el-icon>重试任务</el-dropdown-item>
                      <el-dropdown-item @click="showTimeline">查看时间线</el-dropdown-item>
                    </el-dropdown-menu>
                  </template>
                </el-dropdown>
              </div>
            </div>
            <div class="runs-detail-meta">
              {{ mainTab==='tasks'?'任务ID' :'会话ID'}}：{{ mainTab==='tasks' ? selectedTask.id : selectedTask.session }}　　节点：{{ selectedTask.node || '-' }}　　创建时间：{{ selectedTask.time || '-' }}
            </div>

            <!-- 子标签 -->
            <div class="runs-sub-tabs">
              <button v-for="st in visibleSubTabs" :key="st.key" :class="['sub-tab', activeSubTab===st.key?'active':'']" @click="activeSubTab=st.key">{{ st.label }}</button>
            </div>

            <div class="runs-detail-content">
              <!-- 任务概览 -->
              <template v-if="activeSubTab==='overview'">
                <div class="info-box">
                  <div class="box-title"><el-icon><User /></el-icon> 用户诉求</div>
                  <div class="box-content">{{ taskDetailData?.goal || selectedTask?.goal || selectedTask?.desc || '-' }}</div>
                </div>
                <div class="info-box">
                  <div class="box-title"><el-icon><Clock /></el-icon> 任务状态</div>
                  <el-steps :active="stepProgress" align-center style="margin-top:16px">
                    <el-step title="意图识别" :description="stepDescriptions[0]"/>
                    <el-step title="任务拆解" :description="stepDescriptions[1]"/>
                    <el-step title="工具选择" :description="stepDescriptions[2]"/>
                    <el-step title="安全校验" :description="stepDescriptions[3]"/>
                    <el-step title="执行中" :description="stepDescriptions[4]"/>
                    <el-step title="总结生成" :description="stepDescriptions[5]"/>
                  </el-steps>
                </div>
                <div style="display:grid;grid-template-columns:repeat(2,1fr);gap:16px">
                  <div class="info-box">
                    <div class="box-title"><el-icon style="color:#1677ff"><InfoFilled /></el-icon>任务信息</div>
                    <div class="detail-row"><span class="detail-label">任务类型</span><span class="detail-value">{{ taskDetailData?.risk?.includes('高')?'变更操作':'诊断分析' }}</span></div>
                    <div class="detail-row"><span class="detail-label">优先级</span><span class="detail-value">{{ taskDetailData?.priority || selectedTask?.priority || '-' }}</span></div>
                    <div class="detail-row"><span class="detail-label">风险等级</span><span class="detail-value" :class="riskClass(taskDetailData?.risk || selectedTask?.risk)">{{ taskDetailData?.risk || selectedTask?.risk || '-' }}</span></div>
                    <div class="detail-row"><span class="detail-label">执行账户</span><span class="detail-value">{{ taskDetailData?.account || selectedTask?.account || '-' }}</span></div>
                  </div>
                  <div class="info-box">
                    <div class="box-title"><el-icon style="color:#1677ff"><DataAnalysis /></el-icon>执行概要</div>
                    <div class="detail-row"><span class="detail-label">计划步骤</span><span class="detail-value">{{ taskDetailData?.steps || selectedTask?.steps || 0 }}</span></div>
                    <div class="detail-row"><span class="detail-label">已完成步骤</span><span class="detail-value">{{ taskDetailData?.done || selectedTask?.done || 0 }}</span></div>
                    <div class="detail-row"><span class="detail-label">执行节点</span><span class="detail-value">{{ taskDetailData?.node || selectedTask?.node || '-' }}</span></div>
                  </div>
                </div>
              </template>

              <!-- 执行步骤 -->
              <template v-if="activeSubTab==='steps'">
                <div class="execution-steps">
                  <div v-for="(s,si) in taskSteps" :key="si" :class="['step-item', s.done?'done':'pending']">
                    <span :class="['step-dot', s.done?'done':'pending']">
                      <el-icon v-if="s.done"><Check /></el-icon>
                    </span>
                    <div class="step-content">
                      <div class="step-title">{{ s.title }}</div>
                      <div class="step-cmd" v-if="s.command">{{ s.command }}</div>
                      <div class="step-status">{{ s.done?'已完成 '+s.time:'待执行' }}</div>
                    </div>
                  </div>
                  <div v-if="taskSteps.length===0" class="empty-state">
                    <el-icon class="empty-icon"><Clock /></el-icon>
                    <span class="empty-text">暂无执行步骤</span>
                  </div>
                </div>
              </template>

              <!-- 工具调用 -->
              <template v-if="activeSubTab==='invocations'">
                <el-table :data="taskInvocations" stripe>
                  <el-table-column prop="tool" label="工具" width="180"/>
                  <el-table-column prop="command" label="命令"/>
                  <el-table-column prop="risk" label="风险" width="80">
                    <template #default="scope"><span class="status-tag tag-green">{{ scope.row.risk || '低' }}</span></template>
                  </el-table-column>
                  <el-table-column prop="result" label="结果" width="80">
                    <template #default="scope"><span class="status-tag tag-green">{{ scope.row.result || '成功' }}</span></template>
                  </el-table-column>
                  <el-table-column prop="duration" label="耗时" width="80"/>
                </el-table>
              </template>

              <!-- 审批记录 -->
              <template v-if="activeSubTab==='approval'">
                <div v-if="pendingApprovals.length===0" class="empty-state">
                  <el-icon class="empty-icon"><CircleCheck /></el-icon>
                  <span class="empty-text">该任务无需审批</span>
                </div>
                <div v-for="a in pendingApprovals" :key="a.id" class="info-box">
                  <div class="box-title">审批单 #{{ a.id }}</div>
                  <div class="detail-row"><span class="detail-label">类型</span><span class="detail-value">{{ a.type || a.title || '-' }}</span></div>
                  <div class="detail-row"><span class="detail-label">风险</span><span :class="['status-tag', riskClass(a.risk)]">{{ a.risk || a.risk_level || '-' }}</span></div>
                  <div class="detail-row"><span class="detail-label">影响</span><span class="detail-value">{{ a.impact || '-' }}</span></div>
                  <div class="detail-row"><span class="detail-label">状态</span><span :class="['status-tag', a.status==='待审批'?'tag-orange':'tag-green']">{{ a.status || '-' }}</span></div>
                  <div class="detail-row" v-if="a.requester_display || a.requester_name"><span class="detail-label">申请人</span><span class="detail-value">{{ a.requester_display || a.requester_name }}</span></div>
                  <div class="detail-row" v-if="a.comment"><span class="detail-label">审批意见</span><span class="detail-value">{{ a.comment }}</span></div>
                </div>
              </template>

              <!-- 日志与输出 -->
              <template v-if="activeSubTab==='logs'">
                <div class="log-display">
                  <div v-for="(log, idx) in taskLogs" :key="idx" class="log-line" :class="log.includes('SUCCESS')?'success':log.includes('ERROR')?'error':log.includes('WARN')?'warning':'info'">
                    {{ log }}
                  </div>
                  <div v-if="taskLogs.length===0" class="empty-state" style="background:transparent;color:#8398aa;">
                    <el-icon class="empty-icon"><Document /></el-icon>
                    <span class="empty-text">暂无日志</span>
                  </div>
                </div>
              </template>

              <!-- 关联会话 -->
              <template v-if="activeSubTab==='session'">
                <div class="info-box">
                  <div class="box-title">关联会话详情</div>
                  <div class="detail-row"><span class="detail-label">会话ID</span><span class="detail-value">{{ selectedTask.session }}</span></div>
                  <div class="detail-row"><span class="detail-label">节点</span><span class="detail-value">{{ selectedTask.node }}</span></div>
                  <div class="detail-row"><span class="detail-label">状态</span><span :class="['status-tag', statusClass(selectedTask.status)]">{{ selectedTask.status }}</span></div>
                </div>
                <el-button type="primary" @click="$router.push('/chat')">前往对话工作台<el-icon style="margin-left:4px"><ArrowRight /></el-icon></el-button>
              </template>
            </div>
          </div>

          <!-- 空状态 -->
          <div class="runs-detail-panel" v-else>
            <div class="empty-state" style="height:500px">
              <el-icon class="empty-icon"><Document /></el-icon>
              <span class="empty-text">选择一个任务查看详情</span>
            </div>
          </div>
        </div>
      </div>

      <!-- 右侧边栏 -->
      <aside class="runs-sidebar">
        <div class="sidebar-card" v-loading="loadingList">
          <div class="sidebar-title"><el-icon style="margin-right:6px;color:#1677ff"><PieChart /></el-icon>任务状态分布</div>
          <div class="donut-chart-wrapper">
            <DonutChart :data="taskDonutData" :centerText="String(kpi.total)" centerSub="总任务" style="width:120px;height:120px;flex-shrink:0"/>
            <div class="donut-legend">
              <div class="legend-item"><span class="legend-dot primary"></span><span class="legend-label">进行中</span><span class="legend-value">{{ kpi.running }} ({{ kpi.runningRate }}%)</span></div>
              <div class="legend-item"><span class="legend-dot warning"></span><span class="legend-label">等待审批</span><span class="legend-value">{{ kpi.pending }} ({{ kpi.pendingRate }}%)</span></div>
              <div class="legend-item"><span class="legend-dot success"></span><span class="legend-label">已完成</span><span class="legend-value">{{ kpi.done }} ({{ kpi.doneRate }}%)</span></div>
              <div class="legend-item"><span class="legend-dot danger"></span><span class="legend-label">失败/终止</span><span class="legend-value">{{ kpi.failed }} ({{ kpi.failedRate }}%)</span></div>
            </div>
          </div>
        </div>

        <div class="sidebar-card" v-loading="loadingList">
          <div class="sidebar-title">
            <span style="display:inline-flex;align-items:center"><el-icon style="margin-right:6px;color:#1677ff"><Timer /></el-icon>最近任务活动</span>
            <el-button link type="primary" @click="$router.push('/audit')">查看全部<el-icon style="margin-left:2px"><ArrowRight /></el-icon></el-button>
          </div>
          <div class="activity-list">
            <div v-for="t in activeRows.slice(0,5)" :key="t.id" class="activity-item" @click="selectTask(t)">
              <div class="activity-info">
                <div class="activity-title">{{ t.title }}</div>
                <div class="activity-meta">{{ t.node }}</div>
              </div>
              <span :class="['status-tag', statusClass(t.status)]">{{ t.status }}</span>
            </div>
          </div>
        </div>

        <div class="sidebar-card">
          <div class="sidebar-title">快捷操作</div>
          <div class="quick-actions-grid">
            <div class="quick-action-item" @click="$router.push('/chat')">
              <el-icon class="quick-action-icon" style="color:#1677ff"><Plus /></el-icon>
              <span class="quick-action-label">新建任务</span>
            </div>
            <div class="quick-action-item" @click="refreshRuns">
              <el-icon class="quick-action-icon" style="color:#20b26b"><Refresh /></el-icon>
              <span class="quick-action-label">刷新数据</span>
            </div>
            <div class="quick-action-item" @click="$router.push('/approvals')">
              <el-icon class="quick-action-icon" style="color:#f59e0b"><Timer /></el-icon>
              <span class="quick-action-label">待审批项</span>
            </div>
            <div class="quick-action-item" @click="$router.push('/audit')">
              <el-icon class="quick-action-icon" style="color:#0e9cc7"><Notebook /></el-icon>
              <span class="quick-action-label">审计日志</span>
            </div>
          </div>
        </div>
      </aside>
    </div>
  <!-- 时间线弹窗 -->
    <el-dialog v-model="timelineVisible" title="任务执行时间线" width="600px">
      <div class="timeline-wrapper">
        <div v-for="(s, si) in taskSteps" :key="si" :class="['timeline-item', s.done ? 'done' : 'pending']">
          <span :class="['timeline-dot', s.done ? 'done' : 'pending']">
            <el-icon v-if="s.done"><Check /></el-icon>
          </span>
          <div class="timeline-content">
            <div class="timeline-title">{{ s.title }}</div>
            <div class="timeline-cmd" v-if="s.command">{{ s.command }}</div>
            <div class="timeline-status">{{ s.done ? '已完成 ' + (s.time || '') : '待执行' }}</div>
          </div>
        </div>
        <div v-if="taskSteps.length === 0" class="empty-state">
          <el-icon class="empty-icon"><Clock /></el-icon>
          <span class="empty-text">暂无步骤数据</span>
        </div>
      </div>
    </el-dialog>
  </div>
</template>

<script setup lang="ts">
import { ref, computed, onMounted, watch } from 'vue';
import { PieChart, Timer, VideoPause, Download, RefreshRight, InfoFilled, DataAnalysis, ArrowRight } from '@element-plus/icons-vue';
import { api } from '../api';
import { ElMessage, ElMessageBox } from 'element-plus';
import DonutChart from '../components/DonutChart.vue';
import './Runs.scss';

const mainTab = ref('tasks');
const dateRange = ref<any>(null);
const statusFilter = ref('');
const taskSearch = ref('');
const activeSubTab = ref('overview');
const selectedTask = ref<any>(null);
const loadingList = ref(false);
const loadingDetail = ref(false);
const refreshLoading = ref(false);

const taskRows = ref<any[]>([]);
const sessionRows = ref<any[]>([]);
const pendingApprovals = ref<any[]>([]);
const currentPage = ref(1);
const pageSize = ref(10);
const selectedTasks = ref<Set<string>>(new Set());

// 任务详情数据（从 API 加载）
const taskDetailData = ref<any>(null);
const taskSteps = ref<any[]>([]);
const taskInvocations = ref<any[]>([]);
const taskLogs = ref<any[]>([]);

/* ─── 数据映射：将后端原始字段转为 UI 统一字段 ─── */
function mapRunItem(item: any) {
  const rawInput = item.raw_input || '';
  return {
    id: item.id || item.runId,
    session: String(item.session_id || item.id || ''),
    title: rawInput ? rawInput.slice(0, 30) : (item.title || '任务'),
    status: statusText(item.status),
    statusRaw: item.status,
    time: fmtTs(item.started_at || item.created_at || ''),
    timeTs: item.started_at || item.created_at || '',
    node: item.host || item.node_name || '-',
    desc: rawInput.slice(0, 60) || '',
    runId: item.id,
    priority: item.priority || '-',
    risk: item.risk_level || item.risk || '-',
    goal: rawInput || '',
    steps: item.total_steps ?? item.steps ?? 0,
    done: item.completed_steps ?? item.done ?? 0,
    account: item.executor || item.executed_by || '-',
  };
}
function mapSessionItem(item: any) {
  return {
    id: item.id,
    session: String(item.id || ''),
    title: item.title || '会话',
    status: item.status || '已创建',
    time: fmtTs(item.updated_at || item.created_at || ''),
    timeTs: item.updated_at || item.created_at || '',
    node: item.node_name || '-',
    desc: item.summary || '',
    runId: item.last_run_id || item.runId,
  };
}
function fmtTs(ts: any): string {
  if (!ts) return '-';
  const d = new Date(ts);
  if (isNaN(d.getTime())) return String(ts).slice(0, 19);
  return d.toLocaleString('zh-CN', { hour12: false });
}
function statusText(s: string): string {
  const map: Record<string, string> = {
    CREATED: '已创建', INPUT_CHECKING: '输入检查', COLLECTING_CONTEXT: '收集上下文',
    PLANNING: '规划中', SAFETY_CHECKING: '安全检查', WAITING_APPROVAL: '等待审批',
    APPROVED: '已批准', EXECUTING: '进行中', VERIFYING: '验证中',
    RUNNING: '进行中', SUCCESS: '已完成', BLOCKED: '失败',
    FAILED: '失败', CANCELLED: '已取消', TIMEOUT: '超时',
  };
  return map[s] || s || '未知';
}

/* ─── 根据当前 tab 切换数据源 ─── */
const activeRows = computed(() => mainTab.value === 'sessions' ? sessionRows.value : taskRows.value);

const filteredTasks = computed(() => {
  let list = activeRows.value;
  if (statusFilter.value) list = list.filter(t => t.status === statusFilter.value);
  if (taskSearch.value) {
    const q = taskSearch.value.toLowerCase();
    list = list.filter(t => t.title.toLowerCase().includes(q) || t.session.toLowerCase().includes(q) || t.node.toLowerCase().includes(q));
  }
  if (dateRange.value && dateRange.value.length === 2) {
    const [start, end] = dateRange.value as Date[];
    const startTs = new Date(start).getTime();
    const endTs = new Date(end).getTime() + 24 * 3600 * 1000 - 1;
    list = list.filter(t => {
      const ts = t.timeTs ? new Date(t.timeTs).getTime() : new Date(t.time).getTime();
      return !isNaN(ts) && ts >= startTs && ts <= endTs;
    });
  }
  return list;
});

/* ─── 步骤进度：根据原始状态码计算 el-steps active 值 ─── */
const stepProgress = computed(() => {
  const raw = selectedTask.value?.statusRaw || selectedTask.value?.status || '';
  // 步骤条：0意图识别 1任务拆解 2工具选择 3安全校验 4执行中 5总结生成
  const stepMap: Record<string, number> = {
    CREATED: 0, INPUT_CHECKING: 0, COLLECTING_CONTEXT: 0,
    PLANNING: 2, SAFETY_CHECKING: 3, WAITING_APPROVAL: 3,
    APPROVED: 3, EXECUTING: 4, VERIFYING: 5,
    RUNNING: 4, SUCCESS: 6, FAILED: 4, BLOCKED: 3, CANCELLED: 0, TIMEOUT: 0,
  };
  return stepMap[raw] ?? 3;
});
const stepDescriptions = computed(() => {
  const p = stepProgress.value;
  const raw = selectedTask.value?.statusRaw || '';
  const descs = ['待执行', '待执行', '待执行', '待执行', '待执行', '待执行'];
  for (let i = 0; i < 6; i++) {
    if (i < p) descs[i] = '完成';
    else if (i === p) descs[i] = (raw === 'FAILED' || raw === 'BLOCKED') ? '失败' : '进行中';
    else descs[i] = '待执行';
  }
  return descs;
});

const subTabs = [
  { key: 'overview', label: '任务概览', forTask: true, forSession: true },
  { key: 'steps', label: '执行步骤', forTask: true, forSession: false },
  { key: 'invocations', label: '工具调用', forTask: true, forSession: false },
  { key: 'approval', label: '审批记录', forTask: true, forSession: false },
  { key: 'logs', label: '日志与输出', forTask: true, forSession: false },
  { key: 'session', label: '关联会话', forTask: true, forSession: true }
];
const visibleSubTabs = computed(() => {
  const isTask = mainTab.value === 'tasks';
  return subTabs.filter(st => isTask ? st.forTask : st.forSession);
});

const paginatedTasks = computed(() => {
  const list = filteredTasks.value;
  const start = (currentPage.value - 1) * pageSize.value;
  return list.slice(start, start + pageSize.value);
});

const totalPages = computed(() => Math.ceil(filteredTasks.value.length / pageSize.value));

function toggleTaskSelection(session: string) {
  const s = selectedTasks.value;
  if (s.has(session)) s.delete(session); else s.add(session);
  selectedTasks.value = new Set(s); // 触发响应式更新
}

function selectAllTasks() {
  if (selectedTasks.value.size === paginatedTasks.value.length) {
    selectedTasks.value = new Set();
  } else {
    selectedTasks.value = new Set(paginatedTasks.value.map(t => t.id));
  }
}

async function batchCancel() {
  if (selectedTasks.value.size === 0) { ElMessage.warning('请选择任务'); return; }
  try {
    await ElMessageBox.confirm(`确认终止 ${selectedTasks.value.size} 个任务？`, '批量终止', { type: 'warning' });
  } catch { return; }
  let successCount = 0;
  let failCount = 0;
  const failedIds: string[] = [];
  for (const tid of selectedTasks.value) {
    try {
      const t = taskRows.value.find(r => r.id === tid);
      if (t) await api.cancel(t.runId || t.id);
      successCount++;
    } catch { failCount++; failedIds.push(tid); }
  }
  // 仅成功项更新本地状态；失败项保留原状态并继续选中，便于重试
  const successIds = new Set<string>([...selectedTasks.value].filter(id => !failedIds.includes(id)));
  taskRows.value = taskRows.value.map(t => {
    if (successIds.has(t.id)) return { ...t, status: '已取消', statusRaw: 'CANCELLED' };
    return t;
  });
  selectedTasks.value = new Set(failedIds);
  ElMessage.success(`成功 ${successCount} 条，失败 ${failCount} 条`);
}

function batchExport() {
  if (selectedTasks.value.size === 0) { ElMessage.warning('请选择任务'); return; }
  const selected = taskRows.value.filter(t => selectedTasks.value.has(t.id));
  const report = selected.map(t =>
    `# ${t.title}\n会话ID: ${t.session}\n节点: ${t.node}\n状态: ${t.status}\n时间: ${t.time}\n`
  ).join('\n---\n\n');
  const blob = new Blob([report], { type: 'text/markdown' });
  const url = URL.createObjectURL(blob);
  const a = document.createElement('a');
  a.href = url; a.download = `tasks-batch-export.md`; a.click();
  URL.revokeObjectURL(url);
  ElMessage.success(`已导出 ${selected.length} 个任务报告`);
}

const kpi = computed(() => {
  // 全部任务始终基于 taskRows，不随 tab 切换
  const all = taskRows.value;
  const total = all.length;
  const running = all.filter(t => t.status === '进行中' || t.status === '输入检查' || t.status === '收集上下文' || t.status === '规划中' || t.status === '安全检查' || t.status === '验证中').length;
  const pending = all.filter(t => t.status === '等待审批').length;
  const done = all.filter(t => t.status === '已完成').length;
  const failed = all.filter(t => t.status === '失败' || t.status === '已取消' || t.status === '超时').length;
  const totalSessions = sessionRows.value.length;
  return {
    total, running, pending, done, failed, totalSessions,
    runningRate: total > 0 ? Math.round((running / total) * 1000) / 10 : 0,
    pendingRate: total > 0 ? Math.round((pending / total) * 1000) / 10 : 0,
    doneRate: total > 0 ? Math.round((done / total) * 1000) / 10 : 0,
    failedRate: total > 0 ? Math.round((failed / total) * 1000) / 10 : 0
  };
});

const taskDonutData = computed(() => [
  { name: '进行中', value: kpi.value.running, color: '#1677ff' },
  { name: '等待审批', value: kpi.value.pending, color: '#f59e0b' },
  { name: '已完成', value: kpi.value.done, color: '#20b26b' },
  { name: '失败/终止', value: kpi.value.failed, color: '#f45050' }
]);

function statusClass(s: string) {
  if (s === '已完成' || s === 'SUCCESS' || s === '已批准') return 'tag-green';
  if (s === '失败' || s === 'FAILED' || s === 'BLOCKED' || s === '已取消' || s === '超时') return 'tag-red';
  if (s === '等待审批' || s === 'WAITING_APPROVAL') return 'tag-orange';
  return 'tag-blue';
}

function riskClass(r: string) {
  if (!r) return '';
  if (r.includes('高') || r.includes('严重')) return 'risk-high';
  if (r.includes('中') || r.includes('警告')) return 'risk-mid';
  return 'risk-low';
}

async function selectTask(t: any) {
  selectedTask.value = t;
  activeSubTab.value = 'overview';

  // 重置详情数据
  taskDetailData.value = t;
  taskSteps.value = [];
  taskInvocations.value = [];
  taskLogs.value = [];

  // 加载任务详情 — 使用 runId/id 而非 session
  const runId = t.id || t.runId;
  if (!runId) return;

  loadingDetail.value = true;
  try {
    const [detailRes, stepsRes, invocationsRes, logsRes]: any[] = await Promise.allSettled([
      api.agentCore.runDetail(runId),
      api.agentCore.runSteps(runId),
      api.agentCore.runInvocations(runId),
      api.agentCore.runLogs(runId),
    ]);
    // 注意：axios 拦截器已做 r=>r.data 解包，所以 value 就是裸数据，不需要 .data
    if (detailRes.status === 'fulfilled' && detailRes.value) {
      taskDetailData.value = { ...t, ...detailRes.value };
    }
    if (stepsRes.status === 'fulfilled') {
      const steps = stepsRes.value; // 已解包，直接是数组
      taskSteps.value = Array.isArray(steps) ? steps.map((s: any) => ({
        title: s.title || s.label || s.step_name || s.name,
        command: s.command || s.cmd || '',
        done: s.done || s.status === 'completed' || s.status === 'SUCCESS',
        time: fmtTs(s.completed_at || s.time),
      })) : [];
    }
    if (invocationsRes.status === 'fulfilled') {
      const invs = invocationsRes.value; // 已解包，直接是数组
      taskInvocations.value = Array.isArray(invs) ? invs.map((inv: any) => ({
        tool: inv.tool || inv.tool_name || '-',
        command: inv.command || inv.cmd || '-',
        risk: inv.risk || inv.risk_level || '低',
        result: inv.result || inv.status || '成功',
        duration: inv.duration || inv.elapsed || '-',
      })) : [];
    }
    if (logsRes.status === 'fulfilled') {
      const logsData = logsRes.value; // 已解包
      taskLogs.value = Array.isArray(logsData?.logs) ? logsData.logs
        : Array.isArray(logsData) ? logsData
        : [];
    }
  } catch (e) {
    console.warn('加载任务详情失败:', e);
  }
  finally { loadingDetail.value = false; }

  // 加载该任务关联的审批记录（按 runId 过滤，避免显示其他任务的审批单）
  try {
    const approvalRes: any = await api.approvals(undefined, runId);
    pendingApprovals.value = Array.isArray(approvalRes?.data) ? approvalRes.data
      : Array.isArray(approvalRes) ? approvalRes : [];
  } catch { /* keep empty */ }
}

async function cancelTask() {
  if (!selectedTask.value) return;
  const id = selectedTask.value.id || selectedTask.value.runId;
  const prev = { status: selectedTask.value.status, statusRaw: selectedTask.value.statusRaw };
  try { await api.cancel(id); }
  catch {
    selectedTask.value.status = prev.status;
    selectedTask.value.statusRaw = prev.statusRaw;
    ElMessage.error('取消失败');
    return;
  }
  selectedTask.value.status = '已取消';
  selectedTask.value.statusRaw = 'CANCELLED';
  ElMessage.success('任务已终止');
}

async function retryTask() {
  if (!selectedTask.value) return;
  const id = selectedTask.value.id || selectedTask.value.runId;
  const prev = { status: selectedTask.value.status, statusRaw: selectedTask.value.statusRaw, done: selectedTask.value.done };
  try { await api.retry(id); }
  catch {
    selectedTask.value.status = prev.status;
    selectedTask.value.statusRaw = prev.statusRaw;
    selectedTask.value.done = prev.done;
    ElMessage.error('重试失败');
    return;
  }
  selectedTask.value.status = '进行中';
  selectedTask.value.statusRaw = 'RUNNING';
  selectedTask.value.done = 0;
  ElMessage.success('任务已重新提交');
}

async function exportReport() {
  if (!selectedTask.value) return;
  const t = selectedTask.value;
  // 优先从后端获取报告
  try {
    const r: any = await api.report(t.runId || t.id);
    const data = r?.data || r;
    const report = typeof data === 'string' ? data : (data?.report || data?.content || JSON.stringify(data, null, 2));
    const blob = new Blob([report], { type: 'text/markdown' });
    const url = URL.createObjectURL(blob);
    const a = document.createElement('a');
    a.href = url; a.download = `task-report-${t.session}.md`; a.click();
    URL.revokeObjectURL(url);
    ElMessage.success('报告已导出');
  } catch {
    // 降级为前端生成
    const report = `# 任务报告: ${t.title}\n\n会话ID: ${t.session}\n节点: ${t.node}\n状态: ${t.status}\n优先级: ${t.priority || '-'}\n风险: ${t.risk || '-'}\n\n## 目标\n${t.goal || t.desc || '-'}\n\n## 执行概要\n步骤: ${t.steps || 0} | 已完成: ${t.done || 0}`;
    const blob = new Blob([report], { type: 'text/markdown' });
    const url = URL.createObjectURL(blob);
    const a = document.createElement('a');
    a.href = url; a.download = `task-report-${t.session}.md`; a.click();
    URL.revokeObjectURL(url);
    ElMessage.success('报告已导出（本地）');
  }
}

const timelineVisible = ref(false);
function showTimeline() {
  if (mainTab.value === 'sessions') {
    ElMessage.info('会话没有执行步骤');
    return;
  }
  if (!selectedTask.value || taskSteps.value.length === 0) {
    ElMessage.info('暂无执行步骤数据');
    return;
  }
  timelineVisible.value = true;
}

async function refreshRuns() {
  loadingList.value = true;
  refreshLoading.value = true;
  try {
    const [runsRes, sessionsRes]: any[] = await Promise.all([
      api.runs(),
      api.sessions(),
    ]);
    // 列表 API 走 ApiResponse<T> 包裹，需取 .data；detail API 是裸数据不需要
    const runList = Array.isArray(runsRes?.data) ? runsRes.data : Array.isArray(runsRes) ? runsRes : [];
    taskRows.value = runList.map(mapRunItem);

    const sessList = Array.isArray(sessionsRes?.data) ? sessionsRes.data : Array.isArray(sessionsRes) ? sessionsRes : [];
    sessionRows.value = sessList.map(mapSessionItem);

    currentPage.value = 1;
  } catch {
    ElMessage.error('刷新失败，已显示缓存数据');
  }
  finally {
    loadingList.value = false;
    refreshLoading.value = false;
  }
}

// 监听 tab 切换时重置选中项
 watch(mainTab, () => {
  selectedTask.value = null;
  selectedTasks.value = new Set();
  currentPage.value = 1;
  if (activeRows.value.length > 0) {
    selectTask(activeRows.value[0]);
  }
});

onMounted(async () => {
  loadingList.value = true;
  try {
    const [runsRes, sessionsRes, approvalRes]: any[] = await Promise.all([
      api.runs(),
      api.sessions(),
      api.approvals(),
    ]);
    // 列表 API 走 ApiResponse<T> 包裹，需取 .data
    const runList = Array.isArray(runsRes?.data) ? runsRes.data : Array.isArray(runsRes) ? runsRes : [];
    taskRows.value = runList.map(mapRunItem);

    const sessList = Array.isArray(sessionsRes?.data) ? sessionsRes.data : Array.isArray(sessionsRes) ? sessionsRes : [];
    sessionRows.value = sessList.map(mapSessionItem);

    pendingApprovals.value = Array.isArray(approvalRes?.data) ? approvalRes.data : Array.isArray(approvalRes) ? approvalRes : [];
  } catch { /* keep empty */ }
  finally { loadingList.value = false; }
  if (activeRows.value.length > 0) {
    selectTask(activeRows.value[0]);
  }
});
</script>
