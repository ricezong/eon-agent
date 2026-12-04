import type MarkdownIt from 'markdown-it'

/**
 * Agent 正文链接卡片：提示词契约要求资源链接以 `[名称](地址)` 独占段落或列表项输出，
 * 此处把这类单链接段落/列表项渲染为卡片；句子内联链接与非契约写法（含旧历史）保持超链接。
 * 只做展示转换，不改链接目标；流式渲染不带 favicon，终态渲染补齐。
 */

/** 转换所需的 token 子集。 */
interface MdToken {
  type: string
  content: string
  children: MdToken[] | null
  attrGet(name: string): string | null
  attrJoin(name: string, value: string): void
}

/** 卡片数据：地址、标题、主机名与图标回退首字。 */
interface LinkCard {
  href: string
  title: string
  host: string
  letter: string
}

/** 加粗/斜体等纯格式标记：不改变链接语义，识别时忽略。 */
const FORMATTING_TOKENS = new Set(['strong_open', 'strong_close', 'em_open', 'em_close', 's_open', 's_close'])

/** 本机/内网 IP 字面量：不加载 favicon，避免浏览器向内网地址发起自动请求。 */
const LOCAL_HOST = /^(?:localhost|(?:\d{1,3}\.){3}\d{1,3}|\[[0-9a-f:]+\])$/i

/**
 * 注册链接卡片渲染：核心规则阶段把命中的 inline token 记为卡片数据并改标 html_block，
 * 渲染阶段按 env 开关输出卡片 HTML（流式不带 favicon）；列表项同时隐藏原生项目符号。
 */
export function linkCardsPlugin(md: MarkdownIt): void {
  const cards = new WeakMap<object, LinkCard>()
  const escape = (value: string): string => md.utils.escapeHtml(value)

  md.core.ruler.push('link_cards', (state) => {
    const tokens = state.tokens as unknown as MdToken[]
    for (let index = 0; index < tokens.length; index++) {
      const token = tokens[index]
      if (token.type !== 'inline') continue
      const context = cardContext(tokens, index)
      if (!context) continue
      const card = parseCard(token)
      if (!card) continue
      cards.set(token, card)
      token.type = 'html_block'
      token.content = ''
      token.children = null
      context.listItem?.attrJoin('class', 'link-card-item')
    }
  })

  const defaultHtmlBlock = md.renderer.rules.html_block
  md.renderer.rules.html_block = (tokens, index, options, env, self) => {
    const card = cards.get(tokens[index])
    if (!card) return defaultHtmlBlock ? defaultHtmlBlock(tokens, index, options, env, self) : ''
    const favicons = (env as { cardFavicons?: boolean } | undefined)?.cardFavicons !== false
    return cardHtml(card, escape, favicons)
  }
}

// 仅接受独占段落或列表项的 inline：表格单元格、标题、代码块内的链接不转换
function cardContext(tokens: MdToken[], index: number): { listItem: MdToken | null } | null {
  const previous = tokens[index - 1]
  const next = tokens[index + 1]
  if (!previous || !next) return null
  if (previous.type === 'list_item_open' && next.type === 'list_item_close') {
    return { listItem: previous }
  }
  if (previous.type === 'paragraph_open' && next.type === 'paragraph_close') {
    // 松散列表项是 <li><p>…</p></li>，需要把类名挂到外层 li
    const outer = tokens[index - 2]
    return { listItem: outer?.type === 'list_item_open' ? outer : null }
  }
  return null
}

// 结构契约：只允许单个链接（容忍格式标记与空白），任何正文或第二个链接即不合格
function parseCard(token: MdToken): LinkCard | null {
  const children = token.children
  if (!children || children.length === 0) return null
  let openIndex = -1
  let closeIndex = -1
  let linkText = ''
  for (let index = 0; index < children.length; index++) {
    const child = children[index]
    if (child.type === 'link_open') {
      if (openIndex !== -1) return null
      openIndex = index
    } else if (child.type === 'link_close') {
      if (openIndex === -1 || closeIndex !== -1) return null
      closeIndex = index
    } else if (child.type === 'text') {
      if (openIndex !== -1 && closeIndex === -1) linkText += child.content
      else if (child.content.trim()) return null
    } else if (child.type !== 'softbreak' && !FORMATTING_TOKENS.has(child.type)) {
      return null
    }
  }
  if (openIndex === -1 || closeIndex <= openIndex) return null
  const url = httpUrl(children[openIndex].attrGet('href') ?? '')
  if (!url) return null
  const text = linkText.trim()
  const title = text && !/^https?:\/\//i.test(text) ? text : url.hostname
  return { href: url.href, title, host: url.hostname, letter: firstLetter(title, url.hostname) }
}

function httpUrl(href: string): URL | null {
  if (!/^https?:\/\//i.test(href)) return null
  try {
    const url = new URL(href)
    return url.hostname ? url : null
  } catch {
    return null
  }
}

function firstLetter(title: string, host: string): string {
  const first = Array.from(title.trim())[0] ?? host[0] ?? ''
  if (/[\p{L}\p{N}]/u.test(first)) return first.toUpperCase()
  return (host[0] ?? '').toUpperCase()
}

function cardHtml(card: LinkCard, escape: (value: string) => string, withFavicon: boolean): string {
  const href = escape(card.href)
  const title = escape(card.title)
  const host = escape(card.host)
  const letter = escape(card.letter)
  const favicon = withFavicon && !LOCAL_HOST.test(card.host)
    ? `<img class="link-card-favicon" src="https://${host}/favicon.ico" alt="" loading="lazy" referrerpolicy="no-referrer">`
    : ''
  return `<a class="link-card" href="${href}" target="_blank" rel="noopener noreferrer" title="${href}">`
    + `<span class="link-card-icon"><span class="link-card-letter">${letter}</span>${favicon}`
    + `</span><span class="link-card-text">`
    + `<span class="link-card-title">${title}</span><span class="link-card-host">${host}</span>`
    + `</span><span class="link-card-arrow" aria-hidden="true">`
    + `<svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2"`
    + ` stroke-linecap="round" stroke-linejoin="round"><path d="M7 17L17 7M7 7h10v10"/></svg>`
    + `</span></a>`
}