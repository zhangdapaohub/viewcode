# v0.1.1 大项目卡死修复

## 诊断

用户提供的 `threadDump-20261211-132836-1796966916719.txt` 显示：

- `AWT-EventQueue-0` 等待 `acquireWriteIntentPermit`。
- `ApplicationImpl pooled thread 3218` 位于 `GraphAnalyzer.analyzeUnderReadAction → PsiTreeUtil.findChildrenOfType → JavaFileElementType.parseContents`。
- 分析外层是 `ReadAction.compute`，覆盖整个项目的遍历与调用解析。

结论：后台任务长期持有读锁，阻塞 IDEA 界面需要的写意向锁；把分析放到后台线程并不能避免该阻塞。

## 修复

- 用 `ReadAction.nonBlocking` 按文件收集类/方法、按方法解析调用；写操作可取消并重试当前片段。每次读取返回独立结果，重试不重复追加。
- PSI 跨片段使用 SmartPsiElementPointer；源码版本改变时停止扫描，避免混合版本结果。
- 从 Java 顶层/内部类声明收集类，移除每个源码文件的全树类搜索；调用体只遍历一次并检查取消。
- 打开面板不再自动扫描，用户点击开始后才运行。任务可取消，展示进度，释放内容时取消任务；等待索引也可取消。
- JSON 序列化移到后台；默认显示一个入口。
- 对根入口、下游遍历、额外调用方分别限制节点数量；限制待布局连线，避免原来上限被旁路绕过。

## 回归验证

新增 Java 集成测试：

1. 构造持续运行的读片段，提交模拟编辑写操作，要求写操作 5 秒内完成，读片段随后重试。
2. 分析过程中取消，要求不继续进入方法扫描。
3. 240 个类、1,920 个方法/调用的源码样本，片段间执行 21 次模拟编辑写操作，两次扫描分别约 4.9 秒与 2.8 秒（单机样本，非用户项目性能承诺）。原始数据：`build/verification/large-scan.json`。
4. 分析片段间编辑源码，确认旧版本结果被拒绝。

前端新增 2,000 个入口与密集连接图测试，断言最多 120 个类和 240 条显示连线，并显示截断提示。浏览器测试确认初始不自动扫描、进度更新、取消、单入口默认选择及原有展开跳转行为。

验证命令：`gradlew.bat test buildPlugin verifyPluginStructure --offline`、`npm test`、`npm run test:e2e`。

现有调用解析、接口实现候选、真实 JCEF 桥接与源码跳转回归一并执行。完整用户项目尚未实测；当前保留有提示的分析/显示上限，不宣称无限规模支持。

安装包：`build/distributions/viewcode-0.1.1.zip`。通过 IDEA 的 Install Plugin from Disk 覆盖旧版本并重启；安装完成后打开 Viewcode，手动点击开始分析。

最终结果：9 项 Java/真实 JCEF 测试、6 项图投影测试、2 项浏览器测试通过，插件 ZIP 结构检查通过。ZIP 内 JAR 和前端 bundle 与本次构建输出一致。
