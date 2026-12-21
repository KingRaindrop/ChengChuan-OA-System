# 澄川办公 · ChengChuan OA

澄川办公是一套面向多分部、多部门集团的协同办公系统。员工可以在一个工作台办请假、报销和采购，经理可以审批单据、查看团队出勤，HR、财务、法务和内审人员各自处理获授权的事项。

[系统特色](#系统特色) · [功能总览](#功能总览) · [快速启动](#快速启动) · [双岗请假演示](#先体验一次双部门请假) · [集团版规划](#集团版规划)

[产品介绍 PDF](output/pdf/澄川办公-集团OA产品介绍.pdf) · [架构规划](plan.md) · [技术栈与部署](docs/deployment.md) · [试点 05 异常反馈与验证](docs/pilot-05.md)

> [!IMPORTANT]
> **当前版本为本地试点 05。** 仅供回环地址和合成数据演示。能访问本机端口的人可以切换演示身份。请勿开放公网、转发端口、录入真实员工资料或用于正式签章和付款。

## 系统特色

- **一人多岗，资料按岗隔离。** 同一员工可以在产品设计部和数字技术部之间切换。收件箱、部门文档和个人提醒随任职切换，考勤与假期余额则由本人共用。
- **一张假单，两边会签。** 双岗员工只需申请一次。两位经理都同意后，员工在两个岗位的日程中都能看到休假，额度只扣一次。任一方驳回，系统按原批次解冻额度。
- **抄送和转发也受权限限制。** 服务端逐一检查收件人、抄送、密送和转发来源。只要有一人越权，整封邮件就会被拦截。员工也不能把部门资料发给自己的另一岗位。
- **报销防重复，采购防拆单。** 同一张模拟票据换岗后仍无法重复报销。同一项目拆成多笔采购时，系统按合计金额确定审批层级。经理本人发起的采购须由有权限的上级审批。
- **用印前核对终审正文。** 保管人执行模拟用印时，系统再次核对定稿和一次性许可。正文变更会阻止执行，独立内审人员可核验记录，无权查阅正文。
- **遇到错误可以直接报障。** 复制错误编号或点击“报给 IT”，无需粘贴截图或表单。系统按类别合并故障，保留个人回执。值班人员能在服务台查看异常分组、告警和处理进度。
- **三语界面与深浅主题。** Material Design 3 风格的工作台支持简体中文、繁体中文（台湾及香港）和英语，可切换浅色、暗色或跟随系统。暗色模式下，文档仍以白底纸面展示并保留可见水印。

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="output/preview/theme-dark.png">
  <img alt="澄川办公桌面工作台，展示快捷入口、审批待办和当日日程" src="output/preview/desktop.png" width="100%">
</picture>

[浅色桌面](output/preview/desktop.png) · [暗色桌面](output/preview/theme-dark.png) · [移动端布局](output/preview/theme-mobile.png) · [带水印的文档预览](output/preview/theme-paper.png)

## 功能总览

下表按试点界面的入口整理。首次启动使用上海分部的样例数据，可从右上角切换[演示身份](docs/contract.md#合成身份及权限)，查看不同岗位能看到的内容和可执行的操作。

### 日常办公

| 功能入口 | 在本地可以办理的事项 |
| --- | --- |
| [工作台](docs/contract.md)与[我的日程](docs/schedule.md) | 查看待办、未读消息、年假余额和团队动态，添加个人提醒，查看已批准的休假 |
| [审批中心](docs/contract.md) | 集中处理请假、加班、报销、采购和用印，按“待我审批”“我发起的”“已处理”跟踪进度 |
| [考勤休假](docs/time.md) | 签到签退、查看直属成员在岗状态、申请半天或全天休假。优先冻结先到期的额度，撤回后释放 |
| [加班管理](docs/overtime.md) | 个人预申请、部门批量申请、P0 应急补单。按打卡核验工时，跨岗检查重叠与上限，同一笔工时只能转调休或登记为待计薪项 |
| [费控采购](docs/finance.md) | 提交办公费报销和采购申请，共用部门预算。报销获批后核销，采购获批后保留冻结，驳回或撤回后释放 |
| [即时消息与内部邮件](docs/collab.md) | 发送单聊消息和内部邮件，查看未读状态，按同部门同级或直属上下级关系限制收发与转寄 |
| [部门文档](docs/collab.md) | 按任职和密级查看样例资料，申请 90 秒带水印预览。受限文档须复验签收和考试资格，禁止随信附送 |
| [服务台](docs/collab.md) | 报告 OA、VPN、照明或空调故障，按地点和类别分派给 IT 或行政。同一故障合并处理，每位报修人独立验收 |
| [异常反馈与 IT 值班监控](docs/pilot-05.md) | 错误、警告、提示、成功四级反馈。服务端请求号可关联审计，本机异常另行标识。切换到江屿的服务台查看最近 15 分钟的告警，按编号查询最近 50 条上报 |
| [印控管理](docs/seal.md) | 申请印章台账变更、模拟现场用印和外借归还，跟踪逾期、差异处置与审计记录 |

### 集团服务

进入[集团服务](docs/governance.md)后，可按业务类别筛选，也可通过“统一待办”查看当前岗位需要处理的事项。

| 功能入口 | 在本地可以办理的事项 |
| --- | --- |
| 资产物资 | 按样例验收记录建卡，办理领用、跨岗移交、报修、归还与验收 |
| 合同管理 | 选择范本和相对方，完成业务与财务会签、法务退修、定稿与用印核对，登记履约验收和模拟付款 |
| 公文督办 | 拟稿、签发、按法人和年度编号，向指定岗位发送公文，跟踪已读回执、催办、反馈与验收 |
| 绩效考核 | 两位经理独立评分，HR 按样例权重 60% 和 40% 汇总并封存，双方经理看不到对方的评分 |
| 门户分析 | 显示或隐藏团队与日程组件，按岗位查看部门或分部的离线指标样例 |
| 合规培训 | 签收指定版本的制度、完成保密测验，复核受限资料的访问资格 |
| 行政服务 | 办理访客进出、车辆预约与归还，检查用车冲突，登记商务接待、礼品和关联报销 |
| 身份与平台 | HR 冻结账号后立即撤销两岗本地会话，交接时另查设备归还和绩效封存。**冻结在当前试点库内不可撤销**。分部总管可暂停或恢复示例 ERP 应用并验证允许传递的字段 |

## 快速启动

已克隆仓库时，从依赖安装命令开始。建议使用 Node.js 24 和 JDK 17 或 21，确保 `java`、`javac` 和 `npm` 可用。仓库自带 Gradle Wrapper，首次构建需要访问 npm、Gradle 和 Maven Central 或对应镜像。若已设置 `JAVA_HOME`，请将它指向有效的 JDK 目录。

### Windows PowerShell

```powershell
git clone https://github.com/KingRaindrop/ChengChuan-OA-System.git
Set-Location ChengChuan-OA-System
npm.cmd ci --prefix web --ignore-scripts --no-fund --no-audit
npm.cmd run build --prefix web
.\server\gradlew.bat -p server test installDist distZip
.\server\build\install\oas-pilot\Start-OA.cmd
```

### macOS 与 Linux

```sh
git clone https://github.com/KingRaindrop/ChengChuan-OA-System.git
cd ChengChuan-OA-System
npm ci --prefix web --ignore-scripts --no-fund --no-audit
npm run build --prefix web
./server/gradlew -p server test installDist distZip
cd server/build/install/oas-pilot
java -cp "lib/*" com.group.oa.OaApplication --server.address=127.0.0.1 --server.port=18080
```

看到 `Started OaApplication` 后，打开 [本机工作台](http://127.0.0.1:18080/)。全新库默认进入产品设计部经理沈清和的工作台，显示 4 条待办和 3 条日程。按 `Ctrl+C` 停止服务。

- **数据保留**　首次启动在运行目录创建 `.oa-data/`。停机后再备份。需要重新体验时，将分发包完整解压到另一个可写目录。
- **分发包**　构建生成 `server/build/distributions/oas-pilot.zip`。仓库不存放编译产物。已持有预编译包可直接参考[试点手册](server/src/dist/README.md)。
- **开发模式**　分别执行 `.\server\gradlew.bat -p server run` 与 `npm.cmd run dev --prefix web`。打开 Vite 输出的本地地址，`/api` 请求会转发到 `127.0.0.1:8080`。

## 先体验一次双部门请假

1. 以沈清和进入审批中心，同意林知远进度为 `0/2` 的请假单。第一票后，申请仍待另一部门确认。
2. 从右上角演示身份菜单切换到数字技术部经理江屿，核对进度为 `1/2`，再提交第二票。
3. 换成林知远，从顶部部门入口切换任职。两边日程都能看见同一笔休假，余额只核销一次。个人日程、草稿和部门资料随岗位隔离。

## 系统架构与技术栈

```mermaid
flowchart LR
    U["本机浏览器"] -->|127.0.0.1| A["Spring Boot · 内嵌 Tomcat"]
    A --> S["React 静态页面"]
    A --> W["/api/v1 · 任职校验"]
    W --> D["审批、考勤、费控、协作与印控"]
    D -->|Spring JDBC| H[("H2 文件库")]
    D --> E["幂等记录、审计与事务发件箱"]
    E --> H
```

| 层次 | 本地试点采用的技术 |
| --- | --- |
| 前端 | React 19.2.4、TypeScript 6.0.3、Vite 8.4.4、Lucide React |
| 服务 | Java 17 编译目标、Spring Boot 4.2.1、Spring JDBC、HikariCP |
| 存储 | H2 文件数据库，使用 PostgreSQL 兼容模式 |
| 验证 | JUnit Platform、Spring Boot Test、Python、Playwright、Chromium |

## 集团版规划

以下能力已写入[架构规划](plan.md)，仍需实施和生产验收。部署边界见[总部部署拓扑](output/preview/system-architecture.png)、[架构评审 PDF](output/pdf/plan.pdf)和[技术栈与部署指南](docs/deployment.md)。

| 方向 | 规划中的能力 |
| --- | --- |
| [组织与人事](plan.md#s3-6) | 自定义组织树、职位职级、表单与审批规则，管理入转调离、借调期限、驻场与出差 |
| [多地区薪税](plan.md#s4-15) | 按国家与法人配置工作日历、税费和社保，分摊借调成本，生成加密工资条并对接银行 |
| [采购与财务](plan.md#s4-25) | 票据验真、多币种报销、询比价、采购订单与验收，核对订单、验收单和发票后付款 |
| [通信与文档](plan.md#s4-30) | 实时群聊、加密文件传输、限时跨部门借阅、正式电子签章和智能印章机 |
| [身份与安全](plan.md#s4-46) | 企业单点登录、多因素认证、独立密钥托管、运维三权分立和受控内网 API |
| [部署与高可用](plan.md#s1-1) | 总部双中心、分部专线与外勤安全接入、独立应急报障入口、分析库隔离和异地容灾 |

## 测试与已知问题

2026 年 12 月 21 日使用试点 05 分发包重跑十轮本机仿真。20 个业务部门、1,000 名模拟员工、1,050 个任职，客户端峰值为 100 个并发任务。04 与 05 的 15,733 次请求计划逐行一致。

| 项目 | 试点 03 原包 | 试点 04 原包 | 试点 05 原包 |
| --- | ---: | ---: | ---: |
| 符合预期的轮次 | 5 / 10 | 10 / 10 | 10 / 10 |
| 首次打开工作台 | 126 / 1,000 | 1,000 / 1,000 | 1,000 / 1,000 |
| 意外失败请求 | 2,557 | 0 | 0 |
| 数据库对账 | 52 / 52 | 52 / 52 | 55 / 55 |

05 中的 327 次预期拒绝均关联审计记录，未自动创建诊断工单。主动停机中断 34 次请求，原键重试后 995 人各保留一条日程。集中公文回执含排队的 P99 为 990.90 毫秒。服务台与 OA 共用进程和数据库，值班页面可见时每 10 秒刷新，未接独立告警通道。单机仿真尚未验证集团可用性目标。

- [05 功能、边界与测试明细](docs/pilot-05.md) · [验证记录](docs/verification.md)
- [04 修复清单、限制与十轮结果](docs/pilot-04.md) · [复跑和离线核验](tests/load1000/README.md) · [03 历史报告](docs/production-simulation-1000.md)
- 构建命令会运行服务端测试。结果见 `server/build/reports/tests/test/index.html`。
- 浏览器回归需要 Python、Playwright 和 Chromium，部分脚本还需要 Pillow 与 psutil。完成构建后运行 `python -X utf8 tests/browser_smoke.py`，其他命令见[验证记录](docs/verification.md)。

## 仓库导览

| 路径 | 内容 |
| --- | --- |
| [web/](web/) | 工作台、主题、语言、动态业务面板及 API 客户端 |
| [server/](server/) | 业务服务、SQL、Gradle Wrapper、分发脚本与集成测试 |
| [tests/](tests/) | 浏览器回归、安装验证、千人仿真及恢复对账 |
| [docs/](docs/) | [接口契约](docs/contract.md)、业务规则、验证记录与[可复制的部署命令](docs/deployment.md) |
| [output/pdf/](output/pdf/) | 产品介绍、规划及试点 03 历史资料。05 请按[部署指南](docs/deployment.md)操作 |
| [plan.md](plan.md) | 集团架构、数据模型、故障推演、[交付边界](plan.md#s7-17)与[实施路线](plan.md#s7-6) |
