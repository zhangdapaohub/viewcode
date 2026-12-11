package dev.viewcode.intellij.graph;

import java.util.ArrayList;
import java.util.List;

/** Serializable, local-only project call graph sent to the UI. */
public final class ProjectGraph {
    public String projectName;
    public String projectPath;
    public String moduleName;
    public int javaFiles;
    public int analyzedMethods;
    public List<String> entryClassIds = new ArrayList<>();
    public List<GraphClass> classes = new ArrayList<>();
    public List<String> diagnostics = new ArrayList<>();

    public static final class GraphClass {
        public String id;
        public String name;
        public String qualifiedName;
        public String kind;
        public String file;
        public int line;
        public boolean entry;
        public boolean testSource;
        public List<String> entryMethodIds = new ArrayList<>();
        public List<GraphMethod> methods = new ArrayList<>();
    }

    public static final class GraphMethod {
        public String id;
        public String name;
        public String signature;
        public String file;
        public int line;
        public boolean publicMethod;
        public boolean testSource;
        public String endpoint;
        public String noiseReason;
        public List<CallSite> calls = new ArrayList<>();
    }

    public static final class CallSite {
        public String id;
        public String label;
        public String kind;
        public int order;
        public int line;
        public String branch;
        public List<BranchContext> branches = new ArrayList<>();
        public List<LoopContext> loops = new ArrayList<>();
        public String noiseReason;
        public String targetMethodId;
        public String targetClassId;
        public String targetLabel;
        public boolean external;
        public String externalReason;
    }

    public static final class LoopContext {
        public String id;
        public String kind;
        public String header;
        public int startOffset;
        public int line;
        public int endLine;
    }

    public static final class BranchContext {
        public String id;
        public String kind;
        public String header;
        public int startOffset;
        public int line;
        public int endLine;
    }
}
