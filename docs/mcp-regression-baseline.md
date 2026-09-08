# MCP 第一步回归基线

此基线覆盖现有 MCP 的实际行为，为后续服务抽取和 SDK 迁移提供依据。它不表示当前引擎能够完整处理所有鸿蒙应用。

## 验收记录

2026-09-08：在 Java 17 工具链下完成独立 JAR 验证。第一轮 15 个用例中有 7 个失败，复现了日志污染、默认编码导致的中文内容损坏，以及解析错误响应缺失 ID。

完成诊断输出和协议编码修复后，补充了持久连接响应刷新与连续 128 次诊断查询。最终 16 个测试通过，0 个失败、0 个跳过。执行命令为 `./gradlew :mcp:test --offline --no-daemon --console=plain`；测试报告位于 `mcp/build/reports/tests/test/index.html`。

## 运行方式

```bash
./gradlew :mcp:test --console=plain
```

测试任务自动构建 `mcp/build/libs/xpanda-mcp.jar`，使用 Gradle 配置的 Java 工具链启动该 JAR。测试通过标准输入发送请求，分别读取标准输出和标准错误，关闭 stdin 后要求进程在限定时间内退出。

测试子进程强制使用 US-ASCII 默认文件编码，检验 MCP 是否显式使用 UTF-8。标准输出中的非 JSON 内容、空行、缺失响应 ID、重复响应和多余响应会导致测试失败。

样例来自 `core/src/test/resources/md5.abc`，通过测试资源任务复用。所有输入副本、归档及项目缓存均在 JUnit 临时目录中生成，不依赖私人应用路径。

## 现有工具契约

名称及必填参数同时记录在 `mcp/src/test/resources/tool-contract.json`，测试将其与实际 `tools/list` 返回值比较。测试不冻结完整输出文本或 HashMap 遍历顺序。

| 工具 | 必填参数 | 当前实际行为 |
| --- | --- | --- |
| `open_archive` | `path` | 读取 ABC，或 HAP/ZIP 中的第一个 ABC；切换当前项目 |
| `get_project_tree` | 无 | 返回排序后的类名列表 |
| `get_manifest_info` | 无 | 返回 `module.json` 原文；没有 Manifest 时明确说明 |
| `get_class_source` | `className` | 返回类包装下的 FakeCode 反汇编文本 |
| `get_method_source` | `className`, `methodName` | 返回指定方法的 FakeCode 文本 |
| `get_bytecode` | `className`, `methodName` | 返回指定方法的指令文本 |
| `search_classes` | `keyword` | 类名子串匹配，补充字符串使用匹配，最多 100 条 |
| `get_class_info` | `className` | 返回方法名及底层记录的参数数量 |
| `get_xrefs_to_class` | `className` | 方法/类型引用及类名字符串启发式结果 |
| `get_xrefs_to_method` | `className`, `methodName` | 方法 ID 引用及字符串启发式结果 |
| `get_xrefs_to_field` | `className`, `fieldName` | 字段 ID 引用 |
| `get_inheritance_hierarchy` | `className` | 已解析的父子关系及字符串候选 |
| `search_text` | `query` | 字符串引用或指令/模块文本匹配，最多 150 条 |
| `search_symbol` | `namePattern` | 类、方法、字段名称的正则匹配，最多 150 条 |

## 样例期望

`md5.abc` 包含 `L_GLOBAL;` 与 `L_ESSlotNumberAnnotation;`。

- `^ff$` 方法符号搜索应找到 `L_GLOBAL;->ff`。
- 方法 `ff` 的字节码包含 `callrange` 与 `return`。
- 类 `L_GLOBAL;` 的直接引用来源集合为 `L_GLOBAL;->func_main_0` 和 `L_GLOBAL;->#16705585257253883735#`。
- 方法 `ff` 的引用来源为 `L_GLOBAL;->#16705585257253883735#`。这是方法引用，不将其断言为实际调用。
- 字符串 `md5 of admin is ` 的使用来源为 `L_GLOBAL;->#16705585257253883735#`。
- 此样例没有用于正向验证的字段引用或继承关系；相关工具测试仅验证明确的空结果。

测试还会生成一个诊断样例：保留 ABC 元数据，把 `ff` 的指令区替换为已知但未实现专用处理的 `ldsymbol`，以 `returnundefined` 结束并重新计算校验和。该样例用于确保核心解码器警告写入 stderr，而不会破坏协议输出。

## 回归场景

- 初始化、整数与中文字符串请求 ID、14 个工具的注册与必填参数。
- 全部 14 个工具的样例调用、查询结果与引用来源检查。
- HAP/ZIP 动态生成，中文路径、中文和 emoji Manifest、转义换行。
- 无项目时的 13 个查询工具失败响应。
- 缺失文件、无效 ABC、没有 ABC 的归档、损坏 ZIP，以及加载失败后继续查询原项目。
- 原始 ABC 或归档没有 Manifest 时的明确提示。
- 类、方法不存在时的工具失败；搜索及引用无匹配时的成功空结果。
- 非法 JSON、未知协议方法、错误工具调用、缺失参数，以及错误后的正常请求。
- 引用索引诊断与核心解码器警告的 stdout/stderr 隔离；连续 128 次诊断查询用于检验大量日志下的管道读取。
- stdin 保持打开时，初始化响应必须及时发出，不能依赖 EOF 刷新缓冲。
- 空输入、空白行、初始化通知、未知通知和 EOF 退出。

## 留待后续步骤修正的行为

下列问题不作为本轮期望功能写入成功断言；修正时同步更新对应契约和测试。

- `signature` 尚未参与方法定位，`searchIn=comment` 实际走指令搜索路径。
- 固定返回协议版本，尚未使用 SDK 完成版本协商、ping 与更全面的请求校验。
- 缺失参数的错误分类和诊断质量在 SDK/契约阶段统一；本轮已为非法 JSON 响应补齐 `id: null`。
- 未知工具目前返回工具执行错误；SDK 迁移时按协议处理。
- `search_symbol` 的非法正则目前返回成功文本；非法过滤值没有严格校验。
- 查询存在固定截断，尚无分页、结构化结果或完整覆盖情况报告。
- 归档加载仍会在输入旁生成项目目录；本测试只允许在测试临时目录发生这一行为。
- 当前支持的归档行为为 HAP/ZIP 中的单个 ABC，尚不支持文档声称的 HSP/APP 全量分析。

本轮变更范围是回归测试、诊断输出路由和协议 UTF-8 编码；反编译算法及工具业务语义保持原样。
