import fs from 'node:fs';
import path from 'node:path';
import { spawnSync } from 'node:child_process';
import { createRequire } from 'node:module';
import { fileURLToPath } from 'node:url';
import { parseArgs } from 'node:util';

import { Client } from '@modelcontextprotocol/client';
import { StdioClientTransport, getDefaultEnvironment } from '@modelcontextprotocol/client/stdio';
import { convertIfcToPascalWithReport } from '@pascal-app/ifc-converter';

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const sidecarRoot = path.resolve(__dirname, '..');
const require = createRequire(import.meta.url);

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

    const saved = await client.callTool({
      name: 'save_scene',
      arguments: {
        projectId: pascalProjectId,
        name: projectName,
        saveMode: 'checkpoint',
        includeCurrentScene: true,
        replace: true,
      },
    });
    if (saved.isError) {
      const message = saved.content
        ?.filter((item) => item.type === 'text')
        .map((item) => item.text)
        .join('\n') ?? '';
      throw new Error(`Pascal MCP 保存场景失败：${message}`);
    }
  } finally {
    await client.close().catch(() => {});
  }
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
      out: { type: 'string' },
      'project-id': { type: 'string' },
      'project-name': { type: 'string' },
      'pascal-home': { type: 'string' },
      runtime: { type: 'string' },
    },
  });

  for (const key of ['ifc', 'out', 'project-id', 'project-name', 'pascal-home']) {
    if (!values[key]) {
      throw new Error(`缺少参数 --${key}`);
    }
  }

  const ifcFile = path.resolve(values.ifc);
  const sceneFile = path.resolve(values.out);
  const pascalHome = path.resolve(values['pascal-home']);
  const clientProjectId = values['project-id'];
  const projectName = values['project-name'];
  const pascalProjectId = `fps-${clientProjectId}`;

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

  fs.writeFileSync(sceneFile, JSON.stringify(scene, null, 2), 'utf8');
  const types = {};
  for (const node of Object.values(scene.nodes)) {
    types[node.type] = (types[node.type] ?? 0) + 1;
  }

  log(`写入场景：${sceneFile}`);
  await seedProject(sceneFile, pascalHome, pascalProjectId, projectName);

  const runtimePath = values.runtime ? path.resolve(values.runtime) : null;
  const state = await startEditor(pascalHome, path.join(pascalHome, 'data'), runtimePath);
  const editorUrl = `${state.url.replace(/\/$/, '')}/project/${encodeURIComponent(pascalProjectId)}`;

  const result = {
    editorUrl,
    pascalProjectId,
    clientProjectId,
    sceneFile,
    nodeCount: Object.keys(scene.nodes).length,
    wallCount: types.wall ?? 0,
    doorCount: types.door ?? 0,
    windowCount: types.window ?? 0,
    slabCount: types.slab ?? 0,
    conversionReport: report,
  };
  process.stdout.write(`${JSON.stringify(result)}\n`);
}

main().catch((error) => {
  process.stderr.write(
    `[pascal-sidecar] ${error instanceof Error ? error.stack ?? error.message : String(error)}\n`,
  );
  process.exit(1);
});
