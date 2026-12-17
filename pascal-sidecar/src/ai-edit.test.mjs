import test from 'node:test';
import assert from 'node:assert/strict';

import {
  buildAutoDesignBrief,
  buildSystemPrompt,
  buildToolDefinitions,
  isDestructiveCall,
  normalizeChatEndpoint,
  trimSchema,
  truncateText,
} from './ai-edit.mjs';

test('normalizeChatEndpoint appends /chat/completions only when needed', () => {
  assert.equal(
    normalizeChatEndpoint('https://api.deepseek.com/v1/'),
    'https://api.deepseek.com/v1/chat/completions',
  );
  assert.equal(
    normalizeChatEndpoint('https://api.deepseek.com/v1/chat/completions'),
    'https://api.deepseek.com/v1/chat/completions',
  );
  assert.equal(normalizeChatEndpoint('  '), '');
});

test('isDestructiveCall detects delete tools and apply_patch delete ops', () => {
  assert.equal(isDestructiveCall('delete_node', { id: 'wall_1' }), true);
  assert.equal(isDestructiveCall('apply_patch', { patches: [{ op: 'delete', id: 'x' }] }), true);
  assert.equal(
    isDestructiveCall('apply_patch', { patches: [{ op: 'update', id: 'x', data: {} }] }),
    false,
  );
  assert.equal(isDestructiveCall('place_items', { items: [] }), false);
  assert.equal(isDestructiveCall('', {}), false);
});

test('buildToolDefinitions keeps allowlisted tools and trims verbose descriptions', () => {
  const tools = [
    {
      name: 'place_items',
      description: 'x'.repeat(2000),
      inputSchema: {
        $schema: 'http://json-schema.org/draft/2020-12/schema',
        type: 'object',
        properties: {
          items: { type: 'array', description: 'y'.repeat(900) },
        },
      },
    },
    { name: 'export_glb', description: 'not allowed', inputSchema: { type: 'object' } },
  ];
  const definitions = buildToolDefinitions(tools);
  assert.equal(definitions.length, 1);
  assert.equal(definitions[0].type, 'function');
  assert.equal(definitions[0].function.name, 'place_items');
  assert.ok(definitions[0].function.description.length < 1000);
  assert.equal(definitions[0].function.parameters.$schema, undefined);
  assert.ok(definitions[0].function.parameters.properties.items.description.length < 400);
});

test('trimSchema keeps nested schema shape', () => {
  const trimmed = trimSchema(
    {
      type: 'object',
      properties: {
        zoneId: { type: 'string', description: 'a'.repeat(500) },
        patch: { type: 'object', properties: { name: { type: ['string', 'null'] } } },
      },
      required: ['zoneId'],
    },
    50,
  );
  assert.equal(trimmed.properties.zoneId.description.length, 51);
  assert.deepEqual(trimmed.required, ['zoneId']);
  assert.deepEqual(trimmed.properties.patch.properties.name.type, ['string', 'null']);
});

test('buildAutoDesignBrief satisfies Pascal design_brief constraints', () => {
  const brief = buildAutoDesignBrief('在客厅放一个三人沙发并换木地板');
  assert.equal(brief.source, 'catalog');
  assert.match(brief.sourceQuote, /catalog/i);
  assert.equal(brief.axes.action.kind, 'bounded');
  assert.equal(brief.axes.pieces.extent, 'minimum');
  assert.equal(brief.axes.action.quote, '在客厅放一个三人沙发并换木地板');
  const namedLayers = Object.values(brief.beyond).filter((layer) =>
    Array.isArray(layer) ? layer.length > 0 : false,
  );
  assert.ok(namedLayers.length >= 6);
  const longPrompt = buildAutoDesignBrief('长'.repeat(400));
  assert.equal(longPrompt.axes.action.quote.length, 280);
});

test('buildSystemPrompt includes project and summary context', () => {
  const prompt = buildSystemPrompt({
    projectName: '我的家',
    pascalProjectId: 'fps-p1-abc',
    sceneSummary: { counts: { zones: 3 } },
  });
  assert.match(prompt, /家装设计助手/);
  assert.match(prompt, /我的家/);
  assert.match(prompt, /fps-p1-abc/);
  assert.match(prompt, /"zones":3/);
  assert.match(prompt, /verify_scene/);
  assert.match(prompt, /design_brief|破坏性操作/);
});

test('truncateText appends a note when text is too long', () => {
  assert.equal(truncateText('hello', 10), 'hello');
  const cut = truncateText('a'.repeat(30), 10);
  assert.ok(cut.startsWith('a'.repeat(10)));
  assert.match(cut, /截断/);
  assert.match(cut, /30/);
});
