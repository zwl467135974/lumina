import { describe, it, expect } from 'vitest'
import { escapeHtml, formatDate, formatDuration, formatFileSize, formatNumber, normalizeDateTimes } from '../format'

describe('formatDate', () => {
  it('formats ISO string with default format', () => {
    const result = formatDate('2025-01-15T10:30:00')
    expect(result).toBe('2025-01-15 10:30:00')
  })

  it('formats with custom format', () => {
    const result = formatDate('2025-01-15T10:30:00', 'YYYY/MM/DD')
    expect(result).toBe('2025/01/15')
  })

  it('formats Date object', () => {
    const date = new Date(2025, 0, 15, 10, 30, 0)
    const result = formatDate(date, 'YYYY-MM-DD')
    expect(result).toBe('2025-01-15')
  })
})

describe('formatFileSize', () => {
  it('returns 0 B for zero', () => {
    expect(formatFileSize(0)).toBe('0 B')
  })

  it('formats bytes', () => {
    expect(formatFileSize(500)).toBe('500 B')
  })

  it('formats kilobytes', () => {
    expect(formatFileSize(1024)).toBe('1 KB')
  })

  it('formats megabytes', () => {
    expect(formatFileSize(1048576)).toBe('1 MB')
  })

  it('formats gigabytes', () => {
    expect(formatFileSize(1073741824)).toBe('1 GB')
  })

  it('formats fractional sizes', () => {
    expect(formatFileSize(1536)).toBe('1.5 KB')
  })
})

describe('formatNumber', () => {
  it('formats thousands separator', () => {
    expect(formatNumber(1234567)).toBe('1,234,567')
  })

  it('does not add separator for small numbers', () => {
    expect(formatNumber(999)).toBe('999')
  })

  it('formats exact thousands', () => {
    expect(formatNumber(1000)).toBe('1,000')
  })

  it('handles zero', () => {
    expect(formatNumber(0)).toBe('0')
  })
})

describe('formatDuration', () => {
  it('keeps milliseconds for short executions', () => {
    expect(formatDuration(0)).toBe('0ms')
    expect(formatDuration(4321)).toBe('4321ms')
  })

  it('switches to seconds once the millisecond count gets hard to read', () => {
    expect(formatDuration(10_000)).toBe('10.0s')
    expect(formatDuration(184_230)).toBe('184.2s')
  })

  it('uses hours and minutes past one hour', () => {
    expect(formatDuration(3_600_000)).toBe('1h 00m')
    expect(formatDuration(7_385_000)).toBe('2h 03m')
  })
})

describe('escapeHtml', () => {
  it('neutralises markup in user-named content before it goes into an HTML tooltip', () => {
    expect(escapeHtml('<img src=x onerror="alert(1)">')).toBe('&lt;img src=x onerror=&quot;alert(1)&quot;&gt;')
    expect(escapeHtml("a'b")).toBe('a&#39;b')
  })

  it('escapes the ampersand first so existing entities are not left live', () => {
    expect(escapeHtml('&#60;script&#62;')).toBe('&amp;#60;script&amp;#62;')
    expect(escapeHtml('R&D')).toBe('R&amp;D')
  })

  it('leaves ordinary names alone', () => {
    expect(escapeHtml('基础问答')).toBe('基础问答')
  })
})

describe('normalizeDateTimes', () => {
  it('turns ISO local date-times (what the API actually returns) into YYYY-MM-DD HH:mm:ss', () => {
    const data = {
      code: 200,
      data: {
        list: [{ createTime: '2026-12-23T18:10:02', startedAt: '2026-12-29T10:54:53.7498204', minuteOnly: '2026-07-22T16:17' }],
        total: 1
      }
    }
    normalizeDateTimes(data)
    expect(data.data.list[0]).toEqual({
      createTime: '2026-12-23 18:10:02',
      startedAt: '2026-12-29 10:54:53',
      minuteOnly: '2026-07-22 16:17:00'
    })
  })

  it('leaves dates, timestamps with a zone and other text untouched', () => {
    const data = {
      costDate: '2026-12-23',
      utc: '2026-12-23T18:10:02Z',
      offset: '2026-12-23T18:10:02+08:00',
      name: 'T-shirts 2026-12-23T18:10',
      prompt: 'reply at 2026-12-23T18:10:02.',
      nested: [[{ updateTime: '2026-07-21T17:51:12' }]]
    }
    normalizeDateTimes(data)
    expect(data).toMatchObject({
      costDate: '2026-12-23',
      utc: '2026-12-23T18:10:02Z',
      offset: '2026-12-23T18:10:02+08:00',
      name: 'T-shirts 2026-12-23T18:10',
      prompt: 'reply at 2026-12-23T18:10:02.',
      nested: [[{ updateTime: '2026-07-21 17:51:12' }]]
    })
  })

  it('passes through scalars and null without throwing', () => {
    expect(() => normalizeDateTimes(null)).not.toThrow()
    expect(() => normalizeDateTimes('2026-12-23T18:10:02')).not.toThrow()
    expect(() => normalizeDateTimes(42)).not.toThrow()
  })
})
