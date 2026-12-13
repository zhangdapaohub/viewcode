import type { BranchContext, CallSite, LoopContext, ProjectGraph } from "../types";

type StructuredContext = { type: "loop"; context: LoopContext } | { type: "branch"; context: BranchContext };

export type CallRow =
  | { kind: "call"; call: CallSite; depth: number }
  | { kind: "start" | "end"; context: StructuredContext; depth: number };

/** Compare source identities so adjacent and nested loop/branch blocks stay distinct after filtering. */
export function callRows(calls: CallSite[]): CallRow[] {
  const rows: CallRow[] = [];
  let stack: StructuredContext[] = [];
  for (const call of calls) {
    const next: StructuredContext[] = [
      ...(call.loops ?? []).map(context => ({ type: "loop" as const, context })),
      ...(call.branches ?? []).map(context => ({ type: "branch" as const, context })),
    ].sort((a, b) => {
      const start = (item: StructuredContext) => item.context.startOffset ?? Number(item.context.id.match(/:(\d+)$/)?.[1] ?? item.context.line * 100000);
      return start(a) - start(b);
    });
    let shared = 0;
    while (shared < stack.length && shared < next.length
      && stack[shared].type === next[shared].type && stack[shared].context.id === next[shared].context.id) shared++;
    for (let i = stack.length - 1; i >= shared; i--) rows.push({ kind: "end", context: stack[i], depth: i });
    for (let i = shared; i < next.length; i++) rows.push({ kind: "start", context: next[i], depth: i });
    rows.push({ kind: "call", call, depth: next.length });
    stack = next;
  }
  for (let i = stack.length - 1; i >= 0; i--) rows.push({ kind: "end", context: stack[i], depth: i });
  return rows;
}

/** Keep the raw graph intact, allowing the user to restore all calls without rescanning. */
export function filterNoise(graph: ProjectGraph, hide: boolean): ProjectGraph {
  if (!hide) return graph;
  const excludedClassIds = new Set(graph.classes.filter(item => item.kind === "Data" || item.kind === "Entity").map(item => item.id));
  const excludedMethodIds = new Set(graph.classes.filter(item => excludedClassIds.has(item.id)).flatMap(item => item.methods.map(method => method.id)));
  const classes = graph.classes.filter(item => !excludedClassIds.has(item.id)).map(item => ({
    ...item,
    entryMethodIds: item.entryMethodIds.filter(id => !item.methods.find(m => m.id === id)?.noiseReason),
    methods: item.methods.filter(method => !method.noiseReason).map(method => ({
      ...method,
      calls: method.calls.filter(call => !call.noiseReason
        && !excludedClassIds.has(call.targetClassId ?? "")
        && !excludedMethodIds.has(call.targetMethodId ?? "")).map((call, order) => ({ ...call, order })),
    })),
  }));
  const classById = new Map(classes.map(item => [item.id, item]));
  return {
    ...graph,
    classes,
    entryClassIds: graph.entryClassIds.filter(id => {
      const item = classById.get(id);
      return Boolean(item && (item.entryMethodIds.length > 0 || item.methods.some(method => method.publicMethod && !method.noiseReason)));
    }),
  };
}
