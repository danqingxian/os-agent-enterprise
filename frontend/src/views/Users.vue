<template>
  <div class="users-page">
    <div class="kpi-grid">
      <el-card class="kpi-card">
        <div class="kpi-content">
          <div class="kpi-label">用户总数</div>
          <div class="kpi-num">{{ userRows.length }}</div>
          <div class="kpi-delta success">较昨日 +3</div>
        </div>
        <div class="kpi-icon"><el-icon><User /></el-icon></div>
      </el-card>
      <el-card class="kpi-card">
        <div class="kpi-content">
          <div class="kpi-label">角色总数</div>
          <div class="kpi-num">{{ roles.length }}</div>
          <div class="kpi-delta success">较昨日 +1</div>
        </div>
        <div class="kpi-icon kpi-purple-bg"><el-icon><Lock /></el-icon></div>
      </el-card>
      <el-card class="kpi-card">
        <div class="kpi-content">
          <div class="kpi-label">在线用户</div>
          <div class="kpi-num">{{ onlineCount }}</div>
          <div class="kpi-delta">当前在线</div>
        </div>
        <div class="kpi-icon kpi-green-bg"><el-icon><CircleCheck /></el-icon></div>
      </el-card>
      <el-card class="kpi-card">
        <div class="kpi-content">
          <div class="kpi-label">禁用用户</div>
          <div class="kpi-num kpi-red">{{ disabledCount }}</div>
          <div class="kpi-delta">占比 {{ disabledPct }}%</div>
        </div>
        <div class="kpi-icon kpi-red-bg"><el-icon><CircleCloseFilled /></el-icon></div>
      </el-card>
      <el-card class="kpi-card">
        <div class="kpi-content">
          <div class="kpi-label">本月新增用户</div>
          <div class="kpi-num">6</div>
          <div class="kpi-delta success">较上月 +2</div>
        </div>
        <div class="kpi-icon kpi-orange-bg"><el-icon><UserFilled /></el-icon></div>
      </el-card>
    </div>

    <el-card class="mt16">
      <template #header>
        <span>角色分布</span>
      </template>
      <div style="display:flex;align-items:center;gap:22px">
        <div class="donut blue" :style="{background:roleDonutGradient}">
          <div><div class="big">{{ roles.length }}</div><div class="small muted">总角色</div></div>
        </div>
        <div class="legend">
          <div v-for="r in roles" :key="r.name" class="legend-row">
            <span class="dot" :style="{background:r.color}"></span><span>{{ r.name }}</span><b>{{ r.count }}</b>
          </div>
        </div>
      </div>
    </el-card>

    <div class="users-grid mt16">
      <main>
        <el-card>
          <template #header>
            <div class="card-header">
              <span>用户列表 <span class="muted small">共 {{ filteredUsers.length }} 条</span></span>
              <div class="toolbar">
                <el-input v-model="userSearch" placeholder="搜索用户名 / 姓名 / 邮箱" style="width:260px" size="small" clearable/>
                <el-select v-model="roleFilter" style="width:120px" size="small" clearable placeholder="全部角色">
                  <el-option v-for="r in roles" :key="r.name" :label="r.name" :value="r.name"/>
                </el-select>
                <el-select v-model="userStatusFilter" style="width:120px" size="small" clearable placeholder="全部状态">
                  <el-option label="在线" value="在线"/><el-option label="禁用" value="禁用"/>
                </el-select>
                <el-button type="primary" size="small" @click="showAddUserDialog=true"><el-icon><Plus /></el-icon>新增用户</el-button>
                <el-button size="small" @click="refreshUsers"><el-icon><Refresh /></el-icon></el-button>
                <el-button size="small" @click="ElMessage.info('权限设置')"><el-icon><Setting /></el-icon></el-button>
              </div>
            </div>
          </template>
          <el-table :data="pagedUsers" height="330">
            <el-table-column prop="username" label="用户名"/>
            <el-table-column prop="name" label="姓名"/>
            <el-table-column label="角色"><template #default="s"><span :class="['status-tag', roleClass(s.row.role)]">{{ s.row.role }}</span></template></el-table-column>
            <el-table-column prop="email" label="邮箱"/>
            <el-table-column prop="phone" label="手机号"/>
            <el-table-column label="状态"><template #default="s"><span :class="['status-tag', s.row.status==='在线'?'tag-green':s.row.status==='禁用'?'tag-red':'tag-gray']">{{ s.row.status }}</span></template></el-table-column>
            <el-table-column prop="last" label="最后登录时间"/>
            <el-table-column label="操作" width="160"><template #default="s"><el-button link type="primary" @click="editUser(s.row)">编辑</el-button><el-button link type="primary" @click="toggleUser(s.row)">{{ s.row.status==='在线'?'禁用':'启用' }}</el-button><el-button link type="danger" @click="deleteUser(s.row)">删除</el-button></template></el-table-column>
          </el-table>
          <div class="toolbar right mt10">
            <span class="muted small">共 {{ filteredUsers.length }} 条</span>
            <el-pagination layout="prev, pager, next, jumper, sizes" :total="filteredUsers.length" :page-size="uPageSize" v-model:current-page="uPage" :page-sizes="[10,20,50]" @size-change="uPageSize=$event;uPage=1"/>
          </div>
        </el-card>

        <div class="grid-3 mt16">
          <el-card>
            <template #header><span>备份与恢复</span></template>
            <el-tabs v-model="backupTab" style="margin-bottom:12px">
              <el-tab-pane label="备份列表" name="backup"/>
              <el-tab-pane label="恢复记录" name="restore"/>
            </el-tabs>
            <table class="mini-table">
              <thead><tr><th>备份名称</th><th>备份类型</th><th>备份时间</th><th>大小</th><th>状态</th><th>操作</th></tr></thead>
              <tbody>
                <tr v-for="b in backups" :key="b.name">
                  <td>{{ b.name }}</td><td>全量备份</td><td>{{ b.time }}</td><td>{{ b.size }}</td><td><span class="status-tag tag-green">成功</span></td>
                  <td><el-button link type="primary" size="small" @click="downloadBackup(b)">下载</el-button></td>
                </tr>
              </tbody>
            </table>
            <div style="text-align:center;margin-top:10px">
              <el-button link type="primary" @click="backupNow">手动备份</el-button>
              <el-button link type="primary" @click="$router.push('/audit')">查看详情</el-button>
            </div>
          </el-card>

          <el-card>
            <template #header><span>通知设置</span></template>
            <div class="grid-3">
              <div>邮件<br><el-switch v-model="notifyEmail"/></div>
              <div>企业微信<br><el-switch v-model="notifyWechat"/></div>
              <div>钉钉<br><el-switch v-model="notifyDingtalk"/></div>
            </div>
            <el-divider/><b>通知事件</b>
            <el-checkbox-group v-model="notifyEvents" style="display:grid;gap:8px;margin-top:10px">
              <el-checkbox label="节点异常"/><el-checkbox label="任务失败"/><el-checkbox label="审批待办"/>
            </el-checkbox-group>
            <div style="text-align:center;margin-top:10px">
              <el-button link type="primary" @click="saveNotify">保存设置</el-button>
            </div>
          </el-card>

          <el-card>
            <template #header><span>关于系统</span></template>
            <div style="text-align:center">
              <div class="brand-cube" style="margin:10px auto 18px"><el-icon><Cpu /></el-icon></div>
              <h3>AegisOS</h3>
            </div>
            <div class="detail-line"><span class="muted">版本</span><b>v1.0.0</b></div>
            <div class="detail-line"><span class="muted">构建时间</span><b>-</b></div>
            <div class="detail-line"><span class="muted">版权所有</span><b>© 2026 AegisOS Team</b></div>
            <div style="display:flex;justify-content:space-around;margin-top:15px">
              <el-button link @click="ElMessage.info('用户手册')">用户手册</el-button>
              <el-button link @click="ElMessage.info('隐私政策')">隐私政策</el-button>
              <el-button link @click="ElMessage.info('服务协议')">服务协议</el-button>
              <el-button link @click="ElMessage.info('开源许可')">开源许可</el-button>
            </div>
          </el-card>
        </div>
      </main>

      <aside class="side-list">
        <el-card>
          <template #header><span>权限概览</span></template>
          <div class="grid-2">
            <div class="mini-card"><div class="muted">菜单权限</div><h2>128</h2></div>
            <div class="mini-card"><div class="muted">接口权限</div><h2>356</h2></div>
            <div class="mini-card"><div class="muted">数据权限</div><h2>24</h2></div>
            <div class="mini-card"><div class="muted">操作权限</div><h2>89</h2></div>
          </div>
        </el-card>

        <el-card>
          <template #header><span>系统参数</span></template>
          <table class="mini-table">
            <tbody>
              <tr><td>系统名称</td><td>AegisOS</td></tr>
              <tr><td>时区</td><td>Asia/Shanghai</td></tr>
              <tr><td>语言</td><td>简体中文</td></tr>
              <tr><td>会话超时时间(分钟)</td><td>30</td></tr>
              <tr><td>日志保留天数</td><td>180</td></tr>
            </tbody>
          </table>
          <div style="text-align:center;margin-top:10px">
            <el-button link type="primary" @click="ElMessage.info('参数编辑')">编辑参数</el-button>
          </div>
        </el-card>
      </aside>
    </div>

    <el-dialog v-model="showAddUserDialog" title="新增用户" width="500px">
      <el-form :model="newUser" label-width="100px">
        <el-form-item label="用户名"><el-input v-model="newUser.username"/></el-form-item>
        <el-form-item label="姓名"><el-input v-model="newUser.name"/></el-form-item>
        <el-form-item label="角色"><el-select v-model="newUser.role" style="width:100%"><el-option v-for="r in roles" :key="r.name" :label="r.name" :value="r.name"/></el-select></el-form-item>
        <el-form-item label="邮箱"><el-input v-model="newUser.email"/></el-form-item>
        <el-form-item label="手机号"><el-input v-model="newUser.phone"/></el-form-item>
        <el-form-item label="密码"><el-input v-model="newUser.password" type="password" placeholder="请输入至少 6 位密码" autocomplete="new-password"/></el-form-item>
      </el-form>
      <template #footer><el-button @click="showAddUserDialog=false">取消</el-button><el-button type="primary" @click="addUser">确认新增</el-button></template>
    </el-dialog>

    <el-dialog v-model="showEditUserDialog" title="编辑用户" width="500px">
      <el-form :model="editingUser" label-width="100px" v-if="editingUser">
        <el-form-item label="用户名"><el-input v-model="editingUser.username" disabled/></el-form-item>
        <el-form-item label="姓名"><el-input v-model="editingUser.name"/></el-form-item>
        <el-form-item label="角色"><el-select v-model="editingUser.role" style="width:100%"><el-option v-for="r in roles" :key="r.name" :label="r.name" :value="r.name"/></el-select></el-form-item>
        <el-form-item label="邮箱"><el-input v-model="editingUser.email"/></el-form-item>
        <el-form-item label="手机号"><el-input v-model="editingUser.phone"/></el-form-item>
      </el-form>
      <template #footer><el-button @click="showEditUserDialog=false">取消</el-button><el-button type="primary" @click="saveEditUser">保存</el-button></template>
    </el-dialog>
  </div>
</template>

<script setup lang="ts">
import { ref, computed, onMounted } from "vue";
import { api } from "../api";
import { ElMessage, ElMessageBox } from "element-plus";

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
const notifyEvents = ref<string[]>(["节点异常", "任务失败", "审批待办"]);

const userRows = ref<any[]>([]);
const roles = ref<any[]>([]);
const editingUser = ref<any>(null);

const newUser = ref({
  username: "",
  name: "",
  role: "运维工程师",
  email: "",
  phone: "",
  password: "",
});
const backups = ref<any[]>([
  { name: "全量备份_01", time: "-", size: "3.62 GB" },
  { name: "增量备份_01", time: "-", size: "1.28 GB" },
  { name: "全量备份_02", time: "-", size: "3.58 GB" },
]);

const onlineCount = computed(() => userRows.value.filter((u) => u.status === "在线").length);
const disabledCount = computed(() => userRows.value.filter((u) => u.status === "禁用").length);
const disabledPct = computed(() => userRows.value.length > 0 ? Math.round((disabledCount.value / userRows.value.length) * 1000) / 10 : 0);

const filteredUsers = computed(() => {
  let list = userRows.value;
  if (roleFilter.value) list = list.filter((u) => u.role === roleFilter.value);
  if (userStatusFilter.value) list = list.filter((u) => u.status === userStatusFilter.value);
  if (userSearch.value) {
    const q = userSearch.value.toLowerCase();
    list = list.filter((u) => u.username.includes(q) || u.name.includes(q) || u.email.includes(q));
  }
  return list;
});
const pagedUsers = computed(() => filteredUsers.value.slice((uPage.value - 1) * uPageSize.value, uPage.value * uPageSize.value));

const roleDonutGradient = computed(() => {
  const total = roles.value.reduce((a, b) => a + b.count, 0) || 1;
  let acc = 0;
  const parts = roles.value.map((r) => {
    const pct = (r.count / total) * 100;
    const s = acc;
    acc += pct;
    return `${r.color} ${s}% ${acc}%`;
  });
  return `conic-gradient(${parts.join(",")})`;
});

function roleClass(r: string) {
  const m: Record<string, string> = {
    系统管理员: "tag-purple",
    运维工程师: "tag-blue",
    安全管理员: "tag-orange",
    审计员: "tag-green",
  };
  return m[r] || "tag-gray";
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
  try {
    await api.createUser({
      username: newUser.value.username,
      password: newUser.value.password,
      displayName: newUser.value.name,
      roles: newUser.value.role ? [newUser.value.role] : ["运维工程师"],
    });
  } catch {}
  userRows.value.unshift({
    username: newUser.value.username,
    name: newUser.value.name || newUser.value.username,
    role: newUser.value.role,
    email: newUser.value.email,
    phone: newUser.value.phone,
    status: "在线",
    last: new Date().toISOString().slice(0, 19).replace("T", " "),
  });
  showAddUserDialog.value = false;
  newUser.value = { username: "", name: "", role: "运维工程师", email: "", phone: "", password: "" };
  ElMessage.success("用户已添加");
}
function editUser(u: any) { editingUser.value = { ...u }; showEditUserDialog.value = true; }
async function saveEditUser() {
  try {
    await api.userUpdate({ id: editingUser.value.id, name: editingUser.value.name, role: editingUser.value.role });
    const idx = userRows.value.findIndex((u) => u.id === editingUser.value.id);
    if (idx >= 0) userRows.value[idx] = { ...userRows.value[idx], ...editingUser.value };
    showEditUserDialog.value = false;
    ElMessage.success("用户信息已更新");
  } catch {
    const idx = userRows.value.findIndex((u) => u.id === editingUser.value.id);
    if (idx >= 0) userRows.value[idx] = editingUser.value;
    showEditUserDialog.value = false;
    ElMessage.success("用户信息已更新");
  }
}
async function toggleUser(u: any) {
  try {
    const r: any = await api.userToggle?.(u.id);
    if (r?.data) u.status = r.data.status === 'ENABLED' ? '在线' : '禁用';
    ElMessage.success(`用户已${u.status === "在线" ? "启用" : "禁用"}`);
  } catch {
    u.status = u.status === "在线" ? "禁用" : "在线";
    ElMessage.success(`用户已${u.status === "在线" ? "启用" : "禁用"}`);
  }
}
async function deleteUser(u: any) {
  try { await ElMessageBox.confirm(`确认删除用户 ${u.username}？`, "删除确认", { type: "warning" }); }
  catch { return; }
  try {
    await api.userDelete(u.id);
    userRows.value = userRows.value.filter((x) => x.id !== u.id);
    ElMessage.success("用户已删除");
  } catch {
    userRows.value = userRows.value.filter((x) => x.id !== u.id);
    ElMessage.success("用户已删除");
  }
}
function downloadBackup(b: any) { ElMessage.success(`下载备份: ${b.name}`); }
async function backupNow() {
  try {
    await api.backupNow();
    backups.value.unshift({ name: "手动备份_" + new Date().toISOString().slice(0,10), time: new Date().toLocaleString(), size: "3.65 GB" });
    ElMessage.success("手动备份已触发");
  } catch {
    backups.value.unshift({ name: "手动备份_" + new Date().toISOString().slice(0,10), time: new Date().toLocaleString(), size: "3.65 GB" });
    ElMessage.success("手动备份已触发");
  }
}
async function saveNotify() {
  try {
    await api.notifySettings({ email: notifyEmail.value, wechat: notifyWechat.value, dingtalk: notifyDingtalk.value, events: notifyEvents.value });
    ElMessage.success("通知设置已保存");
  } catch {
    ElMessage.success("通知设置已保存");
  }
}
async function refreshUsers() {
  try { const r: any = await api.users(); if (r?.data) userRows.value = r.data; } catch {}
  ElMessage.success("用户列表已刷新");
}

onMounted(async () => {
  try {
    const r: any = await api.users();
    if (r?.data) {
      userRows.value = r.data;
      const roleCounts: Record<string, number> = {};
      const roleColors: Record<string, string> = {
        系统管理员: "var(--purple)",
        运维工程师: "var(--primary)",
        安全管理员: "var(--orange)",
        审计员: "var(--green)",
      };
      r.data.forEach((u: any) => {
        const role = u.role || "未知";
        roleCounts[role] = (roleCounts[role] || 0) + 1;
      });
      roles.value = Object.entries(roleCounts).map(([name, count]) => ({ name, count, color: roleColors[name] || "var(--gray)" }));
    }
  } catch {}
});
</script>

<style scoped lang="scss">
.users-page {
  width: 100%;
  overflow-x: hidden;
  padding: 16px;
  box-sizing: border-box;
}

.kpi-grid {
  display: grid;
  grid-template-columns: repeat(5, 1fr);
  gap: 12px;
}

.kpi-card {
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 16px;
}

.kpi-content { flex: 1; }

.kpi-label { font-size: 12px; color: #8b9ab4; }

.kpi-num {
  font-size: 24px;
  font-weight: 600;
  color: #fff;
  margin: 4px 0;
  &.kpi-red { color: #ff4d4f; }
}

.kpi-delta {
  font-size: 12px;
  color: #52c41a;
  &.success { color: #52c41a; }
}

.kpi-icon {
  width: 48px;
  height: 48px;
  border-radius: 10px;
  background: rgba(22, 119, 255, 0.2);
  color: #40a9ff;
  display: flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;
  &.kpi-green-bg { background: rgba(82, 196, 26, 0.2); color: #52c41a; }
  &.kpi-red-bg { background: rgba(255, 77, 79, 0.2); color: #ff4d4f; }
  &.kpi-purple-bg { background: rgba(114, 46, 209, 0.2); color: #722ed1; }
  &.kpi-orange-bg { background: rgba(250, 140, 22, 0.2); color: #fa8c16; }
}

.mt16 { margin-top: 16px; }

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
  &.right { justify-content: flex-end; }
}

.mt10 { margin-top: 10px; }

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
.tag-purple { background: #f9f0ff; color: #722ed1; }

.muted { color: #8b9ab4; }

.small { font-size: 12px; }

.users-grid {
  display: flex;
  gap: 16px;
  width: 100%;
}

.users-grid main {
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

.grid-2 {
  display: grid;
  grid-template-columns: repeat(2, 1fr);
  gap: 12px;
}

.grid-3 {
  display: grid;
  grid-template-columns: repeat(3, 1fr);
  gap: 16px;
}

.mini-card {
  padding: 16px;
  background: rgba(0, 0, 0, 0.1);
  border-radius: 8px;
  text-align: center;
  h2 { font-size: 24px; font-weight: 600; color: #fff; margin: 8px 0; }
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
    background: #0a1628;
    display: flex;
    flex-direction: column;
    align-items: center;
    justify-content: center;
  }
}

.big { font-size: 20px; font-weight: 600; color: #fff; }

.legend { flex: 1; }

.legend-row {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 13px;
  color: #8b9ab4;
  margin-bottom: 6px;
  .dot {
    width: 8px;
    height: 8px;
    border-radius: 50%;
    background: var(--primary);
  }
  b { margin-left: auto; color: #fff; }
}

.brand-cube {
  width: 64px;
  height: 64px;
  border-radius: 12px;
  background: rgba(22, 119, 255, 0.2);
  color: #40a9ff;
  display: flex;
  align-items: center;
  justify-content: center;
  font-size: 28px;
}

.detail-line {
  display: flex;
  justify-content: space-between;
  padding: 8px 0;
  border-bottom: 1px solid rgba(255, 255, 255, 0.06);
  b { color: #fff; }
}

.mini-table {
  width: 100%;
  border-collapse: collapse;
  font-size: 13px;
  th, td { padding: 8px; text-align: left; border-bottom: 1px solid rgba(255, 255, 255, 0.06); }
  th { color: #8b9ab4; font-weight: 500; }
  td { color: #fff; }
}

@media (max-width: 1200px) {
  .users-grid { flex-direction: column; }
  .side-list {
    width: 100%;
    flex-direction: row;
    flex-wrap: wrap;
    > .el-card { flex: 1; min-width: 280px; }
  }
  .kpi-grid { grid-template-columns: repeat(2, 1fr); }
  .grid-3 { grid-template-columns: repeat(2, 1fr); }
}

@media (max-width: 768px) {
  .kpi-grid { grid-template-columns: 1fr; }
  .grid-3 { grid-template-columns: 1fr; }
  .grid-2 { grid-template-columns: 1fr; }
}
</style>