import type {
  AnnotationData,
  AnnotationNode,
  AnnotationOpening,
  AnnotationWall,
} from '../api/projects'

export interface CorrectionOptions {
  weldMm: number
  clusterMm: number
  angleToleranceDeg: number
  minWallMm: number
  minJambMm: number
  gapCloseMm: number
  doorModulusMm: number
  windowModulusMm: number
  minDoorWidthMm: number
  minWindowWidthMm: number
  referenceAreaM2?: number
}

export interface CorrectionIssue {
  code: string
  severity: 'info' | 'warning' | 'error'
  message: string
  entityId?: string
  before?: string
  after?: string
  status?: 'pending' | 'accepted' | 'ignored'
}

export interface CorrectionReport {
  appliedAt: string
  applied: number
  rounds: number
  issues: CorrectionIssue[]
  options: CorrectionOptions
  roomsDetected: number
}

export interface CorrectionResult {
  annotation: AnnotationData
  report: CorrectionReport
}

export const DEFAULT_CORRECTION_OPTIONS: CorrectionOptions = {
  weldMm: 30,
  clusterMm: 30,
  angleToleranceDeg: 10,
  minWallMm: 30,
  minJambMm: 100,
  gapCloseMm: 60,
  doorModulusMm: 50,
  windowModulusMm: 300,
  minDoorWidthMm: 600,
  minWindowWidthMm: 300,
}

interface MutableData {
  nodes: AnnotationNode[]
  walls: AnnotationWall[]
  openings: AnnotationOpening[]
}

interface RuleResult {
  applied: number
  issues: CorrectionIssue[]
}

export function correctAnnotation(
  input: AnnotationData,
  overrides: Partial<CorrectionOptions> = {},
): CorrectionResult {
  const options: CorrectionOptions = {
    ...DEFAULT_CORRECTION_OPTIONS,
    ...overrides,
  }
  const issues: CorrectionIssue[] = []
  let applied = 0

  const source = stripMeta(input)
  let data: MutableData = {
    nodes: source.nodes.map((node) => ({ ...node })),
    walls: source.walls.map((wall) => ({ ...wall })),
    openings: source.openings.map((opening) => ({ ...opening })),
  }

  const step1 = weldData(data, options)
  data = step1.data
  applied += step1.applied
  issues.push(...step1.issues)

  const step2 = clusterData(data, options)
  data = step2.data
  applied += step2.applied
  issues.push(...step2.issues)

  const step3 = snapAngles(data, options)
  data = step3.data
  applied += step3.applied
  issues.push(...step3.issues)

  const step4 = cleanupData(data, options)
  data = step4.data
  applied += step4.applied
  issues.push(...step4.issues)

  const step5 = validateAndFix(data, options)
  data = step5.data
  applied += step5.applied
  issues.push(...step5.issues)

  const roomCheck = detectSmallRooms(data.nodes, data.walls)
  issues.push(...roomCheck.issues)

  const referenceArea = options.referenceAreaM2
  if (referenceArea && referenceArea > 0) {
    if (!roomCheck.areas.length) {
      issues.push({
        code: 'V12',
        severity: 'warning',
        message: '提供了参考面积，但没有识别到闭合房间，请检查墙体是否闭合',
      })
    } else {
      const detectedArea = roomCheck.areas.reduce((sum, area) => sum + area, 0)
      const deviation = Math.abs(detectedArea - referenceArea) / referenceArea
      if (deviation > 0.05) {
        issues.push({
          code: 'V12',
          severity: 'warning',
          message: `识别面积 ${detectedArea.toFixed(2)}㎡ 与参考面积 ${referenceArea.toFixed(2)}㎡ 偏差 ${(deviation * 100).toFixed(1)}%，请检查定标`,
        })
      }
    }
  }

  const finalizedIssues: CorrectionIssue[] = issues.map((issue) => ({
    ...issue,
    status: issue.status ?? 'pending',
  }))
  const report: CorrectionReport = {
    appliedAt: new Date().toISOString(),
    applied,
    rounds: 1,
    issues: finalizedIssues,
    options,
    roomsDetected: roomCheck.rooms,
  }

  return {
    annotation: {
      nodes: data.nodes,
      walls: data.walls,
      openings: data.openings,
      ...(input.rooms !== undefined
        ? {
            rooms: input.rooms.map((room) => ({
              ...room,
              points: room.points.map((point) => ({ ...point })),
            })),
          }
        : {}),
      meta: {
        raw: source,
        correction: report,
      },
    },
    report,
  }
}

export function stripMeta(annotation: AnnotationData): AnnotationData {
  const result: AnnotationData = {
    nodes: annotation.nodes.map((node) => ({ ...node })),
    walls: annotation.walls.map((wall) => ({ ...wall })),
    openings: annotation.openings.map((opening) => ({ ...opening })),
  }
  if (annotation.rooms !== undefined) {
    result.rooms = annotation.rooms.map((room) => ({
      ...room,
      points: room.points.map((point) => ({ ...point })),
    }))
  }
  return result
}

function weldData(data: MutableData, options: CorrectionOptions): RuleResult & { data: MutableData } {
  const result: RuleResult = { applied: 0, issues: [] }
  const representatives: AnnotationNode[] = []
  const nodeMap = new Map<string, string>()

  for (const node of data.nodes) {
    const existing = representatives.find(
      (candidate) => distance(candidate, node) <= options.weldMm,
    )
    if (existing) {
      nodeMap.set(node.id, existing.id)
      result.applied += 1
      result.issues.push({
        code: 'S1',
        severity: 'info',
        message: `节点 ${node.id} 与 ${existing.id} 距离小于 ${options.weldMm}mm，已焊接`,
        entityId: node.id,
      })
    } else {
      representatives.push({ ...node })
      nodeMap.set(node.id, node.id)
    }
  }

  const wallMap = new Map<string, string>()
  const walls: AnnotationWall[] = []
  for (const wall of data.walls) {
    const a = nodeMap.get(wall.a) ?? wall.a
    const b = nodeMap.get(wall.b) ?? wall.b
    if (a === b) {
      result.applied += 1
      result.issues.push({
        code: 'V02',
        severity: 'warning',
        message: '焊接后出现零长度墙，已删除',
        entityId: wall.id,
      })
      continue
    }

    const duplicate = walls.find(
      (candidate) =>
        (candidate.a === a && candidate.b === b) ||
        (candidate.a === b && candidate.b === a),
    )
    if (duplicate) {
      wallMap.set(wall.id, duplicate.id)
      result.applied += 1
      result.issues.push({
        code: 'V03',
        severity: 'error',
        message: `墙 ${wall.id} 与 ${duplicate.id} 重合，已合并`,
        entityId: wall.id,
      })
      continue
    }

    const copy = { ...wall, a, b }
    walls.push(copy)
    wallMap.set(wall.id, copy.id)
  }

  const openings = data.openings
    .filter((opening) => wallMap.has(opening.wallId))
    .map((opening) => ({
      ...opening,
      wallId: wallMap.get(opening.wallId) ?? opening.wallId,
    }))

  return {
    data: {
      nodes: representatives,
      walls,
      openings,
    },
    applied: result.applied,
    issues: result.issues,
  }
}

function clusterData(data: MutableData, options: CorrectionOptions): RuleResult & { data: MutableData } {
  const xValues = uniqueSorted(data.nodes.map((node) => node.x))
  const yValues = uniqueSorted(data.nodes.map((node) => node.y))
  const xMap = clusterValues(xValues, options.clusterMm)
  const yMap = clusterValues(yValues, options.clusterMm)

  let changed = 0
  const nodes = data.nodes.map((node) => {
    const x = xMap.get(node.x) ?? node.x
    const y = yMap.get(node.y) ?? node.y
    if (x !== node.x || y !== node.y) {
      changed += 1
    }
    return { ...node, x, y }
  })

  const issues: CorrectionIssue[] = []
  if (changed > 0) {
    issues.push({
      code: 'S2',
      severity: 'info',
      message: `坐标聚类：${changed} 个节点按 ${options.clusterMm}mm 容差对齐`,
    })
  }

  return {
    data: { ...data, nodes },
    applied: changed,
    issues,
  }
}

function snapAngles(data: MutableData, options: CorrectionOptions): RuleResult & { data: MutableData } {
  const nodeMap = new Map(data.nodes.map((node) => [node.id, node]))
  let applied = 0
  const issues: CorrectionIssue[] = []
  const reported = new Set<string>()

  // 最多 3 轮，处理共享节点被相邻墙二次带歪的情况
  for (let round = 0; round < 3; round += 1) {
    let changedThisRound = 0

    for (const wall of data.walls) {
      const a = nodeMap.get(wall.a)
      const b = nodeMap.get(wall.b)
      if (!a || !b) {
        continue
      }

      const angle = angleDeg(a, b)
      const horizontalDiff = Math.min(angle, Math.abs(180 - angle))
      const verticalDiff = Math.abs(angle - 90)
      const isHorizontal = horizontalDiff <= options.angleToleranceDeg
      const isVertical = verticalDiff <= options.angleToleranceDeg
      if (!isHorizontal && !isVertical) {
        continue
      }

      const before = `${a.x},${a.y};${b.x},${b.y}`
      if (isHorizontal) {
        const y = Math.round((a.y + b.y) / 2)
        a.y = y
        b.y = y
      } else {
        const x = Math.round((a.x + b.x) / 2)
        a.x = x
        b.x = x
      }

      if (before !== `${a.x},${a.y};${b.x},${b.y}`) {
        applied += 1
        changedThisRound += 1
        if (!reported.has(wall.id)) {
          reported.add(wall.id)
          issues.push({
            code: 'S3',
            severity: 'info',
            message: `墙 ${wall.id} 角度在 ${options.angleToleranceDeg}° 内，已吸附为水平/垂直`,
            entityId: wall.id,
            before,
            after: `${a.x},${a.y};${b.x},${b.y}`,
          })
        }
      }
    }

    if (changedThisRound === 0) {
      break
    }
  }

  const walls = data.walls.filter((wall) => {
    const a = nodeMap.get(wall.a)
    const b = nodeMap.get(wall.b)
    return a && b && distance(a, b) > 0.001
  })

  return {
    data: { ...data, walls },
    applied,
    issues,
  }
}

function cleanupData(data: MutableData, options: CorrectionOptions): RuleResult & { data: MutableData } {
  const result: RuleResult = { applied: 0, issues: [] }
  let walls = [...data.walls]

  walls = walls.filter((wall) => {
    const a = nodeById(data.nodes, wall.a)
    const b = nodeById(data.nodes, wall.b)
    if (!a || !b) {
      result.applied += 1
      result.issues.push({
        code: 'V02',
        severity: 'warning',
        message: `墙 ${wall.id} 的端点不存在，已删除`,
        entityId: wall.id,
      })
      return false
    }
    const length = distance(a, b)
    if (length < options.minWallMm) {
      result.applied += 1
      result.issues.push({
        code: 'V02',
        severity: 'warning',
        message: `墙 ${wall.id} 长度 ${Math.round(length)}mm 小于 ${options.minWallMm}mm，已删除`,
        entityId: wall.id,
      })
      return false
    }
    return true
  })

  const merged = mergeCollinearWalls(data.nodes, walls, data.openings, options)
  walls = merged.walls
  result.applied += merged.applied
  result.issues.push(...merged.issues)

  const usedNodeIds = new Set<string>()
  walls.forEach((wall) => {
    usedNodeIds.add(wall.a)
    usedNodeIds.add(wall.b)
  })
  const nodes = data.nodes.filter((node) => usedNodeIds.has(node.id))
  const openings = data.openings.filter((opening) =>
    walls.some((wall) => wall.id === opening.wallId),
  )

  const duplicates = removeDuplicateWalls(walls, openings, nodes)
  walls = duplicates.walls
  result.applied += duplicates.applied
  result.issues.push(...duplicates.issues)

  return {
    data: { nodes, walls, openings: duplicates.openings },
    applied: result.applied,
    issues: result.issues,
  }
}

function mergeCollinearWalls(
  nodes: AnnotationNode[],
  walls: AnnotationWall[],
  openings: AnnotationOpening[],
  options: CorrectionOptions,
): { walls: AnnotationWall[]; applied: number; issues: CorrectionIssue[] } {
  const issues: CorrectionIssue[] = []
  let applied = 0
  const degree = nodeDegrees(walls)
  const nodeMap = new Map(nodes.map((node) => [node.id, node]))
  const removed = new Set<string>()
  let result = [...walls]

  for (const node of nodes) {
    if ((degree.get(node.id) ?? 0) !== 2) {
      continue
    }
    const incident = result.filter((wall) => wall.a === node.id || wall.b === node.id)
    if (incident.length !== 2) {
      continue
    }
    const [first, second] = incident
    if (first.thicknessMm !== second.thicknessMm) {
      continue
    }
    if (
      openings.some((opening) => opening.wallId === first.id) ||
      openings.some((opening) => opening.wallId === second.id)
    ) {
      continue
    }

    const firstOther = first.a === node.id ? first.b : first.a
    const secondOther = second.a === node.id ? second.b : second.a
    const otherA = nodeMap.get(firstOther)
    const otherB = nodeMap.get(secondOther)
    if (!otherA || !otherB) {
      continue
    }

    const v1 = { x: node.x - otherA.x, y: node.y - otherA.y }
    const v2 = { x: otherB.x - node.x, y: otherB.y - node.y }
    const angle = angleBetweenVectors(v1, v2)
    if (angle > options.angleToleranceDeg) {
      continue
    }

    const mergedWall: AnnotationWall = {
      ...first,
      id: first.id,
      a: otherA.id,
      b: otherB.id,
      heightMm: Math.max(first.heightMm, second.heightMm),
    }
    result = result.filter((wall) => wall.id !== first.id && wall.id !== second.id)
    result.push(mergedWall)
    removed.add(second.id)
    applied += 1
    issues.push({
      code: 'S4',
      severity: 'info',
      message: `共线碎墙 ${first.id} + ${second.id} 已合并`,
      entityId: first.id,
    })
  }

  return {
    walls: result.filter((wall) => !removed.has(wall.id)),
    applied,
    issues,
  }
}

function removeDuplicateWalls(
  walls: AnnotationWall[],
  openings: AnnotationOpening[],
  nodes: AnnotationNode[],
): { walls: AnnotationWall[]; openings: AnnotationOpening[]; applied: number; issues: CorrectionIssue[] } {
  const issues: CorrectionIssue[] = []
  let applied = 0
  const kept: AnnotationWall[] = []
  const idMap = new Map<string, string>()
  const nodeMap = new Map(nodes.map((node) => [node.id, node]))

  for (const wall of walls) {
    const duplicate = kept.find((candidate) =>
      isDuplicateWall(candidate, wall, nodeMap),
    )

    if (duplicate) {
      idMap.set(wall.id, duplicate.id)
      applied += 1
      issues.push({
        code: 'V03',
        severity: 'error',
        message: `墙 ${wall.id} 与 ${duplicate.id} 重合度超过 90%，已合并`,
        entityId: wall.id,
      })
    } else {
      kept.push(wall)
      idMap.set(wall.id, wall.id)
    }
  }

  const remapped = openings
    .filter((opening) => idMap.has(opening.wallId))
    .map((opening) => ({
      ...opening,
      wallId: idMap.get(opening.wallId) ?? opening.wallId,
    }))

  return { walls: kept, openings: remapped, applied, issues }
}

function validateAndFix(
  data: MutableData,
  options: CorrectionOptions,
): RuleResult & { data: MutableData } {
  const result: RuleResult = { applied: 0, issues: [] }

  const gap = closeGaps(data, options)
  data = gap.data
  result.applied += gap.applied
  result.issues.push(...gap.issues)

  const openings = normalizeOpenings(data, options)
  result.applied += openings.applied
  result.issues.push(...openings.issues)

  const walls = data.walls.map((wall) => {
    const a = nodeById(data.nodes, wall.a)
    const b = nodeById(data.nodes, wall.b)
    if (!a || !b) {
      return wall
    }
    const angle = angleDeg(a, b)
    const horizontalDiff = Math.min(angle, Math.abs(180 - angle))
    const verticalDiff = Math.abs(angle - 90)
    const isAxis =
      horizontalDiff <= options.angleToleranceDeg ||
      verticalDiff <= options.angleToleranceDeg
    if (!isAxis && !wall.isOblique) {
      result.applied += 1
      result.issues.push({
        code: 'V04',
        severity: 'info',
        message: `墙 ${wall.id} 为斜墙（${angle.toFixed(1)}°），已标记 isOblique`,
        entityId: wall.id,
      })
      return { ...wall, isOblique: true }
    }
    return wall
  })

  return {
    data: {
      nodes: data.nodes,
      walls,
      openings: openings.openings,
    },
    applied: result.applied,
    issues: result.issues,
  }
}

function closeGaps(
  data: MutableData,
  options: CorrectionOptions,
): RuleResult & { data: MutableData } {
  const result: RuleResult = { applied: 0, issues: [] }
  const degree = nodeDegrees(data.walls)
  const walls = [...data.walls]
  const nodes = [...data.nodes]

  for (const node of nodes) {
    if ((degree.get(node.id) ?? 0) !== 1) {
      continue
    }

    let nearest: AnnotationNode | null = null
    let nearestDistance = Number.POSITIVE_INFINITY
    for (const candidate of nodes) {
      if (candidate.id === node.id) {
        continue
      }
      if (wallExists(walls, node.id, candidate.id)) {
        continue
      }
      const gap = distance(node, candidate)
      if (gap < nearestDistance && gap <= options.gapCloseMm) {
        nearest = candidate
        nearestDistance = gap
      }
    }

    if (nearest && (degree.get(nearest.id) ?? 0) > 0) {
      const incident = walls.find(
        (wall) => wall.a === node.id || wall.b === node.id,
      )
      walls.push({
        id: nextId('w', walls),
        a: node.id,
        b: nearest.id,
        thicknessMm: incident?.thicknessMm ?? 120,
        heightMm: incident?.heightMm ?? 2800,
        kind: incident?.kind ?? 'interior',
        isOblique: false,
      })
      result.applied += 1
      result.issues.push({
        code: 'V01',
        severity: 'info',
        message: `墙端 ${node.id} 与 ${nearest.id} 间隙 ${Math.round(nearestDistance)}mm，已自动闭合`,
        entityId: node.id,
      })
      degree.set(node.id, 2)
      degree.set(nearest.id, (degree.get(nearest.id) ?? 0) + 1)
    } else {
      result.issues.push({
        code: 'V01',
        severity: 'warning',
        message: `节点 ${node.id} 未闭合，附近 ${options.gapCloseMm}mm 内没有可连接节点`,
        entityId: node.id,
      })
    }
  }

  return {
    data: { ...data, walls },
    applied: result.applied,
    issues: result.issues,
  }
}

function normalizeOpenings(
  data: MutableData,
  options: CorrectionOptions,
): { openings: AnnotationOpening[]; applied: number; issues: CorrectionIssue[] } {
  const issues: CorrectionIssue[] = []
  let applied = 0
  const normalized: AnnotationOpening[] = []
  const nodeMap = new Map(data.nodes.map((node) => [node.id, node]))
  const wallMap = new Map(data.walls.map((wall) => [wall.id, wall]))

  for (const opening of data.openings) {
    const wall = wallMap.get(opening.wallId)
    if (!wall) {
      applied += 1
      issues.push({
        code: 'V07',
        severity: 'error',
        message: `门窗 ${opening.id} 所属墙体不存在，已删除`,
        entityId: opening.id,
      })
      continue
    }
    const a = nodeMap.get(wall.a)
    const b = nodeMap.get(wall.b)
    if (!a || !b) {
      applied += 1
      issues.push({
        code: 'V07',
        severity: 'error',
        message: `门窗 ${opening.id} 的墙体端点不存在，已删除`,
        entityId: opening.id,
      })
      continue
    }

    const wallLength = distance(a, b)
    const isDoor = opening.kind === 'door'
    const modulus = isDoor ? options.doorModulusMm : options.windowModulusMm
    const minWidth = isDoor ? options.minDoorWidthMm : options.minWindowWidthMm
    const maxWidth = wallLength - options.minJambMm * 2
    if (maxWidth < minWidth) {
      applied += 1
      issues.push({
        code: 'V06',
        severity: 'error',
        message: `门窗 ${opening.id} 所在墙太短，已删除`,
        entityId: opening.id,
      })
      continue
    }

    let width = opening.widthMm
    if (!opening.sizeLocked) {
      width = snapModulus(opening.widthMm, modulus, minWidth, maxWidth)
      if (width !== opening.widthMm) {
        applied += 1
        issues.push({
          code: 'V09',
          severity: 'info',
          message: `门窗 ${opening.id} 宽度 ${opening.widthMm}mm 已吸附到 ${width}mm`,
          entityId: opening.id,
          before: `${opening.widthMm}`,
          after: `${width}`,
        })
      }
    } else {
      const clamped = clamp(width, minWidth, maxWidth)
      if (clamped !== width) {
        applied += 1
        issues.push({
          code: 'V05',
          severity: 'warning',
          message: `门窗 ${opening.id} 的手动宽度超出墙体范围，已裁剪为 ${Math.round(clamped)}mm`,
          entityId: opening.id,
          before: `${width}`,
          after: `${Math.round(clamped)}`,
        })
        width = clamped
      }
    }

    let offset = clamp(opening.offsetMm, options.minJambMm, wallLength - width - options.minJambMm)
    if (offset !== opening.offsetMm) {
      applied += 1
      issues.push({
        code: 'V05',
        severity: 'warning',
        message: `门窗 ${opening.id} 越界，偏移已修正为 ${Math.round(offset)}mm`,
        entityId: opening.id,
        before: `${opening.offsetMm}`,
        after: `${Math.round(offset)}`,
      })
    }

    let height = opening.heightMm
    let sill = opening.sillMm
    const wallHeight = wall.heightMm > 0 ? wall.heightMm : 2800
    if (isDoor) {
      sill = 0
      if (height > wallHeight) {
        applied += 1
        issues.push({
          code: 'V10',
          severity: 'warning',
          message: `门 ${opening.id} 高度超过墙高，已调整为 ${wallHeight}mm`,
          entityId: opening.id,
        })
        height = wallHeight
      }
    } else {
      sill = clamp(sill, 0, Math.max(0, wallHeight - options.minWindowWidthMm))
      const maxHeight = wallHeight - sill
      if (maxHeight < options.minWindowWidthMm) {
        applied += 1
        issues.push({
          code: 'V10',
          severity: 'error',
          message: `窗 ${opening.id} 窗台过高，已删除`,
          entityId: opening.id,
        })
        continue
      }
      if (height > maxHeight) {
        applied += 1
        issues.push({
          code: 'V10',
          severity: 'warning',
          message: `窗 ${opening.id} 高度超过墙高，已调整为 ${maxHeight}mm`,
          entityId: opening.id,
        })
        height = maxHeight
      }
    }

    const overlap = normalized
      .filter((candidate) => candidate.wallId === opening.wallId)
      .some(
        (candidate) =>
          offset < candidate.offsetMm + candidate.widthMm &&
          offset + width > candidate.offsetMm,
      )
    if (overlap) {
      applied += 1
      issues.push({
        code: 'V08',
        severity: 'error',
        message: `门窗 ${opening.id} 与已有门窗重叠，已删除后者`,
        entityId: opening.id,
      })
      continue
    }

    normalized.push({
      ...opening,
      widthMm: width,
      offsetMm: Math.round(offset),
      heightMm: Math.round(height),
      sillMm: Math.round(sill),
    })
  }

  return { openings: normalized, applied, issues }
}

function detectSmallRooms(
  nodes: AnnotationNode[],
  walls: AnnotationWall[],
): { rooms: number; areas: number[]; issues: CorrectionIssue[] } {
  if (!nodes.length || !walls.length) {
    return { rooms: 0, areas: [], issues: [] }
  }

  const minX = Math.min(...nodes.map((node) => node.x))
  const maxX = Math.max(...nodes.map((node) => node.x))
  const minY = Math.min(...nodes.map((node) => node.y))
  const maxY = Math.max(...nodes.map((node) => node.y))
  const margin = 1000
  let cellSize = 200
  const spanX = maxX - minX + margin * 2
  const spanY = maxY - minY + margin * 2
  let cols = Math.ceil(spanX / cellSize)
  let rows = Math.ceil(spanY / cellSize)
  while (cols * rows > 360_000) {
    cellSize *= 2
    cols = Math.ceil(spanX / cellSize)
    rows = Math.ceil(spanY / cellSize)
  }

  const blocked = new Uint8Array(cols * rows)
  const nodeMap = new Map(nodes.map((node) => [node.id, node]))
  for (const wall of walls) {
    const a = nodeMap.get(wall.a)
    const b = nodeMap.get(wall.b)
    if (!a || !b) {
      continue
    }
    const steps = Math.max(1, Math.ceil(distance(a, b) / (cellSize / 2)))
    for (let i = 0; i <= steps; i += 1) {
      const t = i / steps
      const x = a.x + (b.x - a.x) * t
      const y = a.y + (b.y - a.y) * t
      const col = Math.floor((x - minX + margin) / cellSize)
      const row = Math.floor((y - minY + margin) / cellSize)
      for (let dy = -1; dy <= 1; dy += 1) {
        for (let dx = -1; dx <= 1; dx += 1) {
          const c = col + dx
          const r = row + dy
          if (c >= 0 && c < cols && r >= 0 && r < rows) {
            blocked[r * cols + c] = 1
          }
        }
      }
    }
  }

  const visited = new Uint8Array(cols * rows)
  const queue: number[] = []
  const push = (col: number, row: number) => {
    if (col < 0 || col >= cols || row < 0 || row >= rows) {
      return
    }
    const index = row * cols + col
    if (blocked[index] || visited[index]) {
      return
    }
    visited[index] = 1
    queue.push(index)
  }

  for (let col = 0; col < cols; col += 1) {
    push(col, 0)
    push(col, rows - 1)
  }
  for (let row = 0; row < rows; row += 1) {
    push(0, row)
    push(cols - 1, row)
  }

  while (queue.length) {
    const index = queue.pop()!
    const col = index % cols
    const row = Math.floor(index / cols)
    push(col - 1, row)
    push(col + 1, row)
    push(col, row - 1)
    push(col, row + 1)
  }

  const cellArea = (cellSize * cellSize) / 1_000_000
  const roomAreas: number[] = []
  for (let index = 0; index < blocked.length; index += 1) {
    if (blocked[index] || visited[index]) {
      continue
    }
    let area = 0
    const stack = [index]
    visited[index] = 1
    while (stack.length) {
      const current = stack.pop()!
      area += cellArea
      const col = current % cols
      const row = Math.floor(current / cols)
      const neighbors = [
        current - 1,
        current + 1,
        current - cols,
        current + cols,
      ]
      for (const neighbor of neighbors) {
        if (neighbor < 0 || neighbor >= blocked.length) {
          continue
        }
        const ncol = neighbor % cols
        const nrow = Math.floor(neighbor / cols)
        if (Math.abs(ncol - col) + Math.abs(nrow - row) !== 1) {
          continue
        }
        if (!blocked[neighbor] && !visited[neighbor]) {
          visited[neighbor] = 1
          stack.push(neighbor)
        }
      }
    }
    roomAreas.push(area)
  }

  const smallRooms = roomAreas.filter((area) => area > 0 && area < 2)
  const issues: CorrectionIssue[] = []
  if (smallRooms.length) {
    issues.push({
      code: 'V11',
      severity: 'warning',
      message: `检测到 ${smallRooms.length} 个面积小于 2㎡ 的封闭区域，请检查墙体标注`,
    })
  }

  return {
    rooms: roomAreas.length,
    areas: roomAreas,
    issues,
  }
}

function isDuplicateWall(
  first: AnnotationWall,
  second: AnnotationWall,
  nodeMap: Map<string, AnnotationNode>,
): boolean {
  const sameEnds =
    (first.a === second.a && first.b === second.b) ||
    (first.a === second.b && first.b === second.a)
  if (sameEnds) {
    return true
  }

  const a1 = nodeMap.get(first.a)
  const b1 = nodeMap.get(first.b)
  const a2 = nodeMap.get(second.a)
  const b2 = nodeMap.get(second.b)
  if (!a1 || !b1 || !a2 || !b2) {
    return false
  }

  const dx1 = b1.x - a1.x
  const dy1 = b1.y - a1.y
  const dx2 = b2.x - a2.x
  const dy2 = b2.y - a2.y
  const len1 = Math.hypot(dx1, dy1)
  const len2 = Math.hypot(dx2, dy2)
  if (len1 < 1 || len2 < 1) {
    return false
  }

  const ux1 = dx1 / len1
  const uy1 = dy1 / len1
  const ux2 = dx2 / len2
  const uy2 = dy2 / len2
  const cross = Math.abs(ux1 * uy2 - uy1 * ux2)
  if (cross > Math.sin((5 * Math.PI) / 180)) {
    return false
  }

  const distanceA2 = Math.abs(ux1 * (a2.y - a1.y) - uy1 * (a2.x - a1.x))
  const distanceB2 = Math.abs(ux1 * (b2.y - a1.y) - uy1 * (b2.x - a1.x))
  if (Math.max(distanceA2, distanceB2) > 10) {
    return false
  }

  const project = (point: AnnotationNode) =>
    ((point.x - a1.x) * ux1 + (point.y - a1.y) * uy1) / len1
  const t1 = project(a2)
  const t2 = project(b2)
  const overlapStart = Math.max(0, Math.min(t1, t2))
  const overlapEnd = Math.min(1, Math.max(t1, t2))
  const overlapLength = Math.max(0, overlapEnd - overlapStart) * len1
  return overlapLength / Math.min(len1, len2) > 0.9
}

function nodeDegrees(walls: AnnotationWall[]): Map<string, number> {
  const degree = new Map<string, number>()
  for (const wall of walls) {
    degree.set(wall.a, (degree.get(wall.a) ?? 0) + 1)
    degree.set(wall.b, (degree.get(wall.b) ?? 0) + 1)
  }
  return degree
}

function wallExists(walls: AnnotationWall[], a: string, b: string): boolean {
  return walls.some(
    (wall) =>
      (wall.a === a && wall.b === b) ||
      (wall.a === b && wall.b === a),
  )
}

function nodeById(nodes: AnnotationNode[], id: string): AnnotationNode | undefined {
  return nodes.find((node) => node.id === id)
}

function distance(first: AnnotationNode, second: AnnotationNode): number {
  return Math.hypot(first.x - second.x, first.y - second.y)
}

function angleDeg(first: AnnotationNode, second: AnnotationNode): number {
  let degrees = (Math.atan2(second.y - first.y, second.x - first.x) * 180) / Math.PI
  if (degrees < 0) {
    degrees += 180
  }
  return degrees
}

function angleBetweenVectors(
  first: { x: number; y: number },
  second: { x: number; y: number },
): number {
  const firstAngle = (Math.atan2(first.y, first.x) * 180) / Math.PI
  const secondAngle = (Math.atan2(second.y, second.x) * 180) / Math.PI
  let diff = Math.abs(firstAngle - secondAngle)
  if (diff > 180) {
    diff = 360 - diff
  }
  return diff
}

function snapModulus(value: number, modulus: number, min: number, max: number): number {
  const snapped = Math.round(value / modulus) * modulus
  if (snapped < min) {
    return Math.min(Math.ceil(min / modulus) * modulus, max)
  }
  if (snapped > max) {
    return Math.max(Math.floor(max / modulus) * modulus, min)
  }
  return snapped
}

function clusterValues(values: number[], tolerance: number): Map<number, number> {
  const result = new Map<number, number>()
  let group: number[] = []
  let previous: number | null = null

  const flush = () => {
    if (!group.length) {
      return
    }
    const representative = Math.round(
      group.reduce((sum, value) => sum + value, 0) / group.length,
    )
    group.forEach((value) => result.set(value, representative))
    group = []
  }

  for (const value of values) {
    if (previous === null || Math.abs(value - previous) <= tolerance) {
      group.push(value)
    } else {
      flush()
      group.push(value)
    }
    previous = value
  }
  flush()
  return result
}

function uniqueSorted(values: number[]): number[] {
  return [...new Set(values)].sort((a, b) => a - b)
}

function nextId(prefix: string, items: { id: string }[]): string {
  let max = 0
  for (const item of items) {
    const value = Number(item.id.slice(prefix.length))
    if (Number.isFinite(value)) {
      max = Math.max(max, value)
    }
  }
  return `${prefix}${max + 1}`
}

function clamp(value: number, min: number, max: number): number {
  return Math.min(Math.max(value, min), max)
}
