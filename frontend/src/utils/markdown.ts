import DOMPurify from 'dompurify'
import { marked } from 'marked'

let hookRegistered = false

function ensureLinkHook(): void {
  if (hookRegistered) {
    return
  }
  hookRegistered = true
  DOMPurify.addHook('afterSanitizeAttributes', (node) => {
    if (node.tagName === 'A' && node.hasAttribute('href')) {
      node.setAttribute('target', '_blank')
      node.setAttribute('rel', 'noopener noreferrer')
    }
  })
}

export function renderSafeMarkdown(markdownText: string | null | undefined): string {
  if (!markdownText) {
    return ''
  }
  ensureLinkHook()
  const rendered = marked.parse(markdownText, { async: false }) as string
  return DOMPurify.sanitize(rendered)
}
