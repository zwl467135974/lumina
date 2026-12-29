<template>
  <div class="public-share-page" :class="{ 'is-embed': embed }">
    <div class="share-shell">
      <header v-if="info" class="share-header">
        <div class="brand-avatar">{{ avatarLetter }}</div>
        <div class="brand-text">
          <h1 class="brand-title">{{ info.agentName || info.name || t('publicShare.title') }}</h1>
          <p v-if="info.agentDescription" class="brand-desc">{{ info.agentDescription }}</p>
        </div>
        <el-button v-if="messages.length > 0" class="new-chat" size="small" @click="newChat">
          {{ t('publicShare.newChat') }}
        </el-button>
      </header>

      <main ref="scrollRef" class="chat-body">
        <div v-if="loading" class="state-block">
          <el-icon class="is-loading"><Loading /></el-icon>
        </div>
        <div v-else-if="!info" class="state-block error-block">
          <h2>{{ t('publicShare.invalidTitle') }}</h2>
          <p>{{ loadError || t('publicShare.invalidDesc') }}</p>
          <el-button size="small" @click="loadInfo">{{ t('publicShare.retry') }}</el-button>
        </div>
        <template v-else>
          <div class="welcome-card">
            <div class="welcome-title">{{ info.name || info.agentName }}</div>
            <p class="welcome-text">{{ info.welcomeMessage || t('publicShare.welcomeDefault') }}</p>
          </div>

          <div v-for="msg in messages" :key="msg.id" class="message-row" :class="msg.role">
            <div class="message-bubble" :class="{ 'is-error': msg.error }">
              <div v-if="msg.role === 'assistant' && !msg.content" class="thinking">
                {{ streaming ? t('publicShare.thinking') : '' }}
              </div>
              <div v-else class="message-content">
                {{ msg.content }}<span v-if="msg.role === 'assistant' && streaming && msg.id === activeId" class="cursor">▋</span>
              </div>
            </div>
          </div>
        </template>
      </main>

      <footer v-if="info" class="composer">
        <el-input
          v-model="input"
          type="textarea"
          :rows="2"
          resize="none"
          :placeholder="t('publicShare.inputPlaceholder')"
          :disabled="streaming"
          @keydown.enter.exact.prevent="send"
        />
        <el-button v-if="streaming" class="send-btn" @click="stop">{{ t('publicShare.stop') }}</el-button>
        <el-button v-else type="primary" class="send-btn" :disabled="!input.trim()" @click="send">
          {{ t('publicShare.send') }}
        </el-button>
      </footer>
      <div v-if="!embed && info" class="powered">{{ t('publicShare.poweredBy') }}</div>
    </div>
  </div>
</template>

<script setup lang="ts">

defineOptions({ name: 'PublicShare' })
import { computed, nextTick, onBeforeUnmount, onMounted, reactive, ref } from 'vue'
import { useRoute } from 'vue-router'
import { useI18n } from 'vue-i18n'
import { Loading } from '@element-plus/icons-vue'
import {
  getPublicShareInfo,
  streamPublicShareChat,
  PublicShareHttpError,
  type PublicShareInfo
} from '@/api/modules/public-share'

interface ChatMessage {
  id: number
  role: 'user' | 'assistant'
  content: string
  error?: boolean
}

withDefaults(defineProps<{ embed?: boolean }>(), { embed: false })
const route = useRoute()
const { t } = useI18n()

const token = computed(() => String(route.params.token || ''))
const loading = ref(true)
const loadError = ref('')
const info = ref<PublicShareInfo | null>(null)
const messages = ref<ChatMessage[]>([])
const input = ref('')
const streaming = ref(false)
const activeId = ref<number | null>(null)
const conversationId = ref<string | undefined>(undefined)
const scrollRef = ref<HTMLElement | null>(null)
let controller: AbortController | undefined
let messageSeq = 0

const avatarLetter = computed(() => (info.value?.agentName || info.value?.name || 'A').slice(0, 1).toUpperCase())

const scrollToBottom = () => {
  nextTick(() => {
    const el = scrollRef.value
    if (el) el.scrollTop = el.scrollHeight
  })
}

const loadInfo = async () => {
  loading.value = true
  loadError.value = ''
  try {
    info.value = await getPublicShareInfo(token.value)
  } catch (e) {
    info.value = null
    if (e instanceof PublicShareHttpError && e.status === 0) {
      loadError.value = t('publicShare.networkError')
    } else if (e instanceof Error && e.message) {
      loadError.value = e.message
    } else {
      loadError.value = t('publicShare.invalidDesc')
    }
  } finally {
    loading.value = false
  }
}

const send = () => {
  const text = input.value.trim()
  if (!text || streaming.value || !info.value) return
  input.value = ''
  messages.value.push(reactive<ChatMessage>({ id: ++messageSeq, role: 'user', content: text }))
  const assistant = reactive<ChatMessage>({ id: ++messageSeq, role: 'assistant', content: '' })
  messages.value.push(assistant)
  activeId.value = assistant.id
  streaming.value = true
  scrollToBottom()

  controller = streamPublicShareChat(token.value, { message: text, conversationId: conversationId.value }, {
    onConversationId: (id) => {
      conversationId.value = id
    },
    onChunk: (chunk) => {
      if (chunk.type === 'FINAL') {
        assistant.content += chunk.content || ''
      } else if (chunk.type === 'ERROR') {
        assistant.content = chunk.content || t('publicShare.networkError')
        assistant.error = true
      }
      scrollToBottom()
    },
    onError: (err) => {
      if (!assistant.content) {
        assistant.content = err.message || t('publicShare.networkError')
      }
      assistant.error = true
      streaming.value = false
      scrollToBottom()
    },
    onClose: () => {
      streaming.value = false
      scrollToBottom()
    }
  })
}

const stop = () => {
  controller?.abort()
  streaming.value = false
  controller = undefined
}

const newChat = () => {
  stop()
  messages.value = []
  conversationId.value = undefined
  activeId.value = null
}

onMounted(loadInfo)
onBeforeUnmount(() => stop())
</script>

<style scoped lang="scss">
.public-share-page {
  min-height: 100vh;
  display: flex;
  justify-content: center;
  padding: 32px 16px;
  box-sizing: border-box;
  background: var(--lumina-bg-page);
}

.public-share-page.is-embed {
  padding: 0;
  background: var(--lumina-bg-base);
}

.share-shell {
  width: 100%;
  max-width: 860px;
  height: calc(100vh - 64px);
  min-height: 420px;
  display: flex;
  flex-direction: column;
  overflow: hidden;
  background: var(--lumina-bg-card);
  border: 1px solid var(--lumina-border-light);
  border-radius: var(--lumina-radius-xl);
  box-shadow: var(--lumina-shadow-md);
}

.is-embed .share-shell {
  max-width: none;
  height: 100vh;
  min-height: 0;
  border: none;
  border-radius: 0;
  box-shadow: none;
}

.share-header {
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 16px 20px;
  border-bottom: 1px solid var(--lumina-border-lighter);
  background: var(--lumina-bg-base);
}

.brand-avatar {
  width: 40px;
  height: 40px;
  flex-shrink: 0;
  display: flex;
  align-items: center;
  justify-content: center;
  border-radius: var(--lumina-radius-full);
  background: var(--lumina-primary);
  color: var(--lumina-text-on-brand);
  font-weight: var(--lumina-font-weight-semibold);
  font-size: var(--lumina-font-size-lg);
}

.brand-text {
  flex: 1;
  min-width: 0;
}

.brand-title {
  margin: 0;
  color: var(--lumina-text-primary);
  font-size: var(--lumina-font-size-lg);
  font-weight: var(--lumina-font-weight-semibold);
  line-height: var(--lumina-line-height-tight);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.brand-desc {
  margin: 4px 0 0;
  color: var(--lumina-text-secondary);
  font-size: var(--lumina-font-size-xs);
  line-height: var(--lumina-line-height-base);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.chat-body {
  flex: 1;
  min-height: 0;
  overflow-y: auto;
  padding: 20px;
  background: var(--lumina-bg-elevated);
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.state-block {
  flex: 1;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 10px;
  color: var(--lumina-text-secondary);
  text-align: center;
}

.error-block h2 {
  margin: 0;
  color: var(--lumina-text-primary);
  font-size: var(--lumina-font-size-lg);
}

.error-block p {
  margin: 0;
  max-width: 420px;
  line-height: var(--lumina-line-height-relaxed);
}

.welcome-card {
  align-self: flex-start;
  max-width: 88%;
  padding: 14px 16px;
  border-radius: var(--lumina-radius-lg);
  background: var(--lumina-bg-card);
  border: 1px solid var(--lumina-border-light);
}

.welcome-title {
  color: var(--lumina-primary);
  font-weight: var(--lumina-font-weight-medium);
  margin-bottom: 4px;
}

.welcome-text {
  margin: 0;
  color: var(--lumina-text-regular);
  line-height: var(--lumina-line-height-relaxed);
  white-space: pre-wrap;
}

.message-row {
  display: flex;
}

.message-row.user {
  justify-content: flex-end;
}

.message-bubble {
  max-width: 80%;
  padding: 10px 14px;
  border-radius: var(--lumina-radius-lg);
  background: var(--lumina-bg-card);
  border: 1px solid var(--lumina-border-light);
  line-height: var(--lumina-line-height-relaxed);
}

.message-row.user .message-bubble {
  background: var(--lumina-primary);
  border-color: var(--lumina-primary);
  color: var(--lumina-text-on-brand);
}

.message-bubble.is-error {
  border-color: var(--lumina-danger-light);
  color: var(--lumina-danger);
}

.message-content {
  white-space: pre-wrap;
  word-break: break-word;
}

.thinking {
  color: var(--lumina-text-muted);
}

.cursor {
  margin-left: 2px;
  color: var(--lumina-primary);
}

.composer {
  display: flex;
  align-items: flex-end;
  gap: 10px;
  padding: 12px 16px;
  border-top: 1px solid var(--lumina-border-lighter);
  background: var(--lumina-bg-base);
}

.composer :deep(.el-textarea) {
  flex: 1;
}

.send-btn {
  flex-shrink: 0;
  height: 40px;
}

.powered {
  padding: 6px 0 10px;
  text-align: center;
  color: var(--lumina-text-muted);
  font-size: var(--lumina-font-size-xs);
  background: var(--lumina-bg-base);
}
</style>
