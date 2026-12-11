package dev.viewcode.intellij.ui;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.module.ModuleManager;
import com.intellij.openapi.roots.ModuleRootManager;
import com.intellij.openapi.fileEditor.OpenFileDescriptor;
import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.progress.ProcessCanceledException;
import com.intellij.openapi.progress.Task;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.wm.ToolWindow;
import com.intellij.openapi.wm.ToolWindowFactory;
import com.intellij.openapi.util.Disposer;
import com.intellij.ui.content.Content;
import com.intellij.ui.content.ContentFactory;
import com.intellij.ui.jcef.JBCefBrowser;
import com.intellij.ui.jcef.JBCefApp;
import com.intellij.ui.jcef.JBCefBrowserBase;
import com.intellij.psi.search.FilenameIndex;
import com.intellij.psi.search.GlobalSearchScope;
import com.intellij.ui.jcef.JBCefJSQuery;
import com.intellij.util.ui.JBUI;
import dev.viewcode.intellij.graph.GraphAnalyzer;
import dev.viewcode.intellij.graph.ProjectGraph;
import org.cef.browser.CefBrowser;
import org.cef.browser.CefFrame;
import org.cef.handler.CefLoadHandlerAdapter;
import org.jetbrains.annotations.NotNull;

import java.io.IOException;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

public final class ViewcodeToolWindowFactory implements ToolWindowFactory {
    private static final Logger LOG = Logger.getInstance(ViewcodeToolWindowFactory.class);
    private static final Gson GSON = new Gson();
    private final Supplier<JBCefBrowser> browserFactory;

    public ViewcodeToolWindowFactory() {
        this(() -> JBCefBrowser.createBuilder().setCreateImmediately(false).build());
    }

    ViewcodeToolWindowFactory(Supplier<JBCefBrowser> browserFactory) {
        this.browserFactory = browserFactory;
    }

    @Override
    public void createToolWindowContent(@NotNull Project project, @NotNull ToolWindow toolWindow) {
        if (!JBCefApp.isSupported()) {
            var label = new javax.swing.JLabel("Viewcode 需要 IDEA 自带的 JetBrains Runtime（包含 JCEF）。请恢复默认 IDE Runtime 后重试。");
            label.setBorder(JBUI.Borders.empty(20));
            toolWindow.getContentManager().addContent(ContentFactory.getInstance().createContent(label, "", false));
            return;
        }
        JBCefBrowser browser = browserFactory.get();
        Content content = ContentFactory.getInstance().createContent(browser.getComponent(), "", false);
        browser.getComponent().setBorder(JBUI.Borders.empty());

        JBCefJSQuery query = JBCefJSQuery.create((JBCefBrowserBase) browser);
        AtomicBoolean disposed = new AtomicBoolean(false);
        AtomicBoolean analyzing = new AtomicBoolean(false);
        AtomicBoolean cancelRequested = new AtomicBoolean(false);
        AtomicReference<ProgressIndicator> currentTask = new AtomicReference<>();
        content.setDisposer(() -> {
            disposed.set(true);
            cancelRequested.set(true);
            ProgressIndicator running = currentTask.get();
            if (running != null) running.cancel();
            Disposer.dispose(query);
            Disposer.dispose(browser);
        });

        query.addHandler(rawMessage -> {
            try {
                JsonObject message = JsonParser.parseString(rawMessage).getAsJsonObject();
                String type = message.has("type") ? message.get("type").getAsString() : "";
                ApplicationManager.getApplication().invokeLater(() -> {
                    if (disposed.get() || project.isDisposed()) return;
                    switch (type) {
                        case "ready" -> {
                            Map<String, Object> init = new HashMap<>();
                            init.put("type", "init");
                            init.put("projectName", project.getName());
                            init.put("projectPath", project.getBasePath());
                            init.put("modules", modules(project));
                            post(browser, init);
                        }
                        case "refreshModules" -> post(browser, Map.of("type", "modules", "modules", modules(project)));
                        case "analyze" -> {
                            String moduleName = message.has("moduleName") && !message.get("moduleName").isJsonNull()
                                    ? message.get("moduleName").getAsString() : "";
                            if (moduleName.isBlank()) post(browser, Map.of("type", "error", "message", "请先选择需要分析的服务模块。"));
                            else analyze(project, browser, disposed, analyzing, cancelRequested, currentTask, moduleName);
                        }
                        case "cancel" -> {
                            cancelRequested.set(true);
                            ProgressIndicator running = currentTask.get();
                            if (running != null) running.cancel();
                        }
                        case "openSource" -> openSource(project, message);
                        default -> LOG.debug("Unknown Viewcode UI message: " + type);
                    }
                });
                return new JBCefJSQuery.Response("ok");
            } catch (RuntimeException exception) {
                LOG.warn("Invalid message from Viewcode UI", exception);
                return new JBCefJSQuery.Response("invalid message", 1, "invalid message");
            }
        });

        String bridgeCall = query.inject("JSON.stringify(message)");
        String installBridge = "window.viewcodeSendToHost = function(message) { " + bridgeCall + "; };"
                + "window.viewcodeHostReady = true; window.dispatchEvent(new Event('viewcode-host-ready'));";
        browser.getJBCefClient().addLoadHandler(new CefLoadHandlerAdapter() {
            @Override
            public void onLoadEnd(CefBrowser cefBrowser, CefFrame frame, int httpStatusCode) {
                if (frame.isMain()) cefBrowser.executeJavaScript(installBridge, cefBrowser.getURL(), 0);
            }
        }, browser.getCefBrowser());

        // Register the query and load callbacks before Swing can realize Chromium.
        toolWindow.getContentManager().addContent(content);
        try {
            browser.loadHTML(bundledPage());
        } catch (IOException exception) {
            LOG.warn("Unable to load Viewcode web assets", exception);
            browser.loadHTML("<html><body style='background:#11141c;color:#eee;font:16px sans-serif;padding:32px'>Viewcode 网页资源加载失败，请重新安装插件并查看 IDEA 日志。</body></html>");
        }
    }

    private java.util.List<Map<String, Object>> modules(Project project) {
        // Read only the imported module model here: no PSI scan or index wait.
        return ReadAction.compute(() -> java.util.Arrays.stream(ModuleManager.getInstance(project).getModules())
                .filter(module -> !module.isDisposed())
                .sorted(java.util.Comparator.comparing(com.intellij.openapi.module.Module::getName))
                .map(module -> Map.<String, Object>of("name", module.getName(),
                        "sourceRoots", ModuleRootManager.getInstance(module).getSourceRoots().length))
                .toList());
    }

    private void analyze(Project project, JBCefBrowser browser, AtomicBoolean disposed, AtomicBoolean analyzing,
                         AtomicBoolean cancelRequested, AtomicReference<ProgressIndicator> currentTask, String moduleName) {
        if (!analyzing.compareAndSet(false, true)) return;
        cancelRequested.set(false);
        new Task.Backgroundable(project, "Analyzing Java source call graph", true) {
            @Override
            public void run(@NotNull ProgressIndicator indicator) {
                currentTask.set(indicator);
                if (cancelRequested.get() || disposed.get()) indicator.cancel();
                long[] lastUpdate = {0};
                try {
                    indicator.checkCanceled();
                    ProjectGraph graph = new GraphAnalyzer(project, message -> {
                        indicator.checkCanceled();
                        indicator.setText2(message);
                        long now = System.nanoTime();
                        if (now - lastUpdate[0] >= 250_000_000L) {
                            lastUpdate[0] = now;
                            post(browser, Map.of("type", "progress", "message", message));
                        }
                    }).analyze(indicator, moduleName);
                    indicator.checkCanceled();
                    if (!disposed.get() && !project.isDisposed()) post(browser, Map.of("type", "analysis", "graph", graph));
                } catch (ProcessCanceledException cancelled) {
                    throw cancelled;
                } catch (Exception exception) {
                    LOG.warn("Java call graph analysis failed", exception);
                    if (!disposed.get() && !project.isDisposed()) post(browser, Map.of("type", "error", "message", friendlyMessage(exception)));
                } finally {
                    currentTask.compareAndSet(indicator, null);
                }
            }

            @Override
            public void onCancel() {
                if (!disposed.get() && !project.isDisposed()) post(browser, Map.of("type", "cancelled"));
            }

            @Override
            public void onFinished() {
                analyzing.set(false);
            }
        }.queue();
    }

    private void openSource(Project project, JsonObject message) {
        if (!message.has("file") || !message.has("line")) return;
        String path = message.get("file").getAsString();
        int line = Math.max(1, message.get("line").getAsInt());
        VirtualFile file = ReadAction.compute(() -> {
            VirtualFile local = LocalFileSystem.getInstance().findFileByPath(path);
            if (local != null) return local;
            // Indexed projects can also use non-local VFS roots (including
            // IntelliJ's source fixtures). Keep the exact path, never guess by name.
            String name = path.substring(Math.max(path.lastIndexOf('/'), path.lastIndexOf('\\')) + 1);
            return FilenameIndex.getVirtualFilesByName(name, GlobalSearchScope.projectScope(project)).stream()
                    .filter(candidate -> candidate.getPath().equals(path)).findFirst().orElse(null);
        });
        if (file != null && file.isValid()) new OpenFileDescriptor(project, file, line - 1, 0).navigate(true);
    }

    private void post(JBCefBrowser browser, Object payload) {
        // Large graph JSON is serialized on the analysis thread, never on EDT.
        String encodedJson = GSON.toJson(GSON.toJson(payload));
        ApplicationManager.getApplication().invokeLater(() -> {
            if (browser.isDisposed()) return;
            browser.getCefBrowser().executeJavaScript(
                    "window.viewcodeReceive && window.viewcodeReceive(JSON.parse(" + encodedJson + "));",
                    browser.getCefBrowser().getURL(), 0);
        });
    }

    private String bundledPage() throws IOException {
        String html = readResource("web/index.html");
        String script = readResource("web/assets/viewcode.js").replace("</script", "<\\/script");
        String css = readResource("web/assets/index.css");
        // Inline bundled resources so Chromium never has to load ES modules
        // across file:// origins. Nothing is fetched from a server.
        return html.replaceAll("<script[^>]*src=\"[^\"]*viewcode\\.js\"[^>]*></script>",
                        java.util.regex.Matcher.quoteReplacement("<script type=\"module\">" + script + "</script>"))
                .replaceAll("<link[^>]*href=\"[^\"]*index\\.css\"[^>]*>",
                        java.util.regex.Matcher.quoteReplacement("<style>" + css + "</style>"));
    }

    private String readResource(String name) throws IOException {
        try (var stream = getClass().getClassLoader().getResourceAsStream(name)) {
            if (stream == null) throw new IOException("Missing bundled resource: " + name);
            return new String(stream.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        }
    }

    private String friendlyMessage(Throwable throwable) {
        String message = throwable.getMessage();
        if (message == null || message.isBlank()) return "解析源码时出现错误，可查看 IDEA 日志了解详情。";
        return message.length() > 320 ? message.substring(0, 320) + "…" : message;
    }
}
