import { memo, useLayoutEffect } from "react";
import { Handle, Position, useUpdateNodeInternals, type NodeProps } from "@xyflow/react";
import type { GraphClass, GraphMethod } from "../types";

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
    <article className={`vc-class ${data.expanded ? "is-expanded" : ""} ${data.contextOnly ? "is-context" : ""}`}>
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
              <section className="vc-method" key={method.id}>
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
                  <span className="vc-method-line">L{method.line}</span>
                </div>
                {method.endpoint && <div className="vc-route">{method.endpoint}</div>}
                {open && (
                  <div className="vc-call-list">
                    {method.calls.length === 0 ? <span className="vc-no-calls">无进一步方法调用</span> : method.calls.map((call) => (
                      <div className={`vc-call ${call.branch ? "has-branch" : ""}`} key={call.id}>
                        <Handle type="source" position={Position.Right} id={`call:${call.id}`} className="vc-call-handle" />
                        <span className="vc-call-order">{call.order + 1}</span>
                        <button className="vc-call-name" title={call.targetLabel || call.label} type="button" onClick={() => data.onJump(method.file, call.line)}>
                          {call.label}
                        </button>
                        {call.branch && <span className="vc-branch-tag" title={call.branch}>{call.branch}</span>}
                        {call.external && <span className="vc-external-tag">{call.externalReason || "外部 / 未解析"}</span>}
                        <span className="vc-method-line">L{call.line}</span>
                      </div>
                    ))}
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
