<template>
  <div class="layout" :class="{ 'sidebar-collapsed': collapsed }">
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
        >
          <el-icon><component :is="item.icon" /></el-icon>
          <span class="nav-label">{{ item.label }}</span>
          <span v-if="item.badge" class="badge">{{ item.badge }}</span>
        </RouterLink>
      </nav>
      <div class="sidebar-user" @click="!collapsed && (showUserMenu = !showUserMenu)">
        <div class="avatar"><el-icon><User /></el-icon></div>
        <div class="user-info">
          <div class="user-name">{{ userName }}</div>
          <div class="user-role">{{ userRole }}</div>
          <el-icon class="user-arrow"><ArrowDown /></el-icon>
          <div v-if="showUserMenu" class="user-dropdown" @click.stop>
            <div class="dropdown-item" @click="doLogout">退出登录</div>
          </div>
        </div>
      </div>
    </aside>
    <main class="main-shell">
      <header class="topbar">
        <div class="crumb"><el-icon><House /></el-icon><span>›</span><span>{{ title }}</span></div>
        <div class="top-actions">
          <span><i :class="['online-dot', connectionStatus === '连接正常' ? '' : 'offline']"></i>{{ connectionStatus }}</span>
          <el-badge :value="approvalBadge || undefined"><el-icon size="22"><Bell /></el-icon></el-badge>
          <el-icon size="24"><QuestionFilled /></el-icon>
          <div class="avatar" style="width:30px;height:30px"><el-icon><User /></el-icon></div>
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
  </div>
</template>
<script setup lang="ts">
import { ref, computed, onMounted, onBeforeUnmount, watch } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { useAuth } from '../stores/auth';
import { api } from '../api';
import { ElMessage, ElMessageBox } from 'element-plus';
import {
  Expand, Fold, ChatDotRound, Grid, Tickets,
  DocumentChecked, Notebook, Collection, Switch, Lock, Setting,
} from '@element-plus/icons-vue';

const route = useRoute();
const router = useRouter();
const auth = useAuth();
const showUserMenu = ref(false);
const collapsed = ref(false);

// 动态审批 badge 数量
const approvalBadge = ref(0);
const connectionStatus = ref('连接正常');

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

async function checkConnection() {
  try {
    await api.agentCore.health();
    connectionStatus.value = '连接正常';
  } catch {
    connectionStatus.value = '连接异常';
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
    // 调用后端修改密码 API（如果后端不支持，可扩展 auth store）
    await api.setSetting({ password: passwordForm.value.newPassword, oldPassword: passwordForm.value.oldPassword });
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
}

const navItems = computed<NavItem[]>(() => [
  { path: '/chat', label: '对话工作台', icon: ChatDotRound },
  { path: '/dashboard', label: '节点总览', icon: Grid },
  { path: '/runs', label: '任务与会话', icon: Tickets },
  { path: '/approvals', label: '审批中心', icon: DocumentChecked, badge: approvalBadge.value || undefined },
  { path: '/audit', label: '审计日志', icon: Notebook },
  { path: '/knowledge', label: '知识库管理', icon: Collection },
  { path: '/tools', label: '工具与策略', icon: Switch },
  { path: '/policies', label: '安全策略', icon: Lock },
  { path: '/users', label: '系统管理', icon: Setting },
]);

const userName = computed(() => auth.user?.username || auth.user?.displayName || 'admin');
const userRole = computed(() => auth.user?.role || '系统管理员');

const titleMap: Record<string, string> = {
  '/chat': '对话工作台', '/dashboard': '节点总览', '/runs': '任务与会话', '/approvals': '审批中心',
  '/audit': '审计日志', '/knowledge': '知识库管理', '/tools': '工具与策略', '/policies': '工具与策略 › 策略管理',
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
  else if (cmd === 'profile') showPasswordDialog.value = true;
  else if (cmd === 'password') showPasswordDialog.value = true;
}

let refreshTimer: any = null;

onMounted(() => {
  fetchApprovalCount();
  checkConnection();
  // 每10秒刷新一次审批数量和连接状态
  refreshTimer = setInterval(() => {
    fetchApprovalCount();
    checkConnection();
  }, 10000);
});

// 路由变化时立即刷新（审批操作后导航回来即时更新badge）
watch(route, () => {
  fetchApprovalCount();
  checkConnection();
});

onBeforeUnmount(() => {
  if (refreshTimer) clearInterval(refreshTimer);
});
</script>
<style scoped>
/* ===== transitions ===== */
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
.user-dropdown{position:absolute;bottom:100%;left:0;right:0;background:#002d66;border-radius:6px;margin-bottom:6px;box-shadow:0 4px 16px rgba(0,0,0,.3);z-index:10}
.dropdown-item{padding:10px 14px;color:#c8ddfa;border-radius:4px;font-size:14px;cursor:pointer}
.dropdown-item:hover{background:rgba(255,255,255,.1)}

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
  color: rgba(255,255,255,.55);
  flex-shrink: 0;
  transition: background .2s, color .2s;
}
.collapse-btn:hover {
  color: #fff;
  background: rgba(255,255,255,.1);
}

/* ===== collapsed state ===== */
.sidebar.collapsed {
  width: 64px;
}
.sidebar.collapsed .brand {
  padding: 0 8px;
  justify-content: center;
  gap: 4px;
}
.sidebar.collapsed .brand-logo {
  width: 32px;
  height: 32px;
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
  opacity: 0;
  width: 0;
  padding: 0;
  margin-left: 0;
  overflow: hidden;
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
}
.sidebar.collapsed .nav-item .el-icon {
  font-size: 20px;
}
.sidebar.collapsed .sidebar-user {
  justify-content: center;
  padding: 10px 8px;
  cursor: default;
}
.sidebar.collapsed .collapse-btn {
  margin-left: 0;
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
  color: #a9bfdd;
}
.user-arrow {
  position: absolute;
  right: 0;
  top: 50%;
  transform: translateY(-50%);
}
</style>
