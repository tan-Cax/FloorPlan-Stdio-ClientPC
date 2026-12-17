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
import {
  addProjectMember,
  createShareLink,
  getShareStatus,
  listProjectMembers,
  removeProjectMember,
  revokeShareLink,
  updateProjectMemberRole,
} from '../api/share'
import type {
  ProjectMember,
  ProjectRole,
  ProjectShareLink,
  ProjectShareStatus,
} from '../api/share'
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

const shareProject = ref<ProjectSummary | null>(null)
const shareLoading = ref(false)
const shareCreating = ref(false)
const shareRevoking = ref(false)
const shareStatus = ref<ProjectShareStatus | null>(null)
const shareLink = ref<ProjectShareLink | null>(null)
const shareHours = ref('168')
const shareError = ref('')
const shareNotice = ref('')
const members = ref<ProjectMember[]>([])
const memberEmail = ref('')
const memberRole = ref<ProjectRole>('EDITOR')
const memberBusy = ref(false)
const memberError = ref('')
const memberNotice = ref('')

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

function roleLabel(role: ProjectRole): string {
  if (role === 'OWNER') {
    return '所有者'
  }
  if (role === 'EDITOR') {
    return '协作者'
  }
  return '只读成员'
}

async function openShare(project: ProjectSummary) {
  shareProject.value = project
  shareLoading.value = true
  shareError.value = ''
  shareNotice.value = ''
  shareStatus.value = null
  shareLink.value = null
  members.value = []
  memberError.value = ''
  memberNotice.value = ''
  try {
    const [status, memberList] = await Promise.all([
      getShareStatus(project.id),
      listProjectMembers(project.id),
    ])
    shareStatus.value = status
    members.value = memberList
  } catch (e) {
    shareError.value = `${errorMessage(e)}（请先点击“发布到服务器”后再管理分享与成员）`
  } finally {
    shareLoading.value = false
  }
}

function closeShare() {
  shareProject.value = null
  shareLink.value = null
  shareError.value = ''
  shareNotice.value = ''
  memberError.value = ''
  memberNotice.value = ''
}

async function createShare() {
  const project = shareProject.value
  if (!project || shareCreating.value) {
    return
  }
  shareCreating.value = true
  shareError.value = ''
  shareNotice.value = ''
  try {
    const hours = shareHours.value === 'long' ? null : Number(shareHours.value)
    shareLink.value = await createShareLink(project.id, hours === null || !Number.isFinite(hours) ? null : hours)
    shareStatus.value = await getShareStatus(project.id)
    shareNotice.value = '分享链接已生成，可复制发送给他人只读查看'
  } catch (e) {
    shareError.value = errorMessage(e)
  } finally {
    shareCreating.value = false
  }
}

async function revokeShare() {
  const project = shareProject.value
  if (!project || shareRevoking.value) {
    return
  }
  if (!window.confirm('确定撤销当前项目的所有公开分享链接吗？撤销后旧链接立即失效。')) {
    return
  }
  shareRevoking.value = true
  shareError.value = ''
  shareNotice.value = ''
  try {
    const result = await revokeShareLink(project.id)
    shareLink.value = null
    shareStatus.value = await getShareStatus(project.id)
    shareNotice.value = result.revoked > 0 ? `已撤销 ${result.revoked} 个分享链接` : '当前没有可撤销的分享链接'
  } catch (e) {
    shareError.value = errorMessage(e)
  } finally {
    shareRevoking.value = false
  }
}

async function copyShareUrl() {
  const url = shareLink.value?.shareUrl
  if (!url) {
    return
  }
  try {
    await navigator.clipboard.writeText(url)
    shareNotice.value = '分享链接已复制到剪贴板'
  } catch {
    window.prompt('请复制分享链接', url)
  }
}

async function refreshMembers() {
  const project = shareProject.value
  if (!project) {
    return
  }
  members.value = await listProjectMembers(project.id)
}

async function addMember() {
  const project = shareProject.value
  if (!project || memberBusy.value) {
    return
  }
  const email = memberEmail.value.trim()
  if (!email) {
    memberError.value = '请输入成员邮箱'
    return
  }
  memberBusy.value = true
  memberError.value = ''
  memberNotice.value = ''
  try {
    const added = await addProjectMember(project.id, email, memberRole.value)
    memberNotice.value = `已添加成员 ${added.email}（${roleLabel(added.role)}）`
    memberEmail.value = ''
    await refreshMembers()
  } catch (e) {
    memberError.value = errorMessage(e)
  } finally {
    memberBusy.value = false
  }
}

async function changeMemberRole(member: ProjectMember, event: Event) {
  const project = shareProject.value
  if (!project || memberBusy.value) {
    return
  }
  const nextRole = (event.target as HTMLSelectElement).value as ProjectRole
  if (nextRole === member.role) {
    return
  }
  memberBusy.value = true
  memberError.value = ''
  memberNotice.value = ''
  try {
    await updateProjectMemberRole(project.id, member.userId, nextRole)
    memberNotice.value = `已将 ${member.email} 角色调整为${roleLabel(nextRole)}`
    await refreshMembers()
  } catch (e) {
    memberError.value = errorMessage(e)
    await refreshMembers().catch(() => undefined)
  } finally {
    memberBusy.value = false
  }
}

async function removeMember(member: ProjectMember) {
  const project = shareProject.value
  if (!project || memberBusy.value) {
    return
  }
  if (!window.confirm(`确定移除成员 ${member.email} 吗？`)) {
    return
  }
  memberBusy.value = true
  memberError.value = ''
  memberNotice.value = ''
  try {
    await removeProjectMember(project.id, member.userId)
    memberNotice.value = `已移除成员 ${member.email}`
    await refreshMembers()
  } catch (e) {
    memberError.value = errorMessage(e)
  } finally {
    memberBusy.value = false
  }
}

function formatExpires(value: number | null | undefined): string {
  return value ? new Date(value).toLocaleString() : '长期有效'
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
              <button class="text-button" type="button" @click="openShare(project)">分享/成员</button>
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

    <div v-if="shareProject" class="modal-mask" @click.self="closeShare">
      <div class="modal share-modal">
        <div class="share-head">
          <div>
            <h2>分享与成员权限</h2>
            <p class="modal-hint">项目：{{ shareProject.name }}（需先发布到服务器）</p>
          </div>
          <button class="text-button" type="button" @click="closeShare">关闭</button>
        </div>

        <div v-if="shareLoading" class="share-loading">正在加载分享与成员信息...</div>
        <template v-else>
          <section class="share-section">
            <h3>只读分享链接</h3>
            <p v-if="shareError" class="alert error">{{ shareError }}</p>
            <p v-if="shareNotice" class="alert success">{{ shareNotice }}</p>
            <div class="share-status">
              <span v-if="shareStatus?.active" class="badge badge-green">分享中</span>
              <span v-else class="badge badge-gray">未开启 / 已失效</span>
              <span v-if="shareStatus?.createdAt">创建：{{ formatDate(shareStatus.createdAt) }}</span>
              <span v-if="shareStatus?.active">有效期：{{ formatExpires(shareStatus.expiresAt) }}</span>
              <span>访问：{{ shareStatus?.accessCount ?? 0 }} 次</span>
            </div>
            <div class="share-controls">
              <select v-model="shareHours" class="share-select" :disabled="shareCreating">
                <option value="24">24 小时有效</option>
                <option value="72">3 天有效</option>
                <option value="168">7 天有效</option>
                <option value="720">30 天有效</option>
                <option value="long">长期有效</option>
              </select>
              <button
                class="primary-button small"
                type="button"
                :disabled="shareCreating"
                @click="createShare"
              >
                {{ shareCreating ? '生成中...' : shareLink ? '重新生成分享链接' : '生成分享链接' }}
              </button>
              <button
                class="text-button danger"
                type="button"
                :disabled="shareRevoking || !shareStatus?.active"
                @click="revokeShare"
              >
                {{ shareRevoking ? '撤销中...' : '撤销分享' }}
              </button>
            </div>
            <div v-if="shareLink" class="share-link-box">
              <input class="input share-url-input" type="text" readonly :value="shareLink.shareUrl" />
              <div class="share-link-actions">
                <button class="text-button" type="button" @click="copyShareUrl">复制链接</button>
                <a class="text-button share-open-link" :href="shareLink.shareUrl" target="_blank" rel="noopener">
                  新窗口打开
                </a>
              </div>
              <p class="share-hint">
                只读分享页支持 3D 查看（旋转/缩放）与房间面积列表；在支持 WebXR 的 Android Chrome 上可直接进入 AR 预览。
              </p>
            </div>
          </section>

          <section class="share-section">
            <h3>项目成员（OWNER / EDITOR / VIEWER）</h3>
            <p v-if="memberError" class="alert error">{{ memberError }}</p>
            <p v-if="memberNotice" class="alert success">{{ memberNotice }}</p>
            <div class="member-add-row">
              <input
                v-model="memberEmail"
                class="input"
                type="email"
                placeholder="成员注册邮箱"
                @keyup.enter="addMember"
              />
              <select v-model="memberRole" class="share-select">
                <option value="EDITOR">协作者 EDITOR</option>
                <option value="VIEWER">只读 VIEWER</option>
                <option value="OWNER">所有者 OWNER</option>
              </select>
              <button class="primary-button small" type="button" :disabled="memberBusy" @click="addMember">
                {{ memberBusy ? '处理中...' : '添加成员' }}
              </button>
            </div>
            <ul class="member-list">
              <li v-for="member in members" :key="member.userId" class="member-item">
                <div class="member-info">
                  <strong>{{ member.nickname || member.email }}</strong>
                  <span>{{ member.email }} · ID {{ member.userId }}</span>
                </div>
                <select
                  class="share-select"
                  :value="member.role"
                  :disabled="memberBusy"
                  @change="changeMemberRole(member, $event)"
                >
                  <option value="OWNER">OWNER</option>
                  <option value="EDITOR">EDITOR</option>
                  <option value="VIEWER">VIEWER</option>
                </select>
                <button
                  class="text-button danger"
                  type="button"
                  :disabled="memberBusy || member.role === 'OWNER'"
                  @click="removeMember(member)"
                >
                  移除
                </button>
              </li>
            </ul>
            <p class="share-hint">
              成员需先在服务器注册账号；OWNER 可管理成员/分享，EDITOR 可发布与生成分享，VIEWER 仅只读查看。至少保留一名 OWNER。
            </p>
          </section>
        </template>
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

.share-modal {
  max-width: 620px;
  max-height: 88vh;
  overflow-y: auto;
}

.share-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 12px;
}

.share-head .modal-hint {
  margin: 4px 0 0;
}

.share-loading {
  padding: 30px 0;
  text-align: center;
  color: #64748b;
  font-size: 13px;
}

.share-section {
  margin-top: 18px;
  padding-top: 14px;
  border-top: 1px solid #e2e8f0;
}

.share-section h3 {
  margin: 0 0 10px;
  font-size: 14px;
  color: #0f172a;
}

.share-section .alert {
  margin: 8px 0;
}

.share-status {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
  color: #64748b;
  font-size: 12px;
  margin-bottom: 10px;
}

.share-controls,
.member-add-row {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
}

.share-select {
  border: 1px solid #cbd5e1;
  border-radius: 7px;
  padding: 7px 8px;
  background: #fff;
  color: #334155;
  font-size: 12px;
}

.member-add-row .input {
  flex: 1;
  min-width: 170px;
  padding: 8px 10px;
  font-size: 12px;
}

.share-link-box {
  margin-top: 10px;
  padding: 10px;
  border-radius: 9px;
  background: #f8fafc;
  border: 1px solid #e2e8f0;
}

.share-url-input {
  font-size: 12px;
  background: #fff;
}

.share-link-actions {
  display: flex;
  gap: 12px;
  align-items: center;
  margin-top: 6px;
}

.share-open-link {
  text-decoration: none;
  color: #2563eb;
}

.share-hint {
  margin: 7px 0 0;
  color: #64748b;
  font-size: 11px;
  line-height: 1.6;
}

.member-list {
  list-style: none;
  margin: 10px 0 0;
  padding: 0;
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.member-item {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 8px 10px;
  border: 1px solid #e2e8f0;
  border-radius: 8px;
  background: #f8fafc;
}

.member-info {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 2px;
  font-size: 12px;
}

.member-info strong {
  color: #0f172a;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.member-info span {
  color: #64748b;
  font-size: 11px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
</style>
