// 复制入口：消息级与代码块共用；失败由调用方 toast。

export async function copyText(text: string): Promise<boolean> {
  try {
    await navigator.clipboard.writeText(text)
    return true
  } catch {
    return false
  }
}

/** 事件委托：命中代码块复制按钮时返回代码文本，否则 null。 */
export function codeCopyText(event: MouseEvent): string | null {
  const btn = (event.target as HTMLElement).closest('.code-copy')
  if (!btn) return null
  return btn.parentElement?.querySelector('code')?.textContent ?? null
}