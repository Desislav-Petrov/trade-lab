import { describe, expect, it } from 'vitest'
import { parseReply } from './choices'

describe('parseReply', () => {
  it('parseReply - trailing marker - returns text without marker and the options', () => {
    expect(parseReply('Approve this plan?\n\n[[choices: Approve | Decline]]', false)).toEqual({
      text: 'Approve this plan?',
      choices: ['Approve', 'Decline'],
    })
  })

  it('parseReply - no marker - returns the raw text and no options', () => {
    expect(parseReply('Hello there', false)).toEqual({ text: 'Hello there', choices: [] })
  })

  it('parseReply - marker not on the last line - leaves it as text', () => {
    const raw = '[[choices: Yes | No]]\nmore text'
    expect(parseReply(raw, false)).toEqual({ text: raw, choices: [] })
  })

  it('parseReply - streaming with partial marker - hides the partial marker', () => {
    expect(parseReply('Pick one\n[[choices: Yes |', true)).toEqual({ text: 'Pick one', choices: [] })
    expect(parseReply('Pick one\n[', true).text).toBe('Pick one\n[')
  })

  it('parseReply - streaming with complete marker - hides marker and offers no options yet', () => {
    expect(parseReply('Pick one\n[[choices: Yes | No]]', true)).toEqual({
      text: 'Pick one',
      choices: [],
    })
  })

  it('parseReply - single-option labels with spaces - keeps labels intact', () => {
    expect(parseReply('Mode?\n[[choices: Platform Recommended | User Specified]]', false).choices).toEqual([
      'Platform Recommended',
      'User Specified',
    ])
  })
})
