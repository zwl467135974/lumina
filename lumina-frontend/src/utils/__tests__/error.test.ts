import { describe, it, expect } from 'vitest'
import { errorMessage, errorName, serverMessage } from '../error'

describe('catch 到的 unknown：取值函数', () => {
  it('errorMessage：Error 取 message，字符串原样，带 message 的普通对象取 message', () => {
    expect(errorMessage(new Error('boom'))).toBe('boom')
    expect(errorMessage('cancel')).toBe('cancel')
    expect(errorMessage({ message: '租户已禁用' })).toBe('租户已禁用')
    expect(errorMessage({ code: 409 })).toBe('[object Object]')
    expect(errorMessage(404)).toBe('404')
  })

  it('errorMessage：没有可读的说明时给空串，让调用方的兜底文案生效', () => {
    expect(errorMessage(undefined)).toBe('')
    expect(errorMessage(null)).toBe('')
    expect(errorMessage(new Error(''))).toBe('')
  })

  it('errorName：只有 Error 才有名字', () => {
    const denied = new Error('denied')
    denied.name = 'NotAllowedError'
    expect(errorName(denied)).toBe('NotAllowedError')
    expect(errorName('NotAllowedError')).toBeUndefined()
    expect(errorName(null)).toBeUndefined()
  })

  it('serverMessage：只读 HTTP 错误响应体里的 message，别的形态是 undefined', () => {
    expect(serverMessage({ response: { data: { message: '服务端说明' } } })).toBe('服务端说明')
    expect(serverMessage({ response: { data: { msg: '不是 message 字段' } } })).toBeUndefined()
    expect(serverMessage(new Error('boom'))).toBeUndefined()
    expect(serverMessage('cancel')).toBeUndefined()
    expect(serverMessage(null)).toBeUndefined()
  })
})
