export type OpeningKind = 'door' | 'window'

export interface OpeningPreset {
  subtype: string
  label: string
  widthMm: number
  heightMm: number
  sillMm: number
}

export const DOOR_TYPES: OpeningPreset[] = [
  { subtype: 'entry', label: '入户门', widthMm: 1000, heightMm: 2100, sillMm: 0 },
  { subtype: 'bedroom', label: '卧室/书房门', widthMm: 900, heightMm: 2100, sillMm: 0 },
  { subtype: 'bathroom', label: '卫生间门', widthMm: 700, heightMm: 2100, sillMm: 0 },
  { subtype: 'kitchen', label: '厨房门', widthMm: 800, heightMm: 2100, sillMm: 0 },
  { subtype: 'sliding', label: '推拉门/垭口', widthMm: 1500, heightMm: 2100, sillMm: 0 },
]

export const WINDOW_TYPES: OpeningPreset[] = [
  { subtype: 'normal', label: '普通窗', widthMm: 1500, heightMm: 1500, sillMm: 900 },
  { subtype: 'floor', label: '落地窗', widthMm: 1800, heightMm: 2400, sillMm: 0 },
  { subtype: 'high', label: '高窗', widthMm: 1200, heightMm: 600, sillMm: 1800 },
  { subtype: 'bay', label: '飘窗', widthMm: 1800, heightMm: 1500, sillMm: 500 },
]

export const OPENING_SUBTYPE_LABELS: Record<string, string> = {
  entry: '入户门',
  bedroom: '卧室/书房门',
  bathroom: '卫生间门',
  kitchen: '厨房门',
  sliding: '推拉门/垭口',
  normal: '普通窗',
  floor: '落地窗',
  high: '高窗',
  bay: '飘窗',
}

export const DOOR_HINGE_OPTIONS = [
  { value: 'start', label: '合页在起点（A 端）' },
  { value: 'end', label: '合页在终点（B 端）' },
]

export const DOOR_SWING_OPTIONS = [
  { value: 'inward', label: '内开' },
  { value: 'outward', label: '外开' },
]

export function openingTypePresets(kind: OpeningKind): OpeningPreset[] {
  return kind === 'door' ? DOOR_TYPES : WINDOW_TYPES
}

export function findOpeningPreset(kind: OpeningKind, subtype: string | undefined): OpeningPreset | undefined {
  return openingTypePresets(kind).find((preset) => preset.subtype === subtype)
}

export function openingSubtypeLabel(kind: OpeningKind, subtype: string | undefined): string {
  if (subtype && OPENING_SUBTYPE_LABELS[subtype]) {
    return OPENING_SUBTYPE_LABELS[subtype]
  }
  return kind === 'door' ? '卧室/书房门' : '普通窗'
}

export function openingWidthModulus(kind: OpeningKind): number {
  return kind === 'door' ? 50 : 300
}

export function openingMinWidth(kind: OpeningKind): number {
  return kind === 'door' ? 600 : 300
}

export function snapOpeningWidth(kind: OpeningKind, widthMm: number): number {
  const modulus = openingWidthModulus(kind)
  const min = openingMinWidth(kind)
  const numeric = Number.isFinite(widthMm) ? widthMm : min
  return Math.max(min, Math.round(numeric / modulus) * modulus)
}

export interface OpeningOffsetResult {
  ok: boolean
  offsetMm: number
  adjusted: boolean
  message?: string
}

/**
 * 计算沿墙偏移：优先满足 100mm 门垛；若不足则自动向内移动并标记 adjusted。
 */
export function resolveOpeningOffset(
  rawOffsetMm: number,
  widthMm: number,
  wallLengthMm: number,
  minJambMm = 100,
): OpeningOffsetResult {
  const maxOffset = wallLengthMm - widthMm - minJambMm
  if (maxOffset < minJambMm) {
    return {
      ok: false,
      offsetMm: 0,
      adjusted: false,
      message: '墙段长度不足，无法满足两侧 100mm 门垛',
    }
  }
  const desired = Number.isFinite(rawOffsetMm) ? rawOffsetMm : minJambMm
  const clamped = Math.min(Math.max(Math.round(desired), minJambMm), Math.round(maxOffset))
  return {
    ok: true,
    offsetMm: clamped,
    adjusted: clamped !== Math.round(desired),
    message: clamped !== Math.round(desired) ? '门垛不足 100mm，已自动向墙内移动' : undefined,
  }
}
