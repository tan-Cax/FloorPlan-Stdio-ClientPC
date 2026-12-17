import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { createHash } from 'node:crypto';
import { spawn, spawnSync } from 'node:child_process';
import { createRequire } from 'node:module';
import { parseArgs } from 'node:util';
import { log, startEditor } from './pascal-cli.mjs';

const require = createRequire(import.meta.url);
const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms));

function outputResult(payload, exitCode = 0) {
  process.stdout.write(`${JSON.stringify(payload)}\n`);
  process.exit(exitCode);
}

function findBrowser(explicitPath) {
  const candidates = [];
  if (explicitPath) candidates.push(explicitPath);
  if (process.env.PASCAL_BROWSER_PATH) candidates.push(process.env.PASCAL_BROWSER_PATH);
  if (process.env.BROWSER_PATH) candidates.push(process.env.BROWSER_PATH);
  if (process.platform === 'win32') {
    const pf = process.env['ProgramFiles'] || 'C:\\Program Files';
    const pf86 = process.env['ProgramFiles(x86)'] || 'C:\\Program Files (x86)';
    const local = process.env.LOCALAPPDATA || '';
    candidates.push(
      path.join(pf86, 'Microsoft', 'Edge', 'Application', 'msedge.exe'),
      path.join(pf, 'Microsoft', 'Edge', 'Application', 'msedge.exe'),
      path.join(pf, 'Google', 'Chrome', 'Application', 'chrome.exe'),
      path.join(pf86, 'Google', 'Chrome', 'Application', 'chrome.exe'),
      local ? path.join(local, 'Google', 'Chrome', 'Application', 'chrome.exe') : '',
      local ? path.join(local, 'Microsoft', 'Edge', 'Application', 'msedge.exe') : '',
    );
  } else if (process.platform === 'darwin') {
    candidates.push(
      '/Applications/Google Chrome.app/Contents/MacOS/Google Chrome',
      '/Applications/Microsoft Edge.app/Contents/MacOS/Microsoft Edge',
      '/Applications/Chromium.app/Contents/MacOS/Chromium',
    );
  } else {
    candidates.push(
      '/usr/bin/google-chrome',
      '/usr/bin/google-chrome-stable',
      '/usr/bin/chromium',
      '/usr/bin/chromium-browser',
      '/usr/bin/microsoft-edge',
    );
  }
  for (const candidate of candidates) {
    if (candidate && fs.existsSync(candidate)) {
      return candidate;
    }
  }
  return null;
}

async function waitFor(fn, timeoutMs, label, intervalMs = 250) {
  const deadline = Date.now() + timeoutMs;
  let lastError;
  while (Date.now() < deadline) {
    try {
      const value = await fn();
      if (value) {
        return value;
      }
    } catch (error) {
      lastError = error;
    }
    await sleep(intervalMs);
  }
  const suffix = lastError instanceof Error ? `：${lastError.message}` : '';
  throw new Error(`等待${label}超时${suffix}`);
}

function getFreePort() {
  const net = require('node:net');
  return new Promise((resolve, reject) => {
    const server = net.createServer();
    server.unref();
    server.on('error', reject);
    server.listen(0, '127.0.0.1', () => {
      const port = server.address().port;
      server.close(() => resolve(port));
    });
  });
}

class CdpConnection {
  constructor(wsUrl) {
    this.wsUrl = wsUrl;
    this.nextId = 0;
    this.pending = new Map();
    this.handlers = new Map();
  }

  async connect() {
    this.ws = new WebSocket(this.wsUrl);
    await new Promise((resolve, reject) => {
      this.ws.onopen = resolve;
      this.ws.onerror = (event) => reject(new Error(`CDP WebSocket 连接失败: ${event?.message ?? ''}`));
    });
    this.ws.onmessage = (event) => {
      const message = JSON.parse(event.data);
      if (message.id && this.pending.has(message.id)) {
        const { resolve, reject } = this.pending.get(message.id);
        this.pending.delete(message.id);
        if (message.error) {
          reject(new Error(JSON.stringify(message.error)));
        } else {
          resolve(message.result);
        }
      } else if (message.method) {
        for (const handler of this.handlers.get(message.method) ?? []) {
          handler(message.params);
        }
      }
    };
  }

  send(method, params = {}) {
    const id = ++this.nextId;
    return new Promise((resolve, reject) => {
      this.pending.set(id, { resolve, reject });
      this.ws.send(JSON.stringify({ id, method, params }));
    });
  }

  on(method, handler) {
    const list = this.handlers.get(method) ?? [];
    list.push(handler);
    this.handlers.set(method, list);
  }

  close() {
    try {
      this.ws?.close();
    } catch {
      // ignore
    }
  }
}

async function waitForEditorScene(page) {
  // 等页面主体与 3D 画布出现
  await waitFor(
    async () => {
      const result = await page.send('Runtime.evaluate', {
        expression: `({ ready: document.readyState === 'complete', canvases: document.querySelectorAll('canvas').length, text: document.body?.innerText || '' })`,
        returnByValue: true,
      });
      const value = result.result?.value;
      return value?.ready && value.canvases > 0 && value.text.length > 20 ? value : null;
    },
    45_000,
    'Pascal Editor 页面加载',
  );
  // 等场景与渲染器初始化（GLB 导出动作依赖 viewer 注册 exportScene）
  await sleep(4000);
}

async function openCommandPalette(page) {
  await page.send('Input.dispatchKeyEvent', {
    type: 'keyDown',
    modifiers: 2,
    key: 'k',
    code: 'KeyK',
    windowsVirtualKeyCode: 75,
    nativeVirtualKeyCode: 75,
  });
  await page.send('Input.dispatchKeyEvent', {
    type: 'keyUp',
    modifiers: 2,
    key: 'k',
    code: 'KeyK',
    windowsVirtualKeyCode: 75,
    nativeVirtualKeyCode: 75,
  });
}

async function evaluateValue(page, expression) {
  const result = await page.send('Runtime.evaluate', {
    expression,
    returnByValue: true,
    awaitPromise: true,
  });
  if (result.exceptionDetails) {
    throw new Error(result.exceptionDetails.text || '页面脚本执行失败');
  }
  return result.result?.value;
}

async function triggerGlbExport(page, downloadDir, timeoutMs) {
  const deadline = Date.now() + timeoutMs;
  let opened = false;
  let lastState = '';
  while (Date.now() < deadline) {
    if (!opened) {
      await openCommandPalette(page);
      opened = true;
      await sleep(900);
    }
    const menuState = await evaluateValue(
      page,
      `(() => {
        const root = document.querySelector('[cmdk-root]');
        if (!root) return { has: false };
        const items = [...root.querySelectorAll('[cmdk-item]')].map((el) => el.innerText.trim());
        return { has: true, items };
      })()`,
    );
    if (!menuState?.has) {
      opened = false;
      await sleep(500);
      continue;
    }
    const hasGlbItem = (menuState.items ?? []).some((text) => /Export 3D Model \(GLB\)/i.test(text));
    if (!hasGlbItem) {
      // 场景尚未完成注册，菜单里还没有 GLB 导出项：关闭后重试
      await page.send('Input.dispatchKeyEvent', { type: 'keyDown', key: 'Escape', code: 'Escape', windowsVirtualKeyCode: 27 });
      await page.send('Input.dispatchKeyEvent', { type: 'keyUp', key: 'Escape', code: 'Escape', windowsVirtualKeyCode: 27 });
      opened = false;
      lastState = `菜单项缺少 GLB 导出（共 ${menuState.items?.length ?? 0} 项）`;
      await sleep(1200);
      continue;
    }
    await page.send('Input.insertText', { text: 'Export 3D Model' });
    await sleep(500);
    const clicked = await evaluateValue(
      page,
      `(() => {
        const items = [...document.querySelectorAll('[cmdk-item]')];
        const target = items.find((el) => /Export 3D Model \\(GLB\\)/i.test(el.innerText));
        if (!target) return false;
        target.dispatchEvent(new MouseEvent('mousedown', { bubbles: true, cancelable: true, view: window }));
        target.click();
        return true;
      })()`,
    );
    if (clicked) {
      log('已触发 Pascal 编辑器导出 GLB');
      return waitForDownload(downloadDir, deadline);
    }
    await sleep(400);
  }
  throw new Error(`未能触发 Pascal GLB 导出${lastState ? `：${lastState}` : ''}`);
}

async function waitForDownload(downloadDir, deadline) {
  while (Date.now() < deadline) {
    const files = fs.readdirSync(downloadDir);
    const glbFiles = files.filter((name) => name.toLowerCase().endsWith('.glb'));
    const partials = files.filter((name) => name.toLowerCase().endsWith('.crdownload'));
    if (glbFiles.length > 0 && partials.length === 0) {
      const file = path.join(downloadDir, glbFiles[0]);
      const firstSize = fs.statSync(file).size;
      await sleep(400);
      const secondSize = fs.statSync(file).size;
      if (firstSize > 0 && firstSize === secondSize) {
        return file;
      }
    }
    await sleep(400);
  }
  throw new Error('等待浏览器下载 GLB 超时');
}

async function runExport(options) {
  const projectDir = path.resolve(options.projectDir);
  const pascalHome = path.resolve(options.pascalHome);
  const runtimePath = options.runtime ? path.resolve(options.runtime) : '';
  const timeoutMs = Math.max(30, Number(options.timeoutSeconds) || 180) * 1000;

  const projectStateFile = path.join(projectDir, 'pascal.project.json');
  if (!fs.existsSync(projectStateFile)) {
    throw new Error('尚未创建 Pascal 项目，请先打开一次「Pascal 灰模」或「渲染效果」');
  }
  let projectState;
  try {
    projectState = JSON.parse(fs.readFileSync(projectStateFile, 'utf8'));
  } catch (error) {
    throw new Error(`pascal.project.json 解析失败：${error instanceof Error ? error.message : String(error)}`);
  }
  const pascalProjectId = String(projectState?.pascalProjectId ?? '').trim();
  if (!pascalProjectId) {
    throw new Error('pascal.project.json 缺少 pascalProjectId');
  }
  if (!/^[A-Za-z0-9_-]{1,80}$/.test(pascalProjectId)) {
    throw new Error('pascalProjectId 格式非法');
  }

  const browserPath = findBrowser(options.browser);
  if (!browserPath) {
    throw new Error('未找到可用的 Chromium 内核浏览器（Edge/Chrome），可通过 PASCAL_BROWSER_PATH 指定路径');
  }

  const state = await startEditor(pascalHome, path.join(pascalHome, 'data'), runtimePath || null, log);
  const baseUrl = String(state.url || '').replace(/\/$/, '');
  if (!baseUrl) {
    throw new Error('Pascal Editor 未返回可用地址');
  }
  const editorUrl = `${baseUrl}/project/${encodeURIComponent(pascalProjectId)}`;

  const profileDir = fs.mkdtempSync(path.join(os.tmpdir(), 'pascal-glb-export-'));
  const downloadDir = path.join(profileDir, 'downloads');
  fs.mkdirSync(downloadDir, { recursive: true });
  const debugPort = await getFreePort();

  const browserArgs = [
    `--remote-debugging-port=${debugPort}`,
    `--user-data-dir=${profileDir}`,
    '--headless=new',
    '--no-first-run',
    '--no-default-browser-check',
    '--disable-extensions',
    '--enable-unsafe-webgpu',
    '--enable-features=Vulkan',
    '--window-size=1400,900',
    'about:blank',
  ];
  log(`启动无头浏览器：${browserPath}`);
  const browserProcess = spawn(browserPath, browserArgs, { stdio: ['ignore', 'ignore', 'pipe'] });
  let browserStderr = '';
  browserProcess.stderr?.on('data', (chunk) => {
    browserStderr += String(chunk);
    if (browserStderr.length > 4000) browserStderr = browserStderr.slice(-4000);
  });

  let browser;
  let page;
  try {
    const version = await waitFor(
      async () => {
        const response = await fetch(`http://127.0.0.1:${debugPort}/json/version`);
        return response.ok ? response.json() : null;
      },
      25_000,
      '无头浏览器 DevTools 端口',
    );
    browser = new CdpConnection(version.webSocketDebuggerUrl);
    await browser.connect();
    await browser.send('Browser.setDownloadBehavior', {
      behavior: 'allow',
      downloadPath: downloadDir,
      eventsEnabled: true,
    });
    const { targetId } = await browser.send('Target.createTarget', { url: 'about:blank' });
    const targets = await waitFor(
      async () => {
        const response = await fetch(`http://127.0.0.1:${debugPort}/json/list`);
        const list = await response.json();
        return list.some((item) => item.id === targetId) ? list : null;
      },
      10_000,
      '浏览器页面目标',
    );
    const target = targets.find((item) => item.id === targetId);
    page = new CdpConnection(target.webSocketDebuggerUrl);
    await page.connect();
    await page.send('Page.enable');
    await page.send('Runtime.enable');
    await page.send('Page.navigate', { url: editorUrl });
    await waitForEditorScene(page);

    const downloaded = await triggerGlbExport(page, downloadDir, timeoutMs);
    const bytes = fs.readFileSync(downloaded);
    if (bytes.length < 12 || bytes.subarray(0, 4).toString('ascii') !== 'glTF') {
      throw new Error('导出的文件不是有效的 GLB（缺少 glTF 文件头）');
    }
    const glbVersion = bytes.readUInt32LE(4);
    if (glbVersion !== 2) {
      throw new Error(`不支持的 glTF/GLB 版本：${glbVersion}`);
    }

    const renderHash = createHash('sha256').update(bytes).digest('hex');
    const generatedAt = Date.now();
    const finalFile = path.join(projectDir, 'final.glb');
    const metaFile = path.join(projectDir, 'render.meta.json');
    const tempFile = path.join(projectDir, `final.glb.${process.pid}.tmp`);
    fs.writeFileSync(tempFile, bytes);
    // 校验全部通过后再替换旧文件，导出失败时保留旧 final.glb
    fs.renameSync(tempFile, finalFile);

    const meta = {
      pascalProjectId,
      renderHash,
      bytes: bytes.length,
      generatedAt,
      fileName: 'final.glb',
    };
    const metaTemp = `${metaFile}.${process.pid}.tmp`;
    fs.writeFileSync(metaTemp, JSON.stringify(meta, null, 2), 'utf8');
    fs.renameSync(metaTemp, metaFile);

    log(`GLB 导出成功：${bytes.length} 字节，sha256=${renderHash}`);
    return {
      success: true,
      pascalProjectId,
      renderHash,
      bytes: bytes.length,
      generatedAt,
      file: finalFile,
      metaFile,
    };
  } catch (error) {
    const message = error instanceof Error ? error.message : String(error);
    if (browserStderr && /error/i.test(browserStderr)) {
      log(`浏览器 stderr 末尾：${browserStderr.slice(-600)}`);
    }
    throw new Error(message);
  } finally {
    page?.close();
    browser?.close();
    try {
      if (process.platform === 'win32') {
        spawnSync('taskkill', ['/PID', String(browserProcess.pid), '/T', '/F'], { stdio: 'ignore', timeout: 5000 });
      } else {
        browserProcess.kill('SIGKILL');
      }
    } catch {
      // ignore
    }
    await sleep(300);
    try {
      fs.rmSync(profileDir, { recursive: true, force: true, maxRetries: 8, retryDelay: 250 });
    } catch {
      // 临时目录清理失败不影响导出结果
    }
  }
}

async function main() {
  const { values } = parseArgs({
    options: {
      'project-dir': { type: 'string' },
      'pascal-home': { type: 'string' },
      runtime: { type: 'string' },
      'timeout-seconds': { type: 'string' },
      browser: { type: 'string' },
    },
  });
  if (!values['project-dir'] || !values['pascal-home']) {
    outputResult({ success: false, message: '缺少参数 --project-dir 或 --pascal-home' }, 2);
  }
  try {
    const result = await runExport({
      projectDir: values['project-dir'],
      pascalHome: values['pascal-home'],
      runtime: values.runtime,
      timeoutSeconds: values['timeout-seconds'],
      browser: values.browser,
    });
    outputResult(result, 0);
  } catch (error) {
    outputResult({ success: false, message: error instanceof Error ? error.message : String(error) }, 1);
  }
}

main();
