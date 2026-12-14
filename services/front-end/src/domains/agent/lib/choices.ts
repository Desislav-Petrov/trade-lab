const CHOICES_MARKER = /\[\[choices:([^\]\n]*)\]\]\s*$/
const PARTIAL_MARKER = /\[\[[^\]]*$/

export interface ParsedReply {
  text: string
  choices: string[]
}

export function parseReply(raw: string, isStreaming: boolean): ParsedReply {
  const match = CHOICES_MARKER.exec(raw)
  const choices = match
    ? match[1]
        .split('|')
        .map((option) => option.trim())
        .filter((option) => option.length > 0)
    : []

  let text = match ? raw.slice(0, match.index) : raw
  if (isStreaming) text = text.replace(PARTIAL_MARKER, '')

  return { text: text.trimEnd(), choices: isStreaming ? [] : choices }
}
