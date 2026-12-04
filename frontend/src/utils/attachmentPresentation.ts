// 附件展示工具：落盘名回原名、字节格式化。结构化引用由后端 content 字段直接承载，不再解析正文散文。

const UUID_PREFIX = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}-(.+)$/

/** 摄入落盘名为 uuid-原名；展示回原名，粘贴文件保留 paste-*.txt。 */
export function displayName(path: string): string {
  const base = path.split('/').pop() ?? path
  const stripped = UUID_PREFIX.exec(base)
  return stripped ? stripped[1] : base
}

export function formatSize(bytes: number | null): string {
  if (bytes == null) return ''
  if (bytes < 1024) return `${bytes} B`
  if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(1)} KB`
  return `${(bytes / 1024 / 1024).toFixed(1)} MB`
}