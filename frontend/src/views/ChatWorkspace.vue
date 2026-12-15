<template>
  <div class="cw-root" :class="{ 'sess-collapsed': sessCollapsed }">
    <!-- ====== 左侧会话列表 ====== -->
    <aside class="cw-sidebar" v-loading="sidebarLoading" element-loading-text="加载会话列表..." element-loading-background="rgba(255,255,255,0.8)">
      <div class="sidebar-head">
        <div class="brand">
          <img :src="sessionListImg" class="brand-icon" alt="会话列表" />
          <span class="brand-text">会话列表</span>
        </div>
        <button class="btn-new-session" @click="createSession">
          <el-icon><Plus /></el-icon>
          新对话
        </button>
        <div
          class="sess-collapse-btn"
          :title="sessCollapsed ? '展开会话列表' : '折叠会话列表'"
          @click="sessCollapsed = !sessCollapsed"
        >
          <el-icon size="15"><component :is="sessCollapsed ? Expand : Fold" /></el-icon>
        </div>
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
    <section class="cw-main" v-loading="mainLoading" element-loading-text="加载对话区域..." element-loading-background="rgba(255,255,255,0.8)">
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
          <template v-if="(activeRunId && isRunning) || loading">
            <button class="btn-action danger" title="停止生成并切断连接" @click="pauseRun">
              <el-icon><VideoPause /></el-icon>
              暂停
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
                  <img v-if="myAvatarUrl" :src="myAvatarUrl" class="msg-avatar-img" alt="" />
                  <el-icon v-else><User /></el-icon>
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
                    <span style="font-size: 11px; color: #8398aa"
                      >{{ m.thinking?.steps?.length || 0 }} 步<span v-if="m.thinking?.elapsedTime"> / {{ m.thinking.elapsedTime }}s</span></span
                    >
                    <el-icon class="think-chevron" :class="{ open: !m._thinkCollapsed }" size="14"><ArrowDown /></el-icon>
                  </div>
                  <div class="think-steps" v-show="!m._thinkCollapsed">
                    <template v-for="(s, si) in m.thinking?.steps || []" :key="si">
                      <div :class="['ts-row', s.status]">
                        <el-icon class="ts-dot-green" size="12"><Check /></el-icon>
                        <span class="ts-label">{{ s.label }}</span>
                      </div>
                      <div
                        v-for="(c, ci) in cardsForStep(m.thinking?.cards, s.key)"
                        :key="'c' + si + '-' + ci"
                        class="ev-card"
                      >
                        <span class="ev-badge">{{ cardBadge(c.type) }}</span>
                        <span class="ev-text">{{ c.summary }}</span>
                      </div>
                    </template>
                    <!-- 无对应步骤的兜底卡片（如安全阻断、普通模式证据等） -->
                    <div
                      v-for="(c, ci) in orphanCards(m.thinking)"
                      :key="'u' + ci"
                      class="ev-card"
                    >
                      <span class="ev-badge">{{ cardBadge(c.type) }}</span>
                      <span class="ev-text">{{ c.summary }}</span>
                    </div>
                  </div>
                </div>
                <!-- 多智能体并行树（消息内嵌，完成后保留在报告上方） -->
                <div v-if="m.subTasks?.length" class="parallel-progress msg-subtasks">
                  <div class="pp-root">
                    <div class="pp-root-badge">
                      <img :src="agentSectionImg" class="pp-root-robot pp-root-agent" alt="subagent" />
                      <span class="pp-root-sub">multi-agent</span>
                    </div>
                    <span class="pp-root-label">多智能体协作</span>
                    <span class="pp-root-desc">{{ m.subTasks.length }} 个并行分支</span>
                    <span class="pp-count">{{ m.subTasks.filter(t => t.status === 'completed').length }}/{{ m.subTasks.length }} 完成</span>
                  </div>
                  <div class="pp-branches">
                    <div
                      v-for="(task, ti) in m.subTasks"
                      :key="task.taskId"
                      :class="['pp-branch', task.status]"
                    >
                      <div class="pp-branch-gutter">
                        <span
                          v-if="ti < m.subTasks.length - 1"
                          :class="['pp-branch-rail', `rail-${task.status}`]"
                        ></span>
                        <span :class="['pp-branch-elbow', `elbow-${task.status}`]"></span>
                      </div>
                      <div class="pp-branch-node">
                        <div class="pp-task-header" @click="task.collapsed = !task.collapsed">
                          <div class="pp-task-badge">
                          <img :src="robotImg" class="pp-task-robot" alt="subagent" />
                          <span class="pp-task-sub">subagent</span>
                        </div>
                          <span class="pp-task-label">{{ task.label }}</span>
                          <span v-if="(task.thinkingSteps || []).length" class="pp-step-count">
                            {{ task.thinkingSteps?.length }} 步
                          </span>
                          <span :class="['pp-task-status', task.status]">
                            <span v-if="task.status === 'running'" class="status-spinner-sm"></span>
                            <el-icon v-else-if="task.status === 'completed'" class="status-check" size="13"><Check /></el-icon>
                            <el-icon v-else-if="task.status === 'failed'" class="status-error" size="13"><CircleClose /></el-icon>
                            <el-icon v-else class="status-pending" size="13"><Loading /></el-icon>
                          </span>
                          <el-icon class="pp-chevron" :class="{ open: !task.collapsed }"><ArrowDown /></el-icon>
                        </div>
                        <div class="pp-task-bar">
                          <div
                            class="pp-task-progress"
                            :style="{ width: getProgressWidth(task) }"
                          ></div>
                        </div>
                        <div v-show="!task.collapsed" class="pp-task-detail">
                          <div v-for="s in task.thinkingSteps || []" :key="s.key">
                            <div :class="['ts-row', s.status]">
                              <div class="ts-indicator">
                                <el-icon v-if="s.status === 'done'" size="12"><Check /></el-icon>
                                <el-icon v-else-if="s.status === 'failed'" size="14"><Close /></el-icon>
                                <span v-else class="ts-dot-pending"></span>
                              </div>
                              <span class="ts-label">{{ s.label }}</span>
                            </div>
                          </div>
                          <div v-if="task.result" class="pp-task-result markdown-body" v-html="renderMd(task.result)"></div>
                          <div v-if="task.duration" class="pp-task-time">耗时 {{ task.duration }}ms</div>
                        </div>
                      </div>
                    </div>
                  </div>
                </div>
                <div class="msg-bubble">
                  <div class="msg-text markdown-body" v-html="renderMdWithCitations(m.content, m.citations)" @click="handleCitationClick($event, m.citations)"></div>
                </div>
                <div v-if="m.status === 'error'" class="msg-error" style="margin-top:6px;display:inline-flex;align-items:center;gap:4px;color:#f45050;font-size:12px">
                  <el-icon><CircleClose /></el-icon><span>消息发送失败，请检查后端服务后重试</span>
                </div>
                <!-- 引用标识 -->
                <div v-if="m.citations?.length" class="citation-foot">
                  <span class="cit-label">引用 {{ m.citations.length }} 个知识库切片：</span>
                  <span
                    v-for="c in m.citations"
                    :key="c.index"
                    class="cit-badge"
                    @click="showCitation(c)"
                  >[{{ c.index }}] {{ c.docTitle }}</span>
                </div>
                <span class="msg-time">{{ typeof m.time === 'string' && m.time.includes('T') ? formatLocalTime(m.time) : m.time }}</span>
                <!-- AI 回复操作条 -->
                <div v-if="m.role !== 'USER'" class="msg-actions">
                  <button class="msg-act" title="复制回复内容" @click="copyMessage(m)">
                    <el-icon size="13"><CopyDocument /></el-icon><span>复制</span>
                  </button>
                  <button class="msg-act" title="下载为 Markdown 文件" @click="downloadMessageMd(m)">
                    <el-icon size="13"><Download /></el-icon><span>Markdown</span>
                  </button>
                  <button
                    v-if="isLastAiMessage(m, i)"
                    class="msg-act"
                    title="重新生成该回复"
                    :disabled="loading"
                    @click="retryRun"
                  >
                    <el-icon size="13"><RefreshLeft /></el-icon><span>重新生成</span>
                  </button>
                </div>
              </div>
            </div>
          </div>

          <!-- 多智能体并行执行面板（目录树式并行分支，可折叠 ReAct 细节，仅执行中显示） -->
          <div
            v-if="loading && isMultiAgent && subTaskProgress.length > 0"
            class="msg-row msg-agent"
          >
            <div class="msg-avatar">
              <el-icon><Cpu /></el-icon>
            </div>
            <div class="msg-body">
              <div class="msg-sender">多智能体协作</div>
              <div class="parallel-progress">
                <!-- 根节点：主任务 -->
                <div class="pp-root">
                  <div class="pp-root-badge">
                    <img :src="agentSectionImg" class="pp-root-robot pp-root-agent" alt="subagent" />
                    <span class="pp-root-sub">subagent</span>
                  </div>
                  <span class="pp-title-pulse"></span>
                  <span class="pp-root-label">主任务分解</span>
                  <span class="pp-root-desc">并行执行 {{ subTaskProgress.length }} 个分支</span>
                  <button class="pp-collapse-all" @click="toggleAllCollapsed">
                    {{ allCollapsed ? '全部展开' : '全部折叠' }}
                  </button>
                  <span class="pp-count">{{ completedSubTasks }}/{{ subTaskProgress.length }} 完成</span>
                  <span v-if="synthesizing" class="pp-synthesizing">
                    <span class="status-spinner-sm"></span>正在汇总各分支结果...
                  </span>
                </div>
                <!-- 并行分支：目录树结构（主干 → 分叉 → 各智能体） -->
                <div class="pp-branches">
                  <div
                    v-for="(task, ti) in subTaskProgress"
                    :key="task.taskId"
                    :class="['pp-branch', task.status]"
                  >
                    <div class="pp-branch-gutter">
                      <span
                        v-if="ti < subTaskProgress.length - 1"
                        :class="['pp-branch-rail', `rail-${task.status}`]"
                      ></span>
                      <span :class="['pp-branch-elbow', `elbow-${task.status}`]"></span>
                    </div>
                    <div class="pp-branch-node">
                      <!-- 分支头：点击折叠/展开 -->
                      <div class="pp-task-header" @click="task.collapsed = !task.collapsed">
                        <div class="pp-task-badge">
                          <img :src="robotImg" class="pp-task-robot" alt="subagent" />
                          <span class="pp-task-sub">subagent</span>
                        </div>
                        <span class="pp-task-label">{{ task.label }}</span>
                        <span v-if="(task.thinkingSteps || []).length" class="pp-step-count">
                          {{ task.thinkingSteps?.length }} 步
                        </span>
                        <span :class="['pp-task-status', task.status]">
                          <span v-if="task.status === 'running'" class="status-spinner-sm"></span>
                          <el-icon v-else-if="task.status === 'completed'" class="status-check" size="13"><Check /></el-icon>
                          <el-icon v-else-if="task.status === 'failed'" class="status-error" size="13"><CircleClose /></el-icon>
                          <el-icon v-else class="status-pending" size="13"><Loading /></el-icon>
                        </span>
                        <el-icon class="pp-chevron" :class="{ open: !task.collapsed }"><ArrowDown /></el-icon>
                      </div>
                      <div class="pp-task-bar">
                        <div
                          class="pp-task-progress"
                          :class="{ 'pp-task-progress-indeterminate': task.status === 'running' }"
                          :style="task.status === 'running' ? {} : { width: getProgressWidth(task) }"
                        ></div>
                      </div>
                      <!-- 折叠区：该分支的 ReAct 推理细节（与智能模式一致的步骤 + 证据） -->
                      <div v-show="!task.collapsed" class="pp-task-detail">
                        <div v-for="s in task.thinkingSteps || []" :key="s.key">
                          <div :class="['ts-row', s.status]">
                            <div class="ts-indicator">
                              <span v-if="s.status === 'active'" class="ts-spinner-sm"></span>
                              <el-icon v-else-if="s.status === 'done'" size="12"><Check /></el-icon>
                              <el-icon v-else-if="s.status === 'failed'" size="14"><Close /></el-icon>
                              <span v-else class="ts-dot-pending"></span>
                            </div>
                            <span class="ts-label">{{ s.label }}</span>
                          </div>
                          <div
                            v-for="ev in (task.evidenceCards || []).filter(c => c.step === s.key)"
                            :key="ev.time"
                            class="ev-card"
                          >
                            <span class="ev-badge">{{ subEvBadge(ev) }}</span>
                            <span class="ev-text">{{ ev.summary }}</span>
                          </div>
                        </div>
                        <div v-if="task.result" class="pp-task-result">{{ task.result }}</div>
                        <div v-if="task.duration" class="pp-task-time">耗时 {{ task.duration }}ms</div>
                      </div>
                    </div>
                  </div>
                </div>
                <div class="pp-footer">
                  <span>协作模式：任务分解 → 并行执行 → 结果汇聚</span>
                </div>
              </div>
            </div>
          </div>

          <!-- 多智能体等待阶段（任务分解中） -->
          <div
            v-if="loading && isMultiAgent && subTaskProgress.length === 0"
            class="msg-row msg-agent"
          >
            <div class="msg-avatar">
              <el-icon><Cpu /></el-icon>
            </div>
            <div class="msg-body">
              <div class="msg-sender">多智能体协作</div>
              <div class="think-card">
                <div class="think-head">
                  <span class="think-spinner"></span>
                  <span>任务分解中 — LLM 正在分析并拆分复杂任务...</span>
                  <span class="think-timer">{{ elapsedTime }}s</span>
                </div>
              </div>
            </div>
          </div>

          <!-- 实时思考链（运行中，非多智能体模式） -->
          <div
            v-if="loading && !isMultiAgent && thinkingSteps.length > 0"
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
                  <span>{{ loading ? (agentMode === 'smart' ? 'ReAct 推理中' : '智能体思考中') : '思考过程' }}</span>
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
                                    ? "重规划"
                                    : "执行"
                                  : ev.type === "tot"
                                    ? "ToT"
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
            <el-icon class="aic-icon"><Clock /></el-icon>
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

          <!-- 多智能体澄清表单：一次收集所有需要确认的子任务 -->
          <div v-if="clarifyPending" class="msg-row msg-agent">
            <div class="msg-avatar">
              <el-icon><Cpu /></el-icon>
            </div>
            <div class="msg-body">
              <div class="msg-sender">需要补充信息</div>
              <div class="clarify-card">
                <div class="clarify-tip">
                  有 {{ clarifyPending.questions.length }} 个子任务需要你补充信息，填写后会自动继续执行：
                </div>
                <div v-for="q in clarifyPending.questions" :key="q.taskId" class="clarify-item">
                  <div class="clarify-label">{{ q.label }}</div>
                  <div class="clarify-question">{{ q.question }}</div>
                  <el-input
                    v-model="clarifyPending.answers[q.taskId]"
                    type="textarea"
                    :rows="2"
                    placeholder="在此填写说明..."
                  />
                </div>
                <div class="clarify-actions">
                  <el-button
                    type="primary"
                    size="small"
                    :loading="clarifyPending.submitting"
                    @click="submitClarify"
                  >提交并继续执行</el-button>
                </div>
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

          <!-- 工具执行实时日志（安装/部署等流式输出） -->
          <div v-if="toolLogLines.length" class="tool-log-card">
            <div class="tool-log-head" @click="toolLogCollapsed = !toolLogCollapsed">
              <el-icon size="14"><Monitor /></el-icon>
              <span>执行日志</span>
              <span class="tool-log-count">{{ toolLogLines.length }} 行</span>
              <el-icon class="think-chevron" :class="{ open: !toolLogCollapsed }" size="14"><ArrowDown /></el-icon>
            </div>
            <div class="tool-log-body" v-show="!toolLogCollapsed">
              <pre class="tool-log-pre"><code v-for="(line, li) in toolLogLines" :key="li">{{ line }}</code></pre>
            </div>
          </div>
        </div>
        <!-- /msg-area-inner -->
      </div>

      <!-- 输入区 -->
      <div :class="['composer', `composer-${agentMode}`]">
        <div class="composer-inner">
          <textarea
            class="composer-input"
            v-model="input"
            :placeholder="agentMode === 'smart' ? '智能模式：Agent 将自主规划并调用工具完成任务...' : agentMode === 'multi' ? '多智能体：多个 Agent 并行协作处理复杂任务...' : '输入运维问题，Enter 发送，Shift+Enter 换行...'"
            :rows="2"
            @keydown.enter.exact.prevent="sendMessage"
            @keydown.enter.shift.exact="input += '\n'"
            ref="inputRef"
          ></textarea>
          <div class="composer-bar">
            <div class="cb-left">
              <!-- 模式切换 -->
              <div class="mode-switch" @click="cycleAgentMode" :title="agentModeLabel">
                <el-icon><component :is="agentModeIcon" /></el-icon>
                <span>{{ agentMode === 'normal' ? '普通' : agentMode === 'smart' ? '智能' : '多体' }}</span>
                <span class="mode-dot" :class="`md-${agentMode}`"></span>
              </div>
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
              <div
                class="cb-select"
                @click="modelDropdownVisible = !modelDropdownVisible"
                title="选择模型"
              >
                <el-icon><Cpu /></el-icon>
                <span>{{ selectedModelName || "选择模型" }}</span>
                <el-icon class="chevron"><ArrowDown /></el-icon>
                <div v-if="modelDropdownVisible" class="cb-dropdown" @click.stop>
                  <div
                    v-for="m in availableModels"
                    :key="m.key"
                    :class="['cb-drop-item', m.key === selectedModel ? 'active' : '']"
                    @click="
                      selectModel(m.key);
                      modelDropdownVisible = false;
                    "
                  >
                    <span class="m-name">{{ m.name }}</span>
                    <span class="model-meta">{{ m.builtin ? '内置' : (m.provider || '自定义') }}</span>
                    <el-icon v-if="m.key === selectedModel" class="check"><Check /></el-icon>
                    <el-icon
                      v-if="!m.builtin"
                      class="model-del"
                      title="删除该模型"
                      @click.stop="deleteModel(m)"
                    ><Delete /></el-icon>
                  </div>
                  <div class="cb-drop-divider"></div>
                  <div class="cb-drop-add" @click="openModelDialog">
                    <el-icon><Plus /></el-icon><span>添加自定义模型</span>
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

    <!-- 添加自定义模型弹窗 -->
    <el-dialog v-model="modelDialogVisible" title="添加自定义模型" width="480px" :close-on-click-modal="false">
      <el-form label-width="92px">
        <el-form-item label="模型名称" required>
          <el-input v-model="modelForm.name" placeholder="如 deepseek-chat / gpt-4o-mini" />
        </el-form-item>
        <el-form-item label="供应商" required>
          <el-select v-model="modelForm.provider" style="width:100%">
            <el-option label="DeepSeek" value="deepseek" />
            <el-option label="阿里云通义（DashScope）" value="aliyun" />
            <el-option label="OpenAI 兼容" value="openai" />
            <el-option label="Ollama 本地" value="ollama" />
            <el-option label="自定义" value="custom" />
          </el-select>
        </el-form-item>
        <el-form-item label="Base URL">
          <el-input v-model="modelForm.baseUrl" placeholder="OpenAI 兼容接口地址，留空使用默认" />
        </el-form-item>
        <el-form-item label="API Key">
          <el-input v-model="modelForm.apiKey" type="password" show-password placeholder="留空则使用默认密钥" />
        </el-form-item>
        <el-form-item label="上下文窗口">
          <el-input-number v-model="modelForm.contextWindow" :min="1024" :step="4096" style="width:100%" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="modelDialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="modelSaving" @click="saveModel">保存并启用</el-button>
      </template>
    </el-dialog>

    <!-- ====== 右侧监控面板 ====== -->
    <aside class="cw-right" :class="{ collapsed: rightCollapsed }" v-loading="rightLoading" element-loading-text="加载系统指标..." element-loading-background="rgba(255,255,255,0.8)">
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
            <span style="display:inline-flex;align-items:center;gap:6px"><el-icon style="color:#1677ff"><Monitor /></el-icon><span>当前节点</span></span>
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
            <span style="display:inline-flex;align-items:center;gap:6px"><el-icon style="color:#1677ff"><DataLine /></el-icon><span>系统指标</span></span>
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
                        ? '#f45050'
                        : currentMetrics.cpu > 60
                          ? '#f59e0b'
                          : '#20b26b',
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
                        ? '#f45050'
                        : currentMetrics.cpu > 60
                          ? '#f59e0b'
                          : '#1677ff',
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
                        ? '#f45050'
                        : currentMetrics.memory > 65
                          ? '#f59e0b'
                          : '#20b26b',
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
                        ? '#f45050'
                        : currentMetrics.memory > 65
                          ? '#f59e0b'
                          : '#1677ff',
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
                        ? '#f45050'
                        : currentMetrics.disk > 70
                          ? '#f59e0b'
                          : '#20b26b',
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
                        ? '#f45050'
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
            <span style="display:inline-flex;align-items:center;gap:6px"><el-icon style="color:#1677ff"><Cpu /></el-icon><span>智能体状态</span></span>
            <span :class="['rp-dot', agentStatus.health === 'healthy' ? 'online' : agentStatus.health === 'warning' ? 'warning' : 'offline']"></span>
          </div>
          <div class="agent-status-grid">
            <div :class="['status-item', agentStatus.perception]">
              <img :src="perceptionImg" class="status-icon" alt="感知" />
              <span class="status-label">感知</span>
              <span class="status-value">{{ perceptionText }}</span>
            </div>
            <div :class="['status-item', agentStatus.decision]">
              <img :src="decisionImg" class="status-icon" alt="决策" />
              <span class="status-label">决策</span>
              <span class="status-value">{{ decisionText }}</span>
            </div>
            <div :class="['status-item', agentStatus.memory]">
              <img :src="memoryImg" class="status-icon" alt="记忆" />
              <span class="status-label">记忆</span>
              <span class="status-value">{{ memoryText }}</span>
            </div>
          </div>
          <div v-if="recentAnomalies.length > 0" class="anomaly-alert">
            <div class="alert-title">检测到异常 ({{ recentAnomalies.length }})</div>
            <div v-for="anomaly in recentAnomalies.slice(0, 2)" :key="anomaly.id" class="anomaly-row">
              <span :class="['anomaly-level', anomaly.level]">{{ anomaly.level === 'critical' ? '严重' : '警告' }}</span>
              <span>{{ anomaly.message || (anomaly.metric + ': ' + anomaly.value) }}</span>
            </div>
            <div v-if="recentAnomalies.length > 0" class="anomaly-more">
              <el-button link type="primary" size="small" @click="showAnomaliesDialog = true">
                查看全部 {{ recentAnomalies.length }} 条异常 <el-icon style="margin-left:2px"><ArrowRight /></el-icon>
              </el-button>
            </div>
          </div>
        </div>

        <!-- 主动监测 -->
        <div class="rp-card proactive-card">
          <div class="rp-head">
            <span style="display:inline-flex;align-items:center;gap:6px"><el-icon style="color:#1677ff"><SwitchIcon /></el-icon><span>主动监测</span></span>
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
            <span style="display:inline-flex;align-items:center;gap:6px"><el-icon style="color:#1677ff"><DataAnalysis /></el-icon><span>学习洞察</span></span>
            <button class="rp-refresh" :class="{ spinning: insightsLoading }" :disabled="insightsLoading" @click="loadInsights">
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
            <span style="display:inline-flex;align-items:center;gap:6px"><el-icon style="color:#1677ff"><Box /></el-icon><span>沙箱环境</span></span>
            <span :class="['rp-dot', sandboxStatus.status === 'running' ? 'online' : 'offline']"></span>
          </div>
          <div class="sandbox-info">
            <div class="sandbox-row"><span>模式</span><span>{{ sandboxStatus.mode || sandboxStatus.status || '-' }}</span></div>
            <div class="sandbox-row"><span>Docker</span><span>{{ sandboxStatus.dockerAvailable ? '可用' : '不可用' }}</span></div>
            <div class="sandbox-row"><span>超时</span><span>{{ sandboxStatus.timeout || 30 }}s</span></div>
          </div>
        </div>

        <!-- 快捷操作 -->
        <div class="rp-card">
          <div class="rp-head"><span style="display:inline-flex;align-items:center;gap:6px"><el-icon style="color:#1677ff"><MoreFilled /></el-icon><span>快捷操作</span></span></div>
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

    <!-- 异常详情弹窗 -->
    <el-dialog v-model="showAnomaliesDialog" title="异常详情" width="720px" :close-on-click-modal="false">
      <el-table :data="recentAnomalies" max-height="400" size="small" stripe>
        <el-table-column label="等级" width="80">
          <template #default="s">
            <span :class="['anomaly-tag', s.row.level === 'critical' ? 'tag-critical' : 'tag-warning']">
              {{ s.row.level === 'critical' ? '严重' : '警告' }}
            </span>
          </template>
        </el-table-column>
        <el-table-column label="异常指标" prop="message" min-width="200" show-overflow-tooltip />
        <el-table-column label="当前值" prop="value" width="100" />
        <el-table-column label="偏离" width="80">
          <template #default="s">{{ s.row.deviation || '-' }}%</template>
        </el-table-column>
        <el-table-column label="检测时间" width="170">
          <template #default="s">{{ formatLocalTime(s.row.created_at) }}</template>
        </el-table-column>
      </el-table>
      <template #footer>
        <el-button @click="showAnomaliesDialog = false">关闭</el-button>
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
          <div class="cit-doc">{{ citationDetail.docTitle }}</div>
          <div class="cit-section" v-if="citationDetail.section">{{ citationDetail.section }}</div>
          <el-divider />
          <div class="cit-content">{{ citationDetail.snippet }}</div>
        </div>
      </template>
    </el-drawer>
  </div>
</template>

<script lang="ts">
// 真正的模块级变量 — 组件销毁重建后仍保留（SPA 路由切换不丢失）
const _sessionRuntimeState = new Map<string, any>();
</script>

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
import { Marked } from "marked";
import hljs from "highlight.js";
import "highlight.js/styles/github.css";
import robotImg from "../assets/robot.png";
import agentSectionImg from "../assets/agentSection.png";
import perceptionImg from "../assets/动态感知.png";
import decisionImg from "../assets/决策.png";
import memoryImg from "../assets/记忆 .png";
import sessionListImg from "../assets/会话列表.png";
import {
  Monitor,
  DataLine,
  Cpu,
  Switch as SwitchIcon,
  DataAnalysis,
  Box,
  MoreFilled,
  Check,
  CircleClose,
  Loading,
  ArrowRight,
  Expand,
  Fold,
  User,
  CopyDocument,
  Download,
  RefreshLeft,
} from "@element-plus/icons-vue";
import { useAuth } from "../stores/auth";

const marked = new Marked({
  breaks: true,
  gfm: true,
  renderer: {
    code({ text, lang }) {
      const language = lang?.trim().split(/\s+/)[0];
      const html = language && hljs.getLanguage(language)
        ? hljs.highlight(text, { language }).value
        : hljs.highlightAuto(text).value;
      return '<pre><code class="hljs">' + html + '</code></pre>';
    },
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
  _thinkCollapsed?: boolean;
  role: string;
  content: string;
  status?: string;
  time?: string;
  plan?: any[];
  evidence?: any[];
  thinking?: { steps: ThinkStep[]; cards: EvidenceCard[]; elapsedTime?: number };
  citations?: Citation[];
  subTasks?: SubTaskProgress[];
  /** 该消息产生时的运行模式（normal / smart / multi），供"重新生成"恢复对应交互 */
  mode?: 'normal' | 'multi' | 'smart';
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
const sidebarLoading = ref(true);
// 会话列表折叠状态
const sessCollapsed = ref(false);
const mainLoading = ref(true);
const rightLoading = ref(true);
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
// SSE 无活动看门狗：后端挂起/无响应时避免页面永久停留在"正在生成中"
let sseLastActivity = 0;
let sseWatchdog: ReturnType<typeof setInterval> | null = null;
const SSE_NO_ACTIVITY_TIMEOUT = 5 * 60 * 1000; // 连续无事件 5 分钟视为超时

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
  toolLogLines: string[];
  streamingContent: string;
  isMultiAgent: boolean;
  subTaskProgress: SubTaskProgress[];
  runId: number;
  elapsedTime: number;
  elapsedTimerRef: any; // interval reference
}
// _sessionRuntimeState 已在模块级 <script> 中定义，此处不再重复声明

// SSE事件在后台会话不可见时，同步更新其运行时状态
function syncToRuntime(updater: (rt: SessionRuntimeState) => void) {
  const sid = generatingSessionId.value;
  if (!sid || sid === activeSession.value) return;
  let rt = _sessionRuntimeState.get(sid);
  if (!rt) {
    // 如果运行时状态不存在（不应该发生），创建一个并保存当前状态
    rt = {
      messages: [],
      thinkingSteps: [],
      evidenceCards: [],
      toolLogLines: [],
      streamingContent: "",
      isMultiAgent: false,
      subTaskProgress: [],
      runId: 0,
      elapsedTime: 0,
      elapsedTimerRef: null,
    };
    _sessionRuntimeState.set(sid, rt);
  }
  updater(rt);
}

const availableNodes = ref<any[]>([]);
const availableModels = ref<{ key: string; name: string; provider?: string; builtin?: boolean; id?: number }[]>([
  { key: 'mock', name: 'Mock（演示）', provider: 'internal', builtin: false }
]);
const historyMode = ref(false); // 历史记录模式筛选
const draftMode = ref(false);   // 草稿模式筛选

async function loadModels() {
  try {
    const r: any = await api.agentCore.models();
    const data = r?.data || r;
    if (Array.isArray(data) && data.length > 0) {
      availableModels.value = data.map((m: any) => ({
        key: m.name || m.model || m.id,
        name: m.displayName || m.name || m.model,
        provider: m.provider,
        builtin: !!m.builtin,
        id: m.id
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

// ===== 模型管理（后端数据库存储） =====
const modelDialogVisible = ref(false);
const modelSaving = ref(false);
const modelForm = ref({ name: '', provider: 'deepseek', baseUrl: '', apiKey: '', contextWindow: 32000 });

function openModelDialog() {
  modelForm.value = { name: '', provider: 'deepseek', baseUrl: '', apiKey: '', contextWindow: 32000 };
  modelDialogVisible.value = true;
}

async function saveModel() {
  const f = modelForm.value;
  if (!f.name.trim()) { ElMessage.warning('请输入模型名称'); return; }
  if (!f.provider.trim()) { ElMessage.warning('请选择供应商'); return; }
  modelSaving.value = true;
  try {
    await api.agentCore.modelCreate({
      name: f.name.trim(),
      provider: f.provider.trim(),
      baseUrl: f.baseUrl.trim(),
      apiKey: f.apiKey.trim(),
      contextWindow: Number(f.contextWindow) || 32000,
    });
    ElMessage.success('模型已添加并自动启用');
    modelDialogVisible.value = false;
    await loadModels();
    const added = availableModels.value.find((m) => m.key === f.name.trim());
    if (added) selectModel(added.key);
  } catch (e: any) {
    ElMessage.error(e?.message || '添加模型失败');
  } finally {
    modelSaving.value = false;
  }
}

async function deleteModel(m: any) {
  if (!m.id) return;
  try {
    await ElMessageBox.confirm(`确定删除自定义模型「${m.name}」吗？`, '删除模型', {
      type: 'warning', confirmButtonText: '删除', cancelButtonText: '取消',
    });
  } catch { return; }
  try {
    await api.agentCore.modelDelete(m.id);
    ElMessage.success('模型已删除');
    if (selectedModel.value === m.key) {
      const rest = availableModels.value.filter((x) => x.key !== m.key);
      if (rest.length) selectModel(rest[0].key);
    }
    await loadModels();
  } catch (e: any) {
    ElMessage.error(e?.message || '删除模型失败');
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
// 工具执行实时日志行（安装/部署等流式输出，tool_log SSE 事件累积）
const toolLogLines = ref<string[]>([]);
const toolLogCollapsed = ref(false);
// 后端实际推送过的状态集合：final 快照时过滤未走过的占位步骤（知识问答不会显示"审批/执行"等）
const receivedStatuses = ref<Set<string>>(new Set());

interface SubTaskProgress {
  taskId: string;
  label: string;
  status: 'pending' | 'running' | 'completed' | 'failed';
  startTime?: number;
  duration?: number;
  result?: string;
  agentType?: string;
  thinkingSteps?: ThinkStep[];
  evidenceCards?: EvidenceCard[];
  collapsed?: boolean;
}
const subTaskProgress = ref<SubTaskProgress[]>([]);
const isMultiAgent = ref(false);
interface ClarifyQuestion {
  taskId: string;
  label: string;
  question: string;
}
const clarifyPending = ref<null | {
  runId: number;
  questions: ClarifyQuestion[];
  answers: Record<string, string>;
  submitting: boolean;
}>(null);

const agentStatus = reactive({
  perception: 'idle',
  decision: 'ready',
  memory: 'learning',
  health: 'healthy',
  lastInspection: null,
  anomalyCount: 0,
});

const recentAnomalies = ref<any[]>([]);
const showAnomaliesDialog = ref(false);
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
    executing: '执行中',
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
  // 每次新请求按当前模式重置多智能体状态，避免从多智能体切回其他模式后残留旧交互面板
  isMultiAgent.value = agentMode.value === 'multi';
  subTaskProgress.value = [];
  if (agentMode.value === 'multi') {
    // 多智能体模式：不展示常规思维链，使用并行执行面板（subtask_start 到达后填充）
    thinkingSteps.value = [];
  } else if (agentMode.value === 'smart') {
    // 智能模式：先展示管线步骤（让用户看到准备进度），R*步骤到达时动态替换为 ReAct
    thinkingSteps.value = Object.entries(statusStepMap).map(([k, v]) => ({
      key: k,
      label: v,
      status: "pending" as const,
    }));
  } else {
    thinkingSteps.value = Object.entries(statusStepMap).map(([k, v]) => ({
      key: k,
      label: v,
      status: "pending" as const,
    }));
  }
  elapsedTime.value = 0;
  evidenceCards.value = [];
  receivedStatuses.value = new Set();
  toolLogLines.value = [];
  toolLogCollapsed.value = false;
  thinkingCollapsed.value = false;
  startTimer();
}
/** 智能模式回放：取指定步骤对应的内容卡片（按 key 交错展示） */
function cardsForStep(cards: any[] | undefined, key: string | undefined): any[] {
  if (!Array.isArray(cards) || !key) return [];
  return cards.filter((c) => c && c.step === key);
}

/** 无对应步骤的兜底卡片 */
function orphanCards(t: any): any[] {
  if (!t || !Array.isArray(t.cards)) return [];
  const keys = new Set((t.steps || []).map((s: any) => s.key));
  return t.cards.filter((c: any) => !c || !c.step || !keys.has(c.step));
}

function cardBadge(type: string | undefined): string {
  if (type === "tool_exec") return "执行";
  if (type === "tot") return "ToT";
  if (type === "safety") return "审查";
  if (type === "input_check") return "输入";
  return "信息";
}

function updateThinkingStep(statusKey: string, detail?: string) {
  // 智能模式：ReAct 动态步骤 (R1_REASON, R1_ACT, ...)
  if (agentMode.value === 'smart' && statusKey.startsWith('R')) {
    // 首次 ReAct 步骤到达：清除管线步骤，切换到 ReAct 展示
    const firstReActStep = !thinkingSteps.value.some(s => s.key.startsWith('R'));
    if (firstReActStep) {
      thinkingSteps.value = [];
      evidenceCards.value = [];
      toolLogLines.value = [];
    }
    const existing = thinkingSteps.value.find(s => s.key === statusKey);
    if (!existing) {
      const parts = statusKey.split('_');
      const round = parts[0].substring(1); // "R1" → "1"
      const phase = parts[1]; // "REASON", "ACT", "OBSERVE", "DECIDE"
      const phaseLabel: Record<string, string> = { REASON: '推理', ACT: '行动', OBSERVE: '观察', DECIDE: '决策' };
      thinkingSteps.value.push({ key: statusKey, label: `第${round}轮 ${phaseLabel[phase] || phase}`, status: 'active', detail });
    } else {
      existing.status = 'active';
      if (detail) existing.detail = detail;
    }
    // 将之前的步骤标记为完成
    for (const s of thinkingSteps.value) {
      if (s.key !== statusKey && s.status === 'active') s.status = 'done';
    }
    return;
  }
  // 普通模式：固定步骤映射
  const idx = thinkingSteps.value.findIndex((s) => s.key === statusKey);
  if (idx === -1) return;
  for (let i = 0; i < idx; i++) thinkingSteps.value[i].status = "done";
  thinkingSteps.value[idx].status = "active";
  if (detail) thinkingSteps.value[idx].detail = detail;
}

/** 多智能体子任务 ReAct 步骤（与智能模式同一套状态模型，按 taskId 路由） */
function applySubTaskStep(tasks: SubTaskProgress[], taskId: string, statusKey: string) {
  const task = tasks.find((t) => t.taskId === taskId);
  if (!task) return;
  if (!task.thinkingSteps) task.thinkingSteps = [];
  if (statusKey.startsWith("R")) {
    const existing = task.thinkingSteps.find((s) => s.key === statusKey);
    if (!existing) {
      const parts = statusKey.split("_");
      const round = parts[0].substring(1);
      const phase = parts[1];
      const phaseLabel: Record<string, string> = {
        REASON: "推理",
        ACT: "行动",
        OBSERVE: "观察",
        DECIDE: "决策",
      };
      task.thinkingSteps.push({
        key: statusKey,
        label: `第${round}轮 ${phaseLabel[phase] || phase}`,
        status: "active" as const,
      });
    } else {
      existing.status = "active";
    }
    for (const s of task.thinkingSteps) {
      if (s.key !== statusKey && s.status === "active") s.status = "done";
    }
  }
}
function updateSubTaskStep(taskId: string, statusKey: string) {
  applySubTaskStep(subTaskProgress.value, taskId, statusKey);
}

/** 子任务证据徽标 */
function subEvBadge(ev: EvidenceCard): string {
  const step = ev.step || "";
  if (step.endsWith("_REASON")) return "推理";
  if (step.endsWith("_ACT")) return "执行";
  if (step.endsWith("_OBSERVE")) return "观察";
  if (step.endsWith("_DECIDE")) return "决策";
  return ev.type === "react" ? "ReAct" : "信息";
}

const allCollapsed = computed(
  () => subTaskProgress.value.length > 0 && subTaskProgress.value.every((t) => t.collapsed),
);
function toggleAllCollapsed() {
  const target = !allCollapsed.value;
  subTaskProgress.value.forEach((t) => (t.collapsed = target));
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
let statusTimer: any = null;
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
    cpuInstance.setOption(getChartOption("CPU", "#1677ff", cpuHistory, 100));
  }
  if (memChart.value) {
    memInstance = echarts.init(memChart.value);
    memInstance.setOption(getChartOption("内存", "#39c6e8", memHistory, 100));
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
      getChartOption("CPU", "#1677ff", cpuHistory, 100),
      true,
    );
  if (memInstance)
    memInstance.setOption(
      getChartOption("内存", "#39c6e8", memHistory, 100),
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

/** 所有分支已结束但最终报告未生成：正在 LLM 汇总阶段 */
const synthesizing = computed(() =>
  loading.value && isMultiAgent.value && subTaskProgress.value.length > 0 &&
  subTaskProgress.value.every(t => t.status === 'completed' || t.status === 'failed')
);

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
    await switchSession(conversations.value[0]);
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
  const hit = availableModels.value.find((m) => m.key === cmd);
  selectedModelName.value = hit?.name || cmd;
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
      await api.createSession({ sessionId: conv.session, title: conv.title });
    } catch { /* 本地已更新 */ }
  }
  showRenameDialog.value = false;
  ElMessage.success('会话已重命名');
}

/* 沙箱状态 */
const sandboxStatus = ref<{
  status: string; containers: number; memory: string;
  mode: string; dockerAvailable: boolean; timeout: number;
} | null>(null);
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
    ElMessage.error("会话创建失败");
  }
}

async function switchSession(c: Conversation) {
  // 保存当前会话的运行时状态（如果正在生成中）
  if (generatingSessionId.value && generatingSessionId.value !== c.session) {
    _sessionRuntimeState.set(generatingSessionId.value, {
      messages: [...messages.value],
      thinkingSteps: thinkingSteps.value.map(s => ({ ...s })),
      evidenceCards: [...evidenceCards.value],
      toolLogLines: [...toolLogLines.value],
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
  // 无运行时缓存的会话，清理残留的执行状态
  const runtime = _sessionRuntimeState.get(c.session);
  if (!runtime) {
    const runningStatuses = ['EXECUTING','PLANNING','SAFETY_CHECKING','CREATED','INPUT_CHECKING','COLLECTING_CONTEXT','VERIFYING','WAITING_APPROVAL','进行中','RUNNING'];
    if (runningStatuses.includes(c.status || '')) c.status = '';
  }
  activeStatus.value = c.status;
  activeCreatedAt.value = c.createdAt || "";
  activeRunId.value = c.runId || null;
  if (runtime && generatingSessionId.value === c.session) {
    // 恢复到生成中的状态
    messages.value = runtime.messages;
    thinkingSteps.value = runtime.thinkingSteps;
    evidenceCards.value = runtime.evidenceCards;
    toolLogLines.value = runtime.toolLogLines || [];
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
  toolLogLines.value = [];
  subTaskProgress.value = [];
  isMultiAgent.value = false;
  stopLocalTimer();
  elapsedTime.value = 0;
  loading.value = false;
  sending.value = false;
  
  const sid = c.session;
  if (Number(sid) > 0) {
    try {
      const r: any = await api.messages(sid);
      const raw = r?.data || r;
      if (Array.isArray(raw) && raw.length > 0) {
        messages.value = raw.map((m: any) => ({
          role: m.role === "ASSISTANT" ? "AGENT" : m.role || "AGENT",
          content: m.content || m.text || "",
          time: formatLocalTime(m.created_at || m.time || ""),
          mode: m.mode || undefined,
          thinking: m.thinking || undefined,
          // 多智能体并行树快照（历史回放，默认折叠）
          subTasks: Array.isArray(m.subTasks)
            ? m.subTasks.map((t: any) => ({
                ...t,
                thinkingSteps: t.thinkingSteps || [],
                evidenceCards: t.evidenceCards || [],
                collapsed: true,
              }))
            : undefined,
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
    const sid = c.session;
    if (Number(sid) > 0) await api.deleteSession(sid);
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
  _sessionRuntimeState.delete(c.session);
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
  // 立即更新决策状态为"执行中"
  agentStatus.decision = 'executing';
  initThinkingSteps();
  const userMsg: Message = {
    role: "USER",
    content: text,
    time: formatTime(new Date()),
    mode: agentMode.value,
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
      sessionId: activeSession.value,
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
      markSendFailed("消息发送失败，请检查后端服务");
    }
  } catch {
    markSendFailed("消息发送失败，请检查后端服务");
  } finally {
    sending.value = false;
  }
}

function markSendFailed(tip: string) {
  loading.value = false;
  sending.value = false;
  activeStatus.value = "发送失败";
  agentStatus.decision = "ready";
  markFailed("EXECUTING");
  const last = messages.value[messages.value.length - 1];
  if (last) last.status = "error";
  const conv = conversations.value.find(
    (c) => c.session === activeSession.value,
  );
  if (conv) conv.status = "发送失败";
  closeSSE();
  ElMessage.error(tip);
}

/* ─── SSE 无活动看门狗：后端挂起时主动失败，避免页面永久"正在生成中" ─── */
function bumpSseActivity() {
  sseLastActivity = Date.now();
}
function startSseWatchdog() {
  stopSseWatchdog();
  bumpSseActivity();
  sseWatchdog = setInterval(() => {
    // 审批等待期间后端不发事件，不判定超时（审批超时由后端 1800s 兜底）
    if (activeStatus.value === "WAITING_APPROVAL") return;
    if (Date.now() - sseLastActivity > SSE_NO_ACTIVITY_TIMEOUT) {
      if (generatingSessionId.value === activeSession.value) {
        markSendFailed("智能体回复超时，请重试");
      } else {
        // 后台会话超时：仅更新侧边栏状态后断开
        const sid = generatingSessionId.value;
        if (sid) {
          const conv = conversations.value.find((c) => c.session === sid);
          if (conv) conv.status = "失败";
        }
        closeSSE();
      }
    }
  }, 15000);
}
function stopSseWatchdog() {
  if (sseWatchdog) {
    clearInterval(sseWatchdog);
    sseWatchdog = null;
  }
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
    bumpSseActivity();
    startSseWatchdog();
    eventSource.addEventListener("status", (e: MessageEvent) => {
      bumpSseActivity();
      try {
        const d = JSON.parse(e.data);
        // 多智能体子任务 ReAct 步骤（带 taskId），按分支路由，不影响全局状态
        if (d.taskId) {
          if (generatingSessionId.value === activeSession.value) {
            updateSubTaskStep(d.taskId, d.status);
          }
          syncToRuntime(rt => applySubTaskStep(rt.subTaskProgress, d.taskId, d.status));
          return;
        }
        const isActive = generatingSessionId.value === activeSession.value;
        // 记录后端真实走过的状态（供 final 快照过滤未执行的占位步骤）
        if (d.status) receivedStatuses.value.add(d.status);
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
          agentStatus.decision = 'ready';
          if (generatingSessionId.value === activeSession.value) {
            markFailed(d.status);
            loading.value = false;
            sending.value = false;
          } else {
            // 后台会话失败：标记运行时步骤
            const sid = generatingSessionId.value;
            if (sid) {
              const rt: SessionRuntimeState | undefined = _sessionRuntimeState.get(sid);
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
          agentStatus.decision = 'ready';
          if (isActive) markAllDone();
          else {
            const sid = generatingSessionId.value;
            if (sid) {
              const rt: SessionRuntimeState | undefined = _sessionRuntimeState.get(sid);
              if (rt) rt.thinkingSteps.forEach(s => { if (s.status !== "failed") s.status = "done"; });
            }
          }
        }
      } catch (_e) {
        /* ignore parse errors */
      }
    });
    eventSource.addEventListener("chunk", (e: MessageEvent) => {
      bumpSseActivity();
      try {
        const d = JSON.parse(e.data);
        const text = d.text || "";
        if (text && text !== "null") {
          if (d.taskId) {
            // 子任务回答流式写入对应分支
            if (generatingSessionId.value === activeSession.value) {
              const task = subTaskProgress.value.find(t => t.taskId === d.taskId);
              if (task) task.result = (task.result || "") + text;
            }
            syncToRuntime(rt => {
              const rtTask = rt.subTaskProgress.find(t => t.taskId === d.taskId);
              if (rtTask) rtTask.result = (rtTask.result || "") + text;
            });
          } else {
            if (generatingSessionId.value === activeSession.value) {
              streamingContent.value += text;
            }
            syncToRuntime(rt => { rt.streamingContent += text; });
          }
        }
        scrollToBottom();
      } catch (_e) {
        /* ignore */
      }
    });
    eventSource.addEventListener("evidence", (e: MessageEvent) => {
      bumpSseActivity();
      try {
        const d = JSON.parse(e.data);
        const card: EvidenceCard = {
          step: d.step,
          type: d.type,
          summary: d.summary,
          detail: d.detail,
          time: formatTime(new Date()),
        };
        if (d.taskId) {
          // 子任务 ReAct 证据，按分支归档
          if (generatingSessionId.value === activeSession.value) {
            const task = subTaskProgress.value.find(t => t.taskId === d.taskId);
            if (task) {
              if (!task.evidenceCards) task.evidenceCards = [];
              task.evidenceCards.push(card);
            }
          }
          syncToRuntime(rt => {
            const rtTask = rt.subTaskProgress.find(t => t.taskId === d.taskId);
            if (rtTask) {
              if (!rtTask.evidenceCards) rtTask.evidenceCards = [];
              rtTask.evidenceCards.push({ ...card });
            }
          });
        } else {
          if (generatingSessionId.value === activeSession.value) {
            evidenceCards.value.push(card);
          }
          syncToRuntime(rt => { rt.evidenceCards.push({ ...card }); });
        }
        scrollToBottom();
      } catch (_e) {
        /* ignore */
      }
    });
    eventSource.addEventListener("tool_log", (e: MessageEvent) => {
      bumpSseActivity();
      try {
        const d = JSON.parse(e.data);
        const text = d?.text ?? "";
        if (!text) return;
        if (generatingSessionId.value === activeSession.value) {
          toolLogLines.value.push(text);
          // 上限保护，避免长任务日志无限膨胀
          if (toolLogLines.value.length > 2000) toolLogLines.value.splice(0, toolLogLines.value.length - 2000);
        }
        syncToRuntime(rt => {
          rt.toolLogLines.push(text);
          if (rt.toolLogLines.length > 2000) rt.toolLogLines.splice(0, rt.toolLogLines.length - 2000);
        });
        scrollToBottom();
      } catch (_e) {
        /* ignore */
      }
    });
    eventSource.addEventListener("subtask_start", (e: MessageEvent) => {
      bumpSseActivity();
      try {
        const d = JSON.parse(e.data);
        const task: SubTaskProgress = {
          taskId: d.taskId,
          label: d.label,
          status: 'running' as const,
          startTime: Date.now(),
          agentType: d.agentType,
          thinkingSteps: [],
          evidenceCards: [],
          collapsed: false,
        };
        // taskId 已存在（如澄清后重新执行）则重置该分支，避免重复添加
        const upsert = (list: SubTaskProgress[]) => {
          const idx = list.findIndex(t => t.taskId === d.taskId);
          if (idx >= 0) list[idx] = task;
          else list.push(task);
        };
        if (generatingSessionId.value === activeSession.value) {
          isMultiAgent.value = true;
          upsert(subTaskProgress.value);
        }
        syncToRuntime(rt => { rt.isMultiAgent = true; upsert(rt.subTaskProgress); });
        scrollToBottom();
      } catch (_e) {
        /* ignore */
      }
    });
    eventSource.addEventListener("subtask_complete", (e: MessageEvent) => {
      bumpSseActivity();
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
    eventSource.addEventListener("clarify", (e: MessageEvent) => {
      try {
        const d = JSON.parse(e.data);
        if (generatingSessionId.value === activeSession.value) {
          clarifyPending.value = {
            runId: d.runId,
            questions: (d.questions || []).map((q: any) => ({
              taskId: q.taskId,
              label: q.label,
              question: q.question,
            })),
            answers: {},
            submitting: false,
          };
        }
        scrollToBottom();
      } catch (_e) {
        /* ignore */
      }
    });
    eventSource.addEventListener("clarify_request", (e: MessageEvent) => {
      bumpSseActivity();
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
    eventSource.addEventListener("whitelist_request", (e: MessageEvent) => {
      bumpSseActivity();
      try {
        const d = JSON.parse(e.data);
        const tool = d.tool || '未知工具';
        ElMessageBox.confirm(
          `工具「${tool}」不在宿主机执行代理白名单中，是否将其加入白名单并自动重试？`,
          '工具白名单确认',
          {
            confirmButtonText: '添加到白名单',
            cancelButtonText: '拒绝',
            type: 'warning',
          }
        ).then(() => {
          api.whitelistDecision(d.runId, { allow: true });
        }).catch(() => {
          api.whitelistDecision(d.runId, { allow: false });
        });
      } catch (_e) {
        /* ignore */
      }
    });
    eventSource.addEventListener("approval", (e: MessageEvent) => {
      try {
        const d = JSON.parse(e.data);
        if (generatingSessionId.value === activeSession.value) {
          const steps: any[] = d.steps || [];
          const lines = steps
            .map((s: any, i: number) => {
              const tool = s.tool || '?';
              const a = s.args || {};
              const mode = a.mode ? `[${a.mode}]` : '';
              const path = a.path ? ` ${a.path}` : '';
              return `${i + 1}. ${tool}${mode}${path}`;
            })
            .join('\n');
          activeApproval.value = {
            id: d.approvalId,
            title: "高危运维动作审批",
            plan: lines || "需要审批确认后方可执行变更操作",
            status: "PENDING",
          };
          activeStatus.value = "WAITING_APPROVAL";
        }
      } catch (_e) {
        /* ignore */
      }
    });
    eventSource.addEventListener("final", (e: MessageEvent) => {
      bumpSseActivity();
      try {
        const d = JSON.parse(e.data);
        const sid = generatingSessionId.value;
        const isActive = sid === activeSession.value;
        
        if (isActive) {
          activeStatus.value = d.status;
          markAllDone();
        } else if (sid) {
          // 后台会话完成：标记运行时步骤为完成
          const rt: SessionRuntimeState | undefined = _sessionRuntimeState.get(sid);
          if (rt) {
            rt.thinkingSteps.forEach(s => { if (s.status !== "failed") s.status = "done"; });
          }
        }
        
        // 将思维链数据绑定到最后一条 agent 消息
        const msg: Message = {
          role: "AGENT",
          content: d.answer || "执行完成",
          time: formatTime(new Date()),
          mode: d.mode || 'smart',
          thinking: {
            // 只保留真实走过的步骤（R* ReAct 动态步骤 / 后端推送过的状态 / 有证据卡片的步骤），
            // 避免知识问答等 0 工具场景误显示"等待审批/执行工具"等占位步骤
            steps: thinkingSteps.value
              .filter((s) => s.key.startsWith("R") || receivedStatuses.value.has(s.key) || evidenceCards.value.some((c) => c.step === s.key))
              .map((s) => ({ ...s })),
            cards: evidenceCards.value.map((c) => ({ ...c })),
            elapsedTime: elapsedTime.value,
          },
          _thinkCollapsed: true,
          citations: (d.citations || []).map((c: any) => ({
            index: c.index, chunkId: c.chunkId, docTitle: c.docTitle,
            kbId: c.kbId, section: c.section, score: c.score, snippet: c.snippet,
          })),
          subTasks: isMultiAgent.value && subTaskProgress.value.length
            ? subTaskProgress.value.map((t) => ({ ...t, collapsed: true }))
            : undefined,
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
          toolLogLines.value = [];
          // 面板数据已快照进消息，收起独立面板，避免与报告位置错乱
          isMultiAgent.value = false;
          subTaskProgress.value = [];
        } else if (sid) {
          // 后台会话完成：保存到运行时状态，供切回时恢复
          const rt: SessionRuntimeState | undefined = _sessionRuntimeState.get(sid);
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
        _sessionRuntimeState.delete(activeSession.value);
        if (sid) _sessionRuntimeState.delete(sid);
        closeSSE();
        scrollToBottom();
      } catch (_e) {
        /* ignore */
      }
    });
    eventSource.onerror = () => {
      if (generatingSessionId.value === activeSession.value) {
        markSendFailed("连接中断，请重试");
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
    markSendFailed("连接中断，请重试");
  }
}

function closeSSE() {
  stopSseWatchdog();
  if (eventSource) {
    eventSource.close();
    eventSource = null;
  }
  stopTimer();
  streamingContent.value = "";
  if (generatingSessionId.value) {
    _sessionRuntimeState.delete(generatingSessionId.value);
    generatingSessionId.value = null;
  }
}

/** 提交多智能体澄清表单，唤醒后端挂起的子任务 */
async function submitClarify() {
  const p = clarifyPending.value;
  if (!p || p.submitting) return;
  p.submitting = true;
  try {
    await api.clarify(p.runId, p.answers);
    clarifyPending.value = null;
    ElMessage.success("已提交，子任务继续执行中...");
  } catch (_e) {
    ElMessage.error("提交失败，请重试");
  } finally {
    if (clarifyPending.value) clarifyPending.value.submitting = false;
  }
}

/** 暂停运行：保留已生成内容，切断前后端 SSE 并停止后端执行 */
async function pauseRun() {
  if (!activeRunId.value) return;
  const wasStreaming = !!streamingContent.value.trim();
  // 保留已生成的部分回复，避免丢失
  if (wasStreaming) {
    messages.value.push({
      role: "AGENT",
      content: streamingContent.value,
      time: formatTime(new Date()),
    });
  }
  // 通知后端停止 run 执行（中断线程，防止后台空转）
  try {
    await api.cancel(activeRunId.value);
  } catch {
    /* 后端不可达时仍在前端断开 */
  }
  // 切断 SSE 连接，停止接收流式事件
  closeSSE();
  loading.value = false;
  sending.value = false;
  activeStatus.value = "已暂停";
  const conv = conversations.value.find((c) => c.session === activeSession.value);
  if (conv) conv.status = "已暂停";
  ElMessage.info(wasStreaming ? "已暂停，保留已生成的内容" : "已暂停生成");
}

async function retryRun() {
  if (!activeRunId.value) return;
  loading.value = true;
  generatingSessionId.value = activeSession.value;
  // 回到该回复原本的模式：重新生成时展示对应模式的交互（思考链 / 多智能体面板 / 普通管线）
  const lastAi = [...messages.value].reverse().find((m) => m.role !== "USER");
  if (lastAi?.mode) agentMode.value = lastAi.mode;
  initThinkingSteps();
  try {
    const r: any = await api.retry(activeRunId.value);
    const data = r?.data || r;
    if (data?.runId) {
      activeRunId.value = data.runId;
      ElMessage.info("正在重新生成...");
      connectSSE(data.runId);
    } else {
      // 后端未返回新 runId：用原 runId 重连
      ElMessage.info("正在重新生成...");
      connectSSE(activeRunId.value);
    }
  } catch {
    loading.value = false;
    ElMessage.error("重新生成失败");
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
  subTaskProgress.value = [];
  isMultiAgent.value = false;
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
    const r: any = await api.agentCore.agentStatus();
    if (r?.data) {
      agentStatus.perception = r.data.perception || 'idle';
      agentStatus.decision = r.data.decision || 'ready';
      agentStatus.memory = r.data.memory || 'learning';
      agentStatus.health = r.data.health || 'healthy';
      agentStatus.anomalyCount = r.data.anomalyCount || 0;
      agentStatus.lastInspection = r.data.lastInspection || null;
    }
  } catch { /* agent-status 接口不可用时保持旧值 */ }
  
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
      recentAnomalies.value = data.anomalies;
    }
  } catch { /* ignore */ }
}

async function toggleProactiveMode(enabled: boolean) {
  try {
    await api.agentCore.setProactiveMode(enabled);
    proactiveMode.value = enabled;
    lastActiveCheck.value = Date.now();
    // 立即刷新感知状态
    refreshAgentStatus();
    ElMessage.success(enabled ? '已开启主动监测' : '已关闭主动监测');
  } catch (e) {
    ElMessage.error('操作失败');
    proactiveMode.value = !enabled;
  }
}

const insightsLoading = ref(false);
async function loadInsights() {
  if (insightsLoading.value) return;
  insightsLoading.value = true;
  try {
    // 使用专门的学习洞察接口（返回完整 insights 列表），失败时保留原有数据
    const r: any = await api.agentCore.memoryStats();
    const list: any[] = r?.data?.insights;
    if (Array.isArray(list) && list.length) {
      learningInsights.value = list.map((it: any) => ({
        id: it.id,
        type: it.type,
        description: it.description,
        confidence: it.confidence,
      }));
    }
  } catch {
    /* keep previous insights */
  } finally {
    insightsLoading.value = false;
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

// ===== 用户真实头像 =====
const auth = useAuth();
const myAvatarUrl = ref('');
async function loadMyAvatar() {
  const uid = auth.user?.id;
  if (!uid) return;
  try {
    const blob: any = await api.avatarBlob(uid);
    if (blob && blob.size) {
      if (myAvatarUrl.value) URL.revokeObjectURL(myAvatarUrl.value);
      myAvatarUrl.value = URL.createObjectURL(blob);
    }
  } catch {
    /* 保留字母/图标头像 */
  }
}

// ===== AI 回复操作条 =====
function isLastAiMessage(m: any, i: number) {
  return m.role !== 'USER' && i === messages.value.length - 1;
}

async function copyMessage(m: any) {
  const text = m.content || '';
  try {
    // 优先使用 Clipboard API（需要安全上下文 HTTPS/localhost）
    if (navigator.clipboard && window.isSecureContext) {
      await navigator.clipboard.writeText(text);
      ElMessage.success('已复制回复内容');
      return;
    }
    throw new Error('no-secure-context');
  } catch {
    // 回退：临时 textarea + execCommand（兼容 HTTP 环境）
    try {
      const ta = document.createElement('textarea');
      ta.value = text;
      ta.style.position = 'fixed';
      ta.style.opacity = '0';
      ta.style.pointerEvents = 'none';
      document.body.appendChild(ta);
      ta.select();
      const ok = document.execCommand('copy');
      document.body.removeChild(ta);
      if (ok) {
        ElMessage.success('已复制回复内容');
      } else {
        ElMessage.error('复制失败，请手动选择文本');
      }
    } catch {
      ElMessage.error('复制失败，请手动选择文本');
    }
  }
}

function downloadMessageMd(m: any) {
  const blob = new Blob([m.content || ''], { type: 'text/markdown;charset=utf-8' });
  const url = URL.createObjectURL(blob);
  const a = document.createElement('a');
  a.href = url;
  a.download = `AegisOS-回复-${Date.now()}.md`;
  a.click();
  URL.revokeObjectURL(url);
  ElMessage.success('已导出 Markdown');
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

let mounted = true;
onMounted(() => {
  loadMyAvatar();
  loadModels();
  loadSboxStatus();
  loadInitialData().then(() => {
    sidebarLoading.value = false;
    mainLoading.value = false;
    rightLoading.value = false;

    // 清理数据库中残留的执行状态（无运行时缓存的会话不应显示为"执行中"）
    const runningStatuses = ['EXECUTING','PLANNING','SAFETY_CHECKING','CREATED','INPUT_CHECKING','COLLECTING_CONTEXT','VERIFYING','WAITING_APPROVAL','进行中','RUNNING'];
    conversations.value.forEach(c => {
      if (!_sessionRuntimeState.has(c.session) && runningStatuses.includes(c.status || '')) {
        c.status = '';
      }
    });
    // 同步修正当前选中会话的 activeStatus
    if (activeSession.value) {
      const conv = conversations.value.find(c => c.session === activeSession.value);
      if (conv) activeStatus.value = conv.status || '';
    }

    // 页面切换回来后恢复正在执行的任务状态（仅从缓存恢复，不信任数据库中的旧状态）
    const activeConv = conversations.value.find(c => c.session === activeSession.value);
    const rt = _sessionRuntimeState.get(activeSession.value);
    if (rt && activeConv) {
      agentStatus.decision = 'executing';
      generatingSessionId.value = activeSession.value;
      loading.value = true;
      messages.value = rt.messages;
      thinkingSteps.value = rt.thinkingSteps;
      evidenceCards.value = rt.evidenceCards;
      toolLogLines.value = rt.toolLogLines || [];
      streamingContent.value = rt.streamingContent;
      isMultiAgent.value = rt.isMultiAgent;
      subTaskProgress.value = rt.subTaskProgress;
      elapsedTime.value = rt.elapsedTime;
      _sessionRuntimeState.delete(activeSession.value); // 恢复后清理
      if (activeConv.runId) {
        activeRunId.value = activeConv.runId;
        connectSSE(activeConv.runId);
      }
    }
    nextTick(() => {
      initCharts();
      initTrendData();
    });
    metricsTimer = setInterval(fetchAndUpdateCharts, 5000);
  }).catch(() => {
    if (!mounted) return;
    sidebarLoading.value = false;
    mainLoading.value = false;
    rightLoading.value = false;
  });
  async function pollStatus() {
    await refreshAgentStatus();
    await loadAnomalies();
    await loadInsights();
  }
  pollStatus();
  statusTimer = setInterval(pollStatus, 10000);
  window.addEventListener("resize", resizeCharts);
});
onBeforeUnmount(() => {
  mounted = false;
  // 路由离开前保存正在生成中的会话状态
  if (generatingSessionId.value) {
    _sessionRuntimeState.set(generatingSessionId.value, {
      messages: [...messages.value],
      thinkingSteps: thinkingSteps.value.map(s => ({ ...s })),
      evidenceCards: [...evidenceCards.value],
      toolLogLines: [...toolLogLines.value],
      streamingContent: streamingContent.value,
      isMultiAgent: isMultiAgent.value,
      subTaskProgress: subTaskProgress.value.map(t => ({ ...t })),
      runId: activeRunId.value || 0,
      elapsedTime: elapsedTime.value,
      elapsedTimerRef: null, // 定时器不能跨组件传递
    });
  }
  closeSSE();
  stopTimer();
  if (metricsTimer) clearInterval(metricsTimer);
  if (statusTimer) clearInterval(statusTimer);
  if (cpuInstance) { cpuInstance.dispose(); cpuInstance = null; }
  if (memInstance) { memInstance.dispose(); memInstance = null; }
  if (diskInstance) { diskInstance.dispose(); diskInstance = null; }
  window.removeEventListener("resize", resizeCharts);
});
</script>

<style scoped lang="scss" src="./ChatWorkspace.scss">
</style>
