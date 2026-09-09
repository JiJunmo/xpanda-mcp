# 第五步：执行与资源控制

2026-09-09：完成有界执行、协作式取消、项目结果缓存、索引复用、响应预算与 Node 子进程等待上限。原 16 个工具名称不变。

## 配置

使用 Java 系统属性，在 `-jar` 之前传入，例如：

```sh
java -Dxpanda.analysis.queueCapacity=16 \
     -Dxpanda.analysis.timeoutMillis=30000 \
     -Dxpanda.analysis.cacheBytes=67108864 \
     -Dxpanda.mcp.maxResponseBytes=65536 \
     -jar mcp/build/libs/xpanda-mcp.jar
```

| 属性 | 默认值 | 语义 |
| --- | --- | --- |
| xpanda.analysis.queueCapacity | 16 | 核心工作线程之外最多排队的任务数，范围 1–256 |
| xpanda.analysis.timeoutMillis | 30000 | 排队和分析共享的毫秒预算，范围 1–3600000 |
| xpanda.analysis.cacheBytes | 67108864 | 每个项目不可变结果缓存的计费字节预算，0 禁用 |
| xpanda.mcp.maxResponseBytes | 65536 | 序列化工具结果的字节预算，最小 4096；保留 512 字节余量 |
| xpanda.node.timeoutMillis | 30000 | 核心 Node 简化子进程的独立等待预算，范围 1–3600000 |

MCP 入口也有与分析队列容量匹配的准入上限，不再用无界单线程队列提前积压查询。超出入口或分析队列容量返回 `BUSY`。状态查询绕过这些队列，ping 与工具发现仍由 SDK 处理。

## 超时、取消与实际退出

SDK 2.0.1 的 stdio 会话没有自动把取消通知传给核心。现在在 SDK 已解析消息的会话边界增加适配器：将工具请求 ID 关联到令牌，并处理 `notifications/cancelled.params.requestId`。JSON 解析、分帧和原有协议处理继续由 SDK 完成。

取消返回 `CANCELLED`，预算耗尽返回 `TIMEOUT`。过期或取消的排队任务被移除；执行中的任务通过方法、引用指令遍历和缓存发布前的检查协作退出。检查器约每 20 ms 完成过期请求的等待，实际返回时间还受 JVM 调度影响。

请求结束不等于计算停止。一个同步核心调用尚未返回时，唯一工作线程仍被占用，状态显示 `running=true, stopping=true`；后续工作不能绕过它进入引擎。Java 同步解析、单个核心调用和正则匹配没有强制中断保证。状态快照仍可读取；服务关闭会等待物理执行结束后清理项目，无法及时退出的核心调用也可能延迟关闭。

打开新项目在成功解析并检查取消后才切换；解析途中取消不会发布候选项目。已完成的项目切换不会因随后到达的取消而回滚。索引先在候选对象中构建，通过检查后才发布；取消候选会被丢弃，下次查询可重新构建。

## 状态与缓存

`get_project_status.data` 保留 open/project/xrefState，并增加：

- execution：running、stopping、queued、queueCapacity、timeoutMillis、accepted、rejected；两个计数对应分析执行层，不包含 MCP 入口提前拒绝的请求。
- cache：bytes、budgetBytes、entries、hits、misses；未打开项目时为 null。
- indexBuilds：当前项目的引用索引构建尝试次数，包含取消的尝试。

xrefState 可为 NOT_BUILT、BUILDING、READY、PARTIAL、FAILED。索引只有一个构建者，同一项目内后续请求复用结果；部分失败继续保留覆盖统计，不能当作完整索引。符号按类型、父实体偏移、名称建立映射，并以偏移去重。

LRU 缓存保存不可变查询 DTO、源码和指令文本，覆盖相同请求及源码后续页面的复用。项目本身提供版本隔离，源码键使用实体 ID 和输出格式，查询键包含查询及分页选项。计算抛错或在发布检查前取消时不会写入该项；部分结果可缓存，但保留 partial/failed 与诊断。缓存从不保存或跨任务共享 CFG/AST。

预算使用保守的对象、字符串和集合内容计费，不是 JVM 堆大小的精确测量。超大单项不进入缓存，LRU 淘汰后 bytes 不超过预算。项目切换和关闭清空旧缓存与索引。ABC 原始数据、符号/引用索引和正在计算的临时结果不属于这 64 MiB 缓存预算，总进程内存仍取决于输入规模。

## 输出与子进程

按 UTF-8 测量完整 `CallToolResult` 的序列化大小，包含文本和 structuredContent 两份内容。过大时降低 limit/maxLines 并重新生成结果与续读位置；不直接切断 JSON。即使单条、单行或无分页结果仍超限，也只返回 `RESPONSE_TOO_LARGE`。错误详情过大时同样转换为这个固定错误。此预算针对工具结果；工具发现和特别长的 JSON-RPC 请求 ID 不包含在硬上限内。

核心 Node 简化路径增加有界等待，超时/中断后销毁本次子进程及当时可见的子孙进程，并尝试回收、关闭流和删除输入临时文件。输出使用固定缓冲区持续排空，只保留有限诊断到 stderr。当前 MCP 的 FakeCode/指令路径不启动 Node；这项修改同时保护已有核心调用方。

## 验证与测量

回归命令：

```sh
./gradlew :analysis:test :mcp:test :gui:compileJava :api:compileJava --offline --no-daemon --console=plain
./gradlew :core:test --tests '*BoundedProcessTest' --offline --no-daemon --console=plain
```

新增测试覆盖：队列饱和、等待超时、取消后的物理占用、已取消索引重建、缓存复用/淘汰、连续切换清理、真实 stdio 的取消与状态响应、UTF-8 字节预算下列表和源码完整续读，以及实际子进程超时/中断回收。核心仅运行新增进程测试，不把仓库其他依赖私人文件的核心测试算作通过。

可重复测量：

```sh
python3 scripts/benchmark-mcp.py --java /path/to/jdk17/bin/java
```

脚本使用仓库 md5.abc 和临时构造的单 ABC HAP，分别启动一个 JAR 进程，结果写入 `mcp/build/reports/resource-benchmark.json`。2026-09-09 本机 Java 17.0.18 单次记录如下，时间包含 stdio 往返、校验和序列化：

| 输入 | 查询 | 首次 ms | 重复 ms | 响应字节 |
| --- | --- | ---: | ---: | ---: |
| md5.abc | get_bytecode | 25.207 | 4.243 | 2178 |
| md5.abc | get_xrefs_to_class | 18.459 | 2.870 | 11487 |
| md5.abc | search_text(code) | 11.539 | 1.323 | 3201 |
| md5.hap | get_bytecode | 32.315 | 4.602 | 2178 |
| md5.hap | get_xrefs_to_class | 21.792 | 3.174 | 11487 |
| md5.hap | search_text(code) | 23.137 | 1.455 | 3201 |

两组测量均为索引构建一次、缓存命中三次、五项缓存计费 34946 字节。脚本的子进程 RSS 高水位记录为 151.02 / 157.20 MiB；该接口跨已退出子进程累计取高水位，第二个值不代表独立峰值差异。各类查询的“首次”是该 JVM 中第一次同类查询，可能复用之前其他查询形成的状态。这是小样例单次记录，没有统计稳定性，也不代表大型应用的性能或内存上限。
