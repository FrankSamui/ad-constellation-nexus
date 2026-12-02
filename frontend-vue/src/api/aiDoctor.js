import { t } from '@/i18n'

function apiBase() {
  const configured = String(import.meta.env.VITE_API_BASE || '/api').replace(/\/$/, '')
  return configured
}

async function responseError(response) {
  try {
    const body = await response.json()
    return body?.message || t('请求失败（{0}）', response.status)
  } catch {
    return t('请求失败（{0}）', response.status)
  }
}

function parseEventBlock(block) {
  let event = 'message'
  const data = []
  for (const rawLine of block.split('\n')) {
    const line = rawLine.replace(/\r$/, '')
    if (line.startsWith('event:')) event = line.slice(6).trim()
    if (line.startsWith('data:')) data.push(line.slice(5).trimStart())
  }
  if (!data.length) return null
  const payloadText = data.join('\n')
  try {
    return { event, data: JSON.parse(payloadText) }
  } catch {
    return { event, data: payloadText }
  }
}

export async function streamAiDoctorChat({ predictionId, message, history, signal, onEvent }) {
  const token = localStorage.getItem('adnc-token')
  const response = await fetch(`${apiBase()}/predictions/${predictionId}/ai-doctor/chat`, {
    method: 'POST',
    headers: {
      'Content-Type': 'application/json',
      Accept: 'text/event-stream',
      ...(token ? { Authorization: `Bearer ${token}` } : {}),
    },
    body: JSON.stringify({ message, history }),
    signal,
  })
  if (!response.ok) {
    if (response.status === 401) {
      localStorage.removeItem('adnc-token')
      localStorage.removeItem('adnc-user')
    }
    const error = new Error(await responseError(response))
    error.status = response.status
    throw error
  }
  if (!response.body) throw new Error(t('浏览器未获得流式响应'))

  const reader = response.body.getReader()
  const decoder = new TextDecoder('utf-8')
  let buffer = ''
  let finished = false
  try {
    while (true) {
      const { value, done } = await reader.read()
      buffer += decoder.decode(value || new Uint8Array(), { stream: !done }).replace(/\r\n/g, '\n')
      let boundary = buffer.indexOf('\n\n')
      while (boundary >= 0) {
        const block = buffer.slice(0, boundary)
        buffer = buffer.slice(boundary + 2)
        const parsed = parseEventBlock(block)
        if (parsed) onEvent(parsed)
        boundary = buffer.indexOf('\n\n')
      }
      if (done) break
    }
    const trailing = parseEventBlock(buffer.trim())
    if (trailing) onEvent(trailing)
    finished = true
  } finally {
    if (!finished) {
      try { await reader.cancel() } catch { /* Connection is already closed. */ }
    }
    reader.releaseLock()
  }
}
