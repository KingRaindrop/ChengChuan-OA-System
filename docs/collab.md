# 受控通信、部门资料与服务台

首轮试点遵守 [公共接口](contract.md)。所有身份来自登录会话。切换任职后，页面重建收件箱、通讯录和表单。只使用本地合成数据，禁止录入真实文件、故障凭据或其他业务秘密。

## 联调路径

1. 以产品设计部经理 `ma` 进入内部邮件，打开林知远的交接邮件。点击资料引用，在部门文档查看带明水印的预览。返回邮箱，可将原件受控转发给同为原收件人的许宁 `a2`。
2. 以 `ma` 新建邮件，收件人选林知远，密送许宁。分别登录 `a1` 和 `a2` 验证收件与独立已读。切成同一自然人的数字技术部席位 `b1`，原件和设计部文件均不可见。
3. 以 `ma` 打开服务台，在值班队列接单并标记照明恢复。以 `a1` 验收。以 `a2` 打开同一故障，应仍为待验收。数字技术部经理 `mb` 仅处理 IT 队列。试点将值班资格显式绑定到任职，不由经理角色自动推导。

## 读模型

`GET /api/v1/workspace` 的 `collab` 字段由以下部分构成。所有 ID 为字符串，时间均为 UTC ISO 8601。界面按上海时区呈现，原始正文不翻译。

| 字段 | 结构和语义 |
| --- | --- |
| `contacts` | 数组，每项 `id, name, deptName`。id 是目标任职，仅含允许单独联系的有效席位 |
| `canBcc` | 试点仅 MANAGER 和 DIRECTOR 可密送，因密送获得的权限不能跨级 |
| `messages` | 每项 `message, to, cc, bcc, forwardTargets`。后四项为任职 ID 数组。只有发件人能看密送名单。接收人只看到自己有权见的参与者 |
| `message` | `id, sender, channel, subject, contents, documentId, sourceId, createdAt, sent, unread`。sender 是发件席位。文档和来源 ID 可为空。sent 表示当前任职发出，unread 仅对应当前席位的收件记录 |
| `unread` | 当前任职可读的 IM 和邮箱未读数，供工作台使用 |
| `documents` | 当前部门可见的 `id, title, classification`。INTERNAL 为部门内部，RESTRICTED 为本部门管理岗预览专用，禁止作为附件引用 |
| `preview` | 可选的 `id, contents, watermark, expiresAt`。id 是文档 ID。成功申请后 90 秒内按当前任职返回最后一次预览，读取时重查权限 |
| `routes` | `site, category, queue`。地点为上海 A 座 3 层 SH-A03 和 B 座 8 层 SH-B08，类别 OA、VPN 为 IT，LIGHT、AC 为行政设施。queue 显示实际受理队列 |
| `tickets` | 本任职的 `id, incidentId, site, category, queue, state, createdAt, updatedAt`，主故障恢复后每份回执独立确认 |
| `incidents` | 当前值班席位尚未结案的 `id, site, category, queue, state, reports, createdAt`，reports 为聚合回执数。不含报修人、联系方式或原始业务内容 |

## 写命令

所有操作使用 `POST /api/v1/actions/{action}` 和公共 `Idempotency-Key`，成功响应的 `result` 仅含 `id`。提交后重新读取工作区。请求中未列出的字段直接拒绝，不能追加信封地址、代填发件人或自选处理人。

| action | 请求 JSON | 约束和返回的 id |
| --- | --- | --- |
| `collab.send` | `{"channel":"IM","to":["ma"],"contents":"请确认时间"}` | 仅单聊。可另填 documentId。返回消息号 |
| `collab.send` | `{"channel":"MAIL","to":["a1"],"cc":[],"bcc":["a2"],"subject":"交接","contents":"请查阅","documentId":"guide-ma"}` | cc、bcc、documentId 可省略。所有地址合计 1–100 个，to 必填，跨列表重复拒绝。主题最多 120 字符，正文最多 4000 字符。返回消息号 |
| `collab.send` | `{"channel":"MAIL","to":["a2"],"sourceId":"mail-guide"}` | 仅转寄当前席位收到的原始邮件，支持 cc、bcc。禁止传入新主题、正文或附件。返回新消息号 |
| `collab.read` | `{"id":"mail-guide"}` | 只标记本席位已读，重复处理保留首次时间。返回消息号 |
| `collab.preview` | `{"id":"guide-ma"}` | 依据当前部门和密级核权，返回预览追踪号 |
| `collab.ticket` | `{"site":"SH-B08","category":"VPN"}` | 按实际位置及类别匹配已配置队列。返回个人回执号 |
| `collab.progress` | `{"id":"INC-…","state":"PROCESSING"}` | 仅值班席位持主故障号依序执行 OPEN → PROCESSING → RESOLVED，返回主故障号 |
| `collab.confirm` | `{"id":"SR-…"}` | 仅本人在主故障恢复时可将回执置为 CLOSED，返回个人回执号 |

**通信授权。** 模块只接受目录中明确的任职 ID。逐一检查同部门同级或实线直属单跳，禁止同一自然人跨席自发。多收件人还要两两满足关系，禁止通过同一经理搭桥。资料须来自发件部门且全部收件人均处于该部门。任一地址不合法时整次失败。转寄候选仅来自原 To 或 CC，并校验原始发件人、转发人和目标之间的当前关系。不可再次转寄。原件失去读取资格时，相应转寄件也停止展示。

**工单归并。** 事务锁定地点和类别路由，将主单创建后 300 秒内同类未恢复故障聚合。每个主故障和报告席位只保留一张个人回执。不同地点独立计数。主单流转使用条件更新，普通报修人不能更改进度或查看其他人的回执。

**系统异常。** [错误卡与 IT 值班监控](pilot-05.md)复用上述接单、恢复、验收流程。诊断路由只接受 `collab.report`。普通报修表单及 `collab.ticket` 都不能指定此通道。编号经过归属校验，服务端决定接单队列。监控界面不返回报障人的姓名、工号、表单原文或异常堆栈。

## 错误和边界

| HTTP | code | 含义 |
| --- | --- | --- |
| 400 | INVALID_INPUT / UNKNOWN_ACTION | 请求字段、类型、数量或动作错误 |
| 403 | COMM_DENIED | 目标、收件人组合、转寄来源或收件记录无权使用 |
| 403 | DOC_DENIED | 文件不在可见域或禁止附送 |
| 403 | TICKET_DENIED | 无权操作当前队列或确认他人回执 |
| 409 | TICKET_CHANGED | 进度跃迁、重复验收或状态变化，请刷新后再操作 |

`CollabServiceTest` 覆盖越级与跨域地址、密送隐私、切换任职、文件预览与引用、来源失效、回执隔离和属地故障流转。

本轮采用 H2 和工作区拉取，IM 没有实时长连接。通信正文及资料为本地合成文本，未实现生产密钥托管、暗水印、文件上传、病毒扫描、内容识别、真实邮件服务器和群组。明水印包含姓名、掩码工号、席位、时间与追踪码。页面预览会在超时后隐藏，已送达浏览器的内容无法撤回。试点预览按任职记录，同一任职的并发登录共享最后一次预览。故障目录仅含两处位置及四类固定症状，无自由文本或附件。服务台仍与 OA 共用运行环境，尚无独立备用入口、值班轮换、重开或 SLA 升级。
