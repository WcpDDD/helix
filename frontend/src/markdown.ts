import DOMPurify from 'dompurify'
import { Marked, Renderer, type Tokens } from 'marked'
import type { Directive } from 'vue'

const DIAGRAM = /^(?:%%[\s\S]*?%%\s*)*(?:---[\s\S]*?---\s*)?(?:flowchart|graph|sequenceDiagram|classDiagram|stateDiagram(?:-v2)?|erDiagram|journey|gantt|pie|gitGraph|mindmap|timeline|quadrantChart|requirementDiagram|C4(?:Context|Container|Component|Dynamic|Deployment)|block-beta|architecture-beta|packet-beta|kanban|xychart-beta|sankey-beta|radar-beta|treemap(?:-beta)?|info)\b/

const marked = new Marked({ gfm: true, breaks: false })
const plainCode = new Renderer().code
const paints = new WeakMap<HTMLElement, number>()

marked.use({
  renderer: {
    code(token: Tokens.Code) {
      if (isMermaid(token.lang, token.text)) return diagramBlock(token.text)
      return plainCode.call(this, token)
    },
  },
})

let linksOpened = false

function openLinksInNewTab() {
  if (linksOpened) return
  linksOpened = true
  DOMPurify.addHook('afterSanitizeAttributes', (node) => {
    if (node.tagName !== 'A' || !node.hasAttribute('href')) return
    node.setAttribute('target', '_blank')
    node.setAttribute('rel', 'noopener noreferrer')
  })
}

function isMermaid(lang: string | undefined, text: string): boolean {
  const name = (lang ?? '').trim().toLowerCase()
  if (name === 'mermaid' || name === 'mmd') return true
  if (name && name !== 'text' && name !== 'plaintext') return false
  return DIAGRAM.test(text.trim())
}

function diagramBlock(source: string): string {
  return `<div class="diagram" data-kind="mermaid"><div class="diagram-view"></div><p class="diagram-error" hidden></p><details class="diagram-src" open><summary>源码</summary><pre><code>${escapeHtml(source)}</code></pre></details></div>\n`
}

const XHTML = new Set(['div', 'span', 'p', 'br', 'b', 'i', 'em', 'strong', 'code'])

function placeSvg(view: HTMLElement, svg: string) {
  const doc = new DOMParser().parseFromString(svg, 'image/svg+xml')
  if (doc.querySelector('parsererror')) throw new Error('svg')
  const root = doc.documentElement
  if (root.localName !== 'svg') throw new Error('svg')
  cleanSvg(root)
  view.replaceChildren(document.importNode(root, true))
}

function cleanSvg(node: Element) {
  for (const child of [...node.children]) {
    const tag = child.localName.toLowerCase()
    const xhtml = child.namespaceURI === 'http://www.w3.org/1999/xhtml'
    const svg = child.namespaceURI === 'http://www.w3.org/2000/svg' || child.namespaceURI == null
    if (tag === 'script' || tag === 'iframe' || tag === 'object' || tag === 'embed' || tag === 'link') {
      child.remove()
      continue
    }
    if (xhtml && !XHTML.has(tag)) {
      child.remove()
      continue
    }
    if (!xhtml && !svg) {
      child.remove()
      continue
    }
    for (const attr of [...child.attributes]) {
      const name = attr.name.toLowerCase()
      if (name.startsWith('on') || (name === 'href' && /^\s*javascript:/i.test(attr.value))) {
        child.removeAttribute(attr.name)
      }
      if (name === 'style' && /url\s*\(|expression|javascript/i.test(attr.value)) {
        child.removeAttribute(attr.name)
      }
    }
    cleanSvg(child)
  }
}

function escapeHtml(value: string): string {
  return value.replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;')
}

export function renderMarkdown(source: string): string {
  openLinksInNewTab()
  const html = marked.parse(source, { async: false })
  return DOMPurify.sanitize(html, {
    ADD_TAGS: ['input'],
    ADD_ATTR: ['disabled', 'checked', 'type', 'open', 'hidden'],
  })
}

let mermaidLoader: Promise<typeof import('mermaid').default> | null = null

function loadMermaid() {
  mermaidLoader ??= import('mermaid').then((mod) => {
    const mermaid = mod.default
    mermaid.initialize({
      startOnLoad: false,
      securityLevel: 'strict',
      suppressErrorRendering: true,
      fontFamily: 'inherit',
      theme: 'neutral',
    })
    return mermaid
  })
  return mermaidLoader
}

async function mountDiagrams(el: HTMLElement, token: number) {
  const nodes = [...el.querySelectorAll<HTMLElement>('.diagram[data-kind="mermaid"]')]
  if (nodes.length === 0) return
  const mermaid = await loadMermaid()
  for (const node of nodes) {
    if (paints.get(el) !== token || !el.isConnected) return
    const source = node.querySelector('code')?.textContent ?? ''
    const view = node.querySelector<HTMLElement>('.diagram-view')
    const error = node.querySelector<HTMLElement>('.diagram-error')
    const sourceBox = node.querySelector('details')
    if (!view || !source.trim()) continue
    const id = `d${crypto.randomUUID().replace(/-/g, '')}`
    try {
      const { svg } = await mermaid.render(id, source)
      if (paints.get(el) !== token || !node.isConnected) return
      placeSvg(view, svg)
      node.classList.add('ready')
      if (sourceBox) sourceBox.open = false
      if (error) error.hidden = true
    } catch {
      document.getElementById(id)?.remove()
      if (paints.get(el) !== token || !node.isConnected) return
      node.classList.add('bad')
      if (error) {
        error.hidden = false
        error.textContent = '这张图没有画出来，下面是源码。'
      }
      if (sourceBox) sourceBox.open = true
    }
  }
}

function paint(el: HTMLElement, source: string | null | undefined) {
  const token = (paints.get(el) ?? 0) + 1
  paints.set(el, token)
  el.innerHTML = renderMarkdown(source ?? '')
  void mountDiagrams(el, token)
}

export const markdownDirective: Directive<HTMLElement, string | null | undefined> = {
  mounted(el, binding) {
    paint(el, binding.value)
  },
  updated(el, binding) {
    if (binding.value !== binding.oldValue) paint(el, binding.value)
  },
}
