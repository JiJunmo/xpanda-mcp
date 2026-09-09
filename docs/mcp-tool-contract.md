# MCP 第四步：工具契约

2026-09-09：保留原 14 个工具的名称与必填参数，增加两个生命周期工具。服务层处理查询、分页和诊断，MCP 层从 DTO 生成输出 Schema，并完成输入校验与序列化。

第五步补充了执行、缓存和输出预算，配置与实测见 [执行与资源控制](mcp-resource-control.md)。

## 统一结果

所有工具的文本内容块都是 JSON。协商到 2025-06-18 或更新协议时，还提供相同内容的 `structuredContent` 和工具的 `outputSchema`；旧协议省略这两个字段。

顶层始终包含：

| 字段 | 含义 |
| --- | --- |
| `status` | `complete`、`partial` 或 `failed` |
| `projectId` | 本次加载的项目 UUID；未打开项目、关闭结果或执行前错误为 null |
| `data` | 工具自己的结果；输入/定位失败时为 null，分析失败时可能保留结果模型 |
| `diagnostics` | 诊断列表，包含 code、message 和可用的符号名称 |
| `coverage` | scanned、succeeded、failed：参与当前分析的方法数 |
| `error` | 整体失败时包含 code、message、candidates，否则为 null |

`partial` 保留可用数据，MCP `isError=false`；`failed` 对应 `isError=true`。元数据查询无需扫描方法，因此覆盖计数为零。覆盖统计针对当前引擎执行的分析，不能用 `complete` 推断所有动态引用均已恢复。搜索无匹配是成功空页，符号不存在则是 `SYMBOL_NOT_FOUND`。

## 工具数据与分页

| 工具 | data | 可选续读参数 |
| --- | --- | --- |
| open_archive | id、path、abcEntry、sha256、classCount | abcEntry 选择 ABC |
| get_project_status / close_archive | open、project、xrefState | 无 |
| get_project_tree / search_symbol | 符号页 | limit、cursor |
| get_class_info | symbol 和 methods 页 | limit、cursor |
| search_classes | symbol、evidence 的页 | limit、cursor |
| search_text | kind、source、text 的页 | limit、cursor |
| get_xrefs_to_class / method / field | 引用页 | limit、cursor |
| get_inheritance_hierarchy | relation、className、classId、evidence 的页 | limit、cursor |
| get_class_source / get_method_source / get_bytecode | 源码行页 | startLine、maxLines |
| get_manifest_info | status、entry、content | 无 |

列表页统一为 `items/returnedCount/totalCount/nextCursor`；类信息的方法页位于 `data.methods`，其他列表页直接位于 `data`。默认 limit=50，范围 1–200。totalCount 是当前已计算结果集合的精确条数；分析部分失败时不包含无法恢复的结果。

排序由查询类型确定，并包含符号偏移或指令位置等稳定字段。将 nextCursor 原样放入下一次相同工具、相同条件的 cursor；可以改变 limit。游标绑定本次加载 UUID、查询条件和排序版本，并校验完整性。切换项目、重新打开同一文件、修改条件或篡改游标返回 `INVALID_CURSOR`。nextCursor=null 表示当前已知结果读取完成。

源码页包含 `symbol/format/lines/startLine/returnedLineCount/totalLines/nextStartLine`。startLine 从 1 开始；maxLines 默认 50，范围 1–200。按 nextStartLine 继续读取，将所有 lines 按换行符连接即可还原输出。FakeCode 标记为 pseudo，指令文本为 disassembly。无代码的方法返回空行列表；方法分析失败必须查看顶层 status 和 diagnostics。源码续读没有游标，调用方应保持同一项目和符号。

例：先调用 `search_symbol({"namePattern":".*","type":"method","limit":20})`，再保留 namePattern/type 并传回 cursor。源码可调用 `get_bytecode({"className":"L_GLOBAL;","methodName":"ff","startLine":1,"maxLines":20})`，再使用返回的 nextStartLine。

## 身份、引用与失败

符号包含 id、kind、className、name、offset。ID 由所选 ABC 的 SHA-256 与归档条目名构造身份，再追加符号类型和实体偏移。重新打开相同输入的同一 ABC 时符号 ID 稳定，但项目 UUID 和游标更新。现有名称参数均接受对应类型的 ID；方法/字段 ID 必须属于指定类。名称歧义返回 `AMBIGUOUS_SYMBOL` 和候选 ID。核心通过名称映射时已丢失的同名实体仍无法恢复。

引用包含 source、target、sourceId、targetId、instructionOffset、kind、evidence。instructionOffset 是方法内的字节码 PC，继承元数据引用为 null。直接证据为 direct，字符串启发式为 heuristic_string；同一方法内不同 PC 保留为不同引用。继承的字符串候选没有已解析 classId。文本搜索仍以方法/类和匹配类型聚合，不逐条返回字符串指令位置。

多 ABC 归档未指定条目时返回 `ARCHIVE_ENTRY_REQUIRED` 及排序后的 entry 候选，通过 `open_archive(path, abcEntry)` 选择；选取失败保留原活动项目。暂不支持跨 ABC 分析。Manifest 读取归档中首个 module.json 的快照，不宣称多个模块的合并语义。

get_project_status 返回 NOT_BUILT、BUILDING、READY、PARTIAL 或 FAILED 引用索引状态；关闭时 project=null、xrefState=NOT_BUILT。第五步已改为直接读取不可变快照，并增加 execution、cache 和 indexBuilds 字段。

参数缺失、类型错误、越界、非法正则返回 `INVALID_ARGUMENT`。`signature` 和 `searchIn=comment` 返回 `UNSUPPORTED_FILTER`。文件/解析错误有 `FILE_NOT_FOUND`、`UNSUPPORTED_ARCHIVE`、`PARSE_FAILED`；重复 ZIP 条目名为 `AMBIGUOUS_ARCHIVE_ENTRY`。未知工具或未知协议方法继续由 SDK 返回 JSON-RPC 错误。

## 验证与当前边界

服务测试覆盖分页还原、451 条通用分页集合、游标篡改与失效、ID 回查、名称歧义、多 ABC 选择以及损坏一个方法后的部分结果。名称歧义测试在测试模型中构造重复描述符；其余主要使用仓库 md5.abc 及其修改副本。

官方 SDK 客户端连接 Java 17 独立 JAR，验证全部 16 个工具、输出 Schema、成功/失败结果、分页、ID、关闭与多 ABC 选择。独立逐行测试验证四个协议版本、UTF-8 和 stdout/stderr 隔离。样例尚未正向覆盖字段引用和直接继承关系，不据此声称所有鸿蒙输入均已验证。

分页仍先计算结果再切页；第五步加入缓存以复用已有结果与源码文本。默认队列上限 16、时间预算 30 秒、结果缓存预算 64 MiB、工具结果预算 64 KiB。超大页面缩小后返回新的续读位置，单条/单行仍超限时返回 RESPONSE_TOO_LARGE；缓存未命中时仍可能重新分析。超时、取消分别返回 TIMEOUT、CANCELLED，队列满为 BUSY。
