# 集团治理与开放平台 · 第 17 到 24 项实施计划

第 16 项之后按本次补充次序连续编号，12、14、15 保持空号。先明确授权边界、交易接口和验收用例，再并行开发。线上目标见架构规划第 3、4、6 章。本机试点只使用合成信息，严禁接入门禁、银行、电子签名、真实账号或外部系统。

| 编号 | 设计及试点重点 | 前置与边界 |
| --- | --- | --- |
| 17 固定资产与办公物资 | 法人和位置建卡、绑定工号、申请领用及归还验收、报修，随岗转移和离职检查 | 采购批准不等于入库。资产来源须有验收事件，维修交原服务台。未验收拦截交接与终薪常规流程，停权不等候 |
| 18 合同 | 范本、相对方风险、业务和财务会签、法务复核、定版关联用印、履约付款限额 | 试点展示内部会签和定稿核对，正式签章需真实合格证书和签署角色 |
| 19 公文督办 | 按法人和年度编号，授权定向下发，唯一回执与督办验收 | 任职和密级双重筛选，重复确认不能产生多条回执 |
| 20 绩效 | 双任职经理各自评分，按冻结权重校准封存，交接检查 | 不给经理读取另一部门评分，薪酬只收封存结果 |
| 21 门户和分析 | 按岗配置首页和统一处理入口，展示按域筛选的离线指标样本 | 分析禁止回查交易库，生产须接入受控只读分析区 |
| 22 合规 | 协议版本、签收、考试与高密资料复验，整改后再授权 | 先核原权限，再叠加签收和考试，不扩大原本的数据范围 |
| 23 行政 | 来访与接待审批、用车冲突和归还，核销引用 | 入园权限、真实门禁及车辆结费仅在生产对接后启用 |
| 24 身份与平台 | 终身人员标识、冻结与本地会话撤销、应用白名单和最小字段事件 | 正式 SSO、外部投递和异地确认需单独验收。ERP 负责总账，WMS/MES 保留库存和生产事实 |

## 试点接口

- 普通席位、财务、法务及 HR 工作台增加 `governance:{entries:GovEntry[],layout:string[]}`。内审席不增加字段。前端只渲染已授权条目和按钮，命令逐次校验。每条使用业务模块固定编码 ASSET / CONTRACT / DISPATCH / PERFORMANCE / PORTAL / COMPLIANCE / ADMIN / ACCESS。标题与描述为业务原文，功能标签和操作按钮提供三语。禁止传输无权查看的数据或完整密文。
- Java 包内共用 `GovEntry(String module,String id,String title,String detail,String state,boolean todo,List<GovEntry.Action> actions)`。动作由工厂 `GovEntry.act(String code,String cn,String tw,String en,GovEntry.Field... fields)` 和输入 `GovEntry.field(String key,String cn,String tw,String en,String type)` 创建。客户端 action = {code,cn,tw,en,fields}，field = {key,cn,tw,en,type}，类型 text、number、date、datetime-local。固定命令 `POST /api/v1/actions/{code}`，payload = {id, ...fields}，number 传整数，其他传字符串。返回业务 {id}。通用重试/审计/发件箱同事务。status 使用统一枚举 OPEN / PENDING / ACTIVE / BLOCKED / DONE / CLOSED。拒绝 FORBIDDEN、INVALID_INPUT、CONFLICT。
- `PeopleGovernance(JdbcTemplate,Directory,Clock,CollabService)` 负责 ASSET、PERFORMANCE、离职冻结解约，动作前缀 people.，资源 people.sql。 `RecordsGovernance(JdbcTemplate,Directory,Clock,SealService)` 负责 CONTRACT、DISPATCH，前缀 records.，资源 records.sql。二者均提供 `void seed()`、`List<GovEntry> view(Actor actor)`、`Object command(Actor actor,String action,JsonNode body)`。主控负责余项、公共入口、前后端契约及验收。初始化在 overtime 后，并复用已有 a1、b1、ma、mb、dir、a2、b2、hr，新增角色由主控统一接入。
- 对照验收以双岗离职、回执风暴和 BI 隔离为主。新增合成场景不能影响旧的四张预置单、双岗隔离和年假核销，也不能把旧账回填为已签收、已考试。

## 已接通的本地动作

资产库存由 `people_asset_site` 按法人、分部和部门映射到一个或多个站点。04 首次启动为 A、B 样例部门补齐站点，重启不重新授予已撤销的映射。无映射时仍可进入工作台、查看和归还本人本岗已领设备，无法读取库存、领用或调拨。跨岗调拨要求目标任职和地点明确，多个候选不能自动代选。

| 领域 | 命令与输入 | 校验 |
| --- | --- | --- |
| 资产与人员 | people.card、claim、issue、transfer、move、repair、returnAsset、accept，均以同一前缀调用。个人评分使用 people.score 的 id 和 score。HR 使用 people.archive、people.freeze 和 people.clear | FA-001 在林知远名下。冻结要求核对工号 SH01351，停用两岗并删除两岗会话。两侧评分与设备归还分别核验，常规交接不触发支付 |
| 合同与公文 | records.create、approve、rework、revise、link、confirm、inspect、payment 处理合同。draft、issue、receipt、report、remind 和 accept 处理公文 | 业务、财务及法务各自确认后才允许核对定稿。样本付款只是登记。公文回执按签发版本和任职区分 |
| 门户与合规 | gov.toggle 的 id 为 team 或 schedule。gov.sign 和 gov.exam 使用本岗当前条目 id，测验 answer 传 A 或 B | 通过资格保留 90 天，限每小时 3 次。文本变更必须新建版本。当前只约束受限复盘文档，不能提升普通员工的基础权限 |
| 行政 | gov.book 统一传 id、start、end。VISIT 加 visitor 和 zone，CAR 加 purpose，HOST 加 amountCents 及 gift。后续为 withdraw、authorize、reject、enter、exit、returnCar、hosted、expense | 所有时间按上海当地时间，里程 km 为本次公里数。费用传分及 invoiceNo，复用财务冻结和防重。关联报销撤回释放预算及票号，原预约无自助重报 |
| 应用 | gov.disable、gov.enable、gov.probe 的 id 均为 ERP-LAB | 本机只登记 voucher.ready 的 entity、reference 两个字段，无密钥下发、真实网关或出站网络 |

本机运行包用虚构数据，默认按本地文件落库。高密字段加密、正式签收、跨系统注销、域外回执、OLAP 与设备动作只在目标方案中。无全网停权或真实资产交付承诺。
