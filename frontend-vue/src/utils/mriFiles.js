export function isNiftiFileName(name) {
  const lower = String(name || '').toLowerCase()
  return lower.endsWith('.nii') || lower.endsWith('.nii.gz')
}

export function stripNiftiExtension(name) {
  return String(name || '').replace(/\.nii(?:\.gz)?$/i, '')
}

export function isOriginalMriName(name) {
  if (!isNiftiFileName(name)) return false
  const lower = String(name || '').toLowerCase()
  return !lower.startsWith('mwp1') && !lower.startsWith('y_')
}

export function expectedCompanionNames(originalName) {
  if (!isOriginalMriName(originalName)) {
    return { gm: '', deformation: '' }
  }
  const stem = stripNiftiExtension(originalName)
  const extension = String(originalName).toLowerCase().endsWith('.nii.gz') ? '.nii.gz' : '.nii'
  return {
    gm: `mwp1${stem}${extension}`,
    deformation: `y_${stem}${extension}`,
  }
}

export function identifyMriCompanions(inputFiles) {
  const files = Array.from(inputFiles || []).filter(file => isNiftiFileName(file?.name))
  const originals = files.filter(file => isOriginalMriName(file?.name))

  if (originals.length !== 1) {
    return {
      files,
      originals,
      original: null,
      gm: null,
      deformation: null,
      examDate: '',
      expected: { gm: '', deformation: '' },
    }
  }

  const original = originals[0]
  const originalName = original.name.toLowerCase()
  const originalStem = stripNiftiExtension(original.name).toLowerCase()
  const gm = files.find(file => file.name.toLowerCase() === `mwp1${originalName}`)
    || files.find(file => stripNiftiExtension(file.name).toLowerCase() === `mwp1${originalStem}`)
    || null
  const deformation = files.find(file => file.name.toLowerCase() === `y_${originalName}`)
    || files.find(file => stripNiftiExtension(file.name).toLowerCase() === `y_${originalStem}`)
    || null
  const dateMatch = original.name.match(/---(\d{4}-\d{2}-\d{2})---/)

  return {
    files,
    originals,
    original,
    gm,
    deformation,
    examDate: dateMatch?.[1] || '',
    expected: expectedCompanionNames(original.name),
  }
}
