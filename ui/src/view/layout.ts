import dagre from "@dagrejs/dagre";
import type { Edge, Node } from "@xyflow/react";

export function layoutGraph<N extends Node, E extends Edge>(
  nodes: N[],
  edges: E[],
): { nodes: N[]; edges: E[] } {
  if (!nodes.length) return { nodes, edges };
  const graph = new dagre.graphlib.Graph({ multigraph: true });
  graph.setDefaultEdgeLabel(() => ({}));
  graph.setGraph({ rankdir: "LR", nodesep: 48, ranksep: 118, marginx: 42, marginy: 40 });

  for (const node of nodes) {
    const width = Number(node.width ?? node.measured?.width ?? 286);
    const height = Number(node.height ?? node.measured?.height ?? node.data?.height ?? 112);
    graph.setNode(node.id, { width, height });
  }
  for (const edge of edges) {
    graph.setEdge(edge.source, edge.target, {}, edge.id);
  }
  dagre.layout(graph);

  const laidOutNodes = nodes.map((node) => {
    const position = graph.node(node.id);
    const width = Number(node.width ?? node.measured?.width ?? 286);
    const height = Number(node.height ?? node.measured?.height ?? node.data?.height ?? 112);
    return {
      ...node,
      position: { x: position.x - width / 2, y: position.y - height / 2 },
      style: { ...node.style, width },
    };
  });
  return { nodes: laidOutNodes, edges };
}
