import test from 'node:test';
import assert from 'node:assert/strict';

import { validateScene } from './validate-scene.mjs';

const annotation = {
  nodes: [
    { id: 'n1', x: 0, y: 0 },
    { id: 'n2', x: 4000, y: 0 },
    { id: 'n3', x: 4000, y: 3000 },
    { id: 'n4', x: 0, y: 3000 },
  ],
  walls: [
    { id: 'w1', a: 'n1', b: 'n2', thicknessMm: 240 },
    { id: 'w2', a: 'n2', b: 'n3', thicknessMm: 240 },
    { id: 'w3', a: 'n3', b: 'n4', thicknessMm: 240 },
    { id: 'w4', a: 'n4', b: 'n1', thicknessMm: 240 },
  ],
  openings: [],
};

function sceneWithWalls() {
  return {
    nodes: {
      wall_1: { id: 'wall_1', type: 'wall', name: 'w1', start: [0, 0], end: [4, 0], thickness: 0.24 },
      wall_2: { id: 'wall_2', type: 'wall', name: 'w2', start: [4, 0], end: [4, 3], thickness: 0.24 },
      wall_3: { id: 'wall_3', type: 'wall', name: 'w3', start: [4, 3], end: [0, 3], thickness: 0.24 },
      wall_4: { id: 'wall_4', type: 'wall', name: 'w4', start: [0, 3], end: [0, 0], thickness: 0.24 },
      zone_1: { id: 'zone_1', type: 'zone', parentId: 'level_1' },
      slab_1: { id: 'slab_1', type: 'slab', parentId: 'level_1' },
    },
  };
}

test('accepts a scene whose walls match the annotation', () => {
  const result = validateScene(annotation, sceneWithWalls());
  assert.equal(result.ok, true);
  assert.equal(result.metrics.rooms, 1);
  assert.equal(result.metrics.pascalWalls, 4);
});

test('rejects a scene with shifted walls', () => {
  const scene = sceneWithWalls();
  for (const wall of Object.values(scene.nodes)) {
    if (wall.type !== 'wall') continue;
    wall.start = [wall.start[0] + 1, wall.start[1]];
    wall.end = [wall.end[0] + 1, wall.end[1]];
  }
  const result = validateScene(annotation, scene);
  assert.equal(result.ok, false);
  assert.ok(result.errors.some((error) => error.includes('偏离')));
});

test('rejects a scene with no closed rooms', () => {
  const scene = sceneWithWalls();
  delete scene.nodes.zone_1;
  const result = validateScene(annotation, scene);
  assert.equal(result.ok, false);
  assert.ok(result.errors.some((error) => error.includes('闭合房间')));
});

test('requires hand-annotated rooms to be present in the Pascal scene', () => {
  const withRoom = {
    ...annotation,
    rooms: [
      {
        id: 'manual-1',
        name: '客厅',
        source: 'manual',
        points: [
          { x: 0, y: 0 },
          { x: 4000, y: 0 },
          { x: 4000, y: 1500 },
          { x: 2000, y: 1500 },
          { x: 2000, y: 3000 },
          { x: 0, y: 3000 },
        ],
      },
    ],
  };
  const missing = validateScene(withRoom, sceneWithWalls());
  assert.equal(missing.ok, false);
  assert.ok(missing.errors.some((error) => error.includes('客厅')));

  const scene = sceneWithWalls();
  scene.nodes.zone_manual = {
    id: 'zone_manual',
    type: 'zone',
    parentId: 'level_1',
    polygon: [
      [0, 0],
      [4, 0],
      [4, 1.5],
      [2, 1.5],
      [2, 3],
      [0, 3],
    ],
    metadata: { annotationRoomId: 'manual-1' },
  };
  const synced = validateScene(withRoom, scene);
  assert.equal(synced.ok, true);
  assert.equal(synced.metrics.rooms, 2);
});
