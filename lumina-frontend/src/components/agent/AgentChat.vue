<template>
  <div class="agent-chat">
    <div class="chat-layout">
      <!-- 左：会话列表 -->
      <div class="conversation-sidebar">
        <div class="sidebar-header">
          <span class="sidebar-title">{{ t('chat.conversations') }}</span>
          <el-button size="small" type="primary" plain :loading="creating" @click="newConversation">{{ t('common.create') }}</el-button>
        </div>
        <div class="conversation-list">
          <div v-if="loadingConvs" class="loading-tip">{{ t('common.loading') }}</div>
          <div
            v-for="c in conversations"
            :key="c.conversationUuid"
            :class="['conv-item', { active: c.conversationUuid === currentConvId }]"
            @click="selectConversation(c.conversationUuid)"
          >
            <div class="conv-title">{{ c.title || t('chat.newConv') }}</div>
            <div class="conv-meta">{{ t('chat.msgCount', { n: c.messageCount }) }}</div>
          </div>
          <el-empty v-if="!loadingConvs && conversations.length === 0" :description="t('chat.noConv')" :image-size="40" />
        </div>
      </div>

      <!-- 右：对话区 -->
      <div class="chat-main">
        <!-- 调试模式切换 -->
        <div class="chat-toolbar">
          <el-switch v-model="debugMode" size="small" :active-text="t('chat.debug')" inactive-text="" />
        </div>

        <div ref="messagesRef" class="chat-messages">
          <!-- 历史消息 -->
              <div v-for="msg in historyMessages" :key="msg.messageId" :class="['msg-item', `msg-${msg.role}`]">
            <div class="msg-avatar">{{ msg.role === 'user' ? t('chat.me') : 'AI' }}</div>
            <div class="msg-body">
              <div class="msg-role">{{ msg.role === 'user' ? t('chat.me') : t('chat.assistant') }}</div>
              <div class="msg-content">{{ msg.content }}</div>
              <div v-if="msg.images && msg.images.length > 0" class="msg-images">
                <img v-for="(img, idx) in msg.images" :key="idx" :src="img" class="msg-image-thumb" />
              </div>
              <div v-if="msg.documents && msg.documents.length > 0" class="msg-documents">
                <el-tag v-for="(doc, idx) in msg.documents" :key="idx" size="small" type="info" class="doc-chip">
                  <el-icon><Document /></el-icon> {{ doc }}
                </el-tag>
              </div>
              <div v-if="msg.tokenCount" class="msg-meta">
                Token: {{ msg.tokenCount }}<span v-if="msg.durationMs"> · {{ msg.durationMs }}ms</span>
              </div>
              <div v-if="msg.role === 'assistant' && msg.content" class="msg-actions">
                <el-button
                  size="small"
                  text
                  :type="speakingId === msg.messageId ? 'primary' : ''"
                  @click="toggleSpeak(msg)"
                >
                  <el-icon><Headset /></el-icon>
                  {{ speakingId === msg.messageId ? t('chat.stopSpeak') : t('chat.speak') }}
                </el-button>
              </div>
            </div>
          </div>

          <!-- 当前流式响应 -->
          <template v-if="streaming || reasoningText || actingText || finalText || errorMsg || ragSources.length || toolApprovals.length">
            <!-- 工具调用确认卡：需要确认 → 批准 / 拒绝 / 超时；本会话内保留，切换会话时清空 -->
            <ToolApprovalCard
              v-for="card in toolApprovals"
              :key="card.approval.approvalId"
              :approval="card.approval"
              :result="card.result"
            />

            <!-- RAG 检索来源 -->
            <el-collapse v-if="ragSources.length > 0" class="rag-sources-block">
              <el-collapse-item :title="t('chat.references', { n: ragSources.length })" name="rag">
                <div v-for="(src, idx) in ragSources" :key="idx" class="rag-source-item">
                  <div class="rag-source-header">
                    <el-tag size="small" type="success">#{{ idx + 1 }}</el-tag>
                    <span class="rag-source-score">{{ t('chat.matchPercent', { pct: (src.score * 100).toFixed(1) }) }}</span>
                    <span v-if="src.docId" class="rag-source-doc">{{ src.docId }}</span>
                  </div>
                  <div class="rag-source-content">{{ src.content }}</div>
                </div>
              </el-collapse-item>
            </el-collapse>

            <el-collapse v-if="reasoningText" class="reasoning-block">
              <el-collapse-item :title="t('chat.thinking')" name="reasoning">
                <div class="reasoning-text">{{ reasoningText }}</div>
              </el-collapse-item>
            </el-collapse>

            <div v-if="actingText" class="acting-block">
              <div class="acting-title">{{ t('chat.toolCalling') }}</div>
              <div class="acting-text">{{ actingText }}</div>
            </div>

            <div v-if="finalText || liveText || streaming" class="msg-item msg-assistant current-response">
              <div class="msg-avatar">AI</div>
              <div class="msg-body">
                <div class="msg-role">{{ t('chat.assistant') }}</div>
                <div class="msg-content">{{ finalText }}{{ liveText }}<span v-if="streaming" class="cursor">▋</span></div>
              </div>
            </div>

            <div v-if="errorMsg" class="error-wrap">
              <el-alert :title="errorMsg" type="error" show-icon :closable="false" class="error-block" />
              <!-- 只提供显式重试：POST 流不再自动重试，重试是一次新的发送动作（新的幂等键） -->
              <el-button
                v-if="failedSend && !streaming"
                size="small"
                type="primary"
                plain
                data-testid="chat-retry"
                @click="retryLastSend"
              >
                {{ t('chat.retry') }}
              </el-button>
            </div>
          </template>

          <el-empty
            v-if="historyMessages.length === 0 && !streaming && !finalText && !errorMsg"
            :description="t('chat.startChat')"
            :image-size="60"
          />

          <!-- 调试面板（右侧栏） -->
          <div v-if="debugMode" class="debug-sidebar">
            <div class="debug-sidebar-header">
              <span class="debug-sidebar-title">{{ t('chat.debugPanel') }}</span>
              <el-tag v-if="streaming" size="small" type="warning">{{ t('chat.running') }}</el-tag>
              <el-tag v-else-if="finalText" size="small" type="success">{{ t('chat.done') }}</el-tag>
            </div>

            <div class="debug-sidebar-body">
            <!-- 统计概览 -->
            <div class="debug-section">
              <div class="debug-section-title">{{ t('chat.execStats') }}</div>
              <div class="debug-stats-grid">
                <div class="stat-card"><div class="stat-value">{{ debugStats.totalMs }}</div><div class="stat-label">{{ t('chat.totalMs') }}</div></div>
                <div class="stat-card"><div class="stat-value">{{ debugStats.finalChars }}</div><div class="stat-label">{{ t('chat.replyChars') }}</div></div>
                <div class="stat-card"><div class="stat-value">{{ debugStats.estimatedTotalTokens }}</div><div class="stat-label">{{ t('chat.tokenEst') }}</div></div>
                <div class="stat-card"><div class="stat-value">{{ debugStats.actingEvents }}</div><div class="stat-label">{{ t('chat.toolCalls') }}</div></div>
              </div>
            </div>

            <!-- Token 估算 -->
            <div v-if="debugStats.estimatedTotalTokens > 0" class="debug-section">
              <div class="debug-section-title">{{ t('chat.tokenCostEst') }}</div>
              <div class="debug-info-rows">
                <div class="info-row"><span class="info-label">{{ t('chat.promptInput') }}</span><span class="info-value">~{{ debugStats.estimatedPromptTokens }} tok</span></div>
                <div class="info-row"><span class="info-label">{{ t('chat.completionOutput') }}</span><span class="info-value">~{{ debugStats.estimatedCompletionTokens }} tok</span></div>
                <div class="info-row"><span class="info-label">{{ t('chat.total') }}</span><span class="info-value">{{ debugStats.estimatedTotalTokens }} tok</span></div>
                <div class="info-row"><span class="info-label">{{ t('chat.estCost') }}</span><span class="info-value">¥{{ debugStats.estimatedCost }}</span></div>
              </div>
            </div>

            <!-- 执行阶段 -->
            <div v-if="executionPhases.totalMs > 0" class="debug-section">
              <div class="debug-section-title">{{ t('chat.execPhases') }}</div>
              <div class="debug-phase-bar">
                <div v-if="executionPhases.firstTokenMs > 0" class="phase-segment phase-init" :style="{ width: phaseWidth('init') }" :title="t('chat.firstTokenDelay', { ms: executionPhases.firstTokenMs })" />
                <div v-if="executionPhases.reasoningMs > 0" class="phase-segment phase-reasoning" :style="{ width: phaseWidth('reasoning') }" :title="t('chat.reasoningPhase', { ms: executionPhases.reasoningMs })" />
                <div v-if="executionPhases.actingMs > 0" class="phase-segment phase-acting" :style="{ width: phaseWidth('acting') }" :title="t('chat.toolPhase', { ms: executionPhases.actingMs })" />
                <div v-if="executionPhases.generationMs > 0" class="phase-segment phase-generation" :style="{ width: phaseWidth('generation') }" :title="t('chat.generationPhase', { ms: executionPhases.generationMs })" />
              </div>
              <div class="debug-phase-legend">
                <span v-if="executionPhases.firstTokenMs > 0" class="legend-item"><i class="dot dot-init"></i>{{ t('chat.firstToken') }} {{ executionPhases.firstTokenMs }}ms</span>
                <span v-if="executionPhases.reasoningMs > 0" class="legend-item"><i class="dot dot-reasoning"></i>{{ t('chat.reasoning') }} {{ executionPhases.reasoningMs }}ms</span>
                <span v-if="executionPhases.actingMs > 0" class="legend-item"><i class="dot dot-acting"></i>{{ t('chat.tool') }} {{ executionPhases.actingMs }}ms</span>
                <span v-if="executionPhases.generationMs > 0" class="legend-item"><i class="dot dot-generation"></i>{{ t('chat.generation') }} {{ executionPhases.generationMs }}ms</span>
              </div>
            </div>

            <!-- 模型信息 -->
            <div class="debug-section">
              <div class="debug-section-title">{{ t('chat.agentInfo') }}</div>
              <div class="debug-info-rows">
                <div class="info-row"><span class="info-label">Agent ID</span><span class="info-value">{{ agentId }}</span></div>
                <div class="info-row"><span class="info-label">{{ t('chat.eventCount') }}</span><span class="info-value">{{ eventLog.length }}</span></div>
                <div class="info-row"><span class="info-label">{{ t('chat.reasoningEvents') }}</span><span class="info-value">{{ debugStats.reasoningEvents }}</span></div>
              </div>
            </div>

            <!-- 推理过程 -->
            <div v-if="reasoningText" class="debug-section">
              <div class="debug-section-title">{{ t('chat.reasoningProcess') }}</div>
              <div class="debug-reasoning-text">{{ reasoningText }}</div>
            </div>

            <!-- 工具调用 -->
            <div v-if="actingText" class="debug-section">
              <div class="debug-section-title">{{ t('chat.toolCalling') }}</div>
              <div class="debug-acting-text">{{ actingText }}</div>
            </div>

            <!-- 事件时间线 -->
            <div v-if="eventLog.length > 0" class="debug-section">
              <div class="debug-section-title">{{ t('chat.executionTimeline') }}</div>
              <div class="debug-timeline">
                <div v-for="(ev, idx) in eventLog" :key="idx" class="debug-event-row">
                  <span class="ev-time">+{{ ev.elapsed }}ms</span>
                  <el-tag size="small" :type="eventTagType(ev.type)">{{ ev.type }}</el-tag>
                  <span class="ev-preview">{{ ev.preview }}</span>
                </div>
              </div>
            </div>

            <el-empty v-if="!streaming && eventLog.length === 0" :description="t('chat.noDebugData')" :image-size="40" />
            </div>
          </div>
        </div>

        <!-- 输入区 -->
        <div class="input-area">
          <el-input
            v-model="task"
            type="textarea"
            :rows="2"
            :placeholder="t('chat.inputPlaceholder')"
            :disabled="isBusy"
            @keydown.enter.exact.prevent="send"
          />
          <div class="actions">
            <!-- 会话模式：规划只放行只读工具；执行（默认）非只读工具需确认；自动 = YOLO，仅审批权限可用 -->
            <el-tooltip :content="sessionModeHint" placement="top">
              <el-radio-group
                class="session-mode"
                size="small"
                :model-value="sessionMode"
                :disabled="isBusy"
                @update:model-value="onSessionModeChange"
              >
                <el-radio-button value="PLAN">{{ t('chat.sessionMode.plan') }}</el-radio-button>
                <el-radio-button value="BUILD">{{ t('chat.sessionMode.build') }}</el-radio-button>
                <el-radio-button v-if="canUseYolo" value="YOLO">{{ t('chat.sessionMode.yolo') }}</el-radio-button>
              </el-radio-group>
            </el-tooltip>
            <LumUploader
              ref="uploaderRef"
              accept="image/png,image/jpeg,image/webp,application/pdf,.doc,.docx"
              :max-count="5"
              :max-size="10 * 1024 * 1024"
              biz-type="chat_image"
              :button-text="t('chat.attachment')"
              :disabled="isBusy"
              @change="onFilesChange"
            />
            <el-button
              v-if="!isBusy"
              :type="recording ? 'danger' : 'default'"
              :disabled="transcribing"
              @click="toggleRecording"
            >
              <el-icon v-if="!recording && !transcribing" style="margin-right: 4px"><Microphone /></el-icon>
              {{ recording ? t('chat.recording') : (transcribing ? t('chat.transcribing') : t('chat.voiceInput')) }}
            </el-button>
            <el-button v-if="!isBusy" type="primary" :disabled="!task.trim()" @click="send">{{ t('chat.send') }}</el-button>
            <el-button v-if="streaming" type="danger" @click="abort">{{ t('chat.abort') }}</el-button>
          </div>
        </div>
      </div>
    </div>
  </div>
</template>

<script setup lang="ts">
import { ref, computed, nextTick, onMounted, onUnmounted } from 'vue'
import { useI18n } from 'vue-i18n'
import { ElMessage, ElMessageBox } from 'element-plus'
import { Document, Microphone, Headset } from '@element-plus/icons-vue'
import {
  streamExecuteAgent,
  streamExecuteMultimodalAgent,
  YOLO_PERMISSION,
  type SessionMode,
  type StreamChunk
} from '@/api/modules/agent'
import {
  createRequestId,
  isStreamedTerminal,
  parseToolApprovalEvent,
  parseToolEventPayload,
  type ToolApprovalRequiredEvent,
  type ToolApprovalResultEvent
} from '@/api/modules/stream-events'
import { transcribeAudio, synthesizeSpeech } from '@/api/modules/speech'
import { audioBlobToWav16k } from '@/utils/audio'
import { usePermissionStore } from '@/stores'
import LumUploader from '@/components/common/LumUploader.vue'
import ToolApprovalCard from '@/components/agent/ToolApprovalCard.vue'
import {
  listConversations,
  createConversation,
  listMessages,
  type ConversationVO,
  type MessageVO
} from '@/api/modules/conversation'
import { errorMessage, errorName, serverMessage } from '@/utils/error'

const { t } = useI18n()

const props = defineProps<{ agentId: number }>()

// 会话状态
const conversations = ref<ConversationVO[]>([])
const currentConvId = ref<string | null>(null)
const historyMessages = ref<MessageVO[]>([])
const loadingConvs = ref(false)
const creating = ref(false)

// 流式状态
const task = ref('')
const streaming = ref(false)
const reasoningText = ref('')
const actingText = ref('')
const finalText = ref('')
/**
 * 未定稿正文：自上一个 FINAL / 工具调用以来收到的 TEXT_CHUNK
 *
 * 服务端先以 TEXT_CHUNK 逐段下发正文，结束时 FINAL 再下发完整终态（与落库一致）。工具调用之前的正文
 * 是过程叙述（移入思考区），之后的才是最终回答；所以增量先进这里，FINAL 到达时再决定去留
 */
const liveText = ref('')
const errorMsg = ref('')
const messagesRef = ref<HTMLElement | null>(null)
// 失败后保留最近一次发送动作，供用户显式重试（重试带新的幂等键，不会重复插入用户消息）
interface FailedSend {
  task: string
  fileUuids: string[]
  multimodal: boolean
}
const failedSend = ref<FailedSend | null>(null)

// 文件上传（使用 LumUploader 组件）
const uploaderRef = ref<InstanceType<typeof LumUploader> | null>(null)
const selectedFileUuids = ref<string[]>([])
// 文件元信息（区分图片/文档，用于即时预览）
const uploadedFileMeta = ref<{ fileUuid: string; name: string; isImage: boolean }[]>([])

const isBusy = computed(() => streaming.value)

// 会话模式：默认"执行"。刷新页面后回到默认，"自动"不会悄悄沿用上一次的选择
const permissionStore = usePermissionStore()
const sessionMode = ref<SessionMode>('BUILD')
const canUseYolo = computed(() => permissionStore.hasPermission(YOLO_PERMISSION))
const sessionModeHint = computed(() => {
  if (sessionMode.value === 'PLAN') return t('chat.sessionMode.planHint')
  if (sessionMode.value === 'YOLO') return t('chat.sessionMode.yoloHint')
  return t('chat.sessionMode.buildHint')
})

const onSessionModeChange = async (mode: string | number | boolean | undefined) => {
  const next = mode as SessionMode
  if (next === sessionMode.value) return
  // "自动"= 所有工具不再确认，必须显式确认一次；没有审批权限时服务端也会降级为"执行"
  if (next === 'YOLO') {
    if (!canUseYolo.value) {
      ElMessage.warning(t('chat.sessionMode.yoloNoPermission'))
      return
    }
    try {
      await ElMessageBox.confirm(
        t('chat.sessionMode.yoloConfirmText'),
        t('chat.sessionMode.yoloConfirmTitle'),
        { type: 'warning', confirmButtonText: t('common.confirm'), cancelButtonText: t('common.cancel') }
      )
    } catch {
      return
    }
  }
  sessionMode.value = next
}

// 工具调用确认卡：REQUIRED 事件建卡，RESULT 事件（或本卡的按钮）决定最终状态
interface ChatToolApproval {
  approval: ToolApprovalRequiredEvent
  result?: ToolApprovalResultEvent
}
const toolApprovals = ref<ChatToolApproval[]>([])

// 调试模式
const debugMode = ref(false)
interface DebugEvent { type: string; elapsed: number; preview: string }
const eventLog = ref<DebugEvent[]>([])
let streamStartTime = 0

const debugStats = computed(() => {
  const total = eventLog.value.length > 0
    ? eventLog.value[eventLog.value.length - 1].elapsed
    : 0
  const promptChars = task.value.length
  const completionChars = finalText.value.length + liveText.value.length + reasoningText.value.length + actingText.value.length
  const estimatedPromptTokens = Math.ceil(promptChars / 2)
  const estimatedCompletionTokens = Math.ceil(completionChars / 2)
  const estimatedTotalTokens = estimatedPromptTokens + estimatedCompletionTokens
  const estimatedCost = ((estimatedPromptTokens * 0.004 + estimatedCompletionTokens * 0.012) / 1000).toFixed(4)
  return {
    totalMs: total,
    finalChars: finalText.value.length + liveText.value.length,
    actingEvents: eventLog.value.filter(e => e.type.includes('ACTING')).length,
    reasoningEvents: eventLog.value.filter(e => e.type.includes('REASONING')).length,
    estimatedPromptTokens,
    estimatedCompletionTokens,
    estimatedTotalTokens,
    estimatedCost
  }
})

const executionPhases = computed(() => {
  const events = eventLog.value
  if (events.length === 0) {
    return { firstTokenMs: 0, reasoningMs: 0, actingMs: 0, generationMs: 0, totalMs: 0 }
  }
  const totalMs = events[events.length - 1].elapsed

  let firstFinalMs = 0
  for (const ev of events) {
    if (ev.type === 'FINAL' || ev.type === 'AGENT_RESULT') {
      firstFinalMs = ev.elapsed
      break
    }
  }

  let firstReasoningMs = 0
  let lastReasoningMs = 0
  for (const ev of events) {
    if (ev.type.includes('REASONING')) {
      if (firstReasoningMs === 0) firstReasoningMs = ev.elapsed
      lastReasoningMs = ev.elapsed
    }
  }

  let firstActingMs = 0
  let lastActingMs = 0
  for (const ev of events) {
    if (ev.type.includes('ACTING')) {
      if (firstActingMs === 0) firstActingMs = ev.elapsed
      lastActingMs = ev.elapsed
    }
  }

  const reasoningMs = firstReasoningMs > 0 ? lastReasoningMs - firstReasoningMs + 50 : 0
  const actingMs = firstActingMs > 0 ? lastActingMs - firstActingMs + 50 : 0
  const initEnd = Math.min(
    firstReasoningMs || firstFinalMs || totalMs,
    firstActingMs || firstFinalMs || totalMs,
    firstFinalMs || totalMs
  )
  const firstTokenMs = firstFinalMs > 0 ? firstFinalMs : initEnd

  const generationMs = Math.max(0, totalMs - firstTokenMs)

  return { firstTokenMs, reasoningMs, actingMs, generationMs, totalMs }
})

const phaseWidth = (phase: string) => {
  const p = executionPhases.value
  const total = p.totalMs || 1
  let ms = 0
  if (phase === 'init') ms = p.firstTokenMs
  else if (phase === 'reasoning') ms = p.reasoningMs
  else if (phase === 'acting') ms = p.actingMs
  else if (phase === 'generation') ms = p.generationMs
  return `${Math.max((ms / total) * 100, 2)}%`
}

const eventTagType = (type: string) => {
  if (type === 'TOOL_APPROVAL_REQUIRED') return 'warning'
  if (type === 'TOOL_APPROVAL_RESULT') return 'info'
  if (type.includes('REASONING')) return 'info'
  if (type.includes('ACTING')) return 'warning'
  if (type === 'RAG_SOURCES') return 'success'
  if (type === 'FINAL') return 'success'
  if (type === 'ERROR') return 'danger'
  return ''
}

let controller: AbortController | null = null

// ==================== 语音输入（STT）与回复朗读（TTS） ====================
const recording = ref(false)
const transcribing = ref(false)
let mediaRecorder: MediaRecorder | null = null
let audioChunks: Blob[] = []
const speakingId = ref<number | null>(null)
let currentAudio: HTMLAudioElement | null = null

const toggleRecording = async () => {
  if (recording.value) {
    stopRecording()
    return
  }
  if (!navigator.mediaDevices?.getUserMedia || typeof MediaRecorder === 'undefined') {
    ElMessage.error(t('chat.voiceUnsupported'))
    return
  }
  try {
    const stream = await navigator.mediaDevices.getUserMedia({ audio: true })
    const mimeType = MediaRecorder.isTypeSupported('audio/webm') ? 'audio/webm' : ''
    mediaRecorder = new MediaRecorder(stream, mimeType ? { mimeType } : undefined)
    audioChunks = []
    mediaRecorder.ondataavailable = (e: BlobEvent) => {
      if (e.data.size > 0) {
        audioChunks.push(e.data)
      }
    }
    mediaRecorder.onstop = () => {
      stream.getTracks().forEach(track => track.stop())
      const raw = new Blob(audioChunks, { type: mediaRecorder?.mimeType || 'audio/webm' })
      void handleTranscribe(raw)
    }
    mediaRecorder.start()
    recording.value = true
  } catch (e) {
    ElMessage.error(errorName(e) === 'NotAllowedError' ? t('chat.micDenied') : t('chat.transcribeFailed'))
  }
}

const stopRecording = () => {
  if (mediaRecorder && mediaRecorder.state !== 'inactive') {
    mediaRecorder.stop()
  }
  recording.value = false
}

const handleTranscribe = async (raw: Blob) => {
  transcribing.value = true
  try {
    const wav = await audioBlobToWav16k(raw)
    const res = await transcribeAudio(wav)
    const text = (res.data || '').trim()
    if (text) {
      task.value = task.value ? `${task.value} ${text}` : text
    } else {
      ElMessage.warning(t('chat.transcribeEmpty'))
    }
  } catch (e) {
    ElMessage.error(serverMessage(e) ?? t('chat.transcribeFailed'))
  } finally {
    transcribing.value = false
  }
}

const toggleSpeak = async (msg: MessageVO) => {
  if (speakingId.value === msg.messageId) {
    stopSpeak()
    return
  }
  stopSpeak()
  try {
    const res = await synthesizeSpeech(msg.content)
    const url = URL.createObjectURL(res.data)
    currentAudio = new Audio(url)
    currentAudio.onended = () => {
      URL.revokeObjectURL(url)
      speakingId.value = null
      currentAudio = null
    }
    speakingId.value = msg.messageId
    await currentAudio.play()
  } catch (e) {
    speakingId.value = null
    ElMessage.error(serverMessage(e) ?? t('chat.ttsFailed'))
  }
}

const stopSpeak = () => {
  if (currentAudio) {
    currentAudio.pause()
    currentAudio = null
  }
  speakingId.value = null
}

const scrollToBottom = () => {
  nextTick(() => {
    if (messagesRef.value) {
      messagesRef.value.scrollTop = messagesRef.value.scrollHeight
    }
  })
}

// 加载会话列表
const loadConversations = async () => {
  loadingConvs.value = true
  try {
    const res = await listConversations(props.agentId)
    conversations.value = res.data?.list || []
  } catch {
    // 静默失败（首次可能无会话）
  } finally {
    loadingConvs.value = false
  }
}

// 新建会话
const newConversation = async () => {
  creating.value = true
  try {
    const res = await createConversation(props.agentId)
    currentConvId.value = res.data?.conversationUuid || null
    historyMessages.value = []
    toolApprovals.value = []
    resetStream()
    await loadConversations()
    ElMessage.success(t('chat.conversationCreated'))
  } catch (e) {
    ElMessage.error(errorMessage(e) || t('chat.createConversationFailed'))
  } finally {
    creating.value = false
  }
}

// 选择会话
const selectConversation = async (uuid: string) => {
  if (isBusy.value) return
  currentConvId.value = uuid
  clearFiles()
  toolApprovals.value = []
  resetStream()
  await loadHistory(uuid)
}

// 加载历史消息
const loadHistory = async (uuid: string) => {
  try {
    const res = await listMessages(uuid)
    const msgs = res.data?.list || []
    // 解析 fileIds JSON → 构造图片 URL 列表
    historyMessages.value = msgs.map(m => {
      const parsed = { ...m }
      if (m.fileIds && typeof m.fileIds === 'string') {
        try {
          const uuids = JSON.parse(m.fileIds as string) as string[]
          parsed.images = uuids.map((uuid: string) => `/api/v1/files/${uuid}/download`)
        } catch {
          // fileIds 不是合法 JSON，忽略
        }
      }
      return parsed
    })
    scrollToBottom()
  } catch {
    historyMessages.value = []
  }
}

const resetStream = () => {
  reasoningText.value = ''
  actingText.value = ''
  finalText.value = ''
  liveText.value = ''
  errorMsg.value = ''
  failedSend.value = null
  ragSources.value = []
  eventLog.value = []
}

/**
 * 工具调用开始：此前的未定稿正文是过程叙述，不是最终回答——移入思考区，答案区只留最终回答
 */
const moveLiveTextToProcess = () => {
  if (!liveText.value) return
  reasoningText.value += (reasoningText.value ? '\n' : '') + liveText.value
  liveText.value = ''
}

// RAG 来源
interface RagSource { content: string; score: number; docId: string }
const ragSources = ref<RagSource[]>([])

const handleChunk = (chunk: StreamChunk) => {
  const content = chunk.content || ''

  // 调试日志
  if (debugMode.value) {
    eventLog.value.push({
      type: chunk.type,
      elapsed: streamStartTime > 0 ? Date.now() - streamStartTime : 0,
      preview: content.substring(0, 80).replace(/\n/g, ' ')
    })
  }

  switch (chunk.type) {
    case 'TEXT_CHUNK':
      // 正文增量：先进未定稿缓冲（FINAL 到达时按后缀去重，不会重复显示）
      liveText.value += content
      break
    case 'REASONING_CHUNK':
    case 'REASONING':
    case 'POST_REASONING':
      reasoningText.value += content
      break
    case 'ACTING_CHUNK':
    case 'ACTING':
    case 'POST_ACTING':
      actingText.value += content
      break
    case 'TOOL_CALL_START': {
      moveLiveTextToProcess()
      const name = parseToolEventPayload(chunk)?.toolCallName
      if (name) actingText.value += `🔧 ${name}\n`
      break
    }
    case 'ERROR':
      errorMsg.value = content || t('chat.executionFailed')
      break
    case 'RAG_SOURCES':
      try {
        ragSources.value = JSON.parse(content) as RagSource[]
      } catch { /* ignore parse errors */ }
      break
    case 'TOOL_APPROVAL_REQUIRED':
    case 'TOOL_APPROVAL_RESULT': {
      // 工具确认卡：载荷是 JSON，绝不能落进正文（default 分支会把它当回答追加）
      const event = parseToolApprovalEvent(chunk)
      if (!event) break
      if (event.kind === 'required') {
        if (!toolApprovals.value.some(c => c.approval.approvalId === event.payload.approvalId)) {
          toolApprovals.value.push({ approval: event.payload })
        }
      } else {
        const card = toolApprovals.value.find(c => c.approval.approvalId === event.payload.approvalId)
        // 没有对应卡片的 RESULT 直接忽略（服务端不会发，防御异常载荷）
        if (card) card.result = event.payload
      }
      break
    }
    case 'FINAL':
    case 'AGENT_RESULT':
      // 终态是该段完整回答（与落库一致）。已作为增量显示过的部分直接转正，不再追加一遍；
      // 没有增量（或终态与增量不一致）时完整显示终态
      finalText.value += isStreamedTerminal(liveText.value, content) ? liveText.value : content
      liveText.value = ''
      break
    case 'SUMMARY':
    case 'HINT':
      // 过程信息（上下文摘要/提示）归入思考区，不污染最终回答
      reasoningText.value += content
      break
    case 'TOOL_RESULT':
    case 'TOOL_RESULT_CHUNK':
    case 'TOOL_CALL_ARGS':
    case 'TOOL_CALL_END':
    case 'ALL':
      // 工具结果等过程事件不进正文（调试面板仍可见）
      break
    default:
      // 未知/自定义事件（可能携带 JSON 载荷）一律不落正文，避免事件载荷混进回答
      break
  }
  scrollToBottom()
}

// 文件上传事件处理（LumUploader 组件回调）
const onFilesChange = (files: { fileUuid: string; name: string; isImage: boolean }[]) => {
  selectedFileUuids.value = files.map((f) => f.fileUuid)
  // 保存文件元信息，用于即时显示时区分图片和文档
  uploadedFileMeta.value = files
}

const clearFiles = () => {
  selectedFileUuids.value = []
  uploaderRef.value?.clear()
}

const send = async () => {
  // 变量名用 text：t 是语言包的翻译函数（与 useI18n() 的约定一致），不要在这里遮蔽它
  const text = task.value.trim()
  if (!text || isBusy.value) return

  // 无会话时自动创建
  if (!currentConvId.value) {
    creating.value = true
    try {
      const res = await createConversation(props.agentId)
      currentConvId.value = res.data?.conversationUuid || null
      await loadConversations()
    } catch (e) {
      ElMessage.error(errorMessage(e) || t('chat.createConversationFailed'))
      creating.value = false
      return
    }
    creating.value = false
  }

  const hasFiles = selectedFileUuids.value.length > 0
  // 按类型分流：仅图片才生成缩略图 URL，文档显示文件名
  const imageUrls = hasFiles
    ? uploadedFileMeta.value
        .filter((f) => f.isImage)
        .map((f) => `/api/v1/files/${f.fileUuid}/download`)
    : undefined
  const docNames = hasFiles
    ? uploadedFileMeta.value.filter((f) => !f.isImage).map((f) => f.name)
    : []

  // 即时显示用户消息（含附件：图片缩略图 + 文档名 chip）
  historyMessages.value.push({
    messageId: Date.now(),
    role: 'user',
    content: text,
    images: imageUrls,
    documents: docNames,
    tokenCount: 0,
    durationMs: null,
    createTime: new Date().toISOString()
  })

  const fileUuids = [...selectedFileUuids.value]
  task.value = ''
  resetStream()

  if (hasFiles) {
    await sendMultimodal(text, fileUuids)
  } else {
    sendStream(text)
  }
}

const sendStream = (text: string) => {
  streaming.value = true
  streamStartTime = Date.now()

  controller = streamExecuteAgent(
    props.agentId,
    text,
    {
      onChunk: handleChunk,
      onError: (err) => {
        streaming.value = false
        errorMsg.value = err.message || t('chat.streamFailed')
        // 失败是唯一可重试的状态：保留本次发送动作，由用户决定是否重试
        failedSend.value = { task: text, fileUuids: [], multimodal: false }
        ElMessage.error(errorMsg.value)
      },
      onClose: () => {
        streaming.value = false
        failedSend.value = null
        if (currentConvId.value) {
          loadHistory(currentConvId.value).then(() => resetStream())
        } else {
          resetStream()
        }
      }
    },
    currentConvId.value || undefined,
    { sessionMode: sessionMode.value, requestId: createRequestId() }
  )
}

const sendMultimodal = (text: string, fileUuids: string[]) => {
  streaming.value = true
  streamStartTime = Date.now()

  controller = streamExecuteMultimodalAgent(
    props.agentId,
    text,
    fileUuids,
    {
      onChunk: handleChunk,
      onError: (err) => {
        streaming.value = false
        errorMsg.value = err.message || t('chat.streamMultimodalFailed')
        failedSend.value = { task: text, fileUuids, multimodal: true }
        ElMessage.error(errorMsg.value)
      },
      onClose: () => {
        streaming.value = false
        failedSend.value = null
        clearFiles()
        if (currentConvId.value) {
          loadHistory(currentConvId.value).then(() => resetStream())
        } else {
          resetStream()
        }
      }
    },
    currentConvId.value || undefined,
    { sessionMode: sessionMode.value, requestId: createRequestId() }
  )
}

/**
 * 显式重试上一次失败的发送
 *
 * 重试是一次新的发送动作：带新的幂等键（旧键在服务端 30 分钟窗口内已被消费）。
 * 失败可能是连接中断——请求或许已在服务端执行，刷新会话即可确认是否已有回复。
 */
const retryLastSend = async () => {
  const pending = failedSend.value
  if (!pending || streaming.value) return
  failedSend.value = null
  resetStream()
  if (pending.multimodal) {
    await sendMultimodal(pending.task, pending.fileUuids)
  } else {
    sendStream(pending.task)
  }
}

const abort = () => {
  controller?.abort()
  streaming.value = false
  ElMessage.info(t('chat.aborted'))
}

onMounted(() => {
  loadConversations()
})

onUnmounted(() => {
  stopSpeak()
  if (recording.value) {
    stopRecording()
  }
})

defineExpose({ resetStream })
</script>

<style scoped lang="scss">
.agent-chat {
  height: 100%;
  min-height: 480px;
}

.chat-layout {
  display: flex;
  gap: 12px;
  height: 100%;
}

/* 左侧会话列表 */
.conversation-sidebar {
  width: 200px;
  flex-shrink: 0;
  display: flex;
  flex-direction: column;
  background: var(--el-fill-color-light);
  border-radius: 6px;
  overflow: hidden;
}

.sidebar-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 10px 12px;
  border-bottom: 1px solid var(--el-border-color-lighter);

  .sidebar-title {
    font-size: 14px;
    font-weight: 600;
  }
}

.conversation-list {
  flex: 1;
  overflow-y: auto;
  padding: 6px;

  .loading-tip {
    padding: 12px;
    text-align: center;
    font-size: 13px;
    color: var(--el-text-color-secondary);
  }
}

.conv-item {
  padding: 8px 10px;
  border-radius: 4px;
  cursor: pointer;
  transition: background 0.2s;

  &:hover {
    background: var(--el-fill-color);
  }

  &.active {
    background: var(--el-color-primary-light-9);
  }

  .conv-title {
    font-size: 13px;
    color: var(--el-text-color-primary);
    white-space: nowrap;
    overflow: hidden;
    text-overflow: ellipsis;
  }

  .conv-meta {
    font-size: 12px;
    color: var(--el-text-color-secondary);
    margin-top: 2px;
  }
}

/* 右侧对话区 */
.chat-main {
  flex: 1;
  display: flex;
  flex-direction: column;
  min-width: 0;
}

.chat-messages {
  flex: 1;
  overflow-y: auto;
  padding: 12px;
  background: var(--el-fill-color-light);
  border-radius: 6px;
  margin-bottom: 12px;
}

/* 消息气泡 */
.msg-item {
  display: flex;
  gap: 10px;
  margin-bottom: 16px;

  .msg-avatar {
    width: 32px;
    height: 32px;
    border-radius: 50%;
    display: flex;
    align-items: center;
    justify-content: center;
    font-size: 13px;
    font-weight: 600;
    flex-shrink: 0;
  }

  .msg-body {
    flex: 1;
    min-width: 0;
  }

  .msg-role {
    font-size: 12px;
    color: var(--el-text-color-secondary);
    margin-bottom: 4px;
  }

  .msg-content {
    font-size: 14px;
    line-height: 1.7;
    white-space: pre-wrap;
    word-break: break-word;
  }

  .msg-images {
    display: flex;
    gap: 6px;
    flex-wrap: wrap;
    margin-top: 8px;
  }

  .msg-documents {
    display: flex;
    gap: 4px;
    flex-wrap: wrap;
    margin-top: 6px;
  }

  .doc-chip {
    display: inline-flex;
    align-items: center;
    gap: 4px;
  }

  .msg-image-thumb {
    width: 120px;
    height: 120px;
    object-fit: cover;
    border-radius: 6px;
    border: 1px solid var(--el-border-color-lighter);
    cursor: pointer;
  }

  .msg-meta {
    font-size: 12px;
    color: var(--el-text-color-placeholder);
    margin-top: 4px;
  }

  .msg-actions {
    margin-top: 4px;

    .el-button + .el-button {
      margin-left: 0;
    }
  }
}

.msg-user .msg-avatar {
  background: var(--el-color-primary-light-7);
  color: var(--el-color-primary);
}

.msg-assistant .msg-avatar {
  background: var(--el-color-success-light-7);
  color: var(--el-color-success);
}

/* 流式过程块 */
.rag-sources-block {
  margin-bottom: 12px;

  :deep(.el-collapse-item__header) {
    font-size: 13px;
    color: var(--el-color-success);
  }

  .rag-source-item {
    margin-bottom: 8px;
    padding: 8px;
    background: var(--el-color-success-light-9);
    border-radius: 4px;
    border-left: 3px solid var(--el-color-success);
  }

  .rag-source-header {
    display: flex;
    align-items: center;
    gap: 6px;
    margin-bottom: 4px;
    font-size: 12px;
  }

  .rag-source-score {
    color: var(--el-color-success);
    font-weight: 500;
  }

  .rag-source-doc {
    color: var(--el-text-color-secondary);
    font-family: monospace;
    font-size: 11px;
  }

  .rag-source-content {
    font-size: 12px;
    color: var(--el-text-color-regular);
    line-height: 1.6;
    white-space: pre-wrap;
    max-height: 100px;
    overflow-y: auto;
  }
}

.reasoning-block {
  margin-bottom: 12px;

  :deep(.el-collapse-item__header) {
    font-size: 13px;
    color: var(--el-text-color-secondary);
  }

  .reasoning-text {
    font-size: 13px;
    color: var(--el-text-color-secondary);
    white-space: pre-wrap;
    line-height: 1.6;
  }
}

.acting-block {
  margin-bottom: 12px;
  padding: 8px 12px;
  background: var(--el-color-warning-light-9);
  border-left: 3px solid var(--el-color-warning);
  border-radius: 4px;

  .acting-title {
    font-size: 13px;
    color: var(--el-color-warning);
    margin-bottom: 4px;
  }

  .acting-text {
    font-size: 13px;
    white-space: pre-wrap;
    line-height: 1.6;
  }
}

.current-response {
  animation: fade-in 0.2s;
}

.cursor {
  display: inline-block;
  margin-left: 2px;
  animation: blink 1s step-end infinite;
  color: var(--el-color-primary);
}

@keyframes blink {
  50% {
    opacity: 0;
  }
}

@keyframes fade-in {
  from {
    opacity: 0;
  }

  to {
    opacity: 1;
  }
}

.error-wrap {
  display: flex;
  align-items: center;
  gap: var(--lumina-spacing-sm);
  margin-top: 12px;
}

.error-wrap .error-block {
  margin-top: 0;
  flex: 1;
}

.error-block {
  margin-top: 12px;
}

.input-area {
  display: flex;
  flex-direction: column;
  gap: 8px;

  .actions {
    display: flex;
    align-items: center;
    justify-content: flex-end;
    gap: 8px;

    /* 会话模式靠左，发送 / 中断靠右 */
    .session-mode {
      margin-right: auto;
    }
  }
}

/* 工具栏 */
.chat-toolbar {
  display: flex;
  justify-content: flex-end;
  padding: 4px 0 8px;
}

/* 调试面板 — 右侧栏 */
.debug-sidebar {
  width: 280px;
  flex-shrink: 0;
  display: flex;
  flex-direction: column;
  background: var(--el-fill-color-light);
  border-radius: 6px;
  overflow: hidden;
  max-height: 100%;

  .debug-sidebar-header {
    display: flex;
    align-items: center;
    gap: 8px;
    padding: 10px 12px;
    border-bottom: 1px solid var(--el-border-color-lighter);
    flex-shrink: 0;

    .debug-sidebar-title {
      font-size: 14px;
      font-weight: 600;
    }
  }

  .debug-sidebar-body {
    flex: 1;
    overflow-y: auto;
  }

  .debug-section {
    padding: 10px 12px;
    border-bottom: 1px solid var(--el-border-color-extra-light);

    .debug-section-title {
      font-size: 12px;
      font-weight: 600;
      color: var(--el-text-color-secondary);
      margin-bottom: 8px;
    }
  }

  .debug-stats-grid {
    display: grid;
    grid-template-columns: 1fr 1fr;
    gap: 6px;

    .stat-card {
      text-align: center;
      padding: 8px 4px;
      background: var(--el-fill-color);
      border-radius: 4px;

      .stat-value {
        font-size: 18px;
        font-weight: 700;
        color: var(--el-color-primary);
      }

      .stat-label {
        font-size: 11px;
        color: var(--el-text-color-placeholder);
      }
    }
  }

  .debug-info-rows {
    .info-row {
      display: flex;
      justify-content: space-between;
      align-items: center;
      padding: 3px 0;
      font-size: 12px;

      .info-label {
        color: var(--el-text-color-secondary);
      }

      .info-value {
        color: var(--el-text-color-primary);
        font-weight: 500;
        font-family: monospace;
      }
    }
  }

  .debug-phase-bar {
    display: flex;
    height: 20px;
    border-radius: 4px;
    overflow: hidden;
    margin-bottom: 8px;

    .phase-segment {
      height: 100%;
      transition: width 0.3s;
      min-width: 2%;
    }

    .phase-init { background: var(--el-color-info-light-5); }
    .phase-reasoning { background: var(--el-color-primary-light-5); }
    .phase-acting { background: var(--el-color-warning-light-5); }
    .phase-generation { background: var(--el-color-success-light-5); }
  }

  .debug-phase-legend {
    display: flex;
    flex-wrap: wrap;
    gap: 4px 8px;

    .legend-item {
      display: flex;
      align-items: center;
      gap: 3px;
      font-size: 11px;
      color: var(--el-text-color-secondary);
      font-family: monospace;

      .dot {
        display: inline-block;
        width: 8px;
        height: 8px;
        border-radius: 2px;
      }

      .dot-init { background: var(--el-color-info-light-5); }
      .dot-reasoning { background: var(--el-color-primary-light-5); }
      .dot-acting { background: var(--el-color-warning-light-5); }
      .dot-generation { background: var(--el-color-success-light-5); }
    }
  }

  .debug-reasoning-text,
  .debug-acting-text {
    font-size: 12px;
    line-height: 1.6;
    white-space: pre-wrap;
    word-break: break-word;
    max-height: 150px;
    overflow-y: auto;
    color: var(--el-text-color-regular);
    font-family: monospace;
  }

  .debug-timeline {
    max-height: 250px;
    overflow-y: auto;
    font-family: monospace;
    font-size: 11px;

    .debug-event-row {
      display: flex;
      align-items: center;
      gap: 4px;
      padding: 2px 0;

      .ev-time {
        width: 60px;
        color: var(--el-text-color-placeholder);
        flex-shrink: 0;
      }

      .ev-preview {
        color: var(--el-text-color-secondary);
        white-space: nowrap;
        overflow: hidden;
        text-overflow: ellipsis;
        font-size: 11px;
      }
    }
  }
}

/* ---------- Responsive ---------- */
@media (max-width: 767px) {
  .chat-layout {
    flex-direction: column;
  }

  .conversation-sidebar {
    width: 100%;
    max-height: 120px;
    border-right: none;
    border-bottom: 1px solid var(--lumina-border);
  }

  .debug-sidebar {
    position: absolute;
    right: 0;
    top: 0;
    width: 100%;
    max-width: 320px;
    z-index: 20;
    box-shadow: var(--lumina-shadow-lg);
  }
}
</style>
