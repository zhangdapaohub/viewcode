import type { Edge, Node } from "@xyflow/react";
import type { CallSite, GraphClass, GraphFocus, GraphMethod, ProjectGraph } from "../types";
import type { ClassNodeData } from "./ClassNode";
import { layoutGraph } from "./layout";
import { callRows } from "./calls";

const MAX_VISIBLE_CLASSES = 120;
const MAX_VISIBLE_METHODS = 1_200;
const MAX_LINKS = 800;
const MAX_EDGES = 240;

interface CallLink {
  sourceClassId: string;
  sourceMethod: GraphMethod;
  call: CallSite;
  context?: boolean;
}

export function buildVisibleGraph(
  graph: ProjectGraph,
  selectedRoot: string,
  expandedClasses: Set<string>,
  openMethods: Set<string>,
  onToggleClass: (id: string) => void,
  onToggleMethod: (id: string) => void,
  onJump: (file: string, line: number) => void,
  options: { focus?: GraphFocus | null; onFocus?: (focus: GraphFocus) => void } = {},
): { nodes: Node<ClassNodeData>[]; edges: Edge[]; overflow: number } {
  const classById = new Map(graph.classes.map((classNode) => [classNode.id, classNode]));
  const methodById = new Map<string, { graphClass: GraphClass; method: GraphMethod }>();
  for (const graphClass of graph.classes) {
    for (const method of graphClass.methods) methodById.set(method.id, { graphClass, method });
  }

  const focus = options.focus;
  const focusClass = focus?.kind === "class" ? focus.id : focus ? methodById.get(focus.id)?.graphClass.id : undefined;
  const roots = focus ? (focusClass ? [focusClass] : []) : selectedRoot === "all" ? graph.entryClassIds : [selectedRoot];
  const focusSeeds = new Set<string>();
  const reachableClasses = new Set<string>();
  const reachableMethods = new Set<string>();
  const reachableLinks: CallLink[] = [];
  const queue: Array<{ classId: string; method: GraphMethod; depth: number }> = [];
  let truncated = false;
  const admit = (classId: string, methodId: string) => {
    if ((!reachableClasses.has(classId) && reachableClasses.size >= MAX_VISIBLE_CLASSES)
      || (!reachableMethods.has(methodId) && reachableMethods.size >= MAX_VISIBLE_METHODS)) {
      truncated = true;
      return false;
    }
    reachableClasses.add(classId);
    return true;
  };
  for (const rootId of roots) {
    const root = classById.get(rootId);
    if (!root) continue;
    const rootMethodIds = focus?.kind === "method" ? [focus.id] : focus?.kind === "class" ? root.methods.map(method => method.id) : root.entryMethodIds.length
      ? root.entryMethodIds
      : root.methods.filter((method) => method.publicMethod).map((method) => method.id);
    for (const methodId of rootMethodIds) {
      const target = methodById.get(methodId);
      if (target && !reachableMethods.has(methodId) && admit(rootId, methodId)) {
        reachableMethods.add(methodId);
        focusSeeds.add(methodId);
        queue.push({ classId: rootId, method: target.method, depth: 0 });
      }
    }
  }

  // Additional callers enter as context. Opening one of their methods must
  // reveal that whole method's outbound source calls as well.
  for (const methodId of focus ? [] : openMethods) {
    const source = methodById.get(methodId);
    if (!source || reachableMethods.has(methodId) || !admit(source.graphClass.id, methodId)) continue;
    reachableClasses.add(source.graphClass.id);
    reachableMethods.add(methodId);
    queue.push({ classId: source.graphClass.id, method: source.method, depth: 0 });
  }

  let cursor = 0;
  for (; cursor < queue.length && reachableLinks.length < MAX_LINKS; cursor++) {
    const current = queue[cursor];
    reachableClasses.add(current.classId);
    for (const call of current.method.calls) {
      const target = call.targetMethodId ? methodById.get(call.targetMethodId) : undefined;
      if (!target) continue;
      const targetClassId = target.graphClass.id;
      if (!admit(targetClassId, target.method.id)) continue;
      if (reachableLinks.length >= MAX_LINKS) { truncated = true; break; }
      reachableLinks.push({ sourceClassId: current.classId, sourceMethod: current.method, call });
      reachableClasses.add(targetClassId);
      if (!reachableMethods.has(target.method.id)) {
        reachableMethods.add(target.method.id);
        queue.push({ classId: targetClassId, method: target.method, depth: current.depth + 1 });
      }
    }
  }
  truncated ||= cursor < queue.length;

  const incomingCalls = new Map<string, CallLink[]>();
  for (const graphClass of graph.classes) {
    for (const method of graphClass.methods) {
      for (const call of method.calls) {
        if (!call.targetMethodId) continue;
        const list = incomingCalls.get(call.targetMethodId) ?? [];
        list.push({ sourceClassId: graphClass.id, sourceMethod: method, call });
        incomingCalls.set(call.targetMethodId, list);
      }
    }
  }

  const methodsByClass = new Map<string, GraphMethod[]>();
  for (const classId of expandedClasses) {
    const graphClass = classById.get(classId);
    if (!graphClass) continue;
    const ids = new Set([...reachableMethods].filter((id) => methodById.get(id)?.graphClass.id === classId));
    for (const id of graphClass.entryMethodIds) if (reachableMethods.has(id)) ids.add(id);
    if (ids.size === 0 && !focus) {
      for (const method of graphClass.methods.filter((item) => item.publicMethod)) ids.add(method.id);
    }
    const methods = [...ids].map((id) => methodById.get(id)?.method).filter((method): method is GraphMethod => Boolean(method));
    methods.sort((a, b) => a.line - b.line || a.signature.localeCompare(b.signature));
    methodsByClass.set(classId, methods);
  }

  const visibleClasses = new Set(reachableClasses);
  const contextLinks: CallLink[] = [];
  for (const methodId of reachableMethods) {
    if (focus && !focusSeeds.has(methodId)) continue;
    for (const link of incomingCalls.get(methodId) ?? []) {
      if (reachableMethods.has(link.sourceMethod.id)) continue;
      if (!classById.has(link.sourceClassId)) continue;
      if ((!visibleClasses.has(link.sourceClassId) && visibleClasses.size >= MAX_VISIBLE_CLASSES)
        || reachableLinks.length + contextLinks.length >= MAX_LINKS) { truncated = true; continue; }
      contextLinks.push({ ...link, context: true });
      visibleClasses.add(link.sourceClassId);
      const methods = methodsByClass.get(link.sourceClassId);
      if (methods && !methods.some(method => method.id === link.sourceMethod.id)) methods.push(link.sourceMethod);
    }
  }

  const visibleClassIds = [...visibleClasses].filter((id) => classById.has(id));
  const links = [...reachableLinks, ...contextLinks];
  const incomingCount = new Map<string, Set<string>>();
  const outgoingCount = new Map<string, number>();
  for (const link of links) {
    const target = link.call.targetMethodId ? methodById.get(link.call.targetMethodId) : undefined;
    if (!target) continue;
    if (target.graphClass.id !== link.sourceClassId) {
      const callers = incomingCount.get(target.graphClass.id) ?? new Set<string>();
      callers.add(link.sourceClassId);
      incomingCount.set(target.graphClass.id, callers);
    }
  }
  for (const methodId of reachableMethods) {
    const source = methodById.get(methodId);
    if (source) outgoingCount.set(source.graphClass.id, (outgoingCount.get(source.graphClass.id) ?? 0) + source.method.calls.length);
  }
  for (const link of contextLinks) outgoingCount.set(link.sourceClassId, (outgoingCount.get(link.sourceClassId) ?? 0) + 1);

  const visibleMethods = new Map<string, GraphMethod[]>();
  for (const classId of visibleClassIds) {
    if (expandedClasses.has(classId)) {
      visibleMethods.set(classId, methodsByClass.get(classId) ?? []);
    }
  }

  const nodes: Node<ClassNodeData>[] = visibleClassIds.map((classId) => {
    const graphClass = classById.get(classId)!;
    const methods = (visibleMethods.get(classId) ?? []).map(method => focus && !reachableMethods.has(method.id)
      ? { ...method, calls: method.calls.filter(call => contextLinks.some(link => link.call.id === call.id)) }
      : method);
    const height = expandedClasses.has(classId)
      ? 104 + methods.reduce((total, method) => total + 52 + (method.endpoint ? 26 : 0) + (openMethods.has(method.id) ? 38 + callRows(method.calls).reduce((sum, row) => sum + (row.kind === "call" ? 34 : 28), 0) : 0), 0)
      : 106;
    return {
      id: classId,
      type: "classNode",
      position: { x: 0, y: 0 },
      width: 360,
      height,
      data: {
        graphClass,
        expanded: expandedClasses.has(classId),
        methods,
        openMethods,
        incomingCount: incomingCount.get(classId)?.size ?? 0,
        outgoingCount: outgoingCount.get(classId) ?? 0,
        contextOnly: !reachableClasses.has(classId),
        onToggleClass,
        onToggleMethod,
        onJump,
        onFocus: options.onFocus ?? (() => {}),
        focus: focus ?? null,
      },
    };
  });

  const edges: Edge[] = [];
  const grouped = new Map<string, CallLink[]>();
  const emit = (link: CallLink, sourceHandle: string, targetHandle: string, key: string) => {
    const target = link.call.targetMethodId ? methodById.get(link.call.targetMethodId) : undefined;
    if (!target) return;
    const sourceIsExpanded = expandedClasses.has(link.sourceClassId);
    const targetIsExpanded = expandedClasses.has(target.graphClass.id);
    const actualTargetVisible = (visibleMethods.get(target.graphClass.id) ?? []).some((method) => method.id === target.method.id);
    const sourceMethodOpen = openMethods.has(link.sourceMethod.id);
    const finalSource = sourceIsExpanded
      ? sourceMethodOpen ? `call:${link.call.id}` : `method:${link.sourceMethod.id}`
      : `class:${link.sourceClassId}`;
    const finalTarget = targetIsExpanded && actualTargetVisible ? `method:${target.method.id}` : `class:${target.graphClass.id}`;
    const identity = `${key}|${finalSource}|${finalTarget}`;
    const items = grouped.get(identity) ?? [];
    items.push(link);
    grouped.set(identity, items);
  };

  for (const link of links) {
    if (!visibleClasses.has(link.sourceClassId)) continue;
    const target = link.call.targetMethodId ? methodById.get(link.call.targetMethodId) : undefined;
    if (!target || !visibleClasses.has(target.graphClass.id)) continue;
    if (link.sourceClassId === target.graphClass.id) continue;
    const sourceMethods = visibleMethods.get(link.sourceClassId) ?? [];
    const sourceShown = sourceMethods.some((method) => method.id === link.sourceMethod.id);
    if (link.context) {
      emit(link, "", "", `context|${link.sourceClassId}|${target.graphClass.id}|${target.method.id}`);
    } else if (expandedClasses.has(link.sourceClassId) && sourceShown) {
      emit(link, "", "", `method|${link.call.id}`);
    } else if (!expandedClasses.has(link.sourceClassId)) {
      emit(link, "", "", `class|${link.sourceClassId}|${target.graphClass.id}`);
    }
  }

  for (const [id, items] of grouped) {
    if (edges.length >= MAX_EDGES) { truncated = true; break; }
    const first = items[0];
    const target = first.call.targetMethodId ? methodById.get(first.call.targetMethodId) : undefined;
    if (!target) continue;
    const sourceExpanded = expandedClasses.has(first.sourceClassId);
    const targetExpanded = expandedClasses.has(target.graphClass.id);
    const targetVisible = (visibleMethods.get(target.graphClass.id) ?? []).some((method) => method.id === target.method.id);
    const sourceMethodVisible = (visibleMethods.get(first.sourceClassId) ?? []).some((method) => method.id === first.sourceMethod.id);
    const sourceHandle = sourceExpanded && sourceMethodVisible
      ? openMethods.has(first.sourceMethod.id) ? `call:${first.call.id}` : `method:${first.sourceMethod.id}`
      : `class:${first.sourceClassId}`;
    const targetHandle = targetExpanded && targetVisible ? `method:${target.method.id}` : `class:${target.graphClass.id}`;
    const labels = [...new Set(items.map((item) => item.call.label))];
    const label = labels.length > 1 ? `${items.length} 次调用` : labels[0];
    const contextual = id.startsWith("context|");
    edges.push({
      id: `e:${id}`,
      source: first.sourceClassId,
      sourceHandle,
      target: target.graphClass.id,
      targetHandle,
      type: "smoothstep",
      label,
      animated: contextual,
      className: contextual ? "vc-edge contextual" : "vc-edge",
      markerEnd: { type: "arrowclosed", color: "var(--vc-edge-color)" },
      data: { callCount: items.length, line: first.call.line, file: first.sourceMethod.file },
    });
  }
  return { ...layoutGraph(nodes, edges), overflow: truncated ? 1 : 0 };
}
