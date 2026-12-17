<script setup lang="ts">
import { nextTick, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'
import {
  clearAiChat,
  confirmAiPending,
  getAiChatState,
  getAiConfig,
  saveAiConfig,
  sendAiMessage,
} from '../api/ai'
import type {
  AiChatMessage,
  AiChatResult,
  AiConfig,
  AiPending,
  AiUsageSummary,
} from '../api/ai'
import { errorMessage } from '../utils/error'

const props = defineProps<{ projectId: string }>()
const emit = defineEmits<{ (event: 'scene-changed'): void }>()

const open = ref(false)
const configOpen = ref(false)
const config = ref<AiConfig | null>(null)
const configForm = reactive({
  baseUrl: 'https://api.deepseek.com/v1',
  model: 'deepseek-chat',
  apiKey: '',
})
const savingConfig = ref(false)
const configError = ref('')
const configNotice = ref('')

const messages = ref<AiChatMessage[]>([])
const pending = ref<AiPending | null>(null)
const usageSummary = ref<AiUsageSummary>({
  calls: 0,
  promptTokens: 0,
  completionTokens: 0,
  totalTokens: 0,
})
const input = ref('')
const sending = ref(false)
const confirming = ref(false)
const error = ref('')
const sceneNotice = ref('')
const chatLog = ref<HTMLDivElement | null>(null)
const inputRef = ref<HTMLTextAreaElement | null>(null)
let sceneNoticeTimer: number | undefined

const presets = [
  { label: 'DeepSeek', baseUrl: 'https://api.deepseek.com/v1', model: 'deepseek-chat' },
  {
    label: '通义千问',
    baseUrl: 'https://dashscope.aliyuncs.com/compatible-mode/v1',
    model: 'qwen-plus',
  },
  { label: 'OpenAI', baseUrl: 'https://api.openai.com/v1', model: 'gpt-4o-mini' },
  { label: 'Ollama 本地', baseUrl: 'http://127.0.0.1:11434/v1', model: 'qwen2.5:7b' },
]

const suggestions = [
  '在客厅放一个三人沙发',
  '给所有房间换成木地板',
  '把主卧墙面刷成浅灰色',
  '在厨房和餐厅之间开一个门洞',
]

onMounted(() => {
  void loadConfig()
  void loadState()
})

onBeforeUnmount(() => {
  if (sceneNoticeTimer) {
    window.clearTimeout(sceneNoticeTimer)
    sceneNoticeTimer = undefined
  }
})

watch(
  () => props.projectId,
  () => {
    messages.value = []
    pending.value = null
    error.value = ''
    sceneNotice.value = ''
    void loadState()
  },
)

watch(
  [() => messages.value.length, () => pending.value?.id, open],
  async () => {
    await nextTick()
    if (chatLog.value) {
      chatLog.value.scrollTop = chatLog.value.scrollHeight
    }
  },
)

async function loadConfig() {
  try {
    const loaded = await getAiConfig()
    config.value = loaded
    configForm.baseUrl = loaded.baseUrl || configForm.baseUrl
    configForm.model = loaded.model || configForm.model
  } catch (e) {
    configError.value = errorMessage(e)
  }
}

async function loadState() {
  if (!props.projectId) {
    return
  }
  try {
    const state = await getAiChatState(props.projectId)
    messages.value = state.messages ?? []
    pending.value = state.pending ?? null
    usageSummary.value = state.usage ?? usageSummary.value
  } catch (e) {
    error.value = errorMessage(e)
  }
}

async function openPanel() {
  open.value = true
  error.value = ''
  await Promise.all([loadConfig(), loadState()])
  if (config.value && !config.value.configured) {
    configOpen.value = true
  }
}

function toggleConfig() {
  configOpen.value = !configOpen.value
  configError.value = ''
  configNotice.value = ''
}

function applyPreset(preset: { baseUrl: string; model: string }) {
  configForm.baseUrl = preset.baseUrl
  configForm.model = preset.model
  configNotice.value = ''
  configError.value = ''
}

async function saveConfig(clearKey = false) {
  if (savingConfig.value) {
    return
  }
  const baseUrl = configForm.baseUrl.trim()
  const model = configForm.model.trim()
  if (!baseUrl || !model) {
    configError.value = '请填写 API 地址和模型名称'
    return
  }
  savingConfig.value = true
  configError.value = ''
  configNotice.value = ''
  try {
    const saved = await saveAiConfig({
      baseUrl,
      model,
      apiKey: clearKey ? null : configForm.apiKey.trim() || null,
      clearApiKey: clearKey,
    })
    config.value = saved
    configForm.baseUrl = saved.baseUrl
    configForm.model = saved.model
    configForm.apiKey = ''
    configNotice.value = clearKey ? '已清除保存的 API Key' : '配置已保存'
    if (saved.configured) {
      configOpen.value = false
    }
  } catch (e) {
    configError.value = errorMessage(e)
  } finally {
    savingConfig.value = false
  }
}

function useSuggestion(text: string) {
  input.value = text
  void nextTick(() => inputRef.value?.focus())
}

async function send() {
  const text = input.value.trim()
  if (!text || sending.value || confirming.value || pending.value) {
    return
  }
  if (!config.value?.configured) {
    configOpen.value = true
    error.value = '请先配置大模型 API'
    return
  }
  sending.value = true
  error.value = ''
  sceneNotice.value = ''
  try {
    const result = await sendAiMessage(props.projectId, text)
    applyResult(result)
    input.value = ''
  } catch (e) {
    error.value = errorMessage(e)
  } finally {
    sending.value = false
  }
}

async function confirmPending(approve: boolean) {
  if (confirming.value) {
    return
  }
  confirming.value = true
  error.value = ''
  try {
    const result = await confirmAiPending(props.projectId, approve)
    applyResult(result)
  } catch (e) {
    error.value = errorMessage(e)
  } finally {
    confirming.value = false
  }
}

function applyResult(result: AiChatResult) {
  messages.value = result.messages ?? []
  pending.value = result.pending ?? null
  usageSummary.value = result.usageSummary ?? usageSummary.value
  if (result.sceneChanged) {
    emit('scene-changed')
    sceneNotice.value = '场景已修改：Pascal 编辑器会自动同步；点击“生成 3D 效果”更新 GLB 后再发布。'
    if (sceneNoticeTimer) {
      window.clearTimeout(sceneNoticeTimer)
    }
    sceneNoticeTimer = window.setTimeout(() => {
      sceneNotice.value = ''
      sceneNoticeTimer = undefined
    }, 9000)
  }
}

async function clearChat() {
  if (sending.value || confirming.value) {
    return
  }
  try {
    const state = await clearAiChat(props.projectId)
    messages.value = state.messages ?? []
    pending.value = state.pending ?? null
    usageSummary.value = state.usage ?? usageSummary.value
    error.value = ''
    sceneNotice.value = ''
  } catch (e) {
    error.value = errorMessage(e)
  }
}

function onInputKeydown(event: KeyboardEvent) {
  if (event.isComposing) {
    return
  }
  if (event.key === 'Enter' && !event.shiftKey) {
    event.preventDefault()
    void send()
  }
}

function formatTime(value: number): string {
  if (!value) {
    return ''
  }
  return new Date(value).toLocaleTimeString([], { hour: '2-digit', minute: '2-digit' })
}

function formatNumber(value: number): string {
  return Number(value || 0).toLocaleString()
}
</script>

<template>
  <div class="ai-assistant" data-native-shortcuts>
    <button v-if="!open" class="ai-fab" type="button" @click="openPanel">
      <span class="ai-fab-dot" :class="{ ready: config?.configured }"></span>
      AI 设计助手
    </button>

    <section v-else class="ai-panel">
      <header class="ai-header">
        <div class="ai-title">
          <strong>AI 家装设计</strong>
          <span class="ai-badge">MCP + 大模型</span>
        </div>
        <div class="ai-header-actions">
          <span class="ai-status" :class="{ ready: config?.configured }">
            {{ config?.configured ? config.model : '未配置模型' }}
          </span>
          <button
            class="ai-icon-button"
            :class="{ active: configOpen }"
            type="button"
            title="大模型设置"
            @click="toggleConfig"
          >
            设置
          </button>
          <button class="ai-icon-button" type="button" title="收起" @click="open = false">
            收起
          </button>
        </div>
      </header>

      <div v-if="configOpen" class="ai-config">
        <div class="ai-presets">
          <button
            v-for="preset in presets"
            :key="preset.label"
            type="button"
            class="ai-preset"
            @click="applyPreset(preset)"
          >
            {{ preset.label }}
          </button>
        </div>
        <label class="ai-field">
          <span>API 地址（OpenAI 兼容）</span>
          <input v-model="configForm.baseUrl" type="text" placeholder="https://api.deepseek.com/v1" />
        </label>
        <label class="ai-field">
          <span>模型名称</span>
          <input v-model="configForm.model" type="text" placeholder="deepseek-chat" />
        </label>
        <label class="ai-field">
          <span>
            API Key
            <small v-if="config?.hasApiKey">当前已保存：{{ config.apiKeyHint || '已配置' }}（留空保持不变）</small>
            <small v-else>本地 Ollama 地址可不填 Key</small>
          </span>
          <input
            v-model="configForm.apiKey"
            type="password"
            autocomplete="off"
            placeholder="输入新的 API Key"
            @keydown.stop
          />
        </label>
        <p class="ai-hint">
          配置仅保存在本机 <code>data/ai-config.json</code>，API Key 不会返回浏览器；也可用服务器环境变量
          <code>DEEPSEEK_API_KEY</code> 提供。
        </p>
        <p v-if="configNotice" class="ai-config-notice">{{ configNotice }}</p>
        <p v-if="configError" class="ai-config-error">{{ configError }}</p>
        <div class="ai-config-actions">
          <button class="ai-primary" type="button" :disabled="savingConfig" @click="saveConfig(false)">
            {{ savingConfig ? '保存中...' : '保存配置' }}
          </button>
          <button
            v-if="config?.hasApiKey"
            class="ai-text-button"
            type="button"
            :disabled="savingConfig"
            @click="saveConfig(true)"
          >
            清除已保存 Key
          </button>
          <button class="ai-text-button" type="button" @click="configOpen = false">收起设置</button>
        </div>
      </div>

      <div v-if="sceneNotice" class="ai-scene-notice">{{ sceneNotice }}</div>

      <div ref="chatLog" class="ai-messages">
        <div v-if="!messages.length && !pending" class="ai-empty">
          <p>用自然语言描述家装需求，大模型会通过 Pascal MCP 工具直接修改当前 3D 场景。</p>
          <p v-if="config && !config.configured" class="ai-empty-warn">
            尚未配置大模型 API，请先点击右上角“设置”填写 API 地址、模型和 Key。
          </p>
          <div class="ai-suggestions">
            <button
              v-for="suggestion in suggestions"
              :key="suggestion"
              type="button"
              class="ai-suggestion"
              @click="useSuggestion(suggestion)"
            >
              {{ suggestion }}
            </button>
          </div>
        </div>

        <div v-for="(message, index) in messages" :key="index" class="ai-message" :class="message.role">
          <div class="ai-message-meta">
            <span>{{ message.role === 'user' ? '你' : 'AI 助手' }}</span>
            <span v-if="message.createdAt">{{ formatTime(message.createdAt) }}</span>
          </div>
          <div class="ai-message-content">{{ message.content }}</div>
          <details
            v-if="message.role === 'assistant' && message.toolCalls && message.toolCalls.length"
            class="ai-trace"
          >
            <summary>工具调用（{{ message.toolCalls.length }} 次）</summary>
            <ul>
              <li
                v-for="(call, callIndex) in message.toolCalls"
                :key="callIndex"
                :class="{ failed: !call.ok }"
              >
                <div class="ai-trace-head">
                  <span class="ai-trace-name">{{ call.name }}</span>
                  <span class="ai-trace-status">
                    {{ call.ok ? '成功' : '失败' }} · {{ call.durationMs }}ms
                  </span>
                </div>
                <div class="ai-trace-summary">{{ call.summary }}</div>
                <code v-if="call.arguments && call.arguments !== '{}'" class="ai-trace-args">
                  {{ call.arguments }}
                </code>
              </li>
            </ul>
          </details>
          <div v-if="message.role === 'assistant' && message.usage" class="ai-message-usage">
            模型 {{ message.usage.model || '未知' }} · 调用 {{ message.usage.calls }} 次 ·
            {{ formatNumber(message.usage.totalTokens) }} tokens
          </div>
        </div>

        <div v-if="sending || confirming" class="ai-message assistant pending">
          <div class="ai-message-content">正在调用大模型与 Pascal MCP 工具...</div>
        </div>

        <div v-if="pending" class="ai-confirm">
          <div class="ai-confirm-title">需要确认破坏性操作</div>
          <p>{{ pending.message }}</p>
          <ul>
            <li v-for="(call, callIndex) in pending.calls" :key="callIndex">
              <strong>{{ call.description }}</strong>
              <code>{{ call.name }} {{ call.arguments }}</code>
            </li>
          </ul>
          <div class="ai-confirm-actions">
            <button
              class="ai-danger"
              type="button"
              :disabled="confirming"
              @click="confirmPending(true)"
            >
              {{ confirming ? '执行中...' : '确认执行' }}
            </button>
            <button
              class="ai-secondary"
              type="button"
              :disabled="confirming"
              @click="confirmPending(false)"
            >
              取消
            </button>
          </div>
        </div>
      </div>

      <div class="ai-footer">
        <div v-if="usageSummary.totalTokens > 0 || usageSummary.calls > 0" class="ai-usage">
          <span>
            累计 {{ usageSummary.calls }} 次模型调用 ·
            {{ formatNumber(usageSummary.totalTokens) }} tokens（输入
            {{ formatNumber(usageSummary.promptTokens) }} / 输出
            {{ formatNumber(usageSummary.completionTokens) }}）
          </span>
          <button class="ai-text-button" type="button" :disabled="sending || confirming" @click="clearChat">
            清空对话
          </button>
        </div>
        <p v-if="error" class="ai-error">{{ error }}</p>
        <div class="ai-input-row">
          <textarea
            ref="inputRef"
            v-model="input"
            rows="2"
            :disabled="sending || confirming || !!pending"
            :placeholder="
              pending
                ? '请先确认或取消上方操作'
                : config?.configured
                  ? '描述你想怎么改造，例如：在客厅靠窗放一个三人沙发'
                  : '请先配置大模型 API'
            "
            @keydown="onInputKeydown"
          ></textarea>
          <button
            class="ai-primary ai-send"
            type="button"
            :disabled="sending || confirming || !input.trim() || !!pending"
            @click="send"
          >
            {{ sending ? '生成中...' : '发送' }}
          </button>
        </div>
      </div>
    </section>
  </div>
</template>

<style scoped>
.ai-assistant {
  position: fixed;
  right: 18px;
  bottom: 18px;
  z-index: 58;
  font-size: 12px;
}

.ai-fab {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  padding: 10px 16px;
  border: 1px solid rgba(125, 211, 252, 0.5);
  border-radius: 999px;
  background: linear-gradient(135deg, #0f172a, #1e3a8a);
  color: #e0f2fe;
  font-size: 13px;
  font-weight: 700;
  cursor: pointer;
  box-shadow: 0 10px 28px rgba(15, 23, 42, 0.35);
}

.ai-fab:hover {
  background: linear-gradient(135deg, #1e293b, #1d4ed8);
}

.ai-fab-dot {
  width: 8px;
  height: 8px;
  border-radius: 50%;
  background: #f59e0b;
}

.ai-fab-dot.ready {
  background: #34d399;
}

.ai-panel {
  width: 390px;
  max-width: calc(100vw - 24px);
  height: 620px;
  max-height: calc(100vh - 88px);
  display: flex;
  flex-direction: column;
  border: 1px solid #cbd5e1;
  border-radius: 14px;
  background: #ffffff;
  color: #0f172a;
  box-shadow: 0 18px 50px rgba(15, 23, 42, 0.32);
  overflow: hidden;
}

.ai-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  padding: 10px 12px;
  background: #0f172a;
  color: #f1f5f9;
}

.ai-title {
  display: flex;
  align-items: center;
  gap: 8px;
  min-width: 0;
}

.ai-title strong {
  font-size: 14px;
  white-space: nowrap;
}

.ai-badge {
  padding: 2px 6px;
  border-radius: 4px;
  background: rgba(56, 189, 248, 0.16);
  color: #7dd3fc;
  font-size: 10px;
  font-weight: 700;
  white-space: nowrap;
}

.ai-header-actions {
  display: flex;
  align-items: center;
  gap: 6px;
  min-width: 0;
}

.ai-status {
  max-width: 110px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  font-size: 10px;
  color: #fbbf24;
}

.ai-status.ready {
  color: #6ee7b7;
}

.ai-icon-button {
  border: 1px solid #334155;
  border-radius: 6px;
  padding: 4px 8px;
  background: #1e293b;
  color: #e2e8f0;
  font-size: 11px;
  cursor: pointer;
  white-space: nowrap;
}

.ai-icon-button:hover,
.ai-icon-button.active {
  background: #334155;
}

.ai-config {
  padding: 10px 12px;
  border-bottom: 1px solid #e2e8f0;
  background: #f8fafc;
  display: flex;
  flex-direction: column;
  gap: 8px;
  max-height: 55%;
  overflow-y: auto;
}

.ai-presets {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}

.ai-preset {
  border: 1px solid #cbd5e1;
  border-radius: 999px;
  padding: 3px 9px;
  background: #fff;
  color: #334155;
  font-size: 11px;
  cursor: pointer;
}

.ai-preset:hover {
  border-color: #2563eb;
  color: #1d4ed8;
}

.ai-field {
  display: flex;
  flex-direction: column;
  gap: 3px;
  font-size: 11px;
  color: #475569;
}

.ai-field small {
  margin-left: 4px;
  color: #94a3b8;
}

.ai-field input {
  width: 100%;
  box-sizing: border-box;
  padding: 6px 8px;
  border: 1px solid #cbd5e1;
  border-radius: 6px;
  background: #fff;
  color: #0f172a;
  font-size: 12px;
}

.ai-field input:focus {
  outline: none;
  border-color: #2563eb;
}

.ai-hint {
  margin: 0;
  color: #64748b;
  font-size: 10px;
  line-height: 1.5;
}

.ai-hint code {
  padding: 1px 3px;
  border-radius: 3px;
  background: #e2e8f0;
  font-size: 10px;
}

.ai-config-notice {
  margin: 0;
  color: #047857;
  font-size: 11px;
}

.ai-config-error,
.ai-error {
  margin: 0;
  color: #b91c1c;
  font-size: 11px;
  line-height: 1.5;
}

.ai-config-actions {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
}

.ai-scene-notice {
  padding: 6px 12px;
  background: #fffbeb;
  border-bottom: 1px solid #fde68a;
  color: #92400e;
  font-size: 11px;
  line-height: 1.5;
}

.ai-messages {
  flex: 1;
  min-height: 0;
  overflow-y: auto;
  padding: 12px;
  display: flex;
  flex-direction: column;
  gap: 10px;
  background: #f8fafc;
}

.ai-empty {
  color: #475569;
  line-height: 1.6;
}

.ai-empty p {
  margin: 0 0 8px;
}

.ai-empty-warn {
  color: #b45309;
}

.ai-suggestions {
  display: flex;
  flex-direction: column;
  gap: 6px;
  margin-top: 10px;
}

.ai-suggestion {
  text-align: left;
  border: 1px solid #dbeafe;
  border-radius: 8px;
  padding: 6px 9px;
  background: #eff6ff;
  color: #1e40af;
  font-size: 11px;
  cursor: pointer;
}

.ai-suggestion:hover {
  background: #dbeafe;
}

.ai-message {
  max-width: 92%;
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.ai-message.user {
  align-self: flex-end;
  align-items: flex-end;
}

.ai-message.assistant {
  align-self: flex-start;
  align-items: flex-start;
}

.ai-message-meta {
  display: flex;
  gap: 6px;
  color: #64748b;
  font-size: 10px;
}

.ai-message-content {
  padding: 7px 10px;
  border-radius: 10px;
  font-size: 12px;
  line-height: 1.6;
  white-space: pre-wrap;
  word-break: break-word;
}

.ai-message.user .ai-message-content {
  background: #2563eb;
  color: #fff;
}

.ai-message.assistant .ai-message-content {
  background: #fff;
  border: 1px solid #e2e8f0;
  color: #0f172a;
}

.ai-message.pending .ai-message-content {
  color: #475569;
  font-style: italic;
}

.ai-message-usage {
  color: #94a3b8;
  font-size: 10px;
}

.ai-trace {
  width: 100%;
  box-sizing: border-box;
  border: 1px solid #e2e8f0;
  border-radius: 8px;
  background: #fff;
  padding: 5px 8px;
  font-size: 11px;
}

.ai-trace summary {
  color: #475569;
  cursor: pointer;
  font-weight: 600;
}

.ai-trace ul {
  margin: 6px 0 0;
  padding: 0;
  list-style: none;
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.ai-trace li {
  border-left: 2px solid #34d399;
  padding-left: 6px;
}

.ai-trace li.failed {
  border-left-color: #f87171;
}

.ai-trace-head {
  display: flex;
  justify-content: space-between;
  gap: 6px;
}

.ai-trace-name {
  color: #0f172a;
  font-family: Consolas, 'Courier New', monospace;
  font-weight: 700;
}

.ai-trace-status {
  color: #64748b;
  font-size: 10px;
}

.ai-trace-summary {
  margin-top: 2px;
  color: #475569;
  word-break: break-word;
  line-height: 1.5;
}

.ai-trace-args {
  display: block;
  margin-top: 3px;
  padding: 3px 5px;
  border-radius: 4px;
  background: #f1f5f9;
  color: #475569;
  font-size: 10px;
  white-space: pre-wrap;
  word-break: break-all;
}

.ai-confirm {
  border: 1px solid #fca5a5;
  border-radius: 10px;
  padding: 9px 10px;
  background: #fef2f2;
  color: #7f1d1d;
  font-size: 11px;
  line-height: 1.55;
}

.ai-confirm-title {
  font-weight: 800;
  font-size: 12px;
  margin-bottom: 4px;
}

.ai-confirm p {
  margin: 0 0 6px;
}

.ai-confirm ul {
  margin: 0 0 8px;
  padding-left: 16px;
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.ai-confirm code {
  display: block;
  margin-top: 2px;
  padding: 3px 5px;
  border-radius: 4px;
  background: #fee2e2;
  color: #7f1d1d;
  font-size: 10px;
  white-space: pre-wrap;
  word-break: break-all;
}

.ai-confirm-actions {
  display: flex;
  gap: 8px;
}

.ai-footer {
  border-top: 1px solid #e2e8f0;
  padding: 8px 10px;
  background: #fff;
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.ai-usage {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  color: #64748b;
  font-size: 10px;
  line-height: 1.4;
}

.ai-input-row {
  display: flex;
  gap: 8px;
  align-items: stretch;
}

.ai-input-row textarea {
  flex: 1;
  min-width: 0;
  resize: none;
  padding: 7px 8px;
  border: 1px solid #cbd5e1;
  border-radius: 8px;
  font: inherit;
  font-size: 12px;
  line-height: 1.5;
  color: #0f172a;
}

.ai-input-row textarea:focus {
  outline: none;
  border-color: #2563eb;
}

.ai-primary,
.ai-secondary,
.ai-danger {
  border-radius: 7px;
  padding: 6px 12px;
  font-size: 12px;
  font-weight: 700;
  cursor: pointer;
  white-space: nowrap;
}

.ai-primary {
  border: 1px solid #1d4ed8;
  background: #2563eb;
  color: #fff;
}

.ai-primary:hover {
  background: #1d4ed8;
}

.ai-send {
  align-self: stretch;
  padding: 0 14px;
}

.ai-secondary {
  border: 1px solid #cbd5e1;
  background: #fff;
  color: #334155;
}

.ai-secondary:hover {
  background: #f1f5f9;
}

.ai-danger {
  border: 1px solid #b91c1c;
  background: #dc2626;
  color: #fff;
}

.ai-danger:hover {
  background: #b91c1c;
}

.ai-primary:disabled,
.ai-secondary:disabled,
.ai-danger:disabled {
  opacity: 0.5;
  cursor: not-allowed;
}

.ai-text-button {
  border: 0;
  padding: 0;
  background: transparent;
  color: #2563eb;
  font-size: 11px;
  cursor: pointer;
}

.ai-text-button:hover {
  text-decoration: underline;
}

.ai-text-button:disabled {
  opacity: 0.5;
  cursor: not-allowed;
}
</style>
