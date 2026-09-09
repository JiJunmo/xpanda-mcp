# xpanda-mcp (鸿蒙反编译 MCP 服务)

`xpanda-mcp` 是一个基于鸿蒙反编译器项目 [xpanda](https://github.com/asmjmp0/xpanda) 扩展构建的 **Model Context Protocol (MCP)** 服务。

该项目允许大语言模型调用鸿蒙/ArkTS 分析引擎，查询字节码、FakeCode 伪源码、交叉引用、元数据及文本/符号。支持 raw `.abc` 和 `.hap`/`.zip`；包含多个 ABC 时用 `abcEntry` 选择。每个进程维护一个活动项目，一次分析一个 ABC。

---

## 功能特性

- **归档快照**：在内存中读取所选 ABC 和 Manifest，加载失败保留旧项目。
- **伪源码与指令查询**：FakeCode 输出标记为 `pseudo`，指令文本标记为 `disassembly`，均支持按行续读。
- **交叉引用**：返回引擎解析到的实体引用和字符串启发式证据，包含符号 ID 与方法内指令偏移。
- **继承关系**：区分直接父子关系与字符串推测的父类候选。
- **搜索与分页**：类名子串、符号正则、字符串使用和指令/模块文本搜索，提供稳定分页。
- **分析诊断**：区分完整结果、部分失败和整体失败，并返回方法扫描覆盖统计。当前引擎能力不等同于完整调用图或数据流分析。

---

## MCP 工具列表 (Tools)

工具表由运行时注册信息生成，通过 `./gradlew :mcp:updateToolDocs` 更新；`verifyMcp` 会检查它是否过期。列表默认每页 50 条、最大 200 条；源码默认每页 50 行、最大 200 行。结果与分页示例见 [工具契约](docs/mcp-tool-contract.md)。

<!-- MCP-TOOLS:START -->

| 工具 | 必填参数 | 可选参数 | 注册描述 |
| --- | --- | --- | --- |
| `open_archive` | `path` | `abcEntry` | Load one ABC from ABC/HAP/ZIP; multiple entries require abcEntry. |
| `get_project_tree` | 无 | `cursor`, `limit` | Page through class descriptors and stable entity IDs. |
| `get_manifest_info` | 无 | 无 | Return the loaded module.json snapshot when available. |
| `get_project_status` | 无 | 无 | Return active project identity and reference index state. |
| `close_archive` | 无 | 无 | Release the active project and its indexes; safe when already closed. |
| `get_class_source` | `className` | `maxLines`, `startLine` | Read FakeCode pseudo source by line; nextStartLine continues the result. |
| `get_method_source` | `className`, `methodName` | `maxLines`, `signature`, `startLine` | Read a method's FakeCode pseudo source by line. |
| `get_bytecode` | `className`, `methodName` | `maxLines`, `signature`, `startLine` | Read Ark disassembly by line; offsets and source kind are preserved. |
| `get_class_info` | `className` | `cursor`, `limit` | Page through method IDs, names and argument counts for a class. |
| `search_classes` | `keyword` | `cursor`, `limit` | Page class name and string usage matches. |
| `search_symbol` | `namePattern` | `cursor`, `limit`, `type` | Page all matching class, method or field symbols using a regular expression. |
| `search_text` | `query` | `cursor`, `limit`, `searchIn` | Page string, instruction or module text matches. comment returns UNSUPPORTED_FILTER. |
| `get_xrefs_to_class` | `className` | `cursor`, `limit` | Page class references with source/target IDs, instruction positions and evidence. |
| `get_xrefs_to_method` | `className`, `methodName` | `cursor`, `limit`, `signature` | Page method references and heuristic evidence; not a complete call graph. |
| `get_xrefs_to_field` | `className`, `fieldName` | `cursor`, `limit` | Page field ID references with instruction positions. |
| `get_inheritance_hierarchy` | `className` | `cursor`, `limit` | Page parent/child relations and heuristic parent candidates. |

<!-- MCP-TOOLS:END -->

`className`、`methodName`、`fieldName` 可填返回的对应 ID。名称有歧义时返回候选 ID；`signature` 和 `searchIn=comment` 当前返回 `UNSUPPORTED_FILTER`。

### 分层结构

项目加载、源码/字节码查询、搜索和引用分析位于独立的 `analysis` 模块；MCP 模块负责 stdio 协议适配、输入校验和结果序列化。当前依赖方向为 `mcp -> analysis -> core`，GUI 不参与 MCP 运行时。

协议版本自 `2025-06-18` 起提供 `outputSchema` 与 `structuredContent`，文本块同时包含相同 JSON。较旧版本仅返回 JSON 文本。所有工具统一返回 `status/projectId/data/diagnostics/coverage/error`；这取代此前的展示文本，客户端需要同步迁移。

协议层使用官方 Java MCP SDK `2.0.1`，工具按项目、源码、搜索、引用四组注册。支持协商 `2024-11-05`、`2025-03-26`、`2025-06-18`、`2025-11-25`。SDK stdio 对非法 JSON 或空白行会关闭连接；调用方须完成初始化通知，并在收到所需响应后再关闭 stdin。参数校验、退出行为和当前取消限制见 [SDK 迁移记录](docs/mcp-sdk-migration.md)。

执行层默认允许 16 个排队任务、30 秒查询预算，支持取消通知与独立状态查询。项目使用 64 MiB 结果缓存，工具结果默认限制为 64 KiB，过大时缩小页面并保留续读位置。缓存预算不等于进程内存上限，同步核心调用也不保证立即中断。配置、验证和冷/热查询测量见 [执行与资源控制](docs/mcp-resource-control.md)。发布门禁为 `./gradlew verifyMcp`，生成 Fat JAR、安装分发 ZIP、SHA-256 校验文件和运行时依赖清单。

---

## 运行环境与要求

1. **Java 17**：当前构建、独立 JAR 与客户端测试使用 Java 17。MCP 不要求安装 GraalVM 发行版。
2. **Node.js**：当前 MCP 的 FakeCode、字节码、搜索与引用路径无需 Node。已有核心的 Node 简化路径需要可用的 `node`；运行 Inspector 客户端也需要 Node。

## 使用 GUI 打开项目

如果不使用 MCP，可以直接启动 Swing 图形界面：

```bash
./gradlew :gui:run --offline
```

启动后在窗口中选择 ABC 文件；也可以把 HAP/ZIP 中的 ABC 先解压出来再打开。当前 GUI 入口使用文件选择器，不接收命令行路径参数。双击左侧类树中的类即可查看反编译结果。GUI 依赖完整的 Java 17 桌面环境（macOS/Linux 需要可用的图形会话），与 MCP 的后台 JAR 相互独立。

如果使用 IntelliJ IDEA，可运行主类 `jmp0.abc.gui.DecompilerMainForm`；Gradle 的 `gui:run` 会自动提供 GUI 所需依赖。

---

## 编译与部署指南

### 1. 编译项目
在项目根目录下，使用 Gradle 包装器进行编译打包：

#### 方案 A：编译为独立 Fat JAR (推荐，发布与拷贝最简便)
```bash
./gradlew :mcp:jar
```
编译完成后，独立的打包文件生成在：
`mcp/build/libs/xpanda-mcp.jar`

#### 方案 B：生成本地分发目录 (原方案)
```bash
./gradlew :mcp:installDist
```
编译完成后，可执行启动脚本生成在：
`mcp/build/install/mcp/bin/mcp` (macOS/Linux) 或 `mcp.bat` (Windows)

### 2. 在 MCP 客户端中配置

你可以将此服务注册到 Claude Desktop、Cursor 或其它兼容 MCP 的客户端中。

#### 方式一：使用独立 Fat JAR 运行 (推荐)
以 **Claude Desktop** 为例，修改 `claude_desktop_config.json`（通常位于 `~/Library/Application Support/Claude/claude_desktop_config.json`）：

```json
{
  "mcpServers": {
    "xpanda-mcp": {
      "command": "java",
      "args": [
        "-jar",
        "/绝对路径/to/xpanda-mcp/mcp/build/libs/xpanda-mcp.jar"
      ]
    }
  }
}
```

#### 方式二：使用安装分发的可执行脚本运行
```json
{
  "mcpServers": {
    "xpanda-mcp": {
      "command": "/绝对路径/to/xpanda-mcp/mcp/build/install/mcp/bin/mcp",
      "args": []
    }
  }
}
```

重新启动 Claude Desktop，即可直接通过自然语言命令大模型对鸿蒙应用进行逆向破解、漏洞扫描与逻辑链分析。

---

## 开发验证

运行 MCP 的 JAR 级回归测试：

```bash
./gradlew :mcp:test --console=plain
```

同时验证分析服务和 MCP：

```bash
./gradlew :analysis:test :mcp:test --console=plain
```

该任务会先构建独立 JAR，再通过标准输入输出验证工具调用、错误处理、UTF-8 编码和日志隔离。样例归档在临时目录生成，无需准备私人应用文件。

测试同时使用官方 SDK 客户端调用独立 JAR，并验证耗时工具执行期间的协议响应和服务提供者打包。构建和测试统一使用 Java 17 工具链。

工具当前行为与后续待修正项见 [MCP 回归基线](docs/mcp-regression-baseline.md)，分阶段实施方案见 [MCP 重构方案](docs/mcp-refactor-plan.md)。

## 引用与感谢

- 底层核心反编译引擎源自开源项目：[xpanda](https://github.com/asmjmp0/xpanda)（作者: asmjmp0）。
- 本 MCP 项目对此反编译引擎进行了面向 AI Agent 交互的重构，并针对鸿蒙组件交互痛点（如 `ldlazymodulevar`）强化了分析能力。
