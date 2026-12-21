# 第 16 项 · 加班管理实施计划与试点契约

试点 04 按当前任职的政策时区界定月份，在该月内跨岗位汇总自然人的占用时段。缺失或无效的政策会限制新增加班申请，其他工作台功能仍可用。撤销 HR 加班复核授权后，该岗位不再获取待复核记录，也不能执行复核，其他人事职责仍按各自授权处理。

本轮采用上海分部合成数据。生产目标按国家、地区、法人、工时制、岗位职级、工作日历与实际排班确定规则。变更发布前须由属地 HR 和法务逐一校准。示例值不构成任何地区的合规结论。

## 实施顺序与边界

1. 按任职发起，服务端把每项申请固定在实际任职、自然人、成本部门和政策版本。个人预申请为默认，P0 应急补单须核对参与关系并提级，部门批量申请逐人独立审批。借调换岗不转移单据。
2. 统一在自然人的 time_account 行锁下，对占用时段和日、周、月分钟数进行检查。批准、核验、释放和结算遵循同一锁序。跨部门只共享风控汇总，其他部门不可读取原单。排班、当地日期和时区按时间片处理，按打卡与批准区间的交集核验，异常交独立人员复核。
3. 仅核验有效的工时能结算。每单唯一去向，转调休新增独立调休批次，计薪写入待核算项。锁期与结算竞争时，使用同一数据库行串行定期。逾期项进入开放期并保留原工作日期。试点不发薪、不接真实终端或外勤系统。
4. 贯通审批、考勤、费用归属、服务台和多语言页面。验证跨部门并发、打卡缺失、时段跨日、调休与薪资竞争、月末关账和旧库升级。完成后更新架构评审稿、介绍 PDF、验证记录和本地包。

## 端到端契约

普通工作台增加 `overtime`，内审工作台不变。时间输入为带偏移的 ISO 8601 时间戳，服务端归一到 UTC。工时用整数分钟，示例倍率用千分数。写入共用会话、重试键、审计和事务发件箱。下列字段以外的请求字段拒绝。

| 动作 | 请求及效果 |
| --- | --- |
| overtime.apply | {mode,start,end,reason,sourceId?,seats?}。PLAN 为本人预申请，EMERGENCY 为已结束 72 小时内且具备 P0 参与记录的补单，BATCH 由经理为本部门直管人员提交，seats 为任职 ID 数组。按人拆单，试点批次整体校验 |
| overtime.decide | {id,decision}。APPROVE / REJECT / WITHDRAW。任务 kind=OVERTIME，进度 MANAGER 或 DIRECTOR。主管代发批次由独立总管审批 |
| overtime.verify | {id}。服务端重读打卡证据，结束后自动核验或发起复核，不接受前端自报时长 |
| overtime.review | {id,decision,reason}。ACCEPT 仅限有证据的有效交集，VOID 保留例外及处置意见，不清除实际工时 |
| overtime.settle | {id,destination}。本人选择 COMP 或 PAY。强制计薪的时段不能转休。结果为调休入账或锁定计薪输入 |
| overtime.close | {period}。获授权总管按 YYYY-MM 关闭上海示例考勤月，顺序关账。不会调用外部服务 |

```ts
type OvertimeView = {
  zone:string; today:string; openPeriod:string; canClose:boolean; canApply:boolean
  members:{id:string;name:string}[]; sources:{id:string;label:string}[]
  monthMinutes:number; monthCap:number; compMinutes:number
  records:{id:string;name:string;deptName:string;reason:string;start:string;end:string
    mode:string;stage:string;progress:string;requestedMinutes:number;verifiedMinutes:number
    flags:string[];period:string|null;sourceId:string|null;canVerify:boolean;canReview:boolean
    canSettle:boolean;canComp:boolean;canPay:boolean
    parts:{day:string;kind:string;minutes:number;rateMilli:number}[]}[]
}
```

状态码 PENDING / WAIT_VERIFY / REVIEW / READY / COMP / PAY / VOID / REJECTED / WITHDRAWN。日类型 WORK / REST / HOLIDAY。试点的审批意见和页面可用操作最终均由后端复核。

## 后端协作接口

- `OvertimeService` 负责申请、审批、核验及工作台，提供 `Object command(Actor,String,JsonNode)` 和 `Object workspace(Actor,List<Task>)`。其资源为 overtime.sql，主表 `ot_request(id, person_id, assignment_id, dept_id, start_at, end_at, stage, ...)`，各 ID 均 VARCHAR(96)，时刻 TIMESTAMP WITH TIME ZONE。初始样本不增加原有四个待办。
- `OvertimeRules(JdbcTemplate,Clock)` 负责策略、打卡、上限及分片。资源 overtime-policy.sql。提供 `void seed()`、`Plan plan(Actor worker,Instant start,Instant end)`、`void reserve(String id,Actor worker,Plan plan)`、`void release(String id)`、`Check verify(String id,Actor worker,Instant start,Instant end)`、`void confirm(String id)`、`List<Part> parts(String id)`、`int monthMinutes(String personId)`、`int monthCap(Actor)`、`ZoneId zone(Actor)`。内部公开 record Part(LocalDate day,String kind,int minutes,int rateMilli), Plan(int minutes,boolean canComp,boolean canPay,List<String> flags,List<Part> parts), Check(int minutes,List<String> flags)。reserve 保存计划及占用，verify 存实测，confirm 使 parts 和风控计数改用核验值。保留异常证据，所有冲突拒绝。
- `OvertimeLedger(JdbcTemplate,Clock,OvertimeRules)` 负责示例数据、工单关联、归属成本、调休、薪资输入和结期。资源 overtime-ledger.sql。提供 `void seed()`、`String openPeriod()`、`boolean canClose(Actor)`、`int compMinutes(String personId)`、`String period(String id)`（无则 null）、`List<Map<String,String>> sources(Actor)`、`void requireSource(Actor worker,String id,Instant start,Instant end)`、`void hold(String id,String dept,int minutes)`、`void release(String id)`、`void settle(String id,Actor worker,String destination,int minutes)`、`Object close(Actor,JsonNode)`。settle 自行条件更新 READY 为 COMP/PAY，调用方先验本人本岗、策略及实际分钟。close 由工作台直接分派。
- 数据库锁顺序为自然人 time_account（批量时按 person_id 排序）、单据、规则、账期、成本中心。模块均加入公共命令事务。关账只锁账期，不反向锁业务行。SQL 顺序为基础模块、overtime.sql、overtime-policy.sql、overtime-ledger.sql。旧库初始化顺序为基础模块、规则、账本、业务。
