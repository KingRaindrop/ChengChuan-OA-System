# 澄川办公 · 千人仿真测试复核说明

Windows 仿真脚本默认选择试点 04。显式传入 `--pilot05` 时只使用 05 的 ZIP 与配套 SHA-256，文件缺失或摘要不符会停止。两版使用相同的 1,000 名自然人、1,050 个任职、20 个业务部门和 50 名双岗员工。十轮均使用本地回环地址和临时 H2 数据库，结束后停机对账。下表为历史结果。2026 年 12 月 21 日的[04 修复与复测报告](../../docs/pilot-04.md)记录了首次未能中断请求的运行及局限。

| 实验 | 本机结果目录 | 运行结果 |
| --- | --- | --- |
| [05 原包](../../docs/pilot-05.md) | `output/simulation-1000/20261221-154001` | 10 轮符合预期，89 项检查通过，含 55 项 SQL 对账 |
| 04 原包 | `output/simulation-1000/20261221-135822` | 10 轮符合预期，86 项检查通过，含 52 项 SQL 对账 |
| 04 首跑 | `output/simulation-1000/20261221-135427` | 第十轮未发生在途断连，退出码 1 |
| 03 原包 | `output/simulation-1000/20261220-140837` | 5 轮符合预期，另 5 轮出现工作台 403 |
| 03 临时诊断 | `output/simulation-1000/20261220-141138` | 10 轮符合预期，仅用于当时定位缺失站点问题 |

## 从 GitHub 源码准备运行包

公开仓库保留测试代码、[03 历史结果](../../docs/production-simulation-1000.md)与[测试报告](../../output/pdf/澄川办公-千人仿真测试报告.pdf)。原始请求日志、模拟库、分发包和临时构建目录保留在本地。已拿到原始证据包时可直接进入[仅复核已归档数据](#仅复核已归档数据)。

在全新克隆的项目中，先按[根目录说明](../../README.md#快速启动)完成前端构建和 Gradle 的 `distZip` 任务。以下命令用于保存试点 05 的本地构建。复现 04 须先切换到对应的历史源码构建，并将文件名改为 `oas-pilot-04.zip`。已有包与摘要可直接使用，不要将新版构建写入旧文件。

```powershell
$ErrorActionPreference = "Stop"
$zip = ".\output\oas-pilot-05.zip"
if ((Test-Path -LiteralPath $zip) -or (Test-Path -LiteralPath "$zip.sha256")) {
    throw "A local test package or checksum already exists."
}
Copy-Item -LiteralPath .\server\build\distributions\oas-pilot.zip -Destination $zip
$hash = (Get-FileHash -Algorithm SHA256 -LiteralPath $zip).Hash
Set-Content -LiteralPath "$zip.sha256" -Value "$hash  $(Split-Path -Leaf $zip)" -Encoding ascii
```

重新构建产生的摘要只用于识别本次构建，可能与原始报告不同。每次仿真创建新的时间戳目录。若目录碰巧已存在，脚本将停止，历史证据保留。

## 试点 05 安装、迁移与错误页

从项目根目录执行。安装与备份恢复检查需本机 18080、18081 端口空闲。迁移测试会在临时目录启动指定旧包创建样例库，再切到 05，随后强制中断临时进程并重启核验。按手头保存的旧包选择迁移命令。未保存旧包时可以省略旧包路径，仅检查新装和重启。

```powershell
python -X utf8 tests/deployment_smoke.py --pilot05
python -X utf8 tests/seal_distribution.py --pilot05 output/oas-pilot-04.zip
python -X utf8 tests/seal_distribution.py --pilot05 output/oas-pilot.zip
```

03 的旧会话缺少任职范围摘要，升级后应返回 401。04 中仍在有效期且人员与权限域未变的会话应继续指向原部门经理。05 的两项验证都会实际请求 `status-page.js`、`status-page.css` 和 `tokens.css`，对缺页、API 地址与缺失的带指纹静态文件核验 HTTP 404、`no-store`、服务端请求编号和脱敏响应。省略 `--pilot05` 时，`deployment_smoke.py` 使用 04，`seal_distribution.py` 使用 Gradle 当前分发包。

## 仅复核已归档数据

在项目根目录或证据包解压根目录执行以下命令。只依赖 Python 标准库。脚本逐轮重算请求人数、P99、命令重放、异常人员、首次工作台分组和断连结果，并比对请求序列。脚本退出成功表示原始数据和汇总相符，产品缺陷仍按报告记录。

```powershell
python -X utf8 tests/load1000/verify.py output/simulation-1000/20261220-140837 output/simulation-1000/20261220-141138
```

- `requests.csv` 的 pid 为测试自然人序号，切岗保持一致。seq 是阶段内序号，request_id 是 HTTP 响应中的请求编号。仅保存统计字段，不保存会话凭据和请求或响应正文。
- `valid=1` 表示命中预期。包含应被拒绝的 401、403、409，也包含故障注入窗口内被中断的请求。HTTP 200 还须符合返回结构和业务断言。`status=0,fault=1` 表示未收到完整响应，重试按同一自然人关联。
- `ms` 从客户端发送到读完响应体，`wait_ms` 为计划到达至实际发起的间隔。分位数采用升序第 ceil(N × p) 项。指定速率的批次按时刻到达，其余批次同时排队，由有界线程池取任务。峰值计客户端在处理任务数，包含读取和解析。批次 rps 不能作为持续吞吐量。
- `checks.csv` 记录批次断言和末尾离线检查，round=0 表示停机对账。03 原版 84 项均成立，其中 52 项来自 SQL。意外拒绝单独体现在请求行与每轮 unexpected 字段，不能只看 checks.csv。04 增加未映射站点的资产可见性检查及故障时已发送但未收到响应的检查。
- `resources.csv` 每约 0.5 秒采样一次，短峰可能被漏采。CPU 按整机逻辑处理器总容量折算。`results.json` 包含环境、轮次、各阶段并发上限与实际峰值、恢复时长和账本。
- 执行时顺序相同，线程调度、竞争获胜者、断连数与时延会波动。第十轮以已确认记录编号不变、未知结果不重记、995 人各一笔和审计一致为通过条件。

## 在同版项目内重新运行

本机使用 JDK 17（含 javac）、Python 3.13.11 及 psutil 7.2.2。使用正常 Python 模式，避免 -O 关闭断言。请预留临时空间并避免运行跨越上海本地午夜。05 仿真完成后，将下方占位目录替换为控制台 `RESULTS` 行输出的本次目录。

```powershell
python -X utf8 -u tests/load1000/run.py --pilot05
python -X utf8 tests/load1000/verify.py --pilot05 "output/simulation-1000/<本次目录>"
```

带 `--pilot05` 复核时，还会比对 05 的本地 ZIP、摘要与结果中的原包指纹，要求没有意外响应、账本及批次检查全部通过，且第十轮确实发生了请求发送后未收到响应的中断。使用现存的 04 包时保留原命令，以下复核路径为历史示例。

```powershell
python -X utf8 -u tests/load1000/run.py
python -X utf8 tests/load1000/verify.py output/simulation-1000/20261221-135822
```

仅在停机且确认全新样例库后，脚本才导入合成人员和仅供仿真登录的任职授权。额外人员不在演示菜单列出。第十轮设置 48 个客户端同步发起请求，至少一半已发送后，脚本只终止自行启动的临时 JVM，随后重启并按原键重试。除原有断连断言外，还要求至少一条已发送的请求确实没有收到响应。脚本不接收远程地址，临时数据库在测试后销毁。

### 试点 05 集中报障

十轮用例额外核对服务端诊断数、没有关联审计的诊断数和没有主动上报时创建的诊断主单数。下面的专项脚本另建临时库，使用最多 48 个工作线程登录并上报 1,000 份同类网络故障。检查 1 张主单、1,000 份个人回执、1,000 次原键重试与 1,000 次验收。专项结果只输出汇总，不生成新的十轮报告。

```powershell
python -X utf8 -u tests/load1000/support.py --pilot05
```

### 两版原包离线比较

有两份结果时，可直接复算两次实验并比对合成人员基线、随机种子、请求顺序与业务动作。允许包摘要和中断时机不同。候选包存在失败检查、意外响应或未能确认在途断连时返回非零。此命令不读取运行库、不修改源码，也不启动负载。

```powershell
python -X utf8 tests/load1000/compare.py output/simulation-1000/20261220-140837 output/simulation-1000/20261221-135822
```

历史 03 原包与临时对照仍可通过上方双目录 `verify.py` 复核。如需重现当时的单类临时编译实验，请使用 03 对应的旧证据包或 `2887dd6` 版本及配套源码。

## 验收边界

本次没有在真实生产服务器、企业网络或员工账号上施压。第 1 轮通过演示接口获取会话。第 2、9 轮的四个特殊岗位使用各自工作台，不强行打卡。相关业务写入使用 API 会话独立进行，未模拟全员浏览器页面渲染、真实邮件投递、银企付款或等效的生产集群故障。生产上线前还需要企业身份体系、多节点预生产环境和故障切换验收。
