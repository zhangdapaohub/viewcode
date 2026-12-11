package dev.viewcode.intellij.graph;

import com.intellij.openapi.application.ReadAction;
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
import org.jetbrains.annotations.NotNull;

import java.util.*;
import java.util.stream.Collectors;

/** Builds the source call graph from indexed Java PSI, without running project code. */
public final class GraphAnalyzer {
    private static final int MAX_CLASSES = 3_000;
    private static final int MAX_METHODS = 30_000;
    private static final int MAX_CALLS = 100_000;

    private final Project project;
    private final Map<PsiFile, int[]> lineStarts = new IdentityHashMap<>();

    public GraphAnalyzer(@NotNull Project project) {
        this.project = project;
    }

    public ProjectGraph analyze(@NotNull ProgressIndicator indicator) {
        return ReadAction.compute(() -> analyzeUnderReadAction(indicator));
    }

    private ProjectGraph analyzeUnderReadAction(ProgressIndicator indicator) {
        ProjectGraph graph = new ProjectGraph();
        graph.projectName = project.getName();
        graph.projectPath = project.getBasePath();

        Collection<VirtualFile> javaFiles = FilenameIndex.getAllFilesByExt(
                project, "java", GlobalSearchScope.projectScope(project));
        graph.javaFiles = javaFiles.size();
        ProjectFileIndex fileIndex = ProjectRootManager.getInstance(project).getFileIndex();

        Map<PsiClass, ProjectGraph.GraphClass> classes = new IdentityHashMap<>();
        Map<PsiMethod, ProjectGraph.GraphMethod> methods = new IdentityHashMap<>();
        Map<String, ProjectGraph.GraphClass> classesByKey = new HashMap<>();
        Map<String, ProjectGraph.GraphMethod> methodsByKey = new HashMap<>();
        int parsedFiles = 0;

        for (VirtualFile virtualFile : javaFiles.stream().sorted(Comparator.comparing(VirtualFile::getPath)).toList()) {
            ProgressManager.checkCanceled();
            indicator.setText2("Indexing " + virtualFile.getName());
            PsiFile psiFile = PsiManager.getInstance(project).findFile(virtualFile);
            if (!(psiFile instanceof PsiJavaFile javaFile)) continue;
            parsedFiles++;
            boolean testSource = fileIndex.isInTestSourceContent(virtualFile);
            for (PsiClass psiClass : PsiTreeUtil.findChildrenOfType(javaFile, PsiClass.class)) {
                if (psiClass instanceof PsiAnonymousClass || psiClass.isAnnotationType() && psiClass.getName() == null) continue;
                if (classes.size() >= MAX_CLASSES) {
                    graph.diagnostics.add("Reached the " + MAX_CLASSES + " Java class analysis limit; narrow the source scope and retry.");
                    break;
                }
                String classId = classId(psiClass, virtualFile);
                ProjectGraph.GraphClass classNode = new ProjectGraph.GraphClass();
                classNode.id = classId;
                classNode.name = Optional.ofNullable(psiClass.getName()).orElse(virtualFile.getNameWithoutExtension());
                classNode.qualifiedName = Optional.ofNullable(psiClass.getQualifiedName()).orElse(classNode.name);
                classNode.kind = classKind(psiClass);
                classNode.file = virtualFile.getPath();
                classNode.line = lineOf(psiClass);
                classNode.testSource = testSource;
                classes.put(psiClass, classNode);
                classesByKey.put(classKey(psiClass), classNode);
                graph.classes.add(classNode);

                for (PsiMethod psiMethod : psiClass.getMethods()) {
                    if (psiMethod.getContainingClass() != psiClass) continue;
                    if (methods.size() >= MAX_METHODS) {
                        graph.diagnostics.add("Reached the " + MAX_METHODS + " Java method analysis limit; narrow the source scope and retry.");
                        break;
                    }
                    String methodId = methodId(psiMethod, classId);
                    ProjectGraph.GraphMethod methodNode = new ProjectGraph.GraphMethod();
                    methodNode.id = methodId;
                    methodNode.name = psiMethod.isConstructor() ? classNode.name : psiMethod.getName();
                    methodNode.signature = signature(psiMethod);
                    methodNode.file = virtualFile.getPath();
                    methodNode.line = lineOf(psiMethod);
                    methodNode.publicMethod = psiMethod.hasModifierProperty(PsiModifier.PUBLIC);
                    methodNode.testSource = testSource;
                    methodNode.endpoint = endpointFor(psiClass, psiMethod);
                    methods.put(psiMethod, methodNode);
                    methodsByKey.put(methodKey(psiMethod), methodNode);
                    classNode.methods.add(methodNode);
                    if (methodNode.endpoint != null && !testSource) {
                        classNode.entry = true;
                        classNode.entryMethodIds.add(methodId);
                    }
                }
            }
        }

        graph.analyzedMethods = methods.size();
        if (parsedFiles == 0) graph.diagnostics.add("No Java source files were found. Make sure the project is opened and indexed in IntelliJ IDEA.");

        int totalCalls = 0;
        boolean callLimitReached = false;
        for (Map.Entry<PsiMethod, ProjectGraph.GraphMethod> entry : methods.entrySet().stream()
                .sorted(Comparator.comparing(item -> item.getValue().id)).toList()) {
            if (callLimitReached) break;
            ProgressManager.checkCanceled();
            PsiMethod sourceMethod = entry.getKey();
            PsiCodeBlock body = sourceMethod.getBody();
            if (body == null) {
                // A source interface is a real level in the graph. Its possible
                // implementation bodies are explicit candidates, not runtime facts.
                for (PsiMethod implementation : OverridingMethodsSearch.search(sourceMethod,
                        GlobalSearchScope.projectScope(project), true).findAll()) {
                    if (implementation.getBody() == null) continue;
                    ProjectGraph.GraphMethod targetNode = methodsByKey.get(methodKey(implementation));
                    ProjectGraph.GraphClass targetClass = classesByKey.get(classKey(implementation.getContainingClass()));
                    if (targetNode == null || targetClass == null) continue;
                    if (++totalCalls > MAX_CALLS) {
                        graph.diagnostics.add("Reached the " + MAX_CALLS + " method-call analysis limit; narrow the source scope and retry.");
                        callLimitReached = true;
                        break;
                    }
                    ProjectGraph.CallSite candidate = new ProjectGraph.CallSite();
                    candidate.id = entry.getValue().id + ":implementation:" + targetNode.id;
                    candidate.label = targetClass.name + "." + implementation.getName() + "()";
                    candidate.kind = "DISPATCH";
                    candidate.order = entry.getValue().calls.size();
                    candidate.line = entry.getValue().line;
                    candidate.branch = "源码实现候选";
                    candidate.targetMethodId = targetNode.id;
                    candidate.targetClassId = targetClass.id;
                    entry.getValue().calls.add(candidate);
                }
                continue;
            }

            List<PsiElement> invocationElements = new ArrayList<>();
            invocationElements.addAll(PsiTreeUtil.findChildrenOfType(body, PsiMethodCallExpression.class));
            invocationElements.addAll(PsiTreeUtil.findChildrenOfType(body, PsiNewExpression.class));
            invocationElements.addAll(PsiTreeUtil.findChildrenOfType(body, PsiMethodReferenceExpression.class));
            invocationElements.removeIf(invocation -> !belongsToMethodBody(invocation, sourceMethod));
            // Nested calls complete inside-out (arguments and receivers execute
            // before the call itself); source start offsets get that wrong.
            invocationElements.sort(Comparator.comparingInt(element -> element.getTextRange().getEndOffset()));

            int order = 0;
            for (PsiElement invocation : invocationElements) {
                if (++totalCalls > MAX_CALLS) {
                    graph.diagnostics.add("Reached the " + MAX_CALLS + " method-call analysis limit; narrow the source scope and retry.");
                    callLimitReached = true;
                    break;
                }
                PsiMethod target = resolveTarget(invocation);
                ProjectGraph.CallSite call = new ProjectGraph.CallSite();
                call.id = entry.getValue().id + ":call:" + order;
                call.label = callLabel(invocation, target);
                call.kind = invocation instanceof PsiNewExpression ? "CONSTRUCTOR" : invocation instanceof PsiMethodReferenceExpression ? "METHOD_REFERENCE" : "CALL";
                call.order = order++;
                call.line = lineOf(invocation);
                call.branch = branchOf(invocation, sourceMethod);

                if (target != null) {
                    ProjectGraph.GraphMethod targetNode = methods.get(target);
                    if (targetNode == null) targetNode = methodsByKey.get(methodKey(target));
                    if (targetNode != null) {
                        call.targetMethodId = targetNode.id;
                        ProjectGraph.GraphClass targetClass = classes.get(target.getContainingClass());
                        if (targetClass == null) targetClass = classesByKey.get(classKey(target.getContainingClass()));
                        if (targetClass != null) call.targetClassId = targetClass.id;
                    } else {
                        PsiClass owner = target.getContainingClass();
                        call.external = true;
                        call.targetLabel = (owner == null ? "External" : Objects.toString(owner.getQualifiedName(), owner.getName()))
                                + "." + target.getName() + "()";
                    }
                } else {
                    call.external = true;
                    call.targetLabel = callLabel(invocation, null);
                }
                entry.getValue().calls.add(call);
            }
        }

        graph.entryClassIds = graph.classes.stream()
                .filter(node -> node.entry)
                .map(node -> node.id)
                .sorted()
                .collect(Collectors.toCollection(ArrayList::new));

        if (graph.entryClassIds.isEmpty() && !graph.classes.isEmpty()) {
            graph.diagnostics.add("No Spring/JAX-RS/web/message entry points detected. The graph starts from public Java methods instead.");
            for (ProjectGraph.GraphClass classNode : graph.classes) {
                List<ProjectGraph.GraphMethod> publicMethods = classNode.methods.stream()
                        .filter(method -> method.publicMethod && !method.testSource)
                        .toList();
                if (!publicMethods.isEmpty()) {
                    classNode.entry = true;
                    publicMethods.forEach(method -> classNode.entryMethodIds.add(method.id));
                    graph.entryClassIds.add(classNode.id);
                }
            }
        }
        return finish(graph, classes);
    }

    private ProjectGraph finish(ProjectGraph graph, Map<PsiClass, ProjectGraph.GraphClass> classes) {
        graph.classes.sort(Comparator.comparing(node -> node.qualifiedName.toLowerCase(Locale.ROOT)));
        for (ProjectGraph.GraphClass classNode : graph.classes) {
            classNode.methods.sort(Comparator.comparingInt((ProjectGraph.GraphMethod method) -> method.line)
                    .thenComparing(method -> method.signature));
            classNode.entryMethodIds.sort(String::compareTo);
        }
        graph.diagnostics = new ArrayList<>(new LinkedHashSet<>(graph.diagnostics));
        return graph;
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
            if (current instanceof PsiIfStatement statement) {
                String condition = statement.getCondition() == null ? "?" : statement.getCondition().getText();
                if (statement.getCondition() != null && statement.getCondition().getTextRange().contains(invocation.getTextRange())) context.add("if 条件: " + condition);
                else if (statement.getThenBranch() != null && statement.getThenBranch().getTextRange().contains(invocation.getTextRange())) context.add("if: " + condition);
                else if (statement.getElseBranch() != null && statement.getElseBranch().getTextRange().contains(invocation.getTextRange())) context.add("else: " + condition);
            }
            if (current instanceof PsiSwitchStatement || current instanceof PsiSwitchExpression) context.add("switch 分支");
            if (current instanceof PsiLoopStatement) context.add("循环");
            if (current instanceof PsiCatchSection) context.add("catch 异常分支");
            if (current instanceof PsiTryStatement) context.add("try 语句");
        }
        return context.isEmpty() ? null : String.join(" ← ", context);
    }

    private int lineOf(PsiElement element) {
        PsiFile file = element.getContainingFile();
        if (file == null) return 1;
        int[] starts = lineStarts.computeIfAbsent(file, source -> {
            String text = source.getText();
            int[] offsets = new int[(int) text.chars().filter(character -> character == '\n').count() + 1];
            int next = 1;
            for (int offset = 0; offset < text.length(); offset++) {
                if (text.charAt(offset) == '\n') offsets[next++] = offset + 1;
            }
            return offsets;
        });
        int line = Arrays.binarySearch(starts, element.getTextOffset());
        return line >= 0 ? line + 1 : -line - 1;
    }

    private boolean belongsToMethodBody(PsiElement invocation, PsiMethod sourceMethod) {
        for (PsiElement current = invocation.getParent(); current != null && current != sourceMethod; current = current.getParent()) {
            if (current instanceof PsiClass || current instanceof PsiMethod) return false;
        }
        return true;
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
        if (psiClass.isInterface()) return "Interface";
        if (psiClass.isEnum()) return "Enum";
        if (psiClass.isRecord()) return "Record";
        return "Class";
    }
}
