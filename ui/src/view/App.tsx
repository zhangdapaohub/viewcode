import { useCallback, useEffect, useMemo, useState } from "react";
import {
  Background,
  BackgroundVariant,
  Controls,
  MiniMap,
  ReactFlow,
  ReactFlowProvider,
  type Edge,
  type Node,
  type NodeTypes,
  useEdgesState,
  useNodesState,
  useReactFlow,
} from "@xyflow/react";
import type { GraphClass, GraphMethod, HostMessage, ProjectGraph } from "../types";
import { ClassNode, type ClassNodeData } from "./ClassNode";
import { buildVisibleGraph } from "./graph";

const nodeTypes: NodeTypes = { classNode: ClassNode };

function AppContent() {
  const reactFlow = useReactFlow();
  const [graph, setGraph] = useState<ProjectGraph | null>(null);
  const [projectName, setProjectName] = useState("Viewcode");
  const [projectPath, setProjectPath] = useState("");
  const [selectedRoot, setSelectedRoot] = useState("all");
  const [expandedClasses, setExpandedClasses] = useState<Set<string>>(() => new Set());
  const [openMethods, setOpenMethods] = useState<Set<string>>(() => new Set());
  const [selectedMethod, setSelectedMethod] = useState<GraphMethod | null>(null);
  const [analysisState, setAnalysisState] = useState<"idle" | "working" | "ready" | "error">("idle");
  const [error, setError] = useState("");
  const [darkMode, setDarkMode] = useState(true);
  const [progress, setProgress] = useState("");
  const toggleClass = useCallback((id: string) => {
    setExpandedClasses((current) => {
      const next = new Set(current);
      if (next.has(id)) next.delete(id); else next.add(id);
      return next;
    });
    setSelectedMethod(null);
  }, []);
  const toggleMethod = useCallback((id: string) => {
    const isOpen = openMethods.has(id);
    setOpenMethods((current) => {
      const next = new Set(current);
      if (next.has(id)) next.delete(id); else next.add(id);
      return next;
    });
    if (!isOpen && graph) {
      const method = graph.classes.flatMap((item) => item.methods).find((item) => item.id === id);
      for (const call of method?.calls ?? []) {
        if (call.targetClassId) setExpandedClasses((current) => new Set(current).add(call.targetClassId!));
      }
      setSelectedMethod(method ?? null);
    } else setSelectedMethod(null);
  }, [graph, openMethods]);
  const jumpToSource = useCallback((file: string, line: number) => {
    window.viewcodeSendToHost?.({ type: "openSource", file, line });
  }, []);
  const visible = useMemo(() => graph ? buildVisibleGraph(
    graph, selectedRoot, expandedClasses, openMethods, toggleClass, toggleMethod, jumpToSource,
  ) : { nodes: [] as Node<ClassNodeData>[], edges: [] as Edge[], overflow: 0 },
  [graph, selectedRoot, expandedClasses, openMethods, toggleClass, toggleMethod, jumpToSource]);
  const [nodes, setNodes, onNodesChange] = useNodesState<Node<ClassNodeData>>(visible.nodes);
  const [edges, setEdges, onEdgesChange] = useEdgesState<Edge>(visible.edges);
  useEffect(() => {
    setNodes(visible.nodes);
    setEdges(visible.edges);
    const timer = window.setTimeout(() => reactFlow.fitView({ padding: 0.18, duration: 240 }), 80);
    return () => window.clearTimeout(timer);
  }, [visible.nodes, visible.edges, reactFlow, setNodes, setEdges]);

  const analyze = useCallback(() => {
    setAnalysisState("working");
    setError("");
    setProgress("等待索引，准备分析…");
    window.viewcodeSendToHost?.({ type: "analyze" });
  }, []);

  useEffect(() => {
    window.viewcodeReceive = (message: HostMessage) => {
      if (message.type === "init") {
        setProjectName(message.projectName || "Viewcode");
        setProjectPath(message.projectPath || "");
        setAnalysisState("idle");
      } else if (message.type === "analysis" && message.graph) {
        setGraph(message.graph);
        setProjectName(message.graph.projectName || "Viewcode");
        setProjectPath(message.graph.projectPath || "");
        setSelectedRoot(message.graph.entryClassIds[0] || "all");
        setExpandedClasses(new Set());
        setOpenMethods(new Set());
        setSelectedMethod(null);
        setAnalysisState("ready");
      } else if (message.type === "progress") {
        setProgress(message.message || "正在解析源码");
      } else if (message.type === "cancelled") {
        setAnalysisState("idle");
        setProgress("已取消分析");
      } else if (message.type === "error") {
        setError(message.message || "分析失败");
        setAnalysisState("error");
      }
    };
    const announceReady = () => window.viewcodeSendToHost?.({ type: "ready" });
    if (window.viewcodeHostReady) announceReady();
    else window.addEventListener("viewcode-host-ready", announceReady, { once: true });
    return () => {
      window.removeEventListener("viewcode-host-ready", announceReady);
      window.viewcodeReceive = undefined;
    };
  }, [analyze]);

  const entryOptions = graph?.entryClassIds.map((id) => graph.classes.find((item) => item.id === id)).filter((item): item is GraphClass => Boolean(item)) ?? [];
  const callCount = graph?.classes.reduce((sum, item) => sum + item.methods.reduce((sub, method) => sub + method.calls.length, 0), 0) ?? 0;

  return (
    <main className={`vc-app ${darkMode ? "theme-dark" : "theme-light"}`}>
      <header className="vc-topbar">
        <div className="vc-brand-block">
          <div className="vc-brand-mark"><span /><span /><span /></div>
          <div><div className="vc-brand">VIEWCODE</div><div className="vc-subbrand">SOURCE CALL MAP</div></div>
        </div>
        <div className="vc-project-meta">
          <span className="vc-project-name">{projectName}</span>
          {projectPath && <span className="vc-project-path" title={projectPath}>{projectPath}</span>}
        </div>
        <div className="vc-toolbar-actions">
          <button type="button" className="vc-icon-button" onClick={() => setDarkMode((value) => !value)} aria-label="切换主题">
            {darkMode ? "☼" : "◐"}
          </button>
          <button type="button" className="vc-action-button subtle" onClick={() => { setExpandedClasses(new Set()); setOpenMethods(new Set()); setSelectedMethod(null); }}>
            全部收起
          </button>
          {analysisState === "working" && <button type="button" className="vc-action-button" onClick={() => window.viewcodeSendToHost?.({ type: "cancel" })}>取消分析</button>}
          <button type="button" className="vc-action-button primary" onClick={analyze} disabled={analysisState === "working"}>
            <span className={`vc-scan-icon ${analysisState === "working" ? "spinning" : ""}`}>↻</span>
            {analysisState === "working" ? "正在分析" : "重新扫描"}
          </button>
        </div>
      </header>

      <section className="vc-workspace">
        <div className="vc-graph-toolbar">
          <div className="vc-flow-picker">
            <span className="vc-picker-label">入口范围</span>
            <select value={selectedRoot} onChange={(event) => { setSelectedRoot(event.target.value); setExpandedClasses(new Set()); setOpenMethods(new Set()); }} disabled={!graph || entryOptions.length === 0}>
              {entryOptions.length > 1 && <option value="all">所有入口 · {entryOptions.length}</option>}
              {entryOptions.map((item) => <option key={item.id} value={item.id}>{item.name}{item.kind ? ` · ${item.kind}` : ""}</option>)}
            </select>
          </div>
          <div className="vc-graph-stats">
            {graph && <>
              <span><b>{visible.nodes.length}</b> 个类</span>
              <span className="vc-stat-separator" />
              <span><b>{graph.analyzedMethods.toLocaleString()}</b> 个方法</span>
              <span className="vc-stat-separator" />
              <span><b>{callCount.toLocaleString()}</b> 个调用点</span>
            </>}
          </div>
          <div className="vc-layout-status"><span className={`vc-status-dot ${analysisState}`} />{analysisState === "working" ? "正在解析源码" : analysisState === "error" ? "分析失败" : graph ? "静态分析 · 本地运行" : "等待项目索引"}</div>
        </div>

        <div className="vc-flow-area">
          {analysisState === "error" ? (
            <div className="vc-empty-state"><div className="vc-empty-glyph">!</div><h2>分析未完成</h2><p>{error}</p><button className="vc-action-button primary" type="button" onClick={analyze}>重试分析</button></div>
          ) : analysisState === "working" && !graph ? (
            <div className="vc-empty-state"><div className="vc-loader" /><h2>正在读取 Java 源码</h2><p>{progress}</p></div>
          ) : graph && visible.nodes.length === 0 ? (
            <div className="vc-empty-state"><div className="vc-empty-glyph">⌁</div><h2>未找到可视化入口</h2><p>项目中没有识别到可达的 Java 方法。检查源码根目录或 Java 索引状态。</p><button className="vc-action-button primary" type="button" onClick={analyze}>重新扫描</button></div>
          ) : graph ? (
            <ReactFlow
              nodes={nodes}
              edges={edges}
              nodeTypes={nodeTypes}
              onNodesChange={onNodesChange}
              onEdgesChange={onEdgesChange}
              onEdgeClick={(_, edge) => {
                const location = edge.data as { file?: string; line?: number } | undefined;
                if (location?.file && location.line) jumpToSource(location.file, location.line);
              }}
              onNodeClick={(_, node) => {
                const model = (node.data as ClassNodeData).graphClass;
                const method = selectedMethod && model.methods.some((item) => item.id === selectedMethod.id) ? selectedMethod : model.methods[0];
                setSelectedMethod(method ?? null);
              }}
              fitView
              minZoom={0.1}
              maxZoom={1.6}
              defaultEdgeOptions={{ type: "smoothstep", animated: false }}
              proOptions={{ hideAttribution: true }}
              onlyRenderVisibleElements
              nodesDraggable
              nodesConnectable={false}
              edgesFocusable
            >
              <Background variant={BackgroundVariant.Dots} gap={20} size={1} />
              <Controls showInteractive={false} />
              {visible.nodes.length > 8 && <MiniMap pannable zoomable nodeColor={(node) => {
                const kind = (node.data as ClassNodeData).graphClass.kind.toLowerCase();
                return kind.includes("controller") ? "#62a7ff" : kind.includes("service") ? "#a98bff" : kind.includes("repository") ? "#72c9a7" : "#78849a";
              }} />}
              {visible.overflow > 0 && <div className="vc-overflow">显示了部分调用链，可缩小入口范围查看完整图</div>}
              {graph.diagnostics.length > 0 && <div className="vc-diagnostics" title={graph.diagnostics.join("\n")}>ⓘ {graph.diagnostics.length} 条分析提示</div>}
            </ReactFlow>
          ) : (
            <div className="vc-empty-state"><div className="vc-empty-glyph">⌘</div><h2>Java 调用图</h2><p>{progress || "点击开始分析后读取源码；默认显示第一个入口，可切换其他入口。"}</p><button className="vc-action-button primary" type="button" onClick={analyze}>开始分析</button></div>
          )}
        </div>
      </section>
      <footer className="vc-footer">
        <span className="vc-legend-item"><i className="vc-legend-dot controller" />入口</span>
        <span className="vc-legend-item"><i className="vc-legend-dot service" />Service</span>
        <span className="vc-legend-item"><i className="vc-legend-dot repository" />Repository</span>
        <span className="vc-legend-separator" />
        <span>节点与连线可跳转到源码位置</span>
        <span className="vc-footer-spacer" />
        <span>类 {visible.nodes.length} · 方法 {visible.nodes.reduce((sum, node) => sum + node.data.methods.length, 0)} · 边 {visible.edges.length}</span>
      </footer>
    </main>
  );
}

export function App() {
  return <div className="vc-flow-shell"><ReactFlowProvider><AppContent /></ReactFlowProvider></div>;
}
