# MCP 重构实施方案

状态：第一至六步已完成（2026-09-09）。验收与行为变化见 [MCP 回归基线](mcp-regression-baseline.md)、[SDK 迁移记录](mcp-sdk-migration.md)、[工具契约](mcp-tool-contract.md) 和 [执行与资源控制](mcp-resource-control.md)。

基线：本项目 `faff842e08574cad92f378907b5f7d4aeaa367ef`；上游 xpanda `70a8bcc5b6717bf72098e88cf899e54baa66a946`。

## 目标与本轮范围

交付一个可稳定连接、结果可追溯、支持完整翻页、模块职责清晰的本地 stdio MCP 服务。

- 保留 Java 17、Gradle 多模块构建和 `java -jar xpanda-mcp.jar` 启动方式。
- 保留现有 14 个工具名称与已有必填参数；修正工具描述与错误行为，新增可选参数。
- 增加 `analysis` 模块，集中项目管理、查询、索引和结果模型。
- MCP 使用官方 Java SDK，负责协议、工具注册、参数映射和输出呈现。
- 本轮继续使用现有引擎能力。核心允许为日志路由、诊断传递增加必要的小接口；反编译算法改造另行安排。
- 本轮运行模型为每个 MCP 进程一个活动项目、一次加载一个 ABC；GUI/API 迁移到公共服务、同时打开多个项目、跨 ABC 分析与 HTTP MCP 服务另行安排。

完成标准：正常结果、空结果、部分失败和整体失败均有明确区分；任何已返回的截断提示都提供继续读取方式；MCP 模块不依赖 GUI，也不直接遍历核心引擎对象。

## 目标结构

```text
mcp -> analysis -> core
gui -> core              # 本轮保留原入口
api -> core              # 本轮保留原入口
asm -> core
opcode_gen               # 构建辅助工具
```

建议包结构如下。按实际职责建立具体类，暂不为每个实现增加接口。

```text
analysis/src/main/java/jmp0/abc/analysis/
  AnalysisService.java              # 对外门面：返回 DTO，不暴露 PandaFile/CFG
  workspace/
    WorkspaceManager.java           # 实例管理、原子切换、关闭
    AnalysisProject.java            # 项目 ID、文件摘要、所选 ABC、缓存
    ArchiveLoader.java              # ABC/HAP/ZIP 输入与 Manifest 读取
  query/
    SymbolService.java
    SourceService.java
    SearchService.java
    XrefService.java
  index/
    SymbolIndex.java
    XrefIndex.java
  execution/
    AnalysisExecutor.java           # 串行执行与有界队列
    CancellationToken.java
  model/                            # 请求、结果、定位信息、诊断

mcp/src/main/java/jmp0/abc/mcp/
  McpMain.java                      # 配置、组装依赖、启动与退出
  McpServerFactory.java
  tools/
    ProjectTools.java
    SourceTools.java
    SearchTools.java
    XrefTools.java
  mapping/
    ToolResultMapper.java
    ToolErrorMapper.java
  config/
    McpConfig.java
```

公共服务层不得依赖 MCP SDK、Gson 协议对象或 Swing。引用分析返回事实记录；“如何写成适合模型阅读的文本”属于 MCP 层。

## 第一步：建立回归基线，修复输出通道（已完成）

已交付：16 个 JAR 级回归用例、14 个工具的契约清单、stdout/stderr 隔离、显式 UTF-8 编码及解析错误响应的 `id: null`。首次运行复现 7 个失败；修复后最终 16 个用例全部通过。验证命令为 `./gradlew :mcp:test --offline --no-daemon --console=plain`。

改动：

1. 添加通过 stdin/stdout 启动 JAR 的集成测试夹具，覆盖握手、工具发现、工具调用、错误请求和 EOF 退出。
2. 使用仓库现有 `md5.abc`，测试时在临时目录构造 HAP/ZIP、缺失 ABC 的归档和错误输入。为搜索、引用建立少量可人工核对的期望结果。
3. 记录 14 个工具的名称、必填参数与实际行为；行为测试验证语义字段，不冻结完整展示文本和随机遍历顺序。
4. 将 `GlobalXrefManager` 以及 MCP 可触达的核心日志输出统一路由到 stderr。协议输出流专用，禁止按请求临时切换全局 `System.out`。
5. 明确 UTF-8 编解码。日志内容与日志量不得影响 stdout。

验收：

- 加载样例、构建引用索引、查询源码后，stdout 每行均为合法 MCP 消息。
- 成功、无结果、工具失败和协议错误分别有测试；已知缺陷先记录，再随对应阶段修正。
- 新测试不依赖本机私有 HAP 路径。
- 当前功能仍可通过现有 14 个工具调用。

建议提交：`test(mcp): establish protocol and analysis regression baseline`，日志修复可单独提交。

## 第二步：抽取 analysis，消除 GUI 耦合（已完成）

完成记录：新增 `analysis` Gradle 模块和分析模型、项目工作区、引用索引、搜索/源码服务。MCP 已切换为 `mcp -> analysis -> core`，移除了 MCP 对 GUI 的编译和运行时依赖。服务层 14 个测试覆盖项目快照、加载失败保留旧项目、归档内存读取、实例隔离、串行执行、关闭清理和 DTO 不可变性；MCP JAR 17 个测试确认 Fat JAR 不包含 GUI 类及测试夹具。GUI 与 API 编译均已通过。

改动：

1. 注册 `analysis` Gradle 模块；`mcp` 改为只依赖 `analysis` 与协议库。
2. 抽取项目加载能力，MCP 不再使用 GUI 的 `PandaProjectInfo`，加载操作不再在输入文件旁创建 GUI 缓存目录。
3. 用实例化的 `WorkspaceManager` 替代静态单例；新文件解析成功后再切换活动项目，失败时保留旧项目。
4. 将类/方法定位、项目目录查询、Manifest、搜索和引用分析从 `McpMain` 迁入服务层。现有 JSON-RPC 入口暂作为调用适配器。
5. `GlobalXrefManager` 拆出结构化引用记录与输出格式化；第一轮迁移保持既有分析算法。
6. 所有服务方法返回 Java DTO。对象至少区分项目、符号、源码、列表结果和诊断。
7. 建立最小的串行执行入口，将项目切换与引擎访问放到同一执行顺序中，为第三步协议层接收并发请求提供隔离。队列预算、超时和取消在第五步完善。

验收：

- `mcp` 源码中没有 `jmp0.abc.gui`、Swing 或对核心模型的直接访问。
- `analysis` 没有 MCP SDK、协议 JSON 和 GUI 依赖。
- SDK/GUI 都不存在时，仍可用服务层测试完成打开、定位、搜索和引用查询。
- 切换项目失败后旧项目仍可查询；关闭会清理索引、缓存和本次服务拥有的临时文件。
- 原 GUI/API 仍可编译。

当前实现说明：查询结果 DTO 暂保留现有名称和方法级引用粒度；分页、稳定实体 ID、统一错误映射和并发队列上限留到第四、第五步。服务入口已串行化，但暂未提供超时和取消。

建议提交：`refactor(analysis): extract workspace and query services`。

## 第三步：使用官方 Java SDK 承担协议（已完成）

完成记录：锁定 SDK `2.0.1`，删除手写协议循环，按四组工具注册 Schema 与处理函数。通过官方客户端与独立逐行协议测试验证 14 个工具、四个协议版本、ping、输入校验、并发接收及退出。MCP 30 个测试、analysis 14 个测试全部通过，GUI/API 编译通过。修正根 Gradle 工具链的生效时机后，使用实际 Java 17 重新编译并测试。

与原计划的行为差异：直接采用 SDK stdio 的非法消息断开行为，不再返回解析错误后继续读入；当前 SDK 单会话 stdio 忽略取消通知，核心任务取消仍留到第五步。相关限制及测试边界已记录在 [SDK 迁移记录](mcp-sdk-migration.md)。

改动：

1. 首选官方 Java SDK `2.0.1` 的 stdio transport；通过 Java 17 编译与 Fat JAR 启动测试后锁定依赖。该版本上游构建目标为 Java 17。
2. 删除手写读取循环、固定协议版本和重复的 JSON-RPC 响应组装。按 SDK 支持范围协商版本；记录实际支持的协议矩阵。
3. 将工具定义与处理函数集中在四个 Tools 类中，启动时统一注册，避免 Schema 和 switch 分支各维护一份。
4. 建立输入校验及统一错误映射。消息格式错误、未知协议方法等属于协议错误；文件打不开、符号不存在等通过工具结果的 `isError` 表达。
5. 处理初始化、通知、ping、断开和服务退出；由协议层接收取消请求，后续执行层负责实际停止工作。
6. 检查 SDK、日志及 GraalJS 的资源发现与 Fat JAR 打包兼容性；合并需要的服务描述文件，避免简单去重丢失 provider。

验收：

- 使用官方 SDK 客户端完成端到端调用，并用独立逐行 JSON 测试检查输出通道。
- 正确处理整数/字符串请求 ID、缺失参数、未知工具、非法 JSON 和无需应答的通知。
- 已存在的工具名和必填参数继续可用。
- 并发协议请求可以正常接收；耗时工作交给执行层，不阻塞协议读取线程。
- Java 17 下的独立 JAR 可以正常启动和完成查询。

建议提交：`refactor(mcp): adopt official SDK and tool registry`。

## 第四步：统一工具契约、分页与诊断（已完成）

完成记录：16 个工具统一结构化结果与输出 Schema，旧协议保留相同 JSON 文本。已实现列表/源码分页、项目和查询绑定游标、稳定符号 ID、名称歧义候选、指令位置引用、覆盖统计与部分失败、多 ABC 选择和项目状态/关闭。analysis 21 个测试、MCP 31 个测试通过，GUI/API 编译通过。协议、参数和边界见 [工具契约](mcp-tool-contract.md)。

分页当前先生成完整结果再切页，不减少核心分析计算量；源码翻页可能重复分析。通用分页用 451 条数据验证，实际查询使用仓库样例验证完整翻页。执行预算、缓存和响应字节上限仍属于第五步。

改动：

1. 按 DTO 提供 `outputSchema` 与 `structuredContent`，同时在文本内容块中提供相同结果的 JSON 序列化，以兼容只读取文本的客户端。旧协议按实际协商能力输出。
2. 列表类工具统一可选参数 `limit`、`cursor`。建议默认 50、最大 200；结果稳定排序，返回 `items`、`returnedCount`、`nextCursor`、`diagnostics`。精确总数只在已知时返回。
3. 游标绑定项目版本、查询条件和排序规则；项目切换或查询条件改变后拒绝复用旧游标，返回明确错误。
4. 源码和字节码按行分页，提供 `startLine`、`maxLines`、`nextStartLine` 和输出类型。现有 FakeCode 输出标记为 `pseudo`，原始指令输出标记为 `disassembly`；保留原工具名并修正描述。
5. 列出符号时返回可再次查询的 ID，使用所选 ABC 标识、符号类型及引擎实体偏移构造。旧名称参数继续支持；发现歧义则返回候选。核心未保留的同名实体不宣称已解决。
6. 处理当前公开但未实现的参数：`signature`、`searchIn=comment` 等要么实现真实语义，要么返回明确的 `UNSUPPORTED_FILTER`，不能接受后静默忽略。
7. 引用结果包含来源/目标、指令位置、引用类型及 `direct`/`heuristic` 证据。按引用位置去重，不合并同一方法内的不同引用点。
8. 单个方法分析失败时返回可用结果与覆盖情况：扫描数、成功数、失败数。区分 `complete`、`partial` 和 `failed`，避免将不完整结果报告为“没有引用”。
9. 新增 `get_project_status` 和 `close_archive`：查看当前项目与索引状态，以及显式释放项目。
10. 归档包含多个 ABC 时，允许 `open_archive(path, abcEntry)` 选择；未指定且无法唯一确定时返回候选条目。当前版本一次加载一个 ABC，文档据此说明。

建议错误类别：`NO_PROJECT`、`FILE_NOT_FOUND`、`UNSUPPORTED_ARCHIVE`、`ARCHIVE_ENTRY_REQUIRED`、`PARSE_FAILED`、`SYMBOL_NOT_FOUND`、`AMBIGUOUS_SYMBOL`、`INVALID_CURSOR`、`UNSUPPORTED_FILTER`、`TIMEOUT`、`CANCELLED`、`BUSY`。

验收：

- 翻完所有页面后结果与完整预期集合一致，不漏项、不重复；大响应可以继续读取。
- 类名、字符串和方法名含中文或特殊字符时，查询及结果仍可回传。
- Schema 与成功/失败结果一致；实体 ID 可用于下一次查询。
- 故意制造单个方法失败时，仍返回其余结果，同时明确部分失败。
- 原有 14 个工具迁移完成，新增 2 个生命周期工具，总计 16 个工具。

建议提交：将“结果模型与错误”“分页与工具参数”“项目生命周期”分开提交。

## 第五步：有界执行、索引复用与资源释放（已完成）

完成记录：默认 16 项有界队列、30 秒共享时间预算、SDK 已解析消息上的取消适配、非阻塞状态快照、64 MiB 不可变结果 LRU、索引构建状态和次数、64 KiB 工具结果预算，以及 Node 有界等待与进程回收。取消或超时后仍保留唯一物理工作线程，实际计算停止前不会并发重入。

验收：analysis 26 个测试、MCP 34 个测试与 2 个新增核心子进程测试通过，GUI/API 编译通过。独立 Java 17 JAR 的冷/热查询、响应字节和 RSS 高水位已记录。具体配置、测量口径与限制见 [执行与资源控制](mcp-resource-control.md)。缓存预算不包括 ABC/索引和临时计算对象，无法强制中断的同步核心调用仍可能延迟实际退出与服务关闭。

改动：

1. 完善第二步建立的串行执行入口：采用单工作线程和有界队列，队列满返回 `BUSY`；协议线程保持响应，`get_project_status` 直接读取不可变状态快照。
2. 类/方法定位建立映射，避免每次遍历索引头；构建索引时按实体身份去重。
3. 引用索引按需构建，状态为 `NOT_BUILT`、`BUILDING`、`READY`、`PARTIAL` 或 `FAILED`；重复请求共用构建结果。失败和取消不得把不完整缓存标成成功。
4. 缓存不可变查询结果和格式化输出，按项目版本、实体 ID、格式与查询选项区分。建议初始缓存预算 64 MiB，可配置。
5. 可变 CFG/AST 不跨分析任务直接共享。复用 CFG 前必须确认调用方不会修改，否则重新构建或生成独立副本。
6. 对方法遍历、索引循环和大结果生成增加取消检查与时间预算；预算超时后停止继续扫描。Node 子进程使用有界等待，超时后销毁本次任务拥有的进程并清理临时文件。
7. 取消与超时同时区分“请求已经结束”和“实际计算已经停止”。不承诺 Java 同步解析一定可被强制中断；无法及时结束时项目保持忙状态，避免同时再进入同一引擎状态。
8. 单次结果建议上限为序列化后的 64 KiB；超限后减少页大小并提供续读位置，不直接截断 JSON。特殊超长单行/单条结果使用独立的分块续读参数或明确的长度错误。

验收：

- 重复引用查询不重复构建全局索引；缓存命中不再次运行相同分析。
- 取消后不写入成功缓存；索引重新构建可以正常完成。
- 连续切换项目不会保留旧项目的可达缓存；输入流和 ZIP 句柄及时关闭。
- 排队、查询执行时间和缓存大小都有可观察的上限或明确的限制说明。
- 用同一批可重复样例记录冷/热查询耗时、峰值内存和响应大小，不凭主观判断宣称性能提升。

建议提交：分别实现执行控制、索引缓存和输出预算，避免一个提交同时改变所有运行时行为。

## 第六步：打包、客户端联调与发布文档

已完成。新增 verifyMcp 发布门禁，生成 Fat JAR、安装分发 ZIP、SHA-256 校验文件和运行时依赖清单；增加 Linux/macOS Java 17 CI；官方 SDK 客户端和 MCP Inspector 2.5.0 网页客户端已完成独立 JAR 联调。隔离 PATH 测试确认 MCP 查询不主动启动 Node/GraalJS。后续如需强化反编译算法、跨 ABC 分析或强制中断核心调用，应另开需求。

改动：

1. 固化校验任务：`./gradlew :analysis:test :mcp:test :mcp:jar`。
2. 增加构建后 JAR 的集成检查，并编译 GUI/API，确认抽取服务与日志调整没有破坏原入口。
3. 在 Java 17、Node 在场和缺失的相应场景下检查依赖行为。只使用字节码查询的路径不应无条件启动 JS 引擎或 Node。
4. 通过官方 SDK 客户端及一个真实 MCP 客户端验证连接、打开文件、查询、翻页、失败恢复和退出。
5. 运行时依赖中排除由 `mcp -> gui` 引入的界面库；识别 core 自身仍携带的图形依赖，文档如实记录。
6. README 工具清单与注册信息统一来源，准确说明支持格式、输出类型、分页方式、资源限制、协议支持范围和行为变更。
7. 将完整流程加入 CI，确保新环境无需私有路径即可验证；固定 SDK 版本并记录升级方式。

验收：

- 独立 Fat JAR 完成 `initialize -> tools/list -> open_archive -> search -> source/xrefs -> next page -> close_archive`。
- stdout 始终只包含协议消息。
- 16 个工具的 Schema、示例和文档一致。
- 原工具名称与必填参数兼容；新增明确错误、输出类型和分页等行为变化写入迁移说明。
- 发布说明区分已经测试的客户端/环境与尚未测试的组合。

## 执行顺序与交付节点

严格按 1 -> 2 -> 3 -> 4 -> 5 -> 6 推进。每一步通过验收后再进入下一步，每个提交保持可构建。

- 步骤 1–3 完成：架构和协议重构完成，原 14 个工具可运行。
- 步骤 4 完成：接口契约完整，分页、诊断和生命周期可用。
- 步骤 5–6 完成：资源行为可控，并形成经过联调的交付版本。

第一至六步已完成。本轮 MCP 重构交付完毕。

## 协议与 SDK 依据

- [MCP stdio transport](https://modelcontextprotocol.io/specification/2025-11-25/basic/transports)：标准输出承载协议消息，日志可以写入标准错误。
- [MCP tools](https://modelcontextprotocol.io/specification/2025-11-25/server/tools)：结构化结果、输出 Schema 和工具执行错误的表达。
- [官方 Java SDK server](https://java.sdk.modelcontextprotocol.io/latest/server/)：stdio transport、同步/异步服务器入口。
- [Java SDK v2.0.1 构建配置](https://github.com/modelcontextprotocol/java-sdk/blob/v2.0.1/pom.xml)：Java 17 构建目标。最终依赖以本项目编译、打包和客户端兼容测试为准。
