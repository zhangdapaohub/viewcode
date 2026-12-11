package dev.viewcode.intellij.graph;

import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.module.JavaModuleType;
import com.intellij.openapi.module.ModuleManager;
import com.intellij.openapi.progress.EmptyProgressIndicator;
import com.intellij.openapi.roots.ModuleRootModificationUtil;
import com.intellij.testFramework.PsiTestUtil;
import com.intellij.testFramework.builders.JavaModuleFixtureBuilder;
import com.intellij.testFramework.fixtures.IdeaTestFixtureFactory;
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture;
import com.intellij.testFramework.fixtures.JavaTestFixtureFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.TestInfo;
import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class GraphAnalyzerModuleTest {
    private JavaCodeInsightTestFixture fixture;

    @BeforeEach
    void setUp(TestInfo info) throws Exception {
        var builder = IdeaTestFixtureFactory.getFixtureFactory().createFixtureBuilder(
                "ViewcodeModules_" + info.getTestMethod().orElseThrow().getName());
        fixture = JavaTestFixtureFactory.getFixtureFactory().createCodeInsightFixture(builder.getFixture());
        builder.addModule(JavaModuleFixtureBuilder.class).addSourceContentRoot(fixture.getTempDirPath());
        fixture.setTestDataPath(System.getProperty("user.dir"));
        fixture.setUp();
    }

    @AfterEach
    void tearDown() throws Exception {
        if (fixture != null) fixture.tearDown();
    }

    private JavaCodeInsightTestFixture getFixture() { return fixture; }

    @Test
    void limitsFilesAndImplementationSearchToSelectedModuleEvenWithDependencies() throws Exception {
        getFixture().addFileToProject("api/Port.java", "package api; public interface Port { void save(); }");
        getFixture().addFileToProject("api/Entry.java", """
                package api;
                public class Entry {
                  remote.OtherService remote;
                  Port port;
                  public void run() { local(); remote.save(); port.save(); }
                  private void local() {}
                }
                """);
        var outsideFile = getFixture().addFileToProject("service-b/remote/OtherService.java", """
                package remote;
                public class OtherService implements api.Port {
                  public void save() { finish(); }
                  private void finish() {}
                }
                """);
        var root = outsideFile.getVirtualFile().getParent().getParent();
        var moduleDirectory = java.nio.file.Files.createTempDirectory("viewcode-module-test-");
        var other = new AtomicReference<com.intellij.openapi.module.Module>();
        try {
            ApplicationManager.getApplication().invokeAndWait(() -> WriteAction.run(() -> {
                var module = ModuleManager.getInstance(getFixture().getProject()).newModule(
                        moduleDirectory.resolve("other-service.iml"), JavaModuleType.getModuleType().getId());
                other.set(module);
                PsiTestUtil.addContentRoot(module, root);
                PsiTestUtil.addSourceRoot(module, root);
                ModuleRootModificationUtil.addDependency(getFixture().getModule(), module);
                ModuleRootModificationUtil.addDependency(module, getFixture().getModule());
            }));
            var analyzer = new GraphAnalyzer(getFixture().getProject());
            assertThrows(IllegalStateException.class, () -> analyzer.analyze(new EmptyProgressIndicator()),
                    "A multi-module project must never implicitly scan all modules");
            var graph = analyzer.analyze(new EmptyProgressIndicator(), getFixture().getModule().getName());
            assertEquals(2, graph.javaFiles, "Foreign module files must not be scanned");
            assertEquals(2, graph.classes.size());
            assertEquals(getFixture().getModule().getName(), graph.moduleName);
            assertFalse(graph.classes.stream().anyMatch(c -> c.name.equals("OtherService")));
            var run = graph.classes.stream().flatMap(c -> c.methods.stream()).filter(m -> m.name.equals("run")).findFirst().orElseThrow();
            var boundary = run.calls.stream().filter(c -> c.label.equals("remote.save()")).findFirst().orElseThrow();
            assertTrue(boundary.external);
            assertEquals("模块外", boundary.externalReason, "Resolved source dependency stays an explicit boundary");
            assertNull(boundary.targetMethodId);
            assertTrue(run.calls.stream().anyMatch(c -> "local()".equals(c.label) && c.targetMethodId != null));
            var port = graph.classes.stream().filter(c -> c.name.equals("Port")).findFirst().orElseThrow();
            assertTrue(port.methods.get(0).calls.isEmpty(), "Implementation search must not escape module scope");

            var otherGraph = analyzer.analyze(new EmptyProgressIndicator(), "other-service");
            assertEquals(1, otherGraph.javaFiles);
            assertEquals("OtherService", otherGraph.classes.get(0).name);
        } finally {
            try {
                if (other.get() != null && !other.get().isDisposed()) ApplicationManager.getApplication().invokeAndWait(() -> WriteAction.run(() ->
                        ModuleManager.getInstance(getFixture().getProject()).disposeModule(other.get())));
            } finally {
                com.intellij.openapi.util.io.FileUtil.delete(moduleDirectory.toFile());
            }
        }
    }

    @Test
    void removedModuleFailsWithoutFallingBackToWholeProject() {
        getFixture().addFileToProject("demo/Entry.java", "package demo; public class Entry { public void run() {} }");
        var error = assertThrows(IllegalStateException.class, () -> new GraphAnalyzer(getFixture().getProject())
                .analyze(new EmptyProgressIndicator(), "missing-service"));
        assertTrue(error.getMessage().contains("模块"));
    }
}
