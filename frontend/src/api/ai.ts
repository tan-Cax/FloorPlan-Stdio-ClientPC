import { http } from './http'
import type { ApiResponse } from './auth'

export interface AiConfig {
  baseUrl: string
  model: string
  hasApiKey: boolean
  apiKeyHint: string | null
  configured: boolean
  source: string
}

export interface AiConfigUpdate {
  baseUrl: string
  model: string
  apiKey?: string | null
  clearApiKey?: boolean
}

export interface AiToolTrace {
  name: string
  arguments: string
  ok: boolean
  summary: string
  durationMs: number
}

export interface AiUsage {
  promptTokens: number
  completionTokens: number
  totalTokens: number
  calls: number
  latencyMs: number
  model: string
}

export interface AiChatMessage {
  role: 'user' | 'assistant'
  content: string
  createdAt: number
  toolCalls?: AiToolTrace[]
  usage?: AiUsage | null
}

export interface AiPendingCall {
  name: string
  arguments: string
  description: string
}

export interface AiPending {
  id: string
  message: string
  calls: AiPendingCall[]
  createdAt: number
}

export interface AiUsageSummary {
  calls: number
  promptTokens: number
  completionTokens: number
  totalTokens: number
}

export interface AiChatState {
  messages: AiChatMessage[]
  pending: AiPending | null
  usage: AiUsageSummary
}

export interface AiChatResult {
  status: 'done' | 'confirm_required'
  reply: string | null
  toolCalls: AiToolTrace[]
  usage: AiUsage | null
  sceneChanged: boolean
  pending: AiPending | null
  messages: AiChatMessage[]
  usageSummary: AiUsageSummary
}

export async function getAiConfig(): Promise<AiConfig> {
  const { data } = await http.get<ApiResponse<AiConfig>>('/ai/config')
  return data.data
}

export async function saveAiConfig(payload: AiConfigUpdate): Promise<AiConfig> {
  const { data } = await http.put<ApiResponse<AiConfig>>('/ai/config', payload)
  return data.data
}

export async function getAiChatState(projectId: string): Promise<AiChatState> {
  const { data } = await http.get<ApiResponse<AiChatState>>(
    `/projects/${encodeURIComponent(projectId)}/ai/chat`,
  )
  return data.data
}

export async function sendAiMessage(projectId: string, message: string): Promise<AiChatResult> {
  const { data } = await http.post<ApiResponse<AiChatResult>>(
    `/projects/${encodeURIComponent(projectId)}/ai/chat`,
    { message },
    { timeout: 360000 },
  )
  return data.data
}

export async function confirmAiPending(projectId: string, approve: boolean): Promise<AiChatResult> {
  const { data } = await http.post<ApiResponse<AiChatResult>>(
    `/projects/${encodeURIComponent(projectId)}/ai/confirm`,
    { approve },
    { timeout: 360000 },
  )
  return data.data
}

export async function clearAiChat(projectId: string): Promise<AiChatState> {
  const { data } = await http.delete<ApiResponse<AiChatState>>(
    `/projects/${encodeURIComponent(projectId)}/ai/chat`,
  )
  return data.data
}
