package dev.viewcode.intellij.ui;

import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.registry.Registry;
import com.intellij.openapi.wm.ToolWindow;
import com.intellij.testFramework.fixtures.LightJavaCodeInsightFixtureTestCase5;
import com.intellij.ui.content.ContentFactory;
import com.intellij.ui.jcef.JBCefBrowser;
import com.intellij.ui.jcef.JBCefBrowserBase;
import com.intellij.ui.jcef.JBCefJSQuery;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import org.junit.jupiter.api.Test;
import java.lang.reflect.Proxy;
import java.util.concurrent.atomic.AtomicReference;
import static org.junit.jupiter.api.Assertions.*;

/** Exercises the real Chromium renderer and Java bridge, without project-trust UI. */
public class JcefBridgeTest extends LightJavaCodeInsightFixtureTestCase5 {
    @Override protected String getRelativePath() { return ""; }
    @Override protected String getTestDataPath() { return System.getProperty("user.dir"); }

    @Test
    void realJcefLoadsAnalyzesExpandsAndCallsBack() throws Exception {
        Registry.get("ide.browser.jcef.headless.enabled").setValue(true, getFixture().getTestRootDisposable());
        getFixture().addFileToProject("demo/Repository.java", "package demo; public class Repository { public void save() {} }");
        getFixture().addFileToProject("demo/Service.java", "package demo; public class Service { Repository repo; public void create() { repo.save(); } }");
        getFixture().addFileToProject("demo/Controller.java", "package demo; public class Controller { Service service; public void run() { service.create(); } }");
        var manager = ContentFactory.getInstance().createContentManager(false, getFixture().getProject());
        Disposer.register(getFixture().getTestRootDisposable(), manager);
        ToolWindow window = (ToolWindow) Proxy.newProxyInstance(ToolWindow.class.getClassLoader(), new Class[]{ToolWindow.class},
                (proxy, method, args) -> method.getName().equals("getContentManager") ? manager : null);
        AtomicReference<JBCefBrowser> browserRef = new AtomicReference<>();
        ApplicationManager.getApplication().invokeAndWait(() -> new ViewcodeToolWindowFactory(() -> {
            var browser = JBCefBrowser.createBuilder().setOffScreenRendering(true).setCreateImmediately(false).build();
            browserRef.set(browser);
            return browser;
        }).createToolWindowContent(getFixture().getProject(), window));
        var browser = browserRef.get();
        assertNotNull(browser, "JCEF must be supported by the test JetBrains Runtime");
        var query = JBCefJSQuery.create((JBCefBrowserBase) browser);
        Disposer.register(getFixture().getTestRootDisposable(), query);
        var diagnosticQuery = JBCefJSQuery.create((JBCefBrowserBase) browser);
        Disposer.register(getFixture().getTestRootDisposable(), diagnosticQuery);
        AtomicReference<String> pageState = new AtomicReference<>();
        diagnosticQuery.addHandler(value -> { pageState.set(value); return new JBCefJSQuery.Response("ok"); });
        AtomicReference<String> result = new AtomicReference<>();
        query.addHandler(value -> { result.set(value); return new JBCefJSQuery.Response("ok"); });
        ApplicationManager.getApplication().invokeAndWait(() -> {
            browser.getComponent().setSize(1600, 1000);
            browser.createImmediately();
        });
        long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(60);
        while (System.nanoTime() < deadline) {
            browser.getCefBrowser().executeJavaScript(diagnosticQuery.inject("JSON.stringify({text:document.body?.innerText,viewport:document.querySelector('.react-flow__viewport')?.getAttribute('style'),nodes:Array.from(document.querySelectorAll('.react-flow__node')).map(n=>({style:n.getAttribute('style'),text:n.innerText}))})"), "", 0);
            browser.getCefBrowser().executeJavaScript("""
                (() => {
                  if (!document.querySelector('.vc-class')) {
                    const start = Array.from(document.querySelectorAll('button')).find(b => b.textContent === '开始分析');
                    if (start) start.click();
                    return;
                  }
                  for (const name of ['展开 Service', '展开 Repository', '展开 create()']) {
                    const button = Array.from(document.querySelectorAll('button')).find(b => b.getAttribute('aria-label') === name);
                    if (button) { button.click(); return; }
                  }
                  if (!document.querySelector('.vc-call-name')) {
                    document.querySelector('.react-flow__controls-fitview')?.click();
                    return;
                  }
                  document.querySelector('.vc-call-name').click();
                """ + query.inject("JSON.stringify({nodes:document.querySelectorAll('.vc-class').length,calls:Array.from(document.querySelectorAll('.vc-call-name')).map(e=>e.textContent),leaf:!Array.from(document.querySelectorAll('button')).some(b=>b.getAttribute('aria-label')==='展开 save()')})") + "; })();", "", 0);
            ApplicationManager.getApplication().invokeAndWait(() -> {});
            if (result.get() != null) break;
            Thread.sleep(50);
        }
        assertNotNull(result.get(), "JCEF did not render source graph; URL=" + browser.getCefBrowser().getURL() + "; state=" + pageState.get());
        assertTrue(result.get().contains("repo.save()"), result.get());
        assertTrue(result.get().contains("\"leaf\":true"), result.get());
        AtomicReference<String> openedFile = new AtomicReference<>();
        for (int attempt = 0; attempt < 50 && openedFile.get() == null; attempt++) {
            ApplicationManager.getApplication().invokeAndWait(() -> {
                var editor = FileEditorManager.getInstance(getFixture().getProject()).getSelectedTextEditor();
                if (editor != null) {
                    var file = FileDocumentManager.getInstance().getFile(editor.getDocument());
                    if (file != null) openedFile.set(file.getName());
                }
            });
            if (openedFile.get() == null) Thread.sleep(100);
        }
        assertEquals("Service.java", openedFile.get(), "Clicking the call row must navigate through the real host bridge");
        java.nio.file.Files.writeString(java.nio.file.Path.of("build/verification/jcef-bridge.json"), result.get());
    }
}
