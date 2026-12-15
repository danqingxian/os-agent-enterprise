<template>
  <div class="dashboard-container">
    <div class="page-header">
      <h2>节点总览</h2>
      <div class="header-actions">
        <el-button @click="refreshAll" :loading="loading">
          <el-icon><Refresh /></el-icon>
          刷新
        </el-button>
        <el-select v-model="nodeFilter" style="width: 130px" @change="onFilterChange">
          <el-option label="全部节点" value="all" />
          <el-option label="在线" value="在线" />
          <el-option label="离线" value="离线" />
        </el-select>
        <el-button type="primary" @click="showAgentPanel = true">
          <el-icon><Cpu /></el-icon>
          智能体控制
        </el-button>
        <el-button type="primary" @click="showAddDialog = true">
          <el-icon><Plus /></el-icon>
          添加节点
        </el-button>
      </div>
    </div>

    <div class="kpi-grid" v-loading="loading">
      <div class="kpi-card">
        <div class="card-content">
          <div class="info">
            <span class="label">节点总数</span>
            <span class="value">{{ kpi.totalNodes }}</span>
            <span class="sub-text">在线 {{ kpi.onlineNodes }} · 离线 {{ kpi.offlineNodes }}</span>
          </div>
          <div class="icon-wrapper primary">
            <el-icon><Grid /></el-icon>
          </div>
        </div>
      </div>

      <div class="kpi-card">
        <div class="card-content">
          <div class="info">
            <span class="label">运行正常</span>
            <span class="value">{{ kpi.onlineNodes }}</span>
            <span class="sub-text">正常率 {{ kpi.healthRate }}%</span>
          </div>
          <div class="icon-wrapper success">
            <el-icon><CircleCheck /></el-icon>
          </div>
        </div>
      </div>

      <div class="kpi-card">
        <div class="card-content">
          <div class="info">
            <span class="label">告警节点</span>
            <span class="value" :style="{ color: kpi.alertNodes > 0 ? '#f45050' : 'inherit' }">{{ kpi.alertNodes }}</span>
            <span class="sub-text">告警率 {{ kpi.alertRate }}%</span>
          </div>
          <div class="icon-wrapper danger">
            <el-icon><Bell /></el-icon>
          </div>
        </div>
      </div>

      <div class="kpi-card">
        <div class="card-content">
          <div class="info">
            <span class="label">运行任务</span>
            <span class="value">{{ kpi.runningTasks }}</span>
            <span class="sub-text">总执行数 {{ kpi.totalRuns }}</span>
          </div>
          <div class="icon-wrapper warning">
            <el-icon><Tickets /></el-icon>
          </div>
        </div>
      </div>

      <div class="kpi-card">
        <div class="card-content">
          <div class="info">
            <span class="label">平均负载</span>
            <span class="value">{{ kpi.avgLoad }}</span>
            <span class="sub-text">{{ kpi.loadTrend }}</span>
          </div>
          <div class="icon-wrapper purple">
            <el-icon><TrendCharts /></el-icon>
          </div>
        </div>
      </div>

      <div class="kpi-card agent-card" :class="{ 'agent-active': agentStatus.active }">
        <div class="card-content">
          <div class="info">
            <span class="label">智能体状态</span>
            <span class="value">
              <span class="status-dot"></span>
              {{ agentStatus.active ? '已激活' : '待激活' }}
            </span>
            <span class="sub-text">模式: {{ agentStatus.mode }}</span>
          </div>
          <div class="icon-wrapper cyan">
            <el-icon><Cpu /></el-icon>
          </div>
        </div>
      </div>
    </div>

    <div class="main-content">
      <div>
        <el-card class="glass-card" v-loading="loading">
          <template #header>
            <div class="card-header">
              <div style="display:flex;align-items:center">
                <el-icon style="color:#1677ff;margin-right:6px"><Monitor /></el-icon>
                <span class="title">节点列表</span>
              </div>
              <el-input
                v-model="nodeSearch"
                placeholder="搜索节点名称 / IP / 标签"
                style="width: 260px"
                clearable
              />
            </div>
          </template>
          <div class="table-container">
            <el-table :data="filteredNodes" height="280">
              <el-table-column label="节点名称" min-width="170">
                <template #default="s">
                  <b>{{ s.row.name || s.row.node_name }}</b>
                  <br />
                  <span :class="['status-badge', getStatusClass(s.row)]">
                    <span class="dot"></span>
                    {{ nodeTagText(s.row) }}
                  </span>
                </template>
              </el-table-column>
              <el-table-column prop="ip" label="IP地址" width="130">
                <template #default="s">{{ s.row.ip || s.row.host }}</template>
              </el-table-column>
              <el-table-column prop="arch" label="架构" width="110" />
              <el-table-column prop="os" label="系统版本" width="120">
                <template #default="s">{{ s.row.os || s.row.os_version }}</template>
              </el-table-column>
              <el-table-column label="状态" width="100">
                <template #default="s">
                  <span :class="['status-badge', getStatusClass(s.row)]">
                    <span class="dot"></span>
                    {{ s.row.status === 'ONLINE' ? '在线' : s.row.status === 'OFFLINE' ? '离线' : s.row.status }}
                  </span>
                </template>
              </el-table-column>
              <el-table-column prop="uptime" label="运行时间" min-width="120">
                <template #default="s">{{ s.row.uptime || '-' }}</template>
              </el-table-column>
              <el-table-column label="CPU使用率" width="120">
                <template #default="s">
                  <div class="progress-mini">
                    <span class="progress-cpu" :style="{ width: (s.row.cpu || 0) + '%' }"></span>
                  </div>
                  <span class="small muted" style="margin-left: 6px">{{ s.row.cpu || 0 }}%</span>
                </template>
              </el-table-column>
              <el-table-column label="内存使用率" width="120">
                <template #default="s">
                  <div class="progress-mini">
                    <span class="progress-mem" :style="{ width: (s.row.memory || 0) + '%' }"></span>
                  </div>
                  <span class="small muted" style="margin-left: 6px">{{ s.row.memory || 0 }}%</span>
                </template>
              </el-table-column>
              <el-table-column label="磁盘使用率" width="120">
                <template #default="s">
                  <div class="progress-mini">
                    <span class="progress-disk" :style="{ width: (s.row.disk || 0) + '%' }"></span>
                  </div>
                  <span class="small muted" style="margin-left: 6px">{{ s.row.disk || 0 }}%</span>
                </template>
              </el-table-column>
              <el-table-column prop="load" label="负载(1/5/15)" min-width="135" />
              <el-table-column label="操作" width="180">
                <template #default="s">
                  <el-button link type="primary" @click="showNodeDetail(s.row)"><el-icon><View /></el-icon>详情</el-button>
                  <el-button link type="primary" @click="testNodeConnection(s.row)"><el-icon><Connection /></el-icon>测试</el-button>
                  <el-button link type="danger" @click="confirmDeleteNode(s.row)"><el-icon><Delete /></el-icon>删除</el-button>
                </template>
              </el-table-column>
            </el-table>
          </div>
          <div style="display: flex; justify-content: flex-end; align-items: center; gap: 16px; margin-top: 16px;">
            <span class="small muted">共 {{ filteredNodes.length }} 条</span>
            <el-pagination
              layout="prev, pager, next, sizes"
              :total="filteredNodes.length"
              :page-size="nodePageSize"
              v-model:current-page="nodePage"
              :page-sizes="[5, 10, 20]"
              @size-change="nodePageSize = $event; nodePage = 1"
            />
          </div>
        </el-card>

        <div style="display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 20px; margin-top: 20px;">
          <el-card class="glass-card" v-loading="loading">
            <template #header>
              <div class="card-header">
                <div style="display:flex;align-items:center">
                  <el-icon style="color:#1677ff;margin-right:6px"><PieChart /></el-icon>
                  <span class="title">节点状态分布</span>
                </div>
              </div>
            </template>
            <div style="display: flex; align-items: center; gap: 30px;">
              <DonutChart :data="nodeDonutData" :centerText="String(kpi.totalNodes)" centerSub="总节点数" style="width:120px;height:120px;flex-shrink:0"/>
              <div class="legend-list">
                <div class="legend-item">
                  <span class="legend-dot" style="background: #20b26b;"></span>
                  <span class="legend-label">在线</span>
                  <span class="legend-value">{{ kpi.onlineNodes }} ({{ kpi.healthRate }}%)</span>
                </div>
                <div class="legend-item">
                  <span class="legend-dot" style="background: #1677ff;"></span>
                  <span class="legend-label">离线</span>
                  <span class="legend-value">{{ kpi.offlineNodes }} ({{ kpi.alertRate }}%)</span>
                </div>
                <div class="legend-item">
                  <span class="legend-dot" style="background: #f45050;"></span>
                  <span class="legend-label">不可用</span>
                  <span class="legend-value">{{ kpi.unavailableNodes }} ({{ kpi.totalNodes > 0 ? ((kpi.unavailableNodes / kpi.totalNodes) * 100).toFixed(0) + '%' : '0%' }})</span>
                </div>
              </div>
            </div>
          </el-card>

          <el-card class="glass-card" v-loading="loading">
            <template #header>
              <div class="card-header">
                <span class="title">节点拓扑图</span>
                <el-icon style="cursor: pointer;" @click="topoExpanded = !topoExpanded">
                  <FullScreen />
                </el-icon>
              </div>
            </template>
            <div class="topology-view" :style="{ height: topoExpanded ? '280px' : '180px' }">
              <div class="connection-lines">
                <div class="line line-h"><i class="flow-dot"></i></div>
                <div class="line line-v" :style="topoLineStyle(0)"><i class="flow-dot"></i></div>
                <div class="line line-v" :style="topoLineStyle(1)"><i class="flow-dot"></i></div>
                <div class="line line-v" :style="topoLineStyle(2)"><i class="flow-dot"></i></div>
              </div>
              <div class="top-node control-node">
                <span class="node-status on"></span>
                <span class="node-name">控制节点</span>
                <span class="node-ip">{{ controlNodeIp }}</span>
              </div>
              <div
                v-for="(n, i) in nodeRows.slice(0, 3)"
                :key="n.id"
                :class="['top-node', 'worker-node', { offline: n.status === '离线' || n.status === 'OFFLINE' }]"
                :style="getTopoPosition(i)"
              >
                <span class="node-status" :class="{ off: n.status === '离线' || n.status === 'OFFLINE' }"></span>
                <span class="node-name">{{ (n.name || n.node_name) || 'node-0' + (i + 1) }}</span>
                <span class="node-ip">{{ n.ip || n.host }}</span>
              </div>
              <span v-if="nodeRows.length > 3" class="topo-more">+{{ nodeRows.length - 3 }} 个节点</span>
            </div>
          </el-card>
        </div>

        <el-card class="glass-card" style="margin-top: 20px;" v-loading="loading">
          <template #header>
            <div class="card-header">
              <div style="display:flex;align-items:center">
                <el-icon style="color:#1677ff;margin-right:6px"><Warning /></el-icon>
                <span class="title">节点告警列表</span>
              </div>
              <el-button link type="primary" @click="$router.push('/audit')">查看全部</el-button>
            </div>
          </template>
          <div class="table-container">
            <el-table :data="visibleAlerts" height="180">
              <el-table-column prop="level" label="告警级别" width="100">
                <template #default="s">
                  <span :class="['status-badge', getAlertLevelClass(s.row.level)]">
                    <span class="dot"></span>
                    {{ s.row.level }}
                  </span>
                </template>
              </el-table-column>
              <el-table-column prop="node" label="节点名称" width="120" />
              <el-table-column prop="content" label="告警内容" />
              <el-table-column prop="time" label="告警时间" width="180" />
              <el-table-column prop="status" label="状态" width="100">
                <template #default="s">
                  <span :class="['status-badge', s.row.status === '未处理' ? 'status-danger' : 'status-success']">
                    <span class="dot"></span>
                    {{ s.row.status }}
                  </span>
                </template>
              </el-table-column>
              <el-table-column label="操作" width="80">
                <template #default="s">
                  <el-button link type="primary" @click="showAlertDetail(s.row)">详情</el-button>
                </template>
              </el-table-column>
            </el-table>
          </div>
        </el-card>
      </div>

      <aside class="sidebar-section">
        <el-card class="glass-card" v-loading="loading">
          <template #header>
            <div class="card-header">
              <div style="display:flex;align-items:center">
                <el-icon style="color:#1677ff;margin-right:6px"><CircleCheck /></el-icon>
                <span class="title">系统健康状态</span>
              </div>
            </div>
          </template>
          <div style="display: flex; align-items: center; gap: 22px;">
            <DonutChart :data="healthDonutData" :centerText="`${kpi.healthRate}%`" centerSub="健康度" style="width:120px;height:120px;flex-shrink:0"/>
            <div class="legend-list">
              <div class="legend-item">
                <span class="legend-dot" style="background: #20b26b;"></span>
                <span class="legend-label">健康</span>
                <span class="legend-value">{{ kpi.onlineNodes }}</span>
              </div>
              <div class="legend-item">
                <span class="legend-dot" style="background: #f59e0b;"></span>
                <span class="legend-label">告警</span>
                <span class="legend-value">{{ kpi.alertNodes }}</span>
              </div>
              <div class="legend-item">
                <span class="legend-dot" style="background: #f45050;"></span>
                <span class="legend-label">异常</span>
                <span class="legend-value">{{ kpi.unavailableNodes }}</span>
              </div>
            </div>
          </div>
        </el-card>

        <el-card class="glass-card" v-loading="loading">
          <template #header>
            <div class="card-header">
              <div style="display:flex;align-items:center">
                <el-icon style="color:#1677ff;margin-right:6px"><Bell /></el-icon>
                <span class="title">告警统计</span>
              </div>
              <el-button link type="primary" @click="$router.push('/audit')">
                查看全部
                <el-icon style="font-size:12px;vertical-align:middle"><ArrowRight /></el-icon>
              </el-button>
            </div>
          </template>
          <el-tabs v-model="alertTab">
            <el-tab-pane label="今日" name="today" />
            <el-tab-pane label="近7天" name="7" />
            <el-tab-pane label="近30天" name="30" />
          </el-tabs>
          <div style="display: grid; grid-template-columns: repeat(3, minmax(0, 1fr)); gap: 16px; margin-top: 16px;">
            <div>
              <div class="small muted">告警总数</div>
              <h2>{{ alertStats.total }}</h2>
            </div>
            <div>
              <div class="small muted">未处理</div>
              <h2 style="color: #f45050;">{{ alertStats.unhandled }}</h2>
            </div>
            <div>
              <div class="small muted">已处理</div>
              <h2 style="color: #20b26b;">{{ alertStats.handled }}</h2>
            </div>
          </div>
          <div style="margin-top: 16px;">
            <div class="progress-row">
              <span>严重</span>
              <div class="bar red"><span :style="{ width: alertStats.severePct + '%' }"></span></div>
              <span>{{ alertStats.severe }}</span>
            </div>
            <div class="progress-row">
              <span>警告</span>
              <div class="bar orange"><span :style="{ width: alertStats.warningPct + '%' }"></span></div>
              <span>{{ alertStats.warning }}</span>
            </div>
            <div class="progress-row">
              <span>信息</span>
              <div class="bar green"><span :style="{ width: alertStats.infoPct + '%' }"></span></div>
              <span>{{ alertStats.info }}</span>
            </div>
          </div>
        </el-card>

        <el-card class="glass-card" v-loading="loading">
          <template #header>
            <div class="card-header">
              <div style="display:flex;align-items:center">
                <el-icon style="color:#1677ff;margin-right:6px"><TrendCharts /></el-icon>
                <span class="title">资源使用趋势（平均值）</span>
              </div>
              <el-select v-model="trendRange" style="width: 120px;">
                <el-option label="近24小时" value="24h" />
                <el-option label="近7天" value="7d" />
                <el-option label="近30天" value="30d" />
              </el-select>
            </div>
          </template>
          <ResourceTrendChart :data="trendData" :range="trendRange" />
        </el-card>
      </aside>
    </div>

    <el-dialog v-model="showAddDialog" title="添加节点" width="520px">
      <el-form :model="newNode" label-width="100px">
        <el-form-item label="节点名称">
          <el-input v-model="newNode.name" placeholder="如 node-04" />
        </el-form-item>
        <el-form-item label="IP地址">
          <el-input v-model="newNode.host" placeholder="192.168.x.x" />
        </el-form-item>
        <el-form-item label="架构">
          <el-select v-model="newNode.arch" style="width: 100%">
            <el-option label="LoongArch" value="LoongArch" />
            <el-option label="x86_64" value="x86_64" />
            <el-option label="aarch64" value="aarch64" />
          </el-select>
        </el-form-item>
        <el-form-item label="系统版本">
          <el-input v-model="newNode.os" placeholder="如 Kylin V11" />
        </el-form-item>
        <el-form-item label="执行账户">
          <el-input v-model="newNode.account" placeholder="ops_ro" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="showAddDialog = false">取消</el-button>
        <el-button type="primary" @click="addNode" :loading="addingNode">确认添加</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="showDetailDialog" :title="'节点详情 - ' + (detailNode?.name || detailNode?.node_name || '')" width="600px">
      <template v-if="detailNode">
        <el-descriptions :column="2" border>
          <el-descriptions-item label="节点名称">{{ detailNode.name || detailNode.node_name }}</el-descriptions-item>
          <el-descriptions-item label="状态">
            <span :class="['status-badge', getStatusClass(detailNode)]">
              <span class="dot"></span>
              {{ detailNode.status === 'ONLINE' ? '在线' : detailNode.status === 'OFFLINE' ? '离线' : detailNode.status }}
            </span>
          </el-descriptions-item>
          <el-descriptions-item label="IP地址">{{ detailNode.ip || detailNode.host }}</el-descriptions-item>
          <el-descriptions-item label="架构">{{ detailNode.arch || '-' }}</el-descriptions-item>
          <el-descriptions-item label="系统版本">{{ detailNode.os || detailNode.os_version || '-' }}</el-descriptions-item>
          <el-descriptions-item label="运行时间">{{ detailNode.uptime || '-' }}</el-descriptions-item>
          <el-descriptions-item label="CPU使用率">{{ detailNode.cpu || 0 }}%</el-descriptions-item>
          <el-descriptions-item label="内存使用率">{{ detailNode.memory || 0 }}%</el-descriptions-item>
          <el-descriptions-item label="磁盘使用率">{{ detailNode.disk || 0 }}%</el-descriptions-item>
          <el-descriptions-item label="负载">{{ detailNode.load || '-' }}</el-descriptions-item>
        </el-descriptions>
        <div style="margin-top: 16px;">
          <el-button type="primary" @click="testNodeConnection(detailNode)" :loading="testingNode">
            <el-icon><Connection /></el-icon>
            测试连通性
          </el-button>
          <span v-if="testResult && testResult.ok" class="status-badge status-success" style="margin-left: 12px;">
            <el-icon style="vertical-align: middle;"><CircleCheck /></el-icon>
            连通正常 ({{ testResult.latency }}ms)
          </span>
          <span v-else-if="testResult && !testResult.ok" class="status-badge status-danger" style="margin-left: 12px;">
            <el-icon style="vertical-align: middle;"><CircleClose /></el-icon>
            不可达
          </span>
        </div>
      </template>
      <template #footer>
        <el-button @click="showDetailDialog = false">关闭</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="showAlertDetailDialog" title="告警详情" width="500px">
      <template v-if="alertDetail">
        <el-descriptions :column="1" border>
          <el-descriptions-item label="告警级别">
            <span :class="['status-badge', getAlertLevelClass(alertDetail.level)]">
              <span class="dot"></span>
              {{ alertDetail.level }}
            </span>
          </el-descriptions-item>
          <el-descriptions-item label="节点">{{ alertDetail.node }}</el-descriptions-item>
          <el-descriptions-item label="内容">{{ alertDetail.content }}</el-descriptions-item>
          <el-descriptions-item label="时间">{{ alertDetail.time }}</el-descriptions-item>
          <el-descriptions-item label="状态">{{ alertDetail.status }}</el-descriptions-item>
        </el-descriptions>
      </template>
      <template #footer>
        <el-button @click="showAlertDetailDialog = false">关闭</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="showAgentPanel" title="智能体控制面板" width="600px">
      <div class="agent-panel">
        <div class="ap-section">
          <div class="ap-title">智能体状态</div>
          <div class="ap-status">
            <span :class="['ap-status-dot', agentStatus.active ? 'active' : 'inactive']"></span>
            <span>{{ agentStatus.active ? '已激活' : '未激活' }}</span>
            <span class="ap-mode">{{ agentStatus.mode }}</span>
          </div>
        </div>

        <div class="ap-section">
          <div class="ap-title">控制操作</div>
          <div class="ap-actions">
            <el-button
              :type="agentStatus.active ? 'warning' : 'primary'"
              @click="toggleProactiveMode"
            >
              <el-icon><Switch /></el-icon>
              {{ agentStatus.active ? '切换为辅助模式' : '激活主动模式' }}
            </el-button>
            <el-button @click="triggerInspection"><el-icon><Aim /></el-icon>执行巡检</el-button>
            <el-button @click="triggerOptimize"><el-icon><MagicStick /></el-icon>自我优化</el-button>
          </div>
        </div>

        <div class="ap-section" v-if="agentStatus.inspectionReport">
          <div class="ap-title">巡检报告</div>
          <div class="ap-report">
            <div class="ar-row">
              <span>节点总数</span>
              <span>{{ agentStatus.inspectionReport.totalNodes }}</span>
            </div>
            <div class="ar-row">
              <span>健康节点</span>
              <span style="color: #20b26b;">{{ agentStatus.inspectionReport.healthy }}</span>
            </div>
            <div class="ar-row">
              <span>告警节点</span>
              <span style="color: #f59e0b;">{{ agentStatus.inspectionReport.warning }}</span>
            </div>
            <div class="ar-row">
              <span>异常节点</span>
              <span style="color: #f45050;">{{ agentStatus.inspectionReport.critical }}</span>
            </div>
          </div>
        </div>

        <div class="ap-section">
          <div class="ap-title">功能说明</div>
          <ul class="ap-help">
            <li><strong>主动模式</strong>: 智能体自动感知系统状态，发现异常自动告警</li>
            <li><strong>辅助模式</strong>: 仅响应用户请求，不主动检测</li>
            <li><strong>执行巡检</strong>: 立即执行一次全节点健康检查</li>
            <li><strong>自我优化</strong>: 分析历史数据，优化诊断策略</li>
          </ul>
        </div>
      </div>
      <template #footer>
        <el-button @click="showAgentPanel = false">关闭</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup lang="ts">
import { ref, computed, onMounted, onUnmounted, watch } from 'vue';
import { api } from '../api';
import { ElMessage, ElMessageBox } from 'element-plus';
import { Monitor, PieChart, Warning, CircleCheck, CircleClose, Bell, TrendCharts, Grid, Tickets, Refresh, Plus, Cpu, FullScreen, ArrowRight, Connection, Switch, Aim, MagicStick, View, Delete } from '@element-plus/icons-vue';
import ResourceTrendChart from '../components/ResourceTrendChart.vue';
import DonutChart from '../components/DonutChart.vue';
import './Dashboard.scss';

const loading = ref(false);
const nodeFilter = ref('all');
const nodeSearch = ref('');
const nodePage = ref(1);
const nodePageSize = ref(10);
const showAddDialog = ref(false);
const showDetailDialog = ref(false);
const showAlertDetailDialog = ref(false);
const showAgentPanel = ref(false);
const addingNode = ref(false);
const testingNode = ref(false);
const alertTab = ref('today');
const trendRange = ref('24h');
const topoExpanded = ref(false);
const testResult = ref<any>(null);
const detailNode = ref<any>(null);
const alertDetail = ref<any>(null);

const nodeRows = ref<any[]>([]);
const alertRows = ref<any[]>([]);
const dashSummary = ref<any>({});

interface DashboardAgentStatus {
  active: boolean;
  mode: string;
  memoryStats: Record<string, unknown>;
  inspectionReport: { totalNodes: number; healthy: number; warning: number; critical: number } | null;
}
const agentStatus = ref<DashboardAgentStatus>({
  active: false,
  mode: '辅助模式',
  memoryStats: {},
  inspectionReport: null
});

const newNode = ref({ name: '', host: '', arch: 'LoongArch', os: 'Kylin V11', account: 'ops_ro' });
const refreshTimer = ref<number | null>(null);
const controlNodeIp = computed(() => nodeRows.value[0]?.ip || nodeRows.value[0]?.host || '--');

// 趋势数据（从后端 API 获取）
const trendData = ref<{ cpu: number[]; mem: number[]; disk: number[] }>({ cpu: [], mem: [], disk: [] });

// 加载趋势数据
async function loadTrendData() {
  try {
    const r: any = await api.agentCore.metricsTrend(trendRange.value);
    if (r?.data) {
      trendData.value = {
        cpu: r.data.cpu || [],
        mem: r.data.mem || [],
        disk: r.data.disk || []
      };
    }
  } catch (e) {
    console.warn('加载趋势数据失败:', e);
  }
}

const filteredNodes = computed(() => {
  let list = nodeRows.value;
  if (nodeFilter.value === '在线') list = list.filter(n => n.status === '在线' || n.status === 'ONLINE');
  if (nodeFilter.value === '离线') list = list.filter(n => n.status === '离线' || n.status === 'OFFLINE');
  if (nodeSearch.value) {
    const q = nodeSearch.value.toLowerCase();
    list = list.filter(n => (n.name || n.node_name || '').toLowerCase().includes(q) || (n.ip || n.host || '').toLowerCase().includes(q));
  }
  return list;
});

/** 按告警时间范围（今日/近7天/近30天）过滤告警列表 */
function filterAlertsByRange(list: any[]) {
  const tab = alertTab.value;
  const now = new Date();
  let cutoff = 0;
  if (tab === 'today') {
    cutoff = new Date(now.getFullYear(), now.getMonth(), now.getDate()).getTime();
  } else if (tab === '7') {
    cutoff = now.getTime() - 7 * 24 * 3600 * 1000;
  } else {
    cutoff = now.getTime() - 30 * 24 * 3600 * 1000;
  }
  return list.filter((a) => {
    if (!a.time) return true;
    const t = new Date(String(a.time).replace('T', ' ')).getTime();
    return Number.isNaN(t) || t >= cutoff;
  });
}

/** 当前时间范围下可见的告警 */
const visibleAlerts = computed(() => filterAlertsByRange(alertRows.value));

const kpi = computed(() => {
  const nodes = nodeRows.value;
  const online = nodes.filter(n => n.status === '在线' || n.status === 'ONLINE').length;
  const offline = nodes.filter(n => n.status === '离线' || n.status === 'OFFLINE').length;
  const alert = nodes.filter(n => n.tag === '告警').length;
  const total = nodes.length;
  const healthRate = total > 0 ? Math.round((online / total) * 100 * 10) / 10 : 0;
  const alertRate = total > 0 ? Math.round((alert / total) * 100 * 10) / 10 : 0;
  const loads = nodes.filter(n => n.load && n.load !== '-').map(n => {
    const parts = String(n.load).split('/');
    return parseFloat(parts[0]) || 0;
  });
  const avgLoad = loads.length > 0 ? (loads.reduce((a, b) => a + b, 0) / loads.length).toFixed(2) : '0.00';
  return { totalNodes: total, onlineNodes: online, offlineNodes: offline, alertNodes: alert, unavailableNodes: 0, healthRate, alertRate, runningTasks: dashSummary.value.runningTasks ?? 0, totalRuns: dashSummary.value.totalRuns ?? 0, avgLoad, loadTrend: dashSummary.value.loadTrend || '--' };
});

// 节点状态分布（在线 / 离线 / 不可用）
const nodeDonutData = computed(() => [
  { name: '在线', value: kpi.value.onlineNodes, color: '#20b26b' },
  { name: '离线', value: kpi.value.offlineNodes, color: '#1677ff' },
  { name: '不可用', value: kpi.value.unavailableNodes, color: '#f45050' }
]);

// 系统健康状态（健康 / 告警 / 异常）
const healthDonutData = computed(() => [
  { name: '健康', value: kpi.value.healthRate, color: '#20b26b' },
  { name: '告警', value: kpi.value.alertRate, color: '#f59e0b' },
  { name: '异常', value: Math.max(0, 100 - kpi.value.healthRate - kpi.value.alertRate), color: '#f45050' }
]);

const alertStats = computed(() => {
  const all = filterAlertsByRange(alertRows.value);
  const severe = all.filter(a => a.level === '严重').length;
  const warning = all.filter(a => a.level === '警告').length;
  const info = all.filter(a => a.level === '信息').length;
  const unhandled = all.filter(a => a.status === '未处理').length;
  const total = all.length;
  const max = Math.max(severe, warning, info, 1);
  return { total, unhandled, handled: total - unhandled, severe, warning, info, severePct: Math.round((severe / max) * 100), warningPct: Math.round((warning / max) * 100), infoPct: Math.round((info / max) * 100) };
});

function getStatusClass(row: any) {
  const s = row.status;
  if (s === '在线' || s === 'ONLINE') return 'status-online';
  if (s === '离线' || s === 'OFFLINE') return 'status-offline';
  if (row.tag === '告警') return 'status-warning';
  return 'status-offline';
}

function getAlertLevelClass(level: string) {
  if (level === '严重') return 'status-danger';
  if (level === '警告') return 'status-warning';
  return 'status-online';
}

function nodeTagText(row: any) {
  if (row.tag) return row.tag;
  const s = row.status;
  if (s === '在线' || s === 'ONLINE') return '生产';
  if (s === '离线' || s === 'OFFLINE') return '离线';
  return '未知';
}

// 拓扑节点弧形分布：两侧低、中间凸起；延迟随序号递增形成先后浮现
// 节点与连接线共享同一位置常量，放大/收起时严格同步
const TOPO_POSITIONS = [
  { left: '16%', bottom: '8%', animationDelay: '0.12s' },
  { left: '50%', bottom: '20%', animationDelay: '0.24s' },
  { left: '84%', bottom: '8%', animationDelay: '0.36s' }
];

function getTopoPosition(index: number) {
  return TOPO_POSITIONS[index] || TOPO_POSITIONS[0];
}

function topoLineStyle(index: number) {
  const p = TOPO_POSITIONS[index] || TOPO_POSITIONS[0];
  // 线端伸入节点卡片内部 44px，hover 上浮也不会脱离
  return { left: p.left, bottom: `calc(${p.bottom} + 44px)` };
}

async function refreshAll() {
  const isFirstLoad = nodeRows.value.length === 0;
  if (isFirstLoad) loading.value = true;
  try {
    const dashR: any = await api.dashboard();
    if (dashR?.data) {
      const d = dashR.data;
      dashSummary.value = d;
      if (d.alerts && Array.isArray(d.alerts)) {
        alertRows.value = d.alerts;
      }
    }

    const nodesR: any = await api.nodes();
    let rawNodes: any[] = [];
    if (nodesR?.data && Array.isArray(nodesR.data)) {
      rawNodes = nodesR.data;
    } else if (nodesR && Array.isArray(nodesR)) {
      rawNodes = nodesR;
    }
    nodeRows.value = rawNodes.map((n: any) => ({
      ...n,
      name: n.name || n.node_name,
      ip: n.ip || n.host,
      os: n.os || n.os_version,
      uptime: n.uptime || '-',
      cpu: n.cpu ?? 0,
      memory: n.memory ?? 0,
      disk: n.disk ?? 0,
      load: n.load || '-',
    }));

    await loadAgentStatus();
    await loadTrendData();

    if (isFirstLoad) ElMessage.success('数据已刷新');
  } catch {
    ElMessage.error('节点数据加载失败');
  }
  finally { loading.value = false; }
}

async function loadAgentStatus() {
  try {
    const r: any = await api.agentCore.proactiveStatus();
    if (r?.data) {
      agentStatus.value.active = r.data.enabled || false;
      agentStatus.value.mode = r.data.enabled ? '主动模式' : '辅助模式';
    }
  } catch (e) {
    console.warn('加载智能体状态失败:', e);
  }
}

async function toggleProactiveMode() {
  const newState = !agentStatus.value.active;
  try {
    await api.agentCore.setProactiveMode(newState);
    agentStatus.value.active = newState;
    agentStatus.value.mode = newState ? '主动模式' : '辅助模式';
    ElMessage.success(newState ? '已激活主动感知模式' : '已切换为辅助模式');
  } catch (e) {
    ElMessage.error('切换模式失败');
  }
}

async function triggerInspection() {
  try {
    const r: any = await api.agentCore.inspectionReport();
    if (r?.data) {
      agentStatus.value.inspectionReport = r.data;
      showAgentPanel.value = true;
    }
  } catch (e) {
    ElMessage.error('获取巡检报告失败');
  }
}

async function triggerOptimize() {
  try {
    const r: any = await api.agentCore.optimize();
    if (r?.data) {
      ElMessage.success('优化完成，建议：' + (r.data.suggestions?.join('; ') || '无'));
    }
  } catch (e) {
    ElMessage.error('优化失败');
  }
}

async function addNode() {
  if (!newNode.value.name || !newNode.value.host) {
    ElMessage.warning('请填写节点名称和IP地址');
    return;
  }
  addingNode.value = true;
  try {
    const r: any = await api.createNode({
      name: newNode.value.name,
      host: newNode.value.host,
      os: newNode.value.os || '',
      arch: newNode.value.arch || ''
    });
    if (r?.code === '0' || r?.success) {
      const created = r.data || r;
      const n = {
        id: created.id,
        name: created.node_name || created.name,
        node_name: created.node_name || created.name,
        ip: created.host,
        host: created.host,
        arch: created.arch || newNode.value.arch,
        os: created.os_version || created.os || newNode.value.os,
        os_version: created.os_version || created.os,
        status: created.status === 'ONLINE' ? '在线' : '离线',
        uptime: '刚刚上线',
        cpu: 0,
        memory: 0,
        disk: 0,
        load: '-',
        users: 0,
        processes: 0,
        tag: '生产'
      };
      nodeRows.value.unshift(n);
      showAddDialog.value = false;
      newNode.value = { name: '', host: '', arch: 'LoongArch', os: 'Kylin V11', account: 'ops_ro' };
      ElMessage.success('节点添加成功');
    } else {
      ElMessage.error(r?.message || '添加节点失败');
    }
  } catch (e: any) {
    console.error('添加节点失败:', e);
    ElMessage.error(e?.message || '添加节点失败，请检查后端服务');
  } finally {
    addingNode.value = false;
  }
}

function showNodeDetail(node: any) {
  detailNode.value = node;
  testResult.value = null;
  showDetailDialog.value = true;
}

async function testNodeConnection(node: any) {
  testingNode.value = true;
  testResult.value = null;
  try {
    const r: any = await api.testNode(node.id);
    testResult.value = { ok: true, latency: r?.data?.latencyMs ?? r?.latencyMs ?? '-' };
    ElMessage.success('连通性测试通过');
  } catch {
    testResult.value = { ok: false, latency: 0 };
    ElMessage.error('节点不可达');
  }
  testingNode.value = false;
}

async function confirmDeleteNode(node: any) {
  try {
    await ElMessageBox.confirm(
      `确定要删除节点「${node.name || node.node_name}」吗？此操作不可恢复。`,
      '确认删除',
      {
        confirmButtonText: '确定',
        cancelButtonText: '取消',
        type: 'warning'
      }
    );
    const r: any = await api.deleteNode(node.id);
    if (r?.code === '0') {
      await refreshAll();
      ElMessage.success('节点删除成功');
    } else {
      ElMessage.error(r?.message || '删除失败');
    }
  } catch (e: any) {
    if (e !== 'cancel') {
      ElMessage.error(e?.message || '删除失败');
    }
  }
}

function showAlertDetail(alert: any) {
  alertDetail.value = alert;
  showAlertDetailDialog.value = true;
}

function onFilterChange() {
  nodePage.value = 1;
}
// 监听时间范围变化，重新加载趋势数据
watch(trendRange, () => {
  loadTrendData();
});

onMounted(() => {
  refreshAll();
  refreshTimer.value = window.setInterval(() => {
    refreshAll();
  }, 30000);
});

onUnmounted(() => {
  if (refreshTimer.value) {
    clearInterval(refreshTimer.value);
    refreshTimer.value = null;
  }
});
</script>
