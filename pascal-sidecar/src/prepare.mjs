import fs from 'node:fs';
import path from 'node:path';
import { createHash } from 'node:crypto';
import { spawnSync } from 'node:child_process';
import { createRequire } from 'node:module';
import { fileURLToPath } from 'node:url';
import { parseArgs } from 'node:util';

import { Client } from '@modelcontextprotocol/client';
import { StdioClientTransport, getDefaultEnvironment } from '@modelcontextprotocol/client/stdio';
import { convertIfcToPascalWithReport } from '@pascal-app/ifc-converter';
import { ZoneNode } from '@pascal-app/core/schema';
import { zoneColorForSeed } from '@pascal-app/core/zone-colors';
import { validateScene } from './validate-scene.mjs';

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const sidecarRoot = path.resolve(__dirname, '..');
const require = createRequire(import.meta.url);

// Bump this whenever the IFC/Pascal mapping changes so old projects are not reused.
const MODEL_VERSION = 'ifc-v4-pascal-npm-1.1.6-annotation-rooms';

function assertNodeVersion() {
  const [major, minor, patch] = process.versions.node.split('.').map(Number);
  const supported =
    (major === 22 && (minor > 23 || (minor === 23 && patch >= 4))) ||
    (major === 24 && (minor > 22 || (minor === 22 && patch >= 1))) ||
    (major === 26 && (minor > 12 || (minor === 12 && patch >= 1))) ||
    major > 26;
  if (!supported) {
    throw new Error(
      `当前 Node ${process.versions.node} 不受 Pascal 支持，请升级到 22.23.4+、24.22.1+ 或 26.12.1+`,
    );
  }
}

assertNodeVersion();

const cliBin = path.join(
  sidecarRoot,
  'node_modules',
  '@pascal-app',
  'cli',
  'dist',
  'bin',
  'pascal.js',
);
const mcpBin = path.join(
  sidecarRoot,
  'node_modules',
  '@pascal-app',
  'mcp',
  'dist',
  'bin',
  'pascal-mcp.js',
);
const wasmPath = path.dirname(require.resolve('web-ifc')) + path.sep;

function log(message) {
  process.stderr.write(`[pascal-sidecar] ${message}\n`);
}

async function seedProject(sceneFile, pascalHome, pascalProjectId, projectName) {
  const dataDir = path.join(pascalHome, 'data');
  fs.mkdirSync(dataDir, { recursive: true });

  const transport = new StdioClientTransport({
    command: process.execPath,
    args: [mcpBin, '--stdio', '--scene', sceneFile],
    env: {
      ...getDefaultEnvironment(),
      PASCAL_HOME: pascalHome,
      PASCAL_DATA_DIR: dataDir,
    },
    stderr: 'pipe',
  });
  transport.stderr?.on('data', (chunk) => {
    process.stderr.write(`[pascal-mcp] ${chunk}`);
  });

  const client = new Client({
    name: 'clientpc-pascal-sidecar',
    version: '0.1.0',
  });

  try {
    await client.connect(transport);

    const created = await client.callTool({
      name: 'create_project',
      arguments: {
        id: pascalProjectId,
        name: projectName,
      },
    });
    if (created.isError) {
      const message = created.content
        ?.filter((item) => item.type === 'text')
        .map((item) => item.text)
        .join('\n') ?? '';
      if (!message.includes('already exists')) {
        throw new Error(`Pascal 创建项目失败：${message}`);
      }
    }
  } finally {
    await client.close().catch(() => {});
  }
}

function enableEmbedShare(pascalHome, pascalProjectId) {
  // Pascal 的 /embed/<id> 渲染查看器要求项目处于“公开链接”状态：
  // 只需在 data/shares 下创建同名标记文件（与 editor 的 Share 开关一致）。
  const sharesDir = path.join(pascalHome, 'data', 'shares');
  fs.mkdirSync(sharesDir, { recursive: true });
  fs.writeFileSync(path.join(sharesDir, pascalProjectId), '');
}

async function startEditor(pascalHome, dataDir, runtimePath) {
  const env = {
    ...process.env,
    PASCAL_HOME: pascalHome,
    PASCAL_DATA_DIR: dataDir,
  };
  const args = [cliBin, 'start', '--no-open'];
  if (runtimePath) {
    args.push('--runtime', runtimePath);
  }

  log('启动 Pascal Editor');
  const start = spawnSync(process.execPath, args, {
    cwd: sidecarRoot,
    env,
    encoding: 'utf8',
    timeout: 300_000,
  });
  if (start.status !== 0) {
    log(`pascal start 返回 ${start.status}：${(start.stderr || start.stdout || '').trim()}`);
  }

  let lastError = '';
  for (let attempt = 0; attempt < 60; attempt++) {
    const status = spawnSync(process.execPath, [cliBin, 'status', '--json'], {
      cwd: sidecarRoot,
      env,
      encoding: 'utf8',
      timeout: 30_000,
    });
    if (status.status === 0) {
      try {
        const parsed = JSON.parse(status.stdout);
        const state = parsed.state ?? {};
        if (parsed.running && parsed.healthy && state.url) {
          return state;
        }
        lastError = `running=${parsed.running} healthy=${parsed.healthy} url=${state.url}`;
      } catch (error) {
        lastError = error instanceof Error ? error.message : String(error);
      }
    } else {
      lastError = (status.stderr || status.stdout || '').trim();
    }
    await new Promise((resolve) => setTimeout(resolve, 1000));
  }

  throw new Error(`Pascal Editor 未处于健康运行状态：${lastError}`);
}

async function main() {
  const { values } = parseArgs({
    options: {
      ifc: { type: 'string' },
      annotation: { type: 'string' },
      out: { type: 'string' },
      'project-id': { type: 'string' },
      'project-name': { type: 'string' },
      'pascal-home': { type: 'string' },
      runtime: { type: 'string' },
    },
  });

  for (const key of [
    'ifc',
    'annotation',
    'out',
    'project-id',
    'project-name',
    'pascal-home',
  ]) {
    if (!values[key]) {
      throw new Error(`缺少参数 --${key}`);
    }
  }

  const ifcFile = path.resolve(values.ifc);
  const annotationFile = path.resolve(values.annotation);
  const sceneFile = path.resolve(values.out);
  const pascalHome = path.resolve(values['pascal-home']);
  const clientProjectId = values['project-id'];
  const projectName = values['project-name'];

  fs.mkdirSync(path.dirname(sceneFile), { recursive: true });
  fs.mkdirSync(pascalHome, { recursive: true });

  log(`读取 IFC：${ifcFile}`);
  const bytes = new Uint8Array(fs.readFileSync(ifcFile));

  log('转换为 Pascal 场景');
  const originalConsoleLog = console.log;
  console.log = (...args) => {
    process.stderr.write(`${args.map(String).join(' ')}\n`);
  };
  let converted;
  try {
    converted = await convertIfcToPascalWithReport(
      bytes,
      (message, percent) => log(`${percent}% ${message}`),
      { wasmPath },
    );
  } finally {
    console.log = originalConsoleLog;
  }
  const { scene, report } = converted;
  const annotation = JSON.parse(fs.readFileSync(annotationFile, 'utf8'));
  const zoneSync = syncAnnotationZones(annotation, scene);
  if (zoneSync.mode === 'annotation') {
    log(`同步标注房间：${zoneSync.added} 个（替换原墙环房间 ${zoneSync.removed} 个）`);
  } else {
    const renamedZones = applyAnnotationRoomNames(annotation, scene);
    if (renamedZones > 0) {
      log(`同步房间名称：${renamedZones} 个`);
    }
  }

  const sceneJson = JSON.stringify(scene, null, 2);
  const projectHash = createHash('sha256')
    .update(MODEL_VERSION)
    .update(fs.readFileSync(annotationFile))
    .digest('hex')
    .slice(0, 8);
  const pascalProjectId = `fps-${clientProjectId}-${projectHash}`;

  fs.writeFileSync(sceneFile, sceneJson, 'utf8');
  const types = {};
  for (const node of Object.values(scene.nodes)) {
    types[node.type] = (types[node.type] ?? 0) + 1;
  }

  const validation = validateScene(annotation, scene);
  log(
    `校验：${validation.ok ? '通过' : '失败'}，房间 ${validation.metrics.rooms}，`
      + `墙 ${validation.metrics.pascalWalls}/${validation.metrics.annotationWalls}，`
      + `最大偏差 ${Math.max(
        validation.metrics.maxAnnotationDeviationMm,
        validation.metrics.maxSceneDeviationMm,
      )} mm`,
  );

  if (!validation.ok) {
    process.stdout.write(
      `${JSON.stringify({
        success: false,
        message: 'Pascal 场景校验未通过',
        validation,
      })}\n`,
    );
    process.exit(2);
  }

  log(`写入场景：${sceneFile}`);
  log(`Pascal 项目：${pascalProjectId}`);
  await seedProject(sceneFile, pascalHome, pascalProjectId, projectName);
  enableEmbedShare(pascalHome, pascalProjectId);

  const runtimePath = values.runtime ? path.resolve(values.runtime) : null;
  const state = await startEditor(pascalHome, path.join(pascalHome, 'data'), runtimePath);
  const baseUrl = state.url.replace(/\/$/, '');
  const editorUrl = `${baseUrl}/project/${encodeURIComponent(pascalProjectId)}`;
  const viewerUrl = `${baseUrl}/embed/${encodeURIComponent(pascalProjectId)}?ui=0`;

  const result = {
    success: true,
    editorUrl,
    viewerUrl,
    pascalProjectId,
    clientProjectId,
    sceneFile,
    nodeCount: Object.keys(scene.nodes).length,
    wallCount: types.wall ?? 0,
    doorCount: types.door ?? 0,
    windowCount: types.window ?? 0,
    slabCount: types.slab ?? 0,
    zoneCount: Object.values(scene.nodes).filter((node) => node?.type === 'zone').length,
    zoneSync,
    validation,
    conversionReport: report,
  };
  process.stdout.write(`${JSON.stringify(result)}\n`);
}

/**
 * 将标注中的全部房间（自动识别 + 用户手动标注）同步为 Pascal 的 zone 节点：
 * - 标注数据是房间划分的最终依据，旧版仅按墙环绕出的房间做改名会漏掉手动标注的房间；
 * - 用标注房间多边形替换 IFC 转换器自动生成的墙环 zone，保证 Pascal 中房间/标签/面积与标注一致；
 * - 标注中没有房间时返回 fallback，由 applyAnnotationRoomNames 走旧逻辑。
 */
function syncAnnotationZones(annotation, scene) {
  const nodes = scene?.nodes ?? {};
  const rawRooms = Array.isArray(annotation?.rooms) ? annotation.rooms : [];
  const rooms = [];
  for (let index = 0; index < rawRooms.length; index += 1) {
    const room = rawRooms[index];
    if (!room || typeof room !== 'object') {
      continue;
    }
    const points = [];
    for (const point of Array.isArray(room.points) ? room.points : []) {
      if (!point || !Number.isFinite(point.x) || !Number.isFinite(point.y)) {
        continue;
      }
      // mm -> m，保留 0.1mm 精度
      const x = Math.round(point.x * 10) / 10000;
      const y = Math.round(point.y * 10) / 10000;
      const last = points[points.length - 1];
      if (last && Math.hypot(last[0] - x, last[1] - y) < 1e-4) {
        continue;
      }
      points.push([x, y]);
    }
    if (
      points.length > 1 &&
      Math.hypot(
        points[0][0] - points[points.length - 1][0],
        points[0][1] - points[points.length - 1][1],
      ) < 1e-4
    ) {
      points.pop();
    }
    if (points.length < 3) {
      continue;
    }
    const signed = polygonSignedArea(points);
    if (Math.abs(signed) < 0.5) {
      continue;
    }
    // Pascal 自动生成的墙环 zone 为逆时针（正面积），统一方向避免面积/渲染异常。
    if (signed < 0) {
      points.reverse();
    }
    const roomId = String(room.id ?? `room-${index + 1}`);
    const rawName = typeof room.name === 'string' ? room.name.trim() : '';
    rooms.push({
      roomId,
      name: rawName ? rawName.slice(0, 60) : `房间${index + 1}`,
      source: room.source === 'manual' ? 'manual' : 'auto',
      polygon: points,
    });
  }
  if (!rooms.length) {
    return { mode: 'fallback', added: 0, removed: 0 };
  }

  const levels = Object.values(nodes).filter((node) => node && node.type === 'level');
  if (!levels.length) {
    return { mode: 'none', added: 0, removed: 0 };
  }
  const existingZones = Object.values(nodes).filter((node) => node && node.type === 'zone');
  const preferredZone = existingZones.find(
    (zone) => zone.parentId && nodes[zone.parentId]?.type === 'level',
  );
  const level = (preferredZone && nodes[preferredZone.parentId]) || levels[0];

  const removedIds = new Set(existingZones.map((zone) => zone.id));
  for (const id of removedIds) {
    delete nodes[id];
  }
  for (const node of Object.values(nodes)) {
    if (Array.isArray(node?.children) && node.children.some((id) => removedIds.has(id))) {
      node.children = node.children.filter((id) => !removedIds.has(id));
    }
  }
  if (!Array.isArray(level.children)) {
    level.children = [];
  }

  // 标注房间（含手动标注）已是房间划分的唯一依据：
  // 关闭 Pascal 根据墙体自动推导墙环房间，避免再生成未标注的“Room N”重复房间/标签。
  for (const node of Object.values(nodes)) {
    if (node && node.type === 'wall') {
      node.metadata = { ...(node.metadata ?? {}), roomBoundary: false };
    }
  }

  const usedIds = new Set();
  let added = 0;
  for (const room of rooms) {
    const digest = createHash('sha1').update(room.roomId).digest('hex').slice(0, 12);
    let id = `zone_${digest}`;
    let suffix = 1;
    while (nodes[id] || usedIds.has(id)) {
      suffix += 1;
      id = `zone_${digest}_${suffix}`;
    }
    usedIds.add(id);
    const zone = ZoneNode.parse({
      object: 'node',
      id,
      type: 'zone',
      name: room.name,
      parentId: level.id,
      visible: true,
      metadata: {
        ifcDerived: 'annotation',
        annotationRoomId: room.roomId,
        annotationRoomSource: room.source,
      },
      polygon: room.polygon,
      holes: [],
      autoFromWalls: false,
      boundaryWallIds: [],
      boundarySeparatorIds: [],
      spaceRole: 'room',
      color: zoneColorForSeed(id),
    });
    nodes[id] = zone;
    level.children.push(id);
    added += 1;
  }

  return { mode: 'annotation', added, removed: removedIds.size };
}

function polygonSignedArea(polygon) {
  let sum = 0;
  for (let index = 0; index < polygon.length; index += 1) {
    const [x1, y1] = polygon[index];
    const [x2, y2] = polygon[(index + 1) % polygon.length];
    sum += x1 * y2 - x2 * y1;
  }
  return sum / 2;
}

function applyAnnotationRoomNames(annotation, scene) {
  const rooms = Array.isArray(annotation?.rooms) ? annotation.rooms : [];
  const zones = Object.values(scene?.nodes ?? {}).filter(
    (node) => node && node.type === 'zone' && Array.isArray(node.polygon) && node.polygon.length >= 3,
  );
  if (!rooms.length || !zones.length) {
    return 0;
  }

  const candidates = rooms
    .filter((room) => room && typeof room.name === 'string' && room.name.trim())
    .map((room) => ({
      id: String(room.id ?? ''),
      name: room.name.trim(),
      polygon: (Array.isArray(room.points) ? room.points : [])
        .filter((point) => point && Number.isFinite(point.x) && Number.isFinite(point.y))
        .map((point) => [point.x / 1000, point.y / 1000]),
    }))
    .filter((room) => room.polygon.length >= 3);
  if (!candidates.length) {
    return 0;
  }

  const used = new Set();
  let renamed = 0;
  for (const zone of zones) {
    const centroid = polygonCentroid(zone.polygon);
    let best = null;
    let bestScore = Number.POSITIVE_INFINITY;
    for (const room of candidates) {
      if (used.has(room.id)) {
        continue;
      }
      const inside = pointInPolygon(centroid[0], centroid[1], room.polygon);
      const roomCentroid = polygonCentroid(room.polygon);
      const distance = Math.hypot(
        roomCentroid[0] - centroid[0],
        roomCentroid[1] - centroid[1],
      );
      if (!inside && distance > 1.0) {
        continue;
      }
      // 优先包含区域中心点的房间；同类按中心距离最近匹配。
      const score = distance + (inside ? 0 : 100);
      if (score < bestScore) {
        best = room;
        bestScore = score;
      }
    }
    if (!best) {
      continue;
    }
    zone.name = best.name;
    zone.metadata = { ...(zone.metadata ?? {}), annotationRoomId: best.id };
    used.add(best.id);
    renamed += 1;
  }
  return renamed;
}

function polygonCentroid(polygon) {
  let doubleArea = 0;
  let cx = 0;
  let cy = 0;
  for (let index = 0; index < polygon.length; index += 1) {
    const [x1, y1] = polygon[index];
    const [x2, y2] = polygon[(index + 1) % polygon.length];
    const cross = x1 * y2 - x2 * y1;
    doubleArea += cross;
    cx += (x1 + x2) * cross;
    cy += (y1 + y2) * cross;
  }
  if (Math.abs(doubleArea) < 1e-9) {
    const count = polygon.length || 1;
    return [
      polygon.reduce((sum, point) => sum + point[0], 0) / count,
      polygon.reduce((sum, point) => sum + point[1], 0) / count,
    ];
  }
  return [cx / (3 * doubleArea), cy / (3 * doubleArea)];
}

function pointInPolygon(x, y, polygon) {
  let inside = false;
  for (let i = 0, j = polygon.length - 1; i < polygon.length; j = i, i += 1) {
    const [xi, yi] = polygon[i];
    const [xj, yj] = polygon[j];
    const crosses = yi > y !== yj > y;
    if (crosses && x < ((xj - xi) * (y - yi)) / (yj - yi || 1e-12) + xi) {
      inside = !inside;
    }
  }
  return inside;
}

main().catch((error) => {
  process.stderr.write(
    `[pascal-sidecar] ${error instanceof Error ? error.stack ?? error.message : String(error)}\n`,
  );
  process.exit(1);
});
