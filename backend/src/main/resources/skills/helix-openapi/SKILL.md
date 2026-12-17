---
name: helix-openapi
description: 维护 Helix 对外 OpenAPI 的调用指南，覆盖查询 issue 列表、给已有 issue 调度新目标、查询与回复人机确认、新建提案、把请求交给主 agent 并持续查看状态共八个接口的使用时机与调用方式。适用于需要通过 HTTP API 查看 Helix issue 状态、推进 agent 调度、处理人机确认、创建需求与缺陷提案或把一句话交给服务端主 agent 的场景，所有请求需携带 Bearer 认证令牌，完整字段定义以 references/openapi.json 为准。
---

# Helix 对外 OpenAPI 使用指南

本文说明 Helix 对外暴露的全部八个 HTTP 接口：什么时候选哪个接口、怎么调用、成功后看返回里的哪个字段。所有接口的完整请求与响应字段定义见 [references/openapi.json](references/openapi.json)，以该文件为准；带完整请求体的调用示例见 [references/调用示例.md](references/调用示例.md)。

## 认证与基址

- 基址：Helix 站点自己的 origin，下文给出的路径直接拼接在 origin 之后。
- 认证：每个请求都要带请求头 `Authorization: Bearer <HELIX_MCP_TOKEN>`。`<HELIX_MCP_TOKEN>` 只是令牌占位符，不要写入任何真实令牌。
- 令牌不正确或未配置时返回 `401`。

## 先选接口

按当前意图选择：

| 当前意图 | 应选接口 |
| --- | --- |
| 先看有哪些 issue、按状态筛选 | `GET /api/open/issues` |
| issue 已存在，要给它一轮新目标 | `POST /api/open/issues/{issue}/goal` |
| 想知道 issue 是否在等人确认、要确认的内容是什么 | `GET /api/open/issues/{issue}/hitl` |
| 已确认在等人回复，要提交回复 | `POST /api/open/issues/{issue}/hitl` |
| 还没有 issue，要新建需求或缺陷提案 | `POST /api/open/proposals` |
| 要把一句话交给服务端主 agent | `POST /api/open/agent` |
| 已经发起，要看主 agent 做到哪一步、结果是什么 | `GET /api/open/agent/{id}` |
| 已经发起，要一直盯着主 agent 直到结束 | `GET /api/open/agent/{id}/stream` |

两条边界，调用前先自查：

- 已有 issue 要推进时，用调度目标接口，不要重复创建提案。
- 人机确认必须先用 GET 查到 `hitl` 为真，再 POST 回复；`hitl` 为假时 POST 不会被接受。

## 1. 查询 issue 列表

- 方法与路径：`GET /api/open/issues`
- 查询参数：
  - `state` 可选，取值 `opened`、`closed`、`all`，不传默认 `opened`。
  - `limit` 可选，取值 1 到 100，不传默认 50。
- 返回：`{ "issues": [ { "issue", "title", "state", "author", "labels", "url" } ] }`
- 成功后看 `issues` 数组：`issue` 是编号，`state` 是状态，`url` 可跳转到 GitLab。
- 使用时机：在决定调度目标或处理人机确认之前，先了解当前有哪些 issue、按状态过滤后再行动。

## 2. 给已有 issue 调度新目标

- 方法与路径：`POST /api/open/issues/{issue}/goal`
- 路径参数：`issue` 是 GitLab issue 编号，必须是正整数。
- 请求体：`{ "goal": "这一轮要达成的目标" }`，`goal` 必填、不能为空。
- 返回：`{ "issue", "goal", "phase", "note" }`，成功后看 `phase` 和 `note` 了解当前所处阶段。
- 行为：调用后该 issue 会被打上托管，manager 会执行一轮。
- 使用时机：issue 已经存在，需要给它一轮新目标时。不要用这个接口新建提案。

## 3. 查询人机确认状态

- 方法与路径：`GET /api/open/issues/{issue}/hitl`
- 返回：`{ "issue", "hitl", "phase", "note", "ask", "agents" }`
  - `hitl` 为真表示这张 issue 里的 agent 正在等人确认。
  - `ask` 是 manager 提出的确认内容，没在等确认时为空。
  - `agents` 是 agent 列表，每项含 `name`、`tag`、`assigned`、`alive`。
- 使用时机：准备回复之前先调这个接口，确认确实在等人确认，并拿到要确认的具体内容。

## 4. 回复人机确认

- 方法与路径：`POST /api/open/issues/{issue}/hitl`
- 请求体：`{ "reply": "对这次确认的回复" }`，`reply` 必填、不能为空。
- 返回：`{ "issue", "reply", "phase", "note" }`
- 行为：回复会交给 manager 继续执行。只有在正在等人确认时才接受该请求。
- 使用时机：GET 查到 `hitl` 为真之后。`hitl` 为假时不要调用这个接口。

## 5. 新建提案

- 方法与路径：`POST /api/open/proposals`
- 请求体：`{ "kind", "title", "fields" }`
  - `kind` 只能是 `feature` 或 `bug`。
  - `title` 是一句话标题。
  - `fields` 的键必须是下列中文键名，且每一项都要写，缺字段返回 `400`：
    - `kind` 为 `feature` 时：`背景`、`核心用户故事`、`业务交互流程`、`做什么`、`怎么做`、`预期效果`、`交互边界`
    - `kind` 为 `bug` 时：`复现步骤`、`期望行为`、`实际行为`、`环境`、`影响面`
- 返回：`{ "issue", "kind", "url" }`，成功后用返回的 `issue` 编号和 `url` 跟踪新建出来的 issue。
- 行为：创建提案后交给 proposal 写出详细方案。
- 使用时机：还没有 issue，要新建需求或缺陷时。已有 issue 要推进时改用调度目标接口，不要再建一张。

## 6. 交给主 agent

- 方法与路径：`POST /api/open/agent`
- 请求体：`{ "text": "交给主 agent 的一句话" }`，`text` 必填、不能为空。
- 返回：`{ "id", "status", "text", "tools" }`。调用立刻返回，不等待主 agent 做完。
- 成功后先记下 `id`。刚发起时 `status` 是 `running`。
- 使用时机：要让服务端的主 agent 处理一件事，并且准备随后查看进度或结果。

## 7. 查看主 agent 状态和结果

- 方法与路径：`GET /api/open/agent/{id}`
- 路径参数：`id` 是发起时返回的请求编号。
- 返回：`{ "id", "status", "text", "tools" }`
  - `status` 为 `running` 时还在做，`text` 是目前已经写出的回复，过一会再查。
  - `status` 为 `done` 时 `text` 是结果。
  - `status` 为 `failed` 时 `text` 是原因。
- `tools` 每一项有 `name` 和 `status`，是主 agent 委托出去的 agent。
- 使用时机：发起之后反复查询，直到 `status` 不再是 `running`。

## 8. 盯着主 agent

- 方法与路径：`GET /api/open/agent/{id}/stream`
- 响应是 `text/event-stream`。事件有 `snapshot`、`text`、`tool`、`done`。`done` 之后这条流结束。
- 使用时机：不想自己轮询时，开着这条流直到 `done`。只想偶尔看一眼时用上一节的 GET。

## 字段全量参考

本文只写使用时机和调用方式，不罗列全部字段。每个接口完整的请求参数、请求体与响应字段定义，一律以 [references/openapi.json](references/openapi.json) 为准。
