<script setup lang="ts">
import { useRouter } from 'vue-router'
import { useAuthStore } from '../stores/auth'

defineProps<{
  title?: string
  backTo?: string
}>()

const router = useRouter()
const auth = useAuthStore()

async function logout() {
  await auth.logout()
  router.push('/login')
}
</script>

<template>
  <header class="topbar">
    <div class="left">
      <button v-if="backTo" class="back" type="button" @click="router.push(backTo)">
        ← 返回
      </button>
      <span class="brand">FloorPlan Studio</span>
      <template v-if="title">
        <span class="divider">/</span>
        <span class="title">{{ title }}</span>
      </template>
    </div>

    <div class="right">
      <slot name="actions" />
      <span class="user">{{ auth.user?.nickname || auth.user?.email }}</span>
      <button class="logout" type="button" @click="logout">退出</button>
    </div>
  </header>
</template>

<style scoped>
.topbar {
  height: 60px;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  padding: 0 22px;
  background: rgba(15, 23, 42, 0.96);
  color: #e2e8f0;
  position: sticky;
  top: 0;
  z-index: 20;
  backdrop-filter: blur(8px);
}

.left,
.right {
  display: flex;
  align-items: center;
  gap: 12px;
  min-width: 0;
}

.brand {
  font-size: 16px;
  font-weight: 800;
  white-space: nowrap;
}

.divider {
  color: #475569;
}

.title {
  font-size: 14px;
  color: #cbd5e1;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  max-width: 40vw;
}

.back {
  border: 1px solid rgba(148, 163, 184, 0.35);
  background: transparent;
  color: #cbd5e1;
  border-radius: 7px;
  padding: 6px 10px;
  font-size: 12px;
  cursor: pointer;
}

.back:hover {
  background: rgba(148, 163, 184, 0.12);
}

.user {
  font-size: 13px;
  color: #cbd5e1;
  max-width: 180px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.logout {
  border: 1px solid rgba(248, 113, 113, 0.35);
  background: rgba(127, 29, 29, 0.22);
  color: #fecaca;
  border-radius: 8px;
  padding: 6px 10px;
  font-size: 12px;
  cursor: pointer;
}

.logout:hover {
  background: rgba(127, 29, 29, 0.4);
}
</style>
