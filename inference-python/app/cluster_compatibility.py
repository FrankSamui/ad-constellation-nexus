from __future__ import annotations

from typing import Any

import numpy as np


def _attention_lookup(layer_payload: dict[str, Any]) -> dict[tuple[int, int], float]:
    edge_index = np.asarray(layer_payload.get("edge_index") or [], dtype=np.int64)
    weights = np.asarray(layer_payload.get("weights") or [], dtype=np.float32).reshape(-1)
    if edge_index.ndim == 2 and edge_index.shape[0] != 2 and edge_index.shape[1] == 2:
        edge_index = edge_index.T
    lookup: dict[tuple[int, int], float] = {}
    if edge_index.ndim != 2 or edge_index.shape[0] != 2:
        return lookup
    for edge_id, (source, target) in enumerate(edge_index.T):
        if edge_id >= weights.size:
            break
        lookup[(int(source), int(target))] = float(abs(weights[edge_id]))
    return lookup


def _lookup_edge_scalar(lookup: dict[tuple[int, int], float], source: int, target: int) -> float:
    if (source, target) in lookup:
        return float(lookup[(source, target)])
    if (target, source) in lookup:
        return float(lookup[(target, source)])
    return 0.0


def family_edge_weights(
    graph_payload: dict[str, Any], edge_index: np.ndarray, nodes: list[dict[str, Any]]
) -> np.ndarray:
    """Reproduce the predecessor's GAT/GCN family-edge weighting exactly."""
    score_lookup = {int(item.get("node_index", -1)): float(item.get("score_signed", 0.0)) for item in nodes}
    encoder = str(graph_payload.get("graph_encoder_type", "gcn")).lower().strip()
    base_edge_attr = np.asarray(graph_payload.get("base_edge_attr") or [], dtype=np.float32).reshape(-1)
    effective_edge_weight = np.asarray(graph_payload.get("effective_edge_weight") or [], dtype=np.float32).reshape(-1)
    weights = np.zeros(edge_index.shape[1], dtype=np.float32)

    if encoder == "gat":
        attention = graph_payload.get("attention_payload") or {}
        lambda_attention = float(attention.get("lambda_attention", 0.5))
        beta = float(attention.get("beta", 1.0))
        gamma = float(attention.get("gamma", 1.0))
        first = _attention_lookup(attention.get("layer1") or {})
        second = _attention_lookup(attention.get("layer2") or {})
        for edge_id, (source, target) in enumerate(edge_index.T):
            source_i, target_i = int(source), int(target)
            base_value = abs(float(base_edge_attr[edge_id])) if edge_id < base_edge_attr.size else 1.0
            a1 = _lookup_edge_scalar(first, source_i, target_i)
            a2 = _lookup_edge_scalar(second, source_i, target_i)
            if a1 > 0.0 and a2 > 0.0:
                attention_value = lambda_attention * a1 + (1.0 - lambda_attention) * a2
            else:
                attention_value = max(a1, a2)
            score_term = np.sqrt(abs(score_lookup.get(source_i, 0.0) * score_lookup.get(target_i, 0.0)))
            weights[edge_id] = float((abs(base_value) ** beta) * (max(attention_value, 0.0) ** gamma) * score_term)
    else:
        relation = graph_payload.get("relation_payload") or {}
        mu = float(relation.get("mu", 0.5))
        beta = float(relation.get("beta", 1.0))
        gamma = float(relation.get("gamma", 1.0))
        first = np.asarray(relation.get("layer1") or [], dtype=np.float32).reshape(-1)
        second = np.asarray(relation.get("layer2") or [], dtype=np.float32).reshape(-1)
        for edge_id, (source, target) in enumerate(edge_index.T):
            source_i, target_i = int(source), int(target)
            effective = abs(float(effective_edge_weight[edge_id])) if edge_id < effective_edge_weight.size else 1.0
            k1 = float(first[edge_id]) if edge_id < first.size else 0.0
            k2 = float(second[edge_id]) if edge_id < second.size else 0.0
            kappa = mu * k1 + (1.0 - mu) * k2
            score_term = np.sqrt(abs(score_lookup.get(source_i, 0.0) * score_lookup.get(target_i, 0.0)))
            weights[edge_id] = float((abs(effective) ** beta) * (max(kappa, 0.0) ** gamma) * score_term)
    return weights


def top_rois(nodes: list[dict[str, Any]]) -> list[int]:
    """Use the predecessor's frequency-first ROI ordering exactly."""
    roi_ids = [int(node.get("roi_id", 0)) for node in nodes]
    ordered = sorted(set(roi_ids), key=roi_ids.count, reverse=True)
    return [int(value) for value in ordered[:3]]


def predecessor_cluster_nodes(nodes: list[dict[str, Any]]) -> list[dict[str, Any]]:
    """Use the predecessor's display-voxel coordinates for Leiden distance checks."""
    prepared: list[dict[str, Any]] = []
    for node in nodes:
        coord = node.get("display_coord") or node.get("coord") or [0.0, 0.0, 0.0]
        prepared.append({**node, "coord": [float(value) for value in list(coord)[:3]]})
    return prepared
