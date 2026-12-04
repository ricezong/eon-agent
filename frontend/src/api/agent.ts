// eon-agent 业务接口（同源 /api/v1，Bearer 鉴权）。
import { request } from './http'
import type {
  ChatAccepted, SessionPage, SessionDetail, ContextUsage, FileEntry, FileContent, AnswerItem, UploadRef, QuotaView,
  TaskMonitorView,
} from './types'

export function chat(message: string, sessionId?: string, uploads: string[] = []): Promise<ChatAccepted> {
  const body: Record<string, unknown> = { message, uploads }
  if (sessionId) body.session_id = sessionId
  return request<ChatAccepted>('/api/v1/chat', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(body),
  })
}

// 发送前上传：材料先落盘建引用（缺省会话即建），返回相对路径与所属会话。
export function upload(file: File, sessionId?: string): Promise<UploadRef> {
  const form = new FormData()
  form.append('file', file)
  if (sessionId) form.append('session_id', sessionId)
  return request<UploadRef>('/api/v1/uploads', { method: 'POST', body: form })
}

export function listSessions(cursor?: string): Promise<SessionPage> {
  const qs = cursor ? `?cursor=${encodeURIComponent(cursor)}` : ''
  return request<SessionPage>(`/api/v1/sessions${qs}`)
}

export function getSession(id: string, beforeSeq?: number, limit = 100): Promise<SessionDetail> {
  const params = new URLSearchParams({ limit: String(limit) })
  if (beforeSeq !== undefined) params.set('before_seq', String(beforeSeq))
  return request<SessionDetail>(`/api/v1/sessions/${id}?${params.toString()}`)
}

export function getContext(id: string): Promise<ContextUsage> {
  return request<ContextUsage>(`/api/v1/sessions/${id}/context`)
}

export function compact(id: string): Promise<{ compacted: boolean }> {
  return request(`/api/v1/sessions/${id}/compact`, { method: 'POST' })
}

export function deleteSession(id: string): Promise<void> {
  return request(`/api/v1/sessions/${id}`, { method: 'DELETE' })
}

export function steer(id: string, message: string): Promise<{ accepted: boolean }> {
  return request(`/api/v1/sessions/${id}/steer`, {
    method: 'POST',
    body: JSON.stringify({ message }),
  })
}

export function interrupt(id: string): Promise<void> {
  return request(`/api/v1/sessions/${id}/interrupt`, { method: 'POST' })
}

export function answer(id: string, questionId: string, answers: AnswerItem[]): Promise<void> {
  return request(`/api/v1/sessions/${id}/answer`, {
    method: 'POST',
    body: JSON.stringify({ question_id: questionId, answers }),
  })
}

export function approve(id: string, callId: string, allowed: boolean): Promise<void> {
  return request(`/api/v1/sessions/${id}/approvals/${callId}`, {
    method: 'POST',
    body: JSON.stringify({ allowed }),
  })
}

export function listFiles(id: string, path?: string): Promise<FileEntry[]> {
  const qs = path ? `?path=${encodeURIComponent(path)}` : ''
  return request<FileEntry[]>(`/api/v1/sessions/${id}/files/list${qs}`)
}

export function memories(): Promise<unknown[]> {
  return request<unknown[]>('/api/v1/memories')
}

export function fileContent(id: string, path: string): Promise<FileContent> {
  return request<FileContent>(`/api/v1/sessions/${id}/files/content?path=${encodeURIComponent(path)}`)
}

export function fileRawUrl(id: string, path: string): string {
  return `/api/v1/sessions/${id}/files/raw?path=${encodeURIComponent(path)}`
}

export function getQuota(): Promise<QuotaView> {
  return request<QuotaView>('/api/v1/token-quota')
}

export function getMonitor(id: string): Promise<TaskMonitorView> {
  return request<TaskMonitorView>(`/api/v1/sessions/${id}/monitor`)
}