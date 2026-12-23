import { describe, it, expect, vi, afterEach } from 'vitest'
import { downloadBlob, filenameFromDisposition, exportStamp } from '../download'

describe('filenameFromDisposition', () => {
  it('reads a plain quoted filename', () => {
    expect(filenameFromDisposition('attachment; filename="audit_logs_20261223_101500.csv"', 'x.csv'))
      .toBe('audit_logs_20261223_101500.csv')
  })

  it('reads an unquoted filename', () => {
    expect(filenameFromDisposition('attachment; filename=report.csv', 'x.csv')).toBe('report.csv')
  })

  it("decodes RFC 5987 filenames and prefers them over the ascii fallback", () => {
    const header = "attachment; filename=\"_.csv\"; filename*=UTF-8''%E5%AE%A1%E8%AE%A1.csv"
    expect(filenameFromDisposition(header, 'x.csv')).toBe('审计.csv')
  })

  it('falls back when the header is missing, empty or unparsable', () => {
    expect(filenameFromDisposition(undefined, 'audit_logs.csv')).toBe('audit_logs.csv')
    expect(filenameFromDisposition(null, 'audit_logs.csv')).toBe('audit_logs.csv')
    expect(filenameFromDisposition('attachment', 'audit_logs.csv')).toBe('audit_logs.csv')
  })

  it('falls back when the encoded name is not valid percent-encoding', () => {
    expect(filenameFromDisposition("attachment; filename*=UTF-8''%E5%AE", 'audit_logs.csv')).toBe('audit_logs.csv')
  })
})

describe('downloadBlob', () => {
  afterEach(() => {
    vi.restoreAllMocks()
  })

  it('creates an object url, clicks an anchor carrying the filename, then revokes the url', () => {
    const createObjectURL = vi.fn(() => 'blob:mock-1')
    const revokeObjectURL = vi.fn()
    Object.defineProperty(URL, 'createObjectURL', { configurable: true, value: createObjectURL })
    Object.defineProperty(URL, 'revokeObjectURL', { configurable: true, value: revokeObjectURL })
    const click = vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(() => {})
    const blob = new Blob(['a,b\n1,2\n'], { type: 'text/csv' })

    downloadBlob(blob, 'audit_logs.csv')

    expect(createObjectURL).toHaveBeenCalledWith(blob)
    expect(click).toHaveBeenCalledTimes(1)
    const anchor = click.mock.instances[0] as unknown as HTMLAnchorElement
    expect(anchor.download).toBe('audit_logs.csv')
    expect(anchor.href).toBe('blob:mock-1')
    expect(revokeObjectURL).toHaveBeenCalledWith('blob:mock-1')
    // 下载用的临时 <a> 不留在 DOM 里
    expect(document.querySelectorAll('a[download]')).toHaveLength(0)
  })
})

describe('exportStamp', () => {
  it('formats a timestamp as yyyyMMdd_HHmmss with zero padding', () => {
    expect(exportStamp(new Date(2026, 0, 5, 7, 8, 9))).toBe('20260105_070809')
  })
})
