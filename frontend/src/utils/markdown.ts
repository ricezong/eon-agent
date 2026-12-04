import MarkdownIt from 'markdown-it'
import { linkCardsPlugin } from './linkCards'

// 渲染器工厂：报告预览与 Agent 正文共用链接/代码块/表格规则，正文额外启用链接卡片。
function createMarkdown(linkCards: boolean): MarkdownIt {
  // 关闭原始 HTML 以防注入。
  const md = new MarkdownIt({ html: false, linkify: true, breaks: true })

  // 链接一律新标签打开，避免点来源时离开应用；同时阻断反向标签页操纵。
  const renderLinkOpen = md.renderer.rules.link_open
    ?? ((tokens, idx, options, _env, self) => self.renderToken(tokens, idx, options))
  md.renderer.rules.link_open = (tokens, idx, options, env, self) => {
    tokens[idx].attrSet('target', '_blank')
    tokens[idx].attrSet('rel', 'noopener noreferrer')
    return renderLinkOpen(tokens, idx, options, env, self)
  }

  // 代码块注入复制按钮：按钮挂在 pre 外层定位，横滚代码时不随内容移走。
  md.renderer.rules.fence = (tokens, idx) => {
    const token = tokens[idx]
    const lang = token.info ? md.utils.escapeHtml(token.info.trim().split(/\s+/)[0]) : ''
    const cls = lang ? ` class="language-${lang}"` : ''
    const code = md.utils.escapeHtml(token.content)
    return `<div class="code-wrap"><button type="button" class="code-copy" aria-label="复制代码">复制</button><pre><code${cls}>${code}</code></pre></div>\n`
  }

  // 表格外包滚动容器：窄屏可横向滑动，并给出提示；圆角与描边落在容器上。
  md.renderer.rules.table_open = () => '<div class="table-wrap"><span class="table-hint">左右滑动查看完整表格</span><table>\n'
  md.renderer.rules.table_close = () => '</table></div>\n'

  if (linkCards) md.use(linkCardsPlugin)
  return md
}

const md = createMarkdown(false)
const agentMd = createMarkdown(true)

/** 报告/文件预览渲染：链接保持超链接。 */
export function renderMarkdown(text: string): string {
  return md.render(text ?? '')
}

/** Agent 正文渲染：独占段落/列表项的单链接渲染为卡片；流式不带 favicon，终态补齐。 */
export function renderAgentMarkdown(text: string, streaming = false): string {
  return agentMd.render(text ?? '', { cardFavicons: !streaming })
}
