import { beforeEach, describe, expect, it, vi } from 'vitest'
import { copyText } from '../clipboard'

type ClipboardHolder = { clipboard?: { writeText: (text: string) => Promise<void> } }

// jsdom 里 navigator.clipboard 是只读的完整类型：测试要能把它整个拿掉（模拟纯 HTTP 下的浏览器）
const holder = () => navigator as unknown as ClipboardHolder

/** jsdom 没有实现 execCommand：按浏览器真实行为给一个（返回是否复制成功） */
function stubExecCommand(result: boolean) {
  const calls: string[] = []
  document.execCommand = vi.fn((command: string) => {
    calls.push(command)
    return result
  }) as typeof document.execCommand
  return calls
}

describe('copyText', () => {
  beforeEach(() => {
    delete holder().clipboard
  })

  it('有 Clipboard API 时用它', async () => {
    const writeText = vi.fn().mockResolvedValue(undefined)
    holder().clipboard = { writeText }
    stubExecCommand(true)

    await expect(copyText('tok_abc')).resolves.toBe(true)
    expect(writeText).toHaveBeenCalledWith('tok_abc')
    expect(document.execCommand).not.toHaveBeenCalled()
  })

  it('纯 HTTP 下没有 Clipboard API：退回到 textarea + execCommand，用完把 textarea 撤掉', async () => {
    const commands = stubExecCommand(true)
    document.body.innerHTML = '<button id="origin">复制</button>'
    const origin = document.getElementById('origin') as HTMLElement
    origin.focus()

    await expect(copyText('https://intranet/lumina/s/abc')).resolves.toBe(true)

    expect(commands).toEqual(['copy'])
    expect(document.querySelectorAll('textarea')).toHaveLength(0)
    expect(document.activeElement).toBe(origin)
  })

  it('Clipboard API 被拒绝（权限 / 没有焦点）时也走兜底', async () => {
    holder().clipboard = { writeText: vi.fn().mockRejectedValue(new DOMException('denied', 'NotAllowedError')) }
    stubExecCommand(true)

    await expect(copyText('x')).resolves.toBe(true)
    expect(document.execCommand).toHaveBeenCalledWith('copy')
  })

  it('兜底也被浏览器拒绝时返回 false（调用方据此提示失败）', async () => {
    delete holder().clipboard
    stubExecCommand(false)

    await expect(copyText('x')).resolves.toBe(false)
    expect(document.querySelectorAll('textarea')).toHaveLength(0)
  })

  it('execCommand 直接抛异常时同样返回 false，不留残留节点', async () => {
    document.execCommand = vi.fn(() => {
      throw new Error('unsupported')
    }) as typeof document.execCommand

    await expect(copyText('x')).resolves.toBe(false)
    expect(document.querySelectorAll('textarea')).toHaveLength(0)
  })
})
