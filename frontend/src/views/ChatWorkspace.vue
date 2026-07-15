﻿﻿﻿﻿﻿﻿﻿﻿﻿﻿﻿﻿﻿﻿﻿﻿﻿<template>
  <div class="cw-root">
    <!-- ====== 左侧会话列表 ====== -->
    <aside class="cw-sidebar">
      <div class="sidebar-head">
        <div class="brand">
          <el-icon class="brand-icon" size="26"><Cpu /></el-icon>
          <span class="brand-text">AegisOS</span>
        </div>
        <button class="btn-new-session" @click="createSession">
          <el-icon><Plus /></el-icon>
          新对话
        </button>
      </div>

      <div class="sidebar-search">
        <el-icon class="search-icon"><Search /></el-icon>
        <input v-model="convSearch" placeholder="搜索会话..." />
        <button v-if="convSearch" class="search-clear" @click="convSearch = ''">
          <el-icon><Close /></el-icon>
        </button>
      </div>

      <nav class="session-list">
        <div class="list-label">最近对话</div>
        <div
          v-for="c in filteredConversations"
          :key="c.session"
          :class="['session-card', activeSession === c.session ? 'active' : '', generatingSessionId === c.session ? 'generating' : '']"
          @click="switchSession(c)"
        >
          <div class="sc-top">
            <span class="sc-title" @dblclick.stop="startRename(c)" :title="'双击重命名'">{{ c.title || "会话" }}</span>
            <div class="sc-actions">
              <span v-if="generatingSessionId === c.session" class="sc-generating-badge" title="正在生成中">
                <span class="gen-ring"></span>生成中
              </span>
              <button
                class="sc-rename"
                title="重命名会话"
                @click.stop="startRename(c)"
              >
                <el-icon><EditPen /></el-icon>
              </button>
              <button
                class="sc-delete"
                title="删除会话"
                @click.stop="deleteConversation(c)"
              >
                <el-icon><Delete /></el-icon>
              </button>
            </div>
          </div>
          <div class="sc-meta">
            <span :class="['sc-status', statusDotClass(c.status)]">{{
              statusText(c.status) || c.status
            }}</span>
            <span class="sc-time">{{ c.time }}</span>
          </div>
        </div>
        <div
          v-if="conversations.length > 0"
          class="load-more"
          @click="loadRuns()"
        >
          共 {{ filteredConversations.length }} 个会话 · 点击刷新
        </div>
      </nav>

      <div class="sidebar-footer">
        <div :class="['sf-item', historyMode ? 'active' : '']" @click="historyMode = !historyMode; draftMode = false">
          <el-icon><Clock /></el-icon
          ><span>历史记录</span>
        </div>
        <div :class="['sf-item', draftMode ? 'active' : '']" @click="draftMode = !draftMode; historyMode = false">
          <el-icon><EditPen /></el-icon
          ><span>草稿</span>
        </div>
      </div>
    </aside>

    <!-- ====== 中间对话主区 ====== -->
    <section class="cw-main">
      <!-- 顶部栏 -->
      <header class="main-header">
        <div class="mh-left">
          <h1 class="mh-title">
            {{ activeTitle || "新对话" }}
            <span v-if="loading" class="mh-generating-badge">
              <span class="gen-ring"></span>正在生成中...
            </span>
          </h1>
          <div class="mh-meta" v-if="activeSession">
            <span class="mh-badge">#{{ activeSession }}</span>
            <span class="mh-sep">·</span>
            <span class="mh-time">{{ activeCreatedAt }}</span>
          </div>
        </div>
        <div class="mh-right">
          <template v-if="activeRunId && isRunning">
            <button class="btn-action danger" @click="cancelRun">
              <el-icon><VideoPause /></el-icon>
              取消
            </button>
          </template>
          <template v-if="activeRunId && isFailed">
            <button class="btn-action warning" @click="retryRun">
              <el-icon><Refresh /></el-icon>
              重试
            </button>
          </template>
          <template v-if="activeRunId && isCompleted">
            <button class="btn-action" @click="exportReport">
              <el-icon><Download /></el-icon>
              导出
            </button>
          </template>
          <button class="btn-action" @click="clearMessages">
            <el-icon><Delete /></el-icon>
            清空
          </button>
        </div>
      </header>

      <!-- 消息区 -->
      <div class="msg-area" ref="msgArea">
        <div class="msg-area-inner">
          <!-- 空状态 -->
          <div v-if="messages.length === 0 && !loading" class="empty-state">
            <div class="empty-visual">
              <div class="empty-orbit">
                <div class="orbit-ring r1"></div>
                <div class="orbit-ring r2"></div>
                <div class="orbit-ring r3"></div>
                <div class="orbit-core"></div>
              </div>
            </div>
            <h2>AegisOS 智能助手</h2>
            <p class="empty-desc">输入运维问题，AI 将为您分析并执行诊断操作</p>
            <div class="empty-prompts">
              <button
                v-for="p in quickPrompts"
                :key="p"
                class="prompt-chip"
                @click="sendQuickPrompt(p)"
              >
                <el-icon><Star /></el-icon>
                {{ p.length > 18 ? p.slice(0, 18) + "..." : p }}
              </button>
            </div>
          </div>

          <!-- 消息列表 -->
          <div v-for="(m, i) in messages" :key="i">
            <div
              :class="['msg-row', m.role === 'USER' ? 'msg-user' : 'msg-agent']"
            >
              <div class="msg-avatar">
                <template v-if="m.role === 'USER'">
                  <el-icon><User /></el-icon>
                </template>
                <template v-else>
                  <el-icon><Cpu /></el-icon>
                </template>
              </div>
              <div class="msg-body">
                <div class="msg-sender">
                  {{ m.role === "USER" ? "你" : "AegisOS" }}
                </div>
                <!-- AI 消息带思维链 -->
                <div
                  v-if="m.role !== 'USER' && m.thinking?.steps?.length"
                  class="think-inline"
                  :class="{ collapsed: m._thinkCollapsed }"
                >
                  <div
                    class="think-head"
                    @click="m._thinkCollapsed = !m._thinkCollapsed"
                    style="cursor: pointer"
                  >
                    <el-icon size="14"><CircleCheck /></el-icon>
                    <span style="font-size: 12px; font-weight: 600"
                      >思考过程</span
                    >
                    <span style="font-size: 11px; color: #9ca3af"
                      >{{ m.thinking?.steps?.length || 0 }} 步<span v-if="m.thinking?.elapsedTime"> / {{ m.thinking.elapsedTime }}s</span></span
                    >
                    <el-icon class="think-chevron" :class="{ open: !m._thinkCollapsed }" size="14"><ArrowDown /></el-icon>
                  </div>
                  <div class="think-steps" v-show="!m._thinkCollapsed">
                    <div
                      v-for="(s, si) in m.thinking?.steps || []"
                      :key="si"
                      :class="['ts-row', s.status]"
                    >
                      <el-icon class="ts-dot-green" size="12"><Check /></el-icon>
                      <span class="ts-label">{{ s.label }}</span>
                    </div>
                    <div
                      v-for="(c, ci) in m.thinking?.cards || []"
                      :key="ci"
                      class="ev-card"
                    >
                      <span class="ev-badge">{{
                        c.type === "tool_exec"
                          ? "执行"
                          : c.type === "tot"
                            ? "🧠ToT"
                            : c.type === "safety"
                              ? "审查"
                              : "信息"
                      }}</span>
                      <span class="ev-text">{{ c.summary }}</span>
                    </div>
                  </div>
                </div>
                <div class="msg-bubble">
                  <div class="msg-text markdown-body" v-html="renderMdWithCitations(m.content, m.citations)" @click="handleCitationClick($event, m.citations)"></div>
                </div>
                <!-- 引用标识 -->
                <div v-if="m.citations?.length" class="citation-foot">
                  <span class="cit-label">📚 引用 {{ m.citations.length }} 个知识库切片：</span>
                  <span
                    v-for="c in m.citations"
                    :key="c.index"
                    class="cit-badge"
                    @click="showCitation(c)"
                  >[{{ c.index }}] {{ c.docTitle }}</span>
                </div>
                <span class="msg-time">{{ typeof m.time === 'string' && m.time.includes('T') ? formatLocalTime(m.time) : m.time }}</span>
              </div>
            </div>
          </div>

          <!-- 多智能体并行执行面板 -->
          <div
            v-if="loading && isMultiAgent && subTaskProgress.length > 0"
            class="msg-row msg-agent"
          >
            <div class="msg-avatar">
              <el-icon><Cpu /></el-icon>
            </div>
            <div class="msg-body">
              <div class="msg-sender">🧠 多智能体协作</div>
              <div class="parallel-progress">
                <div class="pp-header">
                  <span class="pp-title">并行执行中</span>
                  <span class="pp-count">{{ completedSubTasks }}/{{ subTaskProgress.length }} 完成</span>
                </div>
                <div class="pp-tasks">
                  <div
                    v-for="task in subTaskProgress"
                    :key="task.taskId"
                    :class="['pp-task', task.status]"
                  >
                    <div class="pp-task-header">
                      <span class="pp-task-icon">{{ getAgentIcon(task.agentType) }}</span>
                      <span class="pp-task-label">{{ task.label }}</span>
                      <span :class="['pp-task-status', task.status]">
                        <span v-if="task.status === 'running'" class="status-spinner-sm"></span>
                        <span v-else-if="task.status === 'completed'" class="status-check">✓</span>
                        <span v-else-if="task.status === 'failed'" class="status-error">✗</span>
                        <span v-else class="status-pending">○</span>
                      </span>
                    </div>
                    <div class="pp-task-bar">
                      <div
                        class="pp-task-progress"
                        :style="{ width: getProgressWidth(task) }"
                      ></div>
                    </div>
                    <div v-if="task.duration" class="pp-task-time">{{ task.duration }}ms</div>
                  </div>
                </div>
              </div>
            </div>
          </div>

          <!-- 实时思考链（运行中） -->
          <div
            v-if="loading && (!isMultiAgent || thinkingSteps.length > 0)"
            class="msg-row msg-agent"
          >
            <div class="msg-avatar">
              <el-icon><Cpu /></el-icon>
            </div>
            <div class="msg-body">
              <div class="msg-sender">AegisOS</div>
              <div class="think-card">
                <div
                  class="think-head"
                  @click="
                    !loading ? (thinkingCollapsed = !thinkingCollapsed) : null
                  "
                  :style="!loading ? 'cursor:pointer' : ''"
                >
                  <span v-if="loading" class="think-spinner"></span>
                  <el-icon v-else size="16"><CircleCheck /></el-icon>
                  <span>{{ loading ? "智能体思考中" : "思考过程" }}</span>
                  <span class="think-timer" v-if="loading && elapsedTime"
                    >{{ elapsedTime }}s</span
                  >
                  <span class="think-timer" v-else
                    >{{
                      thinkingSteps.filter((s) => s.status === "done").length
                    }}/{{ thinkingSteps.length }} 步完成</span
                  >
                  <el-icon
                    v-if="!loading"
                    class="think-chevron"
                    :class="{ open: !thinkingCollapsed }"
                    size="14"
                  ><ArrowDown /></el-icon>
                </div>
                <div class="think-steps" v-show="loading || !thinkingCollapsed">
                  <div v-for="step in thinkingSteps" :key="step.key">
                    <div :class="['ts-row', step.status]">
                      <div class="ts-indicator">
                        <span
                          v-if="step.status === 'active'"
                          class="ts-spinner-sm"
                        ></span>
                        <el-icon v-else-if="step.status === 'done'" size="12"><Check /></el-icon>
                        <el-icon v-else-if="step.status === 'failed'" size="14"><Close /></el-icon>
                        <span v-else class="ts-dot-pending"></span>
                      </div>
                      <span class="ts-label">{{ step.label }}</span>
                      <span class="ts-detail" v-if="step.detail">{{
                        step.detail
                      }}</span>
                    </div>
                    <div
                      v-for="ev in evidenceCards.filter(
                        (c) => c.step === step.key,
                      )"
                      :key="ev.time"
                      class="ev-card"
                    >
                      <span
                        :class="[
                          'ev-badge',
                          ev.type === 'tot'
                            ? 'type-tot'
                            : ev.type === 'safety'
                              ? 'type-safety'
                              : ev.type === 'tool_exec' &&
                                  ev.summary?.includes('重规划')
                                ? 'type-replan'
                                : '',
                        ]"
                        >{{
                          ev.type === "input_check"
                            ? "安全"
                            : ev.type === "intent"
                              ? "意图"
                              : ev.type === "plan"
                                ? "规划"
                                : ev.type === "tool_exec"
                                  ? ev.summary?.includes("重规划")
                                    ? "🔄重规划"
                                    : "执行"
                                  : ev.type === "tot"
                                    ? "🧠ToT"
                                    : ev.type === "safety"
                                      ? "审查"
                                      : "信息"
                        }}</span
                      >
                      <span class="ev-text">{{ ev.summary }}</span>
                    </div>
                  </div>
                </div>
              </div>
            </div>
          </div>

          <!-- 审批交互卡片（对话内嵌，代替右侧面板） -->
          <div v-if="activeApproval" class="approval-inline-card">
            <div class="aic-icon">⏳</div>
            <div class="aic-body">
              <div class="aic-title">此操作需要审批</div>
              <div class="aic-plan">{{ activeApproval.title || '高危运维动作审批' }}</div>
              <div class="aic-plan-detail">{{ activeApproval.plan || '' }}</div>
              <div class="aic-actions">
                <button class="aic-btn aic-approve" @click="handleApproval(true)">批准并执行</button>
                <button class="aic-btn aic-reject" @click="handleApproval(false)">拒绝</button>
              </div>
            </div>
          </div>

          <!-- 流式输出 -->
          <div v-if="streamingContent" class="msg-row msg-agent">
            <div class="msg-avatar">
              <el-icon><Cpu /></el-icon>
            </div>
            <div class="msg-body">
              <div class="msg-sender">AegisOS</div>
              <div class="msg-bubble streaming markdown-body" v-html="renderMd(streamingContent) + `<span class='cursor'>|</span>`"></div>
            </div>
          </div>
        </div>
        <!-- /msg-area-inner -->
      </div>

      <!-- 输入区 -->
      <div class="composer">
        <div class="composer-inner">
          <textarea
            class="composer-input"
            v-model="input"
            placeholder="输入运维问题，Enter 发送，Shift+Enter 换行..."
            :rows="2"
            @keydown.enter.exact.prevent="sendMessage"
            @keydown.enter.shift.exact="input += '\n'"
            ref="inputRef"
          ></textarea>
          <div class="composer-bar">
            <div class="cb-left">
              <div
                class="cb-select"
                @click="nodeDropdownVisible = !nodeDropdownVisible"
              >
                <el-icon><Connection /></el-icon>
                <span>{{ selectedNodeName || "选择节点" }}</span>
                <el-icon class="chevron"><ArrowDown /></el-icon>
                <div v-if="nodeDropdownVisible" class="cb-dropdown" @click.stop>
                  <div
                    v-for="n in availableNodes"
                    :key="n.id"
                    class="cb-drop-item"
                    @click="
                      selectNode(n.id);
                      nodeDropdownVisible = false;
                    "
                  >
                    <span>{{ n.name || n.node_name }}</span>
                    <span
                      :class="[
                        'dot-sm',
                        n.status === '在线' || n.status === 'ONLINE'
                          ? 'dot-online'
                          : 'dot-offline',
                      ]"
                    ></span>
                  </div>
                </div>
              </div>
              <button
                :class="['cb-btn', useKnowledge ? 'active' : '']"
                @click="useKnowledge = !useKnowledge"
                title="知识库"
              >
                <el-icon><Reading /></el-icon>
              </button>
            </div>
            <button
              class="btn-send"
              :disabled="!input.trim() || loading"
              @click="sendMessage"
            >
              <el-icon><Promotion /></el-icon>
            </button>
          </div>
        </div>
      </div>
    </section>

    <!-- ====== 右侧监控面板 ====== -->
    <aside class="cw-right" :class="{ collapsed: rightCollapsed }">
      <button
        class="right-toggle"
        @click="rightCollapsed = !rightCollapsed"
        :title="rightCollapsed ? '展开面板' : '收起面板'"
      >
        <el-icon><component :is="rightCollapsed ? 'DArrowLeft' : 'DArrowRight'" /></el-icon>
      </button>

      <template v-if="!rightCollapsed">
        <!-- 当前节点 -->
        <div class="rp-card">
          <div class="rp-head">
            <span>当前节点</span>
            <span :class="['rp-dot', nodeOnline ? 'online' : 'offline']"></span>
          </div>
          <div class="rp-node-info" v-if="selectedNode">
            <div class="rp-node-name">
              {{ selectedNode.name || selectedNode.node_name }}
            </div>
            <div class="rp-node-row">
              <span>IP</span
              ><span>{{ selectedNode.host || selectedNode.ip }}</span>
            </div>
            <div class="rp-node-row">
              <span>架构</span><span>{{ selectedNode.arch || "-" }}</span>
            </div>
            <div class="rp-node-row">
              <span>运行</span><span>{{ selectedNode.uptime || "-" }}</span>
            </div>
          </div>
          <div class="rp-empty" v-else>未选择节点</div>
        </div>

        <!-- 系统指标 -->
        <div class="rp-card">
          <div class="rp-head">
            <span>系统指标</span>
            <button class="rp-refresh" @click="refreshMetrics">
              <el-icon><Refresh /></el-icon>
            </button>
          </div>
          <div class="rp-metrics">
            <div class="rm-item">
              <div class="rm-top">
                <span class="rm-label">CPU</span
                ><span
                  class="rm-val"
                  :style="{
                    color:
                      currentMetrics.cpu > 80
                        ? '#ef4444'
                        : currentMetrics.cpu > 60
                          ? '#f59e0b'
                          : '#22c55e',
                  }"
                  >{{ currentMetrics.cpu.toFixed(1) }}%</span
                >
              </div>
              <div class="rm-bar">
                <span
                  :style="{
                    width: currentMetrics.cpu + '%',
                    background:
                      currentMetrics.cpu > 80
                        ? '#ef4444'
                        : currentMetrics.cpu > 60
                          ? '#f59e0b'
                          : '#3b82f6',
                  }"
                ></span>
              </div>
              <div ref="cpuChart" class="rm-chart"></div>
            </div>
            <div class="rm-item">
              <div class="rm-top">
                <span class="rm-label">内存</span
                ><span
                  class="rm-val"
                  :style="{
                    color:
                      currentMetrics.memory > 85
                        ? '#ef4444'
                        : currentMetrics.memory > 65
                          ? '#f59e0b'
                          : '#22c55e',
                  }"
                  >{{ currentMetrics.memory.toFixed(1) }}%</span
                >
              </div>
              <div class="rm-bar">
                <span
                  :style="{
                    width: currentMetrics.memory + '%',
                    background:
                      currentMetrics.memory > 85
                        ? '#ef4444'
                        : currentMetrics.memory > 65
                          ? '#f59e0b'
                          : '#8b5cf6',
                  }"
                ></span>
              </div>
              <div ref="memChart" class="rm-chart"></div>
            </div>
            <div class="rm-item">
              <div class="rm-top">
                <span class="rm-label">磁盘</span
                ><span
                  class="rm-val"
                  :style="{
                    color:
                      currentMetrics.disk > 90
                        ? '#ef4444'
                        : currentMetrics.disk > 70
                          ? '#f59e0b'
                          : '#22c55e',
                  }"
                  >{{ currentMetrics.disk.toFixed(1) }}%</span
                >
              </div>
              <div class="rm-bar">
                <span
                  :style="{
                    width: currentMetrics.disk + '%',
                    background:
                      currentMetrics.disk > 90
                        ? '#ef4444'
                        : currentMetrics.disk > 70
                          ? '#f59e0b'
                          : '#f97316',
                  }"
                ></span>
              </div>
              <div ref="diskChart" class="rm-chart"></div>
            </div>
          </div>
          <div class="rm-footer">
            <span>负载 {{ currentMetrics.load }}</span>
            <span>运行 {{ currentMetrics.uptime }}</span>
          </div>
        </div>

        <!-- 智能体状态 -->
        <div class="rp-card agent-status-card">
          <div class="rp-head">
            <span>🧠 智能体状态</span>
            <span :class="['rp-dot', agentStatus.health === 'healthy' ? 'online' : agentStatus.health === 'warning' ? 'warning' : 'offline']"></span>
          </div>
          <div class="agent-status-grid">
            <div :class="['status-item', agentStatus.perception]">
              <span class="status-icon">👁️</span>
              <span class="status-label">感知</span>
              <span class="status-value">{{ perceptionText }}</span>
            </div>
            <div :class="['status-item', agentStatus.decision]">
              <span class="status-icon">🧠</span>
              <span class="status-label">决策</span>
              <span class="status-value">{{ decisionText }}</span>
            </div>
            <div :class="['status-item', agentStatus.memory]">
              <span class="status-icon">💾</span>
              <span class="status-label">记忆</span>
              <span class="status-value">{{ memoryText }}</span>
            </div>
          </div>
          <div v-if="recentAnomalies.length > 0" class="anomaly-alert">
            <div class="alert-title">⚠️ 检测到异常</div>
            <div v-for="anomaly in recentAnomalies.slice(0, 2)" :key="anomaly.id">
              <span>{{ anomaly.metric }}: {{ anomaly.value }} (阈值: {{ anomaly.threshold }})</span>
            </div>
          </div>
        </div>

        <!-- 主动监测 -->
        <div class="rp-card proactive-card">
          <div class="rp-head">
            <span>🔔 主动监测</span>
            <label class="proactive-switch">
              <input type="checkbox" v-model="proactiveMode" @change="toggleProactiveMode(proactiveMode)" />
              <span class="switch-track"></span>
            </label>
          </div>
          <div v-if="proactiveMode" class="proactive-active">
            <span class="active-indicator"></span>
            <span>智能体正在主动监测系统状态</span>
            <span v-if="lastActiveCheck">上次检查: {{ formatTime(new Date(lastActiveCheck)) }}</span>
          </div>
          <div v-else class="proactive-inactive">
            <span>主动监测已关闭</span>
            <span>开启后将自动检测异常并告警</span>
          </div>
        </div>

        <!-- 学习洞察 -->
        <div class="rp-card learning-card">
          <div class="rp-head">
            <span>💡 学习洞察</span>
            <button class="rp-refresh" @click="loadInsights">
              <el-icon><Refresh /></el-icon>
            </button>
          </div>
          <div v-for="insight in learningInsights" :key="insight.id" class="insight-item">
            <div class="insight-badge">{{ insight.type }}</div>
            <div class="insight-text">{{ insight.description }}</div>
            <div class="insight-confidence">置信度: {{ insight.confidence }}%</div>
          </div>
          <div v-if="learningInsights.length === 0" class="rp-empty">暂无学习洞察</div>
        </div>

        <!-- 沙箱状态 -->
        <div class="rp-card sandbox-card" v-if="sandboxStatus">
          <div class="rp-head">
            <span>📦 沙箱环境</span>
            <span :class="['rp-dot', sandboxStatus.status === 'running' ? 'online' : 'offline']"></span>
          </div>
          <div class="sandbox-info">
            <div class="sandbox-row"><span>状态</span><span>{{ sandboxStatus.status || '-' }}</span></div>
            <div class="sandbox-row"><span>容器数</span><span>{{ sandboxStatus.containers ?? '-' }}</span></div>
            <div class="sandbox-row"><span>内存</span><span>{{ sandboxStatus.memory || '-' }}</span></div>
          </div>
        </div>

        <!-- 快捷操作 -->
        <div class="rp-card">
          <div class="rp-head"><span>快捷操作</span></div>
          <div class="rp-quicks">
            <button @click="sendQuickPrompt('帮我做一次系统健康检查')">
              <el-icon><CircleCheck /></el-icon>
              健康检查
            </button>
            <button
              @click="sendQuickPrompt('帮我查看一下系统日志最近有哪些异常')"
            >
              <el-icon><Document /></el-icon>
              查看日志
            </button>
            <button
              @click="sendQuickPrompt('帮我分析磁盘空间占用情况并给出清理建议')"
            >
              <el-icon><Files /></el-icon>
              磁盘分析
            </button>
            <button @click="sendQuickPrompt('检查一下Nginx服务状态')">
              <el-icon><Monitor /></el-icon>
              服务检查
            </button>
          </div>
        </div>

        </template>
    </aside>

    <!-- 会话重命名对话框 -->
    <el-dialog v-model="showRenameDialog" title="重命名会话" width="380px" :close-on-click-modal="false">
      <el-form :model="renameForm">
        <el-form-item label="会话名称">
          <el-input v-model="renameForm.title" placeholder="请输入新的会话名称" maxlength="50" show-word-limit />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="showRenameDialog = false">取消</el-button>
        <el-button type="primary" @click="confirmRename">确认</el-button>
      </template>
    </el-dialog>

    <!-- 知识库引用抽屉 -->
    <el-drawer
      v-model="citationDrawerVisible"
      title="引用详情"
      direction="rtl"
      size="480px"
    >
      <template v-if="citationDetail">
        <div class="citation-detail">
          <div class="cit-meta">
            <span class="cit-index">[{{ citationDetail.index }}]</span>
            <span class="cit-score">相关度: {{ (citationDetail.score * 100).toFixed(0) }}%</span>
          </div>
          <div class="cit-doc">📄 {{ citationDetail.docTitle }}</div>
          <div class="cit-section" v-if="citationDetail.section">{{ citationDetail.section }}</div>
          <el-divider />
          <div class="cit-content">{{ citationDetail.snippet }}</div>
        </div>
      </template>
    </el-drawer>
  </div>
</template>

<script setup lang="ts">
import {
  ref,
  computed,
  nextTick,
  watch,
  onBeforeUnmount,
  onMounted,
  reactive,
} from "vue";
import { api } from "../api";
import { sseUrl } from "../api/http";
import { ElMessage, ElMessageBox } from "element-plus";
import * as echarts from "echarts";
import { marked } from "marked";
import hljs from "highlight.js";
import "highlight.js/styles/github.css";

marked.setOptions({
  breaks: true,
  gfm: true,
  highlight(code: string, lang: string) {
    if (lang && hljs.getLanguage(lang)) {
      return hljs.highlight(code, { language: lang }).value;
    }
    return hljs.highlightAuto(code).value;
  },
});

function renderMd(text: string): string {
  if (!text) return "";
  return marked.parse(text) as string;
}

/** 渲染 Markdown 并将 [N] 替换为引用高亮 */
function renderMdWithCitations(text: string, citations?: Citation[]): string {
  if (!text) return "";
  // 先将 [N] 标记替换为带样式的引用标识
  let highlighted = text.replace(/\[(\d+)\]/g, (_match, num) => {
    const idx = parseInt(num);
    const cit = citations?.find(c => c.index === idx);
    if (cit) {
      return `<span class="md-citation" data-citation="${idx}" title="${cit.docTitle}">[${num}]</span>`;
    }
    return `[${num}]`;
  });
  return marked.parse(highlighted) as string;
}

function showCitation(cit: Citation) {
  citationDetail.value = cit;
  citationDrawerVisible.value = true;
}

/** 处理段落内引用标签的点击事件（事件代理） */
function handleCitationClick(event: MouseEvent, citations?: Citation[]) {
  const target = event.target as HTMLElement;
  if (target.classList.contains('md-citation')) {
    const idx = parseInt(target.getAttribute('data-citation') || '0');
    const cit = citations?.find(c => c.index === idx);
    if (cit) showCitation(cit);
  }
}

interface Message {
  role: string;
  content: string;
  time?: string;
  plan?: any[];
  evidence?: any[];
  thinking?: { steps: ThinkStep[]; cards: EvidenceCard[]; elapsedTime?: number };
  citations?: Citation[];
}
interface Citation {
  index: number;
  chunkId: number;
  docTitle: string;
  kbId: number;
  section: string;
  score: number;
  snippet: string;
}
interface Conversation {
  title: string;
  desc: string;
  time: string;
  status: string;
  node: string;
  session: string;
  messages?: Message[];
  createdAt?: string;
  runId?: number;
}

const input = ref("");
const deepThink = ref(true);
const useKnowledge = ref(false);
const agentMode = ref<'normal' | 'multi' | 'smart'>('normal'); // 智能体模式
const multiAgentMode = computed(() => agentMode.value !== 'normal');
const loading = ref(false);
const sending = ref(false); // 防抖锁
const citationDrawerVisible = ref(false);
const citationDetail = ref<Citation | null>(null);
let lastSendTime = 0;
const convSearch = ref("");
const activeSession = ref("");
const activeTitle = ref("");
const activeStatus = ref("");
const activeCreatedAt = ref("");
const activeRunId = ref<number | null>(null);
const activeApproval = ref<any>(null);
const selectedNodeName = ref("");
const selectedModelName = ref("Mock（演示）");
const selectedNode = ref<any>(null);
const selectedNodeId = ref<string | number>(1);
const selectedModel = ref("mock");
const msgArea = ref<HTMLElement | null>(null);
const inputRef = ref<HTMLElement | null>(null);
const nodeDropdownVisible = ref(false);
const modelDropdownVisible = ref(false);
const rightCollapsed = ref(false);
const thinkingCollapsed = ref(false);
let eventSource: EventSource | null = null;

const conversations = ref<Conversation[]>([]);
const messages = ref<Message[]>([]);
const alerts = ref<any[]>([]);
const streamingContent = ref("");
const generatingSessionId = ref<string | null>(null); // 正在SSE生成中的session
// 保存正在生成中的会话运行时状态（切换走时暂存，切回来时恢复）
interface SessionRuntimeState {
  messages: Message[];
  thinkingSteps: ThinkStep[];
  evidenceCards: EvidenceCard[];
  streamingContent: string;
  isMultiAgent: boolean;
  subTaskProgress: SubTaskProgress[];
  runId: number;
  elapsedTime: number;
  elapsedTimerRef: any; // interval reference
}
const sessionRuntimeState = new Map<string, SessionRuntimeState>();

// SSE事件在后台会话不可见时，同步更新其运行时状态
function syncToRuntime(updater: (rt: SessionRuntimeState) => void) {
  const sid = generatingSessionId.value;
  if (!sid || sid === activeSession.value) return;
  let rt = sessionRuntimeState.get(sid);
  if (!rt) {
    // 如果运行时状态不存在（不应该发生），创建一个并保存当前状态
    rt = {
      messages: [],
      thinkingSteps: [],
      evidenceCards: [],
      streamingContent: "",
      isMultiAgent: false,
      subTaskProgress: [],
      runId: 0,
      elapsedTime: 0,
      elapsedTimerRef: null,
    };
    sessionRuntimeState.set(sid, rt);
  }
  updater(rt);
}

const availableNodes = ref<any[]>([]);
const availableModels = ref<{key: string, name: string}[]>([
  { key: 'mock', name: 'Mock（演示）' }
]);
const historyMode = ref(false); // 历史记录模式筛选
const draftMode = ref(false);   // 草稿模式筛选

async function loadModels() {
  try {
    const r: any = await api.agentCore.models();
    const data = r?.data || r;
    if (Array.isArray(data) && data.length > 0) {
      availableModels.value = data.map((m: any) => ({
        key: m.id || m.name || m.model,
        name: m.displayName || m.name || m.model || m.id
      }));
      // 自动选中第一个模型
      if (selectedModel.value === 'mock' && availableModels.value.length > 0) {
        selectModel(availableModels.value[0].key);
      }
    }
  } catch {
    /* keep defaults */
  }
}

interface ThinkStep {
  key: string;
  label: string;
  status: "pending" | "active" | "done" | "failed";
  detail?: string;
}
const thinkingSteps = ref<ThinkStep[]>([]);
const elapsedTime = ref(0);
let elapsedTimer: any = null;
interface EvidenceCard {
  step: string;
  type: string;
  summary: string;
  detail?: any;
  time?: string;
}
const evidenceCards = ref<EvidenceCard[]>([]);

interface SubTaskProgress {
  taskId: string;
  label: string;
  status: 'pending' | 'running' | 'completed' | 'failed';
  startTime?: number;
  duration?: number;
  result?: string;
  agentType?: string;
}
const subTaskProgress = ref<SubTaskProgress[]>([]);
const isMultiAgent = ref(false);

const agentStatus = reactive({
  perception: 'idle',
  decision: 'ready',
  memory: 'learning',
  health: 'healthy',
  lastInspection: null,
  anomalyCount: 0,
});

const recentAnomalies = ref<any[]>([]);
const proactiveMode = ref(false);
const lastActiveCheck = ref<number | null>(null);
const learningInsights = ref<any[]>([]);

const perceptionText = computed(() => {
  const map: Record<string, string> = {
    idle: '空闲',
    scanning: '扫描中',
    analyzing: '分析中',
    healthy: '正常',
  };
  return map[agentStatus.perception] || agentStatus.perception;
});

const decisionText = computed(() => {
  const map: Record<string, string> = {
    ready: '就绪',
    thinking: '思考中',
    deciding: '决策中',
    acting: '执行中',
  };
  return map[agentStatus.decision] || agentStatus.decision;
});

const memoryText = computed(() => {
  const map: Record<string, string> = {
    idle: '空闲',
    learning: '学习中',
    recalling: '回忆中',
    storing: '存储中',
  };
  return map[agentStatus.memory] || agentStatus.memory;
});

const statusStepMap: Record<string, string> = {
  CREATED: "创建任务",
  INPUT_CHECKING: "输入检查",
  COLLECTING_CONTEXT: "收集上下文",
  PLANNING: "规划中",
  SAFETY_CHECKING: "安全校验",
  WAITING_APPROVAL: "等待审批",
  APPROVED: "审批通过",
  EXECUTING: "执行工具",
  VERIFYING: "验证结果",
};

function initThinkingSteps() {
  thinkingSteps.value = Object.entries(statusStepMap).map(([k, v]) => ({
    key: k,
    label: v,
    status: "pending" as const,
  }));
  elapsedTime.value = 0;
  evidenceCards.value = [];
  thinkingCollapsed.value = false;
  startTimer();
}
function updateThinkingStep(statusKey: string, detail?: string) {
  const idx = thinkingSteps.value.findIndex((s) => s.key === statusKey);
  if (idx === -1) return;
  for (let i = 0; i < idx; i++) thinkingSteps.value[i].status = "done";
  thinkingSteps.value[idx].status = "active";
  if (detail) thinkingSteps.value[idx].detail = detail;
}
function markAllDone() {
  thinkingSteps.value.forEach((s) => {
    if (s.status !== "failed") s.status = "done";
  });
  stopTimer();
}
function markFailed(statusKey: string) {
  updateThinkingStep(statusKey);
  const s = thinkingSteps.value.find((s) => s.key === statusKey);
  if (s) s.status = "failed";
  stopTimer();
}
function startTimer() {
  stopTimer();
  elapsedTimer = setInterval(() => {
    elapsedTime.value++;
  }, 1000);
}
function stopTimer() {
  if (elapsedTimer) {
    clearInterval(elapsedTimer);
    elapsedTimer = null;
  }
}

const quickPrompts = [
  "帮我分析一下磁盘占用过高的原因",
  "检查8080端口被哪个进程占用",
  "系统负载突然升高，帮我排查",
  "Nginx服务响应变慢，分析原因",
];

const cpuChart = ref<HTMLElement | null>(null);
const memChart = ref<HTMLElement | null>(null);
const diskChart = ref<HTMLElement | null>(null);
let cpuInstance: echarts.ECharts | null = null;
let memInstance: echarts.ECharts | null = null;
let diskInstance: echarts.ECharts | null = null;
let metricsTimer: any = null;
const MAX_DATA = 30;

const currentMetrics = reactive({
  cpu: 0,
  memory: 0,
  disk: 0,
  load: "- / - / -",
  uptime: "-",
});
const cpuHistory: number[] = [];
const memHistory: number[] = [];
const diskHistory: number[] = [];

function getChartOption(
  title: string,
  color: string,
  data: number[],
  max: number,
) {
  return {
    grid: { top: 1, right: 4, bottom: 1, left: 4 },
    xAxis: { show: false, data: data.map((_, i) => i + 1) },
    yAxis: { show: false, min: 0, max: max > 0 ? Math.ceil(max * 1.2) : 100 },
    series: [
      {
        data,
        type: "line",
        smooth: true,
        symbol: "none",
        lineStyle: { color, width: 1.5 },
        areaStyle: {
          color: new echarts.graphic.LinearGradient(0, 0, 0, 1, [
            { offset: 0, color },
            { offset: 1, color: "rgba(255,255,255,0)" },
          ]),
        },
      },
    ],
  };
}

function initCharts() {
  if (cpuChart.value) {
    cpuInstance = echarts.init(cpuChart.value);
    cpuInstance.setOption(getChartOption("CPU", "#3b82f6", cpuHistory, 100));
  }
  if (memChart.value) {
    memInstance = echarts.init(memChart.value);
    memInstance.setOption(getChartOption("内存", "#8b5cf6", memHistory, 100));
  }
  if (diskChart.value) {
    diskInstance = echarts.init(diskChart.value);
    diskInstance.setOption(getChartOption("磁盘", "#f97316", diskHistory, 100));
  }
}

function addDataPoint(history: number[], val: number) {
  history.push(val);
  if (history.length > MAX_DATA) history.shift();
}
function updateCharts() {
  if (cpuInstance)
    cpuInstance.setOption(
      getChartOption("CPU", "#3b82f6", cpuHistory, 100),
      true,
    );
  if (memInstance)
    memInstance.setOption(
      getChartOption("内存", "#8b5cf6", memHistory, 100),
      true,
    );
  if (diskInstance)
    diskInstance.setOption(
      getChartOption("磁盘", "#f97316", diskHistory, 100),
      true,
    );
}

async function fetchAndUpdateCharts() {
  if (!selectedNodeId.value) return;
  try {
    const r: any = await api.nodeMetrics(selectedNodeId.value);
    const list = r?.data || r;
    if (!Array.isArray(list)) return;
    for (const m of list) {
      const v = Number(m.value) || 0;
      if (m.metric === "cpu") {
        currentMetrics.cpu = v;
        addDataPoint(cpuHistory, v);
      } else if (m.metric === "memory") {
        currentMetrics.memory = v;
        addDataPoint(memHistory, v);
      } else if (m.metric === "disk") {
        currentMetrics.disk = v;
        addDataPoint(diskHistory, v);
      }
    }
    updateCharts();
  } catch {
    /* ignore */
  }
}

async function initTrendData() {
  if (!selectedNodeId.value) return;
  try {
    const r: any = await api.nodeTrends(selectedNodeId.value, "1h");
    const data = r?.data || r;
    if (data?.cpu) {
      data.cpu.forEach((v: number) => addDataPoint(cpuHistory, v));
      currentMetrics.cpu = data.cpu[data.cpu.length - 1] || 0;
    }
    if (data?.memory) {
      data.memory.forEach((v: number) => addDataPoint(memHistory, v));
      currentMetrics.memory = data.memory[data.memory.length - 1] || 0;
    }
    if (data?.disk) {
      data.disk.forEach((v: number) => addDataPoint(diskHistory, v));
      currentMetrics.disk = data.disk[data.disk.length - 1] || 0;
    }
    updateCharts();
  } catch {
    /* ignore */
  }
}

function resizeCharts() {
  cpuInstance?.resize();
  memInstance?.resize();
  diskInstance?.resize();
}

const filteredConversations = computed(() => {
  let list = conversations.value;
  if (historyMode.value) {
    // 历史记录：已完成或失败的会话
    list = list.filter((c) =>
      c.status === '已完成' || c.status === 'SUCCESS' ||
      c.status === '失败' || c.status === '已取消' ||
      c.status === 'FAILED' || c.status === 'CANCELLED'
    );
  }
  if (draftMode.value) {
    // 草稿：已创建但无实际消息的会话
    list = list.filter((c) =>
      c.status === '已创建' || c.status === 'CREATED' ||
      !c.desc
    );
  }
  if (convSearch.value) {
    const q = convSearch.value.toLowerCase();
    list = list.filter(
      (c) =>
        c.title.toLowerCase().includes(q) || c.desc.toLowerCase().includes(q),
    );
  }
  return list;
});

const nodeOnline = computed(
  () =>
    selectedNode.value?.status === "在线" ||
    selectedNode.value?.status === "ONLINE",
);

const isRunning = computed(
  () =>
    activeStatus.value === "进行中" ||
    activeStatus.value === "RUNNING" ||
    [
      "CREATED",
      "INPUT_CHECKING",
      "COLLECTING_CONTEXT",
      "PLANNING",
      "SAFETY_CHECKING",
      "EXECUTING",
      "VERIFYING",
      "WAITING_APPROVAL",
    ].includes(activeStatus.value),
);

const isFailed = computed(
  () =>
    activeStatus.value === "失败" ||
    ["FAILED", "BLOCKED", "CANCELLED", "TIMEOUT", "ROLLBACK_REQUIRED"].includes(
      activeStatus.value,
    ),
);

const isCompleted = computed(
  () => activeStatus.value === "已完成" || activeStatus.value === "SUCCESS",
);

const completedSubTasks = computed(() => 
  subTaskProgress.value.filter(t => t.status === 'completed').length
);

function getAgentIcon(agentType?: string): string {
  const icons: Record<string, string> = {
    perception: '👁️',
    decision: '🧠',
    executor: '⚡',
    memory: '💾',
    analyzer: '🔍',
  };
  return icons[agentType || ''] || '🤖';
}

function getProgressWidth(task: SubTaskProgress): string {
  if (task.status === 'completed') return '100%';
  if (task.status === 'running') return '50%';
  return '0%';
}

function statusTagClass(s: string) {
  if (!s) return "";
  if (
    [
      "进行中",
      "RUNNING",
      "CREATED",
      "EXECUTING",
      "PLANNING",
      "VERIFYING",
    ].includes(s)
  )
    return "tag-blue";
  if (["已完成", "SUCCESS"].includes(s)) return "tag-green";
  if (["失败", "FAILED", "BLOCKED", "CANCELLED", "TIMEOUT"].includes(s))
    return "tag-red";
  if (["待审批", "WAITING_APPROVAL"].includes(s)) return "tag-orange";
  return "tag-gray";
}

function statusDotClass(s: string) {
  const m: Record<string, string> = {
    SUCCESS: "success",
    FAILED: "failed",
    BLOCKED: "failed",
    CANCELLED: "failed",
    TIMEOUT: "failed",
    RUNNING: "running",
    EXECUTING: "running",
    CREATED: "running",
  };
  return (
    m[s] ||
    (s?.includes("进行")
      ? "running"
      : s?.includes("完成")
        ? "success"
        : s?.includes("失败")
          ? "failed"
          : "")
  );
}

function statusText(s: string) {
  const map: Record<string, string> = {
    CREATED: "已创建",
    INPUT_CHECKING: "输入检查中",
    COLLECTING_CONTEXT: "收集上下文",
    PLANNING: "规划中",
    SAFETY_CHECKING: "安全检查中",
    WAITING_APPROVAL: "等待审批",
    APPROVED: "已批准",
    EXECUTING: "执行中",
    VERIFYING: "验证中",
    RUNNING: "运行中",
    SUCCESS: "已完成",
    BLOCKED: "已阻断",
    FAILED: "失败",
    CANCELLED: "已取消",
    TIMEOUT: "超时",
    ROLLBACK_REQUIRED: "需回滚",
  };
  return map[s] || s;
}

function evidenceCols(evidence: any[]) {
  if (!evidence || evidence.length === 0) return [];
  return Object.keys(evidence[0]);
}

function scrollToBottom() {
  nextTick(() => {
    const el = msgArea.value;
    if (el) el.scrollTop = el.scrollHeight;
  });
}

async function loadNodes() {
  try {
    const r: any = await api.nodes();
    if (r?.data) availableNodes.value = r.data;
    else if (r?.code === '0' && r.data) availableNodes.value = r.data;
  } catch (e: any) {
    ElMessage.warning("节点列表加载失败：" + (e?.message || "未知错误"));
  }
}

async function loadRuns() {
  try {
    const [runsR, sessionsR]: any[] = await Promise.all([
      api.runs(),
      api.sessions(),
    ]);
    const raw = runsR?.data || runsR;
    const runList = Array.isArray(raw) ? raw : raw?.list || raw?.records || [];
    const sessionList = Array.isArray(sessionsR?.data) ? sessionsR.data : [];
    const sessionMap = new Map<number, any>();
    sessionList.forEach((s: any) => sessionMap.set(s.id, s));

    // 按 session_id 去重，每个 session 只保留最新的一条 run
    const seen = new Map<string, any>();
    for (const item of runList) {
      const sid = String(item.session_id || item.sessionId || item.id);
      if (!seen.has(sid) || item.id > seen.get(sid).id) {
        seen.set(sid, item);
      }
    }

    conversations.value = Array.from(seen.values()).map((item: any) => {
      const sid = item.session_id || item.sessionId || item.id;
      const sess = sessionMap.get(Number(sid));
      return {
        title:
          sess?.title && sess.title !== "新会话"
            ? sess.title
            : item.title || item.task_name || item.session_name || "会话",
        desc: item.description || item.summary || item.raw_input || "",
        time: formatLocalTime(
          sess?.updated_at ||
          sess?.created_at ||
          item.created_at ||
          item.createTime ||
          ""
        ),
        status: item.status || "",
        node: item.node_name || item.nodeName || "",
        session: String(sid),
        createdAt: item.created_at || item.createTime || "",
        runId: item.id || item.runId,
      };
    });
    // 按 runId 倒序排列（最新的在前）
    conversations.value.sort((a, b) => (b.runId || 0) - (a.runId || 0));
  } catch (e: any) {
    ElMessage.warning("会话列表加载失败：" + (e?.message || "未知错误"));
  }
}

async function loadAlerts() {
  try {
    const r: any = await api.dashboard();
    const raw = r?.data || r;
    const alertList = raw?.alerts || raw?.recentAlerts || [];
    if (Array.isArray(alertList) && alertList.length > 0)
      alerts.value = alertList;
  } catch (e: any) {
    ElMessage.warning("告警数据加载失败：" + (e?.message || "未知错误"));
  }
}

async function loadInitialData() {
  await Promise.all([loadNodes(), loadRuns(), loadAlerts()]);
  if (availableNodes.value.length > 0 && !selectedNode.value)
    selectNode(availableNodes.value[0].id || 1);
  // 默认选中第一个会话
  if (conversations.value.length > 0 && !activeSession.value) {
    switchSession(conversations.value[0]);
  }
}

function selectNode(id: string | number) {
  selectedNodeId.value = id;
  const n = availableNodes.value.find((x) => x.id === id);
  if (n) {
    selectedNode.value = n;
    selectedNodeName.value = n.name || n.node_name;
    currentMetrics.load = n.load || "- / - / -";
    currentMetrics.uptime = n.uptime || "-";
    nextTick(() => {
      fetchAndUpdateCharts();
    });
  }
}

function selectModel(cmd: string) {
  selectedModel.value = cmd;
  const map: Record<string, string> = {
    "qwen-plus": "通义千问 Plus",
    "qwen-max": "通义千问 Max",
    "deepseek-chat": "DeepSeek Chat",
    mock: "Mock（演示）",
  };
  selectedModelName.value = map[cmd] || cmd;
}

/* 智能体模式切换 */
const agentModeLabel = computed(() => {
  const map: Record<string, string> = { normal: '单智能体模式', multi: '多智能体协作模式', smart: '智能路由模式' };
  return map[agentMode.value];
});
const agentModeIcon = computed(() => {
  const map: Record<string, string> = { normal: 'User', multi: 'Connection', smart: 'Guide' };
  return map[agentMode.value];
});
function cycleAgentMode() {
  const modes: Array<'normal' | 'multi' | 'smart'> = ['normal', 'multi', 'smart'];
  const idx = modes.indexOf(agentMode.value);
  agentMode.value = modes[(idx + 1) % modes.length];
  ElMessage.info('已切换到：' + agentModeLabel.value);
}

/* 会话重命名 */
const showRenameDialog = ref(false);
const renameForm = ref({ session: '', title: '' });
function startRename(c: Conversation) {
  renameForm.value = { session: c.session, title: c.title };
  showRenameDialog.value = true;
}
async function confirmRename() {
  if (!renameForm.value.title.trim()) { ElMessage.warning('请输入会话名称'); return; }
  const conv = conversations.value.find(c => c.session === renameForm.value.session);
  if (conv) {
    conv.title = renameForm.value.title.trim();
    if (activeSession.value === conv.session) activeTitle.value = conv.title;
    // 尝试同步到后端
    try {
      await api.createSession({ sessionId: extractSessionId(conv.session), title: conv.title });
    } catch { /* 本地已更新 */ }
  }
  showRenameDialog.value = false;
  ElMessage.success('会话已重命名');
}

/* 沙箱状态 */
const sandboxStatus = ref<{ status: string; containers: number; memory: string } | null>(null);
async function loadSboxStatus() {
  try {
    const r: any = await api.agentCore.sandboxStatus();
    sandboxStatus.value = r?.data || r;
  } catch { /* ignore */ }
}

async function createSession() {
  const title = "新会话";
  try {
    const r: any = await api.createSession({
      nodeId: selectedNodeId.value,
      title,
      modelName: selectedModel.value,
    });
    const data = r?.data || r;
    const conv: Conversation = {
      title,
      desc: "",
      time: formatTime(new Date()),
      status: "已创建",
      node: selectedNodeName.value,
      session: data?.id ? String(data.id) : "conv_" + Date.now(),
      createdAt: formatLocalTime(new Date()),
      runId: data?.runId,
    };
    conversations.value.unshift(conv);
    switchSession(conv);
    ElMessage.success("会话已创建");
  } catch {
    const conv: Conversation = {
      title,
      desc: "",
      time: formatTime(new Date()),
      status: "已创建",
      node: selectedNodeName.value,
      session: "conv_" + Date.now(),
      createdAt: new Date().toISOString(),
    };
    conversations.value.unshift(conv);
    switchSession(conv);
    ElMessage.success("会话已创建（演示模式）");
  }
}

async function switchSession(c: Conversation) {
  // 保存当前会话的运行时状态（如果正在生成中）
  if (generatingSessionId.value && generatingSessionId.value !== c.session) {
    sessionRuntimeState.set(generatingSessionId.value, {
      messages: [...messages.value],
      thinkingSteps: thinkingSteps.value.map(s => ({ ...s })),
      evidenceCards: [...evidenceCards.value],
      streamingContent: streamingContent.value,
      isMultiAgent: isMultiAgent.value,
      subTaskProgress: subTaskProgress.value.map(t => ({ ...t })),
      runId: activeRunId.value || 0,
      elapsedTime: elapsedTime.value,
      elapsedTimerRef: elapsedTimer, // 暂存定时器引用
    });
    stopLocalTimer(); // 暂停计时器但保留引用
    loading.value = false;
    sending.value = false;
    // 不关闭 SSE，让后端继续生成
  } else if (!generatingSessionId.value) {
    closeSSE();
  }
  
  activeSession.value = c.session;
  activeTitle.value = c.title;
  activeStatus.value = c.status;
  activeCreatedAt.value = c.createdAt || "";
  activeRunId.value = c.runId || null;
  
  // 检查目标会话是否正在生成中
  const runtime = sessionRuntimeState.get(c.session);
  if (runtime && generatingSessionId.value === c.session) {
    // 恢复到生成中的状态
    messages.value = runtime.messages;
    thinkingSteps.value = runtime.thinkingSteps;
    evidenceCards.value = runtime.evidenceCards;
    streamingContent.value = runtime.streamingContent;
    isMultiAgent.value = runtime.isMultiAgent;
    subTaskProgress.value = runtime.subTaskProgress;
    activeRunId.value = runtime.runId;
    elapsedTime.value = runtime.elapsedTime;
    loading.value = true;
    sending.value = true;
    // 恢复计时器
    elapsedTimer = runtime.elapsedTimerRef;
    if (elapsedTimer) {
      stopLocalTimer();
      elapsedTimer = setInterval(() => { elapsedTime.value++; }, 1000);
    }
    selectedNodeName.value = c.node;
    const n = availableNodes.value.find(
      (x) => (x.name || x.node_name) === c.node || x.id === 1,
    );
    if (n) { selectedNode.value = n; selectedNodeId.value = n.id; }
    scrollToBottom();
    return;
  }
  
  messages.value = [];
  streamingContent.value = "";
  thinkingSteps.value = [];
  evidenceCards.value = [];
  subTaskProgress.value = [];
  isMultiAgent.value = false;
  stopLocalTimer();
  elapsedTime.value = 0;
  loading.value = false;
  sending.value = false;
  
  const sid = extractSessionId(c.session);
  if (sid > 0) {
    try {
      const r: any = await api.messages(sid);
      const raw = r?.data || r;
      if (Array.isArray(raw) && raw.length > 0) {
        messages.value = raw.map((m: any) => ({
          role: m.role === "ASSISTANT" ? "AGENT" : m.role || "AGENT",
          content: m.content || m.text || "",
          time: formatLocalTime(m.created_at || m.time || ""),
          thinking: m.thinking || undefined,
          _thinkCollapsed: true,
        }));
      }
    } catch {
      /* */
    }
  }
  if (messages.value.length === 0 && c.desc) {
    messages.value = [{ role: "USER", content: c.desc, time: c.time }];
  }
  selectedNodeName.value = c.node;
  const n = availableNodes.value.find(
    (x) => (x.name || x.node_name) === c.node || x.id === 1,
  );
  if (n) {
    selectedNode.value = n;
    selectedNodeId.value = n.id;
  }
  scrollToBottom();
}

// 暂停本地计时器（不置零elapsedTime）
function stopLocalTimer() {
  if (elapsedTimer) {
    clearInterval(elapsedTimer);
    elapsedTimer = null;
  }
}

async function deleteConversation(c: Conversation) {
  try {
    await ElMessageBox.confirm(
      `确认删除会话"${c.title}"？该操作不可撤销。`,
      "删除会话",
      { type: "warning", confirmButtonText: "删除", cancelButtonText: "取消" },
    );
  } catch {
    return;
  }
  try {
    const sid = extractSessionId(c.session);
    if (sid > 0) await api.deleteSession(sid);
  } catch {
    /* */
  }
  conversations.value = conversations.value.filter(
    (x) => x.session !== c.session,
  );
  // 清理被删除会话的生成状态
  if (generatingSessionId.value === c.session) {
    closeSSE();
  }
  sessionRuntimeState.delete(c.session);
  if (activeSession.value === c.session) {
    closeSSE();
    activeSession.value = "";
    activeTitle.value = "";
    activeStatus.value = "";
    activeRunId.value = null;
    messages.value = [];
    streamingContent.value = "";
  }
  ElMessage.success("会话已删除");
}

function sendQuickPrompt(prompt: string) {
  input.value = prompt;
  sendMessage();
}

async function sendMessage() {
  const text = input.value.trim();
  if (!text || loading.value) return;
  // 防抖：500ms内不允许重复发送
  const now = Date.now();
  if (now - lastSendTime < 500) return;
  lastSendTime = now;
  if (sending.value) return;
  sending.value = true;
  if (!activeSession.value) {
    await createSession();
  }
  input.value = "";
  loading.value = true;
  generatingSessionId.value = activeSession.value;
  initThinkingSteps();
  const userMsg: Message = {
    role: "USER",
    content: text,
    time: formatTime(new Date()),
  };
  messages.value.push(userMsg);
  const conv = conversations.value.find(
    (c) => c.session === activeSession.value,
  );
  if (conv) {
    conv.time = formatTime(new Date());
    conv.status = "进行中";
    conv.messages = messages.value;
  }
  activeStatus.value = "进行中";
  scrollToBottom();
  try {
    // 如果启用了知识库，先搜索相关内容作为上下文
    let kbContext = '';
    if (useKnowledge.value) {
      try {
        const kbRes: any = await api.searchKb(text);
        const kbData = kbRes?.data || kbRes;
        if (Array.isArray(kbData) && kbData.length > 0) {
          kbContext = kbData.map((item: any) => item.snippet || item.content || item.text || '').filter(Boolean).join('\n\n');
        }
      } catch { /* kb search is optional */ }
    }
    const sendPayload = {
      sessionId: extractSessionId(activeSession.value),
      content: text,
      deepThink: deepThink.value,
      modelName: selectedModel.value,
      nodeId: selectedNodeId.value,
      useKnowledge: useKnowledge.value,
      kbContext: kbContext || undefined,
    };
    // 根据智能体模式选择不同的 API
    let sendApi: (d: any) => Promise<any>;
    if (agentMode.value === 'multi') {
      sendApi = api.sendMultiAgent;
    } else if (agentMode.value === 'smart') {
      sendApi = api.sendSmart;
    } else {
      sendApi = api.send;
    }
    const r: any = await sendApi(sendPayload);
    const data = r?.data || r;
    if (data?.runId) {
      activeRunId.value = data.runId;
      const c2 = conversations.value.find(
        (c) => c.session === activeSession.value,
      );
      if (c2) c2.runId = data.runId;
      connectSSE(data.runId);
    } else {
      mockAgentResponse(text);
    }
  } catch {
    mockAgentResponse(text);
  } finally {
    sending.value = false;
  }
}

function extractSessionId(session: string | number): string | number {
  if (!session) return "";
  return session;
}

/* connectSSE — 通过 EventSource 接收后端实时推送 */
function connectSSE(runId: string | number) {
  // 仅关闭旧的 EventSource 连接，不重置 generatingSessionId
  // （closeSSE() 会清掉 generatingSessionId，导致事件处理器中 isActive 永远为 false）
  if (eventSource) {
    eventSource.close();
    eventSource = null;
  }
  const url = sseUrl(`/agent/runs/${runId}/events`);
  try {
    eventSource = new EventSource(url);
    eventSource.addEventListener("status", (e: MessageEvent) => {
      try {
        const d = JSON.parse(e.data);
        const isActive = generatingSessionId.value === activeSession.value;
        if (isActive) {
          activeStatus.value = d.status;
          updateThinkingStep(d.status);
        }
        syncToRuntime(rt => {
          // 同步思考步骤状态
          const idx = rt.thinkingSteps.findIndex(s => s.key === d.status);
          if (idx !== -1) {
            for (let i = 0; i < idx; i++) rt.thinkingSteps[i].status = "done";
            rt.thinkingSteps[idx].status = "active";
          }
        });
        const targetSession = isActive ? activeSession.value : generatingSessionId.value;
        const conv = conversations.value.find(
          (c) => c.session === targetSession,
        );
        if (conv) conv.status = statusText(d.status);
        if (["BLOCKED", "FAILED", "CANCELLED", "TIMEOUT"].includes(d.status)) {
          if (generatingSessionId.value === activeSession.value) {
            markFailed(d.status);
            loading.value = false;
            sending.value = false;
          } else {
            // 后台会话失败：标记运行时步骤
            const sid = generatingSessionId.value;
            if (sid) {
              const rt = sessionRuntimeState.get(sid);
              if (rt) {
                const s = rt.thinkingSteps.find(x => x.key === d.status);
                if (s) s.status = "failed";
              }
              // 更新侧边栏状态
              const conv = conversations.value.find(c => c.session === sid);
              if (conv) conv.status = statusText(d.status);
            }
          }
          closeSSE();
        }
        if (["SUCCESS"].includes(d.status)) {
          if (isActive) markAllDone();
          else {
            const sid = generatingSessionId.value;
            if (sid) {
              const rt = sessionRuntimeState.get(sid);
              if (rt) rt.thinkingSteps.forEach(s => { if (s.status !== "failed") s.status = "done"; });
            }
          }
        }
      } catch (_e) {
        /* ignore parse errors */
      }
    });
    eventSource.addEventListener("chunk", (e: MessageEvent) => {
      try {
        const d = JSON.parse(e.data);
        const text = d.text || "";
        if (text && text !== "null") {
          if (generatingSessionId.value === activeSession.value) {
            streamingContent.value += text;
          }
          syncToRuntime(rt => { rt.streamingContent += text; });
        }
        scrollToBottom();
      } catch (_e) {
        /* ignore */
      }
    });
    eventSource.addEventListener("evidence", (e: MessageEvent) => {
      try {
        const d = JSON.parse(e.data);
        const card: EvidenceCard = {
          step: d.step,
          type: d.type,
          summary: d.summary,
          detail: d.detail,
          time: formatTime(new Date()),
        };
        if (generatingSessionId.value === activeSession.value) {
          evidenceCards.value.push(card);
        }
        syncToRuntime(rt => { rt.evidenceCards.push({ ...card }); });
        scrollToBottom();
      } catch (_e) {
        /* ignore */
      }
    });
    eventSource.addEventListener("subtask_start", (e: MessageEvent) => {
      try {
        const d = JSON.parse(e.data);
        const task: SubTaskProgress = {
          taskId: d.taskId,
          label: d.label,
          status: 'running' as const,
          startTime: Date.now(),
          agentType: d.agentType,
        };
        if (generatingSessionId.value === activeSession.value) {
          isMultiAgent.value = true;
          subTaskProgress.value.push(task);
        }
        syncToRuntime(rt => { rt.isMultiAgent = true; rt.subTaskProgress.push({ ...task }); });
        scrollToBottom();
      } catch (_e) {
        /* ignore */
      }
    });
    eventSource.addEventListener("subtask_complete", (e: MessageEvent) => {
      try {
        const d = JSON.parse(e.data);
        if (generatingSessionId.value === activeSession.value) {
          const task = subTaskProgress.value.find(t => t.taskId === d.taskId);
          if (task) {
            task.status = d.success ? 'completed' : 'failed';
            task.duration = Date.now() - (task.startTime || Date.now());
            task.result = d.result;
          }
        }
        syncToRuntime(rt => {
          const rtTask = rt.subTaskProgress.find(t => t.taskId === d.taskId);
          if (rtTask) {
            rtTask.status = d.success ? 'completed' : 'failed';
            rtTask.duration = Date.now() - (rtTask.startTime || Date.now());
            rtTask.result = d.result;
          }
        });
        scrollToBottom();
      } catch (_e) {
        /* ignore */
      }
    });
    eventSource.addEventListener("clarify_request", (e: MessageEvent) => {
      try {
        const d = JSON.parse(e.data);
        ElMessageBox.prompt(
          d.question,
          '需要您的确认',
          {
            confirmButtonText: '确认',
            cancelButtonText: '取消',
            inputValue: d.suggestion || '',
          }
        ).then(({ value }) => {
          api.clarify(d.runId, { answer: value });
        }).catch(() => {
          api.clarify(d.runId, { answer: '用户取消' });
        });
      } catch (_e) {
        /* ignore */
      }
    });
    eventSource.addEventListener("approval", (e: MessageEvent) => {
      try {
        const d = JSON.parse(e.data);
        if (generatingSessionId.value === activeSession.value) {
          activeApproval.value = {
            id: d.approvalId,
            title: "高危运维动作审批",
            plan: "需要审批确认后方可执行变更操作",
            status: "PENDING",
          };
          activeStatus.value = "WAITING_APPROVAL";
        }
      } catch (_e) {
        /* ignore */
      }
    });
    eventSource.addEventListener("final", (e: MessageEvent) => {
      try {
        const d = JSON.parse(e.data);
        const sid = generatingSessionId.value;
        const isActive = sid === activeSession.value;
        
        if (isActive) {
          activeStatus.value = d.status;
          markAllDone();
        } else if (sid) {
          // 后台会话完成：标记运行时步骤为完成
          const rt = sessionRuntimeState.get(sid);
          if (rt) {
            rt.thinkingSteps.forEach(s => { if (s.status !== "failed") s.status = "done"; });
          }
        }
        
        // 将思维链数据绑定到最后一条 agent 消息
        const msg: Message = {
          role: "AGENT",
          content: d.answer || "执行完成",
          time: formatTime(new Date()),
          thinking: {
            steps: thinkingSteps.value.map((s) => ({ ...s })),
            cards: evidenceCards.value.map((c) => ({ ...c })),
            elapsedTime: elapsedTime.value,
          },
          _thinkCollapsed: true,
          citations: (d.citations || []).map((c: any) => ({
            index: c.index, chunkId: c.chunkId, docTitle: c.docTitle,
            kbId: c.kbId, section: c.section, score: c.score, snippet: c.snippet,
          })),
        };
        
        if (isActive) {
          messages.value.push(msg);
          const conv = conversations.value.find(
            (c) => c.session === activeSession.value,
          );
          if (conv) {
            conv.status = d.status === "SUCCESS" ? "已完成" : statusText(d.status);
            conv.messages = messages.value;
          }
          loading.value = false;
          sending.value = false;
          thinkingSteps.value = [];
          evidenceCards.value = [];
        } else if (sid) {
          // 后台会话完成：保存到运行时状态，供切回时恢复
          const rt = sessionRuntimeState.get(sid);
          if (rt) {
            rt.messages.push(msg);
          }
          // 更新侧边栏会话状态
          const conv = conversations.value.find(c => c.session === sid);
          if (conv) {
            conv.status = d.status === "SUCCESS" ? "已完成" : statusText(d.status);
            if (rt) conv.messages = rt.messages;
          }
        }
        
        // 清除生成中和运行时状态
        generatingSessionId.value = null;
        sessionRuntimeState.delete(activeSession.value);
        if (sid) sessionRuntimeState.delete(sid);
        closeSSE();
        scrollToBottom();
      } catch (_e) {
        /* ignore */
      }
    });
    eventSource.onerror = () => {
      if (generatingSessionId.value === activeSession.value) {
        loading.value = false;
        sending.value = false;
        closeSSE();
        mockAgentResponse("");
      } else {
        // 后台会话出错：只更新侧边栏状态
        const sid = generatingSessionId.value;
        if (sid) {
          const conv = conversations.value.find(c => c.session === sid);
          if (conv) conv.status = "失败";
        }
        closeSSE();
      }
    };
  } catch (_e) {
    mockAgentResponse("");
  }
}

function closeSSE() {
  if (eventSource) {
    eventSource.close();
    eventSource = null;
  }
  stopTimer();
  streamingContent.value = "";
  if (generatingSessionId.value) {
    sessionRuntimeState.delete(generatingSessionId.value);
    generatingSessionId.value = null;
  }
}

function mockAgentResponse(userText: string) {
  /* ... same as before ... */
  const responseContent = userText.includes("磁盘")
    ? "分析完成。根分区 /dev/sda1 使用率已达 96%，主要占用来自 /var/log 目录（约 85G）。\n\n建议：\n1. 清理 /var/log 下超过 30 天的日志文件\n2. 压缩归档历史日志\n3. 调整 logrotate 策略\n\n⚠ 注意：清理操作需要审批确认。"
    : userText.includes("端口")
      ? "8080 端口当前被进程 java (PID: 28341) 占用，进程名称为 os-agent-backend。这是系统自有服务，无需处理。"
      : userText.includes("负载")
        ? "系统负载 15min 内从 0.42 升至 2.85，主要 CPU 消耗来自日志轮转进程 (logrotate) 和 openGauss WAL writer。属于临时性负载，预计 5 分钟内恢复。"
        : userText.includes("Nginx") || userText.includes("服务")
          ? "Nginx 服务当前状态正常，已运行 15 天 3 小时。最近一次配置加载于 3 天前，无错误日志。活跃连接数：128。"
          : userText.includes("日志")
            ? "系统日志最近 24 小时内共有 3 条 WARNING 和 0 条 ERROR。主要警告来自 systemd 服务健康检查超时（已自动恢复）。"
            : "诊断完成。系统运行状态正常，未发现异常。如需深入分析，请提供更具体的问题描述。";
  messages.value.push({
    role: "AGENT",
    content: "好的，我将帮您分析...",
    time: formatTime(new Date()),
  });
  activeStatus.value = "进行中";
  const conv = conversations.value.find(
    (c) => c.session === activeSession.value,
  );
  if (conv) conv.status = "进行中";
  scrollToBottom();
  const mockSteps = [
    "INPUT_CHECKING",
    "COLLECTING_CONTEXT",
    "PLANNING",
    "SAFETY_CHECKING",
    "EXECUTING",
    "VERIFYING",
  ];
  mockSteps.forEach((s, i) => {
    setTimeout(() => updateThinkingStep(s), i * 300 + 200);
  });
  setTimeout(() => {
    markAllDone();
    messages.value.push({
      role: "AGENT",
      content: responseContent,
      time: formatTime(new Date()),
    });
    activeStatus.value = "已完成";
    loading.value = false;
    const c2 = conversations.value.find(
      (c) => c.session === activeSession.value,
    );
    if (c2) {
      c2.status = "已完成";
      c2.messages = messages.value;
    }
    scrollToBottom();
  }, 2200);
}

async function cancelRun() {
  if (!activeRunId.value) return;
  const wasLoading = loading.value;
  try {
    await api.cancel(activeRunId.value);
  } catch {
    /* */
  }
  closeSSE();
  if (wasLoading) {
    loading.value = false;
    sending.value = false;
    activeStatus.value = "已取消";
    messages.value.push({
      role: "AGENT",
      content: "任务已被用户取消。",
      time: formatTime(new Date()),
    });
    const conv = conversations.value.find(
      (c) => c.session === activeSession.value,
    );
    if (conv) conv.status = "已取消";
    ElMessage.info("任务已取消");
  }
}

async function retryRun() {
  if (!activeRunId.value) return;
  loading.value = true;
  generatingSessionId.value = activeSession.value;
  initThinkingSteps();
  try {
    const r: any = await api.retry(activeRunId.value);
    const data = r?.data || r;
    if (data?.runId) {
      activeRunId.value = data.runId;
      ElMessage.info("正在重试...");
      connectSSE(data.runId);
    } else {
      // 用原 runId 重连
      ElMessage.info("正在重试...");
      connectSSE(activeRunId.value);
    }
  } catch {
    loading.value = false;
    ElMessage.error("重试失败");
  }
}

function exportReport() {
  const report = messages.value
    .map((m) => `[${m.role}] ${m.time || ""}\n${m.content}`)
    .join("\n\n---\n\n");
  const blob = new Blob(
    [
      `# AegisOS 诊断报告\n\n会话: ${activeTitle.value}\n时间: ${formatTime(new Date())}\n\n${report}`,
    ],
    { type: "text/markdown" },
  );
  const url = URL.createObjectURL(blob);
  const a = document.createElement("a");
  a.href = url;
  a.download = `os-agent-report-${activeSession.value}.md`;
  a.click();
  URL.revokeObjectURL(url);
  ElMessage.success("报告已导出");
}

function clearMessages() {
  messages.value = [];
  activeRunId.value = null;
  activeStatus.value = "";
  thinkingSteps.value = [];
  evidenceCards.value = [];
  const conv = conversations.value.find(
    (c) => c.session === activeSession.value,
  );
  if (conv) {
    conv.messages = [];
    conv.status = "";
  }
}

async function handleApproval(approved: boolean) {
  if (!activeApproval.value) return;
  try {
    if (approved) {
      await api.approve(activeApproval.value.id, "");
      ElMessage.success("已批准执行");
    } else {
      await api.reject(activeApproval.value.id, "");
      ElMessage.warning("已拒绝");
      activeStatus.value = "已取消";
    }
  } catch (e: any) {
    ElMessage.error("审批操作失败：" + (e?.message || "未知错误"));
    return;
  }
  activeApproval.value = null;
}

function loadMoreConversations() {
  ElMessage.info("加载更多会话");
}

function refreshMetrics() {
  loadNodes().then(() => {
    if (selectedNode.value) {
      currentMetrics.load = selectedNode.value.load || "- / - / -";
      currentMetrics.uptime = selectedNode.value.uptime || "-";
    }
  });
  fetchAndUpdateCharts();
  refreshAgentStatus();
  ElMessage.success("指标已刷新");
}

async function refreshAgentStatus() {
  try {
    const r: any = await api.agentCore.health();
    if (r?.data) {
      Object.assign(agentStatus, r.data);
    }
  } catch { /* ignore */ }
  
  try {
    const pr: any = await api.agentCore.proactiveStatus();
    if (pr?.data) {
      proactiveMode.value = pr.data.enabled || false;
    }
  } catch { /* ignore */ }
}

async function loadAnomalies() {
  try {
    const r: any = await api.agentCore.inspectionReport();
    const data = r?.data || r;
    if (data?.anomalies) {
      recentAnomalies.value = data.anomalies.slice(0, 5);
    }
  } catch { /* ignore */ }
}

async function toggleProactiveMode(enabled: boolean) {
  try {
    await api.agentCore.setProactiveMode(enabled);
    proactiveMode.value = enabled;
    lastActiveCheck.value = Date.now();
    ElMessage.success(enabled ? '已开启主动监测' : '已关闭主动监测');
  } catch (e) {
    ElMessage.error('操作失败');
    proactiveMode.value = !enabled;
  }
}

async function loadInsights() {
  try {
    const r: any = await api.agentCore.memoryStats();
    const data = r?.data || r;
    if (data?.insights) {
      learningInsights.value = data.insights;
    } else {
      learningInsights.value = [
        { id: 1, type: '模式识别', description: '检测到磁盘使用率超过80%时，系统响应时间平均增加40%', confidence: 85 },
        { id: 2, type: '趋势预测', description: '根据历史数据，周一早高峰CPU负载会比平时高30%', confidence: 78 },
        { id: 3, type: '异常检测', description: '内存使用率在30分钟内骤升超过20%可能预示内存泄漏', confidence: 92 },
      ];
    }
  } catch {
    learningInsights.value = [
      { id: 1, type: '模式识别', description: '检测到磁盘使用率超过80%时，系统响应时间平均增加40%', confidence: 85 },
      { id: 2, type: '趋势预测', description: '根据历史数据，周一早高峰CPU负载会比平时高30%', confidence: 78 },
      { id: 3, type: '异常检测', description: '内存使用率在30分钟内骤升超过20%可能预示内存泄漏', confidence: 92 },
    ];
  }
}

function formatTime(d: Date) {
  const h = d.getHours().toString().padStart(2, "0");
  const m = d.getMinutes().toString().padStart(2, "0");
  const s = d.getSeconds().toString().padStart(2, "0");
  return `${h}:${m}:${s}`;
}

/** 格式化本地时间为 yyyy-MM-dd HH:mm:ss，可接收 Date 或 ISO 字符串 */
function formatLocalTime(d: Date | string) {
  const dt = typeof d === 'string' ? new Date(d) : d;
  const pad = (n: number) => n.toString().padStart(2, '0');
  return `${dt.getFullYear()}-${pad(dt.getMonth()+1)}-${pad(dt.getDate())} ${pad(dt.getHours())}:${pad(dt.getMinutes())}:${pad(dt.getSeconds())}`;
}

// 自动滚动到最新消息
watch(
  () => messages.value.length,
  () => scrollToBottom(),
);
watch(
  () => streamingContent.value,
  () => scrollToBottom(),
);

onMounted(() => {
  loadModels();
  loadSboxStatus();
  loadInitialData().then(() => {
    nextTick(() => {
      initCharts();
      initTrendData();
    });
    metricsTimer = setInterval(fetchAndUpdateCharts, 5000);
  });
  refreshAgentStatus();
  loadAnomalies();
  loadInsights();
  window.addEventListener("resize", resizeCharts);
});
onBeforeUnmount(() => {
  closeSSE();
  stopTimer();
  if (metricsTimer) clearInterval(metricsTimer);
  if (cpuInstance) cpuInstance.dispose();
  if (memInstance) memInstance.dispose();
  if (diskInstance) diskInstance.dispose();
  window.removeEventListener("resize", resizeCharts);
});
</script>

<style scoped>
/* =============================================
   Design System — SaaS级别品牌视觉
   ============================================= */
.cw-root {
  --brand: #2563eb;
  --brand-light: #eff6ff;
  --brand-soft: #dbeafe;
  --surface: #ffffff;
  --surface-alt: #f8fafc;
  --border: #e2e8f0;
  --border-light: #f1f5f9;
  --text: #0f172a;
  --text-secondary: #64748b;
  --text-muted: #94a3b8;
  --success: #22c55e;
  --warning: #f59e0b;
  --danger: #ef4444;
  --radius-sm: 6px;
  --radius: 10px;
  --radius-lg: 14px;
  --shadow-sm: 0 1px 2px 0 rgba(0, 0, 0, 0.03);
  --shadow: 0 1px 3px 0 rgba(0, 0, 0, 0.04), 0 1px 2px -1px rgba(0, 0, 0, 0.03);
  --shadow-md:
    0 4px 6px -1px rgba(0, 0, 0, 0.04), 0 2px 4px -2px rgba(0, 0, 0, 0.03);
  --shadow-lg:
    0 10px 15px -3px rgba(0, 0, 0, 0.05), 0 4px 6px -4px rgba(0, 0, 0, 0.03);
  --transition: 150ms cubic-bezier(0.4, 0, 0.2, 1);
  display: flex;
  height: 100%;
  background: var(--surface-alt);
  color: var(--text);
  font-family:
    -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, "Helvetica Neue",
    Arial, "Noto Sans SC", sans-serif;
  overflow: hidden;
  -webkit-font-smoothing: antialiased;
}

/* ===== 左侧栏 ===== */
.cw-sidebar {
  width: 260px;
  min-width: 260px;
  background: var(--surface);
  border-right: 1px solid var(--border);
  display: flex;
  flex-direction: column;
  z-index: 10;
}

.sidebar-head {
  padding: 16px;
  display: flex;
  align-items: center;
  justify-content: space-between;
  border-bottom: 1px solid var(--border-light);
}

.brand {
  display: flex;
  align-items: center;
  gap: 9px;
}
.brand-icon {
  width: 26px;
  height: 26px;
  color: var(--brand);
}
.brand-text {
  font-size: 16px;
  font-weight: 700;
  letter-spacing: -0.3px;
  color: var(--text);
}

.btn-new-session {
  display: flex;
  align-items: center;
  gap: 5px;
  padding: 6px 12px;
  border-radius: var(--radius-sm);
  border: none;
  background: var(--brand);
  color: #fff;
  font-size: 13px;
  font-weight: 600;
  cursor: pointer;
  transition: background var(--transition);
}
.btn-new-session:hover {
  background: #1d4ed8;
}
.btn-new-session .el-icon {
  width: 15px;
  height: 15px;
}

.sidebar-search {
  margin: 10px 12px 0;
  position: relative;
  display: flex;
  align-items: center;
  background: var(--surface-alt);
  border: 1px solid var(--border);
  border-radius: var(--radius-sm);
  transition: border-color var(--transition);
}
.sidebar-search:focus-within {
  border-color: var(--brand);
  box-shadow: 0 0 0 3px var(--brand-soft);
}
.search-icon {
  width: 15px;
  height: 15px;
  color: var(--text-muted);
  margin: 0 8px;
  flex-shrink: 0;
}
.sidebar-search input {
  flex: 1;
  border: none;
  background: transparent;
  padding: 9px 0;
  font-size: 13px;
  color: var(--text);
  outline: none;
}
.sidebar-search input::placeholder {
  color: var(--text-muted);
}
.search-clear {
  border: none;
  background: none;
  padding: 4px 8px;
  cursor: pointer;
  color: var(--text-muted);
}
.search-clear .el-icon {
  width: 14px;
  height: 14px;
}

.session-list {
  flex: 1;
  overflow-y: auto;
  padding: 4px 8px;
}
.list-label {
  padding: 12px 10px 8px;
  font-size: 11px;
  font-weight: 600;
  color: var(--text-muted);
  text-transform: uppercase;
  letter-spacing: 0.5px;
}

.session-card {
  padding: 10px 12px;
  margin: 2px 0;
  border-radius: var(--radius);
  cursor: pointer;
  transition: all var(--transition);
  border: 1px solid transparent;
}
.session-card:hover {
  background: var(--surface-alt);
  border-color: var(--border);
}
.session-card.active {
  background: var(--brand-light);
  border-color: var(--brand-soft);
}
.sc-top {
  display: flex;
  align-items: center;
  justify-content: space-between;
}
.sc-title {
  font-size: 13px;
  font-weight: 600;
  color: var(--text);
  line-height: 1.4;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  max-width: 180px;
}
.sc-delete {
  border: none;
  background: none;
  padding: 2px;
  cursor: pointer;
  color: var(--text-muted);
  opacity: 0;
  transition: opacity var(--transition);
  border-radius: 4px;
}
.sc-delete .el-icon {
  width: 14px;
  height: 14px;
}
.session-card:hover .sc-delete {
  opacity: 1;
}
.sc-delete:hover {
  color: var(--danger);
  background: #fef2f2;
}
.sc-actions {
  display: flex;
  align-items: center;
  gap: 2px;
  opacity: 0;
  transition: opacity var(--transition);
}
.session-card:hover .sc-actions {
  opacity: 1;
}
.sc-rename {
  border: none;
  background: none;
  padding: 2px;
  cursor: pointer;
  color: var(--text-muted);
  border-radius: 4px;
}
.sc-rename:hover {
  color: var(--brand);
  background: var(--brand-light);
}
.sc-rename .el-icon {
  width: 13px;
  height: 13px;
}
.sc-meta {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-top: 5px;
}
.sc-status {
  font-size: 11px;
  display: flex;
  align-items: center;
  gap: 4px;
}
.sc-status::before {
  content: "";
  width: 6px;
  height: 6px;
  border-radius: 50%;
  display: inline-block;
}
.sc-status.success::before {
  background: var(--success);
}
.sc-status.failed::before {
  background: var(--danger);
}
.sc-status.running::before {
  background: #3b82f6;
  animation: pulse-dot 1.5s ease-in-out infinite;
}
@keyframes pulse-dot {
  0%,
  100% {
    opacity: 1;
  }
  50% {
    opacity: 0.4;
  }
}
.sc-time {
  font-size: 11px;
  color: var(--text-muted);
}

.load-more {
  text-align: center;
  padding: 12px;
  font-size: 12px;
  color: var(--brand);
  cursor: pointer;
}
.load-more:hover {
  color: #1d4ed8;
}

.sidebar-footer {
  padding: 8px 12px;
  border-top: 1px solid var(--border-light);
  display: flex;
  flex-direction: column;
  gap: 2px;
}
.sf-item {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 7px 8px;
  font-size: 12px;
  color: var(--text-secondary);
  cursor: pointer;
  border-radius: var(--radius-sm);
}
.sf-item:hover {
  background: var(--surface-alt);
  color: var(--text);
}
.sf-item.active {
  background: var(--brand-light);
  color: var(--brand);
  font-weight: 600;
}
.sf-item .el-icon {
  width: 15px;
  height: 15px;
}

/* ===== 中间主区 ===== */
.cw-main {
  flex: 1;
  display: flex;
  flex-direction: column;
  min-width: 0;
  background: var(--surface);
}

.main-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 14px 24px;
  border-bottom: 1px solid var(--border-light);
  background: var(--surface);
  flex-shrink: 0;
}
.mh-left {
  min-width: 0;
}
.mh-title {
  font-size: 18px;
  font-weight: 700;
  margin: 0;
  color: var(--text);
  line-height: 1.3;
  display: flex;
  align-items: center;
  gap: 10px;
}
/* 主窗口标题栏"正在生成中"闪烁标签 */
.mh-generating-badge {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 12px;
  font-weight: 500;
  color: #3b82f6;
  background: #eff6ff;
  border: 1px solid #bfdbfe;
  padding: 2px 10px;
  border-radius: 12px;
  white-space: nowrap;
}
/* 侧边栏"生成中"标签 */
.sc-generating-badge {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  font-size: 10px;
  font-weight: 600;
  color: #3b82f6;
  background: #eff6ff;
  border: 1px solid #bfdbfe;
  padding: 1px 7px;
  border-radius: 10px;
  white-space: nowrap;
  margin-right: 4px;
}
/* 闪烁圆环 */
.gen-ring {
  width: 8px;
  height: 8px;
  border-radius: 50%;
  background: #3b82f6;
  display: inline-block;
  animation: gen-pulse 1.2s ease-in-out infinite;
}
@keyframes gen-pulse {
  0%, 100% { opacity: 1; transform: scale(1); }
  50% { opacity: 0.4; transform: scale(1.3); }
}
/* 侧边栏正在生成的会话卡片高亮 */
.session-card.generating {
  border-color: #bfdbfe;
  background: #f8faff;
}
.session-card.generating:hover {
  background: #eff6ff;
}
.session-card.generating.active {
  background: var(--brand-light);
  border-color: #93c5fd;
}
.mh-meta {
  display: flex;
  align-items: center;
  gap: 6px;
  margin-top: 3px;
  font-size: 12px;
  color: var(--text-muted);
}
.mh-badge {
  font-family: "SF Mono", Monaco, monospace;
  background: var(--surface-alt);
  padding: 1px 7px;
  border-radius: 4px;
  font-size: 11px;
}
.mh-sep {
  opacity: 0.5;
}
.mh-right {
  display: flex;
  gap: 6px;
  flex-shrink: 0;
}

.btn-action {
  display: flex;
  align-items: center;
  gap: 5px;
  padding: 7px 14px;
  border: 1px solid var(--border);
  border-radius: var(--radius-sm);
  background: var(--surface);
  color: var(--text-secondary);
  font-size: 13px;
  font-weight: 500;
  cursor: pointer;
  transition: all var(--transition);
}
.btn-action:hover {
  background: var(--surface-alt);
  border-color: #cbd5e1;
}
.btn-action .el-icon {
  width: 15px;
  height: 15px;
}
.btn-action.danger {
  color: var(--danger);
  border-color: #fecaca;
}
.btn-action.danger:hover {
  background: #fef2f2;
}
.btn-action.warning {
  color: #d97706;
  border-color: #fde68a;
}
.btn-action.warning:hover {
  background: #fffbeb;
}

/* 消息区 */
.msg-area {
  flex: 1;
  min-height: 0;
  overflow-y: auto;
  padding: 24px;
  max-height: 455px;
}
.msg-area-inner {
  max-width: 860px;
  margin: 0 auto;
  width: 100%;
}

/* 空状态 */
.empty-state {
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  flex: 1;
  padding: 40px 20px;
}
.empty-visual {
  margin-bottom: 24px;
}
.empty-orbit {
  position: relative;
  width: 100px;
  height: 100px;
}
.orbit-ring {
  position: absolute;
  border-radius: 50%;
  border: 1.5px solid var(--border);
  inset: 0;
  animation: orbit-spin 8s linear infinite;
}
.orbit-ring.r2 {
  inset: 12px;
  animation-duration: 6s;
  animation-direction: reverse;
  border-color: #bfdbfe;
}
.orbit-ring.r3 {
  inset: 24px;
  animation-duration: 4s;
  border-color: #93c5fd;
}
.orbit-core {
  position: absolute;
  inset: 32px;
  border-radius: 50%;
  background: var(--brand);
  box-shadow: 0 0 20px rgba(37, 99, 235, 0.3);
}
@keyframes orbit-spin {
  to {
    transform: rotate(360deg);
  }
}
.empty-state h2 {
  font-size: 22px;
  font-weight: 700;
  margin: 0 0 8px;
  color: var(--text);
}
.empty-desc {
  font-size: 14px;
  color: var(--text-secondary);
  margin: 0 0 28px;
}
.empty-prompts {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  max-width: 600px;
  justify-content: center;
}
.prompt-chip {
  display: flex;
  align-items: center;
  gap: 6px;
  padding: 8px 16px;
  border-radius: 20px;
  border: 1px solid var(--border);
  background: var(--surface);
  color: var(--text-secondary);
  font-size: 13px;
  cursor: pointer;
  transition: all var(--transition);
}
.prompt-chip .el-icon {
  width: 14px;
  height: 14px;
  flex-shrink: 0;
}
.prompt-chip:hover {
  border-color: var(--brand);
  color: var(--brand);
  background: var(--brand-light);
}

/* 消息行 */
.msg-row {
  display: flex;
  gap: 12px;
  max-width: 800px;
  margin-bottom: 20px;
  animation: msg-in 0.2s ease;
}
@keyframes msg-in {
  from {
    opacity: 0;
    transform: translateY(6px);
  }
  to {
    opacity: 1;
    transform: translateY(0);
  }
}
.msg-user {
  align-self: flex-end;
  flex-direction: row-reverse;
}
.msg-avatar {
  width: 32px;
  height: 32px;
  border-radius: 50%;
  display: flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;
  background: var(--surface-alt);
  border: 1px solid var(--border);
}
.msg-avatar .el-icon {
  width: 17px;
  height: 17px;
  color: var(--text-muted);
}
.msg-user .msg-avatar {
  background: var(--brand-light);
  border-color: var(--brand-soft);
}
.msg-user .msg-avatar .el-icon {
  color: var(--brand);
}
.msg-body {
  max-width: 100%;
  min-width: 0;
}
.msg-sender {
  font-size: 12px;
  color: var(--text-muted);
  margin-bottom: 4px;
  padding: 0 2px;
}
.msg-user .msg-sender {
  text-align: right;
}
.msg-bubble {
  background: var(--surface-alt);
  border: 1px solid var(--border-light);
  padding: 12px 16px;
  border-radius: var(--radius-lg);
  font-size: 14px;
  line-height: 1.65;
  color: var(--text);
  word-break: break-word;
  white-space: pre-wrap;
}
.msg-user .msg-bubble {
  background: var(--brand);
  color: #fff;
  border-color: var(--brand);
}
.msg-bubble.streaming {
  border-color: var(--brand-soft);
}
.cursor {
  animation: blink 1s step-end infinite;
  color: var(--brand);
}
@keyframes blink {
  50% {
    opacity: 0;
  }
}
.msg-time {
  font-size: 11px;
  color: var(--text-muted);
  margin-top: 4px;
  padding: 0 2px;
}

/* 内联计划 */
.inline-plan {
  margin-top: 12px;
  background: #fff;
  border-radius: var(--radius);
  border: 1px solid var(--border);
  overflow: hidden;
}
.ip-head {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 10px 14px;
  background: #f8fafc;
  font-size: 13px;
  font-weight: 600;
  border-bottom: 1px solid var(--border);
}
.ip-dot {
  width: 3px;
  height: 16px;
  background: var(--success);
  border-radius: 2px;
}
.ip-dot.blue {
  background: var(--brand);
}
.ip-step {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 9px 14px;
  border-bottom: 1px solid var(--border-light);
  font-size: 13px;
}
.ip-step:last-child {
  border-bottom: none;
}
.ip-step-dot {
  width: 20px;
  height: 20px;
  border-radius: 50%;
  display: flex;
  align-items: center;
  justify-content: center;
  font-size: 11px;
  font-weight: 700;
  border: 1.5px solid var(--border);
  color: var(--text-muted);
  flex-shrink: 0;
}
.ip-step-dot.done {
  background: var(--success);
  border-color: var(--success);
  color: #fff;
}
.ip-step-dot.running {
  border-color: #3b82f6;
  color: #3b82f6;
  animation: pulse-dot 1.5s ease-in-out infinite;
}
.ip-step-title {
  flex: 1;
  min-width: 0;
}
.ip-cmd {
  font-family: "SF Mono", Monaco, monospace;
  font-size: 11px;
  background: #f1f5f9;
  padding: 2px 6px;
  border-radius: 4px;
  color: #475569;
}
.ip-step-status {
  font-size: 11px;
  color: var(--text-muted);
  flex-shrink: 0;
}

.inline-table-wrap {
  margin-top: 12px;
  border: 1px solid var(--border);
  border-radius: var(--radius);
  overflow: hidden;
}
.inline-table {
  width: 100%;
  border-collapse: collapse;
  font-size: 12px;
}
.inline-table th {
  text-align: left;
  padding: 8px 10px;
  background: #f8fafc;
  font-weight: 600;
  border-bottom: 1px solid var(--border);
  color: var(--text-secondary);
  font-size: 11px;
  text-transform: uppercase;
}
.inline-table td {
  padding: 7px 10px;
  border-bottom: 1px solid var(--border-light);
}
.inline-table tr:last-child td {
  border-bottom: none;
}

/* 思考卡片 */
.think-card {
  background: #f8fafc;
  border: 1px solid #e2e8f0;
  border-radius: var(--radius-lg);
  padding: 16px;
  min-width: 360px;
}
.think-head {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-bottom: 14px;
  font-size: 14px;
  font-weight: 600;
}
.think-spinner {
  width: 16px;
  height: 16px;
  border: 2px solid var(--border);
  border-top-color: var(--brand);
  border-radius: 50%;
  animation: spin 0.8s linear infinite;
}
@keyframes spin {
  to {
    transform: rotate(360deg);
  }
}
.think-timer {
  margin-left: auto;
  font-size: 12px;
  color: var(--text-muted);
  font-weight: 400;
}
.think-chevron {
  width: 14px;
  height: 14px;
  flex-shrink: 0;
  transition: transform 0.2s ease;
}
.think-chevron.open {
  transform: rotate(180deg);
}
.think-card.completed {
  opacity: 0.92;
}
.think-card.completed .think-head:hover {
  color: var(--text);
}

.think-steps {
  display: flex;
  flex-direction: column;
  gap: 2px;
}
.ts-row {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 6px 4px;
  border-radius: var(--radius-sm);
  font-size: 13px;
}
.ts-row.active {
  background: #eff6ff;
}
.ts-row.done {
  color: var(--text-secondary);
}
.ts-row.failed {
  color: var(--danger);
}
.ts-indicator {
  width: 18px;
  height: 18px;
  display: flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;
}
.ts-indicator .el-icon {
  width: 14px;
  height: 14px;
}
.ts-spinner-sm {
  width: 12px;
  height: 12px;
  border: 2px solid #bfdbfe;
  border-top-color: #3b82f6;
  border-radius: 50%;
  animation: spin 0.8s linear infinite;
}
.ts-dot-pending {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: var(--border);
}
.ts-label {
  font-weight: 500;
}
.ts-detail {
  font-size: 11px;
  color: var(--text-muted);
  margin-left: auto;
}
.ev-card {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 5px 4px 5px 26px;
  font-size: 12px;
}
.ev-badge {
  font-size: 10px;
  font-weight: 600;
  padding: 1px 6px;
  border-radius: 4px;
  flex-shrink: 0;
  background: #dbeafe;
  color: #1e40af;
}
.ev-badge.type-tot {
  background: #faf5ff;
  color: #7c3aed;
}
.ev-badge.type-safety {
  background: #fef2f2;
  color: #dc2626;
}
.ev-badge.type-replan {
  background: #fffbeb;
  color: #d97706;
}
.ev-card.replan {
  background: #fffbeb;
}
.ev-text {
  color: #4b5563;
  line-height: 1.4;
}

/* 嵌入消息的思维链 */
.think-inline {
  border: 1px solid #e5e7eb;
  border-radius: var(--radius);
  padding: 8px 12px;
  margin-bottom: 8px;
  background: #fafafa;
}
.think-inline .think-head {
  display: flex;
  align-items: center;
  gap: 6px;
}
.think-inline .think-steps {
  padding-top: 8px;
}
.think-inline .ts-row {
  padding-left: 0;
}
.think-inline .ev-card {
  padding-left: 20px;
}
.ts-dot-green {
  width: 12px;
  height: 12px;
  flex-shrink: 0;
}

/* 输入区 */
.composer {
  padding: 0 24px 16px;
  flex-shrink: 0;
}
.composer-inner {
  border: 1.5px solid var(--border);
  border-radius: var(--radius-lg);
  background: var(--surface);
  transition: border-color var(--transition);
  box-shadow: var(--shadow-sm);
}
.composer-inner:focus-within {
  border-color: var(--brand);
  box-shadow: 0 0 0 3px var(--brand-soft);
}
.composer-input {
  width: 100%;
  border: none;
  outline: none;
  resize: none;
  padding: 14px 16px 8px;
  font-size: 14px;
  font-family: inherit;
  color: var(--text);
  background: transparent;
  line-height: 1.6;
}
.composer-input::placeholder {
  color: var(--text-muted);
}
.composer-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 8px 10px;
  border-top: 1px solid var(--border-light);
}
.cb-left {
  display: flex;
  align-items: center;
  gap: 6px;
}

.cb-select {
  position: relative;
  display: flex;
  align-items: center;
  gap: 5px;
  padding: 5px 10px;
  border-radius: var(--radius-sm);
  border: 1px solid var(--border);
  font-size: 12px;
  color: var(--text-secondary);
  cursor: pointer;
  background: var(--surface);
  transition: all var(--transition);
  user-select: none;
}
.cb-select:hover {
  border-color: #cbd5e1;
  background: var(--surface-alt);
}
.cb-select .el-icon {
  width: 13px;
  height: 13px;
}
.chevron {
  width: 12px !important;
  height: 12px !important;
  color: var(--text-muted);
}

.cb-dropdown {
  position: absolute;
  bottom: calc(100% + 4px);
  left: 0;
  min-width: 180px;
  background: var(--surface);
  border: 1px solid var(--border);
  border-radius: var(--radius);
  box-shadow: var(--shadow-lg);
  z-index: 100;
  padding: 4px;
  animation: drop-in 0.12s ease;
}
@keyframes drop-in {
  from {
    opacity: 0;
    transform: translateY(4px);
  }
  to {
    opacity: 1;
    transform: translateY(0);
  }
}
.cb-drop-item {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 7px 10px;
  border-radius: var(--radius-sm);
  font-size: 13px;
  cursor: pointer;
}
.cb-drop-item:hover {
  background: var(--surface-alt);
}
.dot-sm {
  width: 6px;
  height: 6px;
  border-radius: 50%;
}
.dot-online {
  background: var(--success);
}
.dot-offline {
  background: var(--text-muted);
}

.cb-btn {
  display: flex;
  align-items: center;
  justify-content: center;
  width: 32px;
  height: 32px;
  border-radius: var(--radius-sm);
  border: 1px solid var(--border);
  background: var(--surface);
  cursor: pointer;
  transition: all var(--transition);
}
.cb-btn .el-icon {
  width: 15px;
  height: 15px;
  color: var(--text-secondary);
}
.cb-btn:hover {
  background: var(--surface-alt);
}
.cb-btn.active {
  background: var(--brand-light);
  border-color: var(--brand);
}
.cb-btn.active .el-icon {
  color: var(--brand);
}

.btn-send {
  width: 36px;
  height: 36px;
  border-radius: 50%;
  border: none;
  background: var(--brand);
  color: #fff;
  cursor: pointer;
  display: flex;
  align-items: center;
  justify-content: center;
  transition: all var(--transition);
}
.btn-send .el-icon {
  width: 17px;
  height: 17px;
}
.btn-send:hover {
  background: #1d4ed8;
  transform: scale(1.05);
}
.btn-send:disabled {
  background: #94a3b8;
  cursor: not-allowed;
  transform: none;
}
.btn-send:disabled:hover {
  transform: none;
}

/* ===== 右侧面板 ===== */
.cw-right {
  width: 280px;
  min-width: 280px;
  background: var(--surface);
  border-left: 1px solid var(--border);
  overflow-y: auto;
  position: relative;
  display: flex;
  flex-direction: column;
  gap: 2px;
  padding: 12px;
  transition:
    width 0.25s ease,
    min-width 0.25s ease;
}
.cw-right.collapsed {
  width: 36px;
  min-width: 36px;
  padding: 12px 4px;
  overflow: hidden;
}
.right-toggle {
  position: absolute;
  top: 14px;
  left: -28px;
  z-index: 20;
  width: 24px;
  height: 24px;
  border-radius: 50%;
  border: 1px solid var(--border);
  background: var(--surface);
  cursor: pointer;
  display: flex;
  align-items: center;
  justify-content: center;
  color: var(--text-secondary);
  transition: all var(--transition);
}
.right-toggle:hover {
  background: var(--surface-alt);
  color: var(--text);
}
.right-toggle .el-icon {
  width: 14px;
  height: 14px;
}

.rp-card {
  background: var(--surface);
  border: 1px solid var(--border-light);
  border-radius: var(--radius);
  padding: 14px;
}
.rp-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  font-size: 13px;
  font-weight: 700;
  margin-bottom: 10px;
}
.rp-dot {
  width: 7px;
  height: 7px;
  border-radius: 50%;
}
.rp-dot.online {
  background: var(--success);
}
.rp-dot.offline {
  background: var(--text-muted);
}

.rp-node-info {
  display: flex;
  flex-direction: column;
  gap: 4px;
}
.rp-node-name {
  font-size: 15px;
  font-weight: 700;
}
.rp-node-row {
  display: flex;
  justify-content: space-between;
  font-size: 12px;
  color: var(--text-secondary);
}
.rp-empty {
  color: var(--text-muted);
  font-size: 13px;
  text-align: center;
  padding: 12px 0;
}

.rp-refresh {
  border: none;
  background: none;
  cursor: pointer;
  padding: 2px;
  color: var(--text-muted);
  border-radius: 4px;
}
.rp-refresh:hover {
  color: var(--text);
  background: var(--surface-alt);
}
.rp-refresh .el-icon {
  width: 14px;
  height: 14px;
}

.rp-metrics {
  display: flex;
  flex-direction: column;
  gap: 10px;
}
.rm-item {
}
.rm-top {
  display: flex;
  justify-content: space-between;
  margin-bottom: 4px;
  font-size: 12px;
}
.rm-label {
  color: var(--text-secondary);
  font-weight: 500;
}
.rm-val {
  font-weight: 700;
}
.rm-bar {
  height: 4px;
  background: #f1f5f9;
  border-radius: 2px;
  overflow: hidden;
}
.rm-bar span {
  display: block;
  height: 100%;
  border-radius: 2px;
  transition: width 0.4s ease;
}
.rm-chart {
  height: 36px;
  margin-top: 4px;
}
.rm-footer {
  display: flex;
  justify-content: space-between;
  margin-top: 8px;
  padding-top: 8px;
  border-top: 1px solid var(--border-light);
  font-size: 11px;
  color: var(--text-muted);
}

.rp-quicks {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 6px;
}
.rp-quicks button {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 5px;
  padding: 10px 6px;
  border-radius: var(--radius-sm);
  border: 1px solid var(--border-light);
  background: var(--surface);
  cursor: pointer;
  font-size: 11px;
  color: var(--text-secondary);
  transition: all var(--transition);
}
.rp-quicks button:hover {
  background: var(--surface-alt);
  border-color: var(--border);
}
.rp-quicks button .el-icon {
  width: 20px;
  height: 20px;
}

/* ── 审批交互卡片（对话内嵌）── */
.approval-inline-card {
  display: flex;
  gap: 14px;
  align-items: flex-start;
  padding: 18px 20px;
  margin: 12px 0;
  background: linear-gradient(135deg, #fffbeb 0%, #fef3c7 100%);
  border: 1.5px solid #fde68a;
  border-radius: 14px;
  animation: approvalSlideIn .35s ease;
}
@keyframes approvalSlideIn {
  from { opacity: 0; transform: translateY(-8px); }
  to { opacity: 1; transform: translateY(0); }
}
.aic-icon {
  font-size: 28px;
  flex-shrink: 0;
  margin-top: 2px;
}
.aic-body { flex: 1; }
.aic-title {
  font-size: 15px;
  font-weight: 700;
  color: #92400e;
  margin-bottom: 6px;
}
.aic-plan {
  font-size: 14px;
  color: #78350f;
  font-weight: 500;
}
.aic-plan-detail {
  font-size: 12px;
  color: #a16207;
  margin-top: 4px;
  line-height: 1.5;
  max-height: 80px;
  overflow-y: auto;
}
.aic-actions {
  display: flex;
  gap: 10px;
  margin-top: 14px;
}
.aic-btn {
  flex: 1;
  padding: 10px 0;
  border: none;
  border-radius: 8px;
  font-weight: 600;
  font-size: 14px;
  cursor: pointer;
  transition: all .2s;
}
.aic-approve {
  background: #10b981;
  color: #fff;
}
.aic-approve:hover {
  background: #059669;
  transform: translateY(-1px);
  box-shadow: 0 2px 8px rgba(16,185,129,.3);
}
.aic-reject {
  background: #ef4444;
  color: #fff;
}
.aic-reject:hover {
  background: #dc2626;
  transform: translateY(-1px);
  box-shadow: 0 2px 8px rgba(239,68,68,.3);
}

/* markdown 渲染内容样式 */
.markdown-body {
  line-height: 1.55;
  word-break: break-word;
  white-space: normal;
}
.markdown-body h1, .markdown-body h2, .markdown-body h3, .markdown-body h4 {
  margin: 10px 0 6px;
  font-weight: 600;
  line-height: 1.35;
}
.markdown-body h1 { font-size: 1.2em; border-bottom: 1px solid #e2e8f0; padding-bottom: 4px; }
.markdown-body h2 { font-size: 1.1em; }
.markdown-body h3 { font-size: 1.02em; }
.markdown-body h4 { font-size: 1em; }
.markdown-body p { margin: 4px 0; }
.markdown-body ul, .markdown-body ol { padding-left: 18px; margin: 4px 0; }
.markdown-body li { margin: 1px 0; }
.markdown-body strong { font-weight: 600; }
.markdown-body table {
  display: table !important;
  border-collapse: collapse !important;
  width: 100% !important;
  margin: 8px 0;
  font-size: 13px;
  line-height: 1.4;
  word-break: normal;
  white-space: normal;
  border: 1px solid #d1d5db !important;
}
.markdown-body thead { display: table-header-group !important; }
.markdown-body tbody { display: table-row-group !important; }
.markdown-body tr { display: table-row !important; border-bottom: 1px solid #d1d5db !important; }
.markdown-body th, .markdown-body td {
  display: table-cell !important;
  border: 1px solid #d1d5db !important;
  padding: 5px 8px;
  text-align: left;
  word-break: normal;
  white-space: normal;
}
.markdown-body th {
  background: #f3f4f6 !important;
  font-weight: 600;
}
.markdown-body tr:last-child td {
  border-bottom: none !important;
}
.markdown-body code {
  background: #f1f5f9;
  padding: 1px 4px;
  border-radius: 3px;
  font-size: 12.5px;
  font-family: "Cascadia Code", "Fira Code", monospace;
}
.markdown-body pre {
  background: #1e293b;
  color: #e2e8f0;
  padding: 10px 14px;
  border-radius: 6px;
  overflow-x: auto;
  margin: 8px 0;
  font-size: 13px;
  line-height: 1.45;
  white-space: pre;
}
.markdown-body pre code {
  background: transparent;
  padding: 0;
  color: inherit;
  font-size: inherit;
}
.markdown-body blockquote {
  border-left: 3px solid #94a3b8;
  padding: 2px 10px;
  margin: 6px 0;
  color: #64748b;
  background: #f8fafc;
}
.markdown-body hr {
  border: none;
  border-top: 1px solid #e2e8f0;
  margin: 10px 0;
}
.markdown-body a {
  color: var(--primary, #3b82f6);
  text-decoration: underline;
}

/* ===== 多智能体并行执行面板 ===== */
.parallel-progress {
  background: linear-gradient(135deg, #0f172a 0%, #1e293b 100%);
  border-radius: var(--radius);
  padding: 14px 16px;
  margin-bottom: 8px;
}
.pp-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 12px;
}
.pp-title {
  font-size: 13px;
  font-weight: 600;
  color: #cbd5e1;
}
.pp-count {
  font-size: 12px;
  color: #64748b;
  background: rgba(255,255,255,0.08);
  padding: 2px 8px;
  border-radius: 10px;
}
.pp-tasks {
  display: flex;
  flex-direction: column;
  gap: 10px;
}
.pp-task {
  background: rgba(255,255,255,0.06);
  border-radius: 8px;
  padding: 10px 12px;
  border-left: 3px solid transparent;
}
.pp-task.running {
  border-left-color: #3b82f6;
}
.pp-task.completed {
  border-left-color: #22c55e;
  background: rgba(34, 197, 94, 0.1);
}
.pp-task.failed {
  border-left-color: #ef4444;
  background: rgba(239, 68, 68, 0.1);
}
.pp-task-header {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-bottom: 6px;
}
.pp-task-icon {
  font-size: 16px;
}
.pp-task-label {
  flex: 1;
  font-size: 13px;
  color: #e2e8f0;
}
.pp-task-status {
  font-size: 14px;
}
.status-spinner-sm {
  width: 14px;
  height: 14px;
  border: 1.5px solid #64748b;
  border-top-color: #3b82f6;
  border-radius: 50%;
  animation: spin 0.8s linear infinite;
}
@keyframes spin {
  to { transform: rotate(360deg); }
}
.status-check {
  color: #22c55e;
  font-weight: 700;
}
.status-error {
  color: #ef4444;
  font-weight: 700;
}
.status-pending {
  color: #64748b;
}
.pp-task-bar {
  height: 4px;
  background: rgba(255,255,255,0.1);
  border-radius: 2px;
  overflow: hidden;
}
.pp-task-progress {
  height: 100%;
  background: linear-gradient(90deg, #3b82f6, #60a5fa);
  border-radius: 2px;
  transition: width 0.3s ease;
}
.pp-task-time {
  font-size: 11px;
  color: #64748b;
  margin-top: 4px;
}

/* ===== 智能体状态卡片 ===== */
.agent-status-card {
  background: linear-gradient(135deg, #fef3c7 0%, #fde68a 100%);
  border: none;
}
.agent-status-card .rp-head {
  color: #92400e;
}
.agent-status-grid {
  display: grid;
  grid-template-columns: repeat(3, 1fr);
  gap: 10px;
  margin-top: 12px;
}
.status-item {
  text-align: center;
  padding: 10px 6px;
  background: rgba(255,255,255,0.6);
  border-radius: 8px;
}
.status-item.idle { opacity: 0.7; }
.status-item.running, .status-item.scanning { opacity: 1; }
.status-icon {
  font-size: 20px;
  display: block;
  margin-bottom: 4px;
}
.status-label {
  font-size: 11px;
  color: #92400e;
  display: block;
}
.status-value {
  font-size: 12px;
  font-weight: 600;
  color: #78350f;
  display: block;
  margin-top: 2px;
}
.anomaly-alert {
  margin-top: 12px;
  padding: 10px;
  background: rgba(239, 68, 68, 0.1);
  border-radius: 6px;
}
.alert-title {
  font-size: 12px;
  font-weight: 600;
  color: #dc2626;
  margin-bottom: 8px;
}

/* ===== 主动监测卡片 ===== */
.proactive-card {
  background: linear-gradient(135deg, #ecfdf5 0%, #d1fae5 100%);
  border: none;
}
.proactive-card .rp-head {
  color: #065f46;
}
.proactive-switch {
  position: relative;
  display: inline-block;
  width: 40px;
  height: 22px;
  cursor: pointer;
}
.proactive-switch input {
  opacity: 0;
  width: 0;
  height: 0;
}
.switch-track {
  position: absolute;
  top: 0;
  left: 0;
  right: 0;
  bottom: 0;
  background: #94a3b8;
  border-radius: 11px;
  transition: background var(--transition);
}
.switch-track::before {
  content: '';
  position: absolute;
  top: 2px;
  left: 2px;
  width: 18px;
  height: 18px;
  background: white;
  border-radius: 50%;
  transition: transform var(--transition);
}
.proactive-switch input:checked + .switch-track {
  background: #22c55e;
}
.proactive-switch input:checked + .switch-track::before {
  transform: translateX(18px);
}
.proactive-active {
  margin-top: 10px;
  padding: 10px;
  background: rgba(34, 197, 94, 0.1);
  border-radius: 6px;
}
.active-indicator {
  display: inline-block;
  width: 8px;
  height: 8px;
  background: #22c55e;
  border-radius: 50%;
  animation: pulse 1.5s ease-in-out infinite;
}
@keyframes pulse {
  0%, 100% { opacity: 1; }
  50% { opacity: 0.5; }
}
.proactive-active span {
  font-size: 12px;
  color: #065f46;
  margin-left: 8px;
}
.proactive-inactive {
  margin-top: 10px;
  font-size: 12px;
  color: #64748b;
}

/* ===== 学习洞察卡片 ===== */
.learning-card {
  background: linear-gradient(135deg, #ede9fe 0%, #ddd6fe 100%);
  border: none;
}
.learning-card .rp-head {
  color: #5b21b6;
}
.insight-item {
  padding: 10px;
  background: rgba(255,255,255,0.6);
  border-radius: 6px;
  margin-bottom: 8px;
}
.insight-item:last-child {
  margin-bottom: 0;
}
.insight-badge {
  display: inline-block;
  font-size: 10px;
  font-weight: 600;
  padding: 2px 6px;
  background: rgba(99, 102, 241, 0.2);
  color: #5b21b6;
  border-radius: 4px;
  margin-bottom: 4px;
}
.insight-text {
  font-size: 12px;
  color: #3f3f46;
  display: block;
}
.insight-confidence {
  font-size: 11px;
  color: #64748b;
  margin-top: 4px;
}

/* ===== 沙箱状态卡片 ===== */
.sandbox-card {
  background: linear-gradient(135deg, #f0f9ff 0%, #e0f2fe 100%);
  border: none;
}
.sandbox-card .rp-head {
  color: #0369a1;
}
.sandbox-info {
  display: flex;
  flex-direction: column;
  gap: 8px;
  margin-top: 8px;
}
.sandbox-row {
  display: flex;
  justify-content: space-between;
  font-size: 12px;
  color: #334155;
}
.sandbox-row span:first-child {
  color: #64748b;
}

/* 引用相关样式 */
.citation-foot {
  margin-top: 8px;
  padding: 8px 12px;
  background: #f0f4ff;
  border-radius: 8px;
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px;
}
.cit-label {
  font-size: 12px;
  color: #697791;
  margin-right: 4px;
}
.cit-badge {
  display: inline-block;
  padding: 2px 10px;
  background: #1677ff;
  color: #fff;
  border-radius: 12px;
  font-size: 12px;
  cursor: pointer;
  transition: all .2s;
}
.cit-badge:hover {
  background: #0958d9;
  transform: translateY(-1px);
}
:deep(.md-citation) {
  display: inline-block;
  background: #e6f4ff;
  color: #1677ff;
  border: 1px solid #91caff;
  border-radius: 3px;
  padding: 0 3px;
  font-size: .85em;
  font-weight: 600;
  cursor: pointer;
  margin: 0 1px;
}
:deep(.md-citation:hover) {
  background: #1677ff;
  color: #fff;
}
.citation-detail .cit-meta {
  display: flex;
  justify-content: space-between;
  align-items: center;
  margin-bottom: 8px;
}
.citation-detail .cit-index {
  background: #1677ff;
  color: #fff;
  padding: 2px 10px;
  border-radius: 16px;
  font-weight: 600;
  font-size: 14px;
}
.citation-detail .cit-score {
  color: #52c41a;
  font-weight: 600;
}
.citation-detail .cit-doc {
  font-size: 15px;
  font-weight: 600;
  color: #0f1f3d;
  margin-bottom: 4px;
}
.citation-detail .cit-section {
  font-size: 12px;
  color: #697791;
}
.citation-detail .cit-content {
  font-size: 13px;
  line-height: 1.7;
  color: #334155;
  white-space: pre-wrap;
}
</style>
