import { http } from './http'

export interface User {
  id: number
  email: string
  nickname: string
  role?: 'ADMIN' | 'USER'
}

export interface AuthData {
  user: User
  expiresAt: number
}

export interface ApiResponse<T> {
  success: boolean
  message: string
  data: T
}

export async function login(email: string, password: string): Promise<ApiResponse<AuthData>> {
  const { data } = await http.post<ApiResponse<AuthData>>('/auth/login', { email, password })
  return data
}

export async function register(
  email: string,
  nickname: string,
  password: string,
): Promise<ApiResponse<AuthData>> {
  const { data } = await http.post<ApiResponse<AuthData>>('/auth/register', {
    email,
    nickname,
    password,
  })
  return data
}

export async function me(): Promise<ApiResponse<User>> {
  const { data } = await http.get<ApiResponse<User>>('/auth/me')
  return data
}

export async function logout(): Promise<ApiResponse<null>> {
  const { data } = await http.post<ApiResponse<null>>('/auth/logout')
  return data
}
