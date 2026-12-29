/**
 * 页面标题的多语言回归
 *
 * 路由的 meta.title 与权限表里的菜单名都是中文字面量，靠 titleKeyMap 换成语言键再翻译。
 * 后来加的页面（推理追踪 / 技能管理 / 分享中心 / 策略护栏…）没有登记时，英文模式下侧边栏就显示中文——
 * 语言包单测只校验中英文键一致，发现不了"这个标题根本没人映射"。
 */
import { describe, it, expect } from 'vitest'
import { createI18n } from 'vue-i18n'
import { localizeTitle, formatDocumentTitle } from '../title'
import zhCN from '@/locales/zh-CN'
import en from '@/locales/en'
import type { AppRouteRecordRaw } from '@/types/router'
import {
  agentRoutes, basicRoutes, systemRoutes, knowledgeRoutes, monitorRoutes, workflowRoutes, promptRoutes,
  skillRoutes, shareRoutes, costRoutes, budgetRoutes, evaluationRoutes, knowledgeBaseRoutes, abTestRoutes,
  memoryRoutes, notificationRoutes,
} from '@/router/modules'

const allRoutes: AppRouteRecordRaw[] = [
  ...basicRoutes, ...agentRoutes, ...systemRoutes, ...knowledgeRoutes, ...monitorRoutes, ...workflowRoutes,
  ...promptRoutes, ...skillRoutes, ...shareRoutes, ...costRoutes, ...budgetRoutes,
  ...evaluationRoutes, ...knowledgeBaseRoutes, ...abTestRoutes, ...memoryRoutes, ...notificationRoutes,
]

function allTitles(): string[] {
  const titles = new Set<string>()
  const walk = (routes: AppRouteRecordRaw[]) => {
    for (const route of routes) {
      const title = route.meta?.title
      if (typeof title === 'string' && title) titles.add(title)
      if (route.children) walk(route.children as AppRouteRecordRaw[])
    }
  }
  walk(allRoutes)
  return [...titles]
}

const zh = createI18n({ legacy: false, locale: 'zh-CN', messages: { 'zh-CN': zhCN } })
const i18nEn = createI18n({ legacy: false, locale: 'en', messages: { en } })

describe('页面标题多语言', () => {
  it('每条路由的标题都能翻成中英文（没有登记的标题在英文模式下会原样显示中文）', () => {
    const titles = allTitles()
    expect(titles.length).toBeGreaterThan(20)
    for (const title of titles) {
      const zhText = localizeTitle(title, zh.global.t)
      const enText = localizeTitle(title, i18nEn.global.t)
      // 中文是登记后的文案（"可视化设计" → "可视化设计器"，与侧边栏一致），不能是空或键名；
      // 英文不能还是中文、也不能是语言包里缺键时原样返回的键名（route.xxx / menu.xxx）
      expect(zhText, title).not.toBe('')
      expect(zhText, title).not.toMatch(/^route\.[a-zA-Z.]+$|^menu\.[a-zA-Z.]+$/)
      expect(enText, title).not.toBe(title)
      expect(enText, title).not.toMatch(/^route\.[a-zA-Z.]+$|^menu\.[a-zA-Z.]+$/)
      expect(enText, title).not.toMatch(/[\u4e00-\u9fff]/)
    }
  })

  it('没登记的标题原样返回，不丢字', () => {
    expect(localizeTitle('临时页面', zh.global.t)).toBe('临时页面')
    expect(localizeTitle(undefined, zh.global.t)).toBe('')
  })

  it('标签页标题："<页标题> - <应用名>"，缺哪一半都不留分隔符', () => {
    expect(formatDocumentTitle('Agent 列表', 'Lumina')).toBe('Agent 列表 - Lumina')
    expect(formatDocumentTitle('Agent 列表', undefined)).toBe('Agent 列表')
    expect(formatDocumentTitle('', 'Lumina')).toBe('Lumina')
    expect(formatDocumentTitle('', undefined)).toBe('')
  })
})
