import { ref } from 'vue'
import { defineStore } from 'pinia'
import axios from 'axios'
import * as authApi from '../api/auth'
import type { User } from '../api/auth'

type MessageType = 'success' | 'error' | ''

function extractMessage(error: unknown): string {
  if (axios.isAxiosError(error)) {
    const data = error.response?.data as { message?: string } | undefined
    return data?.message || error.message || '请求失败'
  }
  if (error instanceof Error) {
    return error.message
  }
  return '请求失败'
}

export const useAuthStore = defineStore('auth', () => {
  const user = ref<User | null>(null)
  const initialized = ref(false)
  const loading = ref(false)
  const message = ref('')
  const messageType = ref<MessageType>('')

  function setMessage(text: string, type: MessageType = '') {
    message.value = text
    messageType.value = type
  }

  function clearMessage() {
    setMessage('')
  }

  async function restore() {
    try {
      const response = await authApi.me()
      user.value = response.data
    } catch (error) {
      if (!(axios.isAxiosError(error) && error.response?.status === 401)) {
        setMessage(extractMessage(error), 'error')
      }
      user.value = null
    } finally {
      initialized.value = true
    }
  }

  async function login(email: string, password: string): Promise<boolean> {
    loading.value = true
    clearMessage()

    try {
      const response = await authApi.login(email, password)
      user.value = response.data.user
      setMessage('登录成功', 'success')
      return true
    } catch (error) {
      setMessage(extractMessage(error), 'error')
      return false
    } finally {
      loading.value = false
    }
  }

  async function register(email: string, nickname: string, password: string): Promise<boolean> {
    loading.value = true
    clearMessage()

    try {
      const response = await authApi.register(email, nickname, password)
      user.value = response.data.user
      setMessage('注册成功，已自动登录', 'success')
      return true
    } catch (error) {
      setMessage(extractMessage(error), 'error')
      return false
    } finally {
      loading.value = false
    }
  }

  async function logout(): Promise<void> {
    loading.value = true

    try {
      await authApi.logout()
      setMessage('已退出登录', 'success')
    } catch (error) {
      setMessage(extractMessage(error), 'error')
    } finally {
      user.value = null
      loading.value = false
    }
  }

  return {
    user,
    initialized,
    loading,
    message,
    messageType,
    setMessage,
    clearMessage,
    restore,
    login,
    register,
    logout,
  }
})
