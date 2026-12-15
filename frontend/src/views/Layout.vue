<template>
  <div class="layout" :class="{ 'sidebar-collapsed': collapsed, 'runtime-layout': route.path === '/runtime' }">
    <aside class="sidebar" :class="{ collapsed }">
      <div class="brand">
        <img src="../assets/logo.png" class="brand-logo" alt="AegisOS" />
        <span class="brand-text">AegisOS</span>
        <div class="collapse-btn" @click="collapsed = !collapsed">
          <el-icon size="18"><component :is="collapsed ? Expand : Fold" /></el-icon>
        </div>
      </div>
      <nav class="nav">
        <RouterLink
          v-for="item in navItems"
          :key="item.path"
          class="nav-item"
          :to="item.path"
          :title="item.label"
          :aria-label="item.label"
        >
          <el-icon><component :is="item.icon" /></el-icon>
          <span class="nav-label">{{ item.label }}</span>
          <span v-if="item.badge" class="badge">{{ item.badge }}</span>
        </RouterLink>
      </nav>
      <div class="sidebar-user" :class="{ 'menu-open': showUserMenu }" @click.stop="!collapsed && (showUserMenu = !showUserMenu)">
        <div class="avatar" :style="!myAvatarUrl ? { background: myAvatarBg } : {}">
          <img v-if="myAvatarUrl" :src="myAvatarUrl" class="avatar-img" alt="" />
          <template v-else>{{ myAvatarText }}</template>
        </div>
        <div class="user-info">
          <div class="user-name">{{ userName }}</div>
          <div class="user-role">{{ userRole }}</div>
          <el-icon class="user-arrow"><ArrowDown /></el-icon>
        </div>
        <div v-if="showUserMenu" class="user-dropdown" @click.stop>
          <div class="dropdown-item" @click="openProfile">个人信息</div>
          <div class="dropdown-item" @click="doLogout">退出登录</div>
        </div>
      </div>
    </aside>
    <main class="main-shell">
      <header class="topbar">
        <div class="crumb"><el-icon><House /></el-icon><el-icon style="font-size:14px;color:#94a8bf"><ArrowRight /></el-icon><span>{{ title }}</span></div>
        <div class="top-actions">
          <span class="conn-chip" :class="!connChecked ? 'conn-checking' : connOk ? 'conn-ok' : 'conn-fail'" :title="connTip">
            <i class="conn-dot"></i>
            <span class="conn-text">{{ connLabel }}</span>
            <span v-if="connChecked && connOk && connLatency" class="conn-latency">{{ connLatency }}ms</span>
          </span>

          <!-- 消息通知中心 -->
          <el-popover placement="bottom-end" :width="340" trigger="click" @show="loadNotifications">
            <template #reference>
              <el-badge :value="notifTotal || undefined" :max="99">
                <el-icon size="22" class="topbar-icon"><Bell /></el-icon>
              </el-badge>
            </template>
            <div class="notif-panel">
              <div class="notif-header">消息通知</div>
              <el-tabs v-model="notifTab" class="notif-tabs">
                <el-tab-pane label="待审批" name="approval">
                  <div class="notif-list">
                    <div v-if="notifLoading" class="notif-empty">加载中…</div>
                    <div v-else-if="!pendingApprovals.length" class="notif-empty">暂无待审批事项</div>
                    <div v-for="(it, i) in pendingApprovals" :key="i" class="notif-item" @click="go('/approvals')">
                      <span :class="['notif-dot', it.risk === '严重' ? 'dot-red' : it.risk === '警告' ? 'dot-orange' : 'dot-blue']"></span>
                      <div class="notif-body">
                        <div class="notif-title">{{ it.title || '审批事项' }}</div>
                        <div class="notif-meta">{{ it.node || '' }} · {{ it.created || '' }}</div>
                      </div>
                      <span class="notif-tag" :class="it.risk === '严重' ? 'tag-red' : it.risk === '警告' ? 'tag-orange' : 'tag-blue'">{{ it.risk || '待审批' }}</span>
                    </div>
                  </div>
                </el-tab-pane>
                <el-tab-pane label="系统告警" name="alert">
                  <div class="notif-list">
                    <div v-if="notifLoading" class="notif-empty">加载中…</div>
                    <div v-else-if="!notifAlerts.length" class="notif-empty">暂无告警</div>
                    <div v-for="(a, i) in notifAlerts" :key="i" class="notif-item" @click="go('/audit')">
                      <span :class="['notif-dot', (a.level === '严重' || a.level === 'ERROR') ? 'dot-red' : (a.level === '警告' || a.level === 'WARN') ? 'dot-orange' : 'dot-blue']"></span>
                      <div class="notif-body">
                        <div class="notif-title">{{ a.content || a.title || '' }}</div>
                        <div class="notif-meta">{{ a.node || '' }} · {{ a.time || '' }}</div>
                      </div>
                      <span class="notif-tag" :class="a.status === '未处理' ? 'tag-red' : 'tag-gray'">{{ a.status || a.level || '' }}</span>
                    </div>
                  </div>
                </el-tab-pane>
              </el-tabs>
              <div class="notif-footer">
                <el-button link type="primary" @click="go('/approvals')">全部审批</el-button>
                <el-button link type="primary" @click="go('/audit')">全部审计</el-button>
              </div>
            </div>
          </el-popover>

          <!-- 使用说明 -->
          <el-popover placement="bottom-end" :width="380" trigger="click">
            <template #reference>
              <el-icon size="24" class="topbar-icon"><QuestionFilled /></el-icon>
            </template>
            <div class="help-panel">
              <div class="help-title">使用说明</div>
              <div class="help-sub">模块导览</div>
              <div class="help-grid">
                <div v-for="h in helpItems" :key="h.p" class="help-item" @click="go(h.p)">
                  <span class="help-name">{{ h.n }}</span>
                  <span class="help-desc">{{ h.d }}</span>
                </div>
              </div>
              <div class="help-sub">注意事项</div>
              <ul class="help-notes">
                <li>高危命令、系统变更等操作进入审批中心，需管理员审批后执行</li>
                <li>审计日志全程留痕、不可删除，请合规使用系统</li>
                <li>头像支持 PNG / JPG / GIF / WebP，大小不超过 2MB</li>
                <li>修改密码后需重新登录，旧令牌将失效</li>
              </ul>
            </div>
          </el-popover>

          <div class="avatar top-avatar" :style="!myAvatarUrl ? { background: myAvatarBg } : {}">
            <img v-if="myAvatarUrl" :src="myAvatarUrl" class="avatar-img" alt="" />
            <template v-else>{{ myAvatarText }}</template>
          </div>
          <span>{{ userName }}</span>
          <el-dropdown @command="handleCommand">
            <el-icon style="cursor:pointer"><ArrowDown /></el-icon>
            <template #dropdown>
              <el-dropdown-menu>
                <el-dropdown-item command="profile">个人信息</el-dropdown-item>
                <el-dropdown-item command="password">修改密码</el-dropdown-item>
                <el-dropdown-item divided command="logout">退出登录</el-dropdown-item>
              </el-dropdown-menu>
            </template>
          </el-dropdown>
        </div>
      </header>
      <section class="content"><router-view /></section>
    </main>

    <!-- 修改密码对话框 -->
    <el-dialog v-model="showPasswordDialog" title="修改密码" width="420px" :close-on-click-modal="false">
      <el-form :model="passwordForm" label-width="80px">
        <el-form-item label="旧密码">
          <el-input v-model="passwordForm.oldPassword" type="password" placeholder="请输入旧密码" show-password />
        </el-form-item>
        <el-form-item label="新密码">
          <el-input v-model="passwordForm.newPassword" type="password" placeholder="请输入新密码" show-password />
        </el-form-item>
        <el-form-item label="确认密码">
          <el-input v-model="passwordForm.confirmPassword" type="password" placeholder="请再次输入新密码" show-password />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="showPasswordDialog = false">取消</el-button>
        <el-button type="primary" @click="changePassword">确认修改</el-button>
      </template>
    </el-dialog>

    <!-- 个人信息对话框 -->
    <el-dialog v-model="showProfileDialog" title="个人信息" width="440px" :close-on-click-modal="false">
      <div class="profile-head">
        <div class="avatar profile-avatar upload-avatar" :style="!myAvatarUrl ? { background: myAvatarBg } : {}" @click="avatarInput?.click()" :class="{ 'is-uploading': avatarUploading }">
          <img v-if="myAvatarUrl" :src="myAvatarUrl" class="avatar-img" alt="" />
          <template v-else>{{ myAvatarText }}</template>
          <span class="avatar-camera"><el-icon><Camera /></el-icon></span>
        </div>
        <div>
          <div class="profile-username">{{ profileForm.username }}</div>
          <span v-for="r in profileRoleNames" :key="r" class="status-tag" :class="profileTagClass()">{{ r }}</span>
          <div class="profile-tip">点击头像上传新图片（≤2MB）</div>
        </div>
      </div>
      <input ref="avatarInput" type="file" accept="image/*" style="display: none" @change="pickAvatar(($event.target as HTMLInputElement).files?.[0])" />
      <el-form :model="profileForm" label-width="70px">
        <el-form-item label="用户名"><el-input :model-value="profileForm.username" disabled /></el-form-item>
        <el-form-item label="姓名">
          <el-input v-model="profileForm.name" placeholder="请输入姓名" maxlength="32" />
        </el-form-item>
        <el-form-item label="邮箱">
          <el-input v-model="profileForm.email" placeholder="请输入邮箱" maxlength="128" />
        </el-form-item>
        <el-form-item label="手机号">
          <el-input v-model="profileForm.phone" placeholder="请输入手机号" maxlength="32" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="showProfileDialog = false">取消</el-button>
        <el-button type="primary" :loading="savingProfile" @click="saveProfile">保存</el-button>
      </template>
    </el-dialog>
  </div>
</template>
<script setup lang="ts">
import { ref, computed, onMounted, onBeforeUnmount, watch } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { useAuth } from '../stores/auth';
import { api } from '../api';
import { ElMessage, ElMessageBox } from 'element-plus';
import { avatarText, avatarGradient } from '../utils/avatar';
import {
  Expand, Fold, ChatDotRound, Grid, Tickets, DataAnalysis,
  DocumentChecked, Notebook, Collection, Switch, Lock, Setting, Camera,
} from '@element-plus/icons-vue';

const route = useRoute();
const router = useRouter();
const auth = useAuth();
const showUserMenu = ref(false);
const collapsed = ref(false);

// 动态审批 badge 数量
const approvalBadge = ref(0);
// 后端连接状态：真实请求 /agentservice/health，附带最近延迟
const connChecked = ref(false);
const connOk = ref(false);
const connLatency = ref<number | null>(null);
const connLabel = computed(() => !connChecked.value ? '检测中…' : connOk.value ? '连接正常' : '连接异常');
const connTip = computed(() =>
  connChecked.value && connOk.value
    ? `后端服务健康 · 最近延迟 ${connLatency.value ?? '-'}ms · 每 10 秒自动检测`
    : connChecked.value
      ? '后端服务不可用 · 每 10 秒自动重试'
      : '正在检测后端服务连接…',
);

async function fetchApprovalCount() {
  try {
    const r: any = await api.approvals('pending');
    const data = r?.data || r;
    if (Array.isArray(data)) {
      approvalBadge.value = data.length;
    }
  } catch {
    /* keep current value */
  }
}

// 消息通知中心（铃铛）
const notifTab = ref('approval');
const pendingApprovals = ref<any[]>([]);
const notifAlerts = ref<any[]>([]);
const notifLoading = ref(false);

const unhandledAlerts = computed(() => notifAlerts.value.filter((a: any) => a.status === '未处理' || !a.status).length);
const notifTotal = computed(() => approvalBadge.value + unhandledAlerts.value);

async function loadNotifications() {
  notifLoading.value = true;
  try {
    const [aR, dR]: any = await Promise.all([api.approvals('pending'), api.dashboard()]);
    const ap = Array.isArray(aR?.data) ? aR.data : Array.isArray(aR) ? aR : [];
    pendingApprovals.value = ap.slice(0, 5);
    const alerts = dR?.data?.alerts;
    notifAlerts.value = Array.isArray(alerts) ? alerts.slice(0, 5) : [];
  } catch {
    /* keep current value */
  } finally {
    notifLoading.value = false;
  }
}

// 使用说明（问号）
const helpItems = [
  { p: '/runtime', n: '智能巡检 V2', d: '插件、工作流、证据和巡检审批' },
  { p: '/chat', n: '对话工作台', d: '多智能体协作、任务下发' },
  { p: '/dashboard', n: '节点总览', d: '集群状态与拓扑' },
  { p: '/runs', n: '任务与会话', d: '执行记录追踪' },
  { p: '/approvals', n: '审批中心', d: '高危操作审批' },
  { p: '/audit', n: '审计日志', d: '全量操作留痕' },
  { p: '/knowledge', n: '知识库管理', d: '文档与向量检索' },
  { p: '/tools', n: '工具与策略', d: '命令工具注册' },
  { p: '/policies', n: '安全策略', d: '风险管控规则' },
  { p: '/users', n: '系统管理', d: '用户与系统配置' },
];

function go(path: string) {
  router.push(path);
}

async function checkConnection() {
  const start = performance.now();
  try {
    await api.agentCore.health();
    connOk.value = true;
    connLatency.value = Math.max(1, Math.round(performance.now() - start));
  } catch {
    connOk.value = false;
    connLatency.value = null;
  } finally {
    connChecked.value = true;
  }
}

// 修改密码对话框
const showPasswordDialog = ref(false);
const passwordForm = ref({ oldPassword: '', newPassword: '', confirmPassword: '' });

async function changePassword() {
  if (!passwordForm.value.oldPassword || !passwordForm.value.newPassword) {
    ElMessage.warning('请填写完整信息');
    return;
  }
  if (passwordForm.value.newPassword !== passwordForm.value.confirmPassword) {
    ElMessage.warning('两次输入的新密码不一致');
    return;
  }
  try {
    // 调用后端修改密码 API
    await api.agentCore.changePassword({ oldPassword: passwordForm.value.oldPassword, newPassword: passwordForm.value.newPassword });
    ElMessage.success('密码修改成功');
    showPasswordDialog.value = false;
    passwordForm.value = { oldPassword: '', newPassword: '', confirmPassword: '' };
  } catch (e: any) {
    ElMessage.error('密码修改失败：' + (e?.message || '请检查旧密码是否正确'));
  }
}

interface NavItem {
  path: string;
  label: string;
  icon: any;
  badge?: number | string;
  perm?: string;
}

const navItems = computed<NavItem[]>(() => {
  const perms: string[] = (auth.user?.permissions as string[]) || [];
  const has = (p: string) => perms.includes(p);
  const items: NavItem[] = [
    { path: '/runtime', label: '智能巡检 V2', icon: DataAnalysis },
    { path: '/chat', label: '对话工作台', icon: ChatDotRound, perm: 'chat:view' },
    { path: '/dashboard', label: '节点总览', icon: Grid, perm: 'dashboard:view' },
    { path: '/runs', label: '任务与会话', icon: Tickets, perm: 'chat:view' },
    { path: '/approvals', label: '审批中心', icon: DocumentChecked, perm: 'approval:view', badge: approvalBadge.value || undefined },
    { path: '/audit', label: '审计日志', icon: Notebook, perm: 'audit:view' },
    { path: '/knowledge', label: '知识库管理', icon: Collection, perm: 'kb:view' },
    { path: '/tools', label: '工具与策略', icon: Switch, perm: 'tool:view' },
    { path: '/policies', label: '安全策略', icon: Lock, perm: 'policy:view' },
    { path: '/users', label: '系统管理', icon: Setting, perm: 'user:view' },
  ];
  // 按账号权限过滤侧边栏（体现不同角色的 agent 权限范围）
  return items.filter((item) => !item.perm || has(item.perm));
});

const userName = computed(() => auth.user?.username || auth.user?.displayName || 'admin');
const ROLE_NAME: Record<string, string> = { ADMIN: '平台管理员', OPERATOR: '系统管理员', AUDITOR: '安全审计员', VIEWER: '只读观察员' };
const userRole = computed(() => {
  const codes = auth.user?.roles as string[] | undefined;
  const code = codes?.[0] || '';
  return ROLE_NAME[code] || (codes?.[0] || '系统管理员');
});
const myRoleCode = computed(() => (auth.user?.roles as string[] | undefined)?.[0] || '');
const myAvatarText = computed(() => avatarText(auth.user?.displayName, auth.user?.username));
const myAvatarBg = computed(() => avatarGradient(myRoleCode.value, auth.user?.username));

// 已上传头像（MinIO）：登录后拉取字节生成 blob 对象 URL
const myAvatarUrl = ref('');
const avatarUploading = ref(false);
const avatarInput = ref<HTMLInputElement>();

async function loadMyAvatar() {
  const uid = (auth.user as any)?.userId;
  if (!uid) return;
  try {
    const blob: any = await api.avatarBlob(uid);
    if (blob && blob.size > 0) {
      if (myAvatarUrl.value) URL.revokeObjectURL(myAvatarUrl.value);
      myAvatarUrl.value = URL.createObjectURL(blob);
    }
  } catch {
    /* 未设置头像时保持字母头像 */
  }
}

async function pickAvatar(file?: File) {
  if (!file) return;
  if (!file.type.startsWith('image/')) {
    ElMessage.warning('请选择图片文件');
    return;
  }
  if (file.size > 2 * 1024 * 1024) {
    ElMessage.warning('头像图片不能超过 2MB');
    return;
  }
  avatarUploading.value = true;
  try {
    const fd = new FormData();
    fd.append('file', file);
    const r: any = await api.uploadAvatar(fd);
    const d = r?.data || {};
    const updated: any = { ...auth.user, avatarUrl: d.avatarUrl || null };
    auth.user = updated;
    localStorage.setItem('user', JSON.stringify(updated));
    ElMessage.success('头像已更新');
    await loadMyAvatar();
  } catch (e: any) {
    ElMessage.error('头像上传失败：' + (e?.message || '请稍后重试'));
  } finally {
    avatarUploading.value = false;
  }
}

// 个人信息对话框
const showProfileDialog = ref(false);
const savingProfile = ref(false);
const profileForm = ref({ username: '', name: '', email: '', phone: '' });
const profileRoleNames = ref<string[]>([]);

const ROLE_TAG: Record<string, string> = { ADMIN: 'tag-blue', OPERATOR: 'tag-purple', AUDITOR: 'tag-green', VIEWER: 'tag-orange' };
function profileTagClass() {
  return ROLE_TAG[myRoleCode.value] || 'tag-gray';
}

async function openProfile() {
  showUserMenu.value = false;
  showProfileDialog.value = true;
  try {
    const r: any = await api.profile();
    const d = r?.data || {};
    profileForm.value = {
      username: String(d.username ?? auth.user?.username ?? ''),
      name: String(d.display_name ?? auth.user?.displayName ?? ''),
      email: String(d.email ?? ''),
      phone: String(d.phone ?? ''),
    };
    profileRoleNames.value = Array.isArray(d.roleNames) ? d.roleNames : [];
  } catch {
    profileForm.value = {
      username: String(auth.user?.username ?? ''),
      name: String(auth.user?.displayName ?? ''),
      email: '',
      phone: '',
    };
    profileRoleNames.value = [];
  }
}

async function saveProfile() {
  if (!profileForm.value.name?.trim()) {
    ElMessage.warning('姓名不能为空');
    return;
  }
  savingProfile.value = true;
  try {
    const r: any = await api.updateProfile({
      name: profileForm.value.name,
      email: profileForm.value.email,
      phone: profileForm.value.phone,
    });
    const d = r?.data || {};
    if (d.display_name || d.email || d.phone) {
      const updated = {
        ...auth.user,
        displayName: String(d.display_name ?? auth.user?.displayName ?? ''),
        email: d.email,
        phone: d.phone,
      };
      auth.user = updated;
      localStorage.setItem('user', JSON.stringify(updated));
    }
    ElMessage.success('个人信息已更新');
    showProfileDialog.value = false;
  } catch (e: any) {
    ElMessage.error('保存失败：' + (e?.message || '请稍后重试'));
  } finally {
    savingProfile.value = false;
  }
}

const titleMap: Record<string, string> = {
  '/runtime': '智能巡检 V2',
  '/chat': '对话工作台', '/dashboard': '节点总览', '/runs': '任务与会话', '/approvals': '审批中心',
  '/audit': '审计日志', '/knowledge': '知识库管理', '/tools': '工具与策略', '/policies': '安全策略管理',
  '/settings': '系统管理', '/users': '系统管理 › 用户与角色'
};
const title = computed(() => titleMap[route.path] || 'AegisOS');

async function doLogout() {
  try { await ElMessageBox.confirm('确认退出登录？', '退出确认', { type: 'warning' }); } catch { return; }
  auth.logout();
  showUserMenu.value = false;
}

function handleCommand(cmd: string) {
  if (cmd === 'logout') doLogout();
  else if (cmd === 'profile') openProfile();
  else if (cmd === 'password') showPasswordDialog.value = true;
}

let refreshTimer: any = null;

// 点击页面其它区域时收起侧边栏用户下拉菜单
function onDocumentClick() {
  showUserMenu.value = false;
}

onMounted(() => {
  fetchApprovalCount();
  checkConnection();
  loadMyAvatar();
  loadNotifications();
  document.addEventListener('click', onDocumentClick);
  // 每10秒刷新一次审批数量、通知和连接状态
  refreshTimer = setInterval(() => {
    fetchApprovalCount();
    checkConnection();
    loadNotifications();
  }, 10000);
});

// 路由变化时立即刷新（审批操作后导航回来即时更新badge）
watch(route, () => {
  fetchApprovalCount();
  checkConnection();
});

onBeforeUnmount(() => {
  document.removeEventListener('click', onDocumentClick);
  if (refreshTimer) clearInterval(refreshTimer);
});
</script>
<style scoped>
/* ===== transitions ===== */
.sidebar .nav {
  min-height: 0;
  overflow-y: auto;
  scrollbar-width: thin;
}
@media (max-width: 900px) {
  .runtime-layout .sidebar { width: 56px; }
  .runtime-layout .sidebar .brand { padding: 0; justify-content: center; }
  .runtime-layout .sidebar .brand-logo { width: 30px; height: 30px; }
  .runtime-layout .sidebar :is(.brand-text,.collapse-btn,.nav-label,.badge,.sidebar-user) { display: none; }
  .runtime-layout .sidebar .nav { padding: 8px 5px; }
  .runtime-layout .sidebar .nav-item { justify-content: center; height: 42px; padding: 0; }
  .runtime-layout .topbar { padding: 0 12px; }
  .runtime-layout .top-actions { gap: 12px; }
}
@media (max-width: 640px) {
  .runtime-layout .crumb { font-size: 15px; }
  .runtime-layout .crumb .el-icon, .runtime-layout .top-actions > span, .runtime-layout .top-actions .conn-chip { display: none; }
}
.sidebar {
  transition: width 0.28s cubic-bezier(0.4, 0, 0.2, 1);
  flex-shrink: 0;
}
.layout {
  display: flex;
  min-height: 100vh;
}
.brand-text,
.nav-label,
.user-info,
.user-arrow {
  transition: opacity 0.2s ease, max-width 0.28s ease;
  overflow: hidden;
  white-space: nowrap;
}
.badge {
  transition: opacity 0.15s ease;
}
.nav-item {
  transition: padding 0.28s ease, margin 0.28s ease, border-radius 0.28s ease;
}

/* ===== user dropdown ===== */
.sidebar-user {
  position: relative;
}
.user-dropdown{position:absolute;bottom:calc(100% + 8px);left:0;right:0;background:rgba(255,255,255,.97);backdrop-filter:blur(12px);border:1px solid rgba(22,119,255,.16);border-radius:8px;box-shadow:0 10px 28px rgba(30,64,120,.16);z-index:10}
.dropdown-item{padding:10px 14px;color:#294861;border-radius:6px;font-size:14px;cursor:pointer}
.dropdown-item:hover{background:#eaf2ff;color:#1677ff}
.sidebar-user.menu-open .user-arrow {
  transform: rotate(180deg);
}

/* ===== 头像 ===== */
.top-avatar {
  width: 30px;
  height: 30px;
  font-size: 13px;
  cursor: pointer;
}
.profile-head {
  display: flex;
  align-items: center;
  gap: 14px;
  margin-bottom: 18px;
}
.profile-avatar {
  width: 52px;
  height: 52px;
  font-size: 20px;
}
.profile-username {
  font-size: 16px;
  font-weight: 700;
  color: #0f1f3d;
  margin-bottom: 6px;
}
.profile-tip {
  margin-top: 6px;
  font-size: 12px;
  color: #627d92;
}
.avatar-img {
  width: 100%;
  height: 100%;
  border-radius: inherit;
  object-fit: cover;
  display: block;
}
.upload-avatar {
  position: relative;
  cursor: pointer;
  overflow: hidden;
}
.upload-avatar .avatar-camera {
  position: absolute;
  inset: 0;
  display: grid;
  place-items: center;
  background: rgba(15, 31, 61, 0.45);
  color: #fff;
  font-size: 18px;
  opacity: 0;
  transition: opacity 0.2s var(--ease);
}
.upload-avatar:hover .avatar-camera,
.upload-avatar.is-uploading .avatar-camera {
  opacity: 1;
}
.upload-avatar.is-uploading {
  opacity: 0.7;
  pointer-events: none;
}

/* ===== collapse button ===== */
.collapse-btn {
  margin-left: auto;
  width: 28px;
  height: 28px;
  display: flex;
  align-items: center;
  justify-content: center;
  border-radius: 6px;
  cursor: pointer;
  color: #627d92;
  flex-shrink: 0;
  transition: background .2s, color .2s;
}
.collapse-btn:hover {
  color: #1677ff;
  background: #eaf2ff;
}

/* ===== collapsed state ===== */
.sidebar.collapsed {
  width: 64px;
}
.sidebar.collapsed .brand {
  position: relative;
  padding: 0;
  flex-direction: column-reverse;
  justify-content: center;
  gap: 4px;
}
.sidebar.collapsed .brand-logo {
  width: 30px;
  height: 30px;
  border-radius: 8px;
  transition: width 0.28s ease, height 0.28s ease, border-radius 0.28s ease;
}
.sidebar.collapsed .brand-text,
.sidebar.collapsed .nav-label,
.sidebar.collapsed .user-info {
  opacity: 0;
  max-width: 0;
  pointer-events: none;
}
.sidebar.collapsed .badge {
  display: none;
}
.sidebar.collapsed .nav {
  padding: 8px 6px;
}
.sidebar.collapsed .nav-item {
  justify-content: center;
  padding: 0;
  height: 44px;
  border-radius: 10px;
  margin: 4px 0;
  gap: 0;
}
.sidebar.collapsed .nav-item .el-icon {
  font-size: 20px;
}
.sidebar.collapsed .sidebar-user {
  justify-content: center;
  padding: 0;
  margin: 8px;
  gap: 0;
  border-radius: 10px;
  cursor: default;
}
.sidebar.collapsed .sidebar-user .avatar {
  flex-shrink: 0;
}
.sidebar.collapsed .collapse-btn {
  position: static;
  width: 20px;
  height: 20px;
  margin-left: 0;
  font-size: 13px;
  color: #627d92;
  background: rgba(234, 242, 255, 0.9);
  border-radius: 6px;
}

/* ===== user area ===== */
.user-info {
  flex: 1;
  position: relative;
}
.user-name {
  font-size: 14px;
}
.user-role {
  font-size: 12px;
  color: #627d92;
}
.user-arrow {
  position: absolute;
  right: 0;
  top: 50%;
  transform: translateY(-50%);
  transition: transform 0.2s var(--ease);
}

/* ===== 连接状态胶囊 ===== */
.conn-chip {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 3px 12px;
  border-radius: 999px;
  font-size: 12px;
  line-height: 1.4;
  border: 1px solid;
  cursor: default;
  transition: color 0.3s var(--ease), background 0.3s var(--ease), border-color 0.3s var(--ease);
}
.conn-ok {
  color: #16a05b;
  border-color: rgba(32, 178, 107, 0.35);
  background: linear-gradient(135deg, rgba(32, 178, 107, 0.1), rgba(32, 178, 107, 0.03));
}
.conn-fail {
  color: #f45050;
  border-color: rgba(244, 80, 80, 0.4);
  background: linear-gradient(135deg, rgba(244, 80, 80, 0.1), rgba(244, 80, 80, 0.03));
}
.conn-checking {
  color: #627d92;
  border-color: rgba(98, 125, 146, 0.3);
  background: rgba(238, 243, 250, 0.6);
}
.conn-dot {
  width: 8px;
  height: 8px;
  border-radius: 50%;
  background: currentColor;
  position: relative;
  flex-shrink: 0;
}
/* 正常：雷达脉冲环 */
.conn-ok .conn-dot::after {
  content: '';
  position: absolute;
  inset: -4px;
  border-radius: 50%;
  border: 2px solid currentColor;
  opacity: 0;
  animation: conn-ping 2s cubic-bezier(0.4, 0, 0.2, 1) infinite;
}
@keyframes conn-ping {
  0% { transform: scale(0.5); opacity: 0.8; }
  70%, 100% { transform: scale(1.9); opacity: 0; }
}
/* 异常/检测中：呼吸闪烁 */
.conn-fail .conn-dot,
.conn-checking .conn-dot {
  animation: conn-blink 1.2s ease-in-out infinite;
}
@keyframes conn-blink {
  0%, 100% { opacity: 1; }
  50% { opacity: 0.3; }
}
.conn-text {
  font-weight: 600;
}
.conn-latency {
  font-size: 11px;
  opacity: 0.75;
  font-variant-numeric: tabular-nums;
}
@media (prefers-reduced-motion: reduce) {
  .conn-ok .conn-dot::after,
  .conn-fail .conn-dot,
  .conn-checking .conn-dot {
    animation: none;
  }
}

/* ===== 顶栏图标（铃铛/问号） ===== */
.topbar-icon {
  cursor: pointer;
  color: #42536e;
  transition: color 0.2s var(--ease), transform 0.2s var(--ease);
}
.topbar-icon:hover {
  color: #1677ff;
}

/* ===== 消息通知面板 ===== */
.notif-panel .notif-header {
  font-size: 15px;
  font-weight: 700;
  color: #0f1f3d;
  margin-bottom: 4px;
}
.notif-tabs .el-tabs__nav-wrap::after {
  height: 1px;
}
.notif-list {
  max-height: 320px;
  overflow-y: auto;
  margin: 0 -4px;
}
.notif-empty {
  padding: 28px 0;
  text-align: center;
  color: #8aa0b5;
  font-size: 13px;
}
.notif-item {
  display: flex;
  align-items: flex-start;
  gap: 10px;
  padding: 10px 8px;
  border-radius: 8px;
  cursor: pointer;
  transition: background 0.15s var(--ease);
}
.notif-item:hover {
  background: #f0f6ff;
}
.notif-dot {
  width: 8px;
  height: 8px;
  border-radius: 50%;
  margin-top: 6px;
  flex-shrink: 0;
}
.notif-dot.dot-red { background: #f45050; box-shadow: 0 0 0 3px rgba(244, 80, 80, 0.15); }
.notif-dot.dot-orange { background: #f59e0b; box-shadow: 0 0 0 3px rgba(245, 158, 11, 0.15); }
.notif-dot.dot-blue { background: #1677ff; box-shadow: 0 0 0 3px rgba(22, 119, 255, 0.15); }
.notif-body {
  flex: 1;
  min-width: 0;
}
.notif-title {
  font-size: 13px;
  color: #1f2e48;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}
.notif-meta {
  font-size: 12px;
  color: #8aa0b5;
  margin-top: 2px;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}
.notif-tag {
  flex-shrink: 0;
  font-size: 12px;
  padding: 1px 8px;
  border-radius: 999px;
}
.notif-footer {
  display: flex;
  justify-content: flex-end;
  gap: 8px;
  border-top: 1px solid #edf1f7;
  margin-top: 4px;
  padding-top: 6px;
}

/* ===== 使用说明面板 ===== */
.help-panel .help-title {
  font-size: 15px;
  font-weight: 700;
  color: #0f1f3d;
  margin-bottom: 8px;
}
.help-sub {
  font-size: 12px;
  font-weight: 600;
  color: #627d92;
  margin: 10px 0 6px;
}
.help-grid {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 6px;
}
.help-item {
  padding: 8px;
  border: 1px solid #edf1f7;
  border-radius: 8px;
  cursor: pointer;
  transition: border-color 0.15s var(--ease), background 0.15s var(--ease);
}
.help-item:hover {
  border-color: rgba(22, 119, 255, 0.4);
  background: #f0f6ff;
}
.help-name {
  display: block;
  font-size: 13px;
  font-weight: 600;
  color: #1f2e48;
}
.help-desc {
  display: block;
  font-size: 11px;
  color: #8aa0b5;
  margin-top: 2px;
  line-height: 1.4;
}
.help-notes {
  margin: 0;
  padding-left: 18px;
  color: #42536e;
  font-size: 13px;
  line-height: 1.8;
}
</style>
