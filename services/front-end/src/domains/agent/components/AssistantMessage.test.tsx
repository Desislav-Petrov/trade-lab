import { fireEvent, render, screen, within } from '@testing-library/react'
import { describe, expect, it, vi } from 'vitest'
import { AssistantMessage } from './AssistantMessage'

describe('AssistantMessage', () => {
  it('AssistantMessage - user turn - renders the user message', () => {
    render(
      <AssistantMessage
        turn={{ id: '1', role: 'user', text: 'Hello assistant', isStreaming: false }}
      />,
    )

    expect(screen.getByText('Hello assistant')).toBeInTheDocument()
  })

  it('AssistantMessage - completed assistant turn - renders markdown', () => {
    render(
      <AssistantMessage
        turn={{
          id: '2',
          role: 'assistant',
          text: '### Portfolio summary\n\n**Strong buy**\n\n| Holding | Weight |\n| --- | --- |\n| AAPL | 45% |',
          isStreaming: false,
        }}
      />,
    )

    const heading = screen.getByRole('heading', { name: 'Portfolio summary', level: 3 })
    const table = screen.getByRole('table')
    const strong = screen.getByText('Strong buy')

    expect(heading).toBeInTheDocument()
    expect(table).toBeInTheDocument()
    expect(strong.tagName).toBe('STRONG')
    expect(within(table).getByText('AAPL')).toBeInTheDocument()
    expect(screen.queryByText('Streaming…')).not.toBeInTheDocument()
  })

  it('AssistantMessage - assistant turn with embedded HTML - does not render raw HTML', () => {
    const { container } = render(
      <AssistantMessage
        turn={{
          id: '3',
          role: 'assistant',
          text: 'Hello <img src=x onerror=alert(1)> world',
          isStreaming: false,
        }}
      />,
    )

    expect(screen.getByText('Hello <img src=x onerror=alert(1)> world')).toBeInTheDocument()
    expect(container.querySelector('img')).not.toBeInTheDocument()
  })

  it('AssistantMessage - streaming assistant turn - renders streaming indicator', () => {
    render(
      <AssistantMessage turn={{ id: '4', role: 'assistant', text: '', isStreaming: true }} />,
    )

    expect(screen.getByText('Streaming reply…')).toBeInTheDocument()
    expect(screen.getByText('Streaming…')).toBeInTheDocument()
  })

  it('AssistantMessage - choices marker - hides marker and sends the clicked label', () => {
    const onChoose = vi.fn()
    render(
      <AssistantMessage
        turn={{
          id: '3',
          role: 'assistant',
          text: 'Approve this plan?\n\n[[choices: Approve | Decline]]',
          isStreaming: false,
        }}
        onChoose={onChoose}
      />,
    )

    expect(screen.queryByText(/choices:/)).not.toBeInTheDocument()
    fireEvent.click(screen.getByRole('button', { name: 'Decline' }))
    expect(onChoose).toHaveBeenCalledWith('Decline')
  })

  it('AssistantMessage - choices marker on a non-latest turn - hides marker without buttons', () => {
    render(
      <AssistantMessage
        turn={{
          id: '4',
          role: 'assistant',
          text: 'Exclude cash?\n[[choices: Yes | No]]',
          isStreaming: false,
        }}
      />,
    )

    expect(screen.queryByText(/choices:/)).not.toBeInTheDocument()
    expect(screen.queryByRole('button')).not.toBeInTheDocument()
  })

  it('AssistantMessage - streaming turn - shows no buttons yet', () => {
    render(
      <AssistantMessage
        turn={{
          id: '5',
          role: 'assistant',
          text: 'Exclude cash?\n[[choices: Yes | No]]',
          isStreaming: true,
        }}
        onChoose={vi.fn()}
      />,
    )

    expect(screen.queryByRole('button')).not.toBeInTheDocument()
  })
})
