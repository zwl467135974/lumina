/**
 * 前端用到的权限码必须是后端真实声明的
 *
 * 前端隐藏按钮 / 守卫路由依赖权限码字符串。权限码写错（比如系统管理页曾用 user:view，
 * 而后端与权限表里是 system:user:list）时，有权限的用户反而被挡在外面。
 * 这里扫描后端 Controller 的 @RequirePermission，要求前端引用的每一个码都在其中；
 * "后端声明的码必须存在于权限表"由后端测试 PermissionCodeExistenceTest 保证，两段接起来闭环。
 */
import { describe, it, expect } from 'vitest'
import fs from 'node:fs'
import path from 'node:path'

// vitest 在包根目录（lumina-frontend/）下运行；后端源码在仓库的 lumina-modules/
const frontendSrc = path.resolve(process.cwd(), 'src')
const backendModules = path.resolve(process.cwd(), '..', 'lumina-modules')

function walk(dir: string, filter: (file: string) => boolean, out: string[] = []): string[] {
  for (const entry of fs.readdirSync(dir, { withFileTypes: true })) {
    const full = path.join(dir, entry.name)
    if (entry.isDirectory()) {
      if (entry.name === '__tests__' || entry.name === 'node_modules') continue
      walk(full, filter, out)
    } else if (filter(full)) {
      out.push(full)
    }
  }
  return out
}

function read(file: string): string {
  return fs.readFileSync(file, 'utf8')
}

/** 前端引用权限码的三种写法 */
function frontendCodes(): Map<string, string[]> {
  const codes = new Map<string, string[]>()
  const record = (code: string, where: string) => {
    if (!codes.has(code)) codes.set(code, [])
    codes.get(code)!.push(where)
  }
  // 指令自己的文档里也写着用法示例，不算引用
  const files = walk(frontendSrc, (f) => /\.(vue|ts)$/.test(f) && !/\.test\.ts$/.test(f)
    && !/[\\/]directives[\\/]permission\.ts$/.test(f))
  for (const file of files) {
    const rel = path.relative(frontendSrc, file).split(path.sep).join('/')
    const source = read(file)
    for (const match of source.matchAll(/v-permission="'([^']+)'"/g)) record(match[1], `${rel} v-permission`)
    for (const match of source.matchAll(/hasPermission\('([^']+)'\)/g)) record(match[1], `${rel} hasPermission`)
    // 导出的权限常量（如 YOLO_PERMISSION）：模板与判断里通过常量引用，字符串只在这里出现一次
    for (const match of source.matchAll(/export const ([A-Z0-9_]+_PERMISSION[A-Z0-9_]*) = '([^']+)'/g)) {
      record(match[2], `${rel} ${match[1]}`)
    }
    for (const block of source.matchAll(/permissions:\s*\[([^\]]*)\]/g)) {
      for (const match of block[1].matchAll(/'([^']+)'/g)) record(match[1], `${rel} route meta`)
    }
  }
  return codes
}

/** 后端 Controller 上 @RequirePermission 声明的权限码 */
function backendCodes(): Set<string> {
  const codes = new Set<string>()
  const files = walk(backendModules, (f) => /[/\\]api[/\\]controller[/\\][A-Za-z]+Controller\.java$/.test(f))
  for (const file of files) {
    for (const annotation of read(file).matchAll(/@RequirePermission\(([^)]*)\)/g)) {
      for (const code of annotation[1].matchAll(/"([^"]+)"/g)) codes.add(code[1])
    }
  }
  return codes
}

/**
 * 不在任何端点注解上、由服务层规则在用的权限码。
 * 每一项都要写清楚后端在哪里用；并且必须在下面的用例里确认它确实存在于权限表的迁移脚本中。
 */
const SERVICE_RULE_PERMISSIONS = new Map([
  // ToolApprovalService.APPROVAL_PERMISSION：发起人之外谁能审批工具调用；AgentServiceImpl 用它决定 YOLO 是否生效
  ['agent:tool-approval', 'ToolApprovalService / AgentServiceImpl.normalizeSessionMode'],
])

/** 权限表迁移脚本里出现过的权限码（取 SQL 里形如 a:b 或 a:b:c 的小写串，是权限码的超集） */
function seededCodes(): Set<string> {
  const codes = new Set<string>()
  const migrations = path.join(backendModules, 'lumina-business-base', 'src', 'main', 'resources', 'db', 'migration')
  for (const file of walk(migrations, (f) => f.endsWith('.sql'))) {
    for (const match of read(file).matchAll(/'([a-z0-9-]+(?::[a-z0-9-]+)+)'/g)) codes.add(match[1])
  }
  return codes
}

describe('前端权限码与后端一致', () => {
  const declared = backendCodes()
  const used = frontendCodes()
  const seeded = seededCodes()

  it('能从后端扫到权限注解', () => {
    expect(declared.size).toBeGreaterThan(50)
  })

  it('前端引用的每一个权限码都有后端注解在用，或属于写明用途的服务层规则', () => {
    const unknown = [...used.entries()]
      .filter(([code]) => !declared.has(code) && !SERVICE_RULE_PERMISSIONS.has(code))
      .map(([code, where]) => `${code}  ←  ${[...new Set(where)].join(', ')}`)
    expect(unknown, '前端用了后端没有声明的权限码').toEqual([])
  })

  it('服务层规则用到的权限码确实存在于权限表的迁移脚本中', () => {
    const missing = [...SERVICE_RULE_PERMISSIONS.keys()].filter((code) => !seeded.has(code))
    expect(missing, '权限表里没有这个权限码，前端按它做的判断永远不会成立').toEqual([])
    // 迁移脚本确实被读到了，而不是因为目录不对而空集合通过
    expect(seeded.size).toBeGreaterThan(50)
  })

  it('通过常量引用的权限码也在对账范围内', () => {
    expect(used.get('agent:tool-approval')).toContain('api/modules/agent.ts YOLO_PERMISSION')
  })

  it('系统管理页不再使用不带 system: 前缀的旧权限码', () => {
    const legacy = [...used.keys()].filter((code) => /^(user|role|tenant|permission):/.test(code))
    expect(legacy).toEqual([])
  })
})
