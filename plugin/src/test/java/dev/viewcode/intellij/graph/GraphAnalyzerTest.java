package dev.viewcode.intellij.graph;

import com.intellij.openapi.progress.EmptyProgressIndicator;
import com.intellij.testFramework.fixtures.LightJavaCodeInsightFixtureTestCase5;
import org.junit.jupiter.api.Test;
import com.google.gson.Gson;
import java.nio.file.Files;
import java.nio.file.Path;

import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

/** PSI integration coverage for the source graph projection used by the UI. */
public final class GraphAnalyzerTest extends LightJavaCodeInsightFixtureTestCase5 {
    @Test
    public void classifiesSimpleGettersAndLoggingWithoutHidingBusinessGetMethods() {
        getFixture().addFileToProject("org/slf4j/Logger.java", "package org.slf4j; public interface Logger { void info(String message); }");
        getFixture().addFileToProject("demo/Bean.java", """
                package demo;
                public class Bean {
                  private String name;
                  public String getName() { return name; }
                  public String getOrder() { validate(); return name; }
                  private void validate() {}
                }
                """);
        getFixture().addFileToProject("demo/Flow.java", """
                package demo;
                public class Flow {
                  Bean bean;
                  org.slf4j.Logger log;
                  public void run() {
                    log.info(bean.getName());
                    String.format("%s", bean.getName());
                    bean.getOrder();
                    internal();
                  }
                  private void internal() {}
                }
                """);
        var graph = new GraphAnalyzer(getFixture().getProject()).analyze(new EmptyProgressIndicator());
        var run = graph.classes.stream().flatMap(c -> c.methods.stream()).filter(m -> m.name.equals("run")).findFirst().orElseThrow();
        assertEquals("字段 getter", run.calls.stream().filter(c -> c.label.equals("bean.getName()")).findFirst().orElseThrow().noiseReason);
        assertEquals("日志调用", run.calls.stream().filter(c -> c.label.equals("log.info()")).findFirst().orElseThrow().noiseReason);
        assertEquals("基础库调用", run.calls.stream().filter(c -> c.label.equals("String.format()")).findFirst().orElseThrow().noiseReason);
        assertNull(run.calls.stream().filter(c -> c.label.equals("bean.getOrder()")).findFirst().orElseThrow().noiseReason);
        assertNull(run.calls.stream().filter(c -> c.label.equals("internal()")).findFirst().orElseThrow().noiseReason);
        assertNotNull(run.calls.stream().filter(c -> c.label.equals("internal()")).findFirst().orElseThrow().targetMethodId);
    }

    @Test
    public void exportsNestedAndAdjacentLoopIdentitiesAndSourceRanges() throws Exception {
        getFixture().addFileToProject("demo/LoopFlow.java", """
                package demo;
                public class LoopFlow {
                  public void run() {
                    before();
                    for (int i = 0; i < 2; i++) {
                      step();
                      while (running()) { save(); }
                    }
                    for (String value : values()) { save(); }
                    do { step(); } while (running());
                    after();
                  }
                  private void before() {}
                  private void step() {}
                  private void save() {}
                  private void after() {}
                  private boolean running() { return false; }
                  private String[] values() { return null; }
                }
                """);
        var graph = new GraphAnalyzer(getFixture().getProject()).analyze(new EmptyProgressIndicator());
        var run = graph.classes.get(0).methods.stream().filter(m -> m.name.equals("run")).findFirst().orElseThrow();
        var nested = run.calls.stream().filter(c -> c.label.equals("save()") && c.loops.size() == 2).findFirst().orElseThrow();
        assertEquals(java.util.List.of("for", "while"), nested.loops.stream().map(loop -> loop.kind).toList());
        assertEquals(5, nested.loops.get(0).line);
        assertEquals(8, nested.loops.get(0).endLine);
        assertTrue(run.calls.stream().filter(c -> c.label.equals("before()") || c.label.equals("after()")).allMatch(c -> c.loops.isEmpty()));
        var otherFor = run.calls.stream().filter(c -> c.label.equals("save()") && c.loops.size() == 1).findFirst().orElseThrow();
        assertNotEquals(nested.loops.get(0).id, otherFor.loops.get(0).id);
        assertTrue(run.calls.stream().anyMatch(c -> c.loops.stream().anyMatch(loop -> loop.kind.equals("do"))));
        assertTrue(run.calls.stream().noneMatch(c -> c.branch != null && c.branch.contains("循环")));
        Files.createDirectories(Path.of("build/verification"));
        Files.writeString(Path.of("build/verification/loops-graph.json"), new Gson().toJson(graph));
    }

    @Test
    public void generatedMethodsWithoutOffsetsUseSourceNavigationOrDeclaringClass() {
        var file = (com.intellij.psi.PsiJavaFile) getFixture().addFileToProject("demo/Generated.java", """
                package demo;

                public class Generated {
                  private String value;
                }
                """);
        com.intellij.openapi.application.ReadAction.run(() -> {
            var owner = file.getClasses()[0];
            var generated = new com.intellij.psi.impl.light.LightMethodBuilder(owner.getManager(), "getValue")
                    .setContainingClass(owner);
            assertEquals(-1, generated.getTextOffset(), "Real light PSI reproduces the reported offset");
            var analyzer = new GraphAnalyzer(getFixture().getProject());
            generated.setNavigationElement(owner.getFields()[0]);
            assertEquals(4, analyzer.lineOf(generated));
            var withoutNavigation = new com.intellij.psi.impl.light.LightMethodBuilder(owner.getManager(), "generated")
                    .setContainingClass(owner);
            assertEquals(3, analyzer.lineOf(withoutNavigation));
        });
    }

    @Test
    public void scansEnumsAndRecordsWithGeneratedMembers() {
        getFixture().addFileToProject("demo/State.java", """
                package demo;
                public enum State { NEW, DONE;
                  public static State load(String name) { return valueOf(name); }
                }
                """);
        getFixture().addFileToProject("demo/Order.java", "package demo; public record Order(String id) {}");
        var graph = new GraphAnalyzer(getFixture().getProject()).analyze(new EmptyProgressIndicator());
        assertEquals(2, graph.classes.size());
        assertTrue(graph.classes.stream().flatMap(c -> c.methods.stream()).allMatch(m -> m.line >= 1));
        var load = graph.classes.stream().flatMap(c -> c.methods.stream()).filter(m -> m.name.equals("load")).findFirst().orElseThrow();
        assertTrue(load.calls.stream().anyMatch(c -> c.label.equals("valueOf()")));
    }

    @Test
    public void analyzesDemoRoutesAndExportsActualPsiGraph() throws Exception {
        Path sourceRoot = Path.of("examples/demo/src/main/java");
        try (var files = Files.walk(sourceRoot)) {
            for (Path file : files.filter(path -> path.toString().endsWith(".java")).toList()) {
                getFixture().addFileToProject(sourceRoot.relativize(file).toString().replace('\\', '/'), Files.readString(file));
            }
        }
        ProjectGraph graph = new GraphAnalyzer(getFixture().getProject()).analyze(new EmptyProgressIndicator());
        var controller = graph.classes.stream().filter(item -> item.name.equals("OrderController")).findFirst().orElseThrow();
        assertEquals(2, controller.entryMethodIds.size());
        assertTrue(controller.methods.stream().anyMatch(method -> "POST /orders/".equals(method.endpoint) || "POST /orders".equals(method.endpoint)));
        var service = graph.classes.stream().filter(item -> item.name.equals("OrderService")).findFirst().orElseThrow();
        var create = service.methods.stream().filter(item -> item.name.equals("createOrder")).findFirst().orElseThrow();
        assertTrue(create.calls.stream().anyMatch(call -> call.targetMethodId != null && call.targetMethodId.contains("OrderRepository#save(")));
        assertTrue(create.calls.stream().anyMatch(call -> call.branches.stream().anyMatch(branch -> branch.kind.equals("if"))));
        assertEquals(2, graph.classes.stream().flatMap(item -> item.methods.stream()).flatMap(method -> method.calls.stream())
                .filter(call -> create.id.equals(call.targetMethodId)).count());
        Path output = Path.of("build/verification/demo-graph.json");
        Files.createDirectories(output.getParent());
        Files.writeString(output, new Gson().toJson(graph));
    }

    @Test
    public void followsSourceInterfaceImplementationsAndMarksDeferredBodies() {
        getFixture().addFileToProject("demo/Port.java", "package demo; public interface Port { void save(); }");
        getFixture().addFileToProject("demo/Adapter.java", "package demo; public class Adapter implements Port { public void save() { finish(); } private void finish() {} }");
        getFixture().addFileToProject("demo/Caller.java", """
                package demo;
                public class Caller {
                  Port port;
                  public void run() { port.save(); Runnable later = () -> port.save(); }
                }
                """);
        ProjectGraph graph = new GraphAnalyzer(getFixture().getProject()).analyze(new EmptyProgressIndicator());
        var port = graph.classes.stream().filter(item -> item.name.equals("Port")).findFirst().orElseThrow();
        assertEquals("DISPATCH", port.methods.get(0).calls.get(0).kind);
        assertEquals("demo.Adapter#save()", port.methods.get(0).calls.get(0).targetMethodId);
        var caller = graph.classes.stream().filter(item -> item.name.equals("Caller")).findFirst().orElseThrow();
        assertTrue(caller.methods.stream().flatMap(method -> method.calls.stream())
                .anyMatch(call -> call.branch != null && call.branch.contains("Lambda")));
    }

    @Test
    public void marksIfAndElseBodiesAsPairedIndentedContexts() {
        getFixture().addFileToProject("demo/Decision.java", """
                package demo;
                public class Decision {
                  private boolean valid() { return true; }
                  private void accept() {}
                  private void reject() {}
                  public void run() {
                    if (valid()) {
                      accept();
                    } else {
                      reject();
                    }
                  }
                }
                """);
        var graph = new GraphAnalyzer(getFixture().getProject()).analyze(new EmptyProgressIndicator());
        var run = graph.classes.stream().flatMap(item -> item.methods.stream()).filter(item -> item.name.equals("run")).findFirst().orElseThrow();
        var condition = run.calls.stream().filter(call -> call.label.equals("valid()" )).findFirst().orElseThrow();
        var accepted = run.calls.stream().filter(call -> call.label.equals("accept()" )).findFirst().orElseThrow();
        var rejected = run.calls.stream().filter(call -> call.label.equals("reject()" )).findFirst().orElseThrow();
        assertTrue(condition.branches.isEmpty(), "Condition evaluation precedes the branch and should not carry an if suffix");
        assertEquals("if", accepted.branches.get(0).kind);
        assertEquals("if (valid())", accepted.branches.get(0).header);
        assertEquals("else", rejected.branches.get(0).kind);
        assertTrue(accepted.branches.get(0).endLine >= accepted.line);
        assertTrue(rejected.branches.get(0).endLine >= rejected.line);
    }
    @Override
    protected String getRelativePath() {
        return "";
    }

    @Override
    protected String getTestDataPath() {
        return System.getProperty("user.dir");
    }

    @Test
    public void testResolvesOrderedCallsAndSharedTarget() {
        var fixture = getFixture();
        fixture.addFileToProject("demo/OrderRepository.java", """
                package demo;
                public class OrderRepository { public Order save(Order order) { return order; } }
                record Order(String id) {}
                """);
        fixture.addFileToProject("demo/OrderService.java", """
                package demo;
                public class OrderService {
                  private final OrderRepository orderRepository = new OrderRepository();
                  public Order createOrder(String id) {
                    validate(id);
                    return orderRepository.save(new Order(id));
                  }
                  private void validate(String id) { if (id == null) throw new IllegalArgumentException(); }
                }
                """);
        fixture.addFileToProject("demo/OrderController.java", """
                package demo;
                public class OrderController {
                  private final OrderService service = new OrderService();
                  public Order create(String id) { return service.createOrder(id); }
                }
                """);
        fixture.addFileToProject("demo/OrderJob.java", """
                package demo;
                public class OrderJob {
                  private final OrderService service = new OrderService();
                  public Order run(String id) { return service.createOrder(id); }
                }
                """);

        ProjectGraph graph = new GraphAnalyzer(fixture.getProject()).analyze(new EmptyProgressIndicator());
        Map<String, ProjectGraph.GraphClass> classes = graph.classes.stream()
                .collect(Collectors.toMap(item -> item.name, Function.identity()));
        assertTrue(classes.containsKey("OrderService"));
        ProjectGraph.GraphMethod create = classes.get("OrderService").methods.stream()
                .filter(method -> method.name.equals("createOrder")).findFirst().orElseThrow();
        assertEquals("validate()", create.calls.get(0).label);
        assertTrue(create.calls.stream().anyMatch(call -> call.label.startsWith("new Order")));
        ProjectGraph.CallSite save = create.calls.stream().filter(call -> call.label.endsWith("save()"))
                .findFirst().orElseThrow();
        assertEquals("demo.OrderRepository#save(demo.Order)", save.targetMethodId, create.calls.stream()
                .map(call -> call.label + "=>" + call.targetMethodId + "/" + call.external + "/" + call.targetLabel)
                .collect(Collectors.joining(", ")));

        long callers = graph.classes.stream().flatMap(item -> item.methods.stream())
                .flatMap(method -> method.calls.stream())
                .filter(call -> create.id.equals(call.targetMethodId)).count();
        assertEquals(2, callers);
    }
}
