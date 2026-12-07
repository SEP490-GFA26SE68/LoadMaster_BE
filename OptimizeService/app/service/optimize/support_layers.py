"""Longest package-support paths. Obstacles are foundations, not graph nodes."""
from collections import deque


def support_layer_counts(supporters):
    """Independent full-graph calculation, O(packages + contacts); reject cycles."""
    parents = [[j for j, _ in edges] for edges in supporters]
    children = [0] * len(parents)
    for edges in parents:
        for j in edges:
            children[j] += 1
    ready = deque(i for i, count in enumerate(children) if not count)
    layers = [1] * len(parents)
    visited = 0
    while ready:
        i = ready.popleft()
        visited += 1
        for j in parents[i]:
            layers[j] = max(layers[j], layers[i] + 1)
            children[j] -= 1
            if children[j] == 0:
                ready.append(j)
    if visited != len(parents):
        raise ValueError("Cyclic package support graph")
    return layers


def support_layer_updates(layers, supporters, direct_supporters):
    """Pure candidate probe: adding one leaf proposes depths for every ancestor.

    Only depth increases propagate; siblings do not add their depths together.
    The caller commits the returned changes only when the placement is accepted.
    """
    changes = {}
    pending = [(j, 2) for j, _ in direct_supporters]
    while pending:
        j, depth = pending.pop()
        if depth <= changes.get(j, int(layers[j])):
            continue
        if depth > len(layers):
            raise ValueError("Cyclic package support graph")
        changes[j] = depth
        pending.extend((parent, depth + 1) for parent, _ in supporters[j])
    return changes


def package_contacts(top, boxes, epsilon=1e-4):
    """Cargo-only contacts, using the service's vertical and overlap-area tolerance.

    Boxes are (x, y, z, l, w, h). Fixed obstacles never enter this graph.
    """
    x, y, z, l, w, _ = top
    if z <= epsilon:
        return []
    edges = []
    for j, (bx, by, bz, bl, bw, bh) in enumerate(boxes):
        if abs(bz + bh - z) > epsilon:
            continue
        dx = max(0.0, min(x + l, bx + bl) - max(x, bx))
        dy = max(0.0, min(y + w, by + bw) - max(y, by))
        if dx * dy > epsilon:
            edges.append((j, dx * dy))
    return edges
