<template>
  <div class="login-page">
    <div class="login-bg-layer"></div>

    <!-- Language + Theme Switch -->
    <div class="login-toolbar">
      <div class="login-lang">
        <button
          v-for="lang in langOptions"
          :key="lang.code"
          :class="['login-lang-btn', { active: locale === lang.code }]"
          @click="switchLocale(lang.code)"
        >
          {{ lang.label }}
        </button>
      </div>
      <button class="login-theme-btn" :title="appStore.theme === 'dark' ? t('header.lightMode') : t('header.darkMode')" @click="appStore.toggleTheme()">
        <el-icon :size="18"><Sunny v-if="appStore.theme === 'dark'" /><Moon v-else /></el-icon>
      </button>
    </div>

    <div class="login-card">
      <!-- Brand Logo -->
      <div class="login-brand">
        <div class="login-logo">
          <svg viewBox="0 0 64 64" fill="none" xmlns="http://www.w3.org/2000/svg">
            <polygon
              points="32,4 58,19 58,49 32,64 6,49 6,19"
              fill="none"
              stroke="var(--lumina-primary)"
              stroke-width="2"
            />
            <polygon
              points="32,14 50,24.5 50,45.5 32,56 14,45.5 14,24.5"
              fill="none"
              stroke="var(--lumina-primary-light)"
              stroke-width="1.5"
              opacity="0.5"
            />
            <circle cx="32" cy="35" r="5" fill="var(--lumina-primary)" />
          </svg>
        </div>
        <h1 class="login-title">Lumina</h1>
        <p class="login-subtitle">{{ t('login.subtitle') }}</p>
      </div>

      <!-- 已按访问域名识别出租户：不再要求填写租户编码 -->
      <p v-if="tenantField === 'hidden'" class="login-tenant-hint" data-testid="login-tenant-hint">
        {{ t('login.loginToTenant', { name: resolvedTenantName || resolvedTenantCode }) }}
      </p>

      <!-- Form -->
      <el-form
        ref="formRef"
        :model="formData"
        :rules="formRules"
        class="login-form"
        @submit.prevent="handleLogin"
      >
        <el-form-item v-if="tenantField !== 'hidden'" prop="tenantCode">
          <el-input
            v-model="formData.tenantCode"
            :placeholder="tenantField === 'required' ? t('login.tenantCodeRequired') : t('login.tenantCodePlaceholder')"
            size="large"
            :prefix-icon="OfficeBuilding"
            clearable
            autocomplete="organization"
            data-testid="login-tenant-code"
            @keyup.enter="handleLogin"
          />
        </el-form-item>
        <el-form-item prop="username">
          <el-input
            v-model="formData.username"
            :placeholder="t('login.usernamePlaceholder')"
            size="large"
            :prefix-icon="User"
          />
        </el-form-item>
        <el-form-item prop="password">
          <el-input
            v-model="formData.password"
            type="password"
            :placeholder="t('login.passwordPlaceholder')"
            size="large"
            :prefix-icon="Lock"
            show-password
            @keyup.enter="handleLogin"
          />
        </el-form-item>
        <el-form-item>
          <el-button
            type="primary"
            size="large"
            :loading="loading"
            class="login-btn"
            @click="handleLogin"
          >
            {{ t('login.submit') }}
          </el-button>
        </el-form-item>
      </el-form>

      <!-- 三方登录（OAuth2 Provider 由后端配置启用） -->
      <template v-if="oauth2Providers.length > 0">
        <el-divider class="oauth2-divider">{{ t('login.oauth2.divider') }}</el-divider>
        <div class="oauth2-buttons">
          <el-button
            v-for="provider in oauth2Providers"
            :key="provider.name"
            size="large"
            class="oauth2-btn"
            @click="loginWithProvider(provider.name)"
          >
            {{ provider.displayName }}
          </el-button>
        </div>
      </template>

      <p class="login-footer-text">{{ t('login.footerHint') }}</p>
    </div>
  </div>
</template>

<script setup lang="ts">

defineOptions({ name: 'LoginPage' })
import { ref, reactive, computed, onMounted } from 'vue'
import { useRouter } from 'vue-router'
import { User, Lock, Sunny, Moon, OfficeBuilding } from '@element-plus/icons-vue'
import { ElMessage, type FormInstance } from 'element-plus'
import { useI18n } from 'vue-i18n'
import request from '@/api/request'
import type { LoginConfigVO, R } from '@/types/api'
import { getLoginConfig } from '@/api/modules/system-tenant'
import { useUserStore, useAppStore } from '@/stores'
import { errorMessage } from '@/utils/error'

const { t, locale, availableLocales } = useI18n()
const router = useRouter()
const userStore = useUserStore()
const appStore = useAppStore()

const langOptions = computed(() => availableLocales.map(code => ({
  code,
  label: code === 'zh-CN' ? '中文' : 'EN'
})))

function switchLocale(code: string) {
  locale.value = code
  localStorage.setItem('lumina-lang', code)
}

const formRef = ref<FormInstance>()
const loading = ref(false)

// 上次登录使用的租户编码：多租户用户不必每次重填（平台账号留空，不保存）
const TENANT_CODE_KEY = 'lumina-tenant-code'
const tenantField = ref<LoginConfigVO['tenantField']>('optional')
const resolvedTenantCode = ref('')
const resolvedTenantName = ref('')
const formData = reactive({
  tenantCode: localStorage.getItem(TENANT_CODE_KEY) || '',
  username: '',
  password: ''
})

const formRules = reactive({
  tenantCode: [
    {
      // 仅当服务端要求必须提供租户编码时才校验
      validator: (_rule: unknown, value: string, callback: (error?: Error) => void) => {
        if (tenantField.value === 'required' && !String(value || '').trim()) {
          callback(new Error(t('login.tenantCodeRequired')))
          return
        }
        callback()
      },
      trigger: 'blur'
    }
  ],
  username: [
    { required: true, message: () => t('login.usernameRequired'), trigger: 'blur' }
  ],
  password: [
    { required: true, message: () => t('login.passwordRequired'), trigger: 'blur' }
  ]
})

async function handleLogin() {
  if (!formRef.value) return
  const valid = await formRef.value.validate().catch(() => false)
  if (!valid) return

  loading.value = true
  try {
    const tenantCode = formData.tenantCode.trim()
    await userStore.login(formData.username, formData.password, tenantCode)
    if (tenantCode) {
      localStorage.setItem(TENANT_CODE_KEY, tenantCode)
    } else {
      localStorage.removeItem(TENANT_CODE_KEY)
    }
    ElMessage.success(t('login.success'))
    router.push('/')
  } catch (err) {
    ElMessage.error(errorMessage(err) || t('login.error'))
  } finally {
    loading.value = false
  }
}

// ==================== 租户字段 ====================
onMounted(async () => {
  try {
    const res = await getLoginConfig()
    tenantField.value = res.data?.tenantField || 'optional'
    resolvedTenantCode.value = res.data?.resolvedTenantCode || ''
    resolvedTenantName.value = res.data?.resolvedTenantName || ''
  } catch {
    // 读不到配置时按默认方式呈现（可选），不影响登录
  }
})

// ==================== 三方登录（OAuth2） ====================
interface OAuth2Provider { name: string; displayName: string }
const oauth2Providers = ref<OAuth2Provider[]>([])

onMounted(async () => {
  try {
    const res = await request.get<R<OAuth2Provider[]>>('/api/v1/base/auth/oauth2/providers')
    oauth2Providers.value = res.data || []
  } catch {
    oauth2Providers.value = [] // 未配置时静默隐藏
  }
})

function loginWithProvider(provider: string) {
  const base = import.meta.env.VITE_API_BASE_URL || ''
  window.location.href = `${base}/api/v1/base/auth/oauth2/${provider}/authorize`
}
</script>

<style scoped>
/* ============================================
   Login Page — Studio Indigo 企业级
   亮色默认 + 暗色自动跟随
   ============================================ */

.login-page {
  position: relative;
  min-height: 100vh;
  display: flex;
  align-items: center;
  justify-content: center;
  background-color: var(--lumina-bg-page);
  overflow: hidden;
  font-family: var(--lumina-font-body);
  padding: var(--lumina-spacing-lg);
}

/* ---------- 右上角工具栏（语言 + 主题） ---------- */
.login-toolbar {
  position: absolute;
  top: var(--lumina-spacing-lg);
  right: var(--lumina-spacing-lg);
  z-index: 2;
  display: flex;
  align-items: center;
  gap: var(--lumina-spacing-sm);
}

.login-lang {
  display: flex;
  align-items: center;
  background: var(--lumina-bg-card);
  border: 1px solid var(--lumina-border);
  border-radius: var(--lumina-radius-full);
  padding: 2px;
}

.login-lang-btn {
  padding: 4px 12px;
  border: none;
  border-radius: var(--lumina-radius-full);
  background: transparent;
  color: var(--lumina-text-secondary);
  font-family: var(--lumina-font-body);
  font-size: var(--lumina-font-size-xs);
  font-weight: var(--lumina-font-weight-medium);
  cursor: pointer;
  transition:
    color var(--lumina-transition-fast),
    background var(--lumina-transition-fast);
}

.login-lang-btn:hover {
  color: var(--lumina-text-primary);
}

.login-lang-btn.active {
  background: var(--lumina-primary);
  color: var(--lumina-text-on-brand);
}

.login-theme-btn {
  display: flex;
  align-items: center;
  justify-content: center;
  width: 36px;
  height: 36px;
  border: 1px solid var(--lumina-border);
  border-radius: var(--lumina-radius-full);
  background: var(--lumina-bg-card);
  color: var(--lumina-text-secondary);
  cursor: pointer;
  transition:
    color var(--lumina-transition-fast),
    border-color var(--lumina-transition-fast);
}

.login-theme-btn:hover {
  color: var(--lumina-primary);
  border-color: var(--lumina-border-hover);
}

/* ---------- 背景装饰 ---------- */
.login-bg-layer {
  position: absolute;
  inset: 0;
  background-image: radial-gradient(
    circle,
    rgba(var(--lumina-primary-rgb), 0.04) 1px,
    transparent 1px
  );
  background-size: 32px 32px;
  z-index: 0;
  pointer-events: none;
}

/* ---------- 登录卡片 ---------- */
.login-card {
  position: relative;
  z-index: 1;
  width: 100%;
  max-width: 400px;
  padding: var(--lumina-spacing-2xl) var(--lumina-spacing-xl) var(--lumina-spacing-xl);
  background: var(--lumina-bg-card);
  border: 1px solid var(--lumina-border);
  border-radius: var(--lumina-radius-xl);
  box-shadow: var(--lumina-shadow-lg);
  animation: login-fade-in 0.5s var(--lumina-ease-out) both;
}

@keyframes login-fade-in {
  from {
    opacity: 0;
    transform: translateY(16px);
  }

  to {
    opacity: 1;
    transform: translateY(0);
  }
}

/* ---------- 品牌区域 ---------- */
.login-brand {
  text-align: center;
  margin-bottom: var(--lumina-spacing-xl);
}

.login-logo {
  display: flex;
  justify-content: center;
  margin-bottom: var(--lumina-spacing-md);
}

.login-logo svg {
  width: 64px;
  height: 64px;
}

.login-title {
  font-family: var(--lumina-font-display);
  font-size: var(--lumina-font-size-3xl);
  font-weight: var(--lumina-font-weight-bold);
  letter-spacing: -0.02em;
  margin: 0 0 var(--lumina-spacing-xs) 0;
  color: var(--lumina-text-primary);
}

.login-subtitle {
  margin: 0;
  font-size: var(--lumina-font-size-base);
  color: var(--lumina-text-secondary);
  line-height: var(--lumina-line-height-base);
}

/* ---------- 表单 ---------- */
.login-form {
  display: flex;
  flex-direction: column;
}

.login-form :deep(.el-form-item) {
  margin-bottom: var(--lumina-spacing-md);
}

/* ---------- 提交按钮 ---------- */
.login-btn {
  width: 100%;
  margin-top: var(--lumina-spacing-sm);
  height: 46px;
  font-family: var(--lumina-font-display);
  font-size: var(--lumina-font-size-md);
  font-weight: var(--lumina-font-weight-semibold);
  border-radius: var(--lumina-radius-md);
}

/* ---------- 底部提示 ---------- */
.login-tenant-hint {
  text-align: center;
  margin: 0 0 var(--lumina-spacing-sm) 0;
  font-size: var(--lumina-font-size-sm);
  color: var(--lumina-text-secondary);
}

.login-footer-text {
  text-align: center;
  margin: var(--lumina-spacing-lg) 0 0 0;
  font-size: var(--lumina-font-size-xs);
  color: var(--lumina-text-muted);
}

/* ---------- 三方登录 ---------- */
.oauth2-divider {
  margin: var(--lumina-spacing-md, 16px) 0;
}

.oauth2-buttons {
  display: flex;
  flex-direction: column;
  gap: var(--lumina-spacing-sm, 8px);
}

.oauth2-btn {
  width: 100%;
}

/* ---------- 响应式 ---------- */
@media (max-width: 480px) {
  .login-card {
    max-width: 100%;
    padding: var(--lumina-spacing-xl) var(--lumina-spacing-lg);
    border-radius: var(--lumina-radius-lg);
  }
}
</style>
