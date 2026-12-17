import fs from 'node:fs';
import path from 'node:path';
import { spawnSync } from 'node:child_process';
import { fileURLToPath } from 'node:url';

const __dirname = path.dirname(fileURLToPath(import.meta.url));
export const sidecarRoot = path.resolve(__dirname, '..');
export const cliBin = path.join(
  sidecarRoot,
  'node_modules',
  '@pascal-app',
  'cli',
  'dist',
  'bin',
  'pascal.js',
);

export function log(message) {
  process.stderr.write(`[pascal-sidecar] ${message}\n`);
}

export function enableEmbedShare(pascalHome, pascalProjectId) {
  // Pascal 的 /embed/<id> 渲染查看器要求项目处于“公开链接”状态：
  // 只需在 data/shares 下创建同名标记文件（与 editor 的 Share 开关一致）。
  const sharesDir = path.join(pascalHome, 'data', 'shares');
  fs.mkdirSync(sharesDir, { recursive: true });
  fs.writeFileSync(path.join(sharesDir, pascalProjectId), '');
}

export async function startEditor(pascalHome, dataDir, runtimePath, logger = log) {
  const env = {
    ...process.env,
    PASCAL_HOME: pascalHome,
    PASCAL_DATA_DIR: dataDir,
  };
  const args = [cliBin, 'start', '--no-open'];
  if (runtimePath) {
    args.push('--runtime', runtimePath);
  }

  logger('启动 Pascal Editor');
  const start = spawnSync(process.execPath, args, {
    cwd: sidecarRoot,
    env,
    encoding: 'utf8',
    timeout: 300_000,
  });
  if (start.status !== 0) {
    logger(`pascal start 返回 ${start.status}：${(start.stderr || start.stdout || '').trim()}`);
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
