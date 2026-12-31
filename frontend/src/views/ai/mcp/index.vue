<template>
  <ContentWrap>
    <el-form class="-mb-15px" :model="queryParams" ref="queryFormRef" :inline="true" label-width="68px">
      <el-form-item label="连接名" prop="name">
        <el-input v-model="queryParams.name" placeholder="请输入连接名" clearable class="!w-200px" @keyup.enter="handleQuery" />
      </el-form-item>
      <el-form-item label="是否启用" prop="enabled">
        <el-select v-model="queryParams.enabled" placeholder="全部" clearable class="!w-140px">
          <el-option label="已启用" :value="true" />
          <el-option label="未启用" :value="false" />
        </el-select>
      </el-form-item>
      <el-form-item label="状态" prop="status">
        <el-select v-model="queryParams.status" placeholder="全部" clearable class="!w-140px">
          <el-option v-for="item in STATUS_OPTIONS" :key="item.value" :label="item.label" :value="item.value" />
        </el-select>
      </el-form-item>
      <el-form-item>
        <el-button @click="handleQuery"><Icon icon="ep:search" class="mr-5px" /> 搜索</el-button>
        <el-button @click="resetQuery"><Icon icon="ep:refresh" class="mr-5px" /> 重置</el-button>
        <el-button type="primary" plain @click="openForm('create')" v-hasPermi="['ai:mcp-client:create']">
          <Icon icon="ep:plus" class="mr-5px" /> 新增
        </el-button>
        <el-button type="success" plain @click="openImport" v-hasPermi="['ai:mcp-client:create']">
          <Icon icon="ep:upload" class="mr-5px" /> 批量导入
        </el-button>
      </el-form-item>
    </el-form>
    <el-alert
      class="mt-10px"
      type="info"
      :closable="false"
      show-icon
      title="这里的连接是运行期的：启用即建连、停用会等在途回答结束后再断开；只有已启用的连接才会出现在角色下拉里。"
    />
  </ContentWrap>

  <ContentWrap>
    <el-table v-loading="loading" :data="list" :stripe="true" :show-overflow-tooltip="true">
      <el-table-column label="连接名" prop="name" min-width="150px" />
      <el-table-column label="显示名" prop="displayName" min-width="120px" />
      <el-table-column label="传输" width="120px" align="center">
        <template #default="scope">
          <el-tag size="small">{{ scope.row.transport || '-' }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column label="地址 / 命令" prop="target" min-width="220px" />
      <el-table-column label="状态" width="130px" align="center">
        <template #default="scope">
          <el-tag :type="statusTagType(scope.row.status)" size="small">
            {{ statusLabel(scope.row.status) }}
          </el-tag>
          <div v-if="scope.row.lastError" class="text-12px text-[var(--el-color-danger)] cursor-pointer" @click="showError('连接失败原因', scope.row.lastError)">
            {{ shortError(scope.row.lastError) }}
          </div>
        </template>
      </el-table-column>
      <el-table-column label="启用" width="90px" align="center">
        <template #default="scope">
          <el-switch
            :model-value="scope.row.enabled"
            :loading="scope.row._switching"
            @change="(val) => handleToggle(scope.row, Boolean(val))"
            v-hasPermi="['ai:mcp-client:enable']"
          />
        </template>
      </el-table-column>
      <el-table-column label="工具数" width="90px" align="center">
        <template #default="scope">
          <el-link type="primary" @click="openTools(scope.row)">{{ scope.row.toolCount || 0 }}</el-link>
        </template>
      </el-table-column>
      <el-table-column label="最近测试" width="170px" align="center">
        <template #default="scope">
          <span v-if="scope.row.lastTestTime">
            {{ formatDate(scope.row.lastTestTime, 'YYYY-MM-DD HH:mm:ss') }}
            <span class="text-12px text-gray-500">({{ scope.row.lastTestCostMs }}ms)</span>
          </span>
          <span v-else class="text-gray-400">未测试</span>
        </template>
      </el-table-column>
      <el-table-column label="操作" width="300px" align="center" fixed="right">
        <template #default="scope">
          <el-button link type="primary" :loading="scope.row._testing" @click="handleTest(scope.row)" v-hasPermi="['ai:mcp-client:test']">
            测试
          </el-button>
          <el-button link type="primary" @click="openTools(scope.row)" v-hasPermi="['ai:mcp-client:query']">工具</el-button>
          <el-button link type="primary" @click="openRoles(scope.row)" v-hasPermi="['ai:mcp-client:query']">角色</el-button>
          <el-button link type="primary" @click="openForm('update', scope.row.id)" v-hasPermi="['ai:mcp-client:update']">编辑</el-button>
          <el-button link type="danger" @click="handleDelete(scope.row)" v-hasPermi="['ai:mcp-client:delete']">删除</el-button>
        </template>
      </el-table-column>
    </el-table>

    <!-- 失败原因：完整文本 + 可复制 -->
    <el-dialog v-model="errorVisible" :title="errorTitle" width="720px" append-to-body>
      <pre class="m-0 max-h-[52vh] overflow-auto whitespace-pre-wrap break-all font-mono text-12px leading-6 rounded p-3 bg-[var(--el-fill-color-light)]">{{ errorDetail }}</pre>
      <template #footer>
        <el-button @click="errorVisible = false">关闭</el-button>
        <el-button type="primary" @click="copyError">复制全文</el-button>
      </template>
    </el-dialog>
    <Pagination :total="total" v-model:page="queryParams.pageNo" v-model:limit="queryParams.pageSize" @pagination="getList" />
  </ContentWrap>

  <!-- 新增 / 编辑 -->
  <el-drawer v-model="formVisible" :title="formTitle" size="640px" destroy-on-close>
    <el-form ref="formRef" :model="formData" :rules="formRules" label-width="90px" v-loading="formLoading">
      <el-form-item label="连接名" prop="name">
        <el-input v-model="formData.name" placeholder="唯一，建议 系统-用途，例如 starPivot-mes-mcp" />
        <div class="text-12px text-gray-500">只能字母、数字、下划线、中划线；出现在日志与工具来源里。</div>
      </el-form-item>
      <el-form-item label="显示名" prop="displayName">
        <el-input v-model="formData.displayName" placeholder="留空则与连接名一致" />
      </el-form-item>
      <el-form-item label="连接配置" prop="configJson">
        <div class="w-1/1">
          <el-input
            v-model="formData.configJson"
            type="textarea"
            :rows="12"
            spellcheck="false"
            placeholder='{"mcpServers":{"starPivot-mes-mcp":{"type":"sse","url":"http://127.0.0.1:48090","sseEndpoint":"/sse","timeoutSeconds":10}}}'
          />
          <div class="mt-6px flex items-center gap-8px">
            <el-button size="small" @click="formatJson">格式化</el-button>
            <el-button size="small" @click="pasteJson">从剪贴板粘贴</el-button>
            <el-button size="small" :loading="testing" @click="testCurrentConfig">测试连接</el-button>
            <span v-if="testResult" :class="testResult.ok ? 'text-[var(--el-color-success)]' : 'text-[var(--el-color-danger)]'">
              {{ testResult.ok ? `连通，${testResult.toolCount} 个工具，${testResult.costMs}ms` : `失败：${testResult.errorType || '建连失败'}` }}
            </span>
            <el-button v-if="testResult && !testResult.ok" size="small" link type="primary" @click="showError(`连接失败 · ${testResult.errorType || '建连失败'}`, testResult.error || '')">
              详情
            </el-button>
          </div>
          <div class="mt-6px text-12px text-gray-500">
            支持 stdio（command/args/env）、sse（url + sseEndpoint）、streamable-http（url），type 可省略按字段推断；
            timeoutSeconds 可省略，默认 10 秒（建连握手也用它）。stdio 只允许 java / node / npx / python / uvx / deno 这类解释器。
          </div>
        </div>
      </el-form-item>
      <el-form-item label="排序" prop="sort">
        <el-input-number v-model="formData.sort" :min="0" class="!w-1/1" />
      </el-form-item>
      <el-form-item label="备注" prop="remark">
        <el-input v-model="formData.remark" placeholder="可选，例如负责人或数据边界" />
      </el-form-item>
    </el-form>
    <template #footer>
      <el-button @click="formVisible = false">取 消</el-button>
      <el-button type="primary" :loading="formLoading" @click="submitForm">确 定</el-button>
    </template>
  </el-drawer>

  <!-- 工具清单 -->
  <el-dialog v-model="toolsVisible" :title="`工具清单 - ${currentRow?.displayName || currentRow?.name || ''}`" width="900px">
    <div class="mb-8px flex justify-between items-center">
      <span class="text-12px text-gray-500">共 {{ tools.length }} 个；名称应全部是查询语义。</span>
      <el-button size="small" :loading="toolsLoading" @click="refreshTools">重新拉取</el-button>
    </div>
    <el-table v-loading="toolsLoading" :data="tools" max-height="480">
      <el-table-column label="工具名" prop="name" width="240px" />
      <el-table-column label="描述" prop="description" show-overflow-tooltip />
    </el-table>
  </el-dialog>

  <!-- 角色绑定 -->
  <el-dialog v-model="rolesVisible" :title="`引用角色 - ${currentRow?.displayName || currentRow?.name || ''}`" width="520px">
    <el-alert
      v-if="!currentRow?.enabled"
      type="warning"
      :closable="false"
      show-icon
      title="该项未启用，不能绑定角色。"
      class="mb-10px"
    />
    <el-select v-model="selectedRoleIds" multiple filterable placeholder="选择引用该连接的聊天角色" class="!w-1/1" :disabled="!currentRow?.enabled">
      <el-option v-for="role in roleOptions" :key="role.id" :label="role.name" :value="role.id" />
    </el-select>
    <template #footer>
      <el-button @click="rolesVisible = false">取 消</el-button>
      <el-button type="primary" :disabled="!currentRow?.enabled" :loading="rolesSaving" @click="saveRoles">保 存</el-button>
    </template>
  </el-dialog>

  <!-- 批量导入 -->
  <el-dialog v-model="importVisible" title="批量导入 mcpServers" width="640px">
    <el-input v-model="importJson" type="textarea" :rows="12" placeholder='{"mcpServers":{...}}' />
    <el-checkbox v-model="importOverwrite" class="mt-8px">同名时覆盖（已启用的不会被覆盖）</el-checkbox>
    <template #footer>
      <el-button @click="importVisible = false">取 消</el-button>
      <el-button type="primary" :loading="importLoading" @click="doImport">导 入</el-button>
    </template>
  </el-dialog>
</template>

<script setup lang="ts">
import { McpClientApi, McpToolVO } from '@/api/ai/mcpClient'
import { ChatRoleApi } from '@/api/ai/model/chatRole'
import { formatDate } from '@/utils/formatTime'

defineOptions({ name: 'AiMcpClient' })

const message = useMessage()
const { t } = useI18n()

const STATUS_OPTIONS = [
  { label: '未测试', value: 'UNTESTED' },
  { label: '正常', value: 'OK' },
  { label: '失败', value: 'FAILED' },
  { label: '异常', value: 'DEGRADED' },
  { label: '排空中', value: 'DRAINING' }
]

const loading = ref(false)
const list = ref<any[]>([])
const total = ref(0)
const queryParams = reactive({ pageNo: 1, pageSize: 10, name: undefined, enabled: undefined, status: undefined })
const queryFormRef = ref()

const getList = async () => {
  loading.value = true
  try {
    const data = await McpClientApi.getPage(queryParams)
    list.value = data.list
    total.value = data.total
  } finally {
    loading.value = false
  }
}
const handleQuery = () => {
  queryParams.pageNo = 1
  getList()
}
const resetQuery = () => {
  queryFormRef.value.resetFields()
  handleQuery()
}

const statusLabel = (status?: string) =>
  STATUS_OPTIONS.find((item) => item.value === status)?.label || status || '-'
const statusTagType = (status?: string) => {
  if (status === 'OK') return 'success'
  if (status === 'FAILED') return 'danger'
  if (status === 'DEGRADED') return 'warning'
  if (status === 'DRAINING') return 'info'
  return 'info'
}
const shortError = (text?: string) => (text && text.length > 24 ? text.slice(0, 24) + '…' : text)

// 失败原因弹窗：表格里只挂一行摘要，完整异常链、根因与抛出位置在这里看
const errorVisible = ref(false)
const errorTitle = ref('失败原因')
const errorDetail = ref('')
const showError = (title: string, detail?: string) => {
  errorTitle.value = title
  errorDetail.value = detail || '（后端没有返回错误详情）'
  errorVisible.value = true
}
const copyError = async () => {
  try {
    await navigator.clipboard.writeText(errorDetail.value)
    message.success('已复制')
  } catch {
    message.error('复制失败，请手动选中文本')
  }
}

// ========== 表单 ==========
const formVisible = ref(false)
const formTitle = ref('')
const formLoading = ref(false)
const formRef = ref()
const testing = ref(false)
const testResult = ref<any>(null)
const formData = ref<any>({})
const formRules = reactive({
  name: [{ required: true, message: '连接名不能为空', trigger: 'blur' }],
  configJson: [{ required: true, message: '连接配置不能为空', trigger: 'blur' }]
})

const openForm = async (type: string, id?: number) => {
  formVisible.value = true
  formTitle.value = type === 'create' ? '新增 MCP 客户端' : '编辑 MCP 客户端'
  testResult.value = null
  formData.value = {
    id: undefined,
    name: undefined,
    displayName: undefined,
    configJson:
      '{\n  "mcpServers": {\n    "starPivot-mes-mcp": {\n      "type": "sse",\n      "url": "http://127.0.0.1:48090",\n      "sseEndpoint": "/sse",\n      "timeoutSeconds": 10\n    }\n  }\n}',
    sort: 0,
    remark: undefined
  }
  if (id) {
    formLoading.value = true
    try {
      formData.value = await McpClientApi.get(id)
    } finally {
      formLoading.value = false
    }
  }
}

const formatJson = () => {
  try {
    formData.value.configJson = JSON.stringify(JSON.parse(formData.value.configJson), null, 2)
  } catch (e: any) {
    message.error('JSON 格式有误：' + e.message)
  }
}

const pasteJson = async () => {
  try {
    const text = await navigator.clipboard.readText()
    JSON.parse(text)
    formData.value.configJson = JSON.stringify(JSON.parse(text), null, 2)
    message.success('已从剪贴板粘贴并格式化')
  } catch (e: any) {
    message.error('剪贴板内容不是合法 JSON，或浏览器未授权')
  }
}

const testCurrentConfig = async () => {
  testing.value = true
  try {
    testResult.value = await McpClientApi.testConfig(formData.value.configJson)
    if (testResult.value.ok) {
      message.success(`连通，${testResult.value.toolCount} 个工具，${testResult.value.costMs}ms`)
    } else {
      showError(`连接失败 · ${testResult.value.errorType || '建连失败'}`, testResult.value.error || '')
    }
  } finally {
    testing.value = false
  }
}

const submitForm = async () => {
  await formRef.value.validate()
  formLoading.value = true
  try {
    if (formData.value.id) {
      await McpClientApi.update(formData.value)
      message.success(t('common.updateSuccess'))
    } else {
      await McpClientApi.create(formData.value)
      message.success(t('common.createSuccess'))
    }
    formVisible.value = false
    await getList()
  } finally {
    formLoading.value = false
  }
}

// ========== 测试 / 启停 / 删除 ==========
const handleTest = async (row: any) => {
  row._testing = true
  try {
    const result = await McpClientApi.test(row.id)
    if (result.ok) {
      message.success(`连通，${result.toolCount} 个工具，${result.costMs}ms`)
    } else {
      showError(`连接失败 · ${result.errorType || '建连失败'}`, result.error || '')
    }
    await getList()
  } finally {
    row._testing = false
  }
}

const handleToggle = async (row: any, value: boolean) => {
  row._switching = true
  try {
    if (value) {
      try {
        await McpClientApi.enable(row.id)
        message.success('已启用')
      } catch (e: any) {
        // 后端错误码只回一行摘要；完整原因已写进该行的 last_error，刷新后弹出来看
        await getList()
        const latest = (list.value as any[]).find((item) => item.id === row.id)
        showError('启用失败（连接未打通）', latest?.lastError || e?.msg || e?.message || '')
        return
      }
    } else {
      await message.confirm('停用会先等在途回答结束（最长 30 秒）再断开，确认停用吗？')
      await McpClientApi.disable(row.id)
      message.success('已停用')
    }
    await getList()
  } catch (e) {
  } finally {
    row._switching = false
  }
}

const handleDelete = async (row: any) => {
  try {
    await message.delConfirm()
    await McpClientApi.remove(row.id)
    message.success(t('common.delSuccess'))
    await getList()
  } catch {}
}

// ========== 工具 ==========
const toolsVisible = ref(false)
const toolsLoading = ref(false)
const tools = ref<McpToolVO[]>([])
const currentRow = ref<any>(null)

const openTools = async (row: any) => {
  currentRow.value = row
  toolsVisible.value = true
  toolsLoading.value = true
  try {
    tools.value = await McpClientApi.getTools(row.id)
  } finally {
    toolsLoading.value = false
  }
}
const refreshTools = async () => {
  toolsLoading.value = true
  try {
    tools.value = await McpClientApi.refreshTools(currentRow.value.id)
    message.success(`已刷新，共 ${tools.value.length} 个工具`)
    await getList()
  } finally {
    toolsLoading.value = false
  }
}

// ========== 角色 ==========
const rolesVisible = ref(false)
const rolesSaving = ref(false)
const roleOptions = ref<any[]>([])
const selectedRoleIds = ref<number[]>([])

const openRoles = async (row: any) => {
  currentRow.value = row
  rolesVisible.value = true
  const page = await ChatRoleApi.getChatRolePage({ pageNo: 1, pageSize: 100 })
  roleOptions.value = page.list
  const roles = await McpClientApi.getRoles(row.id)
  selectedRoleIds.value = roles.map((item: any) => item.id)
}

const saveRoles = async () => {
  rolesSaving.value = true
  try {
    await McpClientApi.assignRoles(currentRow.value.id, selectedRoleIds.value)
    message.success('已保存')
    rolesVisible.value = false
  } finally {
    rolesSaving.value = false
  }
}

// ========== 导入 ==========
const importVisible = ref(false)
const importJson = ref('')
const importOverwrite = ref(false)
const importLoading = ref(false)

const openImport = () => {
  importJson.value = '{\n  "mcpServers": {}\n}'
  importOverwrite.value = false
  importVisible.value = true
}
const doImport = async () => {
  importLoading.value = true
  try {
    const count = await McpClientApi.importConfig(importJson.value, importOverwrite.value)
    message.success(`已导入 ${count} 个连接（均为未启用）`)
    importVisible.value = false
    await getList()
  } finally {
    importLoading.value = false
  }
}

onMounted(() => {
  getList()
})
</script>
