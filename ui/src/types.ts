export type CallKind = "CALL" | "CONSTRUCTOR" | "METHOD_REFERENCE" | "DISPATCH";

export interface CallSite {
  id: string;
  label: string;
  kind: CallKind;
  order: number;
  line: number;
  branch?: string | null;
  targetMethodId?: string | null;
  targetClassId?: string | null;
  targetLabel?: string | null;
  external: boolean;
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
  javaFiles: number;
  analyzedMethods: number;
  entryClassIds: string[];
  classes: GraphClass[];
  diagnostics: string[];
}

export interface HostMessage {
  type: "init" | "analysis" | "error" | "progress" | "cancelled";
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
