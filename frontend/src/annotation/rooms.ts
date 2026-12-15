import type {
  AnnotationNode,
  AnnotationRoom,
  AnnotationWall,
  RoomPoint,
} from '../api/projects'

export interface RoomDetectionOptions {
  /** 小于该面积的封闭区域不视为房间（默认 2 ㎡）。 */
  minAreaM2?: number
}

type DetectedRoom = Omit<AnnotationRoom, 'name'>

interface FaceEdge {
  from: AnnotationNode
  to: AnnotationNode
  thickness: number
}

interface AdjacencyEntry {
  to: string
  wall: AnnotationWall
}

/**
 * 自动识别四边形房间：
 * - 将墙体中心线看成平面图，按角度顺序遍历半边走，得到每个封闭面；
 * - 合并同一直线上的中间节点（例如一面长墙被 T 形节点分成两段）；
 * - 只保留简化后恰好 4 个角的封闭面，其他形状（L 形等）交给用户手动标注；
 * - 每个边按墙体厚度向内偏移 half-thickness，面积按墙体内边线净面积计算。
 */
export function detectQuadRooms(
  nodes: AnnotationNode[],
  walls: AnnotationWall[],
  options: RoomDetectionOptions = {},
): DetectedRoom[] {
  const minAreaM2 = options.minAreaM2 ?? 2
  if (nodes.length < 4 || walls.length < 4) {
    return []
  }
  const graph = planarizeGraph(nodes, walls)
  if (graph.nodes.length < 4 || graph.walls.length < 4) {
    return []
  }

  const nodeMap = new Map(graph.nodes.map((node) => [node.id, node]))
  const adjacency = new Map<string, AdjacencyEntry[]>()
  for (const wall of graph.walls) {
    if (!nodeMap.has(wall.a) || !nodeMap.has(wall.b) || wall.a === wall.b) {
      continue
    }
    addAdjacency(adjacency, wall.a, wall.b, wall)
    addAdjacency(adjacency, wall.b, wall.a, wall)
  }

  for (const [nodeId, list] of adjacency) {
    const origin = nodeMap.get(nodeId)
    if (!origin) {
      continue
    }
    list.sort((first, second) => {
      const a = nodeMap.get(first.to)
      const b = nodeMap.get(second.to)
      if (!a || !b) {
        return 0
      }
      return (
        Math.atan2(a.y - origin.y, a.x - origin.x) -
        Math.atan2(b.y - origin.y, b.x - origin.x)
      )
    })
  }

  const visited = new Set<string>()
  const rooms: DetectedRoom[] = []

  for (const wall of graph.walls) {
    const a = nodeMap.get(wall.a)
    const b = nodeMap.get(wall.b)
    if (!a || !b || a.id === b.id) {
      continue
    }
    for (const direction of [0, 1]) {
      const startFrom = direction === 0 ? a : b
      const startTo = direction === 0 ? b : a
      const startKey = halfEdgeKey(wall.id, startFrom.id, startTo.id)
      if (visited.has(startKey)) {
        continue
      }

      const walked = walkLeftFace(
        nodeMap,
        adjacency,
        visited,
        wall,
        startFrom,
        startTo,
      )
      if (!walked || walked.nodes.length < 3 || walked.walls.length < 3) {
        continue
      }

      const centerline = walked.nodes.map((node) => ({ x: node.x, y: node.y }))
      if (signedArea(centerline) <= 0) {
        // 外侧面的行走方向是顺时针，面积为负。
        continue
      }

      const edges = mergeCollinearEdges(
        walked.nodes.map((node, index) => ({
          from: node,
          to: walked.nodes[(index + 1) % walked.nodes.length],
          thickness: normalizeThickness(walked.walls[index]?.thicknessMm),
        })),
      )
      if (edges.length !== 4) {
        // L 形、凹多边形或其他形状不自动识别，由用户手动标注。
        continue
      }

      const centerPoints = edges.map((edge) => ({ x: edge.from.x, y: edge.from.y }))
      if (!isSimplePolygon(centerPoints)) {
        continue
      }

      const inner = offsetInward(edges)
      const points =
        inner && isSimplePolygon(inner) && polygonAreaM2(inner) < polygonAreaM2(centerPoints)
          ? inner.map((point) => ({ x: round(point.x, 1), y: round(point.y, 1) }))
          : centerPoints

      const areaM2 = roundPolygonArea(points)
      if (!Number.isFinite(areaM2) || areaM2 < minAreaM2) {
        continue
      }

      const cornerIds = edges.map((edge) => edge.from.id).sort()
      rooms.push({
        id: `auto-${cornerIds.join('_')}`,
        source: 'auto',
        points,
        areaM2,
        perimeterMm: Math.round(polygonPerimeterMm(points)),
      })
    }
  }

  return rooms
}

/**
 * 把自动识别的房间与已有房间合并：
 * - 手动标注房间原样保留；
 * - 自动房间优先按稳定 id 匹配旧名称，其次按中心点/面积接近匹配，保留用户改过的名字；
 * - 新房间生成不重复的默认名称“房间N”。
 */
export function syncAutoRooms(
  existing: AnnotationRoom[],
  nodes: AnnotationNode[],
  walls: AnnotationWall[],
): AnnotationRoom[] {
  const manual = existing
    .filter((room) => room.source === 'manual')
    .map(cloneRoom)
  const oldAuto = existing.filter((room) => room.source === 'auto')
  const detected = detectQuadRooms(nodes, walls)
  const usedOldIds = new Set<string>()
  const usedNames = new Set(manual.map((room) => room.name).filter(Boolean))
  const result: AnnotationRoom[] = []

  for (const room of detected) {
    let match = oldAuto.find(
      (candidate) => candidate.id === room.id && !usedOldIds.has(candidate.id),
    )
    if (!match) {
      const centroid = polygonCentroid(room.points)
      match = oldAuto.find((candidate) => {
        if (usedOldIds.has(candidate.id) || candidate.points.length < 3) {
          return false
        }
        const distance = pointDistance(polygonCentroid(candidate.points), centroid)
        const areaDelta = Math.abs(candidate.areaM2 - room.areaM2)
        return distance <= 1500 && areaDelta <= Math.max(1, room.areaM2 * 0.35)
      })
    }

    let name = match?.name?.trim() ?? ''
    if (match) {
      usedOldIds.add(match.id)
    }
    if (!name) {
      name = nextRoomName(usedNames)
    }
    if (usedNames.has(name) && !match) {
      name = nextRoomName(usedNames)
    }
    usedNames.add(name)

    result.push({
      ...room,
      name,
    })
  }

  // 手动房间如果缺少名字，也补一个默认名字。
  for (const room of manual) {
    if (!room.name?.trim()) {
      room.name = nextRoomName(usedNames)
      usedNames.add(room.name)
    }
  }

  return [...result, ...manual]
}

export function buildManualRoom(
  rawPoints: RoomPoint[],
  existing: AnnotationRoom[],
): AnnotationRoom {
  const points = dedupePoints(rawPoints).map((point) => ({
    x: round(point.x, 1),
    y: round(point.y, 1),
  }))
  const usedIds = new Set(existing.map((room) => room.id))
  let index = 1
  while (usedIds.has(`manual-${index}`)) {
    index += 1
  }
  return {
    id: `manual-${index}`,
    name: nextRoomName(new Set(existing.map((room) => room.name))),
    source: 'manual',
    points,
    areaM2: roundPolygonArea(points),
    perimeterMm: Math.round(polygonPerimeterMm(points)),
  }
}

export function nextRoomName(usedNames: Iterable<string>): string {
  const used = new Set(usedNames)
  let index = 1
  while (used.has(`房间${index}`)) {
    index += 1
  }
  return `房间${index}`
}

export function polygonSignedArea(points: RoomPoint[]): number {
  let sum = 0
  for (let index = 0; index < points.length; index += 1) {
    const current = points[index]
    const next = points[(index + 1) % points.length]
    sum += current.x * next.y - next.x * current.y
  }
  return sum / 2
}

export function polygonAreaM2(points: RoomPoint[]): number {
  return Math.abs(polygonSignedArea(points)) / 1_000_000
}

export function roundPolygonArea(points: RoomPoint[]): number {
  return round(polygonAreaM2(points), 1)
}

export function polygonPerimeterMm(points: RoomPoint[]): number {
  let sum = 0
  for (let index = 0; index < points.length; index += 1) {
    sum += pointDistance(points[index], points[(index + 1) % points.length])
  }
  return sum
}

export function polygonCentroid(points: RoomPoint[]): RoomPoint {
  if (!points.length) {
    return { x: 0, y: 0 }
  }
  let doubleArea = 0
  let cx = 0
  let cy = 0
  for (let index = 0; index < points.length; index += 1) {
    const current = points[index]
    const next = points[(index + 1) % points.length]
    const cross = current.x * next.y - next.x * current.y
    doubleArea += cross
    cx += (current.x + next.x) * cross
    cy += (current.y + next.y) * cross
  }
  if (Math.abs(doubleArea) < 1e-6) {
    return {
      x: points.reduce((sum, point) => sum + point.x, 0) / points.length,
      y: points.reduce((sum, point) => sum + point.y, 0) / points.length,
    }
  }
  return {
    x: cx / (3 * doubleArea),
    y: cy / (3 * doubleArea),
  }
}

export function pointInPolygon(point: RoomPoint, polygon: RoomPoint[]): boolean {
  if (polygon.length < 3) {
    return false
  }
  let inside = false
  for (let i = 0, j = polygon.length - 1; i < polygon.length; j = i, i += 1) {
    const a = polygon[i]
    const b = polygon[j]
    const intersects =
      a.y > point.y !== b.y > point.y &&
      point.x < ((b.x - a.x) * (point.y - a.y)) / (b.y - a.y || 1e-9) + a.x
    if (intersects) {
      inside = !inside
    }
  }
  return inside
}

export function roomAtPoint(
  rooms: AnnotationRoom[],
  point: RoomPoint,
): AnnotationRoom | null {
  for (let index = rooms.length - 1; index >= 0; index -= 1) {
    const room = rooms[index]
    if (room.points.length >= 3 && pointInPolygon(point, room.points)) {
      return room
    }
  }
  return null
}

export function isSimplePolygon(points: RoomPoint[]): boolean {
  if (points.length < 3) {
    return false
  }
  for (let i = 0; i < points.length; i += 1) {
    const a = points[i]
    const b = points[(i + 1) % points.length]
    if (pointDistance(a, b) < 1e-3) {
      return false
    }
    for (let j = i + 1; j < points.length; j += 1) {
      if (j === i || (j + 1) % points.length === i || (i + 1) % points.length === j) {
        continue
      }
      if (segmentsIntersect(a, b, points[j], points[(j + 1) % points.length])) {
        return false
      }
    }
  }
  return Math.abs(polygonSignedArea(points)) > 1e-3
}

interface RawSegment {
  ax: number
  ay: number
  bx: number
  by: number
  thickness: number
}

/**
 * 把墙体中心线平面化：在 T 形接点、墙体交叉处以及落在墙上的节点处拆分墙段，
 * 这样用户即使没有预先在交点处拆分墙体，也能识别出封闭房间。
 */
function planarizeGraph(
  nodes: AnnotationNode[],
  walls: AnnotationWall[],
): { nodes: AnnotationNode[]; walls: AnnotationWall[] } {
  const nodeMap = new Map(nodes.map((node) => [node.id, node]))
  const segments: RawSegment[] = []
  for (const wall of walls) {
    const a = nodeMap.get(wall.a)
    const b = nodeMap.get(wall.b)
    if (!a || !b || Math.hypot(b.x - a.x, b.y - a.y) < 1e-3) {
      continue
    }
    segments.push({
      ax: a.x,
      ay: a.y,
      bx: b.x,
      by: b.y,
      thickness: normalizeThickness(wall.thicknessMm),
    })
  }
  if (!segments.length) {
    return { nodes: [], walls: [] }
  }

  const vertices: AnnotationNode[] = []
  const buckets = new Map<string, AnnotationNode[]>()
  const bucketKey = (x: number, y: number) =>
    `${Math.round(x / 10)}:${Math.round(y / 10)}`
  const vertexAt = (x: number, y: number): AnnotationNode => {
    const cellX = Math.round(x / 10)
    const cellY = Math.round(y / 10)
    for (let dx = -1; dx <= 1; dx += 1) {
      for (let dy = -1; dy <= 1; dy += 1) {
        const bucket = buckets.get(`${cellX + dx}:${cellY + dy}`)
        if (!bucket) {
          continue
        }
        for (const vertex of bucket) {
          if (Math.hypot(vertex.x - x, vertex.y - y) <= 5) {
            return vertex
          }
        }
      }
    }
    const baseId = `p_${Math.round(x)}_${Math.round(y)}`
    let id = baseId
    let suffix = 1
    while (vertices.some((vertex) => vertex.id === id)) {
      suffix += 1
      id = `${baseId}_${suffix}`
    }
    const vertex: AnnotationNode = { id, x: round(x, 3), y: round(y, 3) }
    vertices.push(vertex)
    const key = bucketKey(vertex.x, vertex.y)
    const bucket = buckets.get(key) ?? []
    bucket.push(vertex)
    buckets.set(key, bucket)
    return vertex
  }

  const splits: RoomPoint[][] = segments.map((segment) => [
    { x: segment.ax, y: segment.ay },
    { x: segment.bx, y: segment.by },
  ])

  for (let i = 0; i < segments.length; i += 1) {
    for (let j = i + 1; j < segments.length; j += 1) {
      for (const point of segmentIntersections(segments[i], segments[j])) {
        splits[i].push(point)
        splits[j].push(point)
      }
    }
  }

  const edgeMap = new Map<string, { a: string; b: string; thickness: number }>()
  for (let index = 0; index < segments.length; index += 1) {
    const segment = segments[index]
    const dx = segment.bx - segment.ax
    const dy = segment.by - segment.ay
    const lengthSquared = dx * dx + dy * dy
    const sorted = splits[index]
      .map((point) => ({
        point,
        t: ((point.x - segment.ax) * dx + (point.y - segment.ay) * dy) / lengthSquared,
      }))
      .filter((item) => item.t >= -1e-6 && item.t <= 1 + 1e-6)
      .sort((first, second) => first.t - second.t)
    const points: RoomPoint[] = []
    for (const item of sorted) {
      const last = points[points.length - 1]
      if (!last || Math.hypot(item.point.x - last.x, item.point.y - last.y) > 1e-3) {
        points.push(item.point)
      }
    }
    for (let i = 0; i + 1 < points.length; i += 1) {
      const from = vertexAt(points[i].x, points[i].y)
      const to = vertexAt(points[i + 1].x, points[i + 1].y)
      if (from.id === to.id) {
        continue
      }
      const key = from.id < to.id ? `${from.id}|${to.id}` : `${to.id}|${from.id}`
      const existing = edgeMap.get(key)
      if (existing) {
        existing.thickness = Math.max(existing.thickness, segment.thickness)
      } else {
        edgeMap.set(key, {
          a: from.id < to.id ? from.id : to.id,
          b: from.id < to.id ? to.id : from.id,
          thickness: segment.thickness,
        })
      }
    }
  }

  const graphWalls: AnnotationWall[] = []
  let wallIndex = 0
  for (const edge of edgeMap.values()) {
    wallIndex += 1
    graphWalls.push({
      id: `planar-${wallIndex}`,
      a: edge.a,
      b: edge.b,
      thicknessMm: edge.thickness,
      heightMm: 2800,
      kind: 'interior',
      isOblique: false,
    })
  }
  return { nodes: vertices, walls: graphWalls }
}

function segmentIntersections(first: RawSegment, second: RawSegment): RoomPoint[] {
  const rx = first.bx - first.ax
  const ry = first.by - first.ay
  const sx = second.bx - second.ax
  const sy = second.by - second.ay
  const qpx = second.ax - first.ax
  const qpy = second.ay - first.ay
  const denom = rx * sy - ry * sx
  const epsilon = 1e-7
  if (Math.abs(denom) > 1e-9) {
    const t = (qpx * sy - qpy * sx) / denom
    const u = (qpx * ry - qpy * rx) / denom
    if (t >= -epsilon && t <= 1 + epsilon && u >= -epsilon && u <= 1 + epsilon) {
      return [{ x: first.ax + t * rx, y: first.ay + t * ry }]
    }
    return []
  }
  // 平行且共线：把落在另一条线段上的端点作为拆分点。
  if (Math.abs(qpx * ry - qpy * rx) > 1e-6 * Math.hypot(rx, ry)) {
    return []
  }
  const points: RoomPoint[] = []
  const addIfOn = (x: number, y: number, a: RawSegment) => {
    const dx = a.bx - a.ax
    const dy = a.by - a.ay
    const len2 = dx * dx + dy * dy
    if (len2 < 1e-9) {
      return
    }
    const t = ((x - a.ax) * dx + (y - a.ay) * dy) / len2
    const px = a.ax + t * dx
    const py = a.ay + t * dy
    if (t >= -epsilon && t <= 1 + epsilon && Math.hypot(px - x, py - y) <= 5) {
      points.push({ x, y })
    }
  }
  addIfOn(second.ax, second.ay, first)
  addIfOn(second.bx, second.by, first)
  addIfOn(first.ax, first.ay, second)
  addIfOn(first.bx, first.by, second)
  return points
}

function walkLeftFace(
  nodeMap: Map<string, AnnotationNode>,
  adjacency: Map<string, AdjacencyEntry[]>,
  visited: Set<string>,
  startWall: AnnotationWall,
  startFrom: AnnotationNode,
  startTo: AnnotationNode,
): { nodes: AnnotationNode[]; walls: AnnotationWall[] } | null {
  const nodes: AnnotationNode[] = []
  const walls: AnnotationWall[] = []
  let from = startFrom
  let to = startTo
  let wall = startWall
  const maxSteps = adjacency.size * 4 + 8

  for (let step = 0; step < maxSteps; step += 1) {
    const key = halfEdgeKey(wall.id, from.id, to.id)
    if (visited.has(key)) {
      return null
    }
    visited.add(key)
    nodes.push(from)
    walls.push(wall)

    const list = adjacency.get(to.id) ?? []
    const index = list.findIndex(
      (entry) => entry.to === from.id && entry.wall.id === wall.id,
    )
    if (index < 0 || !list.length) {
      return null
    }
    // 保持左侧面在行进方向左边：在逆时针排序的邻接表中取前一条边。
    const next = list[(index - 1 + list.length) % list.length]
    const nextTo = nodeMap.get(next.to)
    if (!nextTo) {
      return null
    }
    const nextFrom = to
    from = nextFrom
    to = nextTo
    wall = next.wall

    if (
      from.id === startFrom.id &&
      to.id === startTo.id &&
      wall.id === startWall.id
    ) {
      return { nodes, walls }
    }
  }
  return null
}

function mergeCollinearEdges(edges: FaceEdge[]): FaceEdge[] {
  const list = [...edges]
  let changed = true
  while (changed && list.length > 3) {
    changed = false
    for (let index = 0; index < list.length; index += 1) {
      const previous = list[(index - 1 + list.length) % list.length]
      const current = list[index]
      if (sameDirection(previous.from, previous.to, current.from, current.to)) {
        const merged: FaceEdge = {
          from: previous.from,
          to: current.to,
          thickness: Math.max(previous.thickness, current.thickness),
        }
        if (index === 0) {
          list[list.length - 1] = merged
          list.splice(0, 1)
        } else {
          list[index - 1] = merged
          list.splice(index, 1)
        }
        changed = true
        break
      }
    }
  }
  return list
}

function sameDirection(
  a1: RoomPoint,
  a2: RoomPoint,
  b1: RoomPoint,
  b2: RoomPoint,
): boolean {
  const ax = a2.x - a1.x
  const ay = a2.y - a1.y
  const bx = b2.x - b1.x
  const by = b2.y - b1.y
  const lengthA = Math.hypot(ax, ay)
  const lengthB = Math.hypot(bx, by)
  if (lengthA < 1e-6 || lengthB < 1e-6) {
    return false
  }
  const cross = ax * by - ay * bx
  const dot = ax * bx + ay * by
  const tolerance = Math.sin((2.5 * Math.PI) / 180) * lengthA * lengthB
  return Math.abs(cross) <= tolerance && dot > 0
}

function offsetInward(edges: FaceEdge[]): RoomPoint[] | null {
  const lines = edges.map((edge) => {
    const dx = edge.to.x - edge.from.x
    const dy = edge.to.y - edge.from.y
    const length = Math.hypot(dx, dy)
    if (length < 1e-6) {
      return null
    }
    const half = edge.thickness / 2
    // 面按逆时针方向遍历时，左法线指向房间内部。
    const nx = (-dy / length) * half
    const ny = (dx / length) * half
    return {
      origin: { x: edge.from.x + nx, y: edge.from.y + ny },
      direction: { x: dx, y: dy },
    }
  })
  if (lines.some((line) => !line)) {
    return null
  }
  const valid = lines as { origin: RoomPoint; direction: RoomPoint }[]
  const points: RoomPoint[] = []
  for (let index = 0; index < valid.length; index += 1) {
    const previous = valid[(index - 1 + valid.length) % valid.length]
    const current = valid[index]
    const cross =
      previous.direction.x * current.direction.y -
      previous.direction.y * current.direction.x
    if (Math.abs(cross) < 1e-9) {
      return null
    }
    const diffX = current.origin.x - previous.origin.x
    const diffY = current.origin.y - previous.origin.y
    const t =
      (diffX * current.direction.y - diffY * current.direction.x) / cross
    points.push({
      x: previous.origin.x + previous.direction.x * t,
      y: previous.origin.y + previous.direction.y * t,
    })
  }
  return points
}

function addAdjacency(
  adjacency: Map<string, AdjacencyEntry[]>,
  from: string,
  to: string,
  wall: AnnotationWall,
) {
  const list = adjacency.get(from) ?? []
  list.push({ to, wall })
  adjacency.set(from, list)
}

function halfEdgeKey(wallId: string, fromId: string, toId: string): string {
  return `${wallId}:${fromId}>${toId}`
}

function normalizeThickness(thickness: number | undefined): number {
  return typeof thickness === 'number' && Number.isFinite(thickness) && thickness > 0
    ? thickness
    : 240
}

function dedupePoints(points: RoomPoint[]): RoomPoint[] {
  const result: RoomPoint[] = []
  for (const point of points) {
    const last = result[result.length - 1]
    if (!last || pointDistance(last, point) > 1e-3) {
      result.push({ x: point.x, y: point.y })
    }
  }
  if (
    result.length > 1 &&
    pointDistance(result[0], result[result.length - 1]) <= 1e-3
  ) {
    result.pop()
  }
  return result
}

function cloneRoom(room: AnnotationRoom): AnnotationRoom {
  return {
    ...room,
    points: room.points.map((point) => ({ ...point })),
  }
}

function pointDistance(a: RoomPoint, b: RoomPoint): number {
  return Math.hypot(a.x - b.x, a.y - b.y)
}

function segmentsIntersect(
  a: RoomPoint,
  b: RoomPoint,
  c: RoomPoint,
  d: RoomPoint,
): boolean {
  const o1 = orientation(a, b, c)
  const o2 = orientation(a, b, d)
  const o3 = orientation(c, d, a)
  const o4 = orientation(c, d, b)
  if (o1 * o2 < 0 && o3 * o4 < 0) {
    return true
  }
  return (
    (o1 === 0 && onSegment(a, b, c)) ||
    (o2 === 0 && onSegment(a, b, d)) ||
    (o3 === 0 && onSegment(c, d, a)) ||
    (o4 === 0 && onSegment(c, d, b))
  )
}

function orientation(a: RoomPoint, b: RoomPoint, c: RoomPoint): number {
  const value = (b.x - a.x) * (c.y - a.y) - (b.y - a.y) * (c.x - a.x)
  if (Math.abs(value) < 1e-6) {
    return 0
  }
  return value > 0 ? 1 : -1
}

function onSegment(a: RoomPoint, b: RoomPoint, p: RoomPoint): boolean {
  return (
    p.x >= Math.min(a.x, b.x) - 1e-6 &&
    p.x <= Math.max(a.x, b.x) + 1e-6 &&
    p.y >= Math.min(a.y, b.y) - 1e-6 &&
    p.y <= Math.max(a.y, b.y) + 1e-6
  )
}

function signedArea(points: RoomPoint[]): number {
  return polygonSignedArea(points)
}

function round(value: number, digits: number): number {
  const factor = 10 ** digits
  return Math.round(value * factor) / factor
}
