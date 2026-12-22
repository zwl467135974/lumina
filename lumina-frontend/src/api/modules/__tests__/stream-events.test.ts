import { describe, it, expect } from 'vitest'
import {
  REASONING_CHUNK, REASONING, POST_REASONING,
  ACTING_CHUNK, ACTING, POST_ACTING,
  FINAL, AGENT_RESULT, ERROR,
  RAG_SOURCES, TOOL_APPROVAL_REQUIRED, TOOL_APPROVAL_RESULT,
  isReasoningType, isActingType, isFinalResultType, isToolApprovalType,
  parseToolApprovalEvent,
  createRequestId,
  TEXT_CHUNK, TOOL_CALL_START, TOOL_CALL_ARGS, TOOL_CALL_END, TOOL_RESULT, TOOL_RESULT_CHUNK,
  isTextDeltaType, isToolCallType, parseToolEventPayload, isStreamedTerminal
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
    expect(TEXT_CHUNK).toBe('TEXT_CHUNK')
    expect(TOOL_CALL_START).toBe('TOOL_CALL_START')
    expect(TOOL_CALL_ARGS).toBe('TOOL_CALL_ARGS')
    expect(TOOL_CALL_END).toBe('TOOL_CALL_END')
    expect(TOOL_RESULT).toBe('TOOL_RESULT')
    expect(TOOL_RESULT_CHUNK).toBe('TOOL_RESULT_CHUNK')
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

describe('text delta / tool call type guards', () => {
  it('isTextDeltaType only matches TEXT_CHUNK', () => {
    expect(isTextDeltaType(TEXT_CHUNK)).toBe(true)
    expect(isTextDeltaType(FINAL)).toBe(false)
    expect(isTextDeltaType(REASONING_CHUNK)).toBe(false)
  })

  it('isToolCallType matches the tool call lifecycle', () => {
    for (const type of [TOOL_CALL_START, TOOL_CALL_ARGS, TOOL_CALL_END, TOOL_RESULT]) {
      expect(isToolCallType(type)).toBe(true)
    }
    expect(isToolCallType(TOOL_RESULT_CHUNK)).toBe(false)
    expect(isToolCallType(FINAL)).toBe(false)
  })
})

describe('parseToolEventPayload', () => {
  it('parses the JSON payload carried by tool events', () => {
    expect(parseToolEventPayload({ content: '{"toolCallId":"call-1","toolCallName":"getCurrentTime"}' }))
      .toEqual({ toolCallId: 'call-1', toolCallName: 'getCurrentTime' })
  })

  it('returns null for plain text or broken JSON', () => {
    expect(parseToolEventPayload({ content: 'getCurrentTime' })).toBeNull()
    expect(parseToolEventPayload({ content: '{not json' })).toBeNull()
    expect(parseToolEventPayload({ content: null })).toBeNull()
    expect(parseToolEventPayload({ content: '[]' })).toBeNull()
  })
})

describe('isStreamedTerminal', () => {
  it('detects a terminal that replays the streamed text', () => {
    expect(isStreamedTerminal('现在 09:38。', '现在 09:38。')).toBe(true)
    // 终态只对应最后一段正文；此前的过程叙述不算重复
    expect(isStreamedTerminal('让我查一下。现在 09:38。', '现在 09:38。')).toBe(true)
  })

  it('ignores line breaks used by the backend to join text blocks', () => {
    expect(isStreamedTerminal('甲乙', '甲\n乙')).toBe(true)
  })

  it('returns false when nothing was streamed or the terminal differs', () => {
    expect(isStreamedTerminal('', '回答')).toBe(false)
    expect(isStreamedTerminal('流式内容', '后处理内容')).toBe(false)
  })

  it('treats an empty terminal as already covered', () => {
    expect(isStreamedTerminal('已输出', '')).toBe(true)
  })
})
