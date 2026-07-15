<template>
  <div class="knowledge-page">
    <div class="knowledge-layout">
      <aside class="knowledge-sidebar">
        <el-card>
          <template #header>
            <div class="card-header">
              <span>知识库目录</span>
              <el-icon style="cursor:pointer;font-size:20px" @click="showCreateKbDialog=true"><Plus /></el-icon>
            </div>
          </template>
          <el-input v-model="folderSearch" placeholder="搜索目录名称" clearable>
            <template #suffix><el-icon style="color:#8b9ab4"><Search /></el-icon></template>
          </el-input>
          <div class="folder-list">
            <div :class="['folder-item', selectedKbId===null?'active':'']" @click="selectKb(null)">
              <el-icon style="font-size:16px"><Collection /></el-icon>
              <span class="folder-name">全部知识库</span>
              <span class="folder-count">{{ kbRows.length }}</span>
            </div>
            <div v-for="k in filteredFolders" :key="k.id" :class="['folder-item', selectedKbId===k.id?'active':'']" @click="selectKb(k.id)">
              <el-icon style="font-size:16px"><Folder /></el-icon>
              <span class="folder-name">{{ k.name }}</span>
              <span class="folder-count">{{ k.docs }}</span>
            </div>
          </div>

        </el-card>
      </aside>
      
      <main>
        <el-card class="overview-card">
          <template #header>
            <div class="card-header">
              <span class="card-title">知识库总览</span>
              <span class="toolbar">
                <el-button @click="refreshKb" :loading="loading" class="toolbar-btn">
                  <el-icon><Refresh /></el-icon>刷新
                </el-button>
                <el-button @click="showImportDialog=true" class="toolbar-btn">
                  <el-icon><Upload /></el-icon>导入文档
                </el-button>
                <el-button type="primary" @click="showCreateKbDialog=true">创建知识库</el-button>
              </span>
            </div>
          </template>
          <div class="kpi-grid">
            <div class="kpi-card kpi-blue">
              <div class="kpi-icon-wrapper">
                <el-icon class="kpi-icon"><Collection /></el-icon>
              </div>
              <span class="kpi-label">知识库数量</span>
              <span class="kpi-num">{{ kbStats.total }}</span>
            </div>
            <div class="kpi-card kpi-green">
              <div class="kpi-icon-wrapper kpi-green-bg">
                <el-icon class="kpi-icon"><Document /></el-icon>
              </div>
              <span class="kpi-label">文档数量</span>
              <span class="kpi-num">{{ kbStats.docs }}</span>
            </div>
            <div class="kpi-card kpi-purple">
              <div class="kpi-icon-wrapper kpi-purple-bg">
                <el-icon class="kpi-icon"><DataLine /></el-icon>
              </div>
              <span class="kpi-label">分块数（条）</span>
              <span class="kpi-num">{{ kbStats.vectors.toLocaleString() }}</span>
            </div>
            <div class="kpi-card kpi-orange">
              <div class="kpi-icon-wrapper kpi-orange-bg">
                <el-icon class="kpi-icon"><TrendCharts /></el-icon>
              </div>
              <span class="kpi-label">平均命中率</span>
              <span class="kpi-num">{{ kbStats.vectors > 0 ? kbStats.avgHit + '%' : '-' }}</span>
            </div>
          </div>

          <div class="storage-section">
            <div class="storage-header">
              <el-icon style="color:#1677ff"><Monitor /></el-icon>
              <span>存储空间使用</span>
            </div>
            <div class="storage-main">
              <span class="usage-value">{{ storageUsedGB }} GB</span>
              <span class="usage-total">/ {{ storageTotalGB }} GB</span>
            </div>
            <div class="storage-percent">{{ storagePercent }}%</div>
            <div class="storage-bar">
              <span class="bar-fill" :style="{width: storagePercent + '%'}"></span>
            </div>
            <div class="storage-details">
              <div class="storage-item">
                <span class="item-icon doc-icon"></span>
                <span class="item-label">文档原文</span>
                <span class="item-value">{{ storageUsedGB }} GB</span>
              </div>
              <div class="storage-item">
                <span class="item-icon vector-icon"></span>
                <span class="item-label">向量数据</span>
                <span class="item-value">{{ vectorStorageGB }} GB</span>
              </div>
              <div class="storage-item">
                <span class="item-icon other-icon"></span>
                <span class="item-label">其他</span>
                <span class="item-value">{{ otherStorageGB }} GB</span>
              </div>
            </div>
            <el-button class="storage-btn" @click="showSpaceDialog=true">空间管理</el-button>
          </div>
        </el-card>

        <el-card class="mt16">
          <el-tabs v-model="activeTab">
            <el-tab-pane label="知识库列表" name="kb">
              <template #label>
                <span>知识库列表 <span class="tab-count">{{ kbRows.length }}</span></span>
              </template>
              <el-input v-model="kbSearch" placeholder="搜索知识库名称 / 描述" style="width:260px" clearable class="mb12"/>
              <el-table :data="filteredKbList" height="310">
                <el-table-column label="知识库名称" min-width="220">
                  <template #default="s">
                    <div class="kb-name-wrap">
                      <b>{{ s.row.name }}</b>
                      <div class="kb-desc">{{ s.row.description }}</div>
                    </div>
                  </template>
                </el-table-column>
                <el-table-column prop="type" label="类型" width="90">
                  <template #default="s"><span class="status-tag tag-blue">{{ s.row.type }}</span></template>
                </el-table-column>
                <el-table-column prop="docs" label="文档数量" width="90"/>
                <el-table-column prop="vectors" label="分块数（条）" width="120"/>
                <el-table-column label="命中率" width="150">
                  <template #default="s">
                    <div class="hit-cell">
                      <span>{{ (s.row.vectors || 0) > 0 ? (s.row.hit || 0) + '%' : '-' }}</span>
                      <div v-if="(s.row.vectors||0) > 0" class="progress-mini"><span :style="{width:(s.row.hit||0)+'%'}"></span></div>
                    </div>
                  </template>
                </el-table-column>
                <el-table-column label="状态" width="80">
                  <template #default="s"><span :class="['status-tag', s.row.status==='ENABLED'?'tag-green':'tag-gray']">{{ s.row.status==='ENABLED'?'启用':'禁用' }}</span></template>
                </el-table-column>
                <el-table-column prop="updated" label="更新时间" width="160"/>
                <el-table-column label="操作" width="180">
                  <template #default="s">
                    <el-button link type="primary" @click="viewKbDocs(s.row)">查看文档</el-button>
                    <el-button link type="primary" @click="toggleKbStatus(s.row)">{{ s.row.status==='ENABLED'?'禁用':'启用' }}</el-button>
                    <el-button link type="danger" @click="deleteKb(s.row)">删除</el-button>
                  </template>
                </el-table-column>
              </el-table>
            </el-tab-pane>
            <el-tab-pane label="文档列表" name="doc">
              <template #label>
                <span>文档列表 <span class="tab-count">{{ docRows.length }}</span></span>
              </template>
              <el-input v-model="docSearch" placeholder="搜索文档名称" style="width:260px" clearable class="mb12"/>
              <el-table :data="filteredDocs" height="310">
                <el-table-column prop="name" label="文档名称" min-width="240"/>
                <el-table-column prop="kb" label="所属知识库" width="130"/>
                <el-table-column prop="type" label="类型" width="90">
                  <template #default="s"><span class="status-tag tag-blue">{{ s.row.type }}</span></template>
                </el-table-column>
                <el-table-column label="处理进度" width="200">
                  <template #default="s">
                    <div v-if="s.row.status==='PENDING'" class="progress-cell">
                      <el-progress :percentage="0" :stroke-width="6" :show-text="false" />
                      <span class="progress-text muted small">等待处理</span>
                    </div>
                    <div v-else-if="s.row.status==='PROCESSING'" class="progress-cell">
                      <el-progress :percentage="Math.round(s.row.progress) || 0" :stroke-width="6" :show-text="false" />
                      <div class="progress-detail">
                        <span class="progress-text small" style="color:#1677ff">{{ Math.round(s.row.progress) || 0 }}%</span>
                        <span class="progress-step small" v-if="s.row.step">{{ s.row.step }}</span>
                      </div>
                    </div>
                    <div v-else-if="s.row.status==='COMPLETED'" class="progress-cell">
                      <el-progress :percentage="100" :stroke-width="6" :show-text="false" color="#20b26b" />
                      <span class="progress-text tag-green small">已完成</span>
                    </div>
                    <div v-else class="progress-cell">
                      <span class="status-tag tag-orange">处理失败</span>
                    </div>
                  </template>
                </el-table-column>
                <el-table-column prop="chunks" label="分块数" width="80"/>
                <el-table-column prop="updated" label="更新时间" width="170"/>
                <el-table-column label="操作" width="120">
                  <template #default="s">
                    <el-button link type="primary" @click="reprocessDoc(s.row)">重新处理</el-button>
                    <el-button link type="danger" @click="deleteDoc(s.row)">删除</el-button>
                  </template>
                </el-table-column>
              </el-table>
            </el-tab-pane>
          </el-tabs>
        </el-card>

      </main>

      <aside class="side-list">
        <el-card>
          <template #header>
            <span>文档类型分布</span>
          </template>
          <div class="donut-container">
            <div class="donut" :style="{background:docTypeGradient}">
              <div class="donut-inner">
                <div class="donut-num">{{ docRows.length }}</div>
                <div class="donut-label">总文档</div>
              </div>
            </div>
            <div class="donut-legend">
              <div class="legend-row"><span class="dot red"></span><span>PDF</span><b>{{ docTypeCount('PDF') }} ({{ docTypePct('PDF') }}%)</b></div>
              <div class="legend-row"><span class="dot orange"></span><span>Markdown</span><b>{{ docTypeCount('Markdown') }} ({{ docTypePct('Markdown') }}%)</b></div>
              <div class="legend-row"><span class="dot green"></span><span>Word</span><b>{{ docTypeCount('Word') }} ({{ docTypePct('Word') }}%)</b></div>
              <div class="legend-row"><span class="dot cyan"></span><span>Excel</span><b>{{ docTypeCount('Excel') }} ({{ docTypePct('Excel') }}%)</b></div>
              <div class="legend-row"><span class="dot purple"></span><span>其他</span><b>{{ docTypeCount('其他') }} ({{ docTypePct('其他') }}%)</b></div>
            </div>
          </div>
        </el-card>

        <el-card>
          <template #header>
            <span>各知识库命中率</span>
          </template>
          <div class="chart-header">
            <span class="chart-value">{{ kbStats.avgHit }}%</span>
            <span class="chart-label">平均命中率</span>
          </div>
          <div ref="trendChartRef" class="trend-chart"></div>
        </el-card>

        <el-card>
          <template #header>
            <span>检索配置</span>
          </template>
          <div class="config-list">
            <div class="config-item">
              <el-icon style="color:#1677ff"><Cpu /></el-icon>
              <span class="config-label">默认检索模型</span>
              <span class="config-value">text-embedding-v3</span>
            </div>
            <div class="config-item">
              <el-icon style="color:#722ed1"><DataAnalysis /></el-icon>
              <span class="config-label">向量维度</span>
              <span class="config-value">1536</span>
            </div>
            <div class="config-item">
              <el-icon style="color:#52c41a"><Aim /></el-icon>
              <span class="config-label">相似度阈值</span>
              <span class="config-value">0.60</span>
            </div>
            <div class="config-item">
              <el-icon style="color:#fa8c16"><List /></el-icon>
              <span class="config-label">单次返回条数</span>
              <span class="config-value">10</span>
            </div>
            <div class="config-item">
              <el-icon style="color:#1677ff"><DataBoard /></el-icon>
              <span class="config-label">混合检索策略</span>
              <span class="config-value">向量 + 关键词</span>
            </div>
          </div>
        </el-card>

        <el-card>
          <template #header>
            <span>快捷操作</span>
          </template>
          <div class="quick-grid">
            <div class="quick-item" @click="showImportDialog=true">
              <el-icon class="quick-icon"><Upload /></el-icon>
              <span class="quick-label">文档导入</span>
            </div>
            <div class="quick-item" @click="ElMessage.info('批量导入')">
              <el-icon class="quick-icon"><FolderAdd /></el-icon>
              <span class="quick-label">批量导入</span>
            </div>
            <div class="quick-item" @click="ElMessage.info('分块设置')">
              <el-icon class="quick-icon"><SetUp /></el-icon>
              <span class="quick-label">分块设置</span>
            </div>
            <div class="quick-item" @click="testSearch">
              <el-icon class="quick-icon"><Search /></el-icon>
              <span class="quick-label">检索测试</span>
            </div>
          </div>
        </el-card>
      </aside>
    </div>

    <el-dialog v-model="showCreateKbDialog" title="创建知识库" width="480px">
      <el-form :model="newKb" label-width="100px">
        <el-form-item label="名称"><el-input v-model="newKb.name" placeholder="知识库名称"/></el-form-item>
        <el-form-item label="类型">
          <el-select v-model="newKb.type" style="width:100%">
            <el-option label="手册" value="manual"/>
            <el-option label="SOP" value="sop"/>
            <el-option label="基线" value="baseline"/>
            <el-option label="策略" value="policy"/>
            <el-option label="资料" value="资料"/>
          </el-select>
        </el-form-item>
        <el-form-item label="描述"><el-input v-model="newKb.description" type="textarea" placeholder="知识库描述"/></el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="showCreateKbDialog=false">取消</el-button>
        <el-button type="primary" @click="createKb">确认创建</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="showImportDialog" title="导入文档" width="520px" :close-on-click-modal="false" @closed="importFileName = ''; importRawFile = null; importFileList = []; uploadProgress = 0">
      <el-form label-width="100px">
        <el-form-item label="目标知识库">
          <el-select v-model="importKbId" style="width:100%" placeholder="选择知识库">
            <el-option v-for="k in kbRows" :key="k.id" :label="k.name" :value="k.id"/>
          </el-select>
        </el-form-item>
        <el-form-item label="文档文件">
          <el-upload drag :auto-upload="false" :on-change="onFileChange" :limit="1" :file-list="importFileList">
            <el-icon style="font-size:48px;color:var(--primary)"><UploadFilled /></el-icon>
            <div class="muted">拖拽文件到此处，或点击选择</div>
            <template #tip><div class="muted small mt10">支持 PDF、Word、Excel、Markdown、TXT，最大 100MB</div></template>
          </el-upload>
        </el-form-item>
        <el-form-item v-if="importing" label="上传进度">
          <el-progress :percentage="uploadProgress" :stroke-width="8" :status="uploadProgress===100 ? 'success' : undefined" />
          <div v-if="uploadProgress === 0" class="muted small mt10">准备上传...</div>
          <div v-else-if="uploadProgress < 100" class="muted small mt10">上传中，请稍候...</div>
          <div v-else class="small mt10" style="color:#20b26b">文件已上传，等待服务器处理...</div>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="showImportDialog=false" :disabled="importing">取消</el-button>
        <el-button type="primary" @click="importDoc" :loading="importing" :disabled="!importRawFile">确认导入</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="showSearchDialog" title="检索测试（语义 + 关键词）" width="650px">
      <el-input v-model="testQuery" placeholder="输入检索关键词..." @keydown.enter="doSearch">
        <template #append><el-button @click="doSearch" :loading="searching">检索</el-button></template>
      </el-input>
      <div v-if="searchResults.length>0" class="mt16">
        <div v-for="(r,i) in searchResults" :key="i" class="plan-box">
          <div class="conv-title">
            <span>{{ r.name }}</span>
            <span :class="['status-tag', r.similarity > 0.5 ? 'tag-green' : r.similarity > 0 ? 'tag-blue' : 'tag-gray']">
              {{ r.source || '匹配' }}
              <template v-if="r.similarity > 0"> · {{ (r.similarity * 100).toFixed(0) }}%</template>
            </span>
          </div>
          <p class="muted small mt10">{{ r.snippet?.substring(0, 300) }}{{ r.snippet?.length > 300 ? '...' : '' }}</p>
        </div>
      </div>
      <div v-else-if="searched" class="muted" style="text-align:center;padding:40px">未找到匹配结果</div>
      <template #footer><el-button @click="showSearchDialog=false">关闭</el-button></template>
    </el-dialog>

    <!-- 空间管理 -->
    <el-dialog v-model="showSpaceDialog" title="存储空间管理" width="700px" @opened="loadSpaceDetail">
      <div v-if="spaceDetail" v-loading="loading">
        <div class="kpi-grid" style="margin-bottom:16px">
          <div class="kpi-card"><span class="kpi-label">文档存储</span><span class="kpi-num">{{ formatBytes(spaceDetail.docBytes) }}</span></div>
          <div class="kpi-card"><span class="kpi-label">向量总数</span><span class="kpi-num">{{ (spaceDetail.totalVectors || 0).toLocaleString() }}</span></div>
          <div class="kpi-card"><span class="kpi-label">总容量</span><span class="kpi-num">{{ formatBytes(spaceDetail.totalStorageBytes) }}</span></div>
          <div class="kpi-card"><span class="kpi-label">使用率</span><span class="kpi-num">{{ spaceDetail.totalStorageBytes > 0 ? Math.round(spaceDetail.docBytes / spaceDetail.totalStorageBytes * 100) : 0 }}%</span></div>
        </div>

        <h4 style="margin-bottom:8px">各知识库存储占用</h4>
        <el-table :data="spaceDetail.kbStorage || []" size="small" max-height="200">
          <el-table-column prop="name" label="知识库"/>
          <el-table-column prop="docCount" label="文档数" width="80"/>
          <el-table-column label="存储大小" width="120">
            <template #default="s">{{ formatBytes(s.row.bytes) }}</template>
          </el-table-column>
          <el-table-column label="向量数" width="100">
            <template #default="s">{{ (s.row.vectors || 0).toLocaleString() }}</template>
          </el-table-column>
          <el-table-column label="操作" width="100">
            <template #default="s">
              <el-button link type="danger" size="small" @click="clearKbVectors(s.row)">清理向量</el-button>
            </template>
          </el-table-column>
        </el-table>

        <h4 style="margin:16px 0 8px">最大文档 Top 20</h4>
        <el-table :data="spaceDetail.topDocs || []" size="small" max-height="250">
          <el-table-column prop="name" label="文档名称" min-width="200"/>
          <el-table-column prop="kb" label="所属知识库" width="130"/>
          <el-table-column prop="chunks" label="分块数" width="80"/>
          <el-table-column label="大小" width="100">
            <template #default="s">{{ formatBytes(s.row.bytes) }}</template>
          </el-table-column>
        </el-table>
      </div>
      <template #footer><el-button @click="showSpaceDialog=false">关闭</el-button></template>
    </el-dialog>
  </div>
</template>

<script setup lang="ts">
import { ref, computed, onMounted, onUnmounted, watch, nextTick } from 'vue';
import { api } from '../api';
import { ElMessage, ElMessageBox } from 'element-plus';
import * as echarts from 'echarts';
import { Plus, Search, Folder, Monitor, Collection, Document, DataLine, TrendCharts, Upload, Refresh, Cpu, DataAnalysis, Aim, List, DataBoard, FolderAdd, SetUp, UploadFilled } from '@element-plus/icons-vue';

const loading = ref(false);
const importing = ref(false);
const uploadProgress = ref(0);
const activeTab = ref('kb');
const folderSearch = ref('');
const kbSearch = ref('');
const docSearch = ref('');
const activeFolder = ref('all');
const showCreateKbDialog = ref(false);
const showImportDialog = ref(false);
const showSearchDialog = ref(false);
const showSpaceDialog = ref(false);
const spaceDetail = ref<any>(null);
const testQuery = ref('');
const searched = ref(false);
const searching = ref(false);

const kbRows = ref<any[]>([]);
const docRows = ref<any[]>([]);
const newKb = ref({ name: '', type: 'manual', description: '' });
const searchResults = ref<any[]>([]);
const selectedKbId = ref<number | null>(null);  // 选中的知识库 ID，null=全部

const importFileName = ref('');
const importRawFile = ref<File | null>(null);
const importKbId = ref<number | null>(null);
const importFileList = ref<any[]>([]);
const trendChartRef = ref<HTMLElement | null>(null);
let trendChartInstance: echarts.ECharts | null = null;
let pollTimer: ReturnType<typeof setInterval> | null = null;

const folders = computed(() => [
  ...kbRows.value.map(k => ({ id: k.id, name: k.name, docs: k.docs }))
]);

const filteredFolders = computed(() => {
  if (!folderSearch.value) return folders.value;
  return folders.value.filter(f => f.name.includes(folderSearch.value));
});

const filteredKbList = computed(() => {
  if (!kbSearch.value) return kbRows.value;
  return kbRows.value.filter(k => k.name.includes(kbSearch.value) || (k.description && k.description.includes(kbSearch.value)));
});

const filteredDocs = computed(() => {
  if (!docSearch.value) return docRows.value;
  return docRows.value.filter(d => d.name.includes(docSearch.value));
});

const kbStats = ref({ total: 0, docs: 0, vectors: 0, avgHit: 0, storageBytes: 0, totalStorageBytes: 107374182400 });

const storageUsedGB = computed(() => {
  const gb = kbStats.value.storageBytes / (1024 * 1024 * 1024);
  return gb < 0.01 ? (kbStats.value.storageBytes > 0 ? '<0.01' : '0') : gb.toFixed(2);
});
const storageTotalGB = computed(() => Math.round(kbStats.value.totalStorageBytes / (1024 * 1024 * 1024)));
const storagePercent = computed(() => {
  if (kbStats.value.totalStorageBytes <= 0) return 0;
  return Math.min(100, Math.round((kbStats.value.storageBytes / kbStats.value.totalStorageBytes) * 1000) / 10);
});
const vectorStorageGB = computed(() => {
  // 向量数据通常约为主文档数据的 10-30%
  const est = kbStats.value.storageBytes * 0.15 / (1024 * 1024 * 1024);
  return est < 0.01 ? (est > 0 ? '<0.01' : '0') : est.toFixed(2);
});
const otherStorageGB = computed(() => '0');

async function loadKbStats() {
  try {
    const r: any = await api.kbStats();
    if (r?.data) {
      kbStats.value = {
        total: r.data.total || 0,
        docs: r.data.docs || 0,
        vectors: r.data.vectors ? parseInt(String(r.data.vectors).replace(/,/g, '')) : 0,
        avgHit: r.data.avgHit ? Math.round(Number(r.data.avgHit) * 10) / 10 : 0,
        storageBytes: r.data.storageBytes || 0,
        totalStorageBytes: r.data.totalStorageBytes || 107374182400,
      };
    }
  } catch {
    kbStats.value = {
      total: kbRows.value.length,
      docs: docRows.value.length,
      vectors: kbRows.value.reduce((a, b) => a + (b.vectors ? parseInt(String(b.vectors).replace(/,/g, '')) : 0), 0),
      avgHit: kbRows.value.length > 0 ? Math.round(kbRows.value.reduce((a, b) => a + (b.hit || 0), 0) / kbRows.value.length * 10) / 10 : 0,
      storageBytes: 0,
      totalStorageBytes: 107374182400,
    };
  }
}

const docTypeCount = (type: string) => docRows.value.filter(d => d.type === type).length;
const docTypePct = (type: string) => {
  const t = docRows.value.length;
  return t > 0 ? Math.round((docTypeCount(type) / t) * 1000) / 10 : 0;
};

const docTypeGradient = computed(() => {
  const t = docRows.value.length || 1;
  const pdf = docTypeCount('PDF') / t * 100, md = docTypeCount('Markdown') / t * 100, w = docTypeCount('Word') / t * 100, x = docTypeCount('Excel') / t * 100;
  const p1 = pdf, p2 = p1 + md, p3 = p2 + w, p4 = p3 + x;
  return `conic-gradient(var(--red) 0 ${p1}%,var(--orange) ${p1}% ${p2}%,var(--green) ${p2}% ${p3}%,var(--primary) ${p3}% ${p4}%,var(--purple) ${p4}% 100%)`;
});

function initTrendChart() {
  if (!trendChartRef.value) {
    setTimeout(initTrendChart, 200);
    return;
  }
  if (trendChartInstance) {
    trendChartInstance.dispose();
  }
  trendChartInstance = echarts.init(trendChartRef.value);

  // 使用各知识库真实命中率
  const kbWithVectors = kbRows.value.filter(k => (k.vectors || 0) > 0);
  const kbNames = kbWithVectors.map(k => k.name.length > 8 ? k.name.substring(0, 8) + '...' : k.name);
  const kbHits = kbWithVectors.map(k => k.hit || 0);

  // 没有含向量数据的知识库时显示空状态
  if (kbNames.length === 0) {
    const option: echarts.EChartsOption = {
      title: { text: '暂无知识库数据', left: 'center', top: 'center',
        textStyle: { color: '#8b9ab4', fontSize: 14, fontWeight: 'normal' } }
    };
    trendChartInstance.setOption(option);
    return;
  }

  const option: echarts.EChartsOption = {
    grid: { top: 10, right: 20, bottom: 30, left: 50 },
    tooltip: {
      trigger: 'axis',
      formatter: (params: any) => {
        const p = Array.isArray(params) ? params[0] : params;
        return `${p.name}<br/>命中率: ${p.value}%`;
      },
      backgroundColor: 'rgba(10, 22, 40, 0.95)',
      borderColor: '#1677ff',
      textStyle: { color: '#fff' }
    },
    xAxis: {
      type: 'category',
      data: kbNames,
      axisLine: { lineStyle: { color: '#1e3a5f' } },
      axisLabel: { color: '#8b9ab4', fontSize: 11 },
      axisTick: { show: false }
    },
    yAxis: {
      type: 'value',
      min: 0,
      max: 100,
      splitLine: { lineStyle: { color: '#1e3a5f', type: 'dashed' } },
      axisLine: { show: false },
      axisLabel: { color: '#8b9ab4', fontSize: 11, formatter: '{value}%' }
    },
    series: [{
      type: 'bar',
      data: kbHits,
      barWidth: 24,
      itemStyle: {
        borderRadius: [4, 4, 0, 0],
        color: new echarts.graphic.LinearGradient(0, 0, 0, 1, [
          { offset: 0, color: '#40a9ff' },
          { offset: 1, color: '#1677ff' }
        ])
      },
      label: {
        show: true,
        position: 'top',
        color: '#1677ff',
        fontSize: 11,
        formatter: '{c}%'
      }
    }]
  };
  trendChartInstance.setOption(option);
}

function handleResize() {
  trendChartInstance?.resize();
}

async function toggleKbStatus(kb: any) {
  try {
    const r: any = await api.agentCore.kbToggle(kb.id);
    if (r?.data) kb.status = r.data.status;
    ElMessage.success(`知识库已${kb.status === 'ENABLED' ? '启用' : '禁用'}`);
  } catch {
    kb.status = kb.status === 'ENABLED' ? 'DISABLED' : 'ENABLED';
    ElMessage.success(`知识库已${kb.status === 'ENABLED' ? '启用' : '禁用'}`);
  }
}

async function deleteKb(kb: any) {
  try {
    await ElMessageBox.confirm(`确定要删除知识库「${kb.name}」吗？该操作不可恢复，知识库下所有文档也将被删除。`, '删除确认', {
      confirmButtonText: '确认删除',
      cancelButtonText: '取消',
      type: 'warning',
    });
    await api.agentCore.kbDelete(kb.id);
    kbRows.value = kbRows.value.filter(k => k.id !== kb.id);
    await loadKbStats();
    ElMessage.success('知识库已删除');
  } catch (e: any) {
    if (e !== 'cancel') ElMessage.error('删除失败');
  }
}

function viewKbDocs(kb: any) {
  selectKb(kb.id);
  activeTab.value = 'doc';
  docSearch.value = '';
}

async function selectKb(kbId: number | null) {
  selectedKbId.value = kbId;
  loading.value = true;
  try {
    // 根据选中的知识库重新加载文档列表
    if (kbId) {
      const r: any = await api.docs(kbId);
      if (r?.data) docRows.value = r.data;
    } else {
      const r: any = await api.docs();
      if (r?.data) docRows.value = r.data;
    }
  } catch {}
  loading.value = false;
}

async function reprocessDoc(doc: any) {
  try {
    doc.status = 'PROCESSING';
    doc.progress = 0;
    await api.agentCore.reprocessDoc(doc.id);
    ElMessage.info('文档重新处理已提交');
    startPolling(doc.id);
  } catch {
    ElMessage.error('重新处理失败');
    doc.status = 'COMPLETED';
  }
}

async function deleteDoc(doc: any) {
  try {
    await ElMessageBox.confirm(`确定要删除文档「${doc.name}」吗？`, '删除确认', {
      confirmButtonText: '确认删除',
      cancelButtonText: '取消',
      type: 'warning',
    });
    await api.agentCore.deleteDoc(doc.id);
    docRows.value = docRows.value.filter(d => d.id !== doc.id);
    ElMessage.success('文档已删除');
    await loadKbStats();
  } catch (e: any) {
    if (e !== 'cancel') ElMessage.error('删除失败');
  }
}

async function createKb() {
  if (!newKb.value.name) { ElMessage.warning('请输入知识库名称'); return; }
  try {
    const r: any = await api.agentCore.kbCreate(newKb.value);
    if (r?.data) {
      kbRows.value.push(r.data);
      await loadKbStats();
    }
    showCreateKbDialog.value = false;
    newKb.value = { name: '', type: 'manual', description: '' };
    ElMessage.success('知识库已创建');
  } catch {
    ElMessage.error('创建失败');
  }
}

function onFileChange(uploadFile: any) {
  const file = uploadFile.raw;
  if (file && file.size > 100 * 1024 * 1024) {
    ElMessage.warning('文件大小不能超过 100MB');
    importFileList.value = [];
    return;
  }
  importFileName.value = uploadFile.name;
  importRawFile.value = file;
  importFileList.value = [uploadFile];
}

async function importDoc() {
  if (!importRawFile.value) { ElMessage.warning('请选择文件'); return; }
  if (!importKbId.value) { ElMessage.warning('请选择目标知识库'); return; }
  importing.value = true;
  uploadProgress.value = 0;
  try {
    const formData = new FormData();
    formData.append('file', importRawFile.value);
    formData.append('title', importFileName.value);
    formData.append('kbId', String(importKbId.value));
    const r: any = await api.uploadDoc(formData, (e: any) => {
      if (e.total) uploadProgress.value = Math.round((e.loaded / e.total) * 100);
    });
    showImportDialog.value = false;
    importFileName.value = '';
    importRawFile.value = null;
    importKbId.value = null;
    importFileList.value = [];
    uploadProgress.value = 0;
    ElMessage.success('文档已上传，后台处理中...');
    if (r?.data) {
      docRows.value.unshift(r.data);
      startPolling(r.data.id);
    }
    setTimeout(() => refreshKb(), 2000);
  } catch (e: any) {
    ElMessage.error(e?.response?.data?.message || '导入失败');
  } finally {
    importing.value = false;
  }
}

/** 轮询单个文档的处理进度 */
function startPolling(docId: number) {
  stopPolling();
  // 初始化平滑进度
  const doc = docRows.value.find(d => d.id === docId);
  if (doc && doc.progress === undefined) doc.progress = 0;
  startSmoothAnimate();
  pollTimer = setInterval(async () => {
    try {
      const r: any = await api.agentCore.docProgress(docId);
      if (r?.data) {
        const doc = docRows.value.find(d => d.id === docId);
        if (doc) {
          doc._targetProgress = r.data.progress;
          doc.status = r.data.status;
          doc.step = r.data.step || '';
          startSmoothAnimate(); // 确保动画循环在运行
          // 完成时直接跳到 100
          if (r.data.status === 'COMPLETED') {
            doc.progress = 100;
          }
        }
        // 处理完成或失败则停止轮询并刷新列表
        if (r.data.status === 'COMPLETED' || r.data.status === 'FAILED') {
          stopPolling();
          stopSmoothAnimate();
          setTimeout(() => refreshKb(), 500);
        }
      }
    } catch {
      // 忽略轮询错误
    }
  }, 800);
}

function stopPolling() {
  if (pollTimer) { clearInterval(pollTimer); pollTimer = null; }
  stopSmoothAnimate();
}

// ── 平滑进度动画 ──
let smoothTimer: ReturnType<typeof setInterval> | null = null;

function startSmoothAnimate() {
  if (smoothTimer) return;
  smoothTimer = setInterval(() => {
    let hasActive = false;
    for (const doc of docRows.value) {
      if ((doc.status === 'PROCESSING' || doc.status === 'PENDING') && doc._targetProgress != null) {
        hasActive = true;
        const target = doc._targetProgress;
        const current = doc.progress || 0;
        if (Math.abs(target - current) < 0.3) {
          doc.progress = target;
        } else {
          // ease-out 平滑逼近
          doc.progress = current + (target - current) * 0.15;
        }
      }
    }
    if (!hasActive) stopSmoothAnimate();
  }, 40);
}

function stopSmoothAnimate() {
  if (smoothTimer) { clearInterval(smoothTimer); smoothTimer = null; }
}

function testSearch() { showSearchDialog.value = true; searchResults.value = []; searched.value = false; testQuery.value = ''; }

async function loadSpaceDetail() {
  loading.value = true;
  try {
    const r: any = await api.storageDetail();
    if (r?.data) spaceDetail.value = r.data;
  } catch { ElMessage.error('加载存储详情失败'); }
  loading.value = false;
}

async function clearKbVectors(kb: any) {
  try {
    await ElMessageBox.confirm(`确定清理「${kb.name}」的所有向量数据吗？文档本身不会删除，但检索功能将暂时不可用。`, '确认清理', { type: 'warning' });
    loading.value = true;
    await api.clearVectors(kb.id);
    ElMessage.success(`已清理 ${kb.name} 的向量数据`);
    loadSpaceDetail();
  } catch (e: any) { if (e !== 'cancel') ElMessage.error('清理失败'); }
  finally { loading.value = false; }
}

function formatBytes(bytes: number): string {
  if (!bytes || bytes === 0) return '0 B';
  const units = ['B', 'KB', 'MB', 'GB'];
  const i = Math.floor(Math.log(bytes) / Math.log(1024));
  return (bytes / Math.pow(1024, i)).toFixed(i === 0 ? 0 : 1) + ' ' + units[Math.min(i, 3)];
}

async function doSearch() {
  if (!testQuery.value.trim()) return;
  searched.value = true;
  searching.value = true;
  try {
    const r: any = await api.semanticSearch(testQuery.value, 10, 0.3);
    if (r?.data && r.data.length > 0) {
      searchResults.value = r.data;
    } else {
      // 降级关键词检索
      const kr: any = await api.searchKb(testQuery.value);
      searchResults.value = (kr?.data || []).map((item: any) => ({
        ...item,
        source: '关键词匹配',
        similarity: 0,
      }));
    }
  } catch {
    searchResults.value = [];
  }
  searching.value = false;
  ElMessage.success(`检索完成，共 ${searchResults.value.length} 条结果`);
}

async function refreshKb() {
  loading.value = true;
  try {
    const [r1, r2] = await Promise.all([
      api.agentCore.kbList(),
      selectedKbId.value ? api.docs(selectedKbId.value) : api.docs()
    ]);
    if (r1?.data) kbRows.value = r1.data;
    if (r2?.data) docRows.value = r2.data;
    await loadKbStats();
    // 检测处理中的文档并开始轮询
    const processingDocs = docRows.value.filter(d => d.status === 'PENDING' || d.status === 'PROCESSING');
    if (processingDocs.length > 0 && !pollTimer) {
      startPolling(processingDocs[0].id);
    }
    await nextTick();
    setTimeout(() => {
      initTrendChart();
    }, 100);
  } catch {}
  loading.value = false;
  ElMessage.success('知识库已刷新');
}

watch(() => kbRows.value.length, () => {
  nextTick(() => initTrendChart());
});

onMounted(() => {
  refreshKb();
  window.addEventListener('resize', handleResize);
});

onUnmounted(() => {
  stopPolling();
  trendChartInstance?.dispose();
  window.removeEventListener('resize', handleResize);
});
</script>

<style scoped lang="scss">
.knowledge-page {
  width: 100%;
  overflow-x: hidden;
  padding: 16px;
  box-sizing: border-box;
}

.knowledge-layout {
  display: grid;
  grid-template-columns: 280px minmax(0, 1fr) 320px;
  gap: 16px;
  width: 100%;
}

.knowledge-sidebar { flex-shrink: 0; }

.knowledge-sidebar .el-card { 
  position: sticky; 
  // top: 16px;  
  padding: 0;
}

main { min-width: 0; }

.side-list {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.card-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  width: 100%;
}

.card-title {
  font-size: 16px;
  font-weight: 600;
  color: var(--text);
}

.mt16 { margin-top: 16px; }

.toolbar-btn {
  padding: 6px 12px;
  font-size: 13px;
}

.folder-list {
  margin-top: 16px;
}

.folder-item {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 12px 14px;
  border-radius: 8px;
  cursor: pointer;
  font-size: 14px;
  color: #45536d;
  transition: all 0.25s ease;
  &:hover { 
    background: #eaf2ff; 
    color: #1677ff;
    transform: translateX(4px);
  }
  &.active { 
    background: #eaf2ff; 
    color: #1677ff;
    font-weight: 700;
    border-left: 3px solid #1677ff;
  }
}

.folder-name { flex: 1; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }

.folder-count {
  background: #edf2f8;
  padding: 2px 8px;
  border-radius: 10px;
  font-size: 12px;
  color: #697791;
}

/* 知识库总览 KPI 卡片 */
.kpi-grid {
  display: grid;
  grid-template-columns: repeat(4, 1fr);
  gap: 10px;
}

.kpi-card {
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  padding: 16px 12px;
  background: #f7f9fc;
  border-radius: 8px;
  border: 1px solid #e7edf6;
  text-align: center;
  gap: 6px;
}

.kpi-icon-wrapper {
  width: 40px;
  height: 40px;
  border-radius: 10px;
  background: #eaf2ff;
  display: flex;
  align-items: center;
  justify-content: center;
  &.kpi-green-bg { background: #e8f8ef; }
  &.kpi-purple-bg { background: #f0ecff; }
  &.kpi-orange-bg { background: #fff4df; }
}

.kpi-icon {
  font-size: 20px;
  color: #1677ff;
  .kpi-green-bg & { color: #20b26b; }
  .kpi-purple-bg & { color: #722ed1; }
  .kpi-orange-bg & { color: #fa8c16; }
}

.kpi-label {
  font-size: 12px;
  color: #697791;
  white-space: nowrap;
}

.kpi-num {
  font-size: 24px;
  font-weight: 700;
  color: #0f1f3d;
  line-height: 1.2;
}

.kpi-delta {
  font-size: 12px;
  color: #52c41a;
  &.positive { color: #52c41a; }
  &.negative { color: #ff4d4f; }
}

/* 存储空间 */
.storage-section {
  margin-top: 20px;
  padding: 20px;
  background: #f8fafc;
  border-radius: 12px;
  border: 1px solid #e7edf6;
}

.storage-header {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 14px;
  font-weight: 500;
  color: #0f1f3d;
  margin-bottom: 16px;
}

.storage-main {
  display: flex;
  align-items: baseline;
  gap: 6px;
  margin-bottom: 12px;
}

.usage-value {
  font-size: 28px;
  font-weight: 700;
  color: #1677ff;
}

.usage-total {
  font-size: 14px;
  color: #697791;
}

.storage-percent {
  margin-left: auto;
  font-size: 16px;
  font-weight: 600;
  color: #52c41a;
}

.storage-bar {
  height: 8px;
  background: #e7edf6;
  border-radius: 4px;
  overflow: hidden;
  margin-bottom: 16px;
}

.bar-fill {
  display: block;
  height: 100%;
  background: linear-gradient(90deg, #1677ff, #40a9ff);
  border-radius: 4px;
  transition: width 0.6s ease;
}

.storage-details {
  display: flex;
  flex-direction: column;
  gap: 10px;
  margin-bottom: 16px;
}

.storage-item {
  display: flex;
  align-items: center;
  gap: 10px;
}

.item-icon {
  width: 24px;
  height: 24px;
  border-radius: 6px;
  display: flex;
  align-items: center;
  justify-content: center;
  &.doc-icon { background: #eaf2ff; }
  &.vector-icon { background: #f0ecff; }
  &.other-icon { background: #f1f5f9; }
}

.item-label {
  flex: 1;
  font-size: 13px;
  color: #45536d;
}

.item-value {
  font-size: 13px;
  font-weight: 600;
  color: #0f1f3d;
}

.storage-btn {
  width: 100%;
  height: 36px;
  border-radius: 8px;
  font-size: 13px;
}

/* 表格内的状态标签 */
.status-tag {
  display: inline-block;
  padding: 3px 10px;
  border-radius: 4px;
  font-size: 12px;
  font-weight: 500;
}

.tag-blue { background: #eaf2ff; color: #1677ff; }
.tag-green { background: #e7f8ef; color: #20a866; }
.tag-gray { background: #edf2f8; color: #697791; }
.tag-orange { background: #fff6e6; color: #d98400; }

.kb-name-wrap {
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.kb-desc {
  font-size: 12px;
  color: #697791;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.hit-cell {
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.progress-mini {
  height: 6px;
  background: #edf2f8;
  border-radius: 3px;
  overflow: hidden;
  span { 
    display: block; 
    height: 100%; 
    background: linear-gradient(90deg, #1677ff, #40a9ff); 
    border-radius: 3px; 
  }
}

/* 文档类型分布 - 环形图 */
.donut-container {
  display: flex;
  align-items: center;
  gap: 20px;
  padding: 10px 0;
}

.donut {
  width: 90px;
  height: 90px;
  border-radius: 50%;
  display: flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;
  position: relative;
  &:before { display: none !important; }
}

.donut-inner {
  width: 54px;
  height: 54px;
  border-radius: 50%;
  background: #fff;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  position: relative;
  z-index: 1;
  box-shadow: 0 1px 4px rgba(0,0,0,0.08);
}

.donut-num {
  font-size: 18px;
  font-weight: 700;
  color: #1677ff;
}

.donut-label {
  font-size: 11px;
  color: #697791;
  font-weight: 500;
}

.donut-legend { flex: 1; }

.legend-row {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 13px;
  color: #45536d;
  margin-bottom: 8px;
  .dot {
    width: 10px;
    height: 10px;
    border-radius: 50%;
    background: var(--primary);
    &.red { background: var(--red); }
    &.orange { background: var(--orange); }
    &.green { background: var(--green); }
    &.cyan { background: #0ea5e9; }
    &.purple { background: var(--purple); }
  }
  b { margin-left: auto; color: #0f1f3d; font-size: 13px; font-weight: 600; }
}

/* 命中率趋势 */
.chart-header {
  display: flex;
  align-items: baseline;
  gap: 8px;
  margin-bottom: 10px;
}

.chart-value {
  font-size: 24px;
  font-weight: 700;
  color: #1677ff;
}

.chart-label {
  font-size: 13px;
  color: #697791;
}

.trend-chart {
  width: 100%;
  height: 160px;
}

/* 检索配置 */
.config-list {
  display: flex;
  flex-direction: column;
  gap: 12px;
  padding: 4px 0;
}

.config-item {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 8px 0;
}

.config-label {
  flex: 1;
  font-size: 13px;
  color: #45536d;
}

.config-value {
  font-size: 13px;
  font-weight: 600;
  color: #0f1f3d;
}

/* 快捷操作 */
.quick-grid {
  display: grid;
  grid-template-columns: repeat(2, 1fr);
  gap: 12px;
  padding: 4px 0;
}

.quick-item {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 8px;
  padding: 18px 12px;
  background: #f7f9fc;
  border: 1px solid #e7edf6;
  border-radius: 10px;
  cursor: pointer;
  transition: all 0.25s ease;
  &:hover { 
    background: #eaf2ff;
    border-color: #8bbdff;
    transform: translateY(-2px);
  }
}

.quick-icon {
  font-size: 20px;
  color: #697791;
  .quick-item:hover & { color: #1677ff; }
}

.quick-label {
  font-size: 13px;
  color: #45536d;
  .quick-item:hover & { color: #1677ff; }
}

.muted { color: #697791; }

.progress-cell {
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.progress-text {
  font-weight: 500;
}

.progress-detail {
  display: flex;
  justify-content: space-between;
  align-items: center;
}

.progress-step {
  color: #8b9ab4;
}

.small { font-size: 12px; }

.mb12 { margin-bottom: 12px; }

.tab-count {
  display: inline-block;
  background: #edf2f8;
  padding: 1px 8px;
  border-radius: 10px;
  font-size: 12px;
  color: #697791;
  margin-left: 4px;
}

.plan-box {
  padding: 14px;
  background: #f7f9fc;
  border: 1px solid #e7edf6;
  border-radius: 8px;
  margin-bottom: 10px;
}

.conv-title {
  display: flex;
  justify-content: space-between;
  align-items: center;
  font-size: 14px;
  color: #0f1f3d;
}

@media (max-width: 1400px) {
  .knowledge-layout { grid-template-columns: 260px minmax(0, 1fr) 280px; }
}

@media (max-width: 1300px) {
  .kpi-grid { grid-template-columns: repeat(2, 1fr); }
}

@media (max-width: 1200px) {
  .knowledge-layout { grid-template-columns: 1fr; }
  .knowledge-sidebar { order: 1; }
  main { order: 2; }
  .side-list {
    order: 3;
    flex-direction: row;
    flex-wrap: wrap;
    > .el-card { flex: 1; min-width: 280px; }
  }
}

@media (max-width: 768px) {
  .kpi-grid { grid-template-columns: 1fr; }
  .kpi-body { flex-direction: column; text-align: center; }
}
</style>