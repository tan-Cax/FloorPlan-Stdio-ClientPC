import { http } from './http'
import type { ApiResponse } from './auth'

export type ProjectRole = 'OWNER' | 'EDITOR' | 'VIEWER'

export interface ProjectShareStatus {
  active: boolean
  expiresAt: number | null
  createdAt: number | null
  revokedAt: number | null
  accessCount: number
}

export interface ProjectShareLink {
  token: string
  sharePath: string
  shareUrl: string
  expiresAt: number | null
  createdAt: number
  expiresInHours: number | null
}

export interface ProjectMember {
  userId: number
  email: string
  nickname: string
  role: ProjectRole
  createdAt: number
}

export async function getShareStatus(projectId: string): Promise<ProjectShareStatus> {
  const { data } = await http.get<ApiResponse<ProjectShareStatus>>(
    `/projects/${encodeURIComponent(projectId)}/share`,
    { timeout: 30000 },
  )
  return data.data
}

export async function createShareLink(
  projectId: string,
  expiresInHours: number | null,
): Promise<ProjectShareLink> {
  const { data } = await http.post<ApiResponse<ProjectShareLink>>(
    `/projects/${encodeURIComponent(projectId)}/share`,
    { expiresInHours },
    { timeout: 30000 },
  )
  return data.data
}

export async function revokeShareLink(projectId: string): Promise<{ revoked: number }> {
  const { data } = await http.delete<ApiResponse<{ revoked: number }>>(
    `/projects/${encodeURIComponent(projectId)}/share`,
    { timeout: 30000 },
  )
  return data.data
}

export async function listProjectMembers(projectId: string): Promise<ProjectMember[]> {
  const { data } = await http.get<ApiResponse<ProjectMember[]>>(
    `/projects/${encodeURIComponent(projectId)}/members`,
    { timeout: 30000 },
  )
  return data.data
}

export async function addProjectMember(
  projectId: string,
  email: string,
  role: ProjectRole,
): Promise<ProjectMember> {
  const { data } = await http.post<ApiResponse<ProjectMember>>(
    `/projects/${encodeURIComponent(projectId)}/members`,
    { email, role },
    { timeout: 30000 },
  )
  return data.data
}

export async function updateProjectMemberRole(
  projectId: string,
  userId: number,
  role: ProjectRole,
): Promise<ProjectMember> {
  const { data } = await http.patch<ApiResponse<ProjectMember>>(
    `/projects/${encodeURIComponent(projectId)}/members/${userId}`,
    { role },
    { timeout: 30000 },
  )
  return data.data
}

export async function removeProjectMember(projectId: string, userId: number): Promise<void> {
  await http.delete<ApiResponse<null>>(
    `/projects/${encodeURIComponent(projectId)}/members/${userId}`,
    { timeout: 30000 },
  )
}
