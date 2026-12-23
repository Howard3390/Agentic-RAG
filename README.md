# Agentic RAG（AgentScope Java 版）

三阶段证据驱动的问答 Agent 本地演示项目：固定顺序 **Dense Retrieval → LinearRAG → LightRAG local**，每阶段由 Judge Agent 判断证据是否充分，证据足够时立即交给 Answer Agent 生成带 `[n]` 引用的中文回答；证据不足时压缩当前阶段证据进入证据池（Evidence Pool）再进入下一阶段；全部不足时拒答且不调用回答模型。检索工具通过 MCP stdio 接入，两个模型角色通过 **AgentScope Java 2.0.1** 的 `ReActAgent` + OpenAI 兼容 `OpenAIChatModel` 执行，阶段顺序、条件路由、证据池、早停、拒答与引用校验由 Java 显式状态机编排。

本仓库只含编排代码、AgentScope 接入、MCP 适配、固定演示夹具、页面、测试和空白配置模板。**真实索引、上游 LightRAG / LinearRAG 仓库、模型密钥未随仓库提供**；`demo` 模式的数据全部是带「【模拟数据】」标识的固定夹具，不代表真实检索效果。

---

## 演示运行截图

以下截图由实际启动 `demo` profile、用 Chrome 打开 `http://127.0.0.1:8081/`，输入 `演示跨文档问题` 并选择数据集 `hotpotqa`、阶段上限 `light` 后运行页面截取（页面为模拟数据，不代表真实检索效果）：

### 三阶段检索完整页面（Dense → Linear → Light）

![三阶段检索完整页面](docs/screenshots/demo-three-stage.png)

### 执行轨迹：Dense 不足 → Linear 不足 → Light 充分

![执行轨迹](docs/screenshots/demo-three-stage-trace.png)

### 回答与引用

![回答与引用](docs/screenshots/demo-three-stage-answer.png)

![引用与证据摘录](docs/screenshots/demo-three-stage-sources.png)

同一浏览器会话中继续提问 `演示证据不足问题`，页面正确切换为「证据不足，已拒答」并清空引用与证据卡片，旧结果不会覆盖新结果。

---

## 1. 技术选型与实际版本

| 组件 | 实际版本 | 说明 |
|---|---|---|
| JDK | 21（实测 Temurin 21.0.13.1+2 LTS） | 项目 `java.version=21` |
| Maven | Wrapper 3.3.4，Maven 3.9.16 | 提供 Windows 可用的 `mvnw.cmd` |
| Spring Boot | 3.5.16 | Web API、依赖注入、静态页面托管；`spring-boot-starter-parent` 锁定 |
| AgentScope Java | `io.agentscope:agentscope-core:2.0.1`、`io.agentscope:agentscope-extensions-model-openai:2.0.1` | 官方 2.0 系列稳定版（与任务书引用的官方示例同版本）；未混用 1.x/2.x API |
| MCP Java SDK | `io.modelcontextprotocol.sdk:mcp:0.17.0` | 由 `agentscope-core:2.0.1` 传递依赖锁定，未另行指定版本；AgentScope 的 MCP 客户端与 Python `mcp==2.3.0` 服务端真实握手通过 |
| Jackson | 2.21.4（Spring Boot BOM 管理） | 与 AgentScope 2.0.1 要求的 2.21.1 兼容 |
| Reactor Core | 3.8.2（`pom.xml` 显式覆盖） | AgentScope 2.0.1 依赖 3.8.2；Spring Boot 3.5.16 默认管理 3.7.x，本项目在 `dependencyManagement` 中显式提升到 3.8.2 并实测通过 |
| OkHttp | 5.3.2（AgentScope 传递依赖） | `OpenAIChatModel` 的 HTTP 传输，通过 `HttpTransportConfig` 设置连接/读写/响应超时 |
| Bean Validation | `spring-boot-starter-validation`（Boot 管理版本） | `RagRequest` 的 `@NotBlank` 与控制器 `@Valid` |
| JUnit 5 | JUnit Jupiter 5.12.2（Boot 管理版本） | 单元 + Spring Boot + 真实 stdio 集成测试 |
| Python（仅检索工具） | Python 3.12.10（`.venv-mcp`），`mcp==2.3.0`、`python-dotenv` | 仅用于 MCP 服务端/桥接脚本，不参与 Java 编排 |

**已移除旧方案依赖**：`pom.xml` 中不包含任何 Spring AI / Spring AI Alibaba Graph 依赖与调用路径；此前任务书改为 AgentScope Java 后，全部模型接入均通过 AgentScope 2.0.1 完成。

---

## 2. 架构：Java 编排与 AgentScope 的分工

```text
POST /api/rag/ask
  └─ RagService（校验 / requestId / live 就绪检查 / 整体超时 504 / 结果映射 502）
       └─ RagWorkflow（Java 显式状态机，每请求独立 RagState，共享服务不保存用户证据）
            ├─ DenseRetriever   ── AgentScope McpClientBuilder/McpClientWrapper ── stdio → lightrag_dense.py (search_dense)
            │      └─ evidenceId=dense:<chunk_id>，sourceRef=file_path
            ├─ Judge 节点 → EvidenceJudge → Judge Agent（AgentScope ReActAgent，结构化输出）→ 严格校验
            │      └─ 不足且可继续：EvidenceCompressor 只压缩当前阶段新证据 → EvidencePool.addIfAbsent
            ├─ LinearRetriever  ── AgentScope MCP 客户端 ── stdio → linearrag.py (search_linear) → worker(linearrag_worker.py)
            │      └─ evidenceId=linear:<source_id>，sourceRef=source_ref + "#chunk=<index>"
            ├─ LightRetriever   ── AgentScope MCP 客户端 ── stdio → lightrag_local.py (search_local, local 模式)
            │      └─ 按 entities → relationships → chunks 归一化
            ├─ Judge 节点（同上，材料顺序：Dense/Linear 为「池中旧证据 + 当前证据」，Light 为「当前证据 + 池中旧证据」）
            └─ Answer 节点 → GroundedAnswerService → Answer Agent（AgentScope ReActAgent）→ 引用校验
```

### 2.1 两个 AgentScope `ReActAgent` 角色

| 角色 | 构建位置 | 职责 | 约束 |
|---|---|---|---|
| Judge Agent（`judge_agent`） | `model/AgentScopeModelConfig#buildJudgeAgent` | 读取编号证据（`[1] chunk_id=… source=…\n正文`），判断证据是否充分，输出 `sufficient / reason / missing_info / supporting_ids` | 系统提示词 `prompts/judge-system.txt`（与旧 `llm.py` 语义一致）；`maxTokens=350`；`ReActAgent.call(msgs, JudgeStructuredResponse.class, ctx)` 走 AgentScope 结构化输出（原生 `response_format: json_schema`，失败时框架自动回退 `generate_response` 工具）；输出预算、temperature=0、超时 60s、暂时性故障最多重试一次 |
| Answer Agent（`answer_agent`） | `model/AgentScopeModelConfig#buildAnswerAgent` | 只接收 Judge 选中的证据并从 1 重新编号，生成中文回答并逐项引用 `[n]` | 系统提示词 `prompts/answer-system.txt`；`maxTokens=600`；`ReActAgent.call(msgs, ctx)`；同样的超时/重试/温度配置 |

- 两个 Agent 均绑定空 `Toolkit`（不开放检索工具），`maxIters=1`，每次调用使用唯一 `RuntimeContext.sessionId` 并在 `finally` 中 `clearStateCache(ctx)`，阶段切换或新请求不会带入上一轮记忆。
- `AgentScopeModelConfig` 通过 `OpenAIChatModel.builder()` 配置 `apiKey / modelName / baseUrl / endpointPath / stream(false) / nativeStructuredOutput / httpTransport`，用 `GenerateOptions` 设置 `temperature / maxTokens / additionalBodyParams`（`enable_thinking` 及供应商扩展参数），用 `ExecutionConfig` 设置单次模型调用超时与重试策略（`retryOn` 仅重试超时、IO/连接错误、HTTP 429/5xx；400/401/403/404 不重试）。
- **业务校验独立于框架**：`EvidenceJudge` 仍从模型文本中提取 JSON 对象并用 Jackson 树严格校验布尔类型、字符串数组、从 1 开始的整数编号（拒绝 `"true"`、`1.0`、布尔、越界、`0` 等），充分但没有 `supporting_ids` 按不足处理；`GroundedAnswerService` 按 `[n]` 出现顺序对 `sourceId` 去重，拒绝无引用、`[0]`、越界或引用未实际展示给模型的条目。
- 为什么用 **Java 显式状态机** 而不是 AgentScope 工具调用循环：任务书要求阶段顺序固定为 `dense → linear → light`、每阶段只调用一次当前工具且由 Java 编排决定，不允许模型自行选择检索阶段；因此检索节点由 `RagWorkflow` 直接调用，AgentScope 负责 Agent 与模型接入以及 MCP 客户端集成，二者职责清晰。

### 2.2 MCP 集成方式

- 使用 AgentScope 的 MCP 客户端封装：`McpClientBuilder.create(name).stdioTransport(command, List<String> args, env).protocolVersions("2024-11-05","2025-03-26","2025-06-18","2025-11-25").timeout(...).initializationTimeout(...).buildSync()` 得到 `McpClientWrapper`，依次执行 `initialize()`、`callTool(toolName, arguments)`，最后 `close()`。
- `McpClientWrapper.callTool` 直接返回官方 MCP SDK 的原始 `CallToolResult`（保留 `isError`、`structuredContent`、`content` 文本块），因此**不需要**绕开 AgentScope 改用裸 MCP SDK。
- 结果解析顺序（`mcp/McpPayloadParser`）：先检查 `isError`；优先读取 `structuredContent`；缺失时只接受**唯一文本块**中的 JSON 对象；再检查 `status=success` 并按阶段归一化。Python `mcp==2.3.0` 在兼容协议版本下通过文本块返回 JSON，测试同时覆盖 `structuredContent` 路径。
- 每次调用启动全新进程，使用按数据集隔离的环境变量（`LIGHTRAG_INDEX_DIR`、`LINEARRAG_CACHE_DIR` 等）；`AgentScopeMcpToolInvoker` 通过信号量限制并发（默认 4）；启动+初始化窗口串行化以在 Windows 上准确识别本次调用新创建的直接子进程（Windows 的 `ProcessHandle.Info.commandLine()` 为空），超时/取消/失败/结束时按后序（先子后父）销毁整个进程树，包括 `linearrag.py` 桥接启动的 `linearrag_worker.py`。
- **stderr 受限与脱敏**：MCP 子进程 stdout 专供协议；MCP SDK 的 stderr 日志记录器 `io.modelcontextprotocol` 在 `application.yml` 与 `logback-test.xml` 中设为 `ERROR`，不回显原始 stderr；返回给浏览器的错误统一经过 `ErrorSanitizer`（移除 Windows/Unix 绝对私有路径、`sk-*` / `Bearer` / `key=` 等密钥片段、Python Traceback，截断到 240 字符），只给出安全摘要与错误码，不返回堆栈。

---

## 3. 目录结构

```text
agentic-rag-java/
├─ pom.xml / mvnw / mvnw.cmd / .mvn/         Maven Wrapper（Maven 3.9.16）
├─ .env.example / .gitignore
├─ mcp_servers/
│  ├─ lightrag_dense.py                       Dense：search_dense（原样复制）
│  ├─ lightrag_local.py                       Light local：search_local（原样复制）
│  ├─ linearrag.py                            Linear 桥接：search_linear（原样复制）
│  └─ linearrag_worker.py                     Linear worker（与 linearrag.py 相邻，原样复制）
├─ tests/fake_mcp_server.py                   扩展的假 MCP 服务（覆盖三种工具/错误/超时/子进程/环境回显）
├─ .venv-mcp/                                 项目本地 Python 3.12 MCP 环境（被 .gitignore 忽略）
└─ src/
   ├─ main/java/com/agentic/rag/
   │  ├─ AgenticRagApplication.java           启动入口（加载 .env 为最低优先级默认属性）
   │  ├─ api/                                 RagController、RagService、RagRequest/RagResponse、GlobalExceptionHandler
   │  ├─ config/                              RagProperties、DatasetCatalog、DotEnv、ExecutionMode、ReadinessChecker、LiveReadinessChecker、LiveRetrievalConfiguration
   │  ├─ domain/                              Evidence、JudgeDecision、StageEvent、RagState、Stage
   │  ├─ workflow/                            RagWorkflow、EvidencePool、EvidenceCompressor、RagCommand
   │  ├─ model/                               AgentScopeModelConfig、LiveAgentRuntime、EvidenceJudge、GroundedAnswerService、EvidenceContext、PromptLoader、Judge/Answer Gateway
   │  ├─ mcp/                                 AgentScopeMcpToolInvoker、McpPayloadParser、McpInvocation、ProcessTreeReaper
   │  ├─ retrieval/                           Retriever、DenseRetriever、LinearRetriever、LightRetriever、EvidenceNormalizer、RetrieverRegistry
   │  ├─ demo/                                DemoConfiguration、DemoRetriever、DemoJudgeGateway、DemoAnswerGateway、DemoFixtures、DemoScenario
   │  └─ util/                                ErrorSanitizer、Excerpts
   ├─ main/resources/
   │  ├─ application.yml / application-demo.yml / application-live.yml
   │  ├─ prompts/judge-system.txt / answer-system.txt
   │  └─ static/index.html / app.js / styles.css
   ├─ docs/screenshots/                       浏览器实际运行截图（供 README 展示）
   └─ test/java/com/agentic/rag/              112 个自动化测试（见第 11 节）
```

---

## 4. 快速开始（demo，默认 profile）

前置：JDK 21 可用（`java -version` 为 21，或设置 `JAVA_HOME`）；Maven 无需单独安装（使用 Wrapper）；项目内 `.venv-mcp` 已创建（若丢失，按第 7 节重建）。默认监听 `127.0.0.1:8081`。

在 `E:\code\internship\github\agentic-rag-java` 根目录：

```powershell
.\mvnw.cmd clean verify
.\mvnw.cmd spring-boot:run "-Dspring-boot.run.profiles=demo"
```

另开一个终端：

```powershell
Invoke-RestMethod -Method Post -Uri 'http://127.0.0.1:8081/api/rag/ask' -ContentType 'application/json; charset=utf-8' -Body '{"query":"演示跨文档问题","dataset":"hotpotqa","maxStage":"light"}'
```

页面地址：<http://127.0.0.1:8081/>（中文页面，demo 模式顶部显示「模拟数据（demo）」标识）。

### 演示问题与预期结果

| 演示问题 | 场景 | 预期结果 |
|---|---|---|
| `演示跨文档问题`（默认） | Dense 不足 → Linear 不足 → Light 充分 | `status=answered`，`currentStage=light`；检索 3 次，compress 两次（池 `d1,l1`），Judge 第 3 次 `[1,3]` 选中 `g1,l1`，回答 `[1][2]`，`answerSourceIds=["demo-g1","demo-l1"]`，`sources` 给出可回溯摘录 |
| `演示第一阶段问题` | Dense 充分 | `currentStage=dense`，检索 1 次，回答 1 次，`answerSourceIds=["demo-stage1-d1"]` |
| `演示第二阶段问题` | Dense 不足 → Linear 充分 | `currentStage=linear`，检索 2 次，回答 1 次，`answerSourceIds=["demo-stage2-l1"]` |
| `演示证据不足问题` | 三阶段均不足 | `status=insufficient`，检索 3 次，不调用回答模型，`answer` 为中文拒答并包含「缺少：关键事实证据。」 |
| `演示依赖故障问题` | Dense/Light 检索失败 + Linear Judge 非法 JSON | HTTP 502，`errorCode=DEPENDENCY_FAILURE`，`failedStage=light`，保留 `requestId` 与完整 `stageHistory` |
| `演示引用错误问题` | 回答含 `[0]` | HTTP 502，`errorCode=ANSWER_CITATION_ZERO`，`answer=null`，不显示为已验证回答 |
| 任意问题 + `maxStage=dense/linear` | 阶段上限 | 最多运行到所选阶段，达到上限仍不足时拒答；`retrieveOnly=true` 只做 Dense 并返回 `status=retrieved` |

页面支持重复提问：每个请求带递增序号，旧请求（或 Abort 的请求）返回后不会覆盖新结果；回答中的 `[n]` 按钮会滚动并高亮对应证据卡片；所有模型文本与片段仅通过 `textContent` / 文本节点渲染，不使用 `innerHTML`。

---

## 5. 配置说明

### 5.1 环境变量优先级与 `.env` 加载

优先级从高到低：

1. 命令行参数 / Spring 属性 / 测试 `@DynamicPropertySource`（如 `--rag.llm.model=...`）；
2. 操作系统环境变量（QA 模型同时支持 `AGENTIC_RAG_LLM_*`，优先于 `LLM_*`，与旧 `llm.py` 一致）；
3. 项目根目录本地 `.env`（或 `RAG_ENV_FILE` 指定的文件）；
4. `application*.yml` 与代码内置默认值。

`.env` 由 `config/DotEnv` 在启动时读取（不执行脚本，仅解析 `KEY=VALUE`、可选 `export ` 前缀、成对引号、`#` 注释），通过 `SpringApplication.setDefaultProperties` 注入为最低优先级属性，因此不会覆盖系统环境变量。`.env` 已被 `.gitignore` 忽略，模板见 `.env.example`。

### 5.2 QA 模型配置与兼容地址路径拼接

兼容旧模板变量：`LLM_BASE_URL`、`LLM_MODEL`、`LLM_API_KEY`（可被进程环境 `AGENTIC_RAG_LLM_BASE_URL / AGENTIC_RAG_LLM_MODEL / AGENTIC_RAG_LLM_API_KEY` 覆盖）。默认：`temperature=0`，Judge `max_tokens=350`，Answer `max_tokens=600`，模型调用超时 `LLM_TIMEOUT_MS=60000`，`LLM_MAX_ATTEMPTS=2`（首次 + 最多一次暂时性故障重试），`LLM_ENABLE_THINKING=false`（作为 `enable_thinking` 扩展字段发送，按供应商配置），`LLM_NATIVE_STRUCTURED_OUTPUT=true`（供应商不支持 `response_format: json_schema` 时可设为 `false` 改用 AgentScope 的 `generate_response` 工具回退路径）。

兼容地址拼接沿用 AgentScope `OpenAIClient.buildApiUrl` 规则（默认 endpoint `/v1/chat/completions`）：

| `LLM_BASE_URL` 示例 | 实际请求路径 |
|---|---|
| `https://api.openai.com/v1` | `/v1/chat/completions` |
| `https://dashscope.aliyuncs.com/compatible-mode/v1` | `/compatible-mode/v1/chat/completions` |
| `https://open.bigmodel.cn/api/paas/v4` | `/api/paas/v4/chat/completions`（`/vN` 版本路径保留） |
| `http://127.0.0.1:8000` | `/v1/chat/completions` |
| 任意 + `LLM_ENDPOINT_PATH=/custom/llm/chat` | 使用显式 endpoint path |

### 5.3 检索参数（兼容旧模板）

| 阶段 | Python 入口与工具 | 进程环境 | 默认入参（另传 `query`） | 读超时 |
|---|---|---|---|---|
| dense | `LIGHTRAG_PYTHON` 启动 `lightrag_dense.py`，`search_dense` | `LIGHTRAG_SOURCE_DIR`、`LIGHTRAG_INDEX_DIR=<LIGHTRAG_INDEX_ROOT>/<目录>/index`、`LIGHTRAG_ENV_FILE` | `chunk_top_k=10`（`LIGHTRAG_CHUNK_TOP_K`）、`max_total_tokens=20000`（`LIGHTRAG_MAX_TOTAL_TOKENS`） | 180s |
| linear | `MCP_PYTHON` 启动 `linearrag.py`，`search_linear` | `LINEARRAG_ROOT`、`LINEARRAG_PYTHON`、`LINEARRAG_CACHE_DIR`（默认 `cache/linearrag`，由桥接脚本追加数据集名） | `dataset=<映射后的 Linear 名>`、`top_k=10`（`LINEARRAG_TOP_K`） | 200s |
| light | `LIGHTRAG_PYTHON` 启动 `lightrag_local.py`，`search_local` | 同 dense + `AGENTIC_RAG_LLM_ENV_FILE` / `AGENTIC_RAG_LLM_API_KEY/BASE_URL/MODEL`（问答模型，用于关键词抽取） | `top_k=40`、`chunk_top_k=10`、`max_total_tokens=30000`（对应旧变量） | 240s |

**数据集固定映射**（请求只接受下表 API 值；脚本、命令、文件路径永远不能由请求传入）：

| API dataset | LightRAG 目录 | LinearRAG 名称 |
|---|---|---|
| `hotpotqa`（默认） | `hotpotqa` | `hotpotqa` |
| `2wikimultihopqa` | `2wikimultihopqa` | `2wikimultihop` |
| `musique` | `musique` | `musique` |

**Embedding 配置与问答模型配置分离**：`LIGHTRAG_ENV_FILE` 只提供 `EMBEDDING_*`（embedding 服务）；Judge/Answer 的 `LLM_*` 是问答模型。`lightrag_local.py` 需要问答模型做关键词抽取，因此 `LightRetriever` 在子进程环境里显式传入 `AGENTIC_RAG_LLM_API_KEY/BASE_URL/MODEL`（以及在存在时传入 `AGENTIC_RAG_LLM_ENV_FILE`），不复用 `LIGHTRAG_ENV_FILE`。

其他配置：`RAG_REQUEST_TIMEOUT_MS`（demo 默认 30000；live 默认 1500000）；`RAG_MAX_CONCURRENT`（默认 4）；`MCP_SERVERS_DIR`（默认 `<项目>/mcp_servers`）；`RAG_ENV_FILE`（默认 `<项目>/.env`）。`rag.mcp.dense/linear/light.script` 仅用于测试或自定义脚本位置，不对请求开放。

---

## 6. 运行模式：demo 与 live

- **demo（默认）**：`DemoConfiguration` 提供固定检索夹具（`DemoRetriever`）与固定模型原始响应（`DemoJudgeGateway` / `DemoAnswerGateway` 返回模型风格的 JSON / 文本文本），**仍走同一个 `RagWorkflow`、同一套 `EvidenceJudge` / `GroundedAnswerService` 校验和同一个 API**。响应 `mode="demo"`，页面显式标识模拟数据。
- **live**：启用 `AgentScopeModelConfig`（真实 `OpenAIChatModel` + 两个 `ReActAgent`）与 `LiveRetrievalConfiguration`（三个真实 MCP stdio 检索器）。请求前先执行 `LiveReadinessChecker`：按所需阶段与数据集列出具体缺项（如 `LLM_MODEL`、`LIGHTRAG_INDEX_ROOT 下缺少数据集 hotpotqa 的 LightRAG 索引`、`LINEARRAG_ROOT 下缺少…ner_results.json`、`MCP 脚本缺失…`），缺项时返回 **HTTP 502 `DEPENDENCY_NOT_CONFIGURED`** 且 `missingInfo` 逐项列出，**绝不静默切换到 demo 数据**。
- live 不要求启动时全部资源齐备：应用可以启动，由每个请求的就绪检查给出具体缺项。

---

## 7. Python 环境与索引准备

Python 只承担检索工具及其必要依赖（旧 `pyproject.toml` 中的 LangGraph / Streamlit 等编排与 UI 依赖不再需要）：

| 环境 | 作用 | 依赖 |
|---|---|---|
| `.venv-mcp`（项目内，已创建） | `MCP_PYTHON`：运行 `linearrag.py` 桥接；也是运行假 MCP 服务与测试的 Python；若与 LightRAG 共用则同时需 `python-dotenv` | Python 3.11+、`mcp==2.3.0`、`python-dotenv>=1,<2` |
| `LIGHTRAG_PYTHON` | 运行 `lightrag_dense.py` / `lightrag_local.py`（它们本身是 MCP 服务端） | 该 LightRAG 仓库自身依赖 + `mcp==2.3.0` + `python-dotenv>=1,<2` |
| `LINEARRAG_PYTHON` | `linearrag.py` 通过它启动 `linearrag_worker.py` | 该 LinearRAG 仓库依赖（worker 用到 `numpy`、`pyarrow`、`igraph`、`openai` 等，按上游 `LinearRAG` 安装） |

本机重建 `.venv-mcp` 的命令（已实测）：

```powershell
D:\python3_12_10\python.exe -m venv .venv-mcp
.\.venv-mcp\Scripts\python.exe -m pip install "mcp==2.3.0" "python-dotenv>=1,<2"
.\.venv-mcp\Scripts\python.exe -c "from mcp.server import MCPServer; print('MCPServer ok')"
```

索引准备（真实上游仓库与索引未随仓库提供）：

```text
<LIGHTRAG_SOURCE_DIR>/lightrag/__init__.py          LightRAG 源码 checkout
<LIGHTRAG_INDEX_ROOT>/
  hotpotqa/index/                                     light 阶段还需 vdb_entities.json、vdb_chunks.json、
  2wikimultihopqa/index/                                     graph_chunk_entity_relation.graphml、kv_store_text_chunks.json
  musique/index/
<LINEARRAG_ROOT>/import/hotpotqa/ner_results.json          另有 passage_embedding.parquet 等，由 LinearRAG 构建
<LINEARRAG_ROOT>/import/2wikimultihop/ner_results.json
<LINEARRAG_ROOT>/import/musique/ner_results.json
```

---

## 8. 真实联调（live）

1. 复制 `.env.example` 为 `.env`，填写 `LLM_BASE_URL / LLM_MODEL / LLM_API_KEY`、`MCP_PYTHON`、`LIGHTRAG_PYTHON`、`LIGHTRAG_SOURCE_DIR`、`LIGHTRAG_INDEX_ROOT`、`LIGHTRAG_ENV_FILE`、`LINEARRAG_ROOT`、`LINEARRAG_PYTHON`（可选 `LINEARRAG_CACHE_DIR`）。
2. 启动：

```powershell
.\mvnw.cmd spring-boot:run "-Dspring-boot.run.profiles=live"
```

3. 请求：

```powershell
Invoke-RestMethod -Method Post -Uri 'http://127.0.0.1:8081/api/rag/ask' -ContentType 'application/json; charset=utf-8' -Body '{"query":"Your question here","dataset":"hotpotqa","maxStage":"light"}'
```

4. 缺少某项资源时返回 `502` 与逐项缺项；补全后重试即可。live 的 MCP 桥接脚本通过 `mcp==2.3.0` 与 AgentScope 的 MCP 客户端完成初始化、工具发现/调用与关闭，AgentScope 版本的官方示例与传递依赖对应的 MCP SDK 为 `0.17.0`。

---

## 9. REST API

`POST /api/rag/ask`

请求 JSON（`query` 必填非空；`dataset` 默认 `hotpotqa`；`maxStage` 默认 `light`，取 `dense/linear/light`；`retrieveOnly` 默认 `false`）：

```json
{"query":"演示跨文档问题","dataset":"hotpotqa","maxStage":"light","retrieveOnly":false}
```

正常响应（200）至少包含：

| 字段 | 说明 |
|---|---|
| `requestId` | 每次请求唯一 |
| `mode` | `demo` 或 `live` |
| `status` | `answered` / `insufficient` / `retrieved` |
| `currentStage` | 停止阶段 `dense/linear/light` |
| `answer` | 中文回答（insufficient 为拒答说明；retrieved 为 null） |
| `answerSourceIds` | 按引用出现顺序去重的来源 `sourceId` 列表 |
| `sources[]` | `{number, sourceId, sourceRef, stage, excerpt}`，编号对应回答中的 `[n]`，摘录上限 1200 字符 |
| `missingInfo[]` | 最终仍缺失的信息 |
| `stageHistory[]` | 逐项列出 `stage/node/tool/elapsedMs/evidenceCount/sufficient/reason/missingInfo/keptCount/skipped/errorCode/message` |
| `elapsedMs` | 整体耗时 |

错误响应：参数非法 400（`errorCode=INVALID_REQUEST`）；依赖/资源/回答引用校验错误 502（`status="error"`，保留 `requestId`、`failedStage`、可用 `stageHistory`，`answer` 为 null）；整体超时 504（`errorCode=REQUEST_TIMEOUT`，保留 `requestId` 与已产生的历史）。长请求等待时间：live 默认 1500 秒（覆盖 180+200+240 秒检索上限与多轮 Judge/Answer 超时重试），demo 默认 30 秒，均可通过 `RAG_REQUEST_TIMEOUT_MS` 调整；页面等待覆盖该时长并显示已等待秒数，超时给出明确提示。

---

## 10. 一次完整调用路径（示例：`演示跨文档问题`，demo）

1. `RagController` 接收 JSON，Bean Validation 校验 `query` 非空；`RagService` 校验 `dataset/maxStage`，生成 `requestId`，新 `RagState`。
2. demo 就绪检查为空；工作流在虚拟线程执行，整体超时守护为 `future.get(timeout)`。
3. **Dense**：`DemoRetriever` 返回 1 条模拟证据 `demo-d1`；事件 `retrieve(dense)`。
4. **Judge**：`DemoJudgeGateway` 返回 `sufficient=false, missing_info=["国王乔治五世的出生年份"]`；事件 `judge`；不足且可继续 → `EvidenceCompressor` 压缩当前证据（查询词命中，保留 1600 字符截断片段）→ `EvidencePool` 加入 `dense:demo-d1`；事件 `compress(keptCount=1)`；阶段切到 `linear`，清理本轮判定与错误，保留池与历史。
5. **Linear**：返回 `demo-l1`；Judge 材料顺序 `[1]=demo-d1, [2]=demo-l1`，仍不足 → 压缩 `demo-l1` 入池 `[demo-d1, demo-l1]`；进入 `light`。
6. **Light**：返回 `demo-g1`；Judge 材料顺序为「当前 + 池」：`[1]=demo-g1, [2]=demo-d1, [3]=demo-l1`；`DemoJudgeGateway` 返回 `supporting_ids=[1,3]`。
7. **Answer**：只接收选中的 `[demo-g1, demo-l1]` 并从 1 重新编号为 `[1]=demo-g1, [2]=demo-l1`；回答 `【模拟数据】乔治五世出生于 1865 年，并批准了 1925 年生日授勋名单。[1][2]`；`GroundedAnswerService` 校验引用合法并按出现顺序去重得到 `answerSourceIds=["demo-g1","demo-l1"]`；事件 `answer`。
8. `RagService` 按回答证据编号映射 `sources` 并返回 200。

live 路径相同，只是检索节点通过 AgentScope MCP 客户端实际调用 Python 工具，Judge/Answer 节点通过 AgentScope `ReActAgent` 实际调用模型；`live` 测试用本地 HTTP 模拟 OpenAI 服务记录并断言了请求路径、角色消息、`max_tokens`、`temperature`、`enable_thinking`、Judge 的 `response_format` 与独立上下文。

---

## 11. 自动化测试与实测结果

运行 `.\mvnw.cmd clean verify`：**112 个测试全部通过（0 失败 / 0 错误 / 0 跳过）**，实际执行时 MCP stdio 集成测试约 38 秒（真实 Python 进程启动），其余约 20 秒。

| 测试类 | 数量 | 覆盖内容 |
|---|---|---|
| `EvidenceCompressorTest` | 9 | 原 `compress_evidence` 算法：分词/停用词/大小写、数字 3 分其他 1 分、同分原序、零分忽略、前 200 字符截取、1600 上限、最多 4 条、来源保留 |
| `EvidenceJudgeTest` | 13 | JSON 提取、布尔/字符串数组/1 起始整数严格校验、充分无编号按不足、越界与非法类型记为判定错误、12000/120000 上下文预算、长文关键事实保留 |
| `GroundedAnswerServiceTest` | 8 | 选中证据从 1 重编号（`[3,1]` 示例）、按引用顺序去重 `sourceId`、无引用/[0]/越界/未展示条目受控错误、空回答与模型错误映射 |
| `EvidenceNormalizerTest` | 9 | dense/linear/local 归一化与错误模式（对应旧 `test_first_stage.py` 行为断言迁到 JUnit） |
| `McpPayloadParserTest` | 5 | `isError`、`structuredContent` 优先、唯一文本块 JSON、非法/多块/空内容、错误脱敏 |
| `RagWorkflowTest` | 17 | Dense 充分 1 次检索 1 次回答、Dense 不足→Linear 充分（池保留）、第三阶段优先与引用重排（池 `[d1,l1]`、当前 `[g1]`、选中 `[g1,l1]`）、Linear 充分跳过 Light、全部不足 0 次回答调用、阶段上限、retrieveOnly、空结果与池空跳过 Judge、检索失败跳过 Judge 并继续、Judge 非法 JSON/非法编号继续、全程依赖故障技术失败、长文/重复 evidenceId 去重/并发请求不串状态 |
| `RagServiceTest` | 11 | 400 校验、默认值、live 缺项 502、正常响应字段与 trace、引用来源编号映射、拒答、技术失败 502、引用错误 502、retrieveOnly、整体超时 504（保留 requestId/当前阶段/已产生历史） |
| `DemoApiIntegrationTest` | 12 | Spring Boot demo profile MockMvc 全场景 + 400 非法参数 + 重复请求隔离 + 静态页面/脚本检查 + 缺失静态资源 404 |
| `AgentScopeModelIntegrationTest` | 7 | 本地 HTTP 模拟 OpenAI：真实 AgentScope `ReActAgent` 调用契约（路径、Authorization、角色 system/user、`temperature=0`、Judge 350 / Answer 600 `max_tokens`、`enable_thinking`、Judge `response_format`）、独立上下文无记忆、500/429 重试一次、400 不重试、`maxAttempts=1`、超时映射、缺配置不发起调用、兼容地址路径拼接、供应商扩展参数 |
| `LiveEndToEndIntegrationTest` | 3 | live profile 全链路离线测试：真实 AgentScope 模型调用 + 真实 Python MCP stdio（假服务）+ Spring 装配；拒绝时只调用 Judge；retrieveOnly 不调用模型 |
| `LiveMissingResourcesIntegrationTest` | 2 | live 缺项返回 502 与具体缺项、按阶段/retrieveOnly 只要求所需资源、不静默降级到 demo |
| `LiveReadinessCheckerTest` | 5 | 资源齐全、数据集映射（2wikimultihop、musique）、local 索引文件仅 Light 阶段检查、retrieveOnly 不需要模型配置、缺项信息不含绝对路径 |
| `McpStdioIntegrationTest` | 11 | 真实 Java→Python stdio：Dense 断言 `chunk-001` 与 `hotpotqa/doc-001`；Linear/local 归一化与数据集映射（`2wikimultihop`）；子进程环境按数据集隔离（含并发）；错误模式分类与脱敏；缺配置/启动失败；带空格脚本与索引路径；超时回收 MCP 服务进程与其 worker 子进程；并发限制串行化；真实复制的 `linearrag.py` + `linearrag_worker.py`、`lightrag_dense.py`、`lightrag_local.py` 握手与缺索引错误 |

### 验收场景对照

| 验收场景 | 实测结论 |
|---|---|
| AgentScope 框架集成 | 通过：`judge`/`answer` 均经 `ReActAgent` + `OpenAIChatModel` 执行；本地模拟 HTTP 验证契约；MCP stdio 真实握手通过 |
| Dense 充分、Linear 充分、Light 充分 | 通过：检索次数 1/2/3，回答一次（`DemoApiIntegrationTest`、`RagWorkflowTest`） |
| 全部不足、阶段上限、只检索 | 通过：无多余工具调用；不足时回答模型调用 0 次；`retrieveOnly` 只调用 Dense |
| 第三阶段证据优先与引用重排 | 通过：池 `[d1,l1]`、当前 `[g1]`、选中 `[g1,l1]`，`answerSourceIds` 可回溯 |
| 长文本、重复证据、无效编号、Judge 非法 JSON | 通过：预算截断与关键事实保留、`evidenceId` 去重、`[0]`/越界/未展示编号受控错误、非法 JSON 记为判定错误并继续 |
| 超时、错误模式、子进程异常、并发请求 | 通过：按规则继续或返回受控 502/504，进程树（含 worker）回收，数据集与证据不串请求 |

### 已通过 / 未验证（缺少资源）

- **已通过（离线真实验证）**：AgentScope 2.0.1 真实调用路径（本地模拟 OpenAI 接口）；MCP Java → Python 2.3.0 真实 stdio 握手与三种工具协议；原样复制的 4 个 MCP 脚本在缺索引/缺配置下的真实握手与错误路径；进程回收与并发；demo 与 live 的 Spring Boot 接口、页面与全部校验/状态机逻辑。
- **待实测（需要真实资源，未随仓库提供）**：真实上游 LightRAG / LinearRAG 代码与索引下的检索效果；真实模型网关的回答质量与限流行为；真实 `LIGHTRAG_PYTHON` / `LINEARRAG_PYTHON` 环境与大数据集内存表现。以上未把模拟结果当作真实检索效果。
- 可选加分项（仅 Dense 与三级级联的对比实验）需真实索引与问题集，未在本次必做范围内执行。

---

## 12. 常见故障排查

| 现象 | 排查 |
|---|---|
| `mvnw.cmd` 报找不到 Java / 版本不对 | 设置 `JAVA_HOME` 指向 JDK 21，`java -version` 确认；Wrapper 首次运行需要访问 Maven Central |
| `clean verify` 报 MCP Python 环境缺失 | 确认 `.venv-mcp\Scripts\python.exe` 存在且安装了 `mcp==2.3.0`、`python-dotenv`，或设置 `MCP_PYTHON` |
| live 返回 502 `DEPENDENCY_NOT_CONFIGURED` | 查看 `missingInfo` / `errorMessage` 中逐项缺项：模型变量、Python 变量、索引目录、`ner_results.json`、MCP 脚本等 |
| 检索超时（阶段事件 `MCP_TIMEOUT`） | 检查对应 `LIGHTRAG_*` / `LINEARRAG_*` 索引与环境；超时会关闭客户端并回收服务进程与 worker；整体 504 表示超过 `RAG_REQUEST_TIMEOUT_MS` |
| Judge 失败（`JUDGE_INVALID_JSON`/`JUDGE_INVALID_SCHEMA`/`JUDGE_TIMEOUT`） | 模型未按 JSON 输出、使用了非法编号或超时；工作流会按阶段上限继续，全部依赖失败才返回技术失败 502；可尝试 `LLM_NATIVE_STRUCTURED_OUTPUT=false` 或检查网关是否支持 `response_format` |
| 回答被拒（`ANSWER_CITATION_*`） | 模型未引用、引用了 `[0]`/越界或未展示条目；响应 `answer=null`，不会显示为已验证回答 |
| 页面显示「模拟数据（demo）」 | 当前为 demo profile；真实联调请使用 `-Dspring-boot.run.profiles=live` 并配置 `.env` |
| 端口占用 | 默认 `127.0.0.1:8081`；关闭占用进程或通过 Spring Boot 参数修改端口 |

---

## 13. 边界说明

- 唯一写入目录为 `E:\code\internship\github\agentic-rag-java`；只读参考项目 `agentic-rag-public` 未做任何修改（测试前后 `git status --short` 为空）。
- 未复制参考项目的 `.git`、真实 `.env`、索引、缓存或旧虚拟环境；新项目的虚拟环境 `.venv-mcp`、缓存目录均位于新项目内并被 `.gitignore` 忽略。
- Java 代码不依赖原项目绝对路径，不调用旧 `cli.py` / `graph.py`。
