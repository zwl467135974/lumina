/**
 * 组件之外使用的翻译函数
 *
 * 请求拦截器、API 模块、路由守卫不在组件 setup 里运行，拿不到 useI18n()；
 * 它们直接用全局 i18n 实例。createI18n 以 legacy: false 创建，global 是组合式 API 的 Composer。
 */
import type { Composer } from 'vue-i18n'
import i18n from '@/locales'

export const i18nGlobal = i18n.global as Composer

/** 与 useI18n().t 同一个函数：语言切换后下一次调用就返回新语言的文案 */
export const t = i18nGlobal.t
