# 澄川办公 · ChengChuan OA

面向多分部、多部门集团的协同办公项目。可以在本机扮演员工、两位部门经理和内审人员，沿着同一张单据检查审批、权限、业务台账和审计记录如何联动。

[产品介绍 PDF](output/pdf/澄川办公-集团OA产品介绍.pdf) · [快速启动](#快速启动) · [架构规划](plan.md) · [技术栈与部署](docs/deployment.md) · [千人仿真报告](docs/production-simulation-1000.md)

> [!IMPORTANT]
> **当前版本为本地试点 03。** 仅供回环地址和合成数据演示。能访问本机端口的人可以切换演示身份。请勿开放公网、转发端口、录入真实员工资料或用于正式签章和付款。

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="output/preview/theme-dark.png">
  <img alt="澄川办公桌面工作台，展示快捷入口、审批待办和当日日程" src="output/preview/desktop.png" width="100%">
</picture>

[浅色桌面](output/preview/desktop.png) · [暗色桌面](output/preview/theme-dark.png) · [移动端布局](output/preview/theme-mobile.png) · [带水印的文档预览](output/preview/theme-paper.png)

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

## 可体验的功能

| 模块 | 在本地验证的业务行为 |
| --- | --- |
| [考勤与休假](docs/time.md) · [日程](docs/schedule.md) | 打卡防重、按到期顺序冻结额度、双岗会签、撤回释放和日程投影 |
| [加班](docs/overtime.md) | 个人、批量与 P0 补单，按自然人检查跨岗重叠，调休与计薪输入互斥 |
| [费用与采购](docs/finance.md) | 跨岗票据防重、预算冻结与核销、关联采购合并计算审批档位 |
| [通信与工单](docs/collab.md) | 检查实际收件人、抄送、密送和转发来源，按地点和类别聚合报障并逐人验收 |
| [印控](docs/seal.md) | 模拟终审、限时用印、实体章外借、差异停用与内审查询 |
| [集团服务](docs/governance.md) | 资产交接、合同审修、公文回执、双边绩效、合规考试、访客和车辆预约 |

界面采用 Material Design 3 风格，支持简体中文、繁体中文（台湾及香港）和英语，以及浅色、暗色和跟随系统三种主题。文档阅读区保留白底纸面及可见水印。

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
| 前端 | React 19.2.4、TypeScript 6.0.3、Vite 8.0.10、Lucide React |
| 服务 | Java 17 编译目标、Spring Boot 3.5.16、Spring JDBC、HikariCP |
| 存储 | H2 文件数据库，使用 PostgreSQL 兼容模式 |
| 验证 | JUnit Platform、Spring Boot Test、Python、Playwright、Chromium |

集团内网目标架构见[总部部署拓扑](output/preview/system-architecture.png)、[七章规划](plan.md)及[架构评审 PDF](output/pdf/plan.pdf)。其中双中心高可用、企业 SSO 和 MFA、密钥托管、真实薪税与银行接口、正式签章及异地容灾仍待实施和验收。

## 测试与已知问题

**千人仿真发现了影响新部门员工的工作台问题。** 2026 年 12 月 20 日，原版在 20 个业务部门、1,000 名模拟员工及 1,050 个任职下执行十轮测试，最大客户端并发为 100。

| 项目 | 原版试点 03 | 临时诊断对照 |
| --- | ---: | ---: |
| 符合预期的轮次 | 5 / 10 | 10 / 10 |
| 首次打开工作台 | 126 / 1,000 | 1,000 / 1,000 |
| 意外失败请求 | 2,557 | 0 |
| 数据库对账 | 52 / 52 | 52 / 52 |

[资产站点查询](server/src/main/java/com/group/oa/PeopleAssets.java)仅识别两个样例部门，导致其余 18 个部门的普通员工读取工作台时收到 `403`。对照脚本仅在临时目录验证缺失映射时限制库存读取的处理方式，尚未合入应用。当前版本应继续限于本机演示。单机结果无法验证集团容量或 99.99% 可用性目标。

- [四页仿真报告](output/pdf/澄川办公-千人仿真测试报告.pdf) · [十轮场景明细](docs/production-simulation-1000.md) · [复跑和离线核验](tests/load1000/README.md)
- 构建命令会运行服务端测试。结果见 `server/build/reports/tests/test/index.html`。
- 浏览器回归需要 Python、Playwright 和 Chromium，部分脚本还需要 Pillow 与 psutil。完成构建后运行 `python -X utf8 tests/browser_smoke.py`，其他命令见[验证记录](docs/verification.md)。

## 仓库导览

| 路径 | 内容 |
| --- | --- |
| [web/](web/) | 工作台、主题、语言、动态业务面板及 API 客户端 |
| [server/](server/) | 业务服务、SQL、Gradle Wrapper、分发脚本与集成测试 |
| [tests/](tests/) | 浏览器回归、安装验证、千人仿真及恢复对账 |
| [docs/](docs/) | [接口契约](docs/contract.md)、业务规则、验证记录与[可复制的部署命令](docs/deployment.md) |
| [output/pdf/](output/pdf/) | 产品介绍、规划、[部署指南](output/pdf/澄川办公-技术栈与部署指南.pdf)及仿真报告 |
| [plan.md](plan.md) | 集团架构、数据模型、故障推演、[交付边界](plan.md#s7-17)与[实施路线](plan.md#s7-6) |
