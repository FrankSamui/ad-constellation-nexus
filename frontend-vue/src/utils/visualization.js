function nodeIndexOf(node) {
  const value = Number(node?.node_index ?? node?.nodeIndex)
  return Number.isInteger(value) ? value : null
}

export function hydrateClusters(visualization, clusters = visualization?.clusters) {
  const nativeNodes = visualization?.native?.nodes || visualization?.nodes || []
  const nodeLookup = new Map()
  for (const node of nativeNodes) {
    const index = nodeIndexOf(node)
    if (index != null) nodeLookup.set(index, node)
  }
  return Array.from(clusters || []).map(cluster => {
    if (Array.isArray(cluster?.nodes) && cluster.nodes.length) return cluster
    const ids = cluster?.nodeIds || cluster?.node_ids || []
    const nodes = Array.from(ids).map(Number).map(id => nodeLookup.get(id)).filter(Boolean)
    return { ...cluster, nodes }
  })
}

export function hydrateVisualization(visualization) {
  if (!visualization || typeof visualization !== 'object') return visualization || {}
  return {
    ...visualization,
    clusters: hydrateClusters(visualization, visualization.clusters),
  }
}
