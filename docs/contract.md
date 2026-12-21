# 本地试点接口约定 · 05

本地服务绑定 `127.0.0.1`，所有数据均为合成样例。前后端同源，使用 JSON、camelCase 字段和大写枚举。时间戳采用 ISO 8601 UTC，试点业务日格式为 YYYY-MM-DD，时区为 Asia/Shanghai。金额用整数分，时长用整数分钟。设计基线见[架构规划](../plan.md)。

## 从浏览器到业务事务

| 入口 | 服务端处理 | 接口结果 |
| --- | --- | --- |
| `POST /api/v1/demo/session` | 启动或更换本机样例身份 | 会话、到期时间和请求号 |
| `POST /api/v1/session/switch` | 验证新旧席位同人、任职有效，作废旧会话 | 为新任职签发新会话 |
| `GET /api/v1/workspace` | 按会话重新解析人员和任职，使用可重复读事务组合视图 | 普通席位返回 `actor, seats, tasks, time, finance, collab, calendar, seal, overtime, overtimeAlerts, governance, serverTime, demoActors`。内审席独立返回 `actor, auditSeals, serverTime, demoActors` |
| `POST /api/v1/seal/evidence` | 仅独立内审席可访问，按法人分部核对完整链后再筛选 | 本地事件 JSON，不含文档正文。每次导出单独记录 |
| `GET /api/v1/support/monitor` | 每次校验专用队列和当前值班授权，成功访问也写审计 | `windowMinutes, generatedAt, total, alerts, groups, reports`。最近 15 分钟按模块、状态、错误码分组。另列本法人分部最近 50 条报障 |
| `GET /api/v1/support/mine` | 按当前任职与权限范围摘要查询 | 仅返回本人的诊断工单 `tickets[{id,state,createdAt}]`，未验收优先，最多 50 条 |
| `POST /api/v1/actions/collab.report` | 当前任职提交 24 小时内的服务端请求编号，或带固定症状枚举的本机编号 | `result.id` 为个人 SR 号。须携带命令幂等键，报障重试不重执原业务 |
| `POST /api/v1/actions/support.confirm` | 仅接受 `{"id":"SR-…"}`，复核诊断归属与主单状态 | 本人验收已恢复的诊断工单。独立职能席可使用，不授予普通协作权限 |
| `POST /api/v1/actions/{action}` | 校验请求键、锁定有效会话和当前身份、执行模块命令并记账 | 成功返回 `ok, requestId, replayed, result`，result 只含业务 ID。成功后前端重新读取工作区 |

`LocalBoundary` 负责主机、来源和安全响应头。`ApiController` 处理传输层和业务错误。`WorkspaceService` 统一执行会话校验、命令幂等、事务审计和事件登记。`Directory` 返回权威任职，前端提供的身份、部门和额度不能覆盖服务端判定。

| 命令空间 | 实现与建表 | 用户界面 | 向其他模块提供的信息 |
| --- | --- | --- | --- |
| time.* | TimeService、time.sql | TimePanel | 打卡状态、可用分钟、直属成员在岗状态、请假待办、核准休假时段 |
| finance.* | FinanceService、finance.sql | FinancePanel | 按任职过滤的单据、分为单位的部门预算和审批权限 |
| collab.* | CollabService、CollabDesk、collab.sql | CollabPanel | 可联系对象、未读计数、限时预览、回执及值班队列 |
| calendar.* | ScheduleService、schedule.sql | Schedule | 当前任职的个人事项和本人的核准休假。休假只读，不能从日程撤销 |
| seal.* | SealRegistry、SealService、SealJournal、SealPermit、SealLoanMonitor 和 seal*.sql | SealPanel、Tasks、SealAudit | 当前台账、受控用印工作流、一次性许可及脱敏审计 |

## 合成身份及权限

应用只接受来自 `127.0.0.1` 的本地请求，服务启动时校验绑定地址。Host 限本机，存在 Origin 时须与本机 HTTP 地址匹配。带 Forwarded、X-Forwarded-* 或 X-Real-IP 的请求直接拒绝。试点不支持反向代理部署。

`oa_demo_assignment` 将演示权限绑定到任职、自然人、工号和角色。只有启用且显式列出的样例出现在演示菜单，新增目录记录不会自动获得访问权限。本人切岗还要检查目标任职的演示资格。千人测试的额外授权仅存在于临时库，菜单不展示这些模拟身份。

| 工号与自然人 | 任职 ID | 可验证的关系 |
| --- | --- | --- |
| SH01351 林知远 p1 | a1、b1 | 产品设计部 A 与数字技术部 B 共享一人，分别汇报给 ma 和 mb |
| SH01352 沈清和 p2 | ma | 产品设计部经理，默认进入此席位，有四条初始待办，另承担合成的设施值班 |
| SH01353 江屿 p3 | mb | 数字技术部经理，另承担合成的 IT 值班 |
| SH01354 周岚 p4 | dir | 上海分部总管，直属下级是 ma 和 mb |
| SH01355 许宁 p5 | a2 | 产品设计部员工，汇报给 ma，保管 A 部门章与公章 |
| SH01356 陆明 p6 | b2 | 数字技术部员工，汇报给 mb，保管 B 部门章 |
| SH01357 方谨 p7 | aud | 独立印控内审席，仅查事件，不能执行通用业务命令 |
| SH01358 顾安 p8 | hr | 异常工时复核、双岗绩效封存和人员冻结 |
| SH01359 徐望 p9 | finance | 仅合同财务会签 |
| SH01360 唐宁 p10 | legal | 仅合同法务审修 |

试点法人为 e1、分部为 sh。`oa_person` 以 person_id 对应一个唯一演示工号，`oa_assignment` 绑定人员、部门、角色与直属上级的任职 ID，`oa_dept` 保存分部和法人。仅实施当前绑定，历史换号和人事生效事件详见[目标主数据设计](../plan.md#s3-1)。

- 身份返回值由 [Actor.java](../server/src/main/java/com/group/oa/Actor.java) 定义，人员及任职标识分别为 personId、assignmentId。managerId 指向上级任职。当前角色为 EMPLOYEE、MANAGER 或 DIRECTOR。独立内审席角色 AUDITOR、HR、FINANCE、LEGAL 不进入普通通信目录。
- 共用 [Task.java](../server/src/main/java/com/group/oa/Task.java) 表达 LEAVE、PURCHASE、EXPENSE、SEAL、OVERTIME 五类单据。状态包括 PENDING、APPROVED、REJECTED、WITHDRAWN。请假仅共享核准所需的时段和状态，不含隐私事由。前端映射见 [shared.ts](../web/src/shared.ts) 和 [api.ts](../web/src/api.ts)。
- `time.decide`、`finance.decide` 与 `seal.decide` 使用同形请求 `{"id":"业务单号","decision":"APPROVE"}`。decision 可为 APPROVE、REJECT、WITHDRAW。本人撤回和审批人签批分别核权。
- 统一建表顺序见 [application.properties](../server/src/main/resources/application.properties)。首次启动通过 `PilotData` 在同一事务写入人员、授权、账本与示例数据。初始化标识在 `oa_seed` 中，应用重启不重复生成样例。

## 会话、幂等与失败处理

- 登录和切岗只接受单个 `assignmentId` 字段，重复键、额外字段和尾随 JSON 均返回 400。会话发放时记录人员、工号、任职、部门、角色、直属上级、分部及法人范围摘要。读取工作台、执行动作和内审导出前都要复验。范围不符、任职失效或缺少旧版摘要返回 401，未经授权的新登录或切岗返回 403。
- `oa_command` 独立保存提交时的范围摘要。范围变化或旧回执缺少摘要时，原键保持占用并返回 409 KEY_CONFLICT，既不重复记账也不返回旧结果。升级时先核对未确认单据。成功状态码缺少完整回执时，页面将结果视为未知，保留原键供同页原参数重试。
- 会话到期时清除工作台和搜索状态。已离开页面的预览结果、过时的刷新和上一次身份的内审下载不再覆盖当前页面。

- 登录接口 `POST /api/v1/demo/session` 与任职切换接口 `POST /api/v1/session/switch` 均提交 `{"assignmentId":"a1"}`，返回 `token, expiresAt, requestId`。后者要求新旧任职归同人。工作区请求通过 `Authorization: Bearer <token>` 传递会话。四小时后到期，同会话换席立即撤旧令牌。试点允许本机切换任意样例用户，禁止作为生产身份验证。
- 业务命令的 `Idempotency-Key` 为 12–96 位字母、数字、下划线或连字符。相同工号与任职下保持同一动作名和 JSON 字段顺序重试，重放时 `replayed=true`，同键异参返回 409 KEY_CONFLICT。不确定的同页请求由前端保留原键，刷新浏览器不保留重试键，先核对已有单据。业务防重仍须独立执行。
- `own` 由服务端按申请人归属产生。它和 `canDecide`、`canWithdraw` 分别驱动三类审批列表与可用动作，已办结的个人单据也会显示。财务按任职隔离，休假按自然人共享自己的时间记录。日程只拼接本人已批准的休假，个人事项按任职区分。
- 工作台用同一只读快照返回用户有权操作的业务模块，TypeScript 以工作台快照区分普通、HR、财务法务和内审视图。写成功后刷新，平时每 30 秒或页面重新可见时复查。处理中的旧请求由序号丢弃。成功的业务命令事务同时提交业务、最小回执、审计和待发事件。业务授权拒绝另记审计，重试不重复发事件。待发事件只关联审计 ID，未接外部代理。使用者提交的正文、金额、票号均不进入通用审计。
- 接口错误仅返回 `{code, requestId}`，服务端签发的请求号与 `X-Request-Id` 一致。断连、网关异常和回执缺失时使用独立本机编号，提示先核查结果。详见[异常与工单约定](pilot-05.md)。业务动作对照 [考勤](time.md)、[日程](schedule.md)、[费用与采购](finance.md)、[通信与工单](collab.md)、[印控](seal.md)。

## 加班和集团服务

普通业务视图增加 overtime、overtimeAlerts 和 governance。HR 只返回受限工时及治理内容，财务与法务只读授权合同。印控内审继续使用四个独立顶层字段。演示身份列表只用于本机模拟，生产不可开放。更换身份时重新拉取当前任职数据。

审批中心沿用 Task 处理加班，集团服务由本岗授权项目和动作驱动，详见[加班接口](overtime.md)及[集团服务](governance.md)。所有写命令均在工作区事务内调用，触发器与监视任务另记系统事件。主题切换仅改变客户端样式，不改变任职、权限代次或业务审计。

## 外观偏好与缓存

- [首屏脚本](../web/public/appearance-init.js)在业务入口之前读取经校验的 `light`、`dark` 或 `system` 和语言枚举。在 `html` 上分开设置 `data-theme-mode`（选择）与 `data-theme`（实际配色）。[顶栏控件](../web/src/theme.tsx)和同页审批、通信面板共享该状态。跨标签页只同步当前账户的偏好，禁用存储时在当前页面临时使用。
- [设计令牌](../web/src/tokens.css)定义表面、文字、交互、告警、图表和纸面色。业务组件只引用语义变量。[文档样式](../web/src/document-theme.css)独立固定纸面、字色、印章标色和可见水印留白。邮件和 IM 只接受可用的纯文本粘贴内容。
- 主题切换不请求接口，不刷新工作区。[本机边界](../server/src/main/java/com/group/oa/LocalBoundary.java)只给带内容指纹的静态资源一年强缓存。入口脚本重新验证，业务 API 使用 `no-store`。跨域框架嵌入继续受限。原生移动容器、Flowable 设计器、实时 BI 与文档引擎的验收要求见[第 7.19–7.21 节](../plan.md#s7-19)。
