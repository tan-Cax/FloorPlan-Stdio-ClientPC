import { describe, expect, it } from 'vitest'
import type {
  AnnotationNode,
  AnnotationRoom,
  AnnotationWall,
} from '../api/projects'
import {
  buildManualRoom,
  detectQuadRooms,
  isSimplePolygon,
  pointInPolygon,
  polygonAreaM2,
  polygonCentroid,
  polygonPerimeterMm,
  roomAtPoint,
  syncAutoRooms,
} from './rooms'

function node(id: string, x: number, y: number): AnnotationNode {
  return { id, x, y }
}

function wall(id: string, a: string, b: string, thicknessMm = 200): AnnotationWall {
  return {
    id,
    a,
    b,
    thicknessMm,
    heightMm: 2800,
    kind: 'exterior',
    isOblique: false,
  }
}

function rectangleNodes(prefix: string, x0: number, y0: number, x1: number, y1: number) {
  return [
    node(`${prefix}1`, x0, y0),
    node(`${prefix}2`, x1, y0),
    node(`${prefix}3`, x1, y1),
    node(`${prefix}4`, x0, y1),
  ]
}

function rectangleWalls(prefix: string, nodes: AnnotationNode[], thicknessMm = 200) {
  return [
    wall(`${prefix}w1`, nodes[0].id, nodes[1].id, thicknessMm),
    wall(`${prefix}w2`, nodes[1].id, nodes[2].id, thicknessMm),
    wall(`${prefix}w3`, nodes[2].id, nodes[3].id, thicknessMm),
    wall(`${prefix}w4`, nodes[3].id, nodes[0].id, thicknessMm),
  ]
}

describe('detectQuadRooms', () => {
  it('detects a rectangle as one room using annotation wall centerlines', () => {
    const nodes = rectangleNodes('n', 0, 0, 4000, 3000)
    const walls = rectangleWalls('w', nodes)

    const rooms = detectQuadRooms(nodes, walls)

    expect(rooms).toHaveLength(1)
    expect(rooms[0].source).toBe('auto')
    expect(rooms[0].points).toHaveLength(4)
    // 使用标注墙中心线坐标：4.0m × 3.0m = 12.0 ㎡
    expect(rooms[0].areaM2).toBe(12)
    expect(rooms[0].perimeterMm).toBe(14000)
    expect(rooms[0].points).toEqual(
      expect.arrayContaining([
        expect.objectContaining({ x: 0, y: 0 }),
        expect.objectContaining({ x: 4000, y: 0 }),
        expect.objectContaining({ x: 4000, y: 3000 }),
        expect.objectContaining({ x: 0, y: 3000 }),
      ]),
    )
  })

  it('detects two adjacent rooms sharing a wall', () => {
    const nodes = [
      node('n1', 0, 0),
      node('n2', 4000, 0),
      node('n3', 8000, 0),
      node('n4', 8000, 3000),
      node('n5', 4000, 3000),
      node('n6', 0, 3000),
    ]
    const walls = [
      wall('w1', 'n1', 'n2'),
      wall('w2', 'n2', 'n3'),
      wall('w3', 'n3', 'n4'),
      wall('w4', 'n4', 'n5'),
      wall('w5', 'n5', 'n6'),
      wall('w6', 'n6', 'n1'),
      wall('w7', 'n2', 'n5'),
    ]

    const rooms = detectQuadRooms(nodes, walls)

    expect(rooms).toHaveLength(2)
    expect(rooms.map((room) => room.areaM2).sort()).toEqual([12, 12])
  })

  it('merges collinear intermediate nodes on a side', () => {
    const nodes = [
      node('n1', 0, 0),
      node('n2', 2000, 0),
      node('n3', 4000, 0),
      node('n4', 4000, 3000),
      node('n5', 0, 3000),
    ]
    const walls = [
      wall('w1', 'n1', 'n2'),
      wall('w2', 'n2', 'n3'),
      wall('w3', 'n3', 'n4'),
      wall('w4', 'n4', 'n5'),
      wall('w5', 'n5', 'n1'),
    ]

    const rooms = detectQuadRooms(nodes, walls)

    expect(rooms).toHaveLength(1)
    expect(rooms[0].areaM2).toBeCloseTo(12, 1)
  })

  it('closes a small endpoint gap within the annotation snap tolerance', () => {
    const nodes = [
      node('n1', 0, 0),
      node('n2', 4000, 0),
      node('n3', 4000, 3000),
      node('n4', 0, 3000),
      node('n5', 100, 0),
    ]
    // 上墙从 x=100 开始，与左侧竖墙端点 (0,0) 差 100mm，应自动连接。
    const walls = [
      wall('w1', 'n4', 'n1'),
      wall('w2', 'n5', 'n2'),
      wall('w3', 'n2', 'n3'),
      wall('w4', 'n3', 'n4'),
    ]

    const rooms = detectQuadRooms(nodes, walls)

    expect(rooms).toHaveLength(1)
    expect(rooms[0].areaM2).toBeCloseTo(12, 1)
  })

  it('does not auto-detect L-shaped rooms, leaving them for manual marking', () => {
    const nodes = [
      node('n1', 0, 0),
      node('n2', 4000, 0),
      node('n3', 4000, 2000),
      node('n4', 2000, 2000),
      node('n5', 2000, 4000),
      node('n6', 0, 4000),
    ]
    const walls = [
      wall('w1', 'n1', 'n2'),
      wall('w2', 'n2', 'n3'),
      wall('w3', 'n3', 'n4'),
      wall('w4', 'n4', 'n5'),
      wall('w5', 'n5', 'n6'),
      wall('w6', 'n6', 'n1'),
    ]

    expect(detectQuadRooms(nodes, walls)).toEqual([])
  })

  it('ignores rooms smaller than 2 square metres', () => {
    const nodes = rectangleNodes('n', 0, 0, 1200, 1000)
    const walls = rectangleWalls('w', nodes, 100)

    expect(detectQuadRooms(nodes, walls)).toEqual([])
  })

  it('ignores open wall chains', () => {
    const nodes = rectangleNodes('n', 0, 0, 4000, 3000)
    const walls = rectangleWalls('w', nodes).slice(0, 3)

    expect(detectQuadRooms(nodes, walls)).toEqual([])
  })
})

describe('syncAutoRooms', () => {
  it('keeps renamed auto rooms and manual rooms while adding new auto rooms', () => {
    const nodes = rectangleNodes('n', 0, 0, 4000, 3000)
    const walls = rectangleWalls('w', nodes)
    const detected = detectQuadRooms(nodes, walls)
    const existing: AnnotationRoom[] = [
      {
        ...detected[0],
        name: '客厅',
      },
      {
        id: 'manual-1',
        name: '房间1',
        source: 'manual',
        points: [
          { x: 5000, y: 0 },
          { x: 7000, y: 0 },
          { x: 7000, y: 2000 },
          { x: 5000, y: 2000 },
        ],
        areaM2: 4,
        perimeterMm: 8000,
      },
    ]

    const synced = syncAutoRooms(existing, nodes, walls)

    expect(synced.find((room) => room.source === 'auto')?.name).toBe('客厅')
    expect(synced.find((room) => room.id === 'manual-1')?.name).toBe('房间1')
  })

  it('assigns a non-duplicate default name to a new room', () => {
    const nodes = rectangleNodes('n', 0, 0, 4000, 3000)
    const walls = rectangleWalls('w', nodes)
    const existing: AnnotationRoom[] = [
      {
        id: 'manual-1',
        name: '房间1',
        source: 'manual',
        points: [
          { x: 5000, y: 0 },
          { x: 7000, y: 0 },
          { x: 7000, y: 2000 },
          { x: 5000, y: 2000 },
        ],
        areaM2: 4,
        perimeterMm: 8000,
      },
    ]

    const synced = syncAutoRooms(existing, nodes, walls)
    const auto = synced.find((room) => room.source === 'auto')

    expect(auto?.name).toBe('房间2')
  })
})

describe('manual room helpers', () => {
  it('computes area, perimeter, centroid and point containment for an L shape', () => {
    const points = [
      { x: 0, y: 0 },
      { x: 4000, y: 0 },
      { x: 4000, y: 2000 },
      { x: 2000, y: 2000 },
      { x: 2000, y: 3000 },
      { x: 0, y: 3000 },
    ]

    expect(polygonAreaM2(points)).toBeCloseTo(10, 3)
    expect(polygonPerimeterMm(points)).toBe(14000)
    expect(isSimplePolygon(points)).toBe(true)
    expect(pointInPolygon({ x: 1000, y: 1000 }, points)).toBe(true)
    expect(pointInPolygon({ x: 3000, y: 2500 }, points)).toBe(false)
    expect(polygonCentroid(points).x).toBeGreaterThan(0)
    expect(polygonCentroid(points).y).toBeGreaterThan(0)
  })

  it('rejects self-intersecting polygons', () => {
    const bowTie = [
      { x: 0, y: 0 },
      { x: 2000, y: 2000 },
      { x: 2000, y: 0 },
      { x: 0, y: 2000 },
    ]
    expect(isSimplePolygon(bowTie)).toBe(false)
  })

  it('builds manual rooms with unique ids and names', () => {
    const points = [
      { x: 4000, y: 0 },
      { x: 7000, y: 0 },
      { x: 7000, y: 2000 },
      { x: 4000, y: 2000 },
    ]
    const existing: AnnotationRoom[] = [
      {
        id: 'manual-1',
        name: '房间1',
        source: 'manual',
        points: [
          { x: 0, y: 0 },
          { x: 3000, y: 0 },
          { x: 3000, y: 2000 },
          { x: 0, y: 2000 },
        ],
        areaM2: 6,
        perimeterMm: 10000,
      },
    ]

    const room = buildManualRoom(points, existing)

    expect(room.id).toBe('manual-2')
    expect(room.name).toBe('房间2')
    expect(room.areaM2).toBe(6)
    const rooms = [...existing, room]
    expect(roomAtPoint(rooms, { x: 100, y: 100 })?.id).toBe('manual-1')
    expect(roomAtPoint(rooms, { x: 4500, y: 500 })?.id).toBe('manual-2')
  })
})
