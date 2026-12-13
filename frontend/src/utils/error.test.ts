import { describe, expect, it } from 'vitest'
import { errorMessage } from './error'

function axiosErrorWithResponse(message?: string, fallback = 'Request failed with status code 400') {
  return Object.assign(new Error(fallback), {
    isAxiosError: true,
    response: message === undefined ? undefined : { data: { message } },
  })
}

describe('errorMessage', () => {
  it('prefers the server message from an axios response', () => {
    expect(errorMessage(axiosErrorWithResponse('邮箱或密码错误'))).toBe('邮箱或密码错误')
  })

  it('falls back to the axios error message when the response has no message', () => {
    expect(errorMessage(axiosErrorWithResponse(undefined, 'Network Error'))).toBe('Network Error')
  })

  it('returns the message of a normal Error', () => {
    expect(errorMessage(new Error('保存失败'))).toBe('保存失败')
  })

  it('returns a generic message for unknown values', () => {
    expect(errorMessage('boom')).toBe('请求失败')
    expect(errorMessage(null)).toBe('请求失败')
    expect(errorMessage(undefined)).toBe('请求失败')
  })
})
