import { useCallback, useEffect, useMemo, useRef, useState } from "react";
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
import type { GraphClass, GraphFocus, GraphMethod, HostMessage, ProjectGraph, ServiceModule } from "../types";
import { ClassNode, type ClassNodeData } from "./ClassNode";
import { buildVisibleGraph } from "./graph";
import { filterNoise } from "./calls";

const nodeTypes: NodeTypes = { classNode: ClassNode };

function AppContent() {
  const reactFlow = useReactFlow();
  const [graph, setGraph] = useState<ProjectGraph | null>(null);
  const [projectName, setProjectName] = useState("Viewcode");
  const [projectPath, setProjectPath] = useState("");
  const [modules, setModules] = useState<ServiceModule[] | null>(null);
  const [selectedModule, setSelectedModule] = useState("");
  const [selectedRoot, setSelectedRoot] = useState("all");
  const [expandedClasses, setExpandedClasses] = useState<Set<string>>(() => new Set());
  const [openMethods, setOpenMethods] = useState<Set<string>>(() => new Set());
  const [selectedMethod, setSelectedMethod] = useState<GraphMethod | null>(null);
  const [analysisState, setAnalysisState] = useState<"idle" | "working" | "ready" | "error">("idle");
  const [error, setError] = useState("");
  const [darkMode, setDarkMode] = useState(true);
  const [focus, setFocus] = useState<GraphFocus | null>(null);
  const [progress, setProgress] = useState("");
  const fittedGraph = useRef<ProjectGraph | null>(null);
  const layoutAnchor = useRef<string | null>(null);
  const draggedPositions = useRef(new Map<string, { x: number; y: number }>());
  const setFocusTarget = useCallback((target: GraphFocus) => {
    setFocus(target);
    const owner = graph?.classes.find(item => target.kind === "class" ? item.id === target.id : item.methods.some(method => method.id === target.id));
    if (owner) {
      layoutAnchor.current = owner.id;
      if (target.kind === "method") setExpandedClasses(current => new Set(current).add(owner.id));
    }
  }, [graph]);
  const toggleClass = useCallback((id: string) => {
    layoutAnchor.current = id;
    setExpandedClasses((current) => {
      const next = new Set(current);
      if (next.has(id)) next.delete(id); else next.add(id);
      return next;
    });
    setSelectedMethod(null);
  }, []);
  const toggleMethod = useCallback((id: string) => {
    layoutAnchor.current = graph?.classes.find(item => item.methods.some(method => method.id === id))?.id ?? null;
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
  const filteredGraph = useMemo(() => graph ? filterNoise(graph, true) : null, [graph]);
  const visible = useMemo(() => filteredGraph ? buildVisibleGraph(
    filteredGraph, selectedRoot, expandedClasses, openMethods, toggleClass, toggleMethod, jumpToSource,
    { focus, onFocus: setFocusTarget },
  ) : { nodes: [] as Node<ClassNodeData>[], edges: [] as Edge[], overflow: 0 },
  [filteredGraph, selectedRoot, expandedClasses, openMethods, toggleClass, toggleMethod, jumpToSource, focus, setFocusTarget]);
  const [nodes, setNodes, onNodesChange] = useNodesState<Node<ClassNodeData>>(visible.nodes);
  const [edges, setEdges, onEdgesChange] = useEdgesState<Edge>(visible.edges);
  const [selectedEdgeId, setSelectedEdgeId] = useState<string | null>(null);
  useEffect(() => {
    const anchor = layoutAnchor.current;
    layoutAnchor.current = null;
    setNodes(current => {
      const previous = current.find(node => node.id === anchor);
      const next = visible.nodes.find(node => node.id === anchor);
      const delta = previous && next
        ? { x: previous.position.x - next.position.x, y: previous.position.y - next.position.y }
        : { x: 0, y: 0 };
      return visible.nodes.map(node => {
        const dragged = draggedPositions.current.get(node.id);
        return {
          ...node,
          position: dragged ?? { x: node.position.x + delta.x, y: node.position.y + delta.y },
        };
      });
    });
    setEdges(visible.edges.map(edge => ({ ...edge, selected: edge.id === selectedEdgeId })));
  }, [visible.nodes, visible.edges, selectedEdgeId, setNodes, setEdges]);
  useEffect(() => {
    if (!graph || fittedGraph.current === graph) return;
    fittedGraph.current = graph;
    const timer = window.setTimeout(() => reactFlow.fitView({ padding: 0.18, duration: 240 }), 100);
    return () => window.clearTimeout(timer);
  }, [graph, reactFlow]);

  const analyze = useCallback(() => {
    if (!selectedModule) return;
    setAnalysisState("working");
    setError("");
    setProgress("等待索引，准备分析…");
    window.viewcodeSendToHost?.({ type: "analyze", moduleName: selectedModule });
  }, [selectedModule]);

  const clearGraph = useCallback(() => {
    layoutAnchor.current = null;
    draggedPositions.current.clear();
    setSelectedEdgeId(null);
    setFocus(null);
    setGraph(null);
    setSelectedRoot("all");
    setExpandedClasses(new Set());
    setOpenMethods(new Set());
    setSelectedMethod(null);
    setAnalysisState("idle");
    setError("");
    setProgress("");
  }, []);

  useEffect(() => {
    window.viewcodeReceive = (message: HostMessage) => {
      if (message.type === "init" || message.type === "modules") {
        const available = message.modules ?? [];
        setModules(available);
        setSelectedModule((current) => available.some((item) => item.name === current) ? current : available.length === 1 ? available[0].name : "");
        clearGraph();
      }
      if (message.type === "init") {
        setProjectName(message.projectName || "Viewcode");
        setProjectPath(message.projectPath || "");
        setAnalysisState("idle");
      } else if (message.type === "analysis" && message.graph) {
        layoutAnchor.current = null;
        draggedPositions.current.clear();
        setSelectedEdgeId(null);
        setFocus(null);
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
  }, [clearGraph]);

  const entryOptions = filteredGraph?.entryClassIds.map((id) => filteredGraph.classes.find((item) => item.id === id)).filter((item): item is GraphClass => Boolean(item)) ?? [];
  const callCount = filteredGraph?.classes.reduce((sum, item) => sum + item.methods.reduce((sub, method) => sub + method.calls.length, 0), 0) ?? 0;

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
          <button type="button" className="vc-action-button subtle" onClick={() => { layoutAnchor.current = null; setExpandedClasses(new Set()); setOpenMethods(new Set()); setSelectedMethod(null); setFocus(null); }}>
            全部收起
          </button>
          {analysisState === "working" && <button type="button" className="vc-action-button" onClick={() => window.viewcodeSendToHost?.({ type: "cancel" })}>取消分析</button>}
          <button type="button" className="vc-action-button primary" onClick={analyze} disabled={analysisState === "working" || !selectedModule}>
            <span className={`vc-scan-icon ${analysisState === "working" ? "spinning" : ""}`}>↻</span>
            {analysisState === "working" ? "正在分析" : "重新扫描"}
          </button>
        </div>
      </header>

      <section className="vc-workspace">
        <div className="vc-graph-toolbar">
          <div className="vc-flow-picker vc-module-picker">
            <label className="vc-picker-label" htmlFor="analysis-module">分析模块</label>
            <select id="analysis-module" title="只扫描所选 IDEA 模块的源码，不展开其他模块的方法体" value={selectedModule}
              disabled={!modules?.length || analysisState === "working"}
              onChange={(event) => { setSelectedModule(event.target.value); clearGraph(); }}>
              <option value="" disabled>{modules === null ? "正在读取模块…" : modules.length === 0 ? "未找到模块，请导入项目后刷新" : "请选择服务模块"}</option>
              {modules?.map((item) => <option key={item.name} value={item.name}>{item.name}{item.sourceRoots === 0 ? "（无源码根）" : ""}</option>)}
            </select>
            <button type="button" className="vc-icon-button" aria-label="刷新模块" title="导入或调整 Maven / Gradle 模块后刷新"
              disabled={analysisState === "working"} onClick={() => window.viewcodeSendToHost?.({ type: "refreshModules" })}>↻</button>
          </div>
          <div className="vc-flow-picker">
            <label className="vc-picker-label" htmlFor="entry-display">显示入口</label>
            <select id="entry-display" title="仅筛选已分析调用图的显示入口，不改变源码扫描范围" value={selectedRoot} onChange={(event) => { layoutAnchor.current = null; setSelectedRoot(event.target.value); setExpandedClasses(new Set()); setOpenMethods(new Set()); setSelectedMethod(null); setFocus(null); }} disabled={!graph || entryOptions.length === 0}>
              {!graph && <option value="all">分析后可选择入口</option>}
              {graph && entryOptions.length === 0 && <option value="all">未识别到入口</option>}
              {entryOptions.length > 1 && <option value="all">所有入口 · {entryOptions.length}</option>}
              {entryOptions.map((item) => <option key={item.id} value={item.id}>{item.name}{item.kind ? ` · ${item.kind}` : ""}</option>)}
            </select>
          </div>
          {focus && <div className="vc-focus-status">
            <span>聚焦：{focus.kind === "class" ? graph?.classes.find(item => item.id === focus.id)?.name : graph?.classes.flatMap(item => item.methods).find(item => item.id === focus.id)?.signature}</span>
            <button type="button" className="vc-focus-clear" aria-label="取消聚焦" onClick={() => setFocus(null)}>取消聚焦</button>
          </div>}
          <div className="vc-graph-stats">
            {graph && <>
              <span><b>{visible.nodes.length}</b> 个类</span>
              <span className="vc-stat-separator" />
              <span><b>{graph.analyzedMethods.toLocaleString()}</b> 个方法</span>
              <span className="vc-stat-separator" />
              <span><b>{callCount.toLocaleString()}</b> 个调用点</span>
            </>}
          </div>
          <div className="vc-layout-status"><span className={`vc-status-dot ${analysisState}`} />{analysisState === "working" ? "正在解析模块源码" : analysisState === "error" ? "分析失败" : graph ? "静态分析 · 本地运行" : selectedModule ? "待开始分析" : "请选择分析模块"}</div>
        </div>

        <div className="vc-flow-area">
          {analysisState === "error" ? (
            <div className="vc-empty-state"><div className="vc-empty-glyph">!</div><h2>分析未完成</h2><p>{error}</p><button className="vc-action-button primary" type="button" onClick={analyze} disabled={!selectedModule}>重试分析</button></div>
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
              onNodeDragStop={(_, node) => { draggedPositions.current.set(node.id, { ...node.position }); }}
              onEdgesChange={onEdgesChange}
              onEdgeClick={(_, edge) => {
                setSelectedEdgeId(edge.id);
                const location = edge.data as { file?: string; line?: number } | undefined;
                if (location?.file && location.line) jumpToSource(location.file, location.line);
              }}
              onPaneClick={() => setSelectedEdgeId(null)}
              onNodeClick={(_, node) => {
                setSelectedEdgeId(null);
                const model = (node.data as ClassNodeData).graphClass;
                const method = selectedMethod && model.methods.some((item) => item.id === selectedMethod.id) ? selectedMethod : model.methods[0];
                setSelectedMethod(method ?? null);
              }}
              fitView
              minZoom={0.1}
              maxZoom={1.6}
              defaultEdgeOptions={{ type: "smoothstep", animated: false }}
              elevateEdgesOnSelect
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
              {visible.overflow > 0 && <div className="vc-overflow">显示了部分调用链，可切换到单个入口减少图中内容</div>}
              {graph.diagnostics.length > 0 && <div className="vc-diagnostics" title={graph.diagnostics.join("\n")}>ⓘ {graph.diagnostics.length} 条分析提示</div>}
            </ReactFlow>
          ) : (
            <div className="vc-empty-state"><div className="vc-empty-glyph">⌘</div><h2>Java 调用图</h2><p>{progress || (selectedModule ? `仅分析 ${selectedModule} 的内部调用；模块外调用保留边界标记。` : "先在“分析模块”中选择一个服务，再点击开始分析。")}</p><button className="vc-action-button primary" type="button" onClick={analyze} disabled={!selectedModule}>开始分析</button></div>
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
