export type CallKind = "CALL" | "CONSTRUCTOR" | "METHOD_REFERENCE" | "DISPATCH";

export interface LoopContext {
  id: string;
  kind: "for" | "while" | "do";
  header: string;
  startOffset?: number;
  line: number;
  endLine: number;
}

export interface BranchContext {
  id: string;
  kind: "if" | "else";
  header: string;
  startOffset: number;
  line: number;
  endLine: number;
}

export type GraphFocus = { kind: "class" | "method"; id: string };

export interface CallSite {
  id: string;
  label: string;
  kind: CallKind;
  order: number;
  line: number;
  branch?: string | null;
  branches?: BranchContext[];
  loops?: LoopContext[];
  noiseReason?: string | null;
  targetMethodId?: string | null;
  targetClassId?: string | null;
  targetLabel?: string | null;
  external: boolean;
  externalReason?: string | null;
}

export interface GraphMethod {
  id: string;
  name: string;
  signature: string;
  file: string;
  line: number;
  publicMethod: boolean;
  testSource: boolean;
  endpoint?: string | null;
  noiseReason?: string | null;
  calls: CallSite[];
}

export interface GraphClass {
  id: string;
  name: string;
  qualifiedName: string;
  kind: string;
  file: string;
  line: number;
  entry: boolean;
  testSource: boolean;
  entryMethodIds: string[];
  methods: GraphMethod[];
}

export interface ProjectGraph {
  projectName: string;
  projectPath: string;
  moduleName?: string | null;
  javaFiles: number;
  analyzedMethods: number;
  entryClassIds: string[];
  classes: GraphClass[];
  diagnostics: string[];
}

export interface ServiceModule {
  name: string;
  sourceRoots: number;
}

export interface HostMessage {
  type: "init" | "modules" | "analysis" | "error" | "progress" | "cancelled";
  modules?: ServiceModule[];
  projectName?: string;
  projectPath?: string;
  graph?: ProjectGraph;
  message?: string;
}

declare global {
  interface Window {
    viewcodeSendToHost?: (message: unknown) => void;
    viewcodeHostReady?: boolean;
    viewcodeReceive?: (message: HostMessage) => void;
  }
}
