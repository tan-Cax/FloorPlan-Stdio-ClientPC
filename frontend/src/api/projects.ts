import axios from 'axios'
import { http } from './http'
import type { ApiResponse } from './auth'

export interface ProjectSummary {
  id: string
  name: string
  createdAt: number
  updatedAt: number
  thumbnailUrl: string | null
  planWidth: number | null
  planHeight: number | null
  hasPlan: boolean
  calibrated: boolean
}

export interface Calibration {
  mode: string
  p1: [number, number]
  p2: [number, number]
  realLengthMm: number
  mmPerPx: number
}

export interface ProjectDetail {
  id: string
  name: string
  createdAt: number
  updatedAt: number
  planUrl: string | null
  thumbnailUrl: string | null
  planWidth: number | null
  planHeight: number | null
  hasPlan: boolean
  calibration: Calibration | null
  revision: number
}

export interface AnnotationNode {
  id: string
  x: number
  y: number
}

export interface AnnotationWall {
  id: string
  a: string
  b: string
  thicknessMm: number
  heightMm: number
  kind: string
  isOblique: boolean
}

export interface AnnotationOpening {
  id: string
  wallId: string
  kind: 'door' | 'window'
  subtype?: string
  offsetMm: number
  widthMm: number
  heightMm: number
  sillMm: number
  source?: string
  sizeLocked?: boolean
  hinge?: string
  swingDirection?: string
}

export interface AnnotationMeta {
  raw?: AnnotationData
  correction?: unknown
}

export interface RoomPoint {
  x: number
  y: number
}

export interface AnnotationRoom {
  id: string
  name: string
  source: 'auto' | 'manual'
  points: RoomPoint[]
  areaM2: number
  perimeterMm: number
}

export interface AnnotationData {
  nodes: AnnotationNode[]
  walls: AnnotationWall[]
  openings: AnnotationOpening[]
  rooms?: AnnotationRoom[]
  meta?: AnnotationMeta
}

export interface PascalOpenResult {
  editorUrl: string
  viewerUrl?: string
  clientProjectId: string
  pascalProjectId: string
  sceneFile: string
  nodeCount: number
  wallCount: number
  doorCount: number
  windowCount: number
  slabCount: number
}

export interface PublishedProject {
  id: string
  clientProjectId: string
  name: string
  status: string
  planUrl: string | null
  thumbnailUrl: string | null
  finalGlbUrl: string | null
  planWidth: number | null
  planHeight: number | null
  revision: number
  createdAt: number
  updatedAt: number
  publishedAt: number | null
  renderHash?: string | null
  renderUpdatedAt?: number | null
}

export interface RenderStatus {
  available: boolean
  renderHash: string | null
  bytes: number | null
  generatedAt: number | null
  pascalProjectId: string | null
  stale: boolean
}

export interface ProjectRevisionSummary {
  id: number
  revision: number
  source: string
  note: string
  createdAt: number
  wallCount: number
  openingCount: number
  roomCount: number
}

export async function listProjects(): Promise<ProjectSummary[]> {
  const { data } = await http.get<ApiResponse<ProjectSummary[]>>('/projects')
  return data.data
}

export async function createProject(name: string): Promise<ProjectDetail> {
  const { data } = await http.post<ApiResponse<ProjectDetail>>('/projects', { name })
  return data.data
}

export async function getProject(id: string): Promise<ProjectDetail> {
  const { data } = await http.get<ApiResponse<ProjectDetail>>(`/projects/${id}`)
  return data.data
}

export async function renameProject(id: string, name: string): Promise<ProjectDetail> {
  const { data } = await http.patch<ApiResponse<ProjectDetail>>(`/projects/${id}`, { name })
  return data.data
}

export async function deleteProject(id: string): Promise<void> {
  await http.delete<ApiResponse<null>>(`/projects/${id}`)
}

export async function uploadPlan(id: string, file: File): Promise<ProjectDetail> {
  const form = new FormData()
  form.append('file', file)
  const { data } = await http.post<ApiResponse<ProjectDetail>>(`/projects/${id}/plan`, form, {
    headers: { 'Content-Type': 'multipart/form-data' },
  })
  return data.data
}

export async function saveCalibration(
  id: string,
  payload: { mode: string; p1: [number, number]; p2: [number, number]; realLengthMm: number },
): Promise<ProjectDetail> {
  const { data } = await http.put<ApiResponse<ProjectDetail>>(
    `/projects/${id}/calibration`,
    payload,
  )
  return data.data
}

export async function getAnnotation(id: string): Promise<AnnotationData> {
  const { data } = await http.get<AnnotationData>(`/projects/${id}/annotation`)
  return normalizeAnnotation(data)
}

export async function saveAnnotation(
  id: string,
  annotation: AnnotationData,
  source?: string,
  note?: string,
): Promise<{ revision: number }> {
  const params: Record<string, string> = {}
  if (source) {
    params.source = source
  }
  if (note) {
    params.note = note
  }
  const { data } = await http.put<ApiResponse<{ revision: number }>>(
    `/projects/${id}/annotation`,
    JSON.stringify(annotation),
    { headers: { 'Content-Type': 'application/json' }, params },
  )
  return data.data
}

export async function listProjectRevisions(id: string): Promise<ProjectRevisionSummary[]> {
  const { data } = await http.get<ApiResponse<ProjectRevisionSummary[]>>(
    `/projects/${id}/revisions`,
  )
  return data.data
}

export async function restoreProjectRevision(
  id: string,
  revisionId: number,
): Promise<ProjectDetail> {
  const { data } = await http.post<ApiResponse<ProjectDetail>>(
    `/projects/${id}/revisions/${revisionId}/restore`,
    {},
    { timeout: 30000 },
  )
  return data.data
}

export async function exportProjectJson(id: string, fallbackName: string): Promise<void> {
  const response = await http.get<Blob>(`/projects/${id}/export/json`, {
    responseType: 'blob',
    timeout: 60000,
  })
  const fileName = parseDownloadFilename(response.headers['content-disposition']) ||
    `${sanitizeFileName(fallbackName)}_annotations.json`
  triggerDownload(response.data, fileName)
}

export async function importProjectJson(id: string, file: File): Promise<{ revision: number }> {
  if (file.size > 5 * 1024 * 1024) {
    throw new Error('导入 JSON 不能超过 5MB')
  }
  const text = await file.text()
  const { data } = await http.post<ApiResponse<{ revision: number }>>(
    `/projects/${id}/import/json`,
    text,
    {
      headers: { 'Content-Type': 'application/json' },
      transformRequest: [(value) => value],
      timeout: 60000,
    },
  )
  return data.data
}

export async function downloadRenderGlb(id: string, fallbackName: string): Promise<void> {
  const response = await http.get<Blob>(`/projects/${id}/render/glb`, {
    responseType: 'blob',
    timeout: 120000,
  })
  const fileName = parseDownloadFilename(response.headers['content-disposition']) ||
    `${sanitizeFileName(fallbackName)}_render.glb`
  triggerDownload(response.data, fileName)
}

export async function downloadIfc(id: string, fallbackName: string): Promise<void> {
  try {
    const response = await http.get<Blob>(`/projects/${id}/ifc`, {
      responseType: 'blob',
      timeout: 60000,
    })
    const blob = response.data instanceof Blob
      ? response.data
      : new Blob([response.data], { type: 'application/x-step' })
    const safeName = sanitizeFileName(fallbackName)
    const fileName = safeName.toLowerCase().endsWith('.ifc') ? safeName : `${safeName}.ifc`
    const url = URL.createObjectURL(blob)
    const link = document.createElement('a')
    link.href = url
    link.download = fileName
    document.body.appendChild(link)
    link.click()
    link.remove()
    window.setTimeout(() => URL.revokeObjectURL(url), 1000)
  } catch (error) {
    if (axios.isAxiosError(error) && error.response?.data instanceof Blob) {
      let message = '导出 IFC 失败'
      try {
        const parsed = JSON.parse(await error.response.data.text()) as { message?: string }
        message = parsed.message || message
      } catch {
        // Keep the generic message when the error body is not JSON.
      }
      throw new Error(message)
    }
    throw error
  }
}

export async function openInPascal(id: string): Promise<PascalOpenResult> {
  const { data } = await http.post<ApiResponse<PascalOpenResult>>(
    `/projects/${id}/pascal/open`,
    {},
    { timeout: 330000 },
  )
  return data.data
}

export async function publishProject(id: string): Promise<PublishedProject> {
  const { data } = await http.post<ApiResponse<PublishedProject>>(
    `/projects/${id}/publish`,
    {},
    { timeout: 120000 },
  )
  return data.data
}

export async function getRenderStatus(id: string): Promise<RenderStatus> {
  const { data } = await http.get<ApiResponse<RenderStatus>>(`/projects/${id}/render/status`)
  return data.data
}

export async function exportRenderGlb(id: string): Promise<RenderStatus> {
  const { data } = await http.post<ApiResponse<RenderStatus>>(
    `/projects/${id}/render/export`,
    {},
    { timeout: 300000 },
  )
  return data.data
}

function sanitizeFileName(name: string): string {
  const safe = name.replace(/[\\/:*?"<>|\r\n]+/g, '_').trim()
  return safe || 'FloorPlan'
}

function parseDownloadFilename(header: string | undefined): string {
  if (!header) {
    return ''
  }
  const utf8 = /filename\*=UTF-8''([^;]+)/i.exec(header)
  if (utf8?.[1]) {
    try {
      return decodeURIComponent(utf8[1]).replace(/^"|"$/g, '')
    } catch {
      return utf8[1]
    }
  }
  const plain = /filename="?([^";]+)"?/i.exec(header)
  return plain?.[1] ?? ''
}

function triggerDownload(blob: Blob, fileName: string): void {
  const url = URL.createObjectURL(blob)
  const link = document.createElement('a')
  link.href = url
  link.download = fileName
  document.body.appendChild(link)
  link.click()
  link.remove()
  window.setTimeout(() => URL.revokeObjectURL(url), 1500)
}

export function emptyAnnotation(): AnnotationData {
  return { nodes: [], walls: [], openings: [], rooms: [] }
}

function normalizeAnnotation(value: Partial<AnnotationData> | null | undefined): AnnotationData {
  return {
    nodes: Array.isArray(value?.nodes) ? value.nodes : [],
    walls: Array.isArray(value?.walls) ? value.walls : [],
    openings: Array.isArray(value?.openings) ? value.openings : [],
    rooms: Array.isArray(value?.rooms)
      ? value.rooms.map((room) => ({
          id: String(room.id),
          name: String(room.name || '房间'),
          source: room.source === 'manual' ? 'manual' : 'auto',
          points: Array.isArray(room.points)
            ? room.points.map((point) => ({ x: Number(point.x), y: Number(point.y) }))
            : [],
          areaM2: Number.isFinite(Number(room.areaM2)) ? Number(room.areaM2) : 0,
          perimeterMm: Number.isFinite(Number(room.perimeterMm)) ? Number(room.perimeterMm) : 0,
        }))
      : [],
    meta: value?.meta,
  }
}
