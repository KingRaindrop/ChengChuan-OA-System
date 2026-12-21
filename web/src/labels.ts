import type { Actor,Locale,Task } from './shared'
import { tr } from './shared'

export const translator = (l:Locale)=>(a:string,b:string,c:string)=>tr(l,a,b,c)
export const languages: Record<Locale,string> = {'zh-CN':'简体中文','zh-TW':'繁體中文（台灣）','zh-HK':'繁體中文（香港）','en-US':'English'}
const errors:Record<string,[string,string,string]>={
  KEY_REQUIRED:['操作编号缺失或无效，请刷新后重试。','操作編號遺失或無效，請重新整理後再試。','Missing or invalid operation ID. Refresh and try again.'],
  UNKNOWN_ACTION:['未找到此操作，请刷新工作台。','找不到此操作，請重新整理工作臺。','Operation not found. Refresh the workspace.'],
  NOT_FOUND:['未找到此页面或记录，请检查入口。','找不到此頁面或紀錄，請檢查入口。','Page or record not found. Check the link.'],
  METHOD_NOT_ALLOWED:['此操作方式不可用，请从工作台重新进入。','此操作方式無法使用，請從工作臺重新進入。','Unsupported operation. Reopen it from the workspace.'],
  NOT_ACCEPTABLE:['无法提供所需格式，请刷新后重试。','無法提供所需格式，請重新整理後再試。','Response format unavailable. Refresh and try again.'],
  REQUEST_TIMEOUT:['等待响应超时，请先刷新核对操作结果。','等待回應逾時，請先重新整理核對結果。','Request timed out. Refresh and check the result first.'],
  PAYLOAD_TOO_LARGE:['提交内容过大，请缩减后重试。','提交內容過大，請縮減後再試。','Request too large. Reduce its size and try again.'],
  UNSUPPORTED_MEDIA_TYPE:['不支持此内容格式，请检查后重试。','不支援此內容格式，請檢查後再試。','Unsupported content format. Check and try again.'],
  RATE_LIMITED:['操作过于频繁，请稍后再试。','操作過於頻繁，請稍後再試。','Too many requests. Try again in a moment.'],
  INTERNAL_ERROR:['服务处理异常，请先刷新核对结果，再联系 IT。','服務處理異常，請先重新整理核對結果，再聯絡 IT。','Server error. Refresh to check the result, then contact IT.'],
  BAD_GATEWAY:['网关未收到有效响应，请稍后核对结果。','閘道未收到有效回應，請稍後核對結果。','Invalid gateway response. Check the result shortly.'],
  UNAVAILABLE:['服务暂不可用，请稍后刷新核对。','服務暫時無法使用，請稍後重新整理核對。','Service unavailable. Refresh and check again shortly.'],
  GATEWAY_TIMEOUT:['网关等待超时，请先刷新核对结果。','閘道等待逾時，請先重新整理核對結果。','Gateway timed out. Refresh to check the result first.'],
  NETWORK_ERROR:['网络连接中断，请检查内网或 VPN 连接后刷新核对。','網路連線中斷，請檢查內網或 VPN 連線後重新整理。','Connection lost. Check the intranet or VPN and refresh.'],
  INCOMPLETE_RESPONSE:['未收到完整回执，请先刷新核对，避免重复提交。','未收到完整回執，請先重新整理核對，避免重複提交。','Incomplete response. Refresh to check the result before submitting again.'],
  CLIENT_ERROR:['页面操作出现异常，请先刷新核对结果。','頁面操作發生異常，請先重新整理核對結果。','A page operation failed. Refresh to check the result.'],
  RENDER_ERROR:['此视图无法显示。请重新进入工作台，未提交的内容可能丢失。','無法顯示此檢視。請重新進入工作臺，未提交的內容可能遺失。','Reopen the workspace. Unsaved changes may be lost.'],
  REPORT_UNAVAILABLE:['当前任职无法关联此编号，或编号已过期。请向 IT 提供编号。','目前任職無法關聯此編號，或編號已過期。請向 IT 提供編號。','ID expired or unavailable for this assignment. Give the ID to IT.'],
  SUPPORT_UNAVAILABLE:['IT 值班队列暂不可用，请保留编号，稍后重试。','IT 值班佇列暫時無法使用，請保留編號，稍後再試。','IT queue unavailable. Keep the ID and try again later.'],
  SESSION_EXPIRED:['会话已过期，请重新进入。','工作階段已逾時，請重新進入。','Session expired. Sign in again.'],
  FORBIDDEN:['当前任职无权执行此操作。','目前任職無權執行此操作。','Access denied for this assignment.'],
  COMM_DENIED:['通信关系或转发来源未获授权。','通訊關係或轉寄來源未獲授權。','Recipient or forwarding not permitted.'],
  DOC_DENIED:['无权访问或转发此资料。','無權存取或轉寄此資料。','Document access denied.'],
  TICKET_DENIED:['无权处理此工单。','無權處理此工單。','Ticket access denied.'],
  TICKET_CHANGED:['工单状态已变化，请刷新。','工單狀態已變更，請重新整理。','Ticket changed. Refresh first.'],
  TIME_OVERLAP:['此时段已有请假记录。','此時段已有請假紀錄。','Leave already requested for this period.'],
  TIME_INSUFFICIENT:['休假当日可用额度不足。','休假當日可用額度不足。','Not enough leave on the requested day.'],
  TIME_CLOSED:['此单已结束或已过期。','此單已結束或已過期。','Request closed or expired.'],
  TIME_ROUTE_CHANGED:['审批人缺失或已变化，请检查任职。','審批人缺失或已變更，請檢查任職。','Approver missing or changed. Check your assignment.'],
  TIME_NEED_IN:['请先签到。','請先簽到。','Check in first.'],
  TIME_ON_LEAVE:['当前时段正在休假。','目前時段正在休假。','You are currently on leave.'],
  TIME_HAS_PUNCH:['已有打卡记录，请核对休假时段。','已有打卡紀錄，請核對休假時段。','Attendance already recorded. Check leave times.'],
  OT_SHIFT:['所选时段与排班重叠，请调整时间。','所選時段與排班重疊，請調整時間。','This period overlaps a scheduled shift. Adjust the times.'],
  OT_OVERLAP:['该时段已有占用，请核对所有任职的工时。','該時段已有占用，請核對所有任職的工時。','Time already reserved. Check all your assignments.'],
  OT_LIMIT:['加班将超过日、周或月上限，请调整申请。','加班將超過日、週或月上限，請調整申請。','This would exceed the daily, weekly or monthly limit.'],
  OT_MINIMUM:['申请时长低于当前规则下限。','申請時數低於適用規則下限。','Requested duration is below the minimum.'],
  OT_RESTRICTED:['当前岗位不允许申请加班。','目前職位不允許申請加班。','Overtime is not allowed for this position.'],
  OT_POLICY:['适用工时规则未配置完整，请联系 HR。','適用工時規則未設定完整，請聯絡 HR。','Working-time policy is incomplete. Contact HR.'],
  OT_ROUTE:['审批路径已变更或缺少独立审批人。','審批路徑已變更或缺少獨立審批人。','Review route changed or no independent approver is available.'],
  OT_NOT_DUE:['加班尚未结束，结束后再核验。','加班尚未結束，結束後再核驗。','Wait until the overtime period ends to verify attendance.'],
  OT_SOURCE:['工单参与记录无效或时段不符，请重新选择。','工單參與紀錄失效或時段不符，請重新選擇。','Participation record invalid or times do not match. Select another incident.'],
  OT_TIME:['请核对时间。预申请须在开始前提交，应急补单须在结束后 72 小时内提交。','請核對時間。預申請須於開始前提交，緊急補單須於結束後 72 小時內提交。','Check times. Apply before work starts or file an emergency claim within 72 hours of completion.'],
  OT_EVIDENCE:['打卡证据不足，请核查后再处理。','打卡證據不足，請核對後再處理。','Insufficient attendance evidence. Check the source records.'],
  OT_DESTINATION:['该工时不支持所选结算方式，请核对适用规则。','該工時不支援所選結算方式，請核對適用規則。','This settlement option is unavailable for these hours.'],
  OT_BUDGET:['加班成本预算不足，请联系成本部门。','加班成本預算不足，請聯絡成本部門。','Insufficient overtime budget. Contact the cost centre.'],
  OT_CLOSED:['账期已关闭或单据已结算，请刷新核对。','帳期已關閉或單據已結算，請重新整理核對。','Period closed or already settled. Refresh before continuing.'],
  INVALID_INPUT:['请检查填写内容和时间范围。','請檢查填寫內容及時間範圍。','Check values and dates.'],
  NO_APPROVER:['未找到合规审批人，申请未提交。','未找到合規審批人，申請未提交。','No eligible approver. Not submitted.'],
  BUDGET_EXCEEDED:['可用预算不足。','可用預算不足。','Insufficient budget.'],
  INVOICE_TAKEN:['此票据已被占用。','此票據已被佔用。','Invoice already claimed.'],
  NOT_PENDING:['申请已处理，请刷新。','申請已處理，請重新整理。','Already handled. Refresh first.'],
  KEY_CONFLICT:['操作编号与请求内容冲突。','操作編號與請求內容衝突。','Request key conflict.'],
  SEAL_AUDIT:['印控审计链未通过核验，已停止导出。','印控稽核鏈未通過核驗，已停止匯出。','The audit chain failed verification. Export blocked.'],
  SEAL_EXPIRED:['用印许可已过期，请撤回后重新申请。','用印許可已過期，請撤回後重新申請。','Permit expired. Withdraw and resubmit.'],
  SEAL_CHANGED:['印章或保管人已变更，请核对最新台账。','印章或保管人已變更，請核對最新臺帳。','Seal or custodian changed. Check the register.'],
  SEAL_MISMATCH:['原文与定稿不一致，已阻止执行。','原文與定稿不一致，已阻止執行。','Document mismatch. Execution blocked.'],
  SEAL_BUSY:['印章外借中，请先核查归还情况。','印章借出中，請先核查歸還情況。','Seal is on loan. Check its return status.'],
  SEAL_POLICY:['缺少合规审批人或来源资格已变化。','缺少合規審批人或來源資格已變化。','Missing approver or source no longer eligible.'],
  SEAL_TOKEN:['用印许可无效，请核实后重新申请。','用印許可無效，請核實後重新申請。','Invalid permit. Review and reapply.'],
  CONFLICT:['数据已变化，请刷新。','資料已變更，請重新整理。','Data changed. Refresh first.'],
}
export function errorText(l:Locale,code:string) {
  const s=Object.hasOwn(errors,code)?errors[code]:undefined
  return s?tr(l,...s):tr(l,'暂时无法确认结果，请刷新核对。','暫時無法確認結果，請重新整理核對。','Unable to confirm the result. Refresh to verify.')
}
export function dept(l:Locale,d:string) {
  const t=translator(l)
  if(['人事部','人力资源部','人事复核','人力资源中心'].includes(d))return t('人事部','人事部','Human Resources')
  if(['财务部','财务中心','财务会签'].includes(d))return t('财务部','財務部','Finance')
  if(['法务部','法务中心','法务复核','法务审修'].includes(d))return t('法务部','法務部','Legal')
  return ({'印控内审':t('印控内审','印控內審','Seal audit'),'产品设计部':t('产品设计部','產品設計部','Product Design'),'数字技术部':t('数字技术部','數位技術部','Digital Technology'),'分部管理部':t('分部管理部','分部管理部','Branch Management')} as Record<string,string>)[d]||d
}
export function role(l:Locale,a:Actor) {
  const t=translator(l)
  if(a.role==='HR')return t('人事复核员','人事覆核員','HR reviewer')
  if(a.role==='FINANCE')return t('财务会签员','財務會簽員','Finance reviewer')
  if(a.role==='LEGAL')return t('法务复核员','法務覆核員','Legal reviewer')
  return a.role==='AUDITOR'?t('内审员','內審員','Auditor'):a.role==='DIRECTOR'?t('分部总管','分部總管','Director'):a.role==='MANAGER'?t('部门经理','部門經理','Manager'):t('员工','員工','Employee')
}
export function labels(l:Locale) {
  const t=translator(l)
  return {
    home:t('工作台','工作臺','Home'), tasks:t('审批中心','審批中心','Approvals'), mail:t('内部邮件','內部郵件','Mail'),
    im:t('即时消息','即時訊息','Chat'), docs:t('部门文档','部門文件','Documents'), ticket:t('服务台','服務台','Service desk'),
    seal:t('印控管理','印控管理','Seal management'),attendance:t('考勤休假','考勤休假','Attendance'),leave:t('请假申请','請假申請','Request leave'),finance:t('费控采购','費控採購','Finance'),
    overtime:t('加班管理','加班管理','Overtime'),comp:t('调休申请',l==='zh-HK'?'補假申請':'補休申請','Time off in lieu'),
    governance:t('集团服务','集團服務','Group services'),
    expense:t('费用报销','費用報銷','Expenses'), purchase:t('采购申请','採購申請','Purchase'),
    calendar:t('我的日程','我的行程','My schedule'),team:t('部门成员','部門成員','My team'),
    all:t('查看全部','檢視全部','View all'), todo:t('待我审批','待我審批','To review'), mine:t('我发起的','我發起的','Submitted'),
    done:t('已处理','已處理','Handled'),pending:t('待审批','待審批','Pending'),approved:t('已通过','已通過','Approved'),
    rejected:t('已驳回','已駁回','Rejected'),withdrawn:t('已撤回','已撤回','Withdrawn'),
    approve:t('同意','同意','Approve'), reject:t('驳回','駁回','Reject'), withdraw:t('撤回申请','撤回申請','Withdraw'),
    add:t('新建日程','新增行程','Add event'), close:t('关闭','關閉','Close'), cancel:t('取消','取消','Cancel'),
    switchSeat:t('切换工作空间','切換工作空間','Switch workspace'), demo:t('演示身份','示範身分','Demo accounts'),
    local:t('本地试点','本機試點','Local pilot'),refresh:t('刷新','重新整理','Refresh'),today:t('今天','今天','Today'),
    search:t('搜索应用、审批和文档','搜尋應用、審批及文件','Search apps, tasks and files'),
    notice:t('消息通知','訊息通知','Notifications'), empty:t('暂无记录','暫無紀錄','Nothing here yet'),
    newTicket:t('工单报修','工單報修','Report issue'), date:t('日期','日期','Date'),
    dept:t('所属部门','所屬部門','Department'), progress:t('审批进度','審批進度','Progress')
  }
}
export type Page='home'|'tasks'|'mail'|'im'|'docs'|'ticket'|'attendance'|'leave'|'finance'|'expense'|'purchase'|'calendar'|'seal'|'overtime'|'comp'|'governance'
export function progress(l:Locale,task:Task) {
  const t=translator(l)
  if(task.kind==='LEAVE')return t('经理会签','經理會簽','Manager decisions')+' · '+task.progress
  if(task.kind==='OVERTIME'){
    const p=labels(l)
    if(task.status!=='PENDING')return {APPROVED:p.approved,REJECTED:p.rejected,WITHDRAWN:p.withdrawn}[task.status]
    return task.progress==='DIRECTOR'?t('待总管终审','待總管終審','Director review'):t('待经理审批','待經理審批','Manager review')
  }
  const text:Record<string,string>={
    SEAL_MANAGER:t('待经理审批','待經理審批','Manager review'),SEAL_DIRECTOR:t('待总管终审','待總管終審','Final review by director'),
    SEAL_APPROVED:t('已终审','已終審','Final approval recorded'),SEAL_REVOKED:t('许可已失效','許可已失效','Authorization no longer valid'),
    SEAL_REJECTED:t('已驳回','已駁回','Rejected'),SEAL_WITHDRAWN:t('已撤回','已撤回','Withdrawn'),
    FIN_MANAGER:t('待经理审批','待經理審批','Manager review'),FIN_DIRECTOR:t('待分部总管审批','待分部總管審批','Director review'),
    FIN_CONTROL:t('待补财务内控岗','待補財務內控崗','Finance reviewer needed'),FIN_COMMITTEE:t('待补内控和委员会','待補內控和委員會','Committee required'),
    FIN_BLOCKED:t('需重新指派','需重新指派','Reassignment needed'),FIN_COMMITTED:t('采购承诺冻结','採購承諾凍結','Reserved for purchase'),
    FIN_USED:t('预算已扣减','預算已扣減','Budget used'),FIN_RELEASED:t('预算已释放','預算已釋放','Budget released')}
  return text[task.progress]||task.progress
}
export const shanghai='Asia/Shanghai'
export function formatDate(value:string|Date, locale:string, options:Intl.DateTimeFormatOptions) {
  return new Intl.DateTimeFormat(locale,{...options,timeZone:shanghai}).format(new Date(value))
}
export const hhmm=(value:string,locale:Locale)=>formatDate(value,locale,{hour:'2-digit',minute:'2-digit',hourCycle:'h23'})
