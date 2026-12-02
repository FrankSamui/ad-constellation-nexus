const DEFAULT_SAMPLE_LIMIT = 1_000_000

function scaledSanitizedValue(values, index, slope, intercept) {
  const value = Number(values[index]) * slope + intercept
  return Number.isFinite(value) ? value : 0
}

function percentile(sorted, ratio) {
  if (!sorted.length) return 0
  const bounded = Math.max(0, Math.min(1, Number(ratio)))
  const position = (sorted.length - 1) * bounded
  const lower = Math.floor(position)
  const upper = Math.ceil(position)
  if (lower === upper) return Number(sorted[lower])
  const weight = position - lower
  return Number(sorted[lower]) * (1 - weight) + Number(sorted[upper]) * weight
}

function normalizationWindow(
  values,
  safeLength,
  slope,
  intercept,
  lowerPercentile,
  upperPercentile,
  sampleLimit,
) {
  let rawMinimum = Number.POSITIVE_INFINITY
  let rawMaximum = Number.NEGATIVE_INFINITY
  for (let index = 0; index < safeLength; index += 1) {
    const value = scaledSanitizedValue(values, index, slope, intercept)
    if (value < rawMinimum) rawMinimum = value
    if (value > rawMaximum) rawMaximum = value
  }

  const requestedSamples = Math.max(1, Math.min(safeLength, Number(sampleLimit) || DEFAULT_SAMPLE_LIMIT))
  const samples = new Float64Array(requestedSamples)
  if (requestedSamples === safeLength) {
    for (let index = 0; index < safeLength; index += 1) {
      samples[index] = scaledSanitizedValue(values, index, slope, intercept)
    }
  } else {
    const stride = safeLength / requestedSamples
    for (let sampleIndex = 0; sampleIndex < requestedSamples; sampleIndex += 1) {
      const index = Math.min(safeLength - 1, Math.floor((sampleIndex + 0.5) * stride))
      samples[sampleIndex] = scaledSanitizedValue(values, index, slope, intercept)
    }
  }

  samples.sort()
  let low = percentile(samples, Number(lowerPercentile) / 100)
  let high = percentile(samples, Number(upperPercentile) / 100)
  const percentileTolerance = Math.max(1, Math.abs(low), Math.abs(high)) * 1e-12
  if (!Number.isFinite(low) || !Number.isFinite(high) || high - low <= percentileTolerance) {
    low = rawMinimum
    high = rawMaximum
  }

  return {
    low,
    high,
    sourceRange: [rawMinimum, rawMaximum],
    sampledValueCount: requestedSamples,
  }
}

function normalizedByte(value, low, high) {
  const span = high - low
  const tolerance = Math.max(1, Math.abs(low), Math.abs(high)) * 1e-12
  if (!(span > tolerance)) return 0
  const clipped = Math.max(low, Math.min(high, value))
  return Math.max(0, Math.min(255, Math.round((clipped - low) * 255 / span)))
}

/**
 * Match the predecessor viewer's stable MRI display normalization:
 * sanitize NaN/Infinity to zero, clip to the 1st/99th percentiles, then map
 * to uint8. A deterministic evenly-spaced sample keeps browser memory bounded.
 */
export function normalizeNiftiToUint8(
  values,
  length,
  slope = 1,
  intercept = 0,
  lowerPercentile = 1,
  upperPercentile = 99,
  sampleLimit = DEFAULT_SAMPLE_LIMIT,
) {
  const safeLength = Math.max(0, Math.min(Number(length) || 0, values?.length || 0))
  if (!safeLength) {
    return {
      values: new Uint8Array(0),
      sourceRange: [0, 0],
      displayRange: [0, 0],
      sampledValueCount: 0,
    }
  }

  const window = normalizationWindow(
    values,
    safeLength,
    slope,
    intercept,
    lowerPercentile,
    upperPercentile,
    sampleLimit,
  )
  const output = new Uint8Array(safeLength)
  for (let index = 0; index < safeLength; index += 1) {
    output[index] = normalizedByte(
      scaledSanitizedValue(values, index, slope, intercept),
      window.low,
      window.high,
    )
  }

  return {
    values: output,
    sourceRange: window.sourceRange,
    displayRange: [window.low, window.high],
    sampledValueCount: window.sampledValueCount,
  }
}

function canonicalSourceTraversal(orientation) {
  const [sourceX, sourceY] = orientation.sourceShape
  const sourceStrides = [1, sourceX, sourceX * sourceY]
  const steps = [0, 0, 0]
  let baseIndex = 0
  for (let outputAxis = 0; outputAxis < 3; outputAxis += 1) {
    const sourceAxis = orientation.outputToSource[outputAxis]
    const sourceStride = sourceStrides[sourceAxis]
    const flipped = Boolean(orientation.outputFlips[outputAxis])
    steps[outputAxis] = flipped ? -sourceStride : sourceStride
    if (flipped) baseIndex += (orientation.sourceShape[sourceAxis] - 1) * sourceStride
  }
  return { baseIndex, steps }
}

/**
 * Normalize and write directly into canonical RAS+ order. This replaces the
 * former full-size normalized array followed by a second full-size reoriented
 * array, reducing the peak memory of a 100 MB MRI by roughly one voxel volume.
 */
export function normalizeAndReorientNiftiToUint8(
  values,
  length,
  orientation,
  slope = 1,
  intercept = 0,
  lowerPercentile = 1,
  upperPercentile = 99,
  sampleLimit = DEFAULT_SAMPLE_LIMIT,
) {
  const safeLength = Math.max(0, Math.min(Number(length) || 0, values?.length || 0))
  if (!safeLength) return normalizeNiftiToUint8(values, 0)

  const window = normalizationWindow(
    values,
    safeLength,
    slope,
    intercept,
    lowerPercentile,
    upperPercentile,
    sampleLimit,
  )
  const [outputX, outputY, outputZ] = orientation.outputShape
  const output = new Uint8Array(outputX * outputY * outputZ)
  const traversal = canonicalSourceTraversal(orientation)
  let outputIndex = 0
  let sourceK = traversal.baseIndex
  for (let k = 0; k < outputZ; k += 1, sourceK += traversal.steps[2]) {
    let sourceJ = sourceK
    for (let j = 0; j < outputY; j += 1, sourceJ += traversal.steps[1]) {
      let sourceIndex = sourceJ
      for (let i = 0; i < outputX; i += 1, sourceIndex += traversal.steps[0]) {
        output[outputIndex] = normalizedByte(
          scaledSanitizedValue(values, sourceIndex, slope, intercept),
          window.low,
          window.high,
        )
        outputIndex += 1
      }
    }
  }

  return {
    values: output,
    sourceRange: window.sourceRange,
    displayRange: [window.low, window.high],
    sampledValueCount: window.sampledValueCount,
  }
}

/**
 * The web slider uses human-friendly thousand-scaled values so 6000 equals
 * the predecessor's effective opacity scale 6.0 and 24000 equals 24.0.
 */
export function opacitySliderToScale(value) {
  return Math.max(0, Number(value) || 0) / 1000
}
