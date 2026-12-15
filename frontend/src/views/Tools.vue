<template>
  <div class="tools-page">
    <el-card class="tabs-card">
      <div class="tabs-line">
        <div class="tab-link active">工具管理</div>
        <RouterLink class="tab-link" to="/policies">策略管理</RouterLink>
        <div class="toolbar" style="margin-left:auto">
          <el-button @click="refreshTools" :loading="loading"><el-icon><Refresh /></el-icon>刷新</el-button>
          <input type="file" ref="fileInputRef" accept=".json" style="display:none" @change="handleBatchImport"/>
          <el-button @click="triggerBatchImport"><el-icon><Upload /></el-icon>批量导入</el-button>
          <el-button type="primary" @click="openRegisterDialog"><el-icon><Plus /></el-icon>注册新工具</el-button>
        </div>
      </div>
    </el-card>

    <div class="tools-layout">
      <main>
        <div class="kpi-grid" v-loading="kpiLoading">
          <el-card class="kpi-card">
            <div class="kpi-top"><el-icon class="kpi-icon-inline"><Tools /></el-icon><span class="kpi-title">工具总数</span></div>
            <div class="kpi-num">{{ toolKpiStats.total }}</div>
            <div class="kpi-sub">较昨日 {{ toolKpiStats.totalTrend || '-' }}</div>
          </el-card>
          <el-card class="kpi-card">
            <div class="kpi-top"><el-icon class="kpi-icon-inline"><CircleCheck /></el-icon><span class="kpi-title">已启用</span></div>
            <div class="kpi-num">{{ toolKpiStats.enabled }}</div>
            <div class="kpi-sub">启用率 {{ toolKpiStats.enabledRate }}%</div>
          </el-card>
          <el-card class="kpi-card">
            <div class="kpi-top"><el-icon class="kpi-icon-inline kpi-red-icon"><Warning /></el-icon><span class="kpi-title">高风险 / 需审批</span></div>
            <div class="kpi-num kpi-red">{{ toolKpiStats.highRisk }}<span style="font-size:14px;color:#8b9ab4;font-weight:400"> / {{ toolKpiStats.needApproval }}</span></div>
            <div class="kpi-sub">需关注风险</div>
          </el-card>
          <el-card class="kpi-card">
            <div class="kpi-top"><el-icon class="kpi-icon-inline" style="color:#1677ff"><Histogram /></el-icon><span class="kpi-title">今日调用</span></div>
            <div class="kpi-num">{{ toolKpiStats.todayCalls }}</div>
            <div class="kpi-sub">较昨日 {{ toolKpiStats.callTrend || '-' }}</div>
          </el-card>
          <el-card class="kpi-card">
            <div class="kpi-top"><el-icon class="kpi-icon-inline kpi-red-icon"><CloseBold /></el-icon><span class="kpi-title">今日拦截</span></div>
            <div class="kpi-num kpi-red">{{ toolKpiStats.todayBlocks }}</div>
            <div class="kpi-sub">较昨日 {{ toolKpiStats.blockTrend || '-' }}</div>
          </el-card>
        </div>

        <el-card class="mt16" v-loading="loading">
          <template #header>
            <div class="card-header">
              <span>工具列表 <span class="muted small">共 {{ filteredTools.length }} 条</span></span>
              <div class="toolbar">
                <el-select v-model="catFilter" style="width:150px" size="small" clearable placeholder="全部分类">
                  <el-option v-for="c in categories" :key="c" :label="c" :value="c"/>
                </el-select>
                <el-select v-model="tRiskFilter" style="width:160px" size="small" clearable placeholder="全部风险等级">
                  <el-option label="低" value="低"/><el-option label="中" value="中"/><el-option label="高" value="高"/>
                </el-select>
                <el-select v-model="tStatusFilter" style="width:150px" size="small" clearable placeholder="全部状态">
                  <el-option label="启用" value="启用"/><el-option label="禁用" value="禁用"/>
                </el-select>
                <el-input v-model="tSearch" placeholder="搜索工具名称 / 描述 / 标签" style="flex:1" size="small" clearable/>
                <el-button size="small" @click="resetToolFilters"><el-icon><Filter /></el-icon>重置</el-button>
              </div>
            </div>
          </template>
          <el-table :data="pagedTools" height="420" @row-click="selectTool">
            <el-table-column prop="name" label="工具名称" min-width="150"/>
            <el-table-column prop="title" label="描述" min-width="220"/>
            <el-table-column prop="category" label="分类" width="110"/>
            <el-table-column label="风险等级" width="100"><template #default="s"><span :class="['status-tag', s.row.risk==='高'?'tag-red':s.row.risk==='中'?'tag-orange':'tag-green']">{{ s.row.risk }}</span></template></el-table-column>
            <el-table-column label="状态" width="110"><template #default="s"><span :class="['status-tag', s.row.status==='启用'?'tag-green':'tag-gray']" style="display:inline-flex;align-items:center;gap:4px"><el-icon :style="{color: s.row.status==='启用' ? '#20b26b' : '#8b9ab4'}"><CircleCheck v-if="s.row.status==='启用'" /><CircleClose v-else /></el-icon>{{ s.row.status }}</span></template></el-table-column>
            <el-table-column prop="account" label="执行账户" width="110"/>
            <el-table-column prop="approval" label="审批策略" width="110"/>
            <el-table-column prop="calls" label="调用次数" width="100"/>
            <el-table-column prop="updated" label="更新时间" width="150"/>
            <el-table-column label="操作" width="240"><template #default="s"><el-button link type="primary" @click.stop="selectTool(s.row)">详情</el-button><el-button link type="primary" @click.stop="openEditDialog(s.row)">编辑</el-button><el-button link type="primary" @click.stop="toggleTool(s.row)">{{ s.row.status==='启用'?'禁用':'启用' }}</el-button><el-button link type="primary" @click.stop="testDryRun(s.row)">安全测试</el-button><el-button link type="danger" @click.stop="removeTool(s.row)">删除</el-button></template></el-table-column>
          </el-table>
          <div class="toolbar right mt10">
            <span class="muted small">共 {{ filteredTools.length }} 条</span>
            <el-pagination layout="prev, pager, next, jumper, sizes" :total="filteredTools.length" :page-size="tPageSize" v-model:current-page="tPage" :page-sizes="[10,20,50]" @size-change="tPageSize=$event;tPage=1"/>
          </div>
        </el-card>

        <el-card id="tool-detail-card" class="mt16" v-if="selectedTool">
          <template #header>
            <span>工具详情预览（{{ selectedTool.name }}）</span>
          </template>
          <div class="tabs-line">
            <div v-for="dt in detailTabs" :key="dt.key" :class="['tab-link', activeDetailTab===dt.key?'active':'']" @click="activeDetailTab=dt.key">{{ dt.label }}</div>
          </div>
          <div class="actual-command-panel">
            <div class="actual-command-header">
              <span>当前实际执行命令 / 实现</span>
              <span :class="['command-source-tag', `source-${String(selectedTool.command_source || 'unconfigured').toLowerCase()}`]">
                {{ commandSourceLabel(selectedTool.command_source) }}
              </span>
            </div>
            <pre>{{ selectedTool.actual_command }}</pre>
            <div class="actual-command-note">{{ selectedTool.command_note }}</div>
          </div>
          <template v-if="activeDetailTab==='info'">
            <div class="grid-3">
              <div>
                <div class="detail-line"><span class="muted">工具名称</span><b>{{ selectedTool.name }}</b></div>
                <div class="detail-line"><span class="muted">描述</span><b>{{ selectedTool.title }}</b></div>
                <div class="detail-line"><span class="muted">分类</span><b>{{ selectedTool.category }}</b></div>
                <div class="detail-line"><span class="muted">风险等级</span><span :class="['status-tag', selectedTool.risk==='高'?'tag-red':selectedTool.risk==='中'?'tag-orange':'tag-green']">{{ selectedTool.risk }}</span></div>
                <div class="detail-line"><span class="muted">状态</span><span :class="['status-tag', selectedTool.status==='启用'?'tag-green':'tag-gray']">{{ selectedTool.status }}</span></div>
              </div>
              <div>
                <div class="detail-line"><span class="muted">执行账户</span><b>{{ selectedTool.account }}</b></div>
                <div class="detail-line"><span class="muted">超时时间</span><b>{{ selectedTool.timeout || '-' }}</b></div>
                <div class="detail-line"><span class="muted">最大输出大小</span><b>{{ selectedTool.max_output || '-' }}</b></div>
                <div class="detail-line"><span class="muted">执行来源</span><b>{{ commandSourceLabel(selectedTool.command_source) }}</b></div>
                <div class="detail-line"><span class="muted">并行调用</span><b>{{ selectedTool.parallel || '-' }}</b></div>
              </div>
              <div>
                <div class="detail-line"><span class="muted">约束条件</span><b>{{ selectedTool.constraints || '-' }}</b></div>
                <div class="detail-line"><span class="muted">敏感信息脱敏</span><b>{{ selectedTool.masking || '-' }}</b></div>
                <div class="detail-line"><span class="muted">审计级别</span><b>{{ selectedTool.audit_level || '-' }}</b></div>
                <div class="detail-line"><span class="muted">审批要求</span><b>{{ selectedTool.approval || '-' }}</b></div>
              </div>
            </div>
          </template>
          <template v-else-if="activeDetailTab==='schema'">
            <div style="padding:12px 0">
              <div class="grid-2">
                <div>
                  <div class="muted" style="margin-bottom:8px;font-weight:500">输入 Schema</div>
                  <pre style="background:#1a2332;color:#e6e6e6;padding:10px;border-radius:6px;font-size:11px;margin:0;overflow-x:auto">{{ schemaText(selectedTool.input_schema) }}</pre>
                </div>
                <div>
                  <div class="muted" style="margin-bottom:8px;font-weight:500">输出 Schema</div>
                  <pre style="background:#1a2332;color:#e6e6e6;padding:10px;border-radius:6px;font-size:11px;margin:0;overflow-x:auto">{{ schemaText(selectedTool.output_schema) }}</pre>
                </div>
              </div>
            </div>
          </template>
          <template v-else-if="activeDetailTab==='exec'">
            <div class="grid-2">
              <div>
                <div class="detail-line"><span class="muted">超时时间</span><b>{{ selectedTool.timeout || '-' }}</b></div>
                <div class="detail-line"><span class="muted">最大输出</span><b>{{ selectedTool.max_output || '-' }}</b></div>
                <div class="detail-line"><span class="muted">并行调用</span><b>{{ selectedTool.parallel || '-' }}</b></div>
              </div>
              <div>
                <div class="detail-line"><span class="muted">实际执行</span><b>{{ selectedTool.actual_command }}</b></div>
                <div class="detail-line"><span class="muted">执行模式</span><b>{{ selectedTool.mode || '-' }}</b></div>
                <div class="detail-line"><span class="muted">敏感信息脱敏</span><b>{{ selectedTool.masking || '-' }}</b></div>
              </div>
            </div>
          </template>
          <template v-else-if="activeDetailTab==='constraint'">
            <div class="grid-2">
              <div>
                <div class="detail-line"><span class="muted">风险等级</span><b>{{ selectedTool.risk }}</b></div>
                <div class="detail-line"><span class="muted">审批要求</span><b>{{ selectedTool.approval || '-' }}</b></div>
              </div>
              <div>
                <div class="detail-line"><span class="muted">审计级别</span><b>{{ selectedTool.audit_level || '-' }}</b></div>
                <div class="detail-line"><span class="muted">约束条件</span><b>{{ selectedTool.constraints || selectedTool.risk==='高'?'禁止越权、需二次确认':selectedTool.risk==='中'?'限制敏感路径':'无特殊约束' }}</b></div>
              </div>
            </div>
          </template>
          <template v-else-if="activeDetailTab==='sample'">
            <div style="padding:12px 0">
              <div class="muted" style="margin-bottom:8px">调用示例（dry-run）：</div>
              <pre style="background:#1a2332;color:#e6e6e6;padding:12px;border-radius:6px;font-size:12px;overflow-x:auto;margin:0">{{ sampleCode(selectedTool) }}</pre>
            </div>
          </template>
          <template v-else-if="activeDetailTab==='version'">
            <div style="text-align:center;color:#8b9ab4;padding:32px 0">暂无版本历史</div>
          </template>
        </el-card>

        <el-card class="mt16">
          <template #header>
            <div class="card-header">
              <span>路径白名单（动态）<span class="muted small">文件访问类工具只读/写入路径白名单，添加后即时生效并持久化，无需重启服务</span></span>
              <div class="toolbar">
                <el-input v-model="wlPath" placeholder="路径前缀，如 /usr/local/maven3.8/conf" style="width:300px" size="small" clearable @keyup.enter="addWhitelist"/>
                <el-checkbox v-model="wlWrite" style="margin-right:8px">允许写</el-checkbox>
                <el-button type="primary" size="small" @click="addWhitelist" :disabled="!wlPath.trim()"><el-icon><Plus /></el-icon>添加</el-button>
                <el-button size="small" @click="loadWhitelist" :loading="wlLoading"><el-icon><Refresh /></el-icon>刷新</el-button>
              </div>
            </div>
          </template>
          <el-table :data="wlDynamic" size="small" max-height="240" v-loading="wlLoading">
            <el-table-column prop="path" label="路径前缀" min-width="280"/>
            <el-table-column label="只读" width="80"><template #default="s"><el-tag v-if="s.row.read" type="success" size="small">允许</el-tag><el-tag v-else type="info" size="small">否</el-tag></template></el-table-column>
            <el-table-column label="可写" width="80"><template #default="s"><el-tag v-if="s.row.write" type="warning" size="small">允许</el-tag><el-tag v-else type="info" size="small">否</el-tag></template></el-table-column>
            <el-table-column label="操作" width="90"><template #default="s"><el-button link type="danger" size="small" @click="removeWhitelist(s.row.path)">删除</el-button></template></el-table-column>
          </el-table>
          <div class="mt10 muted small" v-if="wlBuiltin.length">
            <div style="margin-bottom:4px;font-weight:500">内置白名单（代码内置，不可删除）：</div>
            <div>只读根：{{ wlBuiltin.join('、') }}</div>
          </div>
          <div class="mt10 muted small" v-if="wlError" style="color:#f45050">{{ wlError }}</div>
        </el-card>
      </main>

      <aside class="side-list">
        <el-card v-loading="loading">
          <template #header>
            <span style="display:inline-flex;align-items:center;gap:6px"><el-icon style="color:#1677ff"><Warning /></el-icon>工具风险等级分布</span>
          </template>
          <div style="display:flex;align-items:center;gap:22px">
            <DonutChart :data="toolRiskData" :centerText="String(toolRows.length)" centerSub="总数" style="width:108px;height:108px;flex-shrink:0"/>
            <div class="legend">
              <div class="legend-row"><span class="dot red"></span><span>高危</span><b>{{ toolStats.highRisk }} ({{ toolStats.highPct }}%)</b></div>
              <div class="legend-row"><span class="dot orange"></span><span>中危</span><b>{{ toolStats.midRisk }} ({{ toolStats.midPct }}%)</b></div>
              <div class="legend-row"><span class="dot green"></span><span>低危</span><b>{{ toolStats.lowRisk }} ({{ toolStats.lowPct }}%)</b></div>
            </div>
          </div>
        </el-card>

        <el-card v-loading="loading">
          <template #header>
            <span style="display:inline-flex;align-items:center;gap:6px"><el-icon style="color:#1677ff"><Grid /></el-icon>工具分类分布</span>
          </template>
          <div ref="catChartRef" style="width:100%;height:240px"></div>
        </el-card>

        <el-card v-loading="kpiLoading">
          <template #header>
            <span style="display:inline-flex;align-items:center;gap:6px"><el-icon style="color:#1677ff"><TrendCharts /></el-icon>工具调用趋势（近7天）</span>
          </template>
          <div ref="trendChartRef" style="width:100%;height:200px"></div>
        </el-card>
      </aside>
    </div>

    <el-dialog v-model="showRegisterDialog" title="注册新工具" width="640px">
      <el-form :model="newTool" label-width="100px">
        <el-form-item label="工具类型">
          <el-radio-group v-model="registerMode">
            <el-radio value="normal">普通工具</el-radio>
            <el-radio value="composite">组合工具（勾选子工具自动生成）</el-radio>
          </el-radio-group>
        </el-form-item>
        <el-form-item label="工具名称"><el-input v-model="newTool.name" :placeholder="registerMode==='composite'?'如 os.composite.system_health':'如 os.log.check'"/></el-form-item>
        <el-form-item label="标题"><el-input v-model="newTool.title"/></el-form-item>

        <template v-if="registerMode==='composite'">
          <el-form-item label="组合子工具">
            <el-select v-model="selectedCompositeTools" multiple filterable style="width:100%" placeholder="从内置工具中勾选要组合的多个运维动作" @change="buildCompositeTemplate">
              <el-option v-for="t in allTools" :key="t.name" :label="t.name + ' - ' + (t.title || '')" :value="t.name"/>
            </el-select>
          </el-form-item>
          <el-form-item label="执行账户">
            <el-select v-model="newTool.account" style="width:100%">
              <el-option label="agent_ro（只读，无需审批）" value="agent_ro"/>
              <el-option label="agent_ops（运维，变更操作需审批）" value="agent_ops"/>
            </el-select>
          </el-form-item>
          <el-form-item label="审批策略">
            <el-select v-model="newTool.approval" style="width:100%">
              <el-option label="无需审批" value="无需审批"/>
              <el-option label="需审批" value="需审批"/>
            </el-select>
          </el-form-item>
          <el-form-item label="自动生成模板">
            <pre style="background:#1a2332;color:#e6e6e6;padding:8px;border-radius:6px;font-size:11px;margin:0;max-height:130px;overflow:auto">{{ compositePreview || '勾选上方工具后自动生成，无需手写' }}</pre>
          </el-form-item>
        </template>

        <template v-else>
          <el-form-item label="分类"><el-select v-model="newTool.category" style="width:100%"><el-option v-for="c in categories" :key="c" :label="c" :value="c"/></el-select></el-form-item>
          <el-form-item label="风险等级"><el-select v-model="newTool.risk" style="width:100%"><el-option label="低" value="低"/><el-option label="中" value="中"/><el-option label="高" value="高"/></el-select></el-form-item>
          <el-form-item label="执行账户">
            <el-select v-model="newTool.account" style="width:100%">
              <el-option label="agent_ro（只读）" value="agent_ro"/>
              <el-option label="agent_ops（运维）" value="agent_ops"/>
              <el-option label="ops_ro（其他只读）" value="ops_ro"/>
            </el-select>
          </el-form-item>
          <el-form-item label="审批策略"><el-select v-model="newTool.approval" style="width:100%"><el-option label="无需审批" value="无需审批"/><el-option label="需审批" value="需审批"/></el-select></el-form-item>
          <el-form-item label="命令模板">
            <div style="display:flex;gap:8px;width:100%">
              <el-input v-model="newTool.template" style="flex:1" placeholder="如: df -h {path} 或 ps aux | grep {name}"/>
              <el-button type="primary" :loading="genCmdLoading" @click="generateCommand" :disabled="!newTool.name"><el-icon v-if="!genCmdLoading"><MagicStick /></el-icon>AI生成</el-button>
            </div>
          </el-form-item>
        </template>
      </el-form>
      <template #footer><el-button @click="showRegisterDialog=false">取消</el-button><el-button type="primary" @click="registerTool" :disabled="registerMode==='composite' && selectedCompositeTools.length===0">注册</el-button></template>
    </el-dialog>

    <!-- 编辑工具对话框 -->
    <el-dialog v-model="showEditDialog" title="编辑工具" width="640px">
      <el-form :model="editForm" label-width="100px">
        <el-form-item label="工具名称"><el-input :model-value="editForm.name" disabled/></el-form-item>
        <el-form-item label="标题"><el-input v-model="editForm.title"/></el-form-item>
        <div class="grid-2" style="padding:0">
          <el-form-item label="分类"><el-select v-model="editForm.category" style="width:100%"><el-option v-for="c in categories" :key="c" :label="c" :value="c"/></el-select></el-form-item>
          <el-form-item label="风险等级"><el-select v-model="editForm.risk" style="width:100%"><el-option label="低" value="低"/><el-option label="中" value="中"/><el-option label="高" value="高"/></el-select></el-form-item>
          <el-form-item label="执行账户"><el-input v-model="editForm.account"/></el-form-item>
          <el-form-item label="审批策略"><el-select v-model="editForm.approval" style="width:100%"><el-option label="无需审批" value="无需审批"/><el-option label="需审批" value="需审批"/></el-select></el-form-item>
          <el-form-item label="执行模式"><el-input v-model="editForm.mode" placeholder="READ_ONLY / CHANGE_SAFE / CHANGE_RISKY"/></el-form-item>
          <el-form-item label="超时时间"><el-input v-model="editForm.timeout" placeholder="如 10s / 30s / 1m"/></el-form-item>
        </div>
        <el-form-item label="命令模板">
          <el-input v-model="editForm.template" type="textarea" :rows="3" placeholder="如: cat {path} 或 df -h {path}；修改后需在智能体重新发起时生效"/>
        </el-form-item>
        <el-form-item label="输入 Schema">
          <el-input v-model="editForm.input_schema" type="textarea" :rows="3" placeholder='JSON，如 {"type":"object","properties":{}}'/>
        </el-form-item>
        <el-form-item label="输出 Schema">
          <el-input v-model="editForm.output_schema" type="textarea" :rows="3" placeholder='JSON，如 {"type":"object","properties":{}}'/>
        </el-form-item>
      </el-form>
      <template #footer><el-button @click="showEditDialog=false">取消</el-button><el-button type="primary" :loading="editSaving" @click="saveTool">保存</el-button></template>
    </el-dialog>

    <!-- 测试结果对话框 -->
    <el-dialog v-model="showTestDialog" title="策略安全测试" width="520px">
      <div v-if="testResult" style="line-height:2">
        <div class="detail-line"><span class="muted">测试工具</span><b>{{ testToolName }}</b></div>
        <div class="detail-line"><span class="muted">判定结果</span>
          <span :class="['status-tag', testResult.decision==='BLOCK'?'tag-red':testResult.decision==='APPROVAL_REQUIRED'?'tag-orange':'tag-green']">
            {{ testResult.decision==='BLOCK'?'已拦截':testResult.decision==='APPROVAL_REQUIRED'?'需审批':'安全通过' }}
          </span>
        </div>
        <div class="detail-line"><span class="muted">风险等级</span><b>{{ testResult.riskLevel || '-' }}</b></div>
        <div class="detail-line"><span class="muted">命中策略</span><b>{{ testResult.matchedPolicies || '无' }}</b></div>
        <div class="detail-line"><span class="muted">原因</span><b>{{ testResult.reason || '-' }}</b></div>
      </div>
      <div v-else style="text-align:center;color:#8b9ab4;padding:20px">暂无测试数据</div>
    </el-dialog>
  </div>
</template>

<script setup lang="ts">
import { ref, computed, onMounted, nextTick, onUnmounted, watch } from 'vue';
import { api } from '../api';
import { ElMessage, ElMessageBox } from 'element-plus';
import { Plus, Refresh, Tools, CircleCheck, CircleClose, Warning, Histogram, CloseBold, Filter, Upload, MagicStick, Grid, TrendCharts } from '@element-plus/icons-vue';
import DonutChart from '../components/DonutChart.vue';
import * as echarts from 'echarts';

const loading = ref(false);
const kpiLoading = ref(false);
const catFilter = ref('');
const tRiskFilter = ref('');
const tStatusFilter = ref('');
const tSearch = ref('');
const tPage = ref(1);
const fileInputRef = ref<HTMLInputElement>();
const tPageSize = ref(10);
const activeDetailTab = ref('info');
const selectedTool = ref<any>(null);
const showRegisterDialog = ref(false);
const trendChartRef = ref<HTMLElement>();
const catChartRef = ref<HTMLElement>();
let trendChart: echarts.ECharts | null = null;
let catChart: echarts.ECharts | null = null;

const toolRows = ref<any[]>([]);
const toolKpiStats = ref({ total: 0, enabled: 0, enabledRate: 0, highRisk: 0, needApproval: 0, todayCalls: 0, callTrend: '', todayBlocks: 0, blockTrend: '', totalTrend: '' });
const categories = computed(() => [...new Set(toolRows.value.map(t => catNameMap[t.category] || t.category || '其他'))].sort());

const catNameMap: Record<string, string> = {
  process: '进程管理', network: '网络操作', disk: '磁盘管理', log: '日志分析',
  service: '服务管理', file: '文件操作', config: '配置管理',
  '系统观测': '系统观测', '运维操作': '运维操作', '配置管理': '配置管理', '数据库维护': '数据库维护', '通用执行': '通用执行'
};

const catStats = computed(() => {
  const groups: Record<string, number> = {};
  toolRows.value.forEach(t => {
    const raw = t.category || '其他';
    const name = catNameMap[raw] || raw;
    groups[name] = (groups[name] || 0) + 1;
  });
  const max = Math.max(...Object.values(groups), 1);
  return Object.entries(groups).map(([name, count]) => ({
    name, count, pct: Math.round(count / max * 100)
  }));
});
const detailTabs = [{key:'info',label:'基本信息'},{key:'schema',label:'输入输出 Schema'},{key:'exec',label:'执行配置'},{key:'constraint',label:'安全约束'},{key:'sample',label:'调用示例'},{key:'version',label:'版本历史'}];

const newTool = ref({ name:'', title:'', category:'系统观测', risk:'低', account:'ops_ro', approval:'无需审批', template:'' });
const registerMode = ref<'normal'|'composite'>('normal');
const allTools = ref<any[]>([]);
const selectedCompositeTools = ref<string[]>([]);
const compositePreview = ref('');
const showEditDialog = ref(false);
const editSaving = ref(false);
const editForm = ref<any>({ id: 0, name:'', title:'', category:'系统观测', risk:'低', account:'ops_ro', approval:'无需审批', mode:'READ_ONLY', timeout:'10s', template:'', input_schema:'{}', output_schema:'{}' });
const genCmdLoading = ref(false);
const showTestDialog = ref(false);
const testResult = ref<any>(null);
const testToolName = ref('');

const filteredTools = computed(() => {
  let list = toolRows.value;
  if (catFilter.value) list = list.filter(t => (catNameMap[t.category] || t.category) === catFilter.value);
  if (tRiskFilter.value) list = list.filter(t => t.risk === tRiskFilter.value);
  if (tStatusFilter.value) list = list.filter(t => t.status === tStatusFilter.value);
  if (tSearch.value) {
    const q = tSearch.value.toLowerCase();
    list = list.filter(t =>
      (t.name || '').toLowerCase().includes(q) ||
      (t.title || '').toLowerCase().includes(q) ||
      (t.category || '').toLowerCase().includes(q) ||
      (t.approval || '').toLowerCase().includes(q)
    );
  }
  return list;
});
const pagedTools = computed(() => filteredTools.value.slice((tPage.value-1)*tPageSize.value, tPage.value*tPageSize.value));

const toolStats = computed(() => {
  const all = toolRows.value, t = all.length || 1;
  const enabled = all.filter(x => x.status==='启用').length;
  const high = all.filter(x => x.risk==='高').length, mid = all.filter(x => x.risk==='中').length, low = all.filter(x => x.risk==='低').length;
  const need = all.filter(x => x.approval==='需审批').length;
  return { enabled, enabledRate: Math.round(enabled/t*1000)/10, highRisk: high, needApproval: need, midRisk: mid, lowRisk: low,
    highPct: Math.round(high/t*1000)/10, midPct: Math.round(mid/t*1000)/10, lowPct: Math.round(low/t*1000)/10 };
});

const toolRiskData = computed(() => [
  { name: '高危', value: toolStats.value.highRisk, color: '#f45050' },
  { name: '中危', value: toolStats.value.midRisk, color: '#f59e0b' },
  { name: '低危', value: toolStats.value.lowRisk, color: '#20b26b' }
]);

function selectTool(t: any) {
  selectedTool.value = t; activeDetailTab.value = 'info';
  // 滚动到详情卡片（卡片在列表下方，不滚动会看起来"点击没反应"）
  setTimeout(() => {
    document.getElementById('tool-detail-card')?.scrollIntoView({ behavior: 'smooth', block: 'start' });
  }, 50);
}
async function removeTool(t: any) {
  try {
    await ElMessageBox.confirm(`确认删除工具「${t.name}」？删除后不可恢复。`, '删除工具', {
      type: 'warning', confirmButtonText: '删除', cancelButtonText: '取消',
    });
  } catch { return; } // 用户取消
  try {
    const r: any = await api.toolDelete(t.id);
    if (r?.data) {
      ElMessage.success(`工具「${r.data.name || t.name}」已删除`);
      await refreshTools();
      if (selectedTool.value?.id === t.id) selectedTool.value = null;
    } else {
      ElMessage.error(r?.message || '删除失败');
    }
  } catch (e: any) {
    ElMessage.error(e?.message || '删除失败');
  }
}
async function toggleTool(t: any) {
  const prevStatus = t.status;
  try {
    const r: any = await api.toolToggle(t.id);
    if (r?.data) {
      t.status = r.data.status;
      ElMessage.success(`工具已${r.data.status}`);
    }
  } catch {
    t.status = prevStatus; // 失败保持原状态
    ElMessage.error('操作失败');
  }
}
async function testDryRun(t: any) {
  testToolName.value = t.name + (t.title ? ' - ' + t.title : '');
  testResult.value = null;
  showTestDialog.value = true;
  try {
    const r: any = await api.dryRun({ toolName: t.name, args: {} });
    const result = r?.data || r;
    testResult.value = {
      decision: result?.decision || 'ALLOW',
      riskLevel: result?.riskLevel || result?.risk_level || '-',
      matchedPolicies: Array.isArray(result?.matchedPolicies) ? result.matchedPolicies.join(', ') : (result?.matchedPolicies || '无'),
      reason: result?.reason || '-',
    };
  } catch {
    testResult.value = { decision: 'ERROR', riskLevel: '-', matchedPolicies: '无', reason: '接口调用失败，请确认工具已注册且节点在线' };
  }
}
function resetToolFilters() { catFilter.value=''; tRiskFilter.value=''; tStatusFilter.value=''; tSearch.value=''; tPage.value=1; }

function triggerBatchImport() { fileInputRef.value?.click(); }

async function handleBatchImport(e: Event) {
  const input = e.target as HTMLInputElement;
  const file = input.files?.[0];
  if (!file) return;
  try {
    const text = await file.text();
    const toolsList = JSON.parse(text);
    if (!Array.isArray(toolsList)) { ElMessage.error('文件格式错误：需要 JSON 数组'); return; }
    const r: any = await api.batchImportTools(toolsList);
    const data = r?.data || r;
    ElMessage.success(`导入完成：成功 ${data?.success ?? 0} 条，跳过 ${data?.skip ?? 0} 条（已存在）`);
    refreshTools();
  } catch { ElMessage.error('导入失败：文件格式不正确'); }
  finally { input.value = ''; }
}

async function generateCommand() {
  if (!newTool.value.name) { ElMessage.warning('请先填写工具名称'); return; }
  genCmdLoading.value = true;
  try {
    const r: any = await api.generateCommand({
      name: newTool.value.name,
      title: newTool.value.title,
      category: newTool.value.category,
      risk: newTool.value.risk,
      account: newTool.value.account,
    });
    const data = r?.data || r;
    if (data?.template) {
      newTool.value.template = data.template;
      ElMessage.success('命令模板已生成');
    }
  } catch { ElMessage.error('生成失败，请重试'); }
  finally { genCmdLoading.value = false; }
}

/** 打开注册弹窗：重置表单 + 加载内置工具列表（组合模式勾选用） */
async function openRegisterDialog() {
  showRegisterDialog.value = true;
  registerMode.value = 'normal';
  selectedCompositeTools.value = [];
  compositePreview.value = '';
  newTool.value = { name:'', title:'', category:'系统观测', risk:'低', account:'ops_ro', approval:'无需审批', template:'' };
  if (allTools.value.length === 0) {
    try {
      const r: any = await api.tools();
      const data = r?.data || r || [];
      allTools.value = Array.isArray(data) ? data : [];
    } catch { /* 工具列表加载失败不阻塞注册 */ }
  }
}

/** 勾选子工具后自动生成组合模板 JSON（无需手写） */
function buildCompositeTemplate() {
  if (selectedCompositeTools.value.length === 0) { compositePreview.value = ''; return; }
  const steps = selectedCompositeTools.value.map((t) => ({ tool: t, args: {} }));
  compositePreview.value = JSON.stringify({ composite: steps }, null, 2);
  newTool.value.template = compositePreview.value;
  newTool.value.category = 'composite';
  newTool.value.risk = '低';
  // 执行账户/审批策略由用户在下拉中选择（只读组合默认 agent_ro，含写操作选 agent_ops+需审批）
}

async function registerTool() {
  if (!newTool.value.name) { ElMessage.warning('请输入工具名称'); return; }
  try {
    const r: any = await api.toolRegister(newTool.value);
    if (r?.data) toolRows.value.unshift(normalizeTool(r.data));
    showRegisterDialog.value = false;
    newTool.value = { name:'', title:'', category:'系统观测', risk:'低', account:'ops_ro', approval:'无需审批', template:'' };
    ElMessage.success('工具已注册');
  } catch {
    ElMessage.error('工具注册失败');
  }
}

function schemaRaw(s: any): string {
  if (s == null || s === '') return '{}';
  if (typeof s === 'object') return JSON.stringify(s, null, 2);
  return String(s);
}

function openEditDialog(t: any) {
  editForm.value = {
    id: t.id,
    name: t.name,
    title: t.title || '',
    category: t.category || '系统观测',
    risk: mapRisk(t.risk),
    account: t.account || 'ops_ro',
    approval: t.approval === '需审批' ? '需审批' : (t.approval || '无需审批'),
    mode: t.mode || 'READ_ONLY',
    timeout: t.timeout || '10s',
    template: t.template || '',
    input_schema: schemaRaw(t.input_schema),
    output_schema: schemaRaw(t.output_schema),
  };
  showEditDialog.value = true;
}

async function saveTool() {
  if (!editForm.value.id) return;
  editSaving.value = true;
  try {
    const r: any = await api.toolUpdate(editForm.value.id, {
      title: editForm.value.title,
      category: editForm.value.category,
      risk: editForm.value.risk,
      account: editForm.value.account,
      approval: editForm.value.approval,
      mode: editForm.value.mode,
      timeout: editForm.value.timeout,
      template: editForm.value.template,
      input_schema: editForm.value.input_schema,
      output_schema: editForm.value.output_schema,
    });
    if (r?.data) {
      ElMessage.success('工具已更新');
      showEditDialog.value = false;
      const updated = normalizeTool(r.data);
      const idx = toolRows.value.findIndex(x => x.id === updated.id);
      if (idx >= 0) toolRows.value.splice(idx, 1, updated);
      if (selectedTool.value?.id === updated.id) selectedTool.value = updated;
    }
  } catch {
    ElMessage.error('保存失败，请重试');
  } finally {
    editSaving.value = false;
  }
}

function mapRisk(r: any): string {
  if (!r) return '低';
  const s = String(r);
  if (s === '高' || s === 'HIGH') return '高';
  if (s === '中' || s === 'MEDIUM') return '中';
  if (s === '低' || s === 'LOW') return '低';
  return '低';
}

function commandSourceLabel(source: any): string {
  const labels: Record<string, string> = {
    JAVA_NATIVE: 'Java 原生实现',
    BUILTIN_COMMAND: 'Executor 内置命令',
    DATABASE_TEMPLATE: '数据库命令模板',
    COMPOSITE: '组合工具编排',
    UNCONFIGURED: '未配置',
  };
  return labels[String(source || 'UNCONFIGURED')] || String(source || '未配置');
}

function normalizeTool(t: any) {
  if (!t) return t;
  const isEnabled = t.status === true || t.status === 1 || t.status === '启用' || t.status === 'ENABLED' || t.enabled === true || t.enabled === 1;
  return {
    ...t,
    risk: mapRisk(t.risk || t.risk_level),
    status: isEnabled ? '启用' : '禁用',
    approval: t.approval_required === true || t.approval_required === 1 ? '需审批' : (t.approval || t.approval_policy || '无需审批'),
    calls: t.calls ?? t.call_count ?? 0,
    account: t.account || t.executor_account || '-',
    template: t.template || '',
    command_source: t.command_source || (t.template ? 'DATABASE_TEMPLATE' : 'UNCONFIGURED'),
    actual_command: t.actual_command || (t.template ? `/bin/sh -c "${t.template}"` : '未注册内置实现且未配置命令模板，Executor 将拒绝执行'),
    command_note: t.command_note || '展示的是当前后端返回的实际执行定义；参数占位符会在每次调用时替换。',
    timeout: t.timeout || '10s',
    mode: t.mode || 'READ_ONLY',
    updated: t.updated || t.updated_at || '-',
  };
}

function sampleCode(t: any) {
  const name = t?.name || 'tool';
  return `curl -X POST http://localhost:19090/api/v1/tools/dry-run \\
  -H "Content-Type: application/json" \\
  -d '{"toolName":"${name}","args":{}}'`;
}

function schemaText(s: any): string {
  if (s == null || s === '') return '-';
  if (typeof s === 'object') return JSON.stringify(s, null, 2);
  try { return JSON.stringify(JSON.parse(String(s)), null, 2); } catch { return String(s); }
}

async function refreshTools() {
  loading.value = true;
  try {
    const r: any = await api.tools();
    if (r?.data) toolRows.value = r.data.map(normalizeTool);
  } catch { ElMessage.error('工具列表加载失败'); }
  loading.value = false;
}

async function fetchToolStats() {
  kpiLoading.value = true;
  try {
    const r: any = await api.toolStats();
    if (r?.data) {
      toolKpiStats.value = r.data;
      nextTick(() => updateTrendChart());
    }
  } catch {}
  finally { kpiLoading.value = false; }
}

// ===== 路径白名单管理（动态，即时生效并持久化于执行器本地） =====
const wlPath = ref('');
const wlWrite = ref(false);
const wlDynamic = ref<any[]>([]);
const wlBuiltin = ref<string[]>([]);
const wlLoading = ref(false);
const wlError = ref('');

async function loadWhitelist() {
  wlLoading.value = true;
  wlError.value = '';
  try {
    const r: any = await api.whitelist();
    if (r?.data?.error) { wlError.value = String(r.data.error); return; }
    wlDynamic.value = r?.data?.dynamic || [];
    const b = r?.data?.builtin || {};
    wlBuiltin.value = [...(b.readRoots || []), ...(b.configPaths || [])];
  } catch { wlError.value = '白名单加载失败，请确认后端/执行器服务可用（已展示本地缓存数据）'; }
  finally { wlLoading.value = false; }
}

async function addWhitelist() {
  const path = wlPath.value.trim();
  if (!path) { ElMessage.warning('请输入路径前缀'); return; }
  try {
    const r: any = await api.whitelistAdd({ path, write: wlWrite.value });
    if (r?.data?.error) { ElMessage.error(String(r.data.error)); return; }
    // 本地立即插入，避免依赖刷新拉取
    const added = r?.data?.added || path;
    wlDynamic.value = [...wlDynamic.value.filter(x => x.path !== added), { path: added, read: true, write: wlWrite.value }];
    ElMessage.success(`已添加 ${added}`);
    wlPath.value = '';
    wlWrite.value = false;
    loadWhitelist();
  } catch { ElMessage.error('添加失败，请确认后端/执行器服务可用'); }
}

async function removeWhitelist(path: string) {
  try {
    const r: any = await api.whitelistRemove(path);
    if (r?.data?.error) { ElMessage.error(String(r.data.error)); return; }
    ElMessage.success(`已删除 ${path}`);
    loadWhitelist();
  } catch { ElMessage.error('删除失败，请确认执行器服务可用'); }
}

function initTrendChart() {
  if (!trendChartRef.value) return;
  trendChart = echarts.init(trendChartRef.value);
  updateTrendChart();
}

function updateTrendChart() {
  if (!trendChart) return;
  const stats = toolKpiStats.value as any;
  const callData = stats.callTrendData || [];
  const blockData = stats.blockTrendData || [];

  // 最近 7 天实际日期（本地时区，M/D 格式展示），与后端 CURDATE() 取数对齐
  const days: string[] = [];
  const dayKeys: string[] = [];
  const today = new Date();
  for (let i = 6; i >= 0; i--) {
    const d = new Date(today);
    d.setDate(d.getDate() - i);
    dayKeys.push(`${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`);
    days.push(`${d.getMonth() + 1}/${d.getDate()}`);
  }
  // 如果无真实数据，显示空状态
  if (callData.length === 0 && blockData.length === 0) {
    trendChart.setOption({
      title: { text: '暂无调用数据', left: 'center', top: 'center',
        textStyle: { color: '#8b9ab4', fontSize: 14, fontWeight: 'normal' } }
    });
    return;
  }

  const calls = days.map(() => 0);
  const blocks = days.map(() => 0);
  for (let i = 0; i < 7; i++) {
    const call = callData.find((r: any) => r.d === dayKeys[i]);
    const block = blockData.find((r: any) => r.d === dayKeys[i]);
    calls[i] = call ? Number(call.calls) : 0;
    blocks[i] = block ? Number(block.blocks) : 0;
  }

  trendChart.setOption({
    tooltip: { trigger: 'axis', backgroundColor: 'rgba(10,22,40,0.9)', borderColor: 'rgba(22,119,255,0.3)', textStyle: { color: '#fff' } },
    legend: { data: ['调用', '拦截'], textStyle: { color: '#8b9ab4', fontSize: 11 }, bottom: 0, itemWidth: 10, itemHeight: 10 },
    grid: { left: '3%', right: '4%', bottom: '15%', top: '10%', containLabel: true },
    xAxis: { type: 'category', data: days, axisLabel: { color: '#8b9ab4', fontSize: 10 } },
    yAxis: { type: 'value', min: 0, splitLine: { lineStyle: { color: '#f0f0f0' } }, axisLabel: { color: '#8b9ab4', fontSize: 10 } },
    series: [
      { name: '调用', type: 'line', smooth: true, data: calls, lineStyle: { color:'#1677ff', width:2 }, itemStyle: { color:'#1677ff' } },
      { name: '拦截', type: 'line', smooth: true, data: blocks, lineStyle: { color:'#f45050', width:2 }, itemStyle: { color:'#f45050' } }
    ]
  });
}
function initCatChart() {
  if (!catChartRef.value) return;
  catChart = echarts.init(catChartRef.value);
  const data = catStats.value.map(c => ({ name: c.name, value: c.count }));
  const colors = ['#1677ff','#20b26b','#f59e0b','#39c6e8','#0e9cc7','#f45050','#e8a33d','#2f86ff'];
  const total = data.reduce((s, d) => s + d.value, 0);
  catChart.setOption({
    title: {
      text: String(total),
      subtext: '工具总数',
      left: 'center',
      top: '40%',
      textStyle: { fontSize: 20, fontWeight: 'bold', color: '#1d2129' },
      subtextStyle: { fontSize: 10, color: '#8b9ab4' }
    },
    tooltip: {
      trigger: 'item',
      backgroundColor: 'rgba(10, 22, 40, 0.95)',
      borderColor: 'rgba(22, 119, 255, 0.3)',
      textStyle: { color: '#fff', fontSize: 12 },
      confine: false,
      appendToBody: true,
      formatter: (p: any) => `${p.marker} ${p.name}<br/>数量: <b>${p.value}</b> (${p.percent}%)`
    },
    legend: {
      bottom: 0,
      textStyle: { color: '#8b9ab4', fontSize: 10 },
      itemWidth: 8,
      itemHeight: 8,
      itemGap: 12
    },
    series: [{
      type: 'pie',
      radius: ['48%', '70%'],
      center: ['50%', '45%'],
      avoidLabelOverlap: false,
      label: { show: false },
      emphasis: {
        scaleSize: 8,
        label: { show: true, fontSize: 13, fontWeight: 'bold' }
      },
      data,
      color: colors,
      itemStyle: { borderColor: '#fff', borderWidth: 2 }
    }]
  });
}

function handleResize() {
  trendChart?.resize();
  catChart?.resize();
}

onMounted(() => {
  refreshTools();
  fetchToolStats();
  loadWhitelist();
  nextTick(() => {
    initTrendChart();
    initCatChart();
    window.addEventListener('resize', handleResize);
  });
});

watch(catStats, () => {
  if (catChart && catStats.value.length > 0) {
    const data = catStats.value.map(c => ({ name: c.name, value: c.count }));
    const total = data.reduce((s, d) => s + d.value, 0);
    catChart.setOption({
      title: { text: String(total) },
      series: [{ data }]
    });
  }
}, { deep: true });

onUnmounted(() => {
  window.removeEventListener('resize', handleResize);
  trendChart?.dispose();
  catChart?.dispose();
});
</script>

<style scoped lang="scss">
.tools-page {
  width: 100%;
  overflow-x: hidden;
  padding: 16px;
  box-sizing: border-box;
}

.tabs-card {
  margin-bottom: 16px;
}

.tabs-line {
  display: flex;
  align-items: center;
  gap: 4px;
}

.tab-link {
  padding: 10px 20px;
  border-radius: 6px;
  font-size: 14px;
  color: #8b9ab4;
  cursor: pointer;
  transition: color 0.2s, background-color 0.2s;

  &:hover {
    color: #1677ff;
    background: rgba(22, 119, 255, 0.06);
  }

  &.active {
    background: rgba(22, 119, 255, 0.2);
    color: #35a7ff;
    font-weight: 600;
  }
}

.tools-layout {
  display: flex;
  gap: 16px;
  width: 100%;
}

.tools-layout main {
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

.mt16 {
  margin-top: 16px;
}

.kpi-grid {
  display: grid;
  grid-template-columns: repeat(5, 1fr);
  gap: 12px;
}

.kpi-card {
  overflow: hidden !important;
  text-align: center;

  :deep(.el-card__body) {
    padding: 10px 8px;
    overflow: hidden;
  }
}

.kpi-top {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 6px;
  margin-bottom: 6px;
}

.kpi-icon-inline {
  font-size: 13px;
  color: #20b26b;
  flex-shrink: 0;

  &.kpi-red-icon { color: #f45050; }
}

.kpi-title {
  font-size: 11px;
  color: #8b9ab4;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.kpi-num {
  font-size: 22px;
  font-weight: 600;
  color: #1d2129;
  line-height: 1.2;

  &.kpi-red { color: #f45050; }
}

.kpi-sub {
  font-size: 10px;
  color: #8b9ab4;
  margin-top: 2px;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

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

  &.right {
    justify-content: flex-end;
  }
}

.mt10 {
  margin-top: 10px;
}

.status-tag {
  display: inline-block;
  padding: 2px 8px;
  border-radius: 4px;
  font-size: 12px;
  font-weight: 500;
}

.tag-blue { background: #eaf2ff; color: #1677ff; }
.tag-green { background: #e7f8ef; color: #20b26b; }
.tag-gray { background: #eef2f7; color: #627d92; }
.tag-orange { background: #fff6e6; color: #d98400; }
.tag-red { background: #ffecec; color: #f45050; }

.grid-3 {
  display: grid;
  grid-template-columns: repeat(3, 1fr);
  gap: 20px;
  padding: 16px 0;
}

.grid-2 {
  display: grid;
  grid-template-columns: repeat(2, 1fr);
  gap: 20px;
  padding: 16px 0;
}

.detail-line {
  display: flex;
  justify-content: space-between;
  padding: 8px 0;
  font-size: 13px;
}

.actual-command-panel {
  margin-top: 16px;
  padding: 14px 16px;
  border: 1px solid #cfe0ff;
  border-radius: 8px;
  background: #f6f9ff;
}

.actual-command-header {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-bottom: 10px;
  color: #1d2129;
  font-size: 14px;
  font-weight: 600;
}

.actual-command-panel pre {
  margin: 0;
  padding: 12px;
  overflow-x: auto;
  border-radius: 6px;
  background: #172033;
  color: #e8f1ff;
  font-family: Consolas, Monaco, 'Courier New', monospace;
  font-size: 12px;
  line-height: 1.7;
  white-space: pre-wrap;
  word-break: break-word;
}

.actual-command-note {
  margin-top: 9px;
  color: #6b7d99;
  font-size: 12px;
  line-height: 1.6;
}

.command-source-tag {
  padding: 2px 8px;
  border-radius: 10px;
  background: #e7f0ff;
  color: #1677ff;
  font-size: 11px;
  font-weight: 500;
}

.source-java_native { background: #e7f8ef; color: #159957; }
.source-builtin_command { background: #fff2df; color: #c56a00; }
.source-database_template { background: #f0eaff; color: #7048c8; }
.source-composite { background: #e7f6fb; color: #1685a6; }
.source-unconfigured { background: #ffecec; color: #d83b3b; }

.muted {
  color: #8b9ab4;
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
    background: #fff;
    display: flex;
    flex-direction: column;
    align-items: center;
    justify-content: center;
  }
}

.big {
  font-size: 20px;
  font-weight: 600;
  color: #1d2129;
}

.small {
  font-size: 11px;
}

.legend {
  flex: 1;
}

.legend-row {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 13px;
  color: #1d2129;
  margin-bottom: 6px;

  .dot {
    width: 10px;
    height: 10px;
    border-radius: 50%;
    background: #1677ff;
    flex-shrink: 0;

    &.red { background: #f45050; }
    &.orange { background: #f59e0b; }
    &.green { background: #20b26b; }
  }

  b {
    margin-left: auto;
    color: #1d2129;
  }
}

.progress-row {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 8px 0;
  font-size: 13px;
}

.bar {
  flex: 1;
  height: 6px;
  background: rgba(255, 255, 255, 0.1);
  border-radius: 3px;
  overflow: hidden;

  span {
    display: block;
    height: 100%;
    background: linear-gradient(90deg, #1677ff, #35a7ff);
    border-radius: 3px;
  }
}

@media (max-width: 1800px) {
  .kpi-grid {
    grid-template-columns: repeat(4, 1fr);
  }
}

@media (max-width: 1400px) {
  .kpi-grid {
    grid-template-columns: repeat(3, 1fr);
  }
}

@media (max-width: 1200px) {
  .tools-layout {
    flex-direction: column;
  }

  .side-list {
    width: 100%;
    flex-direction: row;
    flex-wrap: wrap;

    > .el-card {
      flex: 1;
      min-width: 280px;
    }
  }

  .kpi-grid {
    grid-template-columns: repeat(3, 1fr);
  }
}

@media (max-width: 900px) {
  .kpi-grid {
    grid-template-columns: repeat(2, 1fr);
  }

  .grid-3 {
    grid-template-columns: 1fr;
  }
}

@media (max-width: 600px) {
  .kpi-grid {
    grid-template-columns: 1fr;
  }
}
</style>
