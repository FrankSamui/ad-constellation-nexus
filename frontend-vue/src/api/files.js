import { t } from '@/i18n'

import api from './client'

function binaryApiBase() {
  return String(import.meta.env.VITE_API_BASE || '/api').trim().replace(/\/$/, '')
}

async function responseMessage(response) {
  const text = await response.text().catch(() => '')
  if (!text) return t('请求失败（{0}）', response.status)
  try {
    const parsed = JSON.parse(text)
    return parsed?.message || parsed?.detail || text
  } catch {
    return text
  }
}

function combineChunks(chunks, totalBytes) {
  const output = new Uint8Array(totalBytes)
  let offset = 0
  for (const chunk of chunks) {
    output.set(chunk, offset)
    offset += chunk.byteLength
  }
  return output.buffer
}

/**
 * Stream a large NIfTI response directly into one final ArrayBuffer.
 * This avoids the Blob -> ArrayBuffer duplicate that previously pushed large
 * MRI switches over Chromium's memory limit. onResponseStart is awaited after
 * the 200 headers arrive and before the response body is consumed, allowing
 * the viewer to release the previous WebGL scene without risking a false
 * teardown for a 4xx/5xx response.
 */
export async function fetchMriViewArrayBuffer(fileId, options = {}) {
  const token = localStorage.getItem('adnc-token')
  const requestUrl = options.url || `${binaryApiBase()}/mri/files/${fileId}/view`
  const response = await fetch(requestUrl, {
    method: 'GET',
    headers: token ? { Authorization: `Bearer ${token}` } : {},
    cache: 'no-store',
  })
  if (!response.ok) throw new Error(await responseMessage(response))

  const expectedBytes = Math.max(0, Number(response.headers.get('content-length')) || 0)
  await options.onResponseStart?.({ expectedBytes, response })

  if (!response.body?.getReader) {
    const buffer = await response.arrayBuffer()
    options.onProgress?.({ receivedBytes: buffer.byteLength, expectedBytes: buffer.byteLength })
    return buffer
  }

  const reader = response.body.getReader()
  let receivedBytes = 0
  let lastReportedBytes = 0
  let lastReportedAt = performance.now()
  const reportProgress = force => {
    const now = performance.now()
    if (!force && receivedBytes - lastReportedBytes < 1024 * 1024 && now - lastReportedAt < 120) return
    lastReportedBytes = receivedBytes
    lastReportedAt = now
    options.onProgress?.({ receivedBytes, expectedBytes })
  }

  if (expectedBytes > 0) {
    const output = new Uint8Array(expectedBytes)
    while (true) {
      const { done, value } = await reader.read()
      if (done) break
      if (!value?.byteLength) continue
      if (receivedBytes + value.byteLength > output.byteLength) {
        await reader.cancel('Content-Length mismatch')
        throw new Error(t('MRI 文件长度超过响应声明值'))
      }
      output.set(value, receivedBytes)
      receivedBytes += value.byteLength
      reportProgress(false)
    }
    reportProgress(true)
    if (receivedBytes !== expectedBytes) {
      throw new Error(t('MRI 文件传输不完整：收到 {0} / {1} 字节', receivedBytes, expectedBytes))
    }
    return output.buffer
  }

  const chunks = []
  while (true) {
    const { done, value } = await reader.read()
    if (done) break
    if (!value?.byteLength) continue
    chunks.push(value)
    receivedBytes += value.byteLength
    reportProgress(false)
  }
  reportProgress(true)
  return combineChunks(chunks, receivedBytes)
}

export async function openReportFile(reportId, inline = true) {
  const previewWindow = inline ? window.open('about:blank', '_blank') : null
  if (previewWindow) previewWindow.opener = null
  try {
    const blob = await api.get(`/reports/${reportId}/file`, {
      params: { inline },
      responseType: 'blob',
      timeout: 0,
    })
    const url = URL.createObjectURL(blob)
    if (inline) {
      if (previewWindow) previewWindow.location.href = url
      else window.open(url, '_blank', 'noopener,noreferrer')
      window.setTimeout(() => URL.revokeObjectURL(url), 60_000)
      return
    }
    const link = document.createElement('a')
    link.href = url
    link.download = `ADNC-report-${reportId}.pdf`
    link.click()
    window.setTimeout(() => URL.revokeObjectURL(url), 1_000)
  } catch (error) {
    previewWindow?.close()
    throw error
  }
}
