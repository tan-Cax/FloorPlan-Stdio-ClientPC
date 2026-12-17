import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { parseArgs } from 'node:util';

import { Client } from '@modelcontextprotocol/client';
import { StdioClientTransport, getDefaultEnvironment } from '@modelcontextprotocol/client/stdio';

const __filename = fileURLToPath(import.meta.url);
const sidecarRoot = path.resolve(path.dirname(__filename), '..');

export const DEFAULT_MCP_BIN = path.join(
  sidecarRoot,
  'node_modules',
  '@pascal-app',
  'mcp',
  'dist',
  'bin',
  'pascal-mcp.js',
);

// 只向大模型暴露家装设计常用的 MCP 工具，其余（托管项目、图片分析等）不发送，避免上下文过大。
export const TOOL_NAMES = [
  'get_level_summary',
  'get_zones',
  'get_walls',
  'get_node',
  'find_by_type',
  'list_levels',
  'measure',
  'verify_scene',
  'check_collisions',
  'search_assets',
  'search_materials',
  'place_items',
  'place_in_room',
  'furnish_room',
  'add_object',
  'paint',
  'set_zone_intent',
  'set_room_floor_construction',
  'set_wall_type',
  'add_wall',
  'add_door',
  'add_window',
  'delete_node',
  'move_node',
  'duplicate_node',
  'rotate_zone',
  'move_zone',
  'apply_patch',
  'undo',
  'redo',
];

// 破坏性操作：必须暂停并经用户确认后才执行。
export const DESTRUCTIVE_TOOLS = new Set([
  'delete_node',
  'delete_zone',
  'clear_scene',
  'merge_zones',
  'divide_zone',
  'remove_floor_opening',
  'move_roofs_to_roof_level',
]);

const READ_ONLY_TOOLS = new Set([
  'get_level_summary',
  'get_zones',
  'get_walls',
  'get_node',
  'get_scene',
  'find_by_type',
  'list_levels',
  'measure',
  'verify_scene',
  'check_collisions',
  'search_assets',
  'search_materials',
  'view_assets',
  'view_scene',
  'earn',
  'export_json',
]);

const TOOL_DESCRIPTION_LIMIT = 900;
const PROPERTY_DESCRIPTION_LIMIT = 280;
export const MAX_TOOL_RESULT_CHARS = 12000;
const MAX_TOOL_ARGUMENT_CHARS = 1500;
const MAX_TRACE_SUMMARY_CHARS = 360;
const DEFAULT_MAX_ITERATIONS = 12;
const DEFAULT_LLM_TIMEOUT_MS = 90000;

class StageError extends Error {
  constructor(stage, message, status) {
    super(message);
    this.name = 'StageError';
    this.stage = stage;
    this.status = status;
  }
}

function stageError(stage, message, status) {
  return new StageError(stage, message, status);
}

export function normalizeChatEndpoint(baseUrl) {
  const trimmed = String(baseUrl ?? '').trim().replace(/\/+$/, '');
  if (!trimmed) {
    return '';
  }
  if (/\/chat\/completions$/i.test(trimmed)) {
    return trimmed;
  }
  return `${trimmed}/chat/completions`;
}

export function isDestructiveCall(name, args) {
  if (!name) {
    return false;
  }
  if (DESTRUCTIVE_TOOLS.has(name)) {
    return true;
  }
  if (name === 'apply_patch' && Array.isArray(args?.patches)) {
    return args.patches.some((patch) => patch && typeof patch === 'object' && patch.op === 'delete');
  }
  return false;
}

export function truncateText(text, maxChars) {
  const value = typeof text === 'string' ? text : String(text ?? '');
  if (value.length <= maxChars) {
    return value;
  }
  return `${value.slice(0, maxChars)}\n...[内容过长已截断，原始长度 ${value.length} 字符]`;
}

function singleLine(text) {
  return String(text ?? '').replace(/\s+/g, ' ').trim();
}

export function trimSchema(node, descriptionLimit = PROPERTY_DESCRIPTION_LIMIT) {
  if (Array.isArray(node)) {
    return node.map((item) => trimSchema(item, descriptionLimit));
  }
  if (!node || typeof node !== 'object') {
    return node;
  }
  const out = {};
  for (const [key, value] of Object.entries(node)) {
    if (key === '$schema' || key === '$id' || key === 'examples' || key === 'example') {
      continue;
    }
    if (key === 'description' && typeof value === 'string') {
      out[key] =
        value.length > descriptionLimit ? `${value.slice(0, descriptionLimit)}…` : value;
      continue;
    }
    if (key === 'properties' && value && typeof value === 'object') {
      const props = {};
      for (const [propName, propSchema] of Object.entries(value)) {
        if (typeof propSchema === 'string') {
          continue;
        }
        props[propName] = trimSchema(propSchema, descriptionLimit);
      }
      out[key] = props;
      continue;
    }
    out[key] = trimSchema(value, descriptionLimit);
  }
  return out;
}

export function buildToolDefinitions(mcpTools, allowedNames = TOOL_NAMES) {
  const allowed = new Set(allowedNames);
  const definitions = [];
  for (const tool of mcpTools ?? []) {
    if (!tool?.name || !allowed.has(tool.name)) {
      continue;
    }
    const description =
      typeof tool.description === 'string' && tool.description.length > TOOL_DESCRIPTION_LIMIT
        ? `${tool.description.slice(0, TOOL_DESCRIPTION_LIMIT)}…`
        : tool.description || tool.name;
    const parameters = trimSchema(tool.inputSchema || { type: 'object', properties: {} });
    definitions.push({
      type: 'function',
      function: {
        name: tool.name,
        description,
        parameters,
      },
    });
  }
  return definitions;
}

export function buildSystemPrompt({ projectName, pascalProjectId, sceneSummary }) {
  const summaryText =
    typeof sceneSummary === 'string' ? sceneSummary : JSON.stringify(sceneSummary ?? {});
  return [
    '你是 FloorPlan Studio 的家装设计助手，通过 Pascal MCP 工具读取并修改当前项目的 3D 场景。',
    '工作规则：',
    '1. 只能通过提供的工具读取或修改场景，禁止编造节点 id、资产 id、材质引用或不存在的房间；修改前先查询（get_level_summary / get_zones / get_walls / find_by_type / search_assets / search_materials）。',
    '2. 用户用中文描述需求。涉及家具时先用 search_assets 查找目录资产 id（例如 sofa、coffee-table、dining-table），再用 place_in_room（自动靠墙/居中）或 place_items（显式坐标）放置；整套房间布置可用 furnish_room。目录里没有合适尺寸或款式时，才考虑 add_object/add_wall 等参数化工具。',
    '3. 材质与表面：',
    '   - 房间地板优先用 set_zone_intent({ zoneId, patch: { floor: { finish: "library:<id>" } } })；也可用 paint 涂对应的 slab 节点（无法确定时先 find_by_type({ type: "slab" })）。注意：paint 不能以 zone 作为目标。',
    '   - 墙面/顶面/门/窗/家具表面用 paint({ targets: [节点 id...], role: "interior" 或 "exterior" 或 "a"/"b", material: "library:<id>" 或 color: "#rrggbb" })；材质引用必须先通过 search_materials 查询，不要猜测。',
    '4. 门窗：先用 get_walls 找墙 id 与位置，再用 add_door/add_window({ wallId, t: 0~1, width, height, ... })（长度单位为米）；除非用户指定，保持默认尺寸。',
    '5. 房间改名/用途：set_zone_intent({ zoneId, patch: { name: "新名称" } })；不要创建与二维标注冲突的新房间。',
    '6. 破坏性操作（delete_node、apply_patch 中的 delete 等）会由系统拦截并暂停，等待用户确认。除非用户明确要求，否则不要删除节点或清空场景。',
    '7. 修改完成后必须调用 verify_scene 检查场景；如发现问题尽量调整，无法解决时在回复中说明。',
    '8. 最终用中文简洁回复：列出实际完成的修改（房间/家具/材质/门窗及数量）和仍需注意的事项；不要声称执行了未成功的操作。',
    '场景单位：Pascal 使用米，x/z 为平面坐标，y 为高度；默认作用于首层。放置家具前可参考场景概览里的 zones（id、名称、中心坐标、宽深）和 counts。',
    `当前项目：${projectName || '未命名项目'}`,
    `Pascal 项目 ID：${pascalProjectId}`,
    `当前场景概览（JSON，由 MCP 实时读取）：${summaryText}`,
  ].join('\n');
}

// Pascal MCP 1.1.6 要求先记录本轮设计简报才能放置家具/物品；这里根据用户请求自动生成一份合理简报。
export function buildAutoDesignBrief(userPrompt) {
  const prompt = String(userPrompt ?? '').trim();
  const quoteSource = prompt.length > 0 ? prompt.slice(0, 280) : '按用户要求修改现有场景';
  const bounded = (reading) => ({ kind: 'bounded', quote: quoteSource, reading });
  const open = (design) => ({ kind: 'open', design });
  return {
    source: 'catalog',
    sourceQuote: 'Pascal item catalog',
    vision:
      'Warm modern minimal home interior designed around the user request, with comfortable furniture and natural materials.',
    axes: {
      action: bounded('按用户请求修改现有住宅'),
      size: open('Keep existing room sizes and dimensions'),
      form: bounded('保持现有建筑形式与结构'),
      facade: bounded('保持现有外立面与门窗'),
      pieces: {
        kind: 'bounded',
        quote: quoteSource,
        reading: '按用户要求放置目录中的家具与物品',
        extent: 'minimum',
      },
      openings: bounded('不主动改动门窗洞口'),
      style: open('Modern warm minimal home style'),
      materials: open('Natural wood warm white paint and neutral fabrics'),
      dressing: open('Complete rooms with practical furniture and soft furnishings'),
    },
    beyond: {
      textiles: ['linen cushions for seating', 'woven throws for beds and sofas'],
      light: ['warm floor lamp near seating', 'soft pendant light over dining table'],
      windows: ['simple light curtains for large windows'],
      walls: ['minimal framed art on main walls'],
      floor: ['woven area rug under seating'],
      plants: ['small potted green plant in living area'],
      objects: { none: 'keep surfaces uncluttered' },
      smallFurniture: ['compact side table beside sofa'],
    },
  };
}

function parseJson(text) {
  if (typeof text !== 'string' || !text.trim()) {
    return null;
  }
  try {
    return JSON.parse(text);
  } catch {
    return null;
  }
}

function extractMcpText(result) {
  const parts = [];
  for (const item of result?.content ?? []) {
    if (item?.type === 'text' && typeof item.text === 'string') {
      parts.push(item.text);
    } else if (item?.type === 'image') {
      parts.push('[返回了一张图片，已省略]');
    } else if (item?.type === 'resource' && item?.resource?.text) {
      parts.push(String(item.resource.text));
    }
  }
  if (parts.length === 0 && result?.structuredContent) {
    parts.push(JSON.stringify(result.structuredContent));
  }
  return parts.join('\n').trim();
}

async function callMcp(client, name, args = {}) {
  try {
    const result = await client.callTool({ name, arguments: args });
    return { ok: !result.isError, text: extractMcpText(result) };
  } catch (error) {
    return { ok: false, text: JSON.stringify({ error: error instanceof Error ? error.message : String(error) }) };
  }
}

function round2(value) {
  const number = Number(value);
  return Number.isFinite(number) ? Math.round(number * 100) / 100 : null;
}

async function readSceneSummary(client) {
  const [levelsRes, summaryRes, zonesRes] = await Promise.all([
    callMcp(client, 'list_levels', {}),
    callMcp(client, 'get_level_summary', {}),
    callMcp(client, 'get_zones', {}),
  ]);
  const levels = parseJson(levelsRes.text)?.levels ?? [];
  const summary = parseJson(summaryRes.text) ?? {};
  const zonesRaw = parseJson(zonesRes.text)?.zones ?? [];
  const zones = zonesRaw.map((zone) => {
    const polygon = Array.isArray(zone.polygon)
      ? zone.polygon.filter((point) => Array.isArray(point) && point.length >= 2)
      : [];
    let center = null;
    if (polygon.length) {
      const cx = polygon.reduce((sum, point) => sum + Number(point[0] || 0), 0) / polygon.length;
      const cz = polygon.reduce((sum, point) => sum + Number(point[1] || 0), 0) / polygon.length;
      center = [round2(cx), round2(cz)];
    }
    return {
      id: zone.id,
      name: zone.name,
      roomType: zone.roomType ?? 'room',
      areaSqMeters: round2(zone.areaSqMeters),
      center,
      bounds: zone.bounds
        ? { width: round2(zone.bounds.width), depth: round2(zone.bounds.depth) }
        : null,
    };
  });
  return {
    levels: levels.map((level) => ({
      id: level.id,
      name: level.name,
      floorIndex: level.floorIndex,
      role: level.role,
    })),
    counts: summary.counts ?? null,
    zones,
  };
}

function parseUsage(raw) {
  return {
    promptTokens: Number(raw?.prompt_tokens ?? raw?.promptTokens ?? 0) || 0,
    completionTokens: Number(raw?.completion_tokens ?? raw?.completionTokens ?? 0) || 0,
    totalTokens:
      Number(
        raw?.total_tokens ??
          raw?.totalTokens ??
          (Number(raw?.prompt_tokens ?? 0) + Number(raw?.completion_tokens ?? 0)),
      ) || 0,
  };
}

function addUsage(usage, delta) {
  usage.promptTokens += delta.promptTokens;
  usage.completionTokens += delta.completionTokens;
  usage.totalTokens += delta.totalTokens;
}

function emptyUsage(model) {
  return {
    promptTokens: 0,
    completionTokens: 0,
    totalTokens: 0,
    calls: 0,
    latencyMs: 0,
    model: model || '',
  };
}

function normalizeContent(content) {
  if (typeof content === 'string') {
    return content;
  }
  if (Array.isArray(content)) {
    return content
      .map((part) => (typeof part === 'string' ? part : part?.text ?? ''))
      .join('');
  }
  if (content == null) {
    return '';
  }
  return String(content);
}

async function requestLlm(llm, messages, tools, timeoutMs) {
  const endpoint = normalizeChatEndpoint(llm.baseUrl);
  if (!endpoint) {
    throw stageError('config', '大模型 API 地址为空，请先在 AI 助手设置中配置');
  }
  const controller = new AbortController();
  const timer = setTimeout(() => controller.abort(), timeoutMs);
  const startedAt = Date.now();
  try {
    const headers = { 'Content-Type': 'application/json' };
    if (llm.apiKey) {
      headers.Authorization = `Bearer ${llm.apiKey}`;
    }
    const response = await fetch(endpoint, {
      method: 'POST',
      headers,
      body: JSON.stringify({
        model: llm.model,
        messages,
        tools,
        tool_choice: 'auto',
        temperature: 0.2,
        stream: false,
      }),
      signal: controller.signal,
    });
    const raw = await response.text();
    if (!response.ok) {
      let detail = raw.slice(0, 600);
      try {
        const parsed = JSON.parse(raw);
        detail = parsed?.error?.message || parsed?.message || detail;
      } catch {
        // 保留原始文本
      }
      const hint =
        response.status === 401
          ? '（请检查 API Key）'
          : response.status === 404
            ? '（请检查 API 地址与模型名称）'
            : '';
      throw stageError(
        'llm',
        `大模型接口返回 HTTP ${response.status}${hint}：${singleLine(detail).slice(0, 400)}`,
        response.status,
      );
    }
    let payload;
    try {
      payload = JSON.parse(raw);
    } catch {
      throw stageError('llm', `大模型接口返回了非 JSON 内容：${singleLine(raw).slice(0, 200)}`);
    }
    const message = payload?.choices?.[0]?.message;
    if (!message || typeof message !== 'object') {
      throw stageError(
        'llm',
        `大模型响应缺少 choices[0].message：${singleLine(raw).slice(0, 200)}`,
      );
    }
    return {
      message,
      usage: parseUsage(payload.usage),
      latencyMs: Date.now() - startedAt,
    };
  } catch (error) {
    if (error instanceof StageError) {
      throw error;
    }
    if (error?.name === 'AbortError') {
      throw stageError('llm', `大模型请求超时（${Math.round(timeoutMs / 1000)} 秒），请稍后重试`);
    }
    const cause = error?.cause?.message || error?.message || String(error);
    throw stageError('llm', `无法连接大模型接口：${singleLine(cause).slice(0, 300)}`);
  } finally {
    clearTimeout(timer);
  }
}

function summarizeToolResult(text, ok) {
  if (!ok) {
    const parsed = parseJson(text);
    const raw = parsed?.error || parsed?.message || text || '未知错误';
    return `失败：${singleLine(raw).slice(0, MAX_TRACE_SUMMARY_CHARS)}`;
  }
  return singleLine(text).slice(0, MAX_TRACE_SUMMARY_CHARS);
}

function describeDestructiveCall(name, args) {
  if (name === 'delete_node') {
    return `删除节点 ${args?.id ?? '（未知）'} 及其附属内容`;
  }
  if (name === 'apply_patch') {
    const ids = (Array.isArray(args?.patches) ? args.patches : [])
      .filter((patch) => patch?.op === 'delete')
      .map((patch) => patch.id)
      .filter(Boolean)
      .slice(0, 6);
    return ids.length
      ? `批量删除节点：${ids.join('、')}`
      : '批量修改中包含删除操作';
  }
  if (name === 'clear_scene') {
    return '清空整个场景';
  }
  if (name === 'delete_zone') {
    return `删除房间 ${args?.id ?? args?.zoneId ?? ''}`.trim();
  }
  if (name === 'merge_zones') {
    return '合并房间并移除两个房间之间的分隔';
  }
  return `执行破坏性操作 ${name}`;
}

export async function runAgentTurn(request) {
  const pascalHome = path.resolve(String(request?.pascalHome ?? ''));
  const dataDir = path.resolve(String(request?.dataDir ?? path.join(pascalHome, 'data')));
  const pascalProjectId = String(request?.pascalProjectId ?? '').trim();
  const projectName = String(request?.projectName ?? '').trim();
  const llm = request?.llm ?? {};
  const userMessage = String(request?.userMessage ?? '').trim();
  const resume = request?.resume ?? null;
  const maxIterations = Math.max(
    1,
    Math.min(20, Number(request?.maxIterations ?? DEFAULT_MAX_ITERATIONS) || DEFAULT_MAX_ITERATIONS),
  );
  const llmTimeoutMs = Math.max(
    5000,
    Math.min(180000, Number(llm.timeoutMs ?? DEFAULT_LLM_TIMEOUT_MS) || DEFAULT_LLM_TIMEOUT_MS),
  );

  if (!pascalProjectId) {
    throw stageError('input', '缺少 Pascal 项目 ID');
  }
  if (!resume && !userMessage) {
    throw stageError('input', '请输入修改需求');
  }
  if (!llm.baseUrl || !llm.model) {
    throw stageError('config', '尚未配置大模型 API 地址或模型名称');
  }

  const resumeState = resume?.state ?? null;
  const userPrompt = resumeState ? String(resumeState.userPrompt ?? '') : userMessage;
  const conversation = resumeState
    ? structuredClone(resumeState.conversation ?? [])
    : [
        ...((request.messages ?? [])
          .filter((item) => item && (item.role === 'user' || item.role === 'assistant'))
          .map((item) => ({ role: item.role, content: String(item.content ?? '') }))),
        { role: 'user', content: userMessage },
      ];
  const trace = resumeState ? structuredClone(resumeState.trace ?? []) : [];
  const usage = resumeState ? { ...emptyUsage(llm.model), ...(resumeState.usage ?? {}) } : emptyUsage(llm.model);
  usage.model = llm.model;
  let sceneChanged = Boolean(resumeState?.sceneChanged);
  let iterations = Number(resumeState?.iterations ?? 0) || 0;
  let mutationCount = Number(resumeState?.mutationCount ?? 0) || 0;
  let verifiedAtMutation = Number(resumeState?.verifiedAtMutation ?? 0) || 0;
  let pendingToolCalls = Array.isArray(resumeState?.remainingToolCalls)
    ? structuredClone(resumeState.remainingToolCalls)
    : [];
  let approvalMode = Boolean(resume?.approve) && pendingToolCalls.length > 0;

  const mcpBin = process.env.PASCAL_MCP_BIN || DEFAULT_MCP_BIN;
  const transport = new StdioClientTransport({
    command: process.execPath,
    args: [mcpBin, '--stdio'],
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
  const client = new Client({ name: 'clientpc-ai-sidecar', version: '0.1.0' });

  try {
    try {
      await client.connect(transport);
    } catch (error) {
      throw stageError(
        'mcp',
        `无法启动 Pascal MCP：${error instanceof Error ? error.message : String(error)}`,
      );
    }

    const loaded = await callMcp(client, 'load_scene', { id: pascalProjectId });
    if (!loaded.ok) {
      const parsed = parseJson(loaded.text);
      const detail = parsed?.error || parsed?.message || loaded.text || '未知错误';
      throw stageError(
        'mcp',
        `无法加载 Pascal 场景（${pascalProjectId}）：${singleLine(detail).slice(0, 300)}。请先点击“Pascal 灰模”初始化场景。`,
      );
    }

    let mcpTools;
    try {
      const listed = await client.listTools();
      mcpTools = listed.tools ?? [];
    } catch (error) {
      throw stageError(
        'mcp',
        `读取 Pascal MCP 工具列表失败：${error instanceof Error ? error.message : String(error)}`,
      );
    }
    const toolMap = new Map(mcpTools.map((tool) => [tool.name, tool]));
    const toolDefinitions = buildToolDefinitions(mcpTools);
    if (toolDefinitions.length === 0) {
      throw stageError('mcp', 'Pascal MCP 没有提供可用的场景工具');
    }

    // 每轮对话重新记录设计简报，解锁家具目录 / add_object 等布置工具。
    const briefStarted = Date.now();
    const briefResult = await callMcp(client, 'design_brief', buildAutoDesignBrief(userPrompt));
    if (!resumeState) {
      trace.push({
        name: 'design_brief',
        arguments: '{"source":"catalog"}',
        ok: briefResult.ok,
        summary: briefResult.ok
          ? '准备设计简报（解锁家具与物品布置）'
          : summarizeToolResult(briefResult.text, false),
        durationMs: Date.now() - briefStarted,
      });
    }
    if (!briefResult.ok) {
      process.stderr.write(`[ai-edit] design_brief 未通过：${briefResult.text.slice(0, 400)}\n`);
    }

    const sceneSummary = await readSceneSummary(client);
    const systemPrompt = buildSystemPrompt({ projectName, pascalProjectId, sceneSummary });

    const recordTrace = (name, args, ok, text, startedAt) => {
      let argumentText;
      try {
        argumentText = truncateText(JSON.stringify(args ?? {}), MAX_TOOL_ARGUMENT_CHARS);
      } catch {
        argumentText = String(args ?? '').slice(0, MAX_TOOL_ARGUMENT_CHARS);
      }
      const entry = {
        name,
        arguments: argumentText,
        ok,
        summary: summarizeToolResult(text, ok),
        durationMs: Math.max(0, Date.now() - startedAt),
      };
      trace.push(entry);
      return entry;
    };

    const executeToolCall = async (toolCall) => {
      const name = toolCall?.function?.name || '';
      const rawArguments = toolCall?.function?.arguments ?? '{}';
      let args = {};
      let argsValid = true;
      try {
        if (typeof rawArguments === 'string') {
          args = rawArguments.trim() ? JSON.parse(rawArguments) : {};
        } else if (rawArguments && typeof rawArguments === 'object') {
          args = rawArguments;
        }
      } catch {
        args = {};
        argsValid = false;
      }
      const startedAt = Date.now();
      if (!argsValid) {
        const text = JSON.stringify({
          ok: false,
          error: 'invalid_arguments',
          message: '工具参数不是合法的 JSON，请检查后重试',
        });
        recordTrace(name, { raw: String(rawArguments).slice(0, 400) }, false, text, startedAt);
        return { name, args, ok: false, text, entry: trace[trace.length - 1] };
      }
      if (!name || !toolMap.has(name)) {
        const text = JSON.stringify({
          ok: false,
          error: 'tool_not_available',
          message: `工具 ${name || '（空）'} 不在可用列表内`,
        });
        recordTrace(name, args, false, text, startedAt);
        return { name, args, ok: false, text, entry: trace[trace.length - 1] };
      }
      const result = await callMcp(client, name, args);
      const entry = recordTrace(name, args, result.ok, result.text, startedAt);
      if (result.ok && !READ_ONLY_TOOLS.has(name)) {
        sceneChanged = true;
        mutationCount += 1;
      }
      if (result.ok && name === 'verify_scene') {
        verifiedAtMutation = mutationCount;
      }
      void entry;
      return { name, args, ok: result.ok, text: result.text, entry };
    };

    let reply = '';
    try {
      let finished = false;
      while (!finished) {
        if (pendingToolCalls.length === 0) {
          if (iterations >= maxIterations) {
            reply =
              '已达到单次修改的最大工具调用轮数，修改可能尚未全部完成。请检查场景或继续发送指令完善。';
            break;
          }
          iterations += 1;
          const llmResult = await requestLlm(
            llm,
            [{ role: 'system', content: systemPrompt }, ...conversation],
            toolDefinitions,
            llmTimeoutMs,
          );
          usage.calls += 1;
          usage.latencyMs += llmResult.latencyMs;
          addUsage(usage, llmResult.usage);
          const assistantMessage = llmResult.message;
          const assistantContent = normalizeContent(assistantMessage.content);
          const toolCalls = Array.isArray(assistantMessage.tool_calls)
            ? assistantMessage.tool_calls.filter((call) => call?.function?.name)
            : [];
          if (toolCalls.length === 0) {
            reply = assistantContent.trim() || '大模型没有返回文字说明。';
            break;
          }
          const assistantEntry = {
            role: 'assistant',
            content: assistantContent || null,
            tool_calls: toolCalls,
          };
          if (typeof assistantMessage.reasoning_content === 'string') {
            assistantEntry.reasoning_content = assistantMessage.reasoning_content;
          }
          conversation.push(assistantEntry);
          pendingToolCalls = toolCalls;
          approvalMode = false;
        }

        if (approvalMode) {
          // 用户已确认本批剩余的破坏性操作，全部执行。
          while (pendingToolCalls.length > 0) {
            const call = pendingToolCalls.shift();
            const { name, args, ok, text } = await executeToolCall(call);
            if (ok && !READ_ONLY_TOOLS.has(name) && name === 'verify_scene') {
              verifiedAtMutation = mutationCount;
            }
            conversation.push({
              role: 'tool',
              tool_call_id: call.id || call.function?.name || `call_${trace.length}`,
              content: truncateText(text, MAX_TOOL_RESULT_CHARS),
            });
          }
          approvalMode = false;
          continue;
        }

        if (resume && resume.approve === false && pendingToolCalls.length > 0) {
          // 用户拒绝：本批剩余调用全部不执行，把拒绝结果反馈给大模型让它调整或收尾。
          while (pendingToolCalls.length > 0) {
            const call = pendingToolCalls.shift();
            const name = call?.function?.name || '';
            let args = {};
            try {
              const raw = call?.function?.arguments ?? '{}';
              args = typeof raw === 'string' ? (raw.trim() ? JSON.parse(raw) : {}) : raw || {};
            } catch {
              args = {};
            }
            recordTrace(name, args, false, '用户已拒绝，未执行该操作', Date.now());
            conversation.push({
              role: 'tool',
              tool_call_id: call.id || name || `call_${trace.length}`,
              content: JSON.stringify({
                ok: false,
                cancelled: true,
                error: 'user_denied',
                message:
                  '用户拒绝执行该操作。请不要执行它；如果可行，请改用非破坏性方案，或向用户说明已取消。',
              }),
            });
          }
          continue;
        }

        // 顺序处理本批工具调用；遇到破坏性操作暂停并返回确认状态。
        while (pendingToolCalls.length > 0) {
          const nextCall = pendingToolCalls[0];
          const nextName = nextCall?.function?.name || '';
          let nextArgs = {};
          try {
            const raw = nextCall?.function?.arguments ?? '{}';
            nextArgs = typeof raw === 'string' ? (raw.trim() ? JSON.parse(raw) : {}) : raw || {};
          } catch {
            nextArgs = null; // 参数非法时交给 executeToolCall 返回错误，不按破坏性操作拦截
          }
          if (nextArgs && isDestructiveCall(nextName, nextArgs)) {
            const pendingCalls = pendingToolCalls
              .map((call) => {
                let args = {};
                try {
                  const raw = call?.function?.arguments ?? '{}';
                  args = typeof raw === 'string' ? (raw.trim() ? JSON.parse(raw) : {}) : raw || {};
                } catch {
                  args = {};
                }
                return { call, name: call?.function?.name || '', args };
              })
              .filter((item) => isDestructiveCall(item.name, item.args))
              .map((item) => ({
                name: item.name,
                arguments: truncateText(JSON.stringify(item.args ?? {}), 1000),
                description: describeDestructiveCall(item.name, item.args),
              }));
            return {
              success: true,
              status: 'confirm_required',
              pending: {
                message: `大模型请求执行破坏性操作，需要你确认后才会执行：${pendingCalls
                  .map((item) => item.description)
                  .join('；')}`,
                calls: pendingCalls,
              },
              state: {
                conversation,
                remainingToolCalls: pendingToolCalls,
                trace,
                usage,
                sceneChanged,
                iterations,
                userPrompt,
                mutationCount,
                verifiedAtMutation,
              },
              trace,
              usage,
              sceneChanged,
              iterations,
            };
          }

          const call = pendingToolCalls.shift();
          const { name, args, ok, text } = await executeToolCall(call);
          if (ok && name === 'verify_scene') {
            verifiedAtMutation = mutationCount;
          }
          void name;
          void args;
          conversation.push({
            role: 'tool',
            tool_call_id: call.id || call.function?.name || `call_${trace.length}`,
            content: truncateText(text, MAX_TOOL_RESULT_CHARS),
          });
        }
      }
    } catch (error) {
      // 大模型/网络等致命失败：尽力撤销本轮已成功的修改，回到修改前状态。
      if (mutationCount > 0) {
        const undone = await callMcp(client, 'undo', { steps: mutationCount });
        const note = undone.ok ? '已回滚本轮修改' : '自动回滚失败，请手动检查场景';
        process.stderr.write(`[ai-edit] ${note}：${undone.text.slice(0, 200)}\n`);
        if (error instanceof StageError) {
          throw stageError(error.stage, `${error.message}（${note}）`, error.status);
        }
        if (error instanceof Error) {
          error.message = `${error.message}（${note}）`;
        }
      }
      throw error;
    }

    // 保证修改后执行过场景校验。
    if (sceneChanged && mutationCount > verifiedAtMutation) {
      const startedAt = Date.now();
      const verified = await callMcp(client, 'verify_scene', {});
      const verifyTrace = recordTrace('verify_scene', {}, verified.ok, verified.text, startedAt);
      const parsedVerify = parseJson(verified.text);
      if (parsedVerify) {
        const issues = Array.isArray(parsedVerify.issues) ? parsedVerify.issues : [];
        const errors = issues.filter((issue) => issue?.severity === 'error');
        if (parsedVerify.valid === false || errors.length > 0) {
          const summary = singleLine(
            errors
              .slice(0, 3)
              .map((issue) => issue?.message || issue?.type)
              .join('；'),
          );
          if (summary) {
            reply = `${reply}\n\n[场景校验] ${summary}`;
          }
        }
      }
      void verifyTrace;
    }

    return {
      success: true,
      status: 'done',
      reply,
      trace,
      usage,
      sceneChanged,
      iterations,
    };
  } finally {
    await client.close().catch(() => {});
  }
}

function writeOutput(payload) {
  return new Promise((resolve) => {
    process.stdout.write(`${JSON.stringify(payload)}\n`, () => resolve());
  });
}

async function main() {
  const { values } = parseArgs({
    options: {
      stdin: { type: 'boolean', default: false },
      request: { type: 'string' },
    },
  });

  let raw;
  try {
    if (values.stdin) {
      raw = fs.readFileSync(0, 'utf8');
    } else if (values.request) {
      raw = fs.readFileSync(path.resolve(values.request), 'utf8');
    } else {
      throw stageError('input', '缺少请求参数（--stdin 或 --request）');
    }
    const request = JSON.parse(raw);
    const result = await runAgentTurn(request);
    await writeOutput(result);
    process.exit(0);
  } catch (error) {
    if (error instanceof StageError) {
      await writeOutput({ success: false, stage: error.stage, message: error.message });
    } else {
      process.stderr.write(
        `[ai-edit] 未处理异常：${error instanceof Error ? error.stack || error.message : String(error)}\n`,
      );
      await writeOutput({
        success: false,
        stage: 'internal',
        message: `AI 修改失败：${error instanceof Error ? error.message : String(error)}`,
      });
    }
    process.exit(1);
  }
}

const invokedDirectly =
  process.argv[1] && path.resolve(process.argv[1]) === path.resolve(__filename);
if (invokedDirectly) {
  main();
}
