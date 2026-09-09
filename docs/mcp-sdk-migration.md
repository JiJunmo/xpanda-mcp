# 第三步：官方 Java MCP SDK 迁移

本文记录第三步验收时的行为。第四步已增加统一结果、分页和两个生命周期工具；参数与输出的当前行为见 [工具契约](mcp-tool-contract.md)。

第五步在 SDK 已解析消息的会话边界补充取消令牌适配，已支持 stdio 取消通知、执行上限与状态快照。下文“忽略取消”描述的是第三步状态；当前实现与限制见 [执行与资源控制](mcp-resource-control.md)。

## 实现

锁定 `io.modelcontextprotocol.sdk:mcp:2.0.1`，使用官方异步服务器与 `StdioServerTransportProvider`。JSON 编解码、会话、初始化、版本协商、ping、工具发现与工具参数 Schema 校验均交给 SDK。生产代码不再依赖 Gson。

`McpMain` 负责进程组装；`McpServerFactory` 组装四组工具并注册处理函数。`ProjectTools`、`SourceTools`、`SearchTools`、`XrefTools` 将每个工具的 Schema 与处理函数放在同一处。工具名称与原必填参数保持不变，共 14 个。

`StdioLifecycle` 仅包装 SDK 的关闭回调，向主线程提供断开信号；不读取、解析或路由协议消息。stdin EOF 后主线程释放查询调度器及分析工作区。客户端应等候所需响应再关闭 stdin；EOF 表示断开，不保证仍在执行或排队的调用能收到响应。

工具处理函数在独立调度器执行，协议读取线程可继续处理 `ping` 和 `tools/list`。底层引擎依旧通过 `AnalysisService` 的串行执行器访问。队列上限、分析超时和实际取消保留到第五步。

## 协议与行为变化

| 请求/场景 | 行为 |
| --- | --- |
| 请求 `2024-11-05`、`2025-03-26`、`2025-06-18`、`2025-11-25` | 协商并返回对应版本 |
| 请求未知协议版本 | SDK 返回其最新支持版本 `2025-11-25`，客户端决定是否接受 |
| 初始化 | 客户端需在初始化响应后发送 `notifications/initialized`，然后调用工具 |
| `ping` | 返回空结果对象；耗时工具执行中仍可响应 |
| 未知协议方法 | SDK 返回 JSON-RPC `-32601` |
| 未知工具 | SDK 返回 JSON-RPC `-32602` |
| 必填工具参数缺失、类型错误、非法枚举、额外参数 | SDK 返回 `isError: true` 的工具结果，不进入分析服务 |
| 无项目、文件打不开、符号不存在 | 映射为 `isError: true` 的工具结果，后续合法调用仍可使用会话 |
| 非法 JSON、空白行或非消息数组 | SDK 2.0.1 stdio 记录 stderr 并关闭连接，不返回旧版的 `-32700` 后继续服务 |
| 普通通知、未知通知 | 不产生响应 |
| `notifications/cancelled` | 当前 SDK 单会话 stdio 没有注册取消处理器，会忽略并记录通知；本步骤没有实现核心计算取消 |

这次同步将工具描述改为当前实际能力：ABC/HAP/ZIP、一个活动 ABC、FakeCode 伪源码、指令反汇编、方法级引用及字符串启发式。`signature` 仍是保留参数，`comment` 仍沿用旧版指令搜索语义；第四步会统一这些过滤条件与输出契约。

## 打包与 Java 17

Fat JAR 合并所有依赖的 `META-INF/services/*`，按服务保留全部唯一提供者。SDK JSON mapper、Schema validator、SLF4J 与 GraalJS/Truffle 的服务描述文件都有检查。保留多版本 JAR 属性并排除独立模块描述符。Gson 仅用于独立协议测试，不打入服务 JAR。

本次检查发现根 Gradle 配置在子模块 Java 插件应用前配置了工具链，实际子模块 class 版本为 65（Java 21）。已改成在各项目应用 Java 插件后配置 Java 17，并修正分析索引中一处 Java 17 不接受的冗余模式匹配。测试同时断言测试 JVM 为 Java 17，MCP、analysis、core 的打包类版本为 61，避免仅凭配置文字判断兼容性。

## 验证方式

2026-09-09 验收：实际 Java 17 下 analysis 14 个测试、MCP 30 个测试全部通过，GUI/API 编译通过；MCP、analysis、core 的打包类版本均验证为 61。

```bash
./gradlew :analysis:test :mcp:test :gui:compileJava :api:compileJava --console=plain
```

- `McpJarIntegrationTest`：逐行 UTF-8 协议检查、14 个工具、版本协商、参数校验、错误恢复、异常输入断开、EOF、日志隔离和打包验证。
- `McpSdkClientTest`：官方 SDK 客户端启动独立 JAR，完成初始化、工具发现、中文 HAP/Manifest、搜索、源码、引用、失败恢复和关闭。
- `McpConcurrencyTest`：用可控阻塞工具证明等待查询时 `ping` 与工具发现仍有响应，同时检查通知与断开信号。
- `analysis` 测试继续验证工作区切换、实例隔离、查询结果及资源释放。

这里的版本矩阵只覆盖当前提供的工具和 stdio 会话，不表示实现了对应协议的所有可选能力。桌面 MCP 客户端实测仍属第六步。

## 上游依据

- [SDK v2.0.1 构建配置](https://github.com/modelcontextprotocol/java-sdk/blob/v2.0.1/pom.xml)
- [SDK stdio 实现及异常输入处理](https://github.com/modelcontextprotocol/java-sdk/blob/v2.0.1/mcp-core/src/main/java/io/modelcontextprotocol/server/transport/StdioServerTransportProvider.java)
- [SDK 单会话协议处理](https://github.com/modelcontextprotocol/java-sdk/blob/v2.0.1/mcp-core/src/main/java/io/modelcontextprotocol/spec/McpServerSession.java)
