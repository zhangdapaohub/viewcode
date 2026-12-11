# v0.1.0 验收记录

日期：2026-12-11。环境：Windows、IntelliJ IDEA 2026.1.4（IU-261.26222.65）、默认 JBR 25；插件编译目标 Java 21。

| 要求 | 验证证据 | 结果 |
| --- | --- | --- |
| 从源码追踪接口入口到内部与底层调用 | Java PSI 集成测试读取真实 demo 源码；检测 POST /orders、GET /orders/{id}、Service 到 Repository.save 的目标签名 | 通过 |
| 接口到实现继续追踪 | Port.save → Adapter.save 实现候选测试；Lambda 延迟执行标签测试 | 通过 |
| 默认全部折叠、共享调用方不复制目标 | 图投影测试与 Playwright：初始无方法卡片、同一 Service 只有一份、Job 和 Controller 共同调用 | 通过 |
| 调用行连到目标方法 | 图投影断言 sourceHandle=call:save-row、targetHandle=method:save；浏览器实际动态锚点与连线存在且无丢失锚点警告 | 通过 |
| 展开共享调用方后继续显示其他调用 | Job 展开后显示其 Audit 调用的图投影测试 | 通过 |
| 叶方法不显示展开按钮 | Playwright 与真实 JCEF 均检查 Repository.save 无展开按钮 | 通过 |
| 插件内网页与 Java 双向桥接 | IDEA 平台测试启动真实 JCEF Chromium：加载打包 HTML → 自动分析 Java → 展开 create → 收到 repo.save → 点击调用行并打开 Service.java | 通过 |
| 离线网页资源 | BundledPageTest 检查脚本/样式内联；安装包内包含 web、LICENSE、第三方许可证 | 通过 |
| 安装包 | Gradle buildPlugin、verifyPluginStructure；ZIP 内 JAR 与 build/libs 产物完全一致，网页 bundle 与 ui/dist 完全一致 | 通过 |
| Git 管理 | 源码、锁文件、Wrapper、测试、中文说明均提交；构建目录与 node_modules 忽略；版本标签 v0.1.0 | 见 Git 标签 |

检查命令：

```powershell
.\gradlew.bat test buildPlugin verifyPluginStructure --offline
cd ui
npm test
npm run test:e2e
```

结果：5 项 Java/真实 JCEF 测试、4 项图投影测试、1 项浏览器端到端测试全部通过。离线构建是在首次依赖下载完成后执行；新环境首次构建仍需下载依赖。

安装包：`build/distributions/viewcode-0.1.0.zip`，SHA256：

```text
b7f6af4bfe5d267e48925684b8df7f91d248451fb259e7ba01b3120275d2f844
```

原始测试报告：`build/reports/tests/test/index.html`；真实 PSI 图、浏览器截图和 JCEF 回传结果：`build/verification/`。构建产物不提交到源码 Git。

独立 GUI 开发实例已验证插件入口与页面加载；最终版的独立 GUI 人工检查遇到 Windows 防火墙确认，需要用户自行处理。完整分析、展开、源码跳转通过上面的真实 JCEF 自动测试验证，不将人工检查记作通过。

第一版边界：Git 状态着色未包含；反射、运行时 Bean 选择、无源码远程服务实现不推断。静态分支标签不等于完整运行时控制流图。完整限制与安装方式见 README。
