function finitePositive(value, fallback = 1) {
  const numeric = Number(value)
  return Number.isFinite(numeric) && numeric > 0 ? numeric : fallback
}

export function fitImageRect(containerWidth, containerHeight, imageWidth, imageHeight) {
  const width = finitePositive(containerWidth)
  const height = finitePositive(containerHeight)
  const sourceWidth = finitePositive(imageWidth)
  const sourceHeight = finitePositive(imageHeight)
  const scale = Math.min(width / sourceWidth, height / sourceHeight)
  const renderedWidth = sourceWidth * scale
  const renderedHeight = sourceHeight * scale
  return {
    left: (width - renderedWidth) / 2,
    top: (height - renderedHeight) / 2,
    width: renderedWidth,
    height: renderedHeight,
  }
}

export function mapMprPointer(view, localX, localY, target, maxima) {
  const x = Number(localX)
  const y = Number(localY)
  if (!target || !Number.isFinite(x) || !Number.isFinite(y)) return null
  if (
    x < target.left || x > target.left + target.width ||
    y < target.top || y > target.top + target.height
  ) return null

  const horizontal = Math.max(0, Math.min(1, (x - target.left) / finitePositive(target.width)))
  const vertical = Math.max(0, Math.min(1, (y - target.top) / finitePositive(target.height)))
  const iMax = Math.max(0, Number(maxima?.i) || 0)
  const jMax = Math.max(0, Number(maxima?.j) || 0)
  const kMax = Math.max(0, Number(maxima?.k) || 0)

  if (view === 'sagittal') {
    return { j: Math.round(horizontal * jMax), k: Math.round((1 - vertical) * kMax) }
  }
  if (view === 'coronal') {
    return { i: Math.round(horizontal * iMax), k: Math.round((1 - vertical) * kMax) }
  }
  if (view === 'axial') {
    return { i: Math.round(horizontal * iMax), j: Math.round((1 - vertical) * jMax) }
  }
  return null
}
