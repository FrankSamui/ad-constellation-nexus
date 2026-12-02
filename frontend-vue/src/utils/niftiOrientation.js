import { t } from '@/i18n'

function matrixValue(matrix, row, column) {
  if (Array.isArray(matrix?.[row]) || ArrayBuffer.isView(matrix?.[row])) {
    return Number(matrix[row][column])
  }
  if (Array.isArray(matrix) || ArrayBuffer.isView(matrix)) {
    return Number(matrix[row * 4 + column])
  }
  return row === column ? 1 : 0
}

function permutations(values) {
  if (values.length <= 1) return [values]
  return values.flatMap((value, index) => permutations(
    values.filter((_, itemIndex) => itemIndex !== index),
  ).map(rest => [value, ...rest]))
}

export function buildCanonicalOrientation(affine, sourceShape, fallbackSpacing) {
  const direction = Array.from({ length: 3 }, () => Array(3).fill(0))
  const sourceSpacing = []

  for (let sourceAxis = 0; sourceAxis < 3; sourceAxis += 1) {
    const column = [0, 1, 2].map(worldAxis => matrixValue(affine, worldAxis, sourceAxis))
    const zoom = Math.hypot(...column) || fallbackSpacing[sourceAxis] || 1
    sourceSpacing[sourceAxis] = zoom
    column.forEach((value, worldAxis) => {
      direction[worldAxis][sourceAxis] = value / zoom
    })
  }

  let bestPermutation = [0, 1, 2]
  let bestScore = Number.NEGATIVE_INFINITY
  for (const sourceToWorld of permutations([0, 1, 2])) {
    const score = sourceToWorld.reduce(
      (sum, worldAxis, sourceAxis) => sum + Math.abs(direction[worldAxis][sourceAxis]),
      0,
    )
    if (score > bestScore) {
      bestScore = score
      bestPermutation = sourceToWorld
    }
  }

  const sourceSigns = bestPermutation.map(
    (worldAxis, sourceAxis) => direction[worldAxis][sourceAxis] < 0 ? -1 : 1,
  )
  const outputToSource = [0, 1, 2].map(worldAxis => bestPermutation.indexOf(worldAxis))
  if (outputToSource.some(sourceAxis => sourceAxis < 0)) {
    throw new Error(t('无法从 NIfTI affine 解析解剖方向'))
  }

  const positiveCodes = ['R', 'A', 'S']
  const negativeCodes = ['L', 'P', 'I']
  const sourceCode = bestPermutation.map((worldAxis, sourceAxis) => (
    sourceSigns[sourceAxis] > 0 ? positiveCodes[worldAxis] : negativeCodes[worldAxis]
  )).join('')
  const outputFlips = outputToSource.map(sourceAxis => sourceSigns[sourceAxis] < 0)

  return {
    sourceCode,
    sourceShape: [...sourceShape],
    sourceSpacing,
    sourceToWorld: bestPermutation,
    sourceSigns,
    outputToSource,
    outputFlips,
    outputShape: outputToSource.map(sourceAxis => sourceShape[sourceAxis]),
    outputSpacing: outputToSource.map(sourceAxis => sourceSpacing[sourceAxis]),
  }
}

export function reorientTypedArray(values, orientation) {
  const isIdentity = orientation.outputToSource.every((sourceAxis, outputAxis) => sourceAxis === outputAxis)
    && orientation.outputFlips.every(value => !value)
    && orientation.outputShape.every((value, axis) => value === orientation.sourceShape[axis])
  if (isIdentity) return values

  const [sourceX, sourceY] = orientation.sourceShape
  const [outputX, outputY, outputZ] = orientation.outputShape
  const result = new values.constructor(outputX * outputY * outputZ)
  let outputIndex = 0

  for (let k = 0; k < outputZ; k += 1) {
    for (let j = 0; j < outputY; j += 1) {
      for (let i = 0; i < outputX; i += 1) {
        const outputCoord = [i, j, k]
        const sourceCoord = [0, 0, 0]
        for (let outputAxis = 0; outputAxis < 3; outputAxis += 1) {
          const sourceAxis = orientation.outputToSource[outputAxis]
          const coordinate = outputCoord[outputAxis]
          sourceCoord[sourceAxis] = orientation.outputFlips[outputAxis]
            ? orientation.sourceShape[sourceAxis] - 1 - coordinate
            : coordinate
        }
        const sourceIndex = sourceCoord[0] + sourceX * (sourceCoord[1] + sourceY * sourceCoord[2])
        result[outputIndex] = values[sourceIndex]
        outputIndex += 1
      }
    }
  }
  return result
}

export function voxelToCanonical(rawCoord, orientation) {
  if (!orientation) return rawCoord.map(Number)
  const output = [0, 0, 0]
  for (let outputAxis = 0; outputAxis < 3; outputAxis += 1) {
    const sourceAxis = orientation.outputToSource[outputAxis]
    const coordinate = Number(rawCoord[sourceAxis])
    output[outputAxis] = orientation.outputFlips[outputAxis]
      ? orientation.sourceShape[sourceAxis] - 1 - coordinate
      : coordinate
  }
  return output
}
