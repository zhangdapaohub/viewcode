# v0.1.5 基础调用过滤

2026-12-14。按源码阅读反馈收紧默认调用图内容。

- `new` 对象创建标记为对象创建并默认隐藏，避免 DTO、History 等构造语句占满方法调用列表。
- 标准无参 `getX()` / `isX()` 和单参 `setX(value)` 在目标未解析时也能按调用形状识别，解决外部依赖、生成代码和缺失源码导致的 getter/setter 噪声。
- 能解析到源码时，只隐藏直接返回字段的 getter 和直接把参数赋给字段的 setter；包含校验、转换或其他调用的业务方法保留。
- Lombok `@Data`、`@Getter`、`@Setter` 生成的无方法体访问器按字段关系过滤，支持 `@Accessors(chain = true)` 的 setter。
- 标记为 JPA `@Entity`、`@MappedSuperclass`、`@Embeddable`、文档实体，或只包含字段和访问器的纯数据类，从默认调用图和聚焦结果中移除。
- `log`、`logger`、`LOG` 等常见日志变量以及 SLF4J、Log4j、JUL、Commons Logging 类型的日志方法默认隐藏。
- 参数中的业务调用仍独立保留，例如 `new History(buildId())` 会隐藏构造调用，但保留 `buildId()`。

验证：GraphAnalyzer Java 集成测试、UI 图投影测试和 TypeScript 构建通过。

安装包：`build/distributions/viewcode-0.1.5.zip`。
