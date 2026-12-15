<template>
  <div class="approvals-container">
    <!-- 顶部标签 -->
    <div class="approvals-header">
      <div class="approvals-tabs">
        <button :class="['tab-btn', activeTab === 'pending' ? 'active' : '']" @click="activeTab = 'pending'">
          待我审批<span class="tab-count">{{ pendingList.length }}</span>
        </button>
        <button :class="['tab-btn', activeTab === 'mine' ? 'active' : '']" @click="activeTab = 'mine'">
          我发起的<span class="tab-count">{{ myList.length }}</span>
        </button>
        <button :class="['tab-btn', activeTab === 'done' ? 'active' : '']" @click="activeTab = 'done'">
          我已审批<span class="tab-count">{{ doneList.length }}</span>
        </button>
      </div>
    </div>

    <!-- KPI 卡片 -->
    <div class="approvals-kpi-grid" v-loading="loadingList">
      <div class="approval-kpi-card">
        <div class="kpi-info">
          <div class="kpi-label">待审批</div>
          <div class="kpi-value" style="color:#f59e0b">{{ pendingList.length }}</div>
        </div>
        <div class="kpi-icon warning"><el-icon><Timer /></el-icon></div>
      </div>
      <div class="approval-kpi-card">
        <div class="kpi-info">
          <div class="kpi-label">已通过</div>
          <div class="kpi-value" style="color:#20b26b">{{ doneList.length }}</div>
        </div>
        <div class="kpi-icon success"><el-icon><CircleCheck /></el-icon></div>
      </div>
      <div class="approval-kpi-card">
        <div class="kpi-info">
          <div class="kpi-label">总计</div>
          <div class="kpi-value">{{ approvalsAll.length }}</div>
        </div>
        <div class="kpi-icon gray"><el-icon><Document /></el-icon></div>
      </div>
    </div>

    <!-- 主体布局 -->
    <div class="approval-layout">
      <!-- 左侧筛选面板 -->
      <aside class="filter-panel">
        <div class="filter-section">
          <div class="filter-label"><el-icon><Search /></el-icon>搜索</div>
          <el-input v-model="searchQuery" placeholder="任务名称 / 节点 / 会话ID" clearable size="large"/>
        </div>

        <div class="filter-section">
          <div class="filter-label"><el-icon><Tickets /></el-icon>审批类型</div>
          <el-checkbox-group v-model="typeFilter" style="display:grid;gap:10px">
            <el-checkbox :model-value="typeFilter.length === 0" @change="typeFilter = []">全部类型</el-checkbox>
            <el-checkbox v-for="t in typeOptions" :key="t" :value="t">{{ t }}</el-checkbox>
          </el-checkbox-group>
        </div>

        <div class="filter-section">
          <div class="filter-label"><el-icon><Warning /></el-icon>风险等级</div>
          <el-checkbox-group v-model="riskFilter" style="display:grid;gap:10px">
            <el-checkbox value="严重" label="严重"/>
            <el-checkbox value="警告" label="警告"/>
            <el-checkbox value="信息" label="信息"/>
          </el-checkbox-group>
        </div>

        <div class="filter-section">
          <div class="filter-label"><el-icon><Flag /></el-icon>状态</div>
          <el-radio-group v-model="statusFilter" style="display:grid;gap:10px">
            <el-radio value="">全部</el-radio>
            <el-radio value="待审批">待审批</el-radio>
            <el-radio value="已通过">已通过</el-radio>
            <el-radio value="已驳回">已驳回</el-radio>
          </el-radio-group>
        </div>

        <div class="filter-section">
          <div class="filter-label"><el-icon><Calendar /></el-icon>创建时间</div>
          <el-date-picker v-model="dateFilter" type="daterange" start-placeholder="开始日期" end-placeholder="结束日期" style="width:100%" size="large"/>
        </div>

        <div class="filter-actions">
          <el-button style="flex:1" @click="resetFilters"><el-icon><Refresh /></el-icon>重置</el-button>
          <el-button type="primary" style="flex:1" @click="refreshApprovals"><el-icon><Search /></el-icon>查询</el-button>
        </div>
      </aside>

      <!-- 中间审批列表 -->
      <div class="approval-list-panel">
        <div class="approval-list-header">
          <span class="list-title">共 {{ filteredList.length }} 条</span>
          <el-select v-model="sortBy" style="width:160px">
            <el-option label="按创建时间倒序" value="time-desc"/>
            <el-option label="按创建时间正序" value="time-asc"/>
            <el-option label="按风险等级" value="risk"/>
          </el-select>
        </div>

        <div class="approval-list" v-loading="loadingList">
          <div v-for="a in pagedList" :key="a.id" :class="['approval-card-item', selectedApproval?.id === a.id ? 'active' : '']" @click="selectApproval(a)">
            <div class="card-header">
              <span class="card-title">{{ a.title || '-' }}</span>
            <span :class="['status-tag', a.status === '待审批' ? 'tag-red' : a.status === '已通过' ? 'tag-green' : 'tag-gray']">{{ a.status || '-' }}</span>
          </div>
          <div class="card-meta">会话ID：{{ a.session || '-' }}　　节点：{{ a.node || '-' }}　　{{ a.created || '-' }}</div>
          <div class="card-tags">
            <span :class="['status-tag', a.risk === '严重' ? 'tag-red' : a.risk === '警告' ? 'tag-orange' : 'tag-blue']">{{ a.risk || '-' }}</span>
            <span style="font-size:12px;color:#627d92">类型：{{ a.type || '-' }}</span>
          </div>
          <div class="card-desc">{{ a.plan || '暂无执行计划' }}</div>
          </div>

          <div v-if="filteredList.length === 0" class="empty-state">
            <el-icon class="empty-icon"><Document /></el-icon>
            <span class="empty-text">暂无审批数据</span>
          </div>
        </div>

        <div class="approval-pagination">
          <span class="pagination-info">共 {{ filteredList.length }} 条</span>
          <el-pagination
            layout="prev, pager, next"
            :total="filteredList.length"
            :page-size="pageSize"
            v-model:current-page="currentPage"
          />
        </div>
      </div>

      <!-- 右侧详情面板 -->
      <aside class="approval-detail-panel" v-if="selectedApproval" v-loading="loadingDetail">
        <div class="detail-header">
          <div class="detail-title">
            <span class="title-text">审批详情</span>
            <span :class="['status-tag', selectedApproval.status === '待审批' ? 'tag-red' : selectedApproval.status === '已通过' ? 'tag-green' : 'tag-gray']">{{ selectedApproval.status }}</span>
          </div>
          <div class="detail-actions">
            <el-button @click="refreshApprovals"><el-icon><Refresh /></el-icon>刷新</el-button>
            <el-button @click="exportApproval"><el-icon><Download /></el-icon>导出</el-button>
          </div>
        </div>

        <div class="detail-content">
          <!-- 基本信息 -->
          <div class="detail-section">
            <div class="section-title"><el-icon><User /></el-icon>基本信息</div>
            <div class="detail-rows">
              <div class="detail-row"><span class="row-label">任务标题</span><span class="row-value">{{ selectedApproval.title || '-' }}</span></div>
              <div class="detail-row"><span class="row-label">会话ID</span><span class="row-value">{{ selectedApproval.session || '-' }}</span></div>
              <div class="detail-row"><span class="row-label">节点</span><span class="row-value">{{ selectedApproval.node || '-' }}</span></div>
              <div class="detail-row"><span class="row-label">创建时间</span><span class="row-value">{{ selectedApproval.created || '-' }}</span></div>
              <div class="detail-row"><span class="row-label">请求人</span><span class="row-value">{{ selectedApproval.requester || '-' }}</span></div>
              <div class="detail-row">
                <span class="row-label">风险等级</span>
                <span :class="['status-tag', selectedApproval.risk === '严重' ? 'tag-red' : selectedApproval.risk === '警告' ? 'tag-orange' : 'tag-blue']">{{ selectedApproval.risk || '-' }}</span>
              </div>
              <div class="detail-row"><span class="row-label">审批类型</span><span class="row-value">{{ selectedApproval.type || '-' }}</span></div>
              <div class="detail-row"><span class="row-label">预计影响</span><span class="row-value">{{ selectedApproval.impact || '-' }}</span></div>
              <div class="detail-row"><span class="row-label">执行时间</span><span class="row-value">{{ selectedApproval.executeAt || '-' }}</span></div>
            </div>
          </div>

          <!-- 执行计划 -->
          <div class="detail-section">
            <div class="section-title"><el-icon><List /></el-icon>执行计划</div>
            <div class="code-plan">{{ selectedApproval.plan || '待补充执行计划' }}</div>
          </div>

          <!-- 风险说明 -->
          <div class="detail-section">
            <div class="section-title"><el-icon><Warning /></el-icon>风险说明</div>
            <div :class="['risk-alert', selectedApproval.risk === '严重' ? 'risk-severe' : selectedApproval.risk === '警告' ? 'risk-warning' : 'risk-info']">
              <el-icon class="alert-icon" style="font-size:24px;flex-shrink:0"><WarningFilled /></el-icon>
              <div class="alert-content">
                <div class="alert-title">风险评估：{{ selectedApproval.risk }}</div>
                <div class="alert-desc">{{ riskDescription(selectedApproval) }}</div>
              </div>
            </div>
          </div>

          <!-- 相关证据 -->
          <div class="detail-section">
            <div class="section-title"><el-icon><Tickets /></el-icon>相关证据</div>
            <el-tabs v-model="evidenceTab" class="evidence-tabs">
              <el-tab-pane label="磁盘使用" name="disk">
                <el-table :data="diskEvidence" stripe size="small" v-if="diskEvidence.length > 0">
                  <el-table-column prop="mount" label="挂载点"/>
                  <el-table-column prop="cap" label="总容量"/>
                  <el-table-column prop="used" label="已用"/>
                  <el-table-column prop="free" label="可用"/>
                  <el-table-column prop="rate" label="使用率"/>
                </el-table>
                <div v-else class="empty-state" style="padding:30px">
                  <span class="empty-text">暂无磁盘数据</span>
                </div>
              </el-tab-pane>
              <el-tab-pane label="命令输出" name="cmd">
                <div class="code-plan" v-if="commandOutput" style="background:#f4f8fd;color:#294861;white-space:pre-wrap">{{ commandOutput }}</div>
                <div v-else class="empty-state" style="padding:30px">
                  <span class="empty-text">暂无命令输出</span>
                </div>
              </el-tab-pane>
              <el-tab-pane label="意图识别" name="intent">
                <div class="detail-rows" v-if="intentResult">
                  <div class="detail-row"><span class="row-label">意图类型</span><span class="row-value">{{ intentResult.intentType || '-' }}</span></div>
                  <div class="detail-row"><span class="row-label">目标对象</span><span class="row-value">{{ intentResult.targets?.join(', ') || '-' }}</span></div>
                  <div class="detail-row"><span class="row-label">风险标识</span><span class="status-tag tag-orange">{{ intentResult.riskFlag || '-' }}</span></div>
                  <div class="detail-row"><span class="row-label">置信度</span><span class="row-value">{{ intentResult.confidence ? (intentResult.confidence * 100).toFixed(0) + '%' : '-' }}</span></div>
                </div>
                <div v-else class="empty-state" style="padding:30px">
                  <span class="empty-text">暂无意图数据</span>
                </div>
              </el-tab-pane>
              <el-tab-pane label="知识库" name="kb">
                <div v-if="kbReferences.length > 0">
                  <div v-for="(kb, idx) in kbReferences" :key="idx" style="margin-bottom:16px;padding:12px;background:#f4f8fd;border-radius:8px">
                    <div style="font-size:13px;font-weight:500;color:#102a43;margin-bottom:6px">{{ kb.doc }}</div>
                    <div style="font-size:12px;color:#627d92;margin-bottom:4px">相似度：{{ (kb.similarity * 100).toFixed(0) }}%</div>
                    <div style="font-size:13px;color:#294861">建议：{{ kb.suggestion }}</div>
                  </div>
                </div>
                <div v-else class="empty-state" style="padding:30px">
                  <span class="empty-text">暂无知识库参考</span>
                </div>
              </el-tab-pane>
            </el-tabs>
          </div>

          <!-- 审批操作 -->
          <div class="approval-actions" v-if="selectedApproval.status === '待审批'">
            <el-input v-model="approvalComment" type="textarea" :rows="3" placeholder="请输入审批意见（可选）" class="comment-input"/>
            <div class="action-buttons">
              <el-button type="danger" @click="rejectApproval"><el-icon><Close /></el-icon>驳回</el-button>
              <el-button type="success" @click="approveApproval"><el-icon><CircleCheck /></el-icon>通过并执行</el-button>
            </div>
          </div>
          <div v-else class="empty-state" style="padding:30px">
            <el-icon class="empty-icon" style="font-size:32px"><CircleCheck /></el-icon>
            <span class="empty-text">该审批单已处理</span>
          </div>
        </div>
      </aside>

      <!-- 空状态 -->
      <aside class="approval-detail-panel" v-else>
        <div class="empty-state" style="min-height:400px">
          <el-icon class="empty-icon"><Document /></el-icon>
          <span class="empty-text">选择一个审批单查看详情</span>
        </div>
      </aside>
    </div>
  </div>
</template>

<script setup lang="ts">
import { ref, computed, onMounted } from "vue";
import { Tickets, Warning, Flag, Calendar, Refresh, Search, Close, CircleCheck } from "@element-plus/icons-vue";
import { api } from "../api";
import { useAuth } from "../stores/auth";
import { ElMessage } from "element-plus";
import "./Approvals.scss";

const auth = useAuth();

const activeTab = ref("pending");
const searchQuery = ref("");
const typeFilter = ref<string[]>([]);
const riskFilter = ref<string[]>([]);
const statusFilter = ref("");
const dateFilter = ref<any>(null);
const sortBy = ref("time-desc");
const currentPage = ref(1);
const pageSize = ref(10);
const selectedApproval = ref<any>(null);
const approvalComment = ref("");
const evidenceTab = ref("disk");
const loadingList = ref(false);
const loadingDetail = ref(false);

const approvalsAll = ref<any[]>([]);

// 证据数据（从 API 加载）
const diskEvidence = ref<any[]>([]);
const commandOutput = ref("");
const intentResult = ref<any>(null);
const kbReferences = ref<any[]>([]);

const pendingList = computed(() =>
  approvalsAll.value.filter((a) => a.status === "待审批"),
);
const myList = computed(() =>
  approvalsAll.value.filter(
    (a) => a.requester === (auth.user?.username || "admin"),
  ),
);
const doneList = computed(() =>
  approvalsAll.value.filter((a) => a.status !== "待审批"),
);

const activeApprovals = computed(() => {
  if (activeTab.value === "pending") return pendingList.value;
  if (activeTab.value === "mine") return myList.value;
  return doneList.value;
});

// 审批类型选项：从数据动态去重生成
const typeOptions = computed(() => {
  const set = new Set<string>();
  approvalsAll.value.forEach((a) => {
    if (a.type && a.type !== "-") set.add(a.type);
  });
  return Array.from(set);
});

const filteredList = computed(() => {
  let list = activeApprovals.value;
  if (searchQuery.value) {
    const q = searchQuery.value.toLowerCase();
    list = list.filter(
      (a) =>
        a.title.toLowerCase().includes(q) ||
        a.session.toLowerCase().includes(q) ||
        a.node.toLowerCase().includes(q),
    );
  }
  if (typeFilter.value.length > 0)
    list = list.filter((a) => typeFilter.value.includes(a.type));
  if (riskFilter.value.length > 0)
    list = list.filter((a) => riskFilter.value.includes(a.risk));
  if (statusFilter.value)
    list = list.filter((a) => a.status === statusFilter.value);
  if (dateFilter.value && dateFilter.value.length === 2) {
    const [start, end] = dateFilter.value as Date[];
    const startTs = new Date(start).getTime();
    const endTs = new Date(end).getTime() + 24 * 3600 * 1000 - 1;
    list = list.filter((a) => {
      const ts = a.createdTs ? new Date(a.createdTs).getTime() : new Date(a.created).getTime();
      return !isNaN(ts) && ts >= startTs && ts <= endTs;
    });
  }
  if (sortBy.value === "risk")
    list = [...list].sort((a, b) => riskWeight(b.risk) - riskWeight(a.risk));
  return list;
});

const pagedList = computed(() => {
  const start = (currentPage.value - 1) * pageSize.value;
  return filteredList.value.slice(start, start + pageSize.value);
});

function riskWeight(r: string) {
  if (r === "严重") return 3;
  if (r === "警告") return 2;
  return 1;
}

function riskDescription(a: any) {
  if (a.risk === "严重")
    return "该操作不可逆，可能导致数据丢失或服务中断，请谨慎审批。";
  if (a.risk === "警告")
    return "该操作存在一定风险，建议在非业务高峰期执行，并提前备份。";
  return "该操作为低风险操作，预计不会对系统造成显著影响。";
}

async function selectApproval(a: any) {
  selectedApproval.value = a;
  approvalComment.value = "";
  
  // 加载审批详情，合并到 selectedApproval
  const approvalId = a.id;
  loadingDetail.value = true;
  try {
    // detail API 返回裸数据（不由 ApiResponse 包裹，axios 拦截器解包后就是数据）
    const data: any = await api.agentCore.approvalDetail(approvalId);
    // merge all detail fields into selectedApproval
    if (data && typeof data === 'object') {
      selectedApproval.value = { ...a, ...data };
    }
    // 证据数据
    diskEvidence.value = data?.diskEvidence || [];
    commandOutput.value = data?.commandOutput || '';
    intentResult.value = data?.intentResult || null;
    kbReferences.value = data?.kbReferences || [];
  } catch (e) {
    console.warn('加载审批详情失败:', e);
    diskEvidence.value = [];
    commandOutput.value = '';
    intentResult.value = null;
    kbReferences.value = [];
  }
  finally { loadingDetail.value = false; }
}

async function approveApproval() {
  if (!selectedApproval.value) return;
  try {
    await api.approve(selectedApproval.value.id, approvalComment.value);
    ElMessage.success("审批已通过，任务将继续执行");
  } catch {
    ElMessage.error("审批失败，请稍后重试");
    return;
  }
  await refreshApprovals(false);
}

async function rejectApproval() {
  if (!selectedApproval.value) return;
  try {
    await api.reject(selectedApproval.value.id, approvalComment.value);
    ElMessage.warning("审批已驳回");
  } catch {
    ElMessage.error("驳回失败，请稍后重试");
    return;
  }
  await refreshApprovals(false);
}

function resetFilters() {
  searchQuery.value = "";
  typeFilter.value = [];
  riskFilter.value = [];
  statusFilter.value = "";
  dateFilter.value = null;
  currentPage.value = 1;
}

/*── 字段映射：后端 JOIN 数据 → 前端 UI 字段 ──*/
function mapApprovalItem(item: any) {
  const riskLevel = item.risk_level || item.risk || '';
  return {
    id: item.id,
    title: item.title || '审批单 #' + item.id,
    session: item.session_id || item.session || '-',
    node: item.node_host || item.node_name || '-',
    created: item.created_at ? fmtApprovalTs(item.created_at) : '-',
    createdTs: item.created_at || '',
    risk: riskLabel2(riskLevel),
    riskLevel,
    // 状态: PENDING/APPROVED/REJECTED → 中文
    status: item.status === 'PENDING' ? '待审批' : item.status === 'APPROVED' ? '已通过' : item.status === 'REJECTED' ? '已驳回' : (item.status || '-'),
    statusRaw: item.status,
    type: item.type || riskLevelToType(riskLevel) || '-',
    plan: item.plan_json ? planPreview(item.plan_json) : (item.plan || '-'),
    requester: item.requester_display || item.requester_name || '-',
    impact: item.impact || '-',
    executeAt: item.expires_at ? fmtApprovalTs(item.expires_at) : '-',
    expiresAt: item.expires_at ? fmtApprovalTs(item.expires_at) : '-',
  };
}

function riskLabel2(level: string) {
  if (!level) return '-';
  const u = level.toUpperCase();
  if (u === 'CRITICAL') return '严重';
  if (u === 'HIGH') return '警告';
  if (u === 'MEDIUM') return '中危';
  if (u === 'LOW') return '信息';
  return level;
}

function riskLevelToType(level: string) {
  if (!level) return null;
  const u = level.toUpperCase();
  if (u === 'CRITICAL') return '高危命令执行';
  if (u === 'HIGH') return '系统变更';
  return '文件操作';
}

function planPreview(planJson: string) {
  try {
    const p = JSON.parse(planJson);
    if (p.steps && Array.isArray(p.steps)) {
      const lines = p.steps.map((s: any, i: number) => {
        const tool = s.tool || '?';
        const a = s.args || {};
        const mode = a.mode ? `[${a.mode}]` : '';
        const path = a.path ? ` ${a.path}` : '';
        return `${i + 1}. ${tool}${mode}${path}`;
      });
      return '执行计划 (' + p.steps.length + '步): ' + lines.join('; ');
    }
    return planJson.slice(0, 120);
  } catch { return planJson ? planJson.slice(0, 120) : '-'; }
}

function fmtApprovalTs(ts: any): string {
  if (!ts) return '-';
  const d = new Date(ts);
  if (isNaN(d.getTime())) return String(ts).slice(0, 19);
  return d.toLocaleString('zh-CN', { hour12: false });
}

async function refreshApprovals(showMsg = true) {
  loadingList.value = true;
  try {
    const r: any = await api.approvals();
    const list = Array.isArray(r?.data) ? r.data : Array.isArray(r) ? r : [];
    approvalsAll.value = list.map(mapApprovalItem);
    if (showMsg) ElMessage.success("数据已刷新");
  } catch {
    /* keep existing data */
  }
  finally { loadingList.value = false; }
}

function exportApproval() {
  if (!selectedApproval.value) return;
  const a = selectedApproval.value;
  const report = `# 审批单 #${a.id}\n\n标题: ${a.title}\n会话: ${a.session}\n节点: ${a.node}\n风险: ${a.risk}\n类型: ${a.type}\n状态: ${a.status}\n请求人: ${a.requester}\n\n## 执行计划\n${a.plan}\n\n## 影响\n${a.impact}`;
  const blob = new Blob([report], { type: "text/markdown" });
  const url = URL.createObjectURL(blob);
  const a2 = document.createElement("a");
  a2.href = url;
  a2.download = `approval-${a.id}.md`;
  a2.click();
  URL.revokeObjectURL(url);
  ElMessage.success("审批单已导出");
}

onMounted(async () => {
  await refreshApprovals();
  if (pendingList.value.length > 0)
    selectApproval(pendingList.value[0]);
});
</script>
