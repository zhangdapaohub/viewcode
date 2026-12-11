package dev.viewcode.intellij.graph;

import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.progress.EmptyProgressIndicator;
import com.intellij.openapi.progress.ProcessCanceledException;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.testFramework.fixtures.LightJavaCodeInsightFixtureTestCase5;
import com.intellij.util.concurrency.AppExecutorUtil;
import org.junit.jupiter.api.Test;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

class GraphAnalyzerConcurrencyTest extends LightJavaCodeInsightFixtureTestCase5 {
    @Override protected String getRelativePath() { return ""; }
    @Override protected String getTestDataPath() { return System.getProperty("user.dir"); }

    @Test
    void pendingEditorWritePreemptsReadChunkAndReadRetries() throws Exception {
        var analyzer = new GraphAnalyzer(getFixture().getProject());
        var indicator = new EmptyProgressIndicator();
        var entered = new CountDownLatch(1);
        var wrote = new CountDownLatch(1);
        var release = new AtomicBoolean();
        var attempts = new AtomicInteger();
        var future = AppExecutorUtil.getAppExecutorService().submit(() -> analyzer.readChunk(() -> {
            attempts.incrementAndGet();
            entered.countDown();
            while (!release.get()) {
                ProgressManager.checkCanceled();
                Thread.onSpinWait();
            }
            return 42;
        }, indicator));
        try {
            assertTrue(entered.await(10, TimeUnit.SECONDS));
            ApplicationManager.getApplication().invokeLater(() -> WriteAction.run(() -> {
                release.set(true);
                wrote.countDown();
            }));
            assertTrue(wrote.await(5, TimeUnit.SECONDS), "An editor write must not wait for the full scan");
            assertEquals(42, future.get(10, TimeUnit.SECONDS));
            assertTrue(attempts.get() >= 2, "Read must restart after yielding to the writer");
        } finally {
            release.set(true);
            indicator.cancel();
            future.cancel(true);
        }
    }

    @Test
    void cancellingDuringFileCatalogStopsBeforeMethodScan() {
        for (int i = 0; i < 40; i++) getFixture().addFileToProject("bulk/C" + i + ".java",
                "package bulk; public class C" + i + " { public void run() {} }");
        var indicator = new EmptyProgressIndicator();
        var progress = new AtomicInteger();
        var analyzer = new GraphAnalyzer(getFixture().getProject(), message -> {
            if (progress.incrementAndGet() == 3) indicator.cancel();
        });
        assertThrows(ProcessCanceledException.class, () -> analyzer.analyze(indicator));
        assertEquals(3, progress.get());
    }

    @Test
    void scansLargeSourceSampleWithEditorWritesBetweenChunks() throws Exception {
        for (int i = 0; i < 240; i++) {
            StringBuilder source = new StringBuilder("package scale; public class C" + i + " {");
            for (int m = 0; m < 8; m++) source.append("public void m").append(m).append("() { m").append((m + 1) % 8).append("(); }");
            getFixture().addFileToProject("scale/C" + i + ".java", source.append("}").toString());
        }
        var updates = new AtomicInteger();
        var writes = new AtomicInteger();
        long started = System.nanoTime();
        var graph = new GraphAnalyzer(getFixture().getProject(), message -> {
            if (updates.incrementAndGet() % 100 == 0) {
                ApplicationManager.getApplication().invokeAndWait(() -> WriteAction.run(writes::incrementAndGet));
            }
        }).analyze(new EmptyProgressIndicator());
        assertEquals(240, graph.classes.size());
        assertEquals(1920, graph.analyzedMethods);
        assertEquals(1920, graph.classes.stream().flatMap(c -> c.methods.stream()).mapToInt(m -> m.calls.size()).sum());
        assertTrue(writes.get() >= 20);
        java.nio.file.Files.createDirectories(java.nio.file.Path.of("build/verification"));
        java.nio.file.Files.writeString(java.nio.file.Path.of("build/verification/large-scan.json"),
                "{\"classes\":240,\"methods\":1920,\"editorWrites\":" + writes.get()
                        + ",\"elapsedMs\":" + TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started) + "}");
    }

    @Test
    void editingSourcesBetweenChunksStopsInsteadOfReturningMixedRevision() {
        var file = getFixture().addFileToProject("edit/Source.java", "package edit; public class Source { public void run() {} }");
        var changed = new AtomicBoolean();
        var failure = assertThrows(IllegalStateException.class, () -> new GraphAnalyzer(getFixture().getProject(), message -> {
            if (changed.compareAndSet(false, true)) ApplicationManager.getApplication().invokeAndWait(() -> WriteAction.run(() -> {
                var document = com.intellij.psi.PsiDocumentManager.getInstance(getFixture().getProject()).getDocument(file);
                assertNotNull(document);
                document.setText("package edit; public class Source { public void changed() {} }");
                com.intellij.psi.PsiDocumentManager.getInstance(getFixture().getProject()).commitAllDocuments();
            }));
        }).analyze(new EmptyProgressIndicator()));
        assertTrue(failure.getMessage().contains("变化"));
    }
}
