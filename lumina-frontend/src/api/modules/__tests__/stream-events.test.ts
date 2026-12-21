import { describe, it, expect } from 'vitest'
import {
  REASONING_CHUNK, REASONING, POST_REASONING,
  ACTING_CHUNK, ACTING, POST_ACTING,
  FINAL, AGENT_RESULT, ERROR,
  RAG_SOURCES, TOOL_APPROVAL_REQUIRED, TOOL_APPROVAL_RESULT,
  isReasoningType, isActingType, isFinalResultType, isToolApprovalType,
  parseToolApprovalEvent,
  createRequestId
} from '../stream-events'

describe('stream-events constants', () => {
  it('exports correct string values', () => {
    expect(REASONING_CHUNK).toBe('REASONING_CHUNK')
    expect(REASONING).toBe('REASONING')
    expect(POST_REASONING).toBe('POST_REASONING')
    expect(ACTING_CHUNK).toBe('ACTING_CHUNK')
    expect(ACTING).toBe('ACTING')
    expect(POST_ACTING).toBe('POST_ACTING')
    expect(FINAL).toBe('FINAL')
    expect(AGENT_RESULT).toBe('AGENT_RESULT')
    expect(RAG_SOURCES).toBe('RAG_SOURCES')
    expect(TOOL_APPROVAL_REQUIRED).toBe('TOOL_APPROVAL_REQUIRED')
    expect(TOOL_APPROVAL_RESULT).toBe('TOOL_APPROVAL_RESULT')
    expect(ERROR).toBe('ERROR')
  })
})

describe('isToolApprovalType', () => {
  it('returns true for the two approval events', () => {
    expect(isToolApprovalType(TOOL_APPROVAL_REQUIRED)).toBe(true)
    expect(isToolApprovalType(TOOL_APPROVAL_RESULT)).toBe(true)
  })

  it('returns false for everything else', () => {
    expect(isToolApprovalType(FINAL)).toBe(false)
    expect(isToolApprovalType(ACTING)).toBe(false)
    expect(isToolApprovalType(RAG_SOURCES)).toBe(false)
    expect(isToolApprovalType('TOOL_CALL')).toBe(false)
  })
})

describe('isReasoningType', () => {
  it('returns true for reasoning types', () => {
    expect(isReasoningType(REASONING_CHUNK)).toBe(true)
    expect(isReasoningType(REASONING)).toBe(true)
    expect(isReasoningType(POST_REASONING)).toBe(true)
  })

  it('returns false for non-reasoning types', () => {
    expect(isReasoningType(ACTING_CHUNK)).toBe(false)
    expect(isReasoningType(FINAL)).toBe(false)
    expect(isReasoningType(ERROR)).toBe(false)
    expect(isReasoningType('UNKNOWN')).toBe(false)
  })
})

describe('isActingType', () => {
  it('returns true for acting types', () => {
    expect(isActingType(ACTING_CHUNK)).toBe(true)
    expect(isActingType(ACTING)).toBe(true)
    expect(isActingType(POST_ACTING)).toBe(true)
  })

  it('returns false for non-acting types', () => {
    expect(isActingType(REASONING)).toBe(false)
    expect(isActingType(FINAL)).toBe(false)
    expect(isActingType('UNKNOWN')).toBe(false)
  })
})

describe('isFinalResultType', () => {
  it('returns true for final result types', () => {
    expect(isFinalResultType(FINAL)).toBe(true)
    expect(isFinalResultType(AGENT_RESULT)).toBe(true)
  })

  it('returns false for non-final types', () => {
    expect(isFinalResultType(REASONING_CHUNK)).toBe(false)
    expect(isFinalResultType(ACTING)).toBe(false)
    expect(isFinalResultType(ERROR)).toBe(false)
    expect(isFinalResultType('')).toBe(false)
  })
})

describe('parseToolApprovalEvent', () => {
  const requiredPayload = JSON.stringify({
    approvalId: 'ap-1', toolName: 'util.httpRequest', timeoutSeconds: 120, expiresAt: 1900000000000, canDecide: true,
  })
  const resultPayload = JSON.stringify({ approvalId: 'ap-1', toolName: 'util.httpRequest', outcome: 'APPROVED', waitedMs: 1500 })

  it('parses a required event', () => {
    const event = parseToolApprovalEvent({ type: TOOL_APPROVAL_REQUIRED, content: requiredPayload })

    expect(event).toEqual({
      kind: 'required',
      payload: { approvalId: 'ap-1', toolName: 'util.httpRequest', timeoutSeconds: 120, expiresAt: 1900000000000, canDecide: true },
    })
  })

  it('parses a result event', () => {
    const event = parseToolApprovalEvent({ type: TOOL_APPROVAL_RESULT, content: resultPayload })

    expect(event).toEqual({
      kind: 'result',
      payload: { approvalId: 'ap-1', toolName: 'util.httpRequest', outcome: 'APPROVED', waitedMs: 1500 },
    })
  })

  it('returns null for non-approval chunk types even when the content looks valid', () => {
    expect(parseToolApprovalEvent({ type: FINAL, content: requiredPayload })).toBeNull()
    expect(parseToolApprovalEvent({ type: 'TOOL_APPROVAL', content: requiredPayload })).toBeNull()
  })

  it.each([
    ['not json', 'approvalId: ap-1'],
    ['missing approvalId', JSON.stringify({ toolName: 'util.httpRequest' })],
    ['blank approvalId', JSON.stringify({ approvalId: '' })],
    ['non-string approvalId', JSON.stringify({ approvalId: 42 })],
    ['json null', 'null'],
    ['empty', ''],
    ['undefined', undefined],
  ])('returns null for a %s payload', (_label, content) => {
    expect(parseToolApprovalEvent({ type: TOOL_APPROVAL_REQUIRED, content })).toBeNull()
    expect(parseToolApprovalEvent({ type: TOOL_APPROVAL_RESULT, content })).toBeNull()
  })
})

describe('createRequestId', () => {
  it('returns a fresh non-empty key per call', () => {
    const a = createRequestId()
    const b = createRequestId()

    expect(a).toBeTruthy()
    expect(typeof a).toBe('string')
    expect(a).not.toBe(b)
  })

  it('is usable as an Idempotency-Key header value (printable, bounded length)', () => {
    for (let i = 0; i < 20; i++) {
      const id = createRequestId()
      expect(id.length).toBeLessThanOrEqual(128)
      expect(id).toMatch(/^[A-Za-z0-9_-]+$/)
    }
  })
})
