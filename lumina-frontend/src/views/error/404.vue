<template>
  <div class="not-found-page">
    <div class="not-found-content">
      <h1>404</h1>
      <p>{{ t('error.notFound') }}</p>
      <el-button type="primary" @click="goHome">{{ t('error.backHome') }}</el-button>
    </div>
  </div>
</template>

<script setup lang="ts">

defineOptions({ name: 'NotFound' })
import { useRouter } from 'vue-router'
import { useI18n } from 'vue-i18n'

const { t } = useI18n()
const router = useRouter()

const goHome = () => {
  router.push('/agent/list')
}
</script>

<style scoped lang="scss">
.not-found-page {
  display: flex;
  justify-content: center;
  align-items: center;
  width: 100%;
  height: 100vh;
  background-color: var(--lumina-bg-page);
}

.not-found-content {
  text-align: center;

  h1 {
    font-size: 120px;
    font-weight: 600;
    color: var(--el-color-primary);
    margin: 0 0 20px;
  }

  p {
    font-size: 18px;
    color: var(--lumina-text-secondary);
    margin: 0 0 30px;
  }
}

@media (max-width: 639px) {
  .not-found-content h1 { font-size: 80px; }
  .not-found-content p { font-size: 16px; }
}
</style>
