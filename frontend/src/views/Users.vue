<template>
  <div class="users-page">
    <div class="kpi-grid" v-loading="loadingStats">
      <el-card class="kpi-card">
        <div class="kpi-content">
          <div class="kpi-label">用户总数</div>
          <div class="kpi-num">{{ kpi.userTotal }}</div>
          <div class="kpi-delta success">今日新增 +{{ kpi.todayNew }}</div>
        </div>
        <div class="kpi-icon"><el-icon><User /></el-icon></div>
      </el-card>
      <el-card class="kpi-card">
        <div class="kpi-content">
          <div class="kpi-label">角色总数</div>
          <div class="kpi-num">{{ kpi.roleTotal }}</div>
          <div class="kpi-delta">共 {{ kpi.permTotal }} 项权限</div>
        </div>
        <div class="kpi-icon kpi-purple-bg"><el-icon><Lock /></el-icon></div>
      </el-card>
      <el-card class="kpi-card">
        <div class="kpi-content">
          <div class="kpi-label">在线用户</div>
          <div class="kpi-num">{{ kpi.userOnline }}</div>
          <div class="kpi-delta">当前活跃会话</div>
        </div>
        <div class="kpi-icon kpi-green-bg"><el-icon><CircleCheck /></el-icon></div>
      </el-card>
      <el-card class="kpi-card">
        <div class="kpi-content">
          <div class="kpi-label">禁用用户</div>
          <div class="kpi-num kpi-red">{{ kpi.userDisabled }}</div>
          <div class="kpi-delta">占比 {{ kpi.disabledPct }}%</div>
        </div>
        <div class="kpi-icon kpi-red-bg"><el-icon><CircleCloseFilled /></el-icon></div>
      </el-card>
      <el-card class="kpi-card">
        <div class="kpi-content">
          <div class="kpi-label">本月新增用户</div>
          <div class="kpi-num">{{ kpi.monthNew }}</div>
          <div class="kpi-delta success" v-if="kpi.deltaMonth !== 0">较上月 {{ kpi.deltaMonthText }}</div>
          <div class="kpi-delta" v-else>与上月持平</div>
        </div>
        <div class="kpi-icon kpi-orange-bg"><el-icon><UserFilled /></el-icon></div>
      </el-card>
    </div>

    <div class="users-grid mt16">
      <main>
        <el-card v-loading="loadingUsers">
          <template #header>
            <div class="card-header">
              <span>用户列表 <span class="muted small">共 {{ filteredUsers.length }} 条</span></span>
              <div class="toolbar">
                <el-input v-model="userSearch" placeholder="搜索用户名 / 姓名 / 邮箱" size="small" clearable/>
                <el-select v-model="roleFilter" size="small" clearable placeholder="全部角色">
                  <el-option v-for="r in roles" :key="r.code" :label="r.name" :value="r.code"/>
                </el-select>
                <el-select v-model="userStatusFilter" size="small" clearable placeholder="全部状态">
                  <el-option label="启用" value="启用"/><el-option label="禁用" value="禁用"/>
                </el-select>
                <el-button type="primary" size="small" @click="showAddUserDialog=true"><el-icon><Plus /></el-icon>新增用户</el-button>
                <el-button size="small" :loading="refreshing" @click="refreshAll"><el-icon><Refresh /></el-icon></el-button>
              </div>
            </div>
          </template>
          <el-table :data="pagedUsers" max-height="330">
            <el-table-column label="用户" min-width="190">
              <template #default="s">
                <div class="user-cell">
                  <span class="user-avatar" :style="{ background: avatarGradient(s.row) }">{{ avatarText(s.row) }}</span>
                  <span class="user-meta">
                    <span class="user-name">{{ s.row.username }}</span>
                    <span class="user-real">{{ s.row.name && s.row.name !== s.row.username ? s.row.name : '—' }}</span>
                  </span>
                </div>
              </template>
            </el-table-column>
            <el-table-column label="角色"><template #default="s"><span :class="['status-tag', roleClass(s.row.roleCode)]">{{ s.row.role }}</span></template></el-table-column>
            <el-table-column label="邮箱"><template #default="s">{{ s.row.email || '-' }}</template></el-table-column>
            <el-table-column label="手机号"><template #default="s">{{ s.row.phone || '-' }}</template></el-table-column>
            <el-table-column label="状态"><template #default="s"><span :class="['status-tag', s.row.status==='启用'?'tag-green':s.row.status==='禁用'?'tag-red':'tag-gray']">{{ s.row.status }}</span></template></el-table-column>
            <el-table-column label="最后登录时间"><template #default="s">{{ s.row.last || '-' }}</template></el-table-column>
            <el-table-column label="操作" width="160"><template #default="s"><el-button link type="primary" @click="editUser(s.row)">编辑</el-button><el-button link type="primary" @click="toggleUser(s.row)">{{ s.row.status==='启用'?'禁用':'启用' }}</el-button><el-button link type="danger" @click="deleteUser(s.row)">删除</el-button></template></el-table-column>
          </el-table>
          <div class="toolbar right mt10">
            <span class="muted small">共 {{ filteredUsers.length }} 条</span>
            <el-pagination layout="prev, pager, next, jumper, sizes" :total="filteredUsers.length" :page-size="uPageSize" v-model:current-page="uPage" :page-sizes="[10,20,50]" @size-change="uPageSize=$event;uPage=1"/>
          </div>
        </el-card>

        <div class="grid-3 mt16">
          <el-card v-loading="loadingBackups">
            <template #header><span style="display:inline-flex;align-items:center;gap:6px"><el-icon style="color:#1677ff"><Folder /></el-icon>备份与恢复</span></template>
            <el-tabs v-model="backupTab" style="margin-bottom:12px">
              <el-tab-pane label="备份列表" name="backup"/>
              <el-tab-pane label="恢复记录" name="restore"/>
            </el-tabs>
            <template v-if="backupTab==='backup'">
              <table class="mini-table">
                <thead><tr><th>备份名称</th><th>备份类型</th><th>备份时间</th><th>大小</th><th>状态</th><th>操作</th></tr></thead>
                <tbody>
                  <tr v-if="backups.length===0"><td colspan="6" style="text-align:center;color:#8398aa">暂无备份记录</td></tr>
                  <tr v-for="b in backups" :key="b.id">
                    <td :title="b.name">{{ b.name }}</td>
                    <td>{{ b.type }}</td>
                    <td>{{ b.time }}</td>
                    <td>{{ b.size }}</td>
                    <td><span :class="['status-tag', backupStatusClass(b.status)]">{{ backupStatusText(b.status) }}</span></td>
                    <td><el-button link type="primary" size="small" :loading="downloadingId===b.id" @click="downloadBackup(b)"><el-icon><Download /></el-icon>下载</el-button></td>
                  </tr>
                </tbody>
              </table>
              <div style="text-align:center;margin-top:10px">
                <el-button link type="primary" :loading="backingUp" @click="backupNow"><el-icon><FolderAdd /></el-icon>手动备份</el-button>
                <el-button link type="primary" @click="loadBackups"><el-icon><Refresh /></el-icon>刷新</el-button>
              </div>
            </template>
            <template v-else>
              <div style="text-align:center;padding:26px 0;color:#8398aa">恢复功能即将上线，敬请期待。</div>
            </template>
          </el-card>

          <el-card class="notify-card" v-loading="loadingNotify">
            <template #header><span style="display:inline-flex;align-items:center;gap:6px"><el-icon style="color:#1677ff"><Bell /></el-icon>通知设置</span></template>
            <div class="grid-3">
              <div>邮件<br><el-switch v-model="notifyEmail"/></div>
              <div>企业微信<br><el-switch v-model="notifyWechat"/></div>
              <div>钉钉<br><el-switch v-model="notifyDingtalk"/></div>
            </div>
            <el-divider/><b>通知事件</b>
            <el-checkbox-group v-model="notifyEvents" style="display:grid;gap:8px;margin-top:10px">
              <el-checkbox value="节点异常" label="节点异常"/><el-checkbox value="任务失败" label="任务失败"/><el-checkbox value="审批待办" label="审批待办"/>
            </el-checkbox-group>
            <div style="text-align:center;margin-top:10px">
              <el-button link type="primary" @click="saveNotify"><el-icon><Check /></el-icon>保存设置</el-button>
            </div>
          </el-card>

          <el-card v-loading="loadingStats">
            <template #header><span style="display:inline-flex;align-items:center;gap:6px"><el-icon style="color:#1677ff"><InfoFilled /></el-icon>关于系统</span></template>
            <div style="text-align:center">
              <div class="brand-cube" style="margin:10px auto 18px"><el-icon><Cpu /></el-icon></div>
              <h3>{{ paramOf('system.name', 'AegisOS') }}</h3>
            </div>
            <div class="detail-line"><span class="muted">版本</span><b>v{{ kpi.version }}</b></div>
            <div class="detail-line"><span class="muted">构建时间</span><b>{{ kpi.buildTime }}</b></div>
            <div class="detail-line"><span class="muted">版权所有</span><b>© {{ new Date().getFullYear() }} AegisOS Team</b></div>
            <div style="display:flex;justify-content:space-around;margin-top:15px">
              <el-button link @click="openDoc('manual')">用户手册</el-button>
              <el-button link @click="openDoc('privacy')">隐私政策</el-button>
              <el-button link @click="openDoc('terms')">服务协议</el-button>
              <el-button link @click="openDoc('license')">开源许可</el-button>
            </div>
          </el-card>
        </div>
      </main>

      <aside class="side-list">
        <el-card v-loading="loadingStats">
          <template #header><span style="display:inline-flex;align-items:center;gap:6px"><el-icon style="color:#1677ff"><UserFilled /></el-icon>角色分布</span></template>
          <div style="display:flex;align-items:center;gap:22px">
            <DonutChart :data="roleDonutData" :centerText="String(roles.length)" centerSub="总角色" style="width:108px;height:108px;flex-shrink:0"/>
            <div class="legend">
              <div v-for="r in roles" :key="r.code" class="legend-row">
                <span class="dot" :style="{background:r.color}"></span><span>{{ r.name }}</span><b>{{ r.count }}</b>
              </div>
            </div>
          </div>
        </el-card>

        <el-card v-loading="loadingStats">
          <template #header><span style="display:inline-flex;align-items:center;gap:6px"><el-icon style="color:#1677ff"><Key /></el-icon>权限概览</span></template>
          <div class="grid-2">
            <div class="mini-card" v-for="c in permCards" :key="c.label"><div class="muted">{{ c.label }}</div><h2>{{ c.value }}</h2></div>
          </div>
        </el-card>

        <el-card v-loading="loadingSettings">
          <template #header><span style="display:inline-flex;align-items:center;gap:6px"><el-icon style="color:#1677ff"><Setting /></el-icon>系统参数</span></template>
          <table class="mini-table">
            <tbody>
              <tr><td>系统名称</td><td>{{ paramOf('system.name', 'AegisOS') }}</td></tr>
              <tr><td>时区</td><td>{{ paramOf('system.timezone', 'Asia/Shanghai') }}</td></tr>
              <tr><td>语言</td><td>{{ paramOf('system.language', '简体中文') }}</td></tr>
              <tr><td>会话超时时间(分钟)</td><td>{{ paramOf('system.session.timeout', '30') }}</td></tr>
              <tr><td>日志保留天数</td><td>{{ paramOf('system.log.retention', '180') }}</td></tr>
            </tbody>
          </table>
          <div style="text-align:center;margin-top:10px">
            <el-button link type="primary" @click="openParams"><el-icon><Setting /></el-icon>编辑参数</el-button>
          </div>
        </el-card>
      </aside>
    </div>

    <el-dialog v-model="showAddUserDialog" title="新增用户" width="500px">
      <el-form :model="newUser" label-width="100px">
        <el-form-item label="用户名"><el-input v-model="newUser.username" placeholder="必填"/></el-form-item>
        <el-form-item label="姓名"><el-input v-model="newUser.name"/></el-form-item>
        <el-form-item label="角色"><el-select v-model="newUser.role" style="width:100%"><el-option v-for="r in roles" :key="r.code" :label="r.name" :value="r.code"/></el-select></el-form-item>
        <el-form-item label="邮箱"><el-input v-model="newUser.email"/></el-form-item>
        <el-form-item label="手机号"><el-input v-model="newUser.phone"/></el-form-item>
        <el-form-item label="密码"><el-input v-model="newUser.password" type="password" placeholder="请输入至少 6 位密码" autocomplete="new-password"/></el-form-item>
      </el-form>
      <template #footer><el-button @click="showAddUserDialog=false">取消</el-button><el-button type="primary" :loading="savingUser" @click="addUser">确认新增</el-button></template>
    </el-dialog>

    <el-dialog v-model="showEditUserDialog" title="编辑用户" width="500px">
      <el-form :model="editingUser" label-width="100px" v-if="editingUser">
        <el-form-item label="用户名"><el-input v-model="editingUser.username" disabled/></el-form-item>
        <el-form-item label="姓名"><el-input v-model="editingUser.name"/></el-form-item>
        <el-form-item label="角色"><el-select v-model="editingUser.role" style="width:100%"><el-option v-for="r in roles" :key="r.code" :label="r.name" :value="r.code"/></el-select></el-form-item>
        <el-form-item label="邮箱"><el-input v-model="editingUser.email"/></el-form-item>
        <el-form-item label="手机号"><el-input v-model="editingUser.phone"/></el-form-item>
      </el-form>
      <template #footer><el-button @click="showEditUserDialog=false">取消</el-button><el-button type="primary" :loading="savingUser" @click="saveEditUser">保存</el-button></template>
    </el-dialog>

    <el-dialog v-model="showParamsDialog" title="编辑系统参数" width="520px">
      <el-form :model="editParams" label-width="160px">
        <el-form-item label="系统名称"><el-input v-model="editParams.systemName"/></el-form-item>
        <el-form-item label="时区"><el-input v-model="editParams.timezone" placeholder="Asia/Shanghai"/></el-form-item>
        <el-form-item label="语言"><el-input v-model="editParams.language" placeholder="简体中文"/></el-form-item>
        <el-form-item label="会话超时时间(分钟)"><el-input-number v-model="editParams.sessionTimeout" :min="1" :max="1440" style="width:100%"/></el-form-item>
        <el-form-item label="日志保留天数"><el-input-number v-model="editParams.logRetention" :min="1" :max="3650" style="width:100%"/></el-form-item>
      </el-form>
      <template #footer><el-button @click="showParamsDialog=false">取消</el-button><el-button type="primary" :loading="savingParams" @click="saveParams">保存</el-button></template>
    </el-dialog>

    <el-dialog v-model="showDocDialog" :title="docTitle" width="620px">
      <div class="doc-body"><pre>{{ docContent }}</pre></div>
      <template #footer><el-button type="primary" @click="showDocDialog=false">关闭</el-button></template>
    </el-dialog>
  </div>
</template>

<script setup lang="ts">
import { ref, computed, onMounted } from "vue";
import { api } from "../api";
import { http } from "../api/http";
import DonutChart from "../components/DonutChart.vue";
import { ElMessage, ElMessageBox } from "element-plus";
import { avatarText as userAvatarText, avatarGradient as userAvatarGradient } from "../utils/avatar";
import { Folder, Bell, InfoFilled, UserFilled, Key, Setting, FolderAdd, Check, Download } from "@element-plus/icons-vue";

const userSearch = ref("");
const roleFilter = ref("");
const userStatusFilter = ref("");
const uPage = ref(1);
const uPageSize = ref(10);
const showAddUserDialog = ref(false);
const showEditUserDialog = ref(false);
const backupTab = ref("backup");
const notifyEmail = ref(true);
const notifyWechat = ref(true);
const notifyDingtalk = ref(false);
const notifyEvents = ref<string[]>([]);
const refreshing = ref(false);
const savingUser = ref(false);
const backingUp = ref(false);
const downloadingId = ref<number | null>(null);
const savingParams = ref(false);
// 板块级加载动画状态
const loadingUsers = ref(false);
const loadingStats = ref(false);
const loadingBackups = ref(false);
const loadingNotify = ref(false);
const loadingSettings = ref(false);

const userRows = ref<any[]>([]);
const roles = ref<any[]>([]);
const editingUser = ref<any>(null);
const stats = ref<any>({});
const settingsList = ref<any[]>([]);
const backups = ref<any[]>([]);

const newUser = ref({
  username: "",
  name: "",
  role: "OPERATOR",
  email: "",
  phone: "",
  password: "",
});

const showParamsDialog = ref(false);
const editParams = ref({ systemName: "", timezone: "", language: "", sessionTimeout: 30, logRetention: 180 });

const showDocDialog = ref(false);
const docKind = ref("manual");
const DOC_TITLES: Record<string, string> = {
  manual: "用户手册",
  privacy: "隐私政策",
  terms: "服务协议",
  license: "开源许可",
};
const DOC_CONTENT: Record<string, string> = {
  manual: `AegisOS 智能体运维平台使用说明

平台包含以下核心模块：
1. 工作台(Dashboard)
   展示节点状态、任务运行、审批待办与风险分布等总览数据。
2. 智能体对话(ChatWorkspace)
   创建会话并调度 Agent 执行运维任务，支持安全审查、审批流转与结果追溯。
3. 节点与工具(Nodes / Tools)
   管理纳管节点、执行账号与可调用工具，工具支持 dry-run 演练与审批开关。
4. 安全策略(Policies)
   配置高危命令阻断、路径越界防护、Prompt Injection 隔离等规则。
5. 审计(Audit)
   记录操作与决策日志，支持按动作过滤与导出。
6. 知识库(Knowledge)
   上传运维手册、SOP 等文档，处理后作为 RAG 检索上下文。
7. 系统管理(Settings)
   管理用户、角色、权限、备份、通知与系统参数。`,
  privacy: `隐私政策

1. 信息收集
   平台仅收集完成任务所需的最少信息，包括账号信息（用户名、姓名、邮箱、手机号）、登录状态、Agent 运行记录、工具调用日志与审计日志。
2. 存储位置
   所有数据存储于企业自建数据库与对象存储(MinIO)中，不向第三方提供或出售。
3. 口令安全
   用户密码以 BCrypt 加密存储，平台不保存明文密码。
4. 留存策略
   运行记录、指标与日志按系统参数中配置的保留天数自动清理。
5. 用户权利
   管理员可禁用或删除账号，被删除账号的角色关联关系同步清理。
6. 审计留痕
   高风险操作（删除文件、重启服务等）会记录操作人、时间与决策依据。`,
  terms: `服务协议

1. 使用范围
   本平台仅用于授权范围内的系统运维与自动化操作，使用者须具备相应操作权限。
2. 审批机制
   高危操作（如服务重启、文件删除）需经过审批或安全策略校验后方可执行。
3. 安全责任
   用户应妥善保管账号，因账号泄露导致的后果由账号持有人承担。
4. 数据与追溯
   所有任务执行过程留痕，可通过任务详情与审计日志追溯。
5. 禁止行为
   不得利用平台执行未授权命令、越权访问或破坏性操作。
6. 服务变更
   平台可能随版本迭代调整功能与策略，变更以版本说明为准。`,
  license: `开源许可声明

本系统基于以下开源项目构建，遵循各自开源许可：
- Spring Boot / Spring Security (Apache-2.0)
- MySQL Connector/J (GPL-2.0)
- Vue 3 / Vue Router / Vite (MIT)
- Element Plus / Element Plus Icons (MIT)
- Apache ECharts (Apache-2.0)
- Axios (MIT)
- Pinia (MIT)
- MinIO SDK (AGPL-3.0)
- Apache PDFBox (Apache-2.0)
- Apache POI (Apache-2.0)
- springdoc-openapi (Apache-2.0)
- OSHI (MIT)`,
};

const docTitle = computed(() => DOC_TITLES[docKind.value] || "文档");
const docContent = computed(() => DOC_CONTENT[docKind.value] || "");

const kpi = computed(() => {
  const s = stats.value;
  const total = Number(s.userTotal || 0);
  const disabled = Number(s.userDisabled || 0);
  const monthNew = Number(s.monthNew || 0);
  const lastMonthNew = Number(s.lastMonthNew || 0);
  const deltaMonth = monthNew - lastMonthNew;
  return {
    userTotal: total,
    todayNew: Number(s.todayNew || 0),
    roleTotal: Number(s.roleTotal || 0),
    permTotal: Number(s.permTotal || 0),
    userOnline: Number(s.userOnline || 0),
    userDisabled: disabled,
    disabledPct: total > 0 ? Math.round((disabled / total) * 1000) / 10 : 0,
    monthNew,
    deltaMonth,
    deltaMonthText: (deltaMonth > 0 ? "+" : "") + deltaMonth,
    version: s.version || "1.0.0",
    buildTime: s.buildTime || "-",
  };
});

const permCards = computed(() => [
  { label: "权限总数", value: Number(stats.value.permTotal || 0) },
  { label: "资源类型", value: Number(stats.value.permResources || 0) },
  { label: "操作类型", value: Number(stats.value.permActions || 0) },
  { label: "已授权数量", value: Number(stats.value.permAssigned || 0) },
]);

const filteredUsers = computed(() => {
  let list = userRows.value;
  if (roleFilter.value) list = list.filter((u) => u.roleCode === roleFilter.value);
  if (userStatusFilter.value) list = list.filter((u) => u.status === userStatusFilter.value);
  if (userSearch.value) {
    const q = userSearch.value.toLowerCase();
    list = list.filter((u) => u.username.toLowerCase().includes(q) || u.name.toLowerCase().includes(q) || (u.email || "").toLowerCase().includes(q));
  }
  return list;
});
const pagedUsers = computed(() => filteredUsers.value.slice((uPage.value - 1) * uPageSize.value, uPage.value * uPageSize.value));

const roleDonutData = computed(() =>
  roles.value.filter((r) => r.count > 0).map((r) => ({ name: r.name, value: r.count, color: r.color }))
);

const ROLE_TAG: Record<string, string> = {
  ADMIN: "tag-purple",
  OPERATOR: "tag-blue",
  AUDITOR: "tag-green",
  VIEWER: "tag-gray",
};
// ECharts 无法解析 CSS 变量，环形图颜色必须使用真实色值
const ROLE_COLOR: Record<string, string> = {
  ADMIN: "#1677ff",
  OPERATOR: "#7c6cf0",
  AUDITOR: "#20a866",
  VIEWER: "#d98400",
};

function roleClass(code: string) {
  return ROLE_TAG[code] || "tag-gray";
}

function avatarText(row: any) {
  return userAvatarText(row.name, row.username);
}

function avatarGradient(row: any) {
  return userAvatarGradient(row.roleCode, row.username);
}

function formatSize(size: any) {
  const n = Number(size);
  if (size === null || size === undefined || size === "" || isNaN(n)) return "-";
  if (n >= 1024) return (n / 1024).toFixed(2) + " GB";
  return n + " MB";
}
function backupStatusText(s: string) {
  return s === "SUCCESS" ? "成功" : s === "RUNNING" ? "进行中" : s === "FAILED" ? "失败" : (s || "未知");
}
function backupStatusClass(s: string) {
  return s === "SUCCESS" ? "tag-green" : s === "RUNNING" ? "tag-orange" : s === "FAILED" ? "tag-red" : "tag-gray";
}

function paramOf(key: string, fallback: string) {
  const found = settingsList.value.find((s) => s.setting_key === key);
  return found && found.setting_value !== null && found.setting_value !== undefined && found.setting_value !== "" ? String(found.setting_value) : fallback;
}

async function loadUsers() {
  loadingUsers.value = true;
  try {
    const r: any = await api.users();
    userRows.value = (r?.data || []).map((u: any) => ({
      id: u.id,
      username: u.username,
      name: u.display_name || u.username,
      roleCode: u.role_code || "",
      role: u.role_name || "未分配",
      email: u.email || "",
      phone: u.phone || "",
      status: u.status === "ENABLED" ? "启用" : "禁用",
      statusRaw: u.status,
      last: u.last_login_at ? String(u.last_login_at).replace("T", " ").slice(0, 19) : "",
    }));
  } finally {
    loadingUsers.value = false;
  }
}

async function loadStats() {
  loadingStats.value = true;
  try {
    const r: any = await api.agentCore.systemStats();
    if (r?.data) {
      stats.value = r.data;
      roles.value = (r.data.roleDistribution || []).map((d: any) => ({
        code: d.code,
        name: d.name,
        count: Number(d.cnt || 0),
        color: ROLE_COLOR[d.code] || "var(--gray)",
      }));
    }
  } finally {
    loadingStats.value = false;
  }
}

async function loadBackups() {
  loadingBackups.value = true;
  try {
    const r: any = await api.agentCore.backups();
    backups.value = (r?.data || []).map((b: any) => ({
      id: b.id,
      name: b.name,
      type: b.type === "INCREMENTAL" ? "增量备份" : "全量备份",
      time: b.time || "-",
      size: formatSize(b.size),
      status: b.status || "SUCCESS",
    }));
  } finally {
    loadingBackups.value = false;
  }
}

async function loadNotify() {
  loadingNotify.value = true;
  try {
    const r: any = await api.agentCore.getNotifySettings();
    if (r?.data) {
      notifyEmail.value = r.data.email !== false;
      notifyWechat.value = r.data.wechat !== false;
      notifyDingtalk.value = r.data.dingtalk === true;
      notifyEvents.value = Array.isArray(r.data.events) ? r.data.events : [];
    }
  } finally {
    loadingNotify.value = false;
  }
}

async function loadSettings() {
  loadingSettings.value = true;
  try {
    const r: any = await api.settings();
    settingsList.value = r?.data || [];
  } finally {
    loadingSettings.value = false;
  }
}

async function refreshAll() {
  refreshing.value = true;
  try {
    await Promise.all([loadUsers(), loadStats(), loadBackups(), loadNotify(), loadSettings()]);
    ElMessage.success("数据已刷新");
  } catch (e: any) {
    ElMessage.error(e?.message || "刷新失败");
  } finally {
    refreshing.value = false;
  }
}

async function addUser() {
  if (!newUser.value.username) {
    ElMessage.warning("请输入用户名");
    return;
  }
  if (!newUser.value.password.trim() || newUser.value.password.length < 6) {
    ElMessage.warning("请输入至少 6 位密码");
    return;
  }
  savingUser.value = true;
  try {
    await api.createUser({
      username: newUser.value.username,
      password: newUser.value.password,
      displayName: newUser.value.name,
      roles: newUser.value.role ? [newUser.value.role] : ["OPERATOR"],
      email: newUser.value.email,
      phone: newUser.value.phone,
    });
    ElMessage.success("用户已添加");
    showAddUserDialog.value = false;
    newUser.value = { username: "", name: "", role: "OPERATOR", email: "", phone: "", password: "" };
    await Promise.all([loadUsers(), loadStats()]);
  } catch (e: any) {
    ElMessage.error(e?.message || "新增用户失败");
  } finally {
    savingUser.value = false;
  }
}

function editUser(u: any) {
  editingUser.value = { id: u.id, username: u.username, name: u.name, role: u.roleCode, email: u.email, phone: u.phone };
  showEditUserDialog.value = true;
}

async function saveEditUser() {
  const u = editingUser.value;
  if (!u) return;
  savingUser.value = true;
  try {
    await api.agentCore.userUpdate({ id: u.id, name: u.name, role: u.role, email: u.email, phone: u.phone });
    ElMessage.success("用户信息已更新");
    showEditUserDialog.value = false;
    await Promise.all([loadUsers(), loadStats()]);
  } catch (e: any) {
    ElMessage.error(e?.message || "更新用户失败");
  } finally {
    savingUser.value = false;
  }
}

async function toggleUser(u: any) {
  const target = u.status === "启用" ? "禁用" : "启用";
  try {
    const r: any = await api.agentCore.userToggle(u.id);
    const newStatusRaw = r?.data?.status;
    u.status = newStatusRaw === "ENABLED" ? "启用" : "禁用";
    u.statusRaw = newStatusRaw;
    ElMessage.success(`用户已${target}`);
    await loadStats();
  } catch (e: any) {
    ElMessage.error(e?.message || `用户${target}失败`);
  }
}

async function deleteUser(u: any) {
  try {
    await ElMessageBox.confirm(`确认删除用户 ${u.username}？删除后不可恢复。`, "删除确认", { type: "warning" });
  } catch {
    return;
  }
  try {
    await api.agentCore.userDelete(u.id);
    userRows.value = userRows.value.filter((x) => x.id !== u.id);
    ElMessage.success("用户已删除");
    await loadStats();
  } catch (e: any) {
    ElMessage.error(e?.message || "删除用户失败");
  }
}

async function downloadBackup(b: any) {
  downloadingId.value = b.id;
  try {
    const blob: any = await http.get(`/system/backups/${b.id}/download`, { responseType: "blob" });
    const url = URL.createObjectURL(blob);
    const a = document.createElement("a");
    a.href = url;
    a.download = `backup_${b.id}.json`;
    a.click();
    URL.revokeObjectURL(url);
    ElMessage.success("备份已下载");
  } catch (e: any) {
    ElMessage.error(e?.message || "备份下载失败");
  } finally {
    downloadingId.value = null;
  }
}

async function backupNow() {
  backingUp.value = true;
  try {
    const r: any = await api.agentCore.backupNow();
    ElMessage.success(`手动备份已触发${r?.data?.name ? "：" + r.data.name : ""}`);
    await loadBackups();
  } catch (e: any) {
    ElMessage.error(e?.message || "手动备份触发失败");
  } finally {
    backingUp.value = false;
  }
}

async function saveNotify() {
  try {
    await api.agentCore.notifySettings({
      email: notifyEmail.value,
      wechat: notifyWechat.value,
      dingtalk: notifyDingtalk.value,
      events: notifyEvents.value,
    });
    ElMessage.success("通知设置已保存");
  } catch (e: any) {
    ElMessage.error(e?.message || "通知设置保存失败");
  }
}

function openParams() {
  editParams.value = {
    systemName: paramOf("system.name", "AegisOS"),
    timezone: paramOf("system.timezone", "Asia/Shanghai"),
    language: paramOf("system.language", "简体中文"),
    sessionTimeout: Number(paramOf("system.session.timeout", "30")) || 30,
    logRetention: Number(paramOf("system.log.retention", "180")) || 180,
  };
  showParamsDialog.value = true;
}

async function saveParams() {
  savingParams.value = true;
  const entries: [string, string][] = [
    ["system.name", editParams.value.systemName],
    ["system.timezone", editParams.value.timezone],
    ["system.language", editParams.value.language],
    ["system.session.timeout", String(editParams.value.sessionTimeout)],
    ["system.log.retention", String(editParams.value.logRetention)],
  ];
  try {
    for (const [key, value] of entries) {
      await api.setSetting({ key, value });
    }
    ElMessage.success("系统参数已保存");
    showParamsDialog.value = false;
    await loadSettings();
  } catch (e: any) {
    ElMessage.error(e?.message || "系统参数保存失败");
  } finally {
    savingParams.value = false;
  }
}

function openDoc(kind: string) {
  docKind.value = kind;
  showDocDialog.value = true;
}

onMounted(async () => {
  try {
    await Promise.all([loadUsers(), loadStats(), loadBackups(), loadNotify(), loadSettings()]);
  } catch (e: any) {
    ElMessage.error(e?.message || "加载系统管理数据失败");
  }
});
</script>

<style scoped lang="scss" src="./Users.scss">
</style>
