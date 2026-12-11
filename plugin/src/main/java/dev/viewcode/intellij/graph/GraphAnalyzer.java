package dev.viewcode.intellij.graph;

import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.module.ModuleManager;
import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.roots.ProjectFileIndex;
import com.intellij.openapi.roots.ProjectRootManager;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.*;
import com.intellij.psi.search.FilenameIndex;
import com.intellij.psi.search.GlobalSearchScope;
import com.intellij.psi.search.searches.OverridingMethodsSearch;
import com.intellij.psi.util.PsiTreeUtil;
import com.intellij.psi.util.PropertyUtilBase;
import org.jetbrains.annotations.NotNull;

import java.util.*;
import java.util.stream.Collectors;

/** Builds the source call graph from indexed Java PSI, without running project code. */
public final class GraphAnalyzer {
    private static final int MAX_CLASSES = 3_000;
    private static final int MAX_METHODS = 30_000;
    private static final int MAX_CALLS = 100_000;

    private static final long MAX_FILE_BYTES = 2_000_000;
    private static final int MAX_CALLS_PER_METHOD = 2_000;
    private final Project project;
    private final java.util.function.Consumer<String> progress;

    public GraphAnalyzer(@NotNull Project project) {
        this(project, message -> {});
    }

    public GraphAnalyzer(@NotNull Project project, java.util.function.Consumer<String> progress) {
        this.project = project;
        this.progress = progress;
    }

    private record MethodSource(SmartPsiElementPointer<PsiMethod> pointer, long fileStamp) {}
    private record Catalog(List<ProjectGraph.GraphClass> classes, Map<String, MethodSource> methods) {}
    private record RawCall(ProjectGraph.CallSite call, String methodKey, String classKey) {}

    /** Each retryable read returns an isolated result. Never mutate the accumulated
     * graph inside a non-blocking read: IDEA may cancel and re-run that read. */
    <T> T readChunk(java.util.concurrent.Callable<T> action, ProgressIndicator indicator) {
        indicator.checkCanceled();
        return ReadAction.nonBlocking(action).inSmartMode(project).withDocumentsCommitted(project)
                .expireWith(project).wrapProgress(indicator).executeSynchronously();
    }

    public ProjectGraph analyze(@NotNull ProgressIndicator indicator) {
        String onlyModule = readChunk(() -> {
            var modules = ModuleManager.getInstance(project).getModules();
            if (modules.length != 1) throw new IllegalStateException("请先选择需要分析的服务模块。");
            return modules[0].getName();
        }, indicator);
        return analyze(indicator, onlyModule);
    }

    /** A named module is a hard source boundary, including implementation searches. */
    public ProjectGraph analyze(@NotNull ProgressIndicator indicator, @NotNull String moduleName) {
        if (moduleName.isBlank()) throw new IllegalArgumentException("请先选择需要分析的服务模块。");
        ProjectGraph graph = new ProjectGraph();
        graph.projectName = project.getName();
        graph.projectPath = project.getBasePath();
        graph.moduleName = moduleName;
        GlobalSearchScope scope = readChunk(() -> {
            var module = ModuleManager.getInstance(project).findModuleByName(moduleName);
            if (module == null || module.isDisposed()) throw new IllegalStateException("所选模块不存在或已卸载，请刷新模块列表后重新选择。");
            return GlobalSearchScope.moduleScope(module);
        }, indicator);
        List<VirtualFile> files = readChunk(() -> FilenameIndex.getAllFilesByExt(project, "java",
                scope).stream().sorted(Comparator.comparing(VirtualFile::getPath)).toList(), indicator);
        graph.javaFiles = files.size();
        Map<String, MethodSource> sources = new LinkedHashMap<>();
        Map<String, ProjectGraph.GraphMethod> methods = new HashMap<>();
        long revision = readChunk(() -> com.intellij.psi.util.PsiModificationTracker.getInstance(project).getModificationCount(), indicator);
        int visited = 0;
        for (VirtualFile file : files) {
            indicator.checkCanceled();
            if (graph.classes.size() >= MAX_CLASSES || sources.size() >= MAX_METHODS) {
                graph.diagnostics.add("源码分析达到 " + MAX_CLASSES + " 类 / " + MAX_METHODS + " 方法上限，结果不完整。");
                break;
            }
            if (!file.isValid()) continue;
            if (file.getLength() > MAX_FILE_BYTES) {
                graph.diagnostics.add("跳过超过 2 MB 的源码文件：" + file.getPath());
                continue;
            }
            int remainingClasses = MAX_CLASSES - graph.classes.size();
            int remainingMethods = MAX_METHODS - sources.size();
            Catalog catalog = readChunk(() -> {
                checkRevision(revision);
                return catalogFile(file, remainingClasses, remainingMethods);
            }, indicator);
            for (ProjectGraph.GraphClass node : catalog.classes) {
                graph.classes.add(node);
                for (ProjectGraph.GraphMethod method : node.methods) methods.put(method.id, method);
            }
            sources.putAll(catalog.methods);
            if (catalog.classes.size() >= remainingClasses || catalog.methods.size() >= remainingMethods) {
                graph.diagnostics.add("源码分析达到 " + MAX_CLASSES + " 类 / " + MAX_METHODS + " 方法上限，结果可能不完整。");
            }
            progress.accept("读取类与方法 " + (++visited) + "/" + files.size() + " · " + file.getName());
        }
        graph.analyzedMethods = sources.size();
        if (graph.classes.isEmpty()) graph.diagnostics.add("未找到 Java 源码，请检查源码根目录和索引状态。");

        int totalCalls = 0;
        int visitedMethods = 0;
        for (var entry : sources.entrySet()) {
            indicator.checkCanceled();
            if (totalCalls >= MAX_CALLS) {
                graph.diagnostics.add("源码调用分析达到 " + MAX_CALLS + " 个调用点上限，结果不完整。");
                break;
            }
            int remaining = Math.min(MAX_CALLS_PER_METHOD, MAX_CALLS - totalCalls);
            List<RawCall> calls = readChunk(() -> {
                checkRevision(revision);
                return analyzeMethod(entry.getKey(), entry.getValue(), remaining, scope);
            }, indicator);
            var method = methods.get(entry.getKey());
            for (RawCall raw : calls) {
                var call = raw.call;
                if (raw.methodKey != null && methods.containsKey(raw.methodKey)) {
                    call.targetMethodId = raw.methodKey;
                    call.targetClassId = raw.classKey;
                } else {
                    call.external = true;
                }
                method.calls.add(call);
            }
            if (calls.size() >= MAX_CALLS_PER_METHOD) graph.diagnostics.add("方法调用达到单方法 " + MAX_CALLS_PER_METHOD + " 上限：" + method.id);
            totalCalls += calls.size();
            progress.accept("解析调用 " + (++visitedMethods) + "/" + sources.size() + " · " + method.name);
        }
        readChunk(() -> { checkRevision(revision); return null; }, indicator);
        graph.entryClassIds = graph.classes.stream().filter(node -> node.entry).map(node -> node.id)
                .sorted().collect(Collectors.toCollection(ArrayList::new));
        if (graph.entryClassIds.isEmpty()) {
            graph.diagnostics.add("未发现 HTTP / 事件入口，使用 public 方法作为入口。");
            for (var node : graph.classes) {
                if (node.testSource || node.kind.equals("Annotation")) continue;
                for (var method : node.methods) if (method.publicMethod) node.entryMethodIds.add(method.id);
                if (!node.entryMethodIds.isEmpty()) { node.entry = true; graph.entryClassIds.add(node.id); }
            }
        }
        graph.classes.sort(Comparator.comparing(node -> node.qualifiedName));
        graph.diagnostics = new ArrayList<>(new LinkedHashSet<>(graph.diagnostics));
        return graph;
    }

    private void checkRevision(long revision) {
        ProgressManager.checkCanceled();
        if (com.intellij.psi.util.PsiModificationTracker.getInstance(project).getModificationCount() != revision) {
            throw new IllegalStateException("分析期间源码或项目结构已发生变化，已停止本次分析。请在编辑完成后重新扫描。");
        }
    }

    private Catalog catalogFile(VirtualFile file, int classBudget, int methodBudget) {
        PsiFile psi = PsiManager.getInstance(project).findFile(file);
        if (!(psi instanceof PsiJavaFile javaFile)) return new Catalog(List.of(), Map.of());
        boolean test = ProjectRootManager.getInstance(project).getFileIndex().isInTestSourceContent(file);
        List<ProjectGraph.GraphClass> result = new ArrayList<>();
        Map<String, MethodSource> sources = new LinkedHashMap<>();
        ArrayDeque<PsiClass> queue = new ArrayDeque<>(Arrays.asList(javaFile.getClasses()));
        while (!queue.isEmpty() && result.size() < classBudget && sources.size() < methodBudget) {
            ProgressManager.checkCanceled();
            PsiClass cls = queue.remove();
            queue.addAll(Arrays.asList(cls.getInnerClasses()));
            var node = new ProjectGraph.GraphClass();
            node.id = classId(cls, file);
            node.name = Objects.toString(cls.getName(), file.getNameWithoutExtension());
            node.qualifiedName = Objects.toString(cls.getQualifiedName(), node.name);
            node.kind = classKind(cls);
            node.file = file.getPath();
            node.line = lineOf(cls);
            node.testSource = test;
            for (PsiMethod method : cls.getMethods()) {
                ProgressManager.checkCanceled();
                if (sources.size() >= methodBudget) break;
                var m = new ProjectGraph.GraphMethod();
                m.id = methodId(method, node.id);
                m.name = method.isConstructor() ? node.name : method.getName();
                m.signature = signature(method);
                m.file = node.file;
                m.line = lineOf(method);
                m.testSource = test;
                m.publicMethod = method.hasModifierProperty(PsiModifier.PUBLIC);
                m.endpoint = endpointFor(cls, method);
                m.noiseReason = noiseReason(method);
                node.methods.add(m);
                sources.put(m.id, new MethodSource(SmartPointerManager.getInstance(project).createSmartPsiElementPointer(method), javaFile.getModificationStamp()));
                if (m.endpoint != null && !test) { node.entry = true; node.entryMethodIds.add(m.id); }
            }
            result.add(node);
        }
        return new Catalog(result, sources);
    }

    private List<RawCall> analyzeMethod(String id, MethodSource source, int limit, GlobalSearchScope scope) {
        PsiMethod method = source.pointer.getElement();
        if (method == null || !method.isValid() || method.getContainingFile().getModificationStamp() != source.fileStamp) {
            throw new IllegalStateException("源码已变化，请重新扫描。");
        }
        List<RawCall> result = new ArrayList<>();
        PsiCodeBlock body = method.getBody();
        if (body == null) {
            OverridingMethodsSearch.search(method, scope, true).forEach(implementation -> {
                ProgressManager.checkCanceled();
                if (implementation.getBody() == null) return true;
                String targetKey = methodKey(implementation);
                String targetClass = classKey(implementation.getContainingClass());
                var call = new ProjectGraph.CallSite();
                call.id = id + ":implementation:" + targetKey;
                call.label = targetClass + "." + implementation.getName() + "()";
                call.kind = "DISPATCH";
                call.order = result.size();
                call.line = lineOf(method);
                call.branch = "源码实现候选";
                call.targetLabel = call.label;
                result.add(new RawCall(call, targetKey, targetClass));
                return result.size() < limit;
            });
            return result;
        }
        List<PsiElement> invocations = new ArrayList<>();
        body.accept(new JavaRecursiveElementWalkingVisitor() {
            @Override public void visitElement(@NotNull PsiElement element) {
                ProgressManager.checkCanceled();
                super.visitElement(element);
            }
            @Override public void visitClass(@NotNull PsiClass cls) { /* separate source bodies */ }
            @Override public void visitMethodCallExpression(@NotNull PsiMethodCallExpression call) { super.visitMethodCallExpression(call); add(call); }
            @Override public void visitNewExpression(@NotNull PsiNewExpression call) { super.visitNewExpression(call); add(call); }
            @Override public void visitMethodReferenceExpression(@NotNull PsiMethodReferenceExpression call) { super.visitMethodReferenceExpression(call); add(call); }
            private void add(PsiElement element) {
                if (invocations.size() < limit) invocations.add(element);
                else stopWalking();
            }
        });
        invocations.sort(Comparator.comparingInt(element -> element.getTextRange().getEndOffset()));
        for (PsiElement invocation : invocations) {
            ProgressManager.checkCanceled();
            PsiMethod target = resolveTarget(invocation);
            var call = new ProjectGraph.CallSite();
            call.id = id + ":call:" + result.size();
            call.label = callLabel(invocation, target);
            call.kind = invocation instanceof PsiNewExpression ? "CONSTRUCTOR" : invocation instanceof PsiMethodReferenceExpression ? "METHOD_REFERENCE" : "CALL";
            call.order = result.size();
            call.line = lineOf(invocation);
            call.branch = branchOf(invocation, method);
            call.branches = branchesOf(invocation, method, id);
            call.loops = loopsOf(invocation, method, id);
            call.noiseReason = target == null ? null : noiseReason(target);
            call.targetLabel = target == null ? call.label : classKey(target.getContainingClass()) + "." + target.getName() + "()";
            PsiFile targetFile = target == null ? null : target.getContainingFile();
            VirtualFile targetVirtualFile = targetFile == null ? null : targetFile.getVirtualFile();
            if (targetVirtualFile != null && !scope.contains(targetVirtualFile)
                    && ProjectFileIndex.getInstance(project).isInSourceContent(targetVirtualFile)) {
                call.externalReason = "模块外";
            }
            result.add(new RawCall(call, target == null ? null : methodKey(target), target == null ? null : classKey(target.getContainingClass())));
        }
        return result;
    }

    private String endpointFor(PsiClass psiClass, PsiMethod method) {
        String route = mappingPath(method);
        boolean springController = hasAnnotation(psiClass, "RestController") || hasAnnotation(psiClass, "Controller");
        boolean classPath = hasAnnotation(psiClass, "Path");
        if (isSpringMapping(method) && springController) {
            String base = Objects.toString(mappingPath(psiClass), "");
            return httpVerb(method) + " " + joinPath(base, Objects.toString(route, ""));
        }
        if (classPath && (route != null || hasAnyAnnotation(method, "GET", "POST", "PUT", "PATCH", "DELETE", "HEAD", "OPTIONS"))) {
            String verb = httpVerb(method);
            return (verb.isBlank() ? "HTTP" : verb) + " " + joinPath(Objects.toString(mappingPath(psiClass), ""), Objects.toString(route, ""));
        }
        if (hasAnyAnnotation(method, "Scheduled", "KafkaListener", "RabbitListener", "JmsListener", "EventListener", "TransactionalEventListener")) {
            return "event · " + method.getName();
        }
        if (method.getName().equals("main") && method.hasModifierProperty(PsiModifier.STATIC)) return "main()";
        return null;
    }

    private String mappingPath(PsiModifierListOwner owner) {
        for (PsiAnnotation annotation : annotations(owner)) {
            String name = annotation.getQualifiedName();
            if (name == null) continue;
            String shortName = name.substring(name.lastIndexOf('.') + 1);
            boolean mapping = shortName.equals("RequestMapping") || shortName.endsWith("Mapping") || shortName.equals("Path");
            if (!mapping) continue;
            PsiAnnotationMemberValue value = annotation.findDeclaredAttributeValue("path");
            if (value == null) value = annotation.findDeclaredAttributeValue("value");
            if (value == null) return "";
            if (value instanceof PsiArrayInitializerMemberValue array) {
                return Arrays.stream(array.getInitializers()).map(this::annotationValue).collect(Collectors.joining(", "));
            }
            return annotationValue(value);
        }
        return null;
    }

    private String annotationValue(PsiAnnotationMemberValue value) {
        Object constant = JavaPsiFacade.getInstance(project).getConstantEvaluationHelper().computeConstantExpression(value);
        return constant instanceof String route ? route : value.getText();
    }

    private boolean isSpringMapping(PsiModifierListOwner owner) {
        return annotations(owner).stream().map(this::annotationName)
                .anyMatch(name -> name.equals("RequestMapping") || name.endsWith("Mapping"));
    }

    private String httpVerb(PsiModifierListOwner owner) {
        for (PsiAnnotation annotation : annotations(owner)) {
            String name = annotationName(annotation);
            String shortcut = switch (name) {
                case "GetMapping", "GET" -> "GET";
                case "PostMapping", "POST" -> "POST";
                case "PutMapping", "PUT" -> "PUT";
                case "PatchMapping", "PATCH" -> "PATCH";
                case "DeleteMapping", "DELETE" -> "DELETE";
                case "HEAD" -> "HEAD";
                case "OPTIONS" -> "OPTIONS";
                default -> "";
            };
            if (!shortcut.isBlank()) return shortcut;
            if (name.equals("RequestMapping")) {
                PsiAnnotationMemberValue value = annotation.findDeclaredAttributeValue("method");
                if (value != null) {
                    var matcher = java.util.regex.Pattern.compile("RequestMethod\\.([A-Z]+)|\\b(GET|POST|PUT|PATCH|DELETE|HEAD|OPTIONS)\\b")
                            .matcher(value.getText());
                    List<String> verbs = new ArrayList<>();
                    while (matcher.find()) verbs.add(matcher.group(1) != null ? matcher.group(1) : matcher.group(2));
                    if (!verbs.isEmpty()) return String.join("/", verbs);
                }
            }
        }
        return "HTTP";
    }

    private String joinPath(String base, String route) {
        String joined = (route.isEmpty() ? base : base + "/" + route).replaceAll("/+/", "/");
        return joined.startsWith("/") ? joined : "/" + joined;
    }

    private boolean hasAnnotation(PsiModifierListOwner owner, String shortName) {
        return annotations(owner).stream().anyMatch(annotation -> annotationName(annotation).equals(shortName));
    }

    private boolean hasAnyAnnotation(PsiModifierListOwner owner, String... names) {
        Set<String> expected = Set.of(names);
        return annotations(owner).stream().anyMatch(annotation -> expected.contains(annotationName(annotation)));
    }

    private List<PsiAnnotation> annotations(PsiModifierListOwner owner) {
        PsiModifierList list = owner.getModifierList();
        return list == null ? List.of() : Arrays.asList(list.getAnnotations());
    }

    private String annotationName(PsiAnnotation annotation) {
        String name = annotation.getQualifiedName();
        return name == null ? "" : name.substring(name.lastIndexOf('.') + 1);
    }

    private PsiMethod resolveTarget(PsiElement invocation) {
        if (invocation instanceof PsiMethodCallExpression call) return call.resolveMethod();
        if (invocation instanceof PsiNewExpression creation) return creation.resolveMethod();
        if (invocation instanceof PsiMethodReferenceExpression reference) {
            PsiElement target = reference.resolve();
            return target instanceof PsiMethod method ? method : null;
        }
        return null;
    }

    private String callLabel(PsiElement invocation, PsiMethod resolved) {
        if (invocation instanceof PsiMethodCallExpression call) {
            return call.getMethodExpression().getText() + "()";
        }
        if (invocation instanceof PsiNewExpression creation) {
            PsiType type = creation.getType();
            return "new " + (type == null ? "?" : type.getPresentableText()) + "()";
        }
        if (invocation instanceof PsiMethodReferenceExpression reference) return reference.getText();
        return resolved == null ? invocation.getText() : resolved.getName() + "()";
    }

    private String branchOf(PsiElement invocation, PsiMethod sourceMethod) {
        List<String> context = new ArrayList<>();
        if (invocation instanceof PsiMethodReferenceExpression) context.add("方法引用 · 延迟执行");
        for (PsiElement current = invocation.getParent(); current != null && current != sourceMethod; current = current.getParent()) {
            if (current instanceof PsiLambdaExpression) context.add("Lambda · 延迟执行");
            if (current instanceof PsiSwitchStatement || current instanceof PsiSwitchExpression) context.add("switch 分支");
            if (current instanceof PsiCatchSection) context.add("catch 异常分支");
            if (current instanceof PsiTryStatement) context.add("try 语句");
        }
        return context.isEmpty() ? null : String.join(" ← ", context);
    }

    private List<ProjectGraph.BranchContext> branchesOf(PsiElement invocation, PsiMethod method, String methodId) {
        List<ProjectGraph.BranchContext> result = new ArrayList<>();
        for (PsiElement current = invocation.getParent(); current != null && current != method; current = current.getParent()) {
            if (!(current instanceof PsiIfStatement statement)) continue;
            PsiElement body;
            String kind;
            String header;
            if (statement.getThenBranch() != null && statement.getThenBranch().getTextRange().contains(invocation.getTextRange())) {
                body = statement.getThenBranch();
                kind = "if";
                header = "if (" + (statement.getCondition() == null ? "?" : statement.getCondition().getText()) + ")";
            } else if (statement.getElseBranch() != null && statement.getElseBranch().getTextRange().contains(invocation.getTextRange())) {
                body = statement.getElseBranch();
                kind = "else";
                header = "else";
            } else continue;
            var context = new ProjectGraph.BranchContext();
            context.id = methodId + ":branch:" + kind + ":" + statement.getTextRange().getStartOffset();
            context.kind = kind;
            context.header = header;
            context.startOffset = statement.getTextRange().getStartOffset();
            context.line = lineOf(statement);
            context.endLine = endLineOf(body);
            result.add(context);
        }
        Collections.reverse(result);
        return result;
    }

    private List<ProjectGraph.LoopContext> loopsOf(PsiElement invocation, PsiMethod method, String methodId) {
        List<ProjectGraph.LoopContext> result = new ArrayList<>();
        for (PsiElement current = invocation.getParent(); current != null && current != method; current = current.getParent()) {
            if (!(current instanceof PsiLoopStatement loop)) continue;
            var context = new ProjectGraph.LoopContext();
            context.id = methodId + ":loop:" + loop.getTextRange().getStartOffset();
            context.startOffset = loop.getTextRange().getStartOffset();
            context.kind = loop instanceof PsiForStatement || loop instanceof PsiForeachStatement ? "for"
                    : loop instanceof PsiDoWhileStatement ? "do" : "while";
            if (loop instanceof PsiDoWhileStatement statement) {
                context.header = "do … while (" + (statement.getCondition() == null ? "?" : statement.getCondition().getText()) + ")";
            } else {
                int headerLength = loop.getBody() == null ? loop.getTextLength()
                        : loop.getBody().getTextRange().getStartOffset() - loop.getTextRange().getStartOffset();
                context.header = loop.getText().substring(0, Math.min(headerLength, 200)).replaceAll("\\s+", " ").trim();
            }
            context.line = lineOf(loop);
            context.endLine = endLineOf(loop);
            result.add(context);
        }
        Collections.reverse(result);
        return result;
    }

    /** Classify infrastructure and actual property reads, never just names like getOrder(). */
    private String noiseReason(PsiMethod method) {
        PsiClass owner = method.getContainingClass();
        String name = owner == null ? "" : Objects.toString(owner.getQualifiedName(), "");
        if (name.startsWith("org.slf4j.") || name.startsWith("org.apache.logging.log4j.")
                || name.startsWith("org.apache.log4j.") || name.startsWith("ch.qos.logback.")
                || name.startsWith("java.util.logging.")) return "日志调用";
        if (name.startsWith("java.") || name.startsWith("javax.") || name.startsWith("jdk.")
                || name.startsWith("kotlin.")) return "基础库调用";
        if (name.startsWith("org.apache.commons.lang.") || name.startsWith("org.apache.commons.lang3.")
                || name.startsWith("org.apache.commons.collections.") || name.startsWith("org.apache.commons.collections4.")
                || name.startsWith("com.google.common.")) return "基础库调用";
        if (method.getParameterList().getParametersCount() == 0 && !method.isConstructor()) {
            PsiCodeBlock body = method.getBody();
            if (body != null && body.getStatements().length == 1
                    && body.getStatements()[0] instanceof PsiReturnStatement statement
                    && statement.getReturnValue() instanceof PsiReferenceExpression reference
                    && reference.resolve() instanceof PsiField
                    && PropertyUtilBase.hasGetterName(method)) return "字段 getter";
            if (method.getTextOffset() < 0 && (method.getNavigationElement() instanceof PsiField
                    || method.getNavigationElement() instanceof PsiRecordComponent)) return "字段 getter";
            if (owner != null && owner.isRecord() && method.getBody() == null
                    && Arrays.stream(owner.getRecordComponents()).anyMatch(component -> component.getName().equals(method.getName()))) return "字段 getter";
            if (owner != null && method.getTextOffset() < 0 && PropertyUtilBase.hasGetterName(method)
                    && PropertyUtilBase.findPropertyFieldByMember(method) != null) return "字段 getter";
        }
        return null;
    }

    int lineOf(PsiElement element) {
        // Generated/light methods (for example enum or Lombok members) may
        // have no source offset. Prefer their navigation target, then the
        // declaring class; never send a negative offset to Document.
        PsiElement location = element;
        if (location.getTextOffset() < 0) {
            PsiElement navigation = element.getNavigationElement();
            if (navigation != null && navigation.isValid() && navigation.getTextOffset() >= 0) {
                location = navigation;
            } else if (element instanceof PsiMember member && member.getContainingClass() != null) {
                location = member.getContainingClass();
            }
        }
        PsiFile file = location.getContainingFile();
        if (file == null) return 1;
        var document = PsiDocumentManager.getInstance(project).getDocument(file);
        return document == null ? 1 : document.getLineNumber(Math.max(0, Math.min(location.getTextOffset(), document.getTextLength()))) + 1;
    }

    private int endLineOf(PsiElement element) {
        PsiFile file = element.getContainingFile();
        var document = PsiDocumentManager.getInstance(project).getDocument(file);
        if (document == null) return lineOf(element);
        int endOffset = Math.max(0, Math.min(element.getTextRange().getEndOffset() - 1, document.getTextLength()));
        return document.getLineNumber(endOffset) + 1;
    }

    private String classId(PsiClass psiClass, VirtualFile file) {
        return Objects.toString(psiClass.getQualifiedName(), file.getPath() + "#" + psiClass.getTextOffset());
    }

    private String classKey(PsiClass psiClass) {
        if (psiClass == null) return "";
        return Objects.toString(psiClass.getQualifiedName(), psiClass.getName());
    }

    private String methodId(PsiMethod method, String classId) {
        return classId + "#" + method.getName() + "(" + Arrays.stream(method.getParameterList().getParameters())
                .map(parameter -> parameter.getType().getCanonicalText())
                .collect(Collectors.joining(",")) + ")";
    }

    private String methodKey(PsiMethod method) {
        return classKey(method.getContainingClass()) + "#" + method.getName() + "(" + Arrays.stream(method.getParameterList().getParameters())
                .map(parameter -> parameter.getType().getCanonicalText())
                .collect(Collectors.joining(",")) + ")";
    }

    private String signature(PsiMethod method) {
        return method.getName() + "(" + Arrays.stream(method.getParameterList().getParameters())
                .map(parameter -> parameter.getType().getPresentableText() + " " + parameter.getName())
                .collect(Collectors.joining(", ")) + ")";
    }

    private String classKind(PsiClass psiClass) {
        if (hasAnnotation(psiClass, "RestController") || hasAnnotation(psiClass, "Controller")) return "Controller";
        if (hasAnnotation(psiClass, "FeignClient") || hasAnnotation(psiClass, "HttpExchange")) return "Remote Service";
        if (hasAnnotation(psiClass, "Service")) return "Service";
        if (hasAnnotation(psiClass, "Repository")) return "Repository";
        if (hasAnnotation(psiClass, "Component")) return "Component";
        if (psiClass.isAnnotationType()) return "Annotation";
        if (psiClass.isInterface()) return "Interface";
        if (psiClass.isEnum()) return "Enum";
        if (psiClass.isRecord()) return "Record";
        return "Class";
    }
}
