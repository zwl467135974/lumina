import pluginVue from 'eslint-plugin-vue'
import { defineConfigWithVueTs, vueTsConfigs } from '@vue/eslint-config-typescript'
import skipFormatting from '@vue/eslint-config-prettier/skip-formatting'

export default defineConfigWithVueTs(
  {
    name: 'lumina/files-to-lint',
    files: ['**/*.{ts,mts,tsx,vue}'],
  },

  {
    name: 'lumina/files-to-ignore',
    ignores: ['**/dist/**', '**/dist-ssr/**', '**/coverage/**', '**/node_modules/**'],
  },

  pluginVue.configs['flat/recommended'],
  vueTsConfigs.recommended,
  skipFormatting,

  {
    name: 'lumina/tests',
    files: ['**/__tests__/**/*.ts'],
    rules: {
      // 单测经常要探组件内部状态（vm as any）、按接口的真实形态拼数据；这里不追究 any，业务代码照常禁止
      '@typescript-eslint/no-explicit-any': 'off',
    },
  },
)
