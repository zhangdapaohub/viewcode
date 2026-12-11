import { memo, useLayoutEffect } from "react";
import { Handle, Position, useUpdateNodeInternals, type NodeProps } from "@xyflow/react";
import type { GraphClass, GraphFocus, GraphMethod } from "../types";
import { callRows } from "./calls";

export interface ClassNodeData extends Record<string, unknown> {
  graphClass: GraphClass;
  expanded: boolean;
  methods: GraphMethod[];
  openMethods: Set<string>;
  incomingCount: number;
  outgoingCount: number;
  contextOnly: boolean;
  onToggleClass: (id: string) => void;
  onToggleMethod: (id: string) => void;
  onJump: (file: string, line: number) => void;
  onFocus: (focus: GraphFocus) => void;
  focus: GraphFocus | null;
}

function ClassNodeView({ data }: NodeProps & { data: ClassNodeData }) {
  const model = data.graphClass;
  const updateNodeInternals = useUpdateNodeInternals();
  useLayoutEffect(() => {
    updateNodeInternals(model.id);
  }, [model.id, data.expanded, data.methods, data.openMethods, updateNodeInternals]);
  // The visible method list is populated only while expanded, so determine
  // expandability from the complete PSI model instead of the projection.
  const expandable = model.methods.length > 0;
  const leaf = data.outgoingCount === 0;
  const kindTone = model.kind.toLowerCase();
  return (
    <article className={`vc-class ${data.expanded ? "is-expanded" : ""} ${data.contextOnly ? "is-context" : ""} ${data.focus?.kind === "class" && data.focus.id === model.id ? "is-focused" : ""}`}>
      <Handle type="target" position={Position.Left} id={`class:${model.id}`} className="vc-handle" />
      <div className="vc-class-head">
        {expandable ? (
          <button
            className="vc-chevron"
            type="button"
            aria-label={`${data.expanded ? "收起" : "展开"} ${model.name}`}
            aria-expanded={data.expanded}
            onClick={() => data.onToggleClass(model.id)}
          >
            <span className={`vc-chevron-icon ${data.expanded ? "open" : ""}`} />
          </button>
        ) : <span className="vc-chevron-spacer" />}
        <button className="vc-title-button" type="button" onClick={() => data.onJump(model.file, model.line)}>
          <span className={`vc-kind-dot ${kindTone}`} />
          <span className="vc-class-title">{model.name}</span>
          {model.entry && <span className="vc-entry-marker">ENTRY</span>}
        </button>
        <button type="button" className="vc-focus-button nodrag" aria-label={`聚焦类 ${model.name}`} title="只显示这个类、下游调用和直接调用方"
          onClick={(event) => { event.stopPropagation(); data.onFocus({ kind: "class", id: model.id }); }}>聚焦</button>
        <span className="vc-incoming" title="可视流程中不同的调用类数量（不含自身）">↙ {data.incomingCount}</span>
        <Handle type="source" position={Position.Right} id={`class:${model.id}`} className="vc-handle" />
      </div>
      <div className="vc-class-subtitle">
        <span>{model.kind}</span>
        {model.testSource && <span className="vc-test-marker">TEST</span>}
        <span className="vc-class-path">{model.qualifiedName}</span>
      </div>
      {data.expanded && (
        <div className="vc-method-list">
          {data.methods.length === 0 ? (
            <div className="vc-empty-methods">没有找到调用路径中的源码方法</div>
          ) : data.methods.map((method) => {
            const open = data.openMethods.has(method.id);
            return (
              <section className={`vc-method ${data.focus?.kind === "method" && data.focus.id === method.id ? "is-focused" : ""}`} key={method.id}>
                <Handle type="target" position={Position.Left} id={`method:${method.id}`} className="vc-method-handle" />
                <Handle type="source" position={Position.Right} id={`method:${method.id}`} className="vc-method-handle" />
                <div className="vc-method-head">
                  {method.calls.length > 0 ? (
                    <button
                      type="button"
                      className="vc-method-toggle"
                      aria-expanded={open}
                      aria-label={`${open ? "收起" : "展开"} ${method.signature}`}
                      onClick={() => data.onToggleMethod(method.id)}
                    >
                      <span className={`vc-chevron-icon tiny ${open ? "open" : ""}`} />
                    </button>
                  ) : <span className="vc-method-toggle-spacer" />}
                  <button className="vc-method-name" title={method.signature} type="button" onClick={() => data.onJump(method.file, method.line)}>
                    {method.signature}
                  </button>
                  <button type="button" className="vc-focus-button nodrag" aria-label={`聚焦方法 ${method.signature}`} title="只显示这个方法、下游调用和直接调用方"
                    onClick={(event) => { event.stopPropagation(); data.onFocus({ kind: "method", id: method.id }); }}>聚焦</button>
                  <span className="vc-method-line">L{method.line}</span>
                </div>
                {method.endpoint && <div className="vc-route">{method.endpoint}</div>}
                {open && (
                  <div className="vc-call-list">
                    {method.calls.length === 0 ? <span className="vc-no-calls">无进一步方法调用</span> : callRows(method.calls).map((row) => {
                      if (row.kind !== "call") return (
                        <div key={`${row.kind}:${row.context.type}:${row.context.context.id}`} className={`vc-loop-marker ${row.context.type} ${row.kind}`} style={{ paddingLeft: 16 + row.depth * 16 }}
                          data-context-id={row.context.context.id} data-context-type={row.context.type} data-context-boundary={row.kind}>
                          {row.context.type === "loop" && <span className="vc-loop-keyword">{row.context.context.kind}</span>}
                          <span className="vc-loop-label" title={row.context.context.header}>{row.kind === "start" ? row.context.context.header : row.context.type === "branch" ? `结束 ${row.context.context.kind}` : "结束"}</span>
                          <span className="vc-method-line">L{row.kind === "start" ? row.context.context.line : row.context.context.endLine}</span>
                        </div>
                      );
                      const call = row.call;
                      const internal = call.targetClassId === model.id;
                      return (
                      <div className={`vc-call ${row.depth ? "in-loop" : ""}`} key={call.id} style={{ paddingLeft: 16 + row.depth * 16 }} data-context-depth={row.depth} data-loop-depth={(call.loops ?? []).length} data-branch-depth={(call.branches ?? []).length}>
                        {!internal && <Handle type="source" position={Position.Right} id={`call:${call.id}`} className="vc-call-handle" />}
                        <span className="vc-call-order">{call.order + 1}</span>
                        <button className="vc-call-name" title={call.targetLabel || call.label} type="button" onClick={() => data.onJump(method.file, call.line)}>
                          {call.label}
                        </button>
                        {internal && <button type="button" className="vc-internal-tag nodrag" title="内部调用，不绘制连线；点击查看该方法"
                          onClick={(event) => { event.stopPropagation(); data.onJump(model.file, model.methods.find(item => item.id === call.targetMethodId)?.line ?? call.line); }}>内部方法</button>}
                        {call.external && <span className="vc-external-tag">{call.externalReason || "外部 / 未解析"}</span>}
                        <span className="vc-method-line">L{call.line}</span>
                      </div>
                    ); })}
                  </div>
                )}
              </section>
            );
          })}
        </div>
      )}
      {leaf && <div className="vc-leaf-mark">叶节点</div>}
    </article>
  );
}

export const ClassNode = memo(ClassNodeView);
