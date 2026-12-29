/**
 * 代码里用到的语言键必须真的存在、而且能被 vue-i18n 编译（中英文都是）
 *
 * 缺键时页面不报错，只是把键名原样显示出来（"common.tips" 这种）；语言包的"键一致"单测
 * 只比较两个语言文件，发现不了"代码里写了一个两边都没有的键"。这里扫描源码里字面量写法的
 * t('a.b.c') / $t('a.b.c')，逐个用真实的语言包解析。
 * 文案里字面量的花括号（示例 JSON、{变量名}）在 vue-i18n 的消息语法里是插值占位符，
 * 编译不过时 t() 直接抛 SyntaxError、组件渲染中断——这里一并抓出来。
 * 动态拼出来的键（t(`trace.status.${status}`)）扫不到，由对应页面的单测用真实文案断言。
 */
import { describe, it, expect } from 'vitest'
import { createI18n } from 'vue-i18n'
import fs from 'node:fs'
import path from 'node:path'
import zhCN from '../zh-CN'
import en from '../en'

const srcRoot = path.resolve(process.cwd(), 'src')

function walk(dir: string, out: string[] = []): string[] {
  for (const entry of fs.readdirSync(dir, { withFileTypes: true })) {
    const full = path.join(dir, entry.name)
    if (entry.isDirectory()) {
      if (entry.name === '__tests__' || entry.name === 'node_modules') continue
      walk(full, out)
    } else if (/\.(vue|ts)$/.test(full) && !/[\\/]locales[\\/]index\.ts$/.test(full)) {
      out.push(full)
    }
  }
  return out
}

/** 源码里字面量写法的语言键 → 出现位置 */
function literalKeys(): Map<string, string[]> {
  const keys = new Map<string, string[]>()
  for (const file of walk(srcRoot)) {
    const rel = path.relative(srcRoot, file).split(path.sep).join('/')
    const source = fs.readFileSync(file, 'utf8')
    // t('a.b') / $t('a.b') / t("a.b")：键至少带一个点（顶层段名.键名），避免把别的同名函数当成翻译
    for (const match of source.matchAll(/\bt\(\s*(['"`])([a-z][a-zA-Z0-9]*(?:\.[a-zA-Z0-9_]+)+)\1/g)) {
      const where = `${rel}:${source.slice(0, match.index).split('\n').length}`
      if (!keys.has(match[2])) keys.set(match[2], [])
      keys.get(match[2])!.push(where)
    }
  }
  return keys
}

// 各自只装一种语言，不让 fallbackLocale 用中文顶替缺失的英文
const zh = createI18n({ legacy: false, locale: 'zh-CN', messages: { 'zh-CN': zhCN } })
const i18nEn = createI18n({ legacy: false, locale: 'en', messages: { en } })

/** 解析一个键：缺失 → '缺失'，编译失败 → 错误信息，正常 → 文案 */
function resolve(i18n: { global: { t: (key: string) => string } }, key: string): string {
  try {
    const text = i18n.global.t(key)
    // vue-i18n 对缺失的键原样返回键名
    return text === key ? '<<缺失>>' : text
  } catch (err) {
    return `<<编译失败>> ${(err as Error).message.split('\n')[0]}`
  }
}

/** 语言包里的全部叶子文案 → [键名, 文案] */
function leafEntries(messages: unknown, prefix = ''): [string, unknown][] {
  if (messages && typeof messages === 'object') {
    return Object.entries(messages).flatMap(([k, v]) => leafEntries(v, prefix ? `${prefix}.${k}` : k))
  }
  return prefix ? [[prefix, messages]] : []
}

function leafKeys(messages: unknown): string[] {
  return leafEntries(messages).map(([key]) => key)
}

describe('语言键存在性与可编译', () => {
  const keys = literalKeys()

  it('扫到了源码里的语言键', () => {
    expect(keys.size).toBeGreaterThan(300)
  })

  it('代码里写死的语言键在中英文语言包里都有', () => {
    const problems: string[] = []
    for (const [key, where] of keys) {
      if (resolve(zh, key) === '<<缺失>>') problems.push(`zh-CN 缺 ${key}（${where[0]}）`)
      if (resolve(i18nEn, key) === '<<缺失>>') problems.push(`en 缺 ${key}（${where[0]}）`)
    }
    expect(problems, problems.join('\n')).toEqual([])
  })

  it('两个语言包里的每一条文案都能被 vue-i18n 编译', () => {
    const problems: string[] = []
    for (const [lang, i18n, messages] of [['zh-CN', zh, zhCN], ['en', i18nEn, en]] as const) {
      for (const key of leafKeys(messages)) {
        const text = resolve(i18n, key)
        if (text.startsWith('<<编译失败>>')) problems.push(`${lang} ${key}: ${text}`)
      }
    }
    expect(problems, problems.join('\n')).toEqual([])
  })

  it('文案里的花括号 / @ / | 都是 {\'x\'} 转义过的字面量（否则会被当成插值占位、链接消息或复数分隔符）', () => {
    const problems: string[] = []
    for (const [lang, messages] of [['zh-CN', zhCN], ['en', en]] as const) {
      for (const [key, raw] of leafEntries(messages)) {
        if (typeof raw !== 'string') continue
        // 示例 JSON、{变量名}、正则的 {2} 这类字面量按 vue-i18n 的写法转义成 {'{'}…{'}'}；带参数的 {name} 占位符才是插值
        const unescaped = raw
          .replace(/\{'[^']*'\}/g, '')
          .replace(/\{[A-Za-z_][A-Za-z0-9_]*\}/g, '')
          .match(/[{}@|]/)
        if (unescaped) problems.push(`${lang} ${key}: 未转义的 "${unescaped[0]}" ← ${raw}`)
        // 语言包是 JS 字符串、不经 HTML 解析：引号写成了 &quot; 就会原样显示
        const entity = raw.match(/&(?:[a-zA-Z]+|#\d+);/)
        if (entity) problems.push(`${lang} ${key}: HTML 实体 "${entity[0]}" ← ${raw}`)
      }
    }
    expect(problems, problems.join('\n')).toEqual([])
  })

  it('这些键的英文文案里没有残留中文', () => {
    const leftover = [...keys.keys()]
      .map((key) => [key, resolve(i18nEn, key)] as const)
      .filter(([, text]) => /[\u4e00-\u9fff]/.test(text))
      .map(([key, text]) => `${key}: ${text}`)
    expect(leftover, leftover.join('\n')).toEqual([])
  })
})
