import { describe, expect, it } from 'vitest'
import {
  DEFAULT_CORRECTION_OPTIONS,
  correctAnnotation,
  stripMeta,
} from './correction'
import type {
  AnnotationData,
  AnnotationNode,
  AnnotationOpening,
  AnnotationWall,
} from '../api/projects'

describe('stripMeta', () => {
  it('returns deep copies without meta fields', () => {
    const input: AnnotationData = {
      nodes: [node('n1', 0, 0)],
      walls: [wall('w1', 'n1', 'n2')],
      openings: [door('o1', 'w1')],
      meta: {
        raw: {
          nodes: [node('raw', 1, 2)],
          walls: [],
          openings: [],
        },
      },
    }

    const stripped = stripMeta(input)

    expect(stripped.meta).toBeUndefined()
    expect(stripped.nodes).not.toBe(input.nodes)
    expect(stripped.nodes[0]).not.toBe(input.nodes[0])
    expect(stripped.nodes[0]).toEqual(input.nodes[0])
    expect(stripped.walls[0]).not.toBe(input.walls[0])
    expect(stripped.openings[0]).not.toBe(input.openings[0])
  })
})

describe('correctAnnotation', () => {
  it('returns an empty report for empty annotation data', () => {
    const input: AnnotationData = { nodes: [], walls: [], openings: [] }

    const result = correctAnnotation(input)

    expect(result.annotation.nodes).toEqual([])
    expect(result.annotation.walls).toEqual([])
    expect(result.annotation.openings).toEqual([])
    expect(result.report.applied).toBe(0)
    expect(result.report.roomsDetected).toBe(0)
    expect(result.report.issues).toEqual([])
    expect(result.report.options).toEqual(DEFAULT_CORRECTION_OPTIONS)
    expect(result.annotation.meta?.raw).toEqual(input)
    expect(result.annotation.meta?.correction).toBe(result.report)
    expect(Number.isNaN(Date.parse(result.report.appliedAt))).toBe(false)
  })

  it('welds nodes within the tolerance and remaps walls to the surviving node', () => {
    const input: AnnotationData = {
      nodes: [node('n1', 0, 0), node('n2', 20, 0), node('n3', 1000, 0)],
      walls: [wall('w1', 'n2', 'n3')],
      openings: [],
    }

    const result = correctAnnotation(input)

    expect(result.annotation.nodes.map((item) => item.id)).toEqual(['n1', 'n3'])
    expect(result.annotation.walls).toHaveLength(1)
    expect(result.annotation.walls[0].a).toBe('n1')
    expect(result.annotation.walls[0].b).toBe('n3')
    expect(result.report.issues.map((issue) => issue.code)).toContain('S1')
    expect(result.report.applied).toBeGreaterThanOrEqual(1)
  })

  it('snaps nearly horizontal walls to horizontal', () => {
    const input: AnnotationData = {
      nodes: [node('n1', 0, 0), node('n2', 1000, 50)],
      walls: [wall('w1', 'n1', 'n2')],
      openings: [],
    }

    const result = correctAnnotation(input)
    const nodes = byId(result.annotation.nodes)

    expect(nodes.get('n1')?.y).toBe(25)
    expect(nodes.get('n2')?.y).toBe(25)
    expect(result.report.issues.map((issue) => issue.code)).toContain('S3')
  })

  it('snaps nearly vertical walls to vertical', () => {
    const input: AnnotationData = {
      nodes: [node('n1', 0, 0), node('n2', 50, 1000)],
      walls: [wall('w1', 'n1', 'n2')],
      openings: [],
    }

    const result = correctAnnotation(input)
    const nodes = byId(result.annotation.nodes)

    expect(nodes.get('n1')?.x).toBe(25)
    expect(nodes.get('n2')?.x).toBe(25)
    expect(result.report.issues.map((issue) => issue.code)).toContain('S3')
  })

  it('removes walls whose endpoint node does not exist', () => {
    const input: AnnotationData = {
      nodes: [node('n1', 0, 0)],
      walls: [wall('w1', 'n1', 'missing')],
      openings: [],
    }

    const result = correctAnnotation(input)

    expect(result.annotation.walls).toEqual([])
    expect(result.annotation.nodes).toEqual([])
    expect(result.report.issues.map((issue) => issue.code)).not.toContain('S3')
  })

  it('merges two collinear walls that meet at a degree-two node', () => {
    const input: AnnotationData = {
      nodes: [node('n1', 0, 0), node('n2', 500, 0), node('n3', 1000, 0)],
      walls: [wall('w1', 'n1', 'n2'), wall('w2', 'n2', 'n3')],
      openings: [],
    }

    const result = correctAnnotation(input)

    expect(result.annotation.nodes.map((item) => item.id)).toEqual(['n1', 'n3'])
    expect(result.annotation.walls).toHaveLength(1)
    expect(result.annotation.walls[0].a).toBe('n1')
    expect(result.annotation.walls[0].b).toBe('n3')
    expect(result.report.issues.map((issue) => issue.code)).toContain('S4')
  })

  it('closes a gap between an open wall end and a nearby connected node', () => {
    const input: AnnotationData = {
      nodes: [
        node('n1', 0, 0),
        node('n2', 500, 0),
        node('n3', 540, 0),
        node('n4', 540, 500),
      ],
      walls: [wall('w1', 'n1', 'n2'), wall('w2', 'n3', 'n4')],
      openings: [],
    }

    const result = correctAnnotation(input)

    expect(result.annotation.walls).toHaveLength(3)
    expect(
      result.annotation.walls.some(
        (item) =>
          (item.a === 'n2' && item.b === 'n3') ||
          (item.a === 'n3' && item.b === 'n2'),
      ),
    ).toBe(true)
    expect(result.report.issues.map((issue) => issue.code)).toContain('V01')
  })

  it('marks non-axis walls as oblique', () => {
    const input: AnnotationData = {
      nodes: [node('n1', 0, 0), node('n2', 1000, 500)],
      walls: [wall('w1', 'n1', 'n2')],
      openings: [],
    }

    const result = correctAnnotation(input)

    expect(result.annotation.walls).toHaveLength(1)
    expect(result.annotation.walls[0].isOblique).toBe(true)
    expect(result.report.issues.map((issue) => issue.code)).toContain('V04')
  })

  it('snaps unlocked door width to the door modulus and clamps its offset', () => {
    const input: AnnotationData = {
      nodes: [node('n1', 0, 0), node('n2', 3000, 0)],
      walls: [wall('w1', 'n1', 'n2')],
      openings: [
        door('o1', 'w1', { offsetMm: 50, widthMm: 930, heightMm: 2100 }),
      ],
    }

    const result = correctAnnotation(input)
    const opening = result.annotation.openings[0]

    expect(opening.widthMm).toBe(950)
    expect(opening.offsetMm).toBe(100)
    expect(opening.heightMm).toBe(2100)
    expect(opening.sillMm).toBe(0)
    expect(result.report.issues.map((issue) => issue.code)).toEqual(
      expect.arrayContaining(['V05', 'V09']),
    )
  })

  it('snaps unlocked window width to the window modulus', () => {
    const input: AnnotationData = {
      nodes: [node('n1', 0, 0), node('n2', 3000, 0)],
      walls: [wall('w1', 'n1', 'n2')],
      openings: [
        window('o1', 'w1', { widthMm: 1000, heightMm: 1500, sillMm: 900 }),
      ],
    }

    const result = correctAnnotation(input)
    const opening = result.annotation.openings[0]

    expect(opening.widthMm).toBe(900)
    expect(opening.heightMm).toBe(1500)
    expect(opening.sillMm).toBe(900)
  })

  it('keeps a locked door width instead of snapping it to the modulus', () => {
    const input: AnnotationData = {
      nodes: [node('n1', 0, 0), node('n2', 3000, 0)],
      walls: [wall('w1', 'n1', 'n2')],
      openings: [
        door('o1', 'w1', { widthMm: 1000, sizeLocked: true }),
      ],
    }

    const result = correctAnnotation(input)

    expect(result.annotation.openings[0].widthMm).toBe(1000)
    expect(result.report.issues.map((issue) => issue.code)).not.toContain('V09')
  })

  it('limits a door height to the wall height', () => {
    const input: AnnotationData = {
      nodes: [node('n1', 0, 0), node('n2', 3000, 0)],
      walls: [wall('w1', 'n1', 'n2', { heightMm: 2800 })],
      openings: [door('o1', 'w1', { heightMm: 3000 })],
    }

    const result = correctAnnotation(input)

    expect(result.annotation.openings[0].heightMm).toBe(2800)
    expect(result.report.issues.map((issue) => issue.code)).toContain('V10')
  })

  it('deletes a door when the wall is too short for the minimum door and jambs', () => {
    const input: AnnotationData = {
      nodes: [node('n1', 0, 0), node('n2', 500, 0)],
      walls: [wall('w1', 'n1', 'n2')],
      openings: [door('o1', 'w1')],
    }

    const result = correctAnnotation(input)

    expect(result.annotation.openings).toEqual([])
    expect(result.report.issues.map((issue) => issue.code)).toContain('V06')
  })

  it('deletes a window when the wall is too low for the minimum window height', () => {
    const input: AnnotationData = {
      nodes: [node('n1', 0, 0), node('n2', 3000, 0)],
      walls: [wall('w1', 'n1', 'n2', { heightMm: 200 })],
      openings: [window('o1', 'w1', { heightMm: 150, sillMm: 0 })],
    }

    const result = correctAnnotation(input)

    expect(result.annotation.openings).toEqual([])
    expect(result.report.issues.map((issue) => issue.code)).toContain('V10')
  })

  it('deletes a second opening that overlaps the first one on the same wall', () => {
    const input: AnnotationData = {
      nodes: [node('n1', 0, 0), node('n2', 3000, 0)],
      walls: [wall('w1', 'n1', 'n2')],
      openings: [
        door('o1', 'w1', { offsetMm: 100, widthMm: 900 }),
        door('o2', 'w1', { offsetMm: 500, widthMm: 900 }),
      ],
    }

    const result = correctAnnotation(input)

    expect(result.annotation.openings.map((item) => item.id)).toEqual(['o1'])
    expect(result.report.issues.map((issue) => issue.code)).toContain('V08')
  })

  it('detects a closed room smaller than two square metres', () => {
    const result = correctAnnotation(rectangle(1000, 1000))

    expect(result.report.roomsDetected).toBeGreaterThanOrEqual(1)
    expect(result.report.issues.map((issue) => issue.code)).toContain('V11')
  })

  it('does not report a large closed room as too small', () => {
    const result = correctAnnotation(rectangle(5000, 5000))

    expect(result.report.roomsDetected).toBeGreaterThanOrEqual(1)
    expect(result.report.issues.map((issue) => issue.code)).not.toContain('V11')
  })

  it('reports a reference-area deviation when a reference area is provided', () => {
    const result = correctAnnotation(rectangle(5000, 5000), {
      referenceAreaM2: 100,
    })

    expect(result.report.issues.map((issue) => issue.code)).toContain('V12')
  })

  it('warns when a reference area is provided but no room can be detected', () => {
    const input: AnnotationData = {
      nodes: [node('n1', 0, 0), node('n2', 1000, 0)],
      walls: [wall('w1', 'n1', 'n2')],
      openings: [],
    }

    const result = correctAnnotation(input, { referenceAreaM2: 10 })

    const issue = result.report.issues.find((item) => item.code === 'V12')
    expect(issue?.message).toContain('没有识别到闭合房间')
  })

  it('merges custom options with defaults and preserves the raw snapshot', () => {
    const input = rectangle(3000, 3000)

    const result = correctAnnotation(input, { weldMm: 50, minWallMm: 20 })

    expect(result.report.options.weldMm).toBe(50)
    expect(result.report.options.minWallMm).toBe(20)
    expect(result.report.options.clusterMm).toBe(DEFAULT_CORRECTION_OPTIONS.clusterMm)
    expect(result.annotation.meta?.raw).toEqual(input)
  })

  it('does not mutate the input annotation', () => {
    const input: AnnotationData = {
      nodes: [node('n1', 0, 0), node('n2', 1000, 50)],
      walls: [wall('w1', 'n1', 'n2')],
      openings: [door('o1', 'w1')],
    }
    const snapshot = JSON.parse(JSON.stringify(input))

    correctAnnotation(input)

    expect(input).toEqual(snapshot)
  })
})

function node(id: string, x: number, y: number): AnnotationNode {
  return { id, x, y }
}

function wall(
  id: string,
  a: string,
  b: string,
  overrides: Partial<AnnotationWall> = {},
): AnnotationWall {
  return {
    id,
    a,
    b,
    thicknessMm: 240,
    heightMm: 2800,
    kind: 'interior',
    isOblique: false,
    ...overrides,
  }
}

function door(
  id: string,
  wallId: string,
  overrides: Partial<AnnotationOpening> = {},
): AnnotationOpening {
  return {
    id,
    wallId,
    kind: 'door',
    offsetMm: 100,
    widthMm: 900,
    heightMm: 2100,
    sillMm: 0,
    ...overrides,
  }
}

function window(
  id: string,
  wallId: string,
  overrides: Partial<AnnotationOpening> = {},
): AnnotationOpening {
  return {
    id,
    wallId,
    kind: 'window',
    offsetMm: 100,
    widthMm: 900,
    heightMm: 1500,
    sillMm: 900,
    ...overrides,
  }
}

function rectangle(width: number, height: number): AnnotationData {
  return {
    nodes: [
      node('n1', 0, 0),
      node('n2', width, 0),
      node('n3', width, height),
      node('n4', 0, height),
    ],
    walls: [
      wall('w1', 'n1', 'n2'),
      wall('w2', 'n2', 'n3'),
      wall('w3', 'n3', 'n4'),
      wall('w4', 'n4', 'n1'),
    ],
    openings: [],
  }
}

function byId(nodes: AnnotationNode[]): Map<string, AnnotationNode> {
  return new Map(nodes.map((item) => [item.id, item]))
}
