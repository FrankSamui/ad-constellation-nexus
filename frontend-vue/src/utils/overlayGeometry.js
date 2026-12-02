export const MAX_ROI_SURFACES = 12

export function packedVoxelFieldForRole(role) {
  return role === 'GM' ? 'gm_display_voxel_set' : 'display_voxel_set'
}

export function normalizePackedVoxelSet(payload) {
  if (!payload || typeof payload !== 'object') return null
  const shape = Array.from(payload.shape || []).slice(0, 3).map(Number)
  if (shape.length !== 3 || shape.some(value => !Number.isInteger(value) || value < 1)) return null
  const voxelCount = shape[0] * shape[1] * shape[2]
  const flatIndex = Array.from(payload.flat_index || payload.flatIndex || [])
    .map(Number)
    .filter(value => Number.isInteger(value) && value >= 0 && value < voxelCount)
  if (!flatIndex.length) return null
  return { shape, flatIndex }
}

export function unionPackedVoxelSets(payloads) {
  const normalized = payloads.map(normalizePackedVoxelSet).filter(Boolean)
  if (!normalized.length) return null
  const shape = normalized[0].shape
  const sameShape = normalized.filter(item => item.shape.every((value, axis) => value === shape[axis]))
  if (!sameShape.length) return null
  const union = new Set()
  sameShape.forEach(item => item.flatIndex.forEach(value => union.add(value)))
  if (!union.size) return null
  return { shape: [...shape], flatIndex: Uint32Array.from([...union].sort((left, right) => left - right)) }
}

export function clusterPackedVoxelSet(cluster, role, gmNodeLookup = null) {
  const fieldName = packedVoxelFieldForRole(role)
  const payloads = (cluster?.nodes || []).map(node => {
    if (role !== 'GM') return node?.[fieldName]
    const nodeIndex = Number(node?.node_index)
    const gmNode = Number.isInteger(nodeIndex) ? gmNodeLookup?.get(nodeIndex) : null
    return gmNode?.[fieldName]
  })
  return unionPackedVoxelSets(payloads)
}


export function normalizedTexturePixel(value, size) {
  const dimension = Math.max(1, Number(size) || 1)
  const normalized = Math.max(0, Math.min(1, Number(value) || 0))
  return Math.min(dimension - 1, Math.floor(normalized * dimension))
}

export function proxyDimensions(shape, axis) {
  const [dimensionI, dimensionJ, dimensionK] = shape
  if (axis === 2) return [dimensionI, dimensionJ]
  if (axis === 1) return [dimensionI, dimensionK]
  return [dimensionJ, dimensionK]
}

export function packedVoxelSlicePixels(voxelSet, axis, sliceIndex) {
  const normalized = normalizePackedVoxelSet(voxelSet)
  if (!normalized) return new Uint32Array(0)
  const [dimensionI, dimensionJ, dimensionK] = normalized.shape
  const [width] = proxyDimensions(normalized.shape, axis)
  const pixels = []
  const jk = dimensionJ * dimensionK
  for (const flat of normalized.flatIndex) {
    const i = Math.floor(flat / jk)
    const remainder = flat - i * jk
    const j = Math.floor(remainder / dimensionK)
    const k = remainder - j * dimensionK
    let column
    let row
    if (axis === 2) {
      if (k !== sliceIndex) continue
      column = i
      row = dimensionJ - 1 - j
    } else if (axis === 1) {
      if (j !== sliceIndex) continue
      column = i
      row = dimensionK - 1 - k
    } else {
      if (i !== sliceIndex) continue
      column = j
      row = dimensionK - 1 - k
    }
    pixels.push(row * width + column)
  }
  return Uint32Array.from(pixels)
}

export function rasterizeClusterSlice(clusterSupports, axis, sliceIndex, colorForCluster) {
  if (!clusterSupports.length) return null
  const shape = clusterSupports.find(item => item.voxelSet)?.voxelSet?.shape
  if (!shape) return null
  const [width, height] = proxyDimensions(shape, axis)
  const rgba = new Uint8Array(width * height * 4)
  const hitMap = new Int32Array(width * height)
  hitMap.fill(-1)
  const alphaStrength = new Uint8Array(width * height)
  let visiblePixels = 0

  for (const item of clusterSupports) {
    const pixels = packedVoxelSlicePixels(item.voxelSet, axis, sliceIndex)
    if (!pixels.length) continue
    const color = colorForCluster(item.cluster).map(channel => Math.round(Math.max(0, Math.min(1, Number(channel) || 0)) * 255))
    const clusterIndex = Number(item.cluster?.cluster_index ?? item.cluster?.cluster_id ?? 0)
    for (const pixel of pixels) {
      if (color[3] < alphaStrength[pixel]) continue
      const target = pixel * 4
      rgba[target] = color[0]
      rgba[target + 1] = color[1]
      rgba[target + 2] = color[2]
      rgba[target + 3] = color[3]
      hitMap[pixel] = clusterIndex
      alphaStrength[pixel] = color[3]
      visiblePixels += 1
    }
  }

  return visiblePixels ? { width, height, rgba, hitMap, alphaMap: alphaStrength } : null
}

export function selectRoiLabels(labels) {
  return Array.from(labels || [])
    .filter(item => Number(item?.overlayLabel) > 0)
    .slice(0, MAX_ROI_SURFACES)
}

export function selectRoiSurfaceLabels(labels) {
  return Array.from(labels || [])
    .filter(item => Number(item?.overlayLabel) > 0 && item?.displayMask?.data)
    .slice(0, MAX_ROI_SURFACES)
}

export function buildRoiFallbackMasks(labelValues, shape, labels) {
  const dimensions = Array.from(shape || []).slice(0, 3).map(Number)
  if (
    !labelValues || dimensions.length !== 3 ||
    dimensions.some(value => !Number.isInteger(value) || value < 1) ||
    labelValues.length !== dimensions[0] * dimensions[1] * dimensions[2]
  ) return new Map()

  const selected = selectRoiLabels(labels)
  const bounds = new Map(selected.map(item => [Number(item.overlayLabel), {
    minimum: [Number.POSITIVE_INFINITY, Number.POSITIVE_INFINITY, Number.POSITIVE_INFINITY],
    maximum: [Number.NEGATIVE_INFINITY, Number.NEGATIVE_INFINITY, Number.NEGATIVE_INFINITY],
    count: 0,
  }]))
  if (!bounds.size) return new Map()

  const [dimensionI, dimensionJ] = dimensions
  const planeSize = dimensionI * dimensionJ
  for (let index = 0; index < labelValues.length; index += 1) {
    const state = bounds.get(Number(labelValues[index]))
    if (!state) continue
    const k = Math.floor(index / planeSize)
    const remainder = index - k * planeSize
    const j = Math.floor(remainder / dimensionI)
    const i = remainder - j * dimensionI
    const coordinate = [i, j, k]
    for (let axis = 0; axis < 3; axis += 1) {
      state.minimum[axis] = Math.min(state.minimum[axis], coordinate[axis])
      state.maximum[axis] = Math.max(state.maximum[axis], coordinate[axis])
    }
    state.count += 1
  }

  const masks = new Map()
  for (const [overlayLabel, state] of bounds) {
    if (!state.count) continue
    const croppedShape = state.maximum.map((value, axis) => value - state.minimum[axis] + 3)
    const originIndex = state.minimum.map(value => value - 1)
    masks.set(overlayLabel, {
      shape: croppedShape,
      originIndex,
      values: new Uint8Array(croppedShape[0] * croppedShape[1] * croppedShape[2]),
      minimum: state.minimum,
    })
  }
  if (!masks.size) return masks

  for (let index = 0; index < labelValues.length; index += 1) {
    const mask = masks.get(Number(labelValues[index]))
    if (!mask) continue
    const k = Math.floor(index / planeSize)
    const remainder = index - k * planeSize
    const j = Math.floor(remainder / dimensionI)
    const i = remainder - j * dimensionI
    const localI = i - mask.minimum[0] + 1
    const localJ = j - mask.minimum[1] + 1
    const localK = k - mask.minimum[2] + 1
    const localIndex = localI + mask.shape[0] * (localJ + mask.shape[1] * localK)
    mask.values[localIndex] = 1
  }

  for (const mask of masks.values()) delete mask.minimum
  return masks
}
