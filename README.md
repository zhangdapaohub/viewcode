# Viewcode

免费、开源、本地运行的 Java 源码调用图 IDEA 插件。界面使用 React + React Flow 画布，IDEA 提供 Java 索引、类型解析和源码跳转；无需付费 Spring 插件、AI 服务或 API Key。

## 安装与使用

1. 在 IDEA 中打开 **Settings → Plugins → 齿轮 → Install Plugin from Disk…**，选择 `build/distributions/viewcode-0.1.2.zip`，按提示重启。
2. 打开一个 Java Maven/Gradle 项目，等待依赖导入与索引完成。
3. 打开 **View → Tool Windows → Viewcode**。打开面板只读取已导入的 IDEA 模块列表，不自动扫描。先在 **分析模块** 选择一个服务模块，再点击 **开始分析**；只有一个模块时自动选中。扫描只覆盖所选模块；过程中可点击 **取消分析**，修改源码后点击 **重新扫描**。
4. 分析完成后默认显示第一个入口的类方块和连线，可在顶部“显示入口”切换；该下拉框只筛选已分析的图，扫描范围由“分析模块”控制。分析前显示“分析后可选择入口”。所有层级默认折叠。点击类名前的箭头展示入口/路径方法，再点击方法箭头展示内部调用点。
5. 展开方法会同时打开它直接调用的目标类。`orderRepository.save()` 这一行连到 `OrderRepository.save(...)`，多个调用方共享同一个类与目标方法。
6. 没有进一步调用的源码方法不显示展开箭头。点击类名、方法名、调用行或连线跳转到对应源码；滚轮缩放、拖动画布，左下角按钮适应全图。
7. 切换“分析模块”会清空上一个模块的图，再点击开始分析。新增或调整 Maven/Gradle 模块后，可用旁边的刷新按钮更新模块列表。顶部也可切换入口类、深浅主题、全部收起。建议拉宽工具窗口，或在 IDEA 的工具窗口菜单中切换为独立窗口后放大。

兼容基线：IntelliJ IDEA 2026.1，Java 插件，IDEA 默认自带的 JetBrains Runtime（需要 JCEF）。当前安装包不支持 2025.x 及更早的 IDEA。

## 大项目扫描（v0.1.1）

扫描按文件和方法分段执行，IDEA 有写操作时会中断并重试当前读取片段，避免整次扫描长期持有读锁。进度会显示当前文件/方法，取消操作也会传播到索引等待和 PSI 遍历；关闭面板内容时会取消任务。大图默认选择一个入口，避免首次打开就布局所有服务。

分析过程中如果 Java 源码或项目结构发生变化，本次结果会作废并提示重新扫描，以免把不同版本的调用链拼到一起。结果 JSON 在后台线程序列化。v0.1.2 改为有上限的单模块扫描，不是增量索引或按入口懒加载；超出分析上限的服务链可能不完整。

v0.1.2 修复了 IDEA 返回无源码位置的方法（offset 为 -1）时，查询行号导致整个分析失败的问题。这类方法优先定位到其源码导航目标，没有可用目标时回退到所属类，并保护文档偏移范围。

模块范围以 IDEA 导入的 Module 为准，包括该模块的 Java 测试文件（测试方法不会自动作为入口）。多模块项目必须明确选择，不会默认扫描整个项目。其他模块即使在源码依赖中，也不会展开其方法体；已解析到其他模块源码的调用标注“模块外”。接口实现搜索同样受模块边界约束。一个业务服务拆成多个 IDEA 模块时，当前只支持一次选择一个模块，尚不支持把多个模块组合为服务范围。

## 第一版范围

- Spring MVC / JAX-RS HTTP 入口、定时/消息/事件处理方法、`main`；未发现入口时从 public 方法开始。
- 源码中的跨类调用、内部方法、重载签名、构造器、递归关系。接口抽象方法下展示项目源码实现候选，再继续追踪实现体；候选不代表运行时一定采用。
- 方法调用按源码结构排列，显示行号、if/else 条件、switch、循环、try/catch 上下文。Lambda 和方法引用标注延迟执行。
- 其他调用方以虚线加入当前流程，便于看出共享方法。类折叠后汇总类间关系；类内部连线只在展开后出现。
- 运行时不启动项目、不上传代码；网页资源均打包在插件内。

这是一张静态源码调用图，不是运行时追踪器。库方法、反射、动态代理、缺失依赖、没有源码的远程服务实现，会保留为“外部 / 未解析”调用行；Feign 只能显示本地声明，不能凭空还原另一个仓库的服务实现。接口多实现全部列为候选，暂不推断 Spring Profile、Qualifier 或实际 Bean 选择。分支标签不等同于完整控制流图；跨文件初始化器、匿名类方法体暂不沿调用点展开。

单次模块分析上限为 3,000 个类、30,000 个方法、100,000 个调用/实现候选；每个方法最多 2,000 个调用，超过 2 MB 的单个源码文件跳过并提示。画布上限为 120 个类、1,200 个可达方法、240 条显示连线（最多处理 800 个调用关系），超限会提示。大服务应切换到单个入口查看。Git 已推送/未推送/未提交着色属于后续版本，第一版不包含该功能。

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

产物：`build/distributions/viewcode-0.1.2.zip`。`gradlew runIde --args="/path/to/java/project"` 可启动隔离的插件开发实例。Unix 先执行 `chmod +x gradlew`；IDE 路径也可通过完整引用参数 `'-Pintellij.localPath=...'` 指定。

端到端测试默认使用 Windows 已安装 Edge；其他平台可设置 `VIEWCODE_TEST_BROWSER` 为 Chromium 系浏览器可执行文件路径。先运行 Java 测试生成真实 PSI 示例图，再运行 UI 测试；截图与图数据位于 `build/verification/`。

## 项目结构

- `plugin/`：Java PSI 分析器、JCEF 与源码跳转桥接。
- `ui/`：React 画布、折叠图投影、Dagre 自动布局与交互测试。
- `examples/demo/`：可索引的示例服务代码。
- `gradle/`：固定版本与校验值的 Gradle Wrapper。

核心图模型是 **类 → 方法 → 调用点**，每个调用点保留目标方法 ID、所属类 ID、源文件与行号。显示层只改变连线锚点，不复制底层共享方法。分析结果不依赖 AI。

## 许可证

本项目采用 MIT，详见 `LICENSE`。第三方依赖及许可证见 `THIRD_PARTY_NOTICES.md`。
