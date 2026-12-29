<template>
  <div class="agent-form-page">
    <page-header :title="pageTitle">
      <el-button @click="handleBack">{{ t('agent.form.back') }}</el-button>
    </page-header>

    <el-card v-loading="loading">
      <el-form ref="formRef" :model="formData" :rules="formRules" :validate-on-rule-change="false" label-width="120px">
        <el-divider content-position="left">{{ t('agent.form.basicInfo') }}</el-divider>

        <el-form-item :label="t('agent.name')" prop="agentName">
          <el-input v-model="formData.agentName" :placeholder="t('agent.form.namePlaceholder')" />
        </el-form-item>

        <el-form-item :label="t('agent.type')" prop="agentType">
          <el-select v-model="formData.agentType" :placeholder="t('agent.form.typePlaceholder')" style="width: 100%">
            <el-option label="ReAct" value="ReAct">
              <span>ReAct</span>
              <span style="color: var(--lumina-text-muted); font-size: 12px; margin-left: 10px">
                {{ t('agent.form.typeReactDesc') }}
              </span>
            </el-option>
            <el-option label="Simple" value="simple">
              <span>Simple</span>
              <span style="color: var(--lumina-text-muted); font-size: 12px; margin-left: 10px">
                {{ t('agent.form.typeSimpleDesc') }}
              </span>
            </el-option>
            <el-option label="Tool" value="tool">
              <span>Tool</span>
              <span style="color: var(--lumina-text-muted); font-size: 12px; margin-left: 10px">
                {{ t('agent.form.typeToolDesc') }}
              </span>
            </el-option>
            <el-option label="PlanAndExecute" value="PlanAndExecute">
              <span>PlanAndExecute</span>
              <span style="color: var(--lumina-text-muted); font-size: 12px; margin-left: 10px">
                {{ t('agent.form.typePlanDesc') }}
              </span>
            </el-option>
          </el-select>
        </el-form-item>

        <el-form-item :label="t('agent.runtimePrompt')">
          <div v-loading="promptLoading" class="prompt-preview">
            <template v-if="currentPrompt">
              <div class="prompt-preview__header">
                <el-tag type="success" size="small">{{ t('agent.promptActive') }}</el-tag>
                <span>{{ currentPrompt.name }} v{{ currentPrompt.version }}</span>
              </div>
              <div class="prompt-preview__desc">
                {{ currentPrompt.description || t('agent.form.noDescription') }}
              </div>
              <el-input :model-value="currentPrompt.content" type="textarea" :rows="4" readonly />
            </template>
            <template v-else>
              <div class="prompt-preview__header">
                <el-tag type="info" size="small">{{ t('agent.promptFallback') }}</el-tag>
                <span>prompts/{{ promptName }}.txt</span>
              </div>
              <div class="prompt-preview__desc">
                {{ t('agent.form.promptNotFound', { name: promptName }) }}
              </div>
            </template>
          </div>
        </el-form-item>

        <el-form-item :label="t('agent.description')" prop="description">
          <el-input
            v-model="formData.description"
            type="textarea"
            :rows="3"
            :placeholder="t('agent.form.descriptionPlaceholder')"
          />
        </el-form-item>

        <el-divider content-position="left">{{ t('agent.form.llmConfig') }}</el-divider>

        <!-- 模型来源：继承全局默认（不保存专属配置，随全局配置一起变）或为这个 Agent 单独配置 -->
        <el-form-item>
          <div class="llm-source">
            <el-switch
              v-model="inheritGlobalLlm"
              :active-text="t('agent.form.inheritGlobalLlm')"
              data-testid="inherit-global-llm"
            />
            <div class="form-tip" data-testid="inherit-global-tip">{{ inheritTip }}</div>
          </div>
        </el-form-item>

        <el-form-item v-if="inheritGlobalLlm && modelDefaults" data-testid="global-llm-summary">
          <dl class="llm-summary">
            <dt>{{ t('agent.form.provider') }}</dt>
            <dd>{{ providerLabel(modelDefaults.modelType) }}</dd>
            <dt>{{ t('agent.form.modelName') }}</dt>
            <dd class="is-mono">{{ modelDefaults.modelName || '—' }}</dd>
            <dt>{{ t('agent.form.baseUrl') }}</dt>
            <dd>{{ modelDefaults.baseUrl || t('agent.form.globalDefaultBaseUrl') }}</dd>
            <dt>{{ t('agent.form.apiKey') }}</dt>
            <dd>
              <el-tag size="small" effect="plain" :type="modelDefaults.apiKeyConfigured ? 'success' : 'danger'">
                {{ modelDefaults.apiKeyConfigured ? t('agent.form.globalKeyConfigured') : t('agent.form.globalKeyMissing') }}
              </el-tag>
            </dd>
          </dl>
        </el-form-item>
        <el-alert
          v-if="inheritGlobalLlm && modelDefaults && !modelDefaults.apiKeyConfigured"
          class="llm-warning"
          type="warning"
          show-icon
          :closable="false"
          :title="t('agent.form.globalLlmMissing')"
        />

        <template v-if="!inheritGlobalLlm">
        <el-form-item :label="t('agent.form.provider')" prop="llmConfig.provider">
          <el-select
            v-model="formData.llmConfig.provider"
            :placeholder="t('agent.form.providerPlaceholder')"
            style="width: 100%"
          >
            <el-option v-for="option in PROVIDER_OPTIONS" :key="option.value" :label="t(option.labelKey)" :value="option.value" />
          </el-select>
        </el-form-item>

        <el-form-item :label="t('agent.form.modelName')" prop="llmConfig.modelName">
          <el-input
            v-model="formData.llmConfig.modelName"
            :placeholder="t('agent.form.modelNamePlaceholder')"
          />
        </el-form-item>

        <el-form-item :label="t('agent.form.apiKey')" prop="llmConfig.apiKey">
          <el-input
            v-model="formData.llmConfig.apiKey"
            type="password"
            :placeholder="isEdit ? t('agent.form.apiKeyKeep') : t('agent.form.apiKeyPlaceholder')"
            show-password
          />
        </el-form-item>

        <el-form-item :label="t('agent.form.baseUrl')" prop="llmConfig.baseUrl">
          <el-input
            v-model="formData.llmConfig.baseUrl"
            :placeholder="t('agent.form.baseUrlPlaceholder')"
          />
        </el-form-item>

        <el-form-item :label="t('agent.form.temperature')" prop="llmConfig.temperature">
          <el-slider
            v-model="formData.llmConfig.temperature"
            :min="0"
            :max="2"
            :step="0.1"
            :marks="{ 0: t('agent.form.tempPrecise'), 1: t('agent.form.tempBalanced'), 2: t('agent.form.tempCreative') }"
            show-stops
          />
        </el-form-item>

        <el-form-item :label="t('agent.form.maxTokens')" prop="llmConfig.maxTokens">
          <el-input-number
            v-model="formData.llmConfig.maxTokens"
            :min="1"
            :max="128000"
            :step="1000"
            style="width: 100%"
          />
        </el-form-item>

        <el-form-item :label="t('agent.form.topP')">
          <el-slider
            v-model="formData.llmConfig.topP"
            :min="0"
            :max="1"
            :step="0.05"
            show-input
            :show-input-controls="false"
          />
        </el-form-item>

        <el-form-item :label="t('agent.form.frequencyPenalty')">
          <el-slider
            v-model="formData.llmConfig.frequencyPenalty"
            :min="-2"
            :max="2"
            :step="0.1"
            show-input
            :show-input-controls="false"
          />
        </el-form-item>

        <el-form-item :label="t('agent.form.presencePenalty')">
          <el-slider
            v-model="formData.llmConfig.presencePenalty"
            :min="-2"
            :max="2"
            :step="0.1"
            show-input
            :show-input-controls="false"
          />
        </el-form-item>

        <!-- Provider Failover 配置：主 Provider 因网络 / 限流失败时按顺序切换（同步与流式执行都生效） -->
        <el-divider content-position="left">{{ t('agent.form.failoverConfig') }}</el-divider>
        <div class="form-tip form-tip--section">{{ t('agent.form.failoverTip') }}</div>
        <div v-for="(fp, i) in formData.llmConfig.fallbackProviders" :key="i" class="fallback-item" data-testid="fallback-item">
          <div class="fallback-item__header">
            <span class="fallback-item__title">{{ t('agent.form.fallbackTitle', { n: i + 1 }) }}</span>
            <el-button link type="danger" @click="removeFallbackProvider(i)">
              <el-icon><Delete /></el-icon>{{ t('common.delete') }}
            </el-button>
          </div>
          <el-form-item :label="t('agent.form.provider')">
            <el-select v-model="fp.modelType" :placeholder="t('agent.form.providerPlaceholder')" style="width: 100%">
              <el-option v-for="option in PROVIDER_OPTIONS" :key="option.value" :label="t(option.labelKey)" :value="option.value" />
            </el-select>
          </el-form-item>
          <el-form-item :label="t('agent.form.modelName')">
            <el-input v-model="fp.modelName" :placeholder="t('agent.form.modelNamePlaceholder')" />
          </el-form-item>
          <el-form-item :label="t('agent.form.apiKey')">
            <el-input v-model="fp.apiKey" type="password" show-password :placeholder="t('agent.form.fallbackKeyPlaceholder')" />
          </el-form-item>
          <el-form-item :label="t('agent.form.baseUrl')">
            <el-input v-model="fp.baseUrl" :placeholder="t('agent.form.baseUrlPlaceholder')" />
          </el-form-item>
        </div>
        <el-form-item>
          <el-button
            text
            data-testid="add-fallback"
            :disabled="formData.llmConfig.fallbackProviders.length >= MAX_FALLBACK_PROVIDERS"
            @click="addFallbackProvider"
          >
            <el-icon><Plus /></el-icon>{{ t('agent.form.addFallback') }}
          </el-button>
          <span v-if="formData.llmConfig.fallbackProviders.length >= MAX_FALLBACK_PROVIDERS" class="form-tip">
            {{ t('agent.form.fallbackLimit', { max: MAX_FALLBACK_PROVIDERS }) }}
          </span>
        </el-form-item>
        </template>

        <el-divider content-position="left">{{ t('agent.form.toolConfig') }}</el-divider>

        <el-form-item :label="t('agent.form.availableTools')">
          <el-checkbox-group v-model="selectedTools">
            <!-- 与具体的工具互斥：勾上它 = 一个工具都不注册（空白名单在后端的含义是"全部工具"，表达不了"不要"） -->
            <el-checkbox :value="NO_TOOLS" data-testid="no-tools-option">
              <div style="margin-left: 8px">
                <div>{{ t('agent.form.noTools') }}</div>
                <div style="color: var(--lumina-text-muted); font-size: 12px">{{ t('agent.form.noToolsHint') }}</div>
              </div>
            </el-checkbox>
            <el-checkbox
              v-for="tool in availableTools"
              :key="tool.name"
              :label="tool.name"
              :value="tool.name"
              :disabled="noToolsSelected"
            >
              <div style="margin-left: 8px">
                <div>{{ tool.label }}</div>
                <div style="color: var(--lumina-text-muted); font-size: 12px">{{ tool.description }}</div>
              </div>
            </el-checkbox>
          </el-checkbox-group>
        </el-form-item>

        <el-divider content-position="left">{{ t('agent.form.knowledgeMount') }}</el-divider>

        <el-form-item :label="t('agent.form.linkedKnowledge')">
          <el-select
            v-model="selectedKbIds"
            multiple
            filterable
            :placeholder="t('common.pleaseSelect')"
            style="width: 100%"
          >
            <el-option
              v-for="kb in availableKbs"
              :key="kb.id"
              :label="kb.name"
              :value="kb.id"
            />
          </el-select>
          <div v-if="availableKbs.length === 0" class="form-tip">
            {{ t('agent.form.noKnowledge') }}
          </div>
        </el-form-item>

        <el-divider content-position="left">{{ t('agent.form.advancedConfig') }}</el-divider>

        <el-form-item :label="t('agent.form.rateLimit')">
          <el-input-number
            v-model="formData.rateLimit"
            :min="0"
            :max="10000"
            :step="10"
            style="width: 100%"
          />
          <div class="form-tip">{{ t('agent.form.rateLimitTip') }}</div>
        </el-form-item>

        <el-form-item :label="t('agent.form.maxConcurrent')">
          <el-input-number
            v-model="formData.maxConcurrent"
            :min="0"
            :max="100"
            style="width: 100%"
          />
          <div class="form-tip">{{ t('agent.form.maxConcurrentTip') }}</div>
        </el-form-item>

        <el-form-item>
          <el-button type="primary" :loading="submitting" @click="handleSubmit">
            {{ isEdit ? t('agent.form.updateBtn') : t('agent.form.createBtn') }}
          </el-button>
          <el-button @click="handleBack">{{ t('common.cancel') }}</el-button>
        </el-form-item>
      </el-form>
    </el-card>
  </div>
</template>

<script setup lang="ts">

defineOptions({ name: 'AgentForm' })
import { reactive, ref, onMounted, computed, watch, nextTick } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { useI18n } from 'vue-i18n'
import { ElMessage, type FormInstance, type FormRules } from 'element-plus'
import { Delete, Plus } from '@element-plus/icons-vue'
import { createAgent, updateAgent, getAgent, getAgentModelDefaults } from '@/api/modules/agent'
import { getActivePrompt, type PromptVO } from '@/api/modules/prompt'
import { getTools, type ToolDefinitionVO } from '@/api/modules/tools'
import { listKnowledgeBases } from '@/api/modules/knowledge-base'
import type { AgentModelDefaults, CreateAgentDTO, UpdateAgentDTO } from '@/types/api'
import {
  toToolList,
  toLlmFormValues,
  toLlmPayload,
  llmSnapshot,
  MAX_FALLBACK_PROVIDERS,
  type FallbackProviderValues,
  type PersistedLlmValues
} from './formModel'
import PageHeader from '@/components/common/PageHeader.vue'

const route = useRoute()
const router = useRouter()
const { t } = useI18n()

const isEdit = computed(() => !!route.params.id)
const pageTitle = computed(() => (isEdit.value ? t('agent.edit') : t('agent.create')))
const agentId = computed(() => Number(route.params.id))

const loading = ref(false)
const submitting = ref(false)
const formRef = ref<FormInstance>()
const promptLoading = ref(false)
const currentPrompt = ref<PromptVO | null>(null)

const availableTools = ref<ToolDefinitionVO[]>([])

/** 模型提供商选项（主配置与备选 Provider 共用） */
const PROVIDER_OPTIONS = [
  { value: 'openai', labelKey: 'agent.form.providerOpenai' },
  { value: 'anthropic', labelKey: 'agent.form.providerAnthropic' },
  { value: 'azure', labelKey: 'agent.form.providerAzure' },
  { value: 'qwen', labelKey: 'agent.form.providerQwen' },
  { value: 'zhipu', labelKey: 'agent.form.providerZhipu' }
]

/**
 * 工具白名单里的特殊值：只有这一项时表示"一个工具都不注册"——只做知识问答、不碰任何工具的 Agent
 * （一个都不勾选的含义是"全部可用工具"）。与后端 `AgentConfig.ToolConfig.NO_TOOLS` 一致
 */
const NO_TOOLS = 'none'

const selectedTools = ref<string[]>([])

const noToolsSelected = computed(() => selectedTools.value.includes(NO_TOOLS))

// "不使用任何工具"与具体工具互斥：之前勾着"不要工具"、现在又勾了具体工具 → 去掉"不要工具"；
// 之前勾着具体工具、现在又勾了"不要工具" → 只留"不要工具"
watch(selectedTools, (tools, previous) => {
  const realTools = tools.filter(name => name !== NO_TOOLS)
  if (!tools.includes(NO_TOOLS) || realTools.length === 0) return
  selectedTools.value = (previous ?? []).includes(NO_TOOLS) ? realTools : [NO_TOOLS]
})

// 表单数据
const formData = reactive({
  agentName: '',
  agentType: 'ReAct',
  description: '',
  llmConfig: {
    provider: 'openai',
    modelName: 'gpt-4',
    apiKey: '',
    baseUrl: '',
    temperature: 0.7,
    maxTokens: 4096,
    topP: 0.9,
    frequencyPenalty: 0,
    presencePenalty: 0,
    fallbackProviders: [] as FallbackProviderValues[]
  },
  rateLimit: 0,
  maxConcurrent: 0
})

// 编辑时回填后记下模型配置这一节（只比请求 DTO 带得走的字段）：没改过就不提交——
// 接口回显的 Key 是脱敏值，原样带回等于用空 Key 覆盖；没有专属配置的 Agent 也会因此被写成表单默认值
const hasOwnLlmConfig = ref(false)
const loadedLlmSnapshot = ref('')
const persistedLlmValues = (): PersistedLlmValues => ({ ...formData.llmConfig })

// 模型来源：开着 = 不保存专属配置，运行时用系统配置里的全局默认模型、随它一起变化。
// 没有它的话，建不出"继承全局模型"的 Agent——表单默认就带着一个专属模型，API Key 还是必填
const inheritGlobalLlm = ref(false)
const modelDefaults = ref<AgentModelDefaults | null>(null)

const providerLabel = (value?: string | null) => {
  const option = PROVIDER_OPTIONS.find(item => item.value === value)
  return option ? t(option.labelKey) : value || '—'
}

// 说明文字跟着开关的状态走：继承时说清用的是哪个全局模型（取不到详情时如实说明），单独配置时说清不随全局变。
// 继承但全局 Key 没配的情况另有一条警示，这里不重复
const inheritTip = computed(() => {
  if (!inheritGlobalLlm.value) return t('agent.form.ownLlmTip')
  const defaults = modelDefaults.value
  if (!defaults) return t('agent.form.globalLlmUnknown')
  return t('agent.form.inheritGlobalTip', { model: defaults.modelName || defaults.modelType })
})

// 切换模型来源时规则会变（继承时提供商 / 模型 / Key 不再校验）：把上一种状态留下的红字清掉
watch(inheritGlobalLlm, async () => {
  await nextTick()
  formRef.value?.clearValidate(['llmConfig.provider', 'llmConfig.modelName', 'llmConfig.apiKey'])
})

const availableKbs = ref<Array<{ id: number; name: string }>>([])
const selectedKbIds = ref<number[]>([])

const promptName = computed(() => formData.agentType.toLowerCase())

const loadActivePrompt = async () => {
  if (!promptName.value) {
    currentPrompt.value = null
    return
  }
  promptLoading.value = true
  try {
    const res = await getActivePrompt(promptName.value)
    currentPrompt.value = res.data || null
  } catch {
    currentPrompt.value = null
  } finally {
    promptLoading.value = false
  }
}

const loadTools = async () => {
  try {
    const res = await getTools()
    availableTools.value = res.data || []
  } catch (error) {
    console.error(t('agent.form.loadToolsFail'), error)
    availableTools.value = []
  }
}

// API Key 只在创建时必填：编辑时接口回显的是脱敏值，留空表示沿用已保存的 Key（没有专属配置的沿用全局 Key）。
// 继承全局模型时整节都不校验（字段不显示、也不提交）
const formRules = computed<FormRules>(() => ({
  agentName: [
    { required: true, message: () => t('agent.form.nameRequired'), trigger: 'blur' }
  ],
  agentType: [
    { required: true, message: () => t('agent.form.typeRequired'), trigger: 'change' }
  ],
  ...(inheritGlobalLlm.value
    ? {}
    : {
        'llmConfig.provider': [
          { required: true, message: () => t('agent.form.providerRequired'), trigger: 'change' }
        ],
        'llmConfig.modelName': [
          { required: true, message: () => t('agent.form.modelNameRequired'), trigger: 'blur' }
        ],
        'llmConfig.apiKey': isEdit.value
          ? []
          : [{ required: true, message: () => t('agent.form.apiKeyRequired'), trigger: 'blur' }]
      })
}))

// 全局默认模型（Agent 没有专属配置时运行时用的那一套）。取不到时不替用户做"继承"的决定：开关默认关
const loadModelDefaults = async () => {
  try {
    const res = await getAgentModelDefaults()
    modelDefaults.value = res.data || null
  } catch {
    modelDefaults.value = null
  }
  if (!modelDefaults.value || hasOwnLlmConfig.value) return
  // 新建、或编辑一个沿用全局的 Agent：单独配置时从全局默认出发改，而不是从一个写死的模型名出发
  if (modelDefaults.value.modelType) formData.llmConfig.provider = modelDefaults.value.modelType
  if (modelDefaults.value.modelName) formData.llmConfig.modelName = modelDefaults.value.modelName
  formData.llmConfig.baseUrl = modelDefaults.value.baseUrl || ''
  if (!isEdit.value) {
    inheritGlobalLlm.value = modelDefaults.value.apiKeyConfigured
  }
}

// 加载 Agent 详情
const loadAgentDetail = async () => {
  if (!isEdit.value) return

  loading.value = true
  try {
    const res = await getAgent(agentId.value)
    const agent = res.data

    formData.agentName = agent.agentName
    formData.agentType = agent.agentType
    formData.description = agent.description || ''

    // 回包的 tools 是逗号分隔的文本
    selectedTools.value = toToolList(agent.tools)

    // 回包的 llmConfig 是 JSON 文本；解析不出来（没有专属配置）时保持表单默认值
    const llmValues = toLlmFormValues(agent.llmConfig)
    hasOwnLlmConfig.value = llmValues !== null
    // 没有专属配置 = 运行时用全局默认模型：开关默认开着
    inheritGlobalLlm.value = !hasOwnLlmConfig.value
    if (llmValues) {
      Object.assign(formData.llmConfig, llmValues)
    }
    formData.llmConfig.apiKey = ''
    loadedLlmSnapshot.value = llmSnapshot(persistedLlmValues())

    // 回填知识库挂载 / 限流 / 并发
    selectedKbIds.value = agent.knowledgeBaseIds || []
    formData.rateLimit = agent.rateLimit ?? 0
    formData.maxConcurrent = agent.maxConcurrent ?? 0

  } catch (error) {
    console.error(t('agent.form.loadDetailFail'), error)
    ElMessage.error(t('agent.form.loadDetailFail'))
  } finally {
    loading.value = false
  }
}

// 提交表单
const handleSubmit = async () => {
  if (!formRef.value) return

  await formRef.value.validate(async (valid) => {
    if (valid) {
      submitting.value = true
      try {
        // 准备提交数据
        const submitData: UpdateAgentDTO = {
          agentName: formData.agentName,
          agentType: formData.agentType,
          description: formData.description,
          tools: selectedTools.value,
          knowledgeBaseIds: selectedKbIds.value,
          rateLimit: formData.rateLimit,
          maxConcurrent: formData.maxConcurrent
        }
        // 模型来源决定这一节带什么：
        //  - 继承全局：新建时不带（后端不保存专属配置）；编辑时原来有专属配置的话带一个空对象把它清掉
        //  - 单独配置：新建、或原来没有专属配置（现在显示的是从全局默认出发的值）时一定带；
        //    否则编辑时没改过就不带（带回脱敏后的空 Key 会覆盖已保存的 Key）
        if (inheritGlobalLlm.value) {
          if (isEdit.value && hasOwnLlmConfig.value) {
            submitData.llmConfig = {}
          }
        } else if (!isEdit.value || !hasOwnLlmConfig.value
                || llmSnapshot(persistedLlmValues()) !== loadedLlmSnapshot.value) {
          submitData.llmConfig = toLlmPayload(persistedLlmValues())
        }

        if (isEdit.value) {
          await updateAgent(agentId.value, submitData)
          ElMessage.success(t('common.updateSuccess'))
        } else {
          // 走到这里 agentName / agentType 已通过必填校验
          await createAgent(submitData as CreateAgentDTO)
          ElMessage.success(t('common.createSuccess'))
        }

        // 跳转回列表页
        router.push('/agent')
      } catch (error) {
        console.error(isEdit.value ? t('agent.form.updateFail') : t('agent.form.createFail'), error)
        ElMessage.error(isEdit.value ? t('agent.form.updateFail') : t('agent.form.createFail'))
      } finally {
        submitting.value = false
      }
    }
  })
}

// 返回列表页
const handleBack = () => {
  router.push('/agent')
}

function addFallbackProvider() {
  if (formData.llmConfig.fallbackProviders.length >= MAX_FALLBACK_PROVIDERS) return
  formData.llmConfig.fallbackProviders.push({
    modelType: '', modelName: '', apiKey: '', baseUrl: ''
  })
}

function removeFallbackProvider(index: number) {
  formData.llmConfig.fallbackProviders.splice(index, 1)
}

const loadKnowledgeBases = async () => {
  try {
    const res = await listKnowledgeBases()
    availableKbs.value = (res.data || []).map(({ id, name }) => ({ id, name }))
  } catch {
    availableKbs.value = []
  }
}

onMounted(async () => {
  await loadTools()
  await loadKnowledgeBases()
  // 全局默认模型先到：单独配置的起始值从它出发；编辑态回填随后覆盖成已保存的配置并定下开关
  await loadModelDefaults()
  await loadAgentDetail()
  await loadActivePrompt()
})

watch(() => formData.agentType, () => {
  loadActivePrompt()
})
</script>

<style scoped lang="scss">
.agent-form-page {
  .form-tip {
    font-size: 12px;
    color: var(--lumina-text-muted);
    margin-top: 4px;
  }

  // 整节的说明（不挂在某个字段下面）
  .form-tip--section {
    margin: 0 0 16px;
    line-height: 1.6;
  }

  .llm-source {
    display: flex;
    flex-direction: column;
    gap: var(--lumina-spacing-xs);
    align-items: flex-start;
  }

  // 继承全局时的摘要：标签列固定宽度，值左对齐（模型名等宽）
  .llm-summary {
    display: grid;
    grid-template-columns: max-content 1fr;
    gap: 6px 16px;
    margin: 0;
    padding: 12px 16px;
    width: 100%;
    border: 1px solid var(--lumina-border);
    border-radius: var(--lumina-radius-sm);
    background: var(--lumina-bg-input);
    font-size: 13px;

    dt {
      color: var(--lumina-text-secondary);
    }

    dd {
      margin: 0;
      color: var(--lumina-text-regular);
      word-break: break-all;
    }

    .is-mono {
      font-family: var(--lumina-font-mono);
    }
  }

  .llm-warning {
    margin: 0 0 16px 120px;
    width: calc(100% - 120px);
  }

  // 一个备选 Provider 一块：标题行（序号 + 删除）+ 四个带标签的字段
  .fallback-item {
    margin-bottom: 16px;
    padding: 12px 16px 0;
    border: 1px solid var(--lumina-border-light);
    border-radius: var(--lumina-radius-sm);

    &__header {
      display: flex;
      align-items: center;
      justify-content: space-between;
      margin-bottom: 12px;
    }

    &__title {
      font-size: 13px;
      font-weight: 500;
      color: var(--lumina-text-secondary);
    }
  }

  max-width: 1000px;
  margin: 0 auto;

  :deep(.el-checkbox) {
    display: flex;
    align-items: flex-start;
    margin-bottom: 12px;
    white-space: normal;

    .el-checkbox__label {
      width: 100%;
    }
  }

  :deep(.el-divider) {
    margin: 30px 0 20px;

    .el-divider__text {
      font-weight: 500;
      color: var(--lumina-primary);
    }
  }

  :deep(.el-slider__marks-text) {
    font-size: 12px;
  }

  .prompt-preview {
    width: 100%;
    padding: 12px;
    border: 1px solid var(--lumina-border);
    border-radius: var(--lumina-radius-sm);
    background: var(--lumina-bg-input);

    &__header {
      display: flex;
      align-items: center;
      gap: 8px;
      margin-bottom: 8px;
      font-weight: 500;
    }

    &__desc {
      margin-bottom: 10px;
      color: var(--lumina-text-secondary);
      font-size: 13px;
    }
  }
}

@media (max-width: 768px) {
  :deep(.el-col) {
    max-width: 100%;
    flex: 0 0 100%;
  }

  :deep(.el-form--inline .el-form-item) {
    display: block;
    margin-right: 0;
  }

  :deep(.el-table) {
    font-size: 12px;
  }
}
</style>
