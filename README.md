# Viewcode

免费、开源、本地运行的 Java 源码调用图 IDEA 插件。界面使用 React + React Flow 画布，IDEA 提供 Java 索引、类型解析和源码跳转；无需付费 Spring 插件、AI 服务或 API Key。

## 安装与使用

1. 在 IDEA 中打开 **Settings → Plugins → 齿轮 → Install Plugin from Disk…**，选择 `build/distributions/viewcode-0.1.0.zip`，按提示重启。
2. 打开一个 Java Maven/Gradle 项目，等待依赖导入与索引完成。
3. 打开 **View → Tool Windows → Viewcode**。首次打开自动扫描；修改源码后点击 **重新扫描**。
4. 初始只有类方块和类间连线，所有层级默认折叠。点击类名前的箭头展示入口/路径方法，再点击方法箭头展示内部调用点。
5. 展开方法会同时打开它直接调用的目标类。`orderRepository.save()` 这一行连到 `OrderRepository.save(...)`，多个调用方共享同一个类与目标方法。
6. 没有进一步调用的源码方法不显示展开箭头。点击类名、方法名、调用行或连线跳转到对应源码；滚轮缩放、拖动画布，左下角按钮适应全图。
7. 顶部可切换入口类、深浅主题、全部收起。建议拉宽工具窗口，或在 IDEA 的工具窗口菜单中切换为独立窗口后放大。

兼容基线：IntelliJ IDEA 2026.1，Java 插件，IDEA 默认自带的 JetBrains Runtime（需要 JCEF）。当前安装包不支持 2025.x 及更早的 IDEA。

## 第一版范围

- Spring MVC / JAX-RS HTTP 入口、定时/消息/事件处理方法、`main`；未发现入口时从 public 方法开始。
- 源码中的跨类调用、内部方法、重载签名、构造器、递归关系。接口抽象方法下展示项目源码实现候选，再继续追踪实现体；候选不代表运行时一定采用。
- 方法调用按源码结构排列，显示行号、if/else 条件、switch、循环、try/catch 上下文。Lambda 和方法引用标注延迟执行。
- 其他调用方以虚线加入当前流程，便于看出共享方法。类折叠后汇总类间关系；类内部连线只在展开后出现。
- 运行时不启动项目、不上传代码；网页资源均打包在插件内。

这是一张静态源码调用图，不是运行时追踪器。库方法、反射、动态代理、缺失依赖、没有源码的远程服务实现，会保留为“外部 / 未解析”调用行；Feign 只能显示本地声明，不能凭空还原另一个仓库的服务实现。接口多实现全部列为候选，暂不推断 Spring Profile、Qualifier 或实际 Bean 选择。分支标签不等同于完整控制流图；跨文件初始化器、匿名类方法体暂不沿调用点展开。

单次分析上限为 3,000 个类、30,000 个方法、100,000 个调用/实现候选；画布遍历上限约 420 个类、5,000 个可达方法，超限会提示。大项目应切换到单个入口查看。Git 已推送/未推送/未提交着色属于后续版本，第一版不包含该功能。

## 示例

`examples/demo/src/main/java` 包含一个不依赖网络服务的订单示例：

`OrderController → OrderService → InventoryClient / OrderRepository`

`OrderBatchJob` 同样调用 `OrderService.createOrder()`。Spring 注解只是用于演示入口识别的本地最小声明，不是 Spring 运行时。将仓库根目录作为 Gradle 项目打开即可索引示例。

## 构建与验证

需要 JDK 21、Node.js 20.19+ 或 22.12+、本机 IDEA 2026.1。首次构建下载 Gradle/npm/测试依赖；日常使用插件不需要 Node 或 Gradle。

```powershell
$env:JAVA_HOME = 'C:/path/to/jdk-21'
$env:VIEWCODE_IDEA_HOME = 'C:/path/to/IntelliJ IDEA 2026.1'
.\gradlew.bat test buildPlugin verifyPluginStructure
cd ui
npm test
npm run test:e2e
```

产物：`build/distributions/viewcode-0.1.0.zip`。`gradlew runIde --args="/path/to/java/project"` 可启动隔离的插件开发实例。Unix 先执行 `chmod +x gradlew`；IDE 路径也可通过完整引用参数 `'-Pintellij.localPath=...'` 指定。

端到端测试默认使用 Windows 已安装 Edge；其他平台可设置 `VIEWCODE_TEST_BROWSER` 为 Chromium 系浏览器可执行文件路径。先运行 Java 测试生成真实 PSI 示例图，再运行 UI 测试；截图与图数据位于 `build/verification/`。

## 项目结构

- `plugin/`：Java PSI 分析器、JCEF 与源码跳转桥接。
- `ui/`：React 画布、折叠图投影、Dagre 自动布局与交互测试。
- `examples/demo/`：可索引的示例服务代码。
- `gradle/`：固定版本与校验值的 Gradle Wrapper。

核心图模型是 **类 → 方法 → 调用点**，每个调用点保留目标方法 ID、所属类 ID、源文件与行号。显示层只改变连线锚点，不复制底层共享方法。分析结果不依赖 AI。

## 许可证

本项目采用 MIT，详见 `LICENSE`。第三方依赖及许可证见 `THIRD_PARTY_NOTICES.md`。
