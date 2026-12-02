const COVARIATE_NAMES = new Set([
  'vol_TIV',
  'sex',
  'age',
  'education',
  'mri_field_str',
])

export function attributionValue(item) {
  const value = item?.scoreAlpha ?? item?.score_alpha ?? item?.alpha ?? item?.value
  const numeric = Number(value)
  return Number.isFinite(numeric) ? Math.max(-1, Math.min(1, numeric)) : 0
}

export function formatPerMille(value) {
  const result = Math.abs(Number(value) || 0) * 1000
  const digits = result >= 10 ? 1 : 2
  const text = result.toFixed(digits).replace(/0+$/, '').replace(/\.$/, '')
  return `${text}‰`
}

export function tabFeatureAttributionItems(explanation = {}, result = {}, inputSnapshot = {}) {
  const provided = Array.isArray(explanation.featureItems) ? explanation.featureItems : []
  if (provided.length) {
    return provided
      .filter(item => item?.significant !== false && !COVARIATE_NAMES.has(String(item?.feature_name ?? item?.featureName ?? '')))
      .map(item => ({
        ...item,
        label: String(item?.feature_name ?? item?.featureName ?? item?.label ?? ''),
        scoreAlpha: attributionValue(item),
      }))
  }

  const columns = Array.isArray(explanation.featureColumns) && explanation.featureColumns.length
    ? explanation.featureColumns
    : Object.keys(result?.featureFrame || inputSnapshot?.features || {})
  const values = Array.isArray(explanation.tabAttributions) ? explanation.tabAttributions : []
  const mask = Array.isArray(explanation.tabSignificanceMask) ? explanation.tabSignificanceMask : []
  const declaredDenominator = Number(explanation.tabAlphaDenominator)
  const denominator = Number.isFinite(declaredDenominator) && declaredDenominator > 0
    ? declaredDenominator
    : values.reduce((sum, value) => sum + Math.abs(Number(value) || 0), 0)

  return columns.flatMap((name, index) => {
    if (COVARIATE_NAMES.has(String(name)) || mask[index] === false || Number(mask[index]) === 0) return []
    const signed = Number(values[index])
    if (!Number.isFinite(signed) || denominator <= 1e-12) return []
    return [{
      label: String(name),
      scoreSigned: signed,
      scoreAlpha: Math.max(-1, Math.min(1, signed / denominator)),
      significant: true,
    }]
  })
}
