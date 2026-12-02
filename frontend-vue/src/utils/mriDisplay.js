import { t } from '@/i18n'

export const MPR_VIEWS = Object.freeze({
  axial: Object.freeze({ fixedAxis: 2, widthAxis: 0, heightAxis: 1 }),
  coronal: Object.freeze({ fixedAxis: 1, widthAxis: 0, heightAxis: 2 }),
  sagittal: Object.freeze({ fixedAxis: 0, widthAxis: 1, heightAxis: 2 }),
})

export function buildContrastLut(contrastValue) {
  const contrast = Math.max(-100, Math.min(100, Number(contrastValue) || 0))
  const result = new Uint8Array(256)
  if (contrast === 0) {
    for (let value = 0; value < 256; value += 1) result[value] = value
    return result
  }
  const factor = (259 * (contrast + 255)) / (255 * (259 - contrast))
  for (let value = 0; value < 256; value += 1) {
    result[value] = Math.max(0, Math.min(255, Math.round(factor * (value - 128) + 128)))
  }
  return result
}

export function applyContrastLut(source, target, lut) {
  if (!source || !target || source.length !== target.length) {
    throw new Error(t('MRI 对比度缓冲区长度不一致'))
  }
  for (let index = 0; index < source.length; index += 1) target[index] = lut[source[index]]
  return target
}

export function mprDimensions(view, shape) {
  const config = MPR_VIEWS[view]
  if (!config) throw new Error(t('未知 MPR 视图: {0}', view))
  return {
    width: Number(shape[config.widthAxis]),
    height: Number(shape[config.heightAxis]),
  }
}

export function voxelToMprPixel(view, voxel, shape) {
  const [i, j, k] = voxel.map(Number)
  const [xDim, yDim, zDim] = shape.map(Number)
  if (view === 'axial') return [i, yDim - 1 - j]
  if (view === 'coronal') return [i, zDim - 1 - k]
  if (view === 'sagittal') return [j, zDim - 1 - k]
  throw new Error(t('未知 MPR 视图: {0}', view))
}

export function mprPixelToVoxel(view, pixelX, pixelY, cursor, shape) {
  const [xDim, yDim, zDim] = shape.map(Number)
  const [i, j, k] = cursor.map(Number)
  const x = Math.round(Number(pixelX))
  const y = Math.round(Number(pixelY))
  if (view === 'axial') {
    return [clampInt(x, 0, xDim - 1), clampInt(yDim - 1 - y, 0, yDim - 1), clampInt(k, 0, zDim - 1)]
  }
  if (view === 'coronal') {
    return [clampInt(x, 0, xDim - 1), clampInt(j, 0, yDim - 1), clampInt(zDim - 1 - y, 0, zDim - 1)]
  }
  if (view === 'sagittal') {
    return [clampInt(i, 0, xDim - 1), clampInt(x, 0, yDim - 1), clampInt(zDim - 1 - y, 0, zDim - 1)]
  }
  throw new Error(t('未知 MPR 视图: {0}', view))
}

export function voxelIndex(i, j, k, shape) {
  const [xDim, yDim] = shape.map(Number)
  return Number(i) + xDim * (Number(j) + yDim * Number(k))
}

export function mprSourceVoxel(view, pixelX, pixelY, cursor, shape) {
  return mprPixelToVoxel(view, pixelX, pixelY, cursor, shape)
}

export function fitRect(containerWidth, containerHeight, imageWidth, imageHeight, padding = 8) {
  const availableWidth = Math.max(1, Number(containerWidth) - 2 * padding)
  const availableHeight = Math.max(1, Number(containerHeight) - 2 * padding)
  const scale = Math.min(availableWidth / Math.max(1, imageWidth), availableHeight / Math.max(1, imageHeight))
  const width = Math.max(1, imageWidth * scale)
  const height = Math.max(1, imageHeight * scale)
  return {
    x: (Number(containerWidth) - width) / 2,
    y: (Number(containerHeight) - height) / 2,
    width,
    height,
    scaleX: width / Math.max(1, imageWidth),
    scaleY: height / Math.max(1, imageHeight),
  }
}

export function clampInt(value, minimum, maximum) {
  return Math.max(minimum, Math.min(maximum, Math.round(Number(value) || 0)))
}
