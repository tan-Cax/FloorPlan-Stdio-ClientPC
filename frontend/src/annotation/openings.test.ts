import { describe, expect, it } from 'vitest'
import {
  DOOR_TYPES,
  WINDOW_TYPES,
  findOpeningPreset,
  openingSubtypeLabel,
  resolveOpeningOffset,
  snapOpeningWidth,
} from './openings'

describe('opening type library', () => {
  it('provides door and window presets with default dimensions', () => {
    expect(DOOR_TYPES.map((item) => item.subtype)).toEqual([
      'entry',
      'bedroom',
      'bathroom',
      'kitchen',
      'sliding',
    ])
    expect(WINDOW_TYPES.map((item) => item.subtype)).toEqual(['normal', 'floor', 'high', 'bay'])
    expect(findOpeningPreset('door', 'entry')?.widthMm).toBe(1000)
    expect(findOpeningPreset('window', 'floor')?.sillMm).toBe(0)
    expect(findOpeningPreset('window', 'high')?.sillMm).toBe(1800)
    expect(openingSubtypeLabel('door', 'bathroom')).toBe('卫生间门')
  })

  it('snaps opening widths to door 50mm and window 300mm modulus', () => {
    expect(snapOpeningWidth('door', 873)).toBe(850)
    expect(snapOpeningWidth('door', 100)).toBe(600)
    expect(snapOpeningWidth('window', 1400)).toBe(1500)
    expect(snapOpeningWidth('window', 200)).toBe(300)
  })

  it('auto shifts opening when jamb is smaller than 100mm', () => {
    const shiftedLeft = resolveOpeningOffset(20, 900, 5000)
    expect(shiftedLeft.ok).toBe(true)
    expect(shiftedLeft.offsetMm).toBe(100)
    expect(shiftedLeft.adjusted).toBe(true)

    const shiftedRight = resolveOpeningOffset(4500, 900, 5000)
    expect(shiftedRight.ok).toBe(true)
    expect(shiftedRight.offsetMm).toBe(4000)
    expect(shiftedRight.adjusted).toBe(true)

    const exact = resolveOpeningOffset(1000, 900, 5000)
    expect(exact.adjusted).toBe(false)
    expect(exact.offsetMm).toBe(1000)
  })

  it('rejects walls too short for the opening and jambs', () => {
    const result = resolveOpeningOffset(100, 900, 1000)
    expect(result.ok).toBe(false)
    expect(result.message).toContain('100mm')
  })
})
