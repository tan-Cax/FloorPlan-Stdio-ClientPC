<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import TopBar from '../components/TopBar.vue'
import {
  createProject,
  deleteProject,
  exportRenderGlb,
  listProjects,
  publishProject,
  renameProject,
} from '../api/projects'
import type { ProjectSummary } from '../api/projects'
import { errorMessage } from '../utils/error'

const router = useRouter()

const projects = ref<ProjectSummary[]>([])
const loading = ref(false)
const error = ref('')
const notice = ref('')
const publishingId = ref('')
const exportingRenderId = ref('')
const showCreate = ref(false)
const newName = ref('')
const creating = ref(false)

function formatDate(value: number): string {
  return new Date(value).toLocaleString()
}

async function load() {
  loading.value = true
  error.value = ''
  try {
    projects.value = await listProjects()
  } catch (e) {
    error.value = errorMessage(e)
  } finally {
    loading.value = false
  }
}

async function create() {
  const name = newName.value.trim()
  if (!name) {
    error.value = '请输入项目名称'
    return
  }

  creating.value = true
  error.value = ''
  try {
    const project = await createProject(name)
    showCreate.value = false
    newName.value = ''
    router.push(`/projects/${project.id}/annotate`)
  } catch (e) {
    error.value = errorMessage(e)
  } finally {
    creating.value = false
  }
}

async function rename(project: ProjectSummary) {
  const name = window.prompt('项目名称', project.name)
  if (!name || !name.trim() || name.trim() === project.name) {
    return
  }
  try {
    await renameProject(project.id, name.trim())
    await load()
  } catch (e) {
    error.value = errorMessage(e)
  }
}

async function publish(project: ProjectSummary) {
  if (!project.hasPlan) {
    error.value = '请先上传户型图再发布'
    return
  }
  publishingId.value = project.id
  error.value = ''
  notice.value = ''
  try {
    const published = await publishProject(project.id)
    notice.value = published.finalGlbUrl
      ? `已发布到服务器（含 3D 渲染模型）：${published.name}`
      : `已发布到服务器：${published.name}（尚未生成 3D 效果）`
  } catch (e) {
    error.value = errorMessage(e)
  } finally {
    publishingId.value = ''
  }
}

async function generateRender(project: ProjectSummary) {
  if (!project.hasPlan) {
    error.value = '请先上传并标注户型图'
    return
  }
  exportingRenderId.value = project.id
  error.value = ''
  notice.value = ''
  try {
    const status = await exportRenderGlb(project.id)
    const kb = status.bytes ? Math.max(1, Math.round(status.bytes / 1024)) : 0
    notice.value = `3D 效果已生成（${kb} KB），点击“发布到服务器”即可同步到手机端`
  } catch (e) {
    error.value = errorMessage(e)
  } finally {
    exportingRenderId.value = ''
  }
}

async function remove(project: ProjectSummary) {
  if (!window.confirm(`确定删除项目「${project.name}」吗？本地户型图和标注都会删除。`)) {
    return
  }
  try {
    await deleteProject(project.id)
    await load()
  } catch (e) {
    error.value = errorMessage(e)
  }
}

function open(project: ProjectSummary) {
  router.push(`/projects/${project.id}/annotate`)
}

onMounted(load)
</script>

<template>
  <div class="page">
    <TopBar title="我的项目">
      <template #actions>
        <button class="new-button" type="button" @click="showCreate = true">+ 新建项目</button>
      </template>
    </TopBar>

    <main class="content">
      <p v-if="error" class="alert error">{{ error }}</p>
      <p v-if="notice" class="alert success">{{ notice }}</p>

      <div v-if="loading" class="loading">加载中...</div>

      <div v-else-if="!projects.length" class="empty-state">
        <h2>还没有项目</h2>
        <p>新建一个项目，上传户型图，然后开始标注。</p>
        <button class="primary-button" type="button" @click="showCreate = true">新建项目</button>
      </div>

      <div v-else class="project-grid">
        <article v-for="project in projects" :key="project.id" class="project-card">
          <button class="thumb" type="button" @click="open(project)">
            <img v-if="project.thumbnailUrl" :src="project.thumbnailUrl" :alt="project.name" />
            <div v-else class="thumb-empty">未上传户型图</div>
          </button>

          <div class="card-body">
            <div class="card-head">
              <h2>{{ project.name }}</h2>
              <span class="badge" :class="project.calibrated ? 'badge-green' : 'badge-gray'">
                {{ project.calibrated ? '已定标' : '未定标' }}
              </span>
            </div>

            <p class="meta">
              {{ project.hasPlan ? `${project.planWidth} × ${project.planHeight} px` : '等待上传户型图' }}
            </p>
            <p class="meta">更新于 {{ formatDate(project.updatedAt) }}</p>

            <div class="card-actions">
              <button class="primary-button small" type="button" @click="open(project)">
                {{ project.hasPlan ? '打开标注' : '上传户型图' }}
              </button>
              <button
                class="text-button publish"
                type="button"
                :disabled="!project.hasPlan || publishingId === project.id"
                @click="publish(project)"
              >
                {{ publishingId === project.id ? '发布中...' : '发布到服务器' }}
              </button>
              <button
                class="text-button"
                type="button"
                :disabled="!project.hasPlan || exportingRenderId === project.id"
                title="从 Pascal 场景导出 GLB 渲染模型（需先在标注页打开过 Pascal 灰模/渲染效果）"
                @click="generateRender(project)"
              >
                {{ exportingRenderId === project.id ? '生成中...' : '生成 3D 效果' }}
              </button>
              <button class="text-button" type="button" @click="rename(project)">重命名</button>
              <button class="text-button danger" type="button" @click="remove(project)">删除</button>
            </div>
          </div>
        </article>
      </div>
    </main>

    <div v-if="showCreate" class="modal-mask" @click.self="showCreate = false">
      <div class="modal">
        <h2>新建项目</h2>
        <p class="modal-hint">先给项目起个名字，创建后上传户型图。</p>
        <input
          v-model="newName"
          class="input"
          type="text"
          maxlength="80"
          placeholder="例如：三室两厅"
          @keyup.enter="create"
        />
        <p v-if="error" class="alert error modal-error">{{ error }}</p>
        <div class="modal-actions">
          <button class="text-button" type="button" @click="showCreate = false">取消</button>
          <button class="primary-button" type="button" :disabled="creating" @click="create">
            {{ creating ? '创建中...' : '创建并进入' }}
          </button>
        </div>
      </div>
    </div>
  </div>
</template>

<style scoped>
.page {
  min-height: 100vh;
  background: #f1f5f9;
}

.content {
  max-width: 1180px;
  margin: 0 auto;
  padding: 28px 24px 48px;
}

.new-button {
  border: 1px solid rgba(147, 197, 253, 0.4);
  background: #2563eb;
  color: #fff;
  border-radius: 8px;
  padding: 7px 12px;
  font-size: 13px;
  font-weight: 600;
  cursor: pointer;
}

.new-button:hover {
  background: #1d4ed8;
}

.loading {
  padding: 60px;
  text-align: center;
  color: #64748b;
}

.empty-state {
  background: #fff;
  border: 1px dashed #cbd5e1;
  border-radius: 16px;
  padding: 60px 24px;
  text-align: center;
}

.empty-state h2 {
  margin: 0;
  font-size: 22px;
}

.empty-state p {
  color: #64748b;
  margin: 10px 0 22px;
}

.project-grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(280px, 1fr));
  gap: 18px;
}

.project-card {
  background: #fff;
  border: 1px solid #e2e8f0;
  border-radius: 14px;
  overflow: hidden;
  display: flex;
  flex-direction: column;
}

.thumb {
  border: 0;
  padding: 0;
  background: #f8fafc;
  height: 170px;
  cursor: pointer;
  display: flex;
  align-items: center;
  justify-content: center;
  overflow: hidden;
}

.thumb img {
  width: 100%;
  height: 100%;
  object-fit: contain;
  background: #fff;
}

.thumb-empty {
  color: #94a3b8;
  font-size: 13px;
}

.card-body {
  padding: 16px;
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.card-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
}

.card-head h2 {
  margin: 0;
  font-size: 16px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.meta {
  margin: 0;
  color: #64748b;
  font-size: 12px;
}

.card-actions {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-top: 10px;
}

.primary-button {
  border: 0;
  background: #2563eb;
  color: #fff;
  border-radius: 8px;
  padding: 10px 14px;
  font-size: 14px;
  font-weight: 600;
  cursor: pointer;
}

.primary-button:hover {
  background: #1d4ed8;
}

.primary-button.small {
  padding: 7px 11px;
  font-size: 13px;
}

.primary-button:disabled {
  opacity: 0.6;
  cursor: not-allowed;
}

.text-button {
  border: 0;
  background: transparent;
  color: #475569;
  font-size: 13px;
  cursor: pointer;
  padding: 6px 4px;
}

.text-button:hover {
  color: #0f172a;
}

.text-button.danger {
  color: #dc2626;
}

.text-button.publish {
  color: #0f766e;
  font-weight: 600;
}

.text-button:disabled {
  opacity: 0.5;
  cursor: not-allowed;
}

.badge {
  display: inline-flex;
  padding: 3px 8px;
  border-radius: 999px;
  font-size: 11px;
  font-weight: 600;
  white-space: nowrap;
}

.badge-green {
  background: #ecfdf5;
  color: #047857;
}

.badge-gray {
  background: #f1f5f9;
  color: #64748b;
}

.alert {
  padding: 10px 12px;
  border-radius: 8px;
  font-size: 13px;
  margin-bottom: 14px;
}

.alert.error {
  background: #fef2f2;
  color: #b91c1c;
  border: 1px solid #fecaca;
}

.alert.success {
  background: #ecfdf5;
  color: #047857;
  border: 1px solid #a7f3d0;
}

.modal-mask {
  position: fixed;
  inset: 0;
  background: rgba(15, 23, 42, 0.55);
  display: flex;
  align-items: center;
  justify-content: center;
  padding: 24px;
  z-index: 50;
}

.modal {
  width: 100%;
  max-width: 420px;
  background: #fff;
  border-radius: 14px;
  padding: 24px;
}

.modal h2 {
  margin: 0;
  font-size: 20px;
}

.modal-hint {
  color: #64748b;
  font-size: 13px;
  margin: 8px 0 16px;
}

.input {
  width: 100%;
  border: 1px solid #e2e8f0;
  border-radius: 8px;
  padding: 10px 12px;
  font-size: 14px;
  outline: none;
}

.input:focus {
  border-color: #2563eb;
  box-shadow: 0 0 0 3px rgba(37, 99, 235, 0.12);
}

.modal-error {
  margin: 12px 0 0;
}

.modal-actions {
  display: flex;
  justify-content: flex-end;
  gap: 10px;
  margin-top: 20px;
}
</style>
