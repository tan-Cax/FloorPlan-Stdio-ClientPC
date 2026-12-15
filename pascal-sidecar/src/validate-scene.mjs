const DEFAULT_TOLERANCE_M = 0.08;
const ENDPOINT_TOLERANCE_M = 0.15;
const THICKNESS_TOLERANCE_M = 0.03;
const MIN_WALL_LENGTH_M = 0.03;

function pointDistance(a, b) {
  return Math.hypot(b[0] - a[0], b[1] - a[1]);
}

function pointToSegmentDistance(point, start, end) {
  const dx = end[0] - start[0];
  const dy = end[1] - start[1];
  const lengthSquared = dx * dx + dy * dy;
  if (lengthSquared < 1e-12) {
    return pointDistance(point, start);
  }
  const t = Math.max(
    0,
    Math.min(1, ((point[0] - start[0]) * dx + (point[1] - start[1]) * dy) / lengthSquared),
  );
  return Math.hypot(
    point[0] - (start[0] + dx * t),
    point[1] - (start[1] + dy * t),
  );
}

function nearestSegment(point, segments) {
  let best = null;
  for (const segment of segments) {
    const distance = pointToSegmentDistance(point, segment.start, segment.end);
    if (!best || distance < best.distance) {
      best = { segment, distance };
    }
  }
  return best;
}

function minDistance(point, segments) {
  return nearestSegment(point, segments)?.distance ?? Number.POSITIVE_INFINITY;
}

function lerp(start, end, t) {
  return [
    start[0] + (end[0] - start[0]) * t,
    start[1] + (end[1] - start[1]) * t,
  ];
}

function polygonArea(points) {
  let sum = 0;
  for (let index = 0; index < points.length; index += 1) {
    const [x1, y1] = points[index];
    const [x2, y2] = points[(index + 1) % points.length];
    sum += x1 * y2 - x2 * y1;
  }
  return sum / 2;
}

function dedupe(messages) {
  return [...new Set(messages)].slice(0, 20);
}

export function validateScene(annotation, scene, options = {}) {
  const tolerance = options.toleranceM ?? DEFAULT_TOLERANCE_M;
  const errors = [];
  const warnings = [];

  const nodes = Array.isArray(annotation?.nodes) ? annotation.nodes : [];
  const annotationWalls = Array.isArray(annotation?.walls) ? annotation.walls : [];
  const annotationOpenings = Array.isArray(annotation?.openings)
    ? annotation.openings
    : [];
  const nodeById = new Map(nodes.map((node) => [node.id, node]));

  const annotationSegments = [];
  for (const wall of annotationWalls) {
    const a = nodeById.get(wall.a);
    const b = nodeById.get(wall.b);
    if (!a || !b) {
      errors.push(`标注墙 ${wall.id} 引用了不存在的节点`);
      continue;
    }
    annotationSegments.push({
      id: wall.id,
      start: [a.x / 1000, a.y / 1000],
      end: [b.x / 1000, b.y / 1000],
      thickness: Number(wall.thicknessMm ?? 0) / 1000,
    });
  }

  const sceneNodes = Object.values(scene?.nodes ?? {});
  const sceneWalls = sceneNodes.filter(
    (node) =>
      node.type === 'wall' &&
      Array.isArray(node.start) &&
      Array.isArray(node.end),
  );
  const sceneSegments = sceneWalls.map((wall) => ({
    id: wall.id,
    name: wall.name,
    start: wall.start,
    end: wall.end,
    thickness: Number(wall.thickness ?? 0),
  }));

  if (annotationSegments.length === 0) {
    errors.push('标注中没有墙体');
  }
  if (sceneSegments.length === 0) {
    errors.push('Pascal 场景中没有墙体');
  }

  let maxAnnotationDeviationM = 0;
  let maxSceneDeviationM = 0;

  if (annotationSegments.length > 0 && sceneSegments.length > 0) {
    const allowedDeviation = (t) =>
      t === 0 || t === 1 ? ENDPOINT_TOLERANCE_M : tolerance;

    for (const annotationWall of annotationSegments) {
      for (const t of [0, 0.25, 0.5, 0.75, 1]) {
        const point = lerp(annotationWall.start, annotationWall.end, t);
        const distance = minDistance(point, sceneSegments);
        maxAnnotationDeviationM = Math.max(maxAnnotationDeviationM, distance);
        if (distance > allowedDeviation(t)) {
          errors.push(
            `标注墙 ${annotationWall.id} 的 ${Math.round(t * 100)}% 位置在 Pascal 中偏离 ${Math.round(distance * 1000)} mm`,
          );
          break;
        }
      }
    }

    for (const sceneWall of sceneSegments) {
      for (const t of [0, 0.25, 0.5, 0.75, 1]) {
        const point = lerp(sceneWall.start, sceneWall.end, t);
        const distance = minDistance(point, annotationSegments);
        maxSceneDeviationM = Math.max(maxSceneDeviationM, distance);
        if (distance > allowedDeviation(t)) {
          errors.push(
            `Pascal 墙 ${sceneWall.name ?? sceneWall.id} 的 ${Math.round(t * 100)}% 位置与标注偏离 ${Math.round(distance * 1000)} mm`,
          );
          break;
        }
      }
    }

    for (const sceneWall of sceneSegments) {
      if (pointDistance(sceneWall.start, sceneWall.end) < MIN_WALL_LENGTH_M) {
        errors.push(`Pascal 墙 ${sceneWall.name ?? sceneWall.id} 长度过短`);
      }
      const nearest = nearestSegment(
        lerp(sceneWall.start, sceneWall.end, 0.5),
        annotationSegments,
      );
      if (
        nearest &&
        nearest.distance <= tolerance &&
        Math.abs(sceneWall.thickness - nearest.segment.thickness) >
          THICKNESS_TOLERANCE_M
      ) {
        warnings.push(
          `Pascal 墙 ${sceneWall.name ?? sceneWall.id} 厚度与标注不一致`,
        );
      }
    }
  }

  const expectedDoors = annotationOpenings.filter(
    (opening) => opening.kind === 'door',
  ).length;
  const expectedWindows = annotationOpenings.filter(
    (opening) => opening.kind === 'window',
  ).length;
  const sceneDoors = sceneNodes.filter((node) => node.type === 'door');
  const sceneWindows = sceneNodes.filter((node) => node.type === 'window');

  if (expectedDoors !== sceneDoors.length) {
    errors.push(
      `门数量不一致：标注 ${expectedDoors}，Pascal ${sceneDoors.length}`,
    );
  }
  if (expectedWindows !== sceneWindows.length) {
    errors.push(
      `窗数量不一致：标注 ${expectedWindows}，Pascal ${sceneWindows.length}`,
    );
  }

  const sceneWallIds = new Set(sceneWalls.map((wall) => wall.id));
  for (const opening of [...sceneDoors, ...sceneWindows]) {
    const hostWall = opening.wallId ?? opening.parentId;
    if (!hostWall || !sceneWallIds.has(hostWall)) {
      warnings.push(
        `${opening.name ?? opening.id} 没有正确挂到墙体上`,
      );
    }
  }

  const zones = sceneNodes.filter((node) => node.type === 'zone');
  if (zones.length === 0) {
    errors.push('Pascal 没有识别出闭合房间，墙体可能仍未闭合');
  }

  const annotationRooms = (Array.isArray(annotation?.rooms) ? annotation.rooms : [])
    .map((room) => ({
      id: String(room?.id ?? ''),
      name:
        typeof room?.name === 'string' && room.name.trim()
          ? room.name.trim()
          : '未命名房间',
      points: Array.isArray(room?.points)
        ? room.points.filter(
            (point) =>
              point && Number.isFinite(point.x) && Number.isFinite(point.y),
          )
        : [],
    }))
    .filter((room) => room.points.length >= 3);
  if (annotationRooms.length > 0) {
    for (const room of annotationRooms) {
      const matched = zones.find(
        (zone) => zone.metadata?.annotationRoomId === room.id,
      );
      if (!matched) {
        errors.push(`标注房间「${room.name}」未同步到 Pascal 场景`);
        continue;
      }
      const expectedArea = Math.abs(
        polygonArea(room.points.map((point) => [point.x / 1000, point.y / 1000])),
      );
      const sceneArea = Array.isArray(matched.polygon)
        ? Math.abs(polygonArea(matched.polygon))
        : 0;
      if (
        expectedArea > 0 &&
        Math.abs(sceneArea - expectedArea) > Math.max(0.2, expectedArea * 0.05)
      ) {
        errors.push(`Pascal 房间「${room.name}」面积与标注不一致`);
      }
    }
  }

  const slabs = sceneNodes.filter((node) => node.type === 'slab');
  if (slabs.length === 0) {
    warnings.push('Pascal 没有生成楼板');
  }

  const metrics = {
    annotationWalls: annotationSegments.length,
    pascalWalls: sceneSegments.length,
    doors: sceneDoors.length,
    windows: sceneWindows.length,
    rooms: zones.length,
    slabs: slabs.length,
    maxAnnotationDeviationMm: Math.round(maxAnnotationDeviationM * 1000),
    maxSceneDeviationMm: Math.round(maxSceneDeviationM * 1000),
  };

  const uniqueErrors = dedupe(errors);
  return {
    ok: uniqueErrors.length === 0,
    errors: uniqueErrors,
    warnings: dedupe(warnings),
    metrics,
  };
}
