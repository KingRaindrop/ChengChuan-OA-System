import { useEffect, useLayoutEffect, useRef, useState, type FormEvent, type ReactNode } from 'react'
import {
  AlertTriangle, Archive, ArrowRight, BookOpen, Check, ChevronRight, ClipboardCheck,
  Clock4, FileText, KeyRound, LockKeyhole, Plus, ShieldCheck, Stamp, Undo2, Users
} from 'lucide-react'
import type { Actor, Locale, PanelProps, Task } from './shared'
import { dept, formatDate, labels, translator } from './labels'
import { Modal } from './ui'
import './SealPanel.css'
import './document-theme.css'

type Mode = 'ELECTRONIC' | 'ONSITE' | 'LOAN'
type SealType = 'DEPARTMENT' | 'CONTRACT' | 'FINANCE' | 'OFFICIAL' | 'PERSONAL' | 'HR' | 'OVERSEAS'
type ChangeKind = 'CREATE' | 'ACTIVATE' | 'HANDOVER' | 'SUSPEND' | 'DESTROY'
type Stage = 'PENDING' | 'READY' | 'EXPIRED' | 'LOANED' | 'ARCHIVED' | 'FLAGGED' | 'WITHDRAWN' | 'REJECTED' | 'REVOKED'

export type Seal = {
  id: string; name: string; type: SealType; state: 'REGISTERED' | 'ACTIVE' | 'SUSPENDED' | 'DESTROYED'
  keeperId: string; keeperName: string; deptId: string; entityId: string; branchId: string
  version: number; canManage: boolean; canApply: boolean
}
export type Change = {
  id: string; sealId: string; sealName: string; sealType: SealType; kind: ChangeKind
  status: 'PENDING' | 'APPROVED' | 'REJECTED'; applicant: string; targetName: string | null
  canDecide: boolean; createdAt: string
}
export type RegistryView = {
  seals: Seal[]; changes: Change[]; canCreate: boolean; keepers: { id: string; name: string }[]
}
export type SealRequest = {
  id: string; sealId: string; sealName: string; title: string; body: string; mode: Mode
  count: number; createdAt: string; applicant: string; stage: Stage; route: 'MANAGER' | 'DIRECTOR' | 'DONE'
  digest: string; expiresAt: string | null; dueAt: string | null; purchaseId: string | null
  canExecute: boolean; canReturn: boolean; canCancel: boolean; overdue: boolean
  comparison: {observedText:string;actualCount:number}|null
}
export type SealView = {
  registry: RegistryView; requests: SealRequest[]; purchases: { id: string; title: string }[]
}

type Props = PanelProps<SealView>
type Tab = 'requests' | 'registry' | 'changes' | 'apply'
type DialogState =
  | { page: 'change'; kind: ChangeKind; sealId?: string }
  | { page: 'review'; id: string; decision: 'APPROVE' | 'REJECT' }
  | { page: 'operation'; id: string; operation: 'execute' | 'return' | 'cancel' }
type T = ReturnType<typeof translator>
type Lexicon = ReturnType<typeof words>
type Confirm = (action: string, payload: Record<string, unknown>) => Promise<void>

export function words(locale: Locale) {
  const t = translator(locale)
  const l = labels(locale)
  return {
    ...l,
    DEPARTMENT: t('部门章','部門章','Department'),
    CONTRACT: t('合同章', locale === 'zh-HK' ? '合約章' : '契約章', 'Contract'),
    FINANCE: t('财务章','財務章','Finance'),
    OFFICIAL: t('公章','公章','Official'),
    PERSONAL: t('个人名章','個人名章','Personal'),
    HR: t('人事章','人事章','HR'),
    OVERSEAS: t('境外章','境外章','Overseas'),
    ELECTRONIC: t('电子模拟','電子模擬','Electronic simulation'),
    ONSITE: t('现场用印','現場用印','On site'),
    LOAN: t('外借',locale === 'zh-HK' ? '外借' : '借出','Loan'),
    CREATE: t('登记新章','登記新章','Register seal'),
    ACTIVATE: t('启用','啟用','Activate'),
    HANDOVER: t('交接','交接','Transfer'),
    SUSPEND: t('停用','停用','Suspend'),
    DESTROY: t('销毁','銷毀','Destroy'),
    REGISTERED: t('已登记','已登記','Registered'),
    ACTIVE: t('已启用','已啟用','Active'),
    SUSPENDED: t('已停用','已停用','Suspended'),
    DESTROYED: t('已销毁','已銷毀','Destroyed'),
    PENDING: l.pending, APPROVED: l.approved, REJECTED: l.rejected, WITHDRAWN: l.withdrawn,
    READY: t('待执行','待執行','Ready'),
    EXPIRED: t('许可过期','許可過期','Permit expired'),
    LOANED: t('外借中','借出中','On loan'),
    ARCHIVED: t('已归档','已歸檔','Archived'),
    FLAGGED: t('核对异常','核對異常','Discrepancy'),
    REVOKED: t('许可失效','許可失效','Revoked'),
    OVERDUE: t('逾期未还','逾期未還','Overdue'),
    MANAGER: t('待经理审批','待經理審批','Manager review'),
    DIRECTOR: t('待总管审批','待總管審批','Director review'),
    apply: t('申请用印','申請用印','Request seal'),
    registry: t('印章台账','印章臺帳','Registry'),
    changes: t('变更审批','變更審批','Changes'),
    requests: t('用印记录','用印紀錄','Requests'),
    keeper: t('保管人','保管人','Custodian'),
    name: t('印章名称','印章名稱','Seal name'),
    type: t('印章类型','印章類型','Seal type'),
    count: t('用印次数','用印次數','Uses'),
    due: t('应归还时间','應歸還時間','Return by'),
    original: t('申请原文','申請原文','Original text'),
    purchaseLink: t('关联采购','關聯採購','Linked purchase'),
    submit: t('确认提交','確認提交','Confirm submission'),
    cancelPermit: t('撤回用印','撤回用印','Withdraw request'),
    confirm: t('确认','確認','Confirm'),
    returned: t('登记归还','登記歸還','Record return'),
    checkout: t('核验借出','核驗借出','Check out'),
    onsite: t('核对现场记录','核對現場紀錄','Verify on-site use'),
    execute: t('模拟核销','模擬核銷','Use simulated permit'),
    restriction: t('仅供本机演示。请用合成文本，不生成真实印模或签名。',
      '僅供本機示範。請用模擬文字，不產生真實印模或簽章。',
      'Local demo only. Use sample text. No actual seal or signature is created.')
  }
}

const sealTypes: SealType[] = ['DEPARTMENT','OFFICIAL','CONTRACT','FINANCE','PERSONAL','HR','OVERSEAS']
const modes: Mode[] = ['ELECTRONIC','ONSITE','LOAN']
const usableType = (type: SealType) => type === 'DEPARTMENT' || type === 'OFFICIAL'
const shownAt = (date: string, locale: Locale) => formatDate(date, locale,
  { year: 'numeric', month: '2-digit', day: '2-digit', hour: '2-digit', minute: '2-digit', hourCycle: 'h23' })
const businessTime = (ms: number) => new Date(ms + 8 * 3600000).toISOString().slice(0, 16)
const overdue = (request: SealRequest, now: number) =>
  request.overdue || (request.stage === 'LOANED' && !!request.dueAt && Date.parse(request.dueAt) <= now)
const expired = (request: SealRequest, now: number) =>
  request.stage === 'READY' && !!request.expiresAt && Date.parse(request.expiresAt) <= now
const actionTitle = (mode: Mode, w: Lexicon) =>
  mode === 'ELECTRONIC' ? w.execute : mode === 'LOAN' ? w.checkout : w.onsite

function actions(seal: Seal): ChangeKind[] {
  if (!seal.canManage || seal.state === 'DESTROYED') return []
  return seal.state === 'ACTIVE' ? ['HANDOVER', 'SUSPEND'] : ['ACTIVATE', 'HANDOVER', 'DESTROY']
}

function Status({ code, children }: { code: string; children: ReactNode }) {
  return <span className="seal-tag" data-state={code}>{children}</span>
}

export function Original({ body, actor, locale, digest }: {
  body: string; actor: Actor; locale: Locale; digest?: string
}) {
  const t = translator(locale)
  const [openedAt] = useState(() => new Date().toISOString())
  const mark = actor.name + ' · ***' + actor.empNo.slice(-3) + ' · ' + actor.assignmentId + ' · ' + openedAt.slice(0,19) + 'Z'
  return <div className="seal-paper">
    <div className="doc-paper seal-document">
      <p tabIndex={0} aria-label={t('用印原文','用印原文','Original text')}>{body}</p>
      <span className="doc-mark seal-watermark">{mark}{digest && ' · ' + digest.slice(0,12)}</span>
    </div>
    <small className="doc-trace">
      <span><Clock4 size={15} aria-hidden />{t('本机打开','本機開啟','Opened locally')}
        <time dateTime={openedAt}>{shownAt(openedAt,locale)} UTC+8</time>
      </span>
      <span>{digest ? 'SHA-256 · ' + digest.slice(0,12) : t('草稿','草稿','Draft')}</span>
    </small>
    {digest && <details><summary>{t('原文摘要','原文摘要','Document digest')} · SHA-256</summary>
      <code>{digest}</code></details>}
  </div>
}

function Guidance({ t, w }: { t: T; w: Lexicon }) {
  return <section className="panel stack seal-guide">
    <h2 className="section-title"><Users size={18} />{t('体验用印流程','體驗用印流程','Try the workflow')}</h2>
    <ol>
      <li><b>林知远</b><span>{t('选产品设计部，申请部门章。','選產品設計部，申請部門章。','Choose Product Design and request the department seal.')}</span></li>
      <li><b>沈清和</b><span>{t('核对原文并审批。公章或外借还需周岚终审。','核對原文並審批。公章或借出還需周嵐終審。','Review the text. Official seals and loans also need 周岚 to approve.')}</span></li>
      <li><b>许宁</b><span>{t('在终审后 15 分钟内核验执行。','在終審後 15 分鐘內核驗執行。','Verify and use the permit within 15 minutes of final approval.')}</span></li>
    </ol>
    <p className="muted">{t('点击右上角头像，切换','點選右上角頭像，切換','Use the top-right profile menu to switch')}「{w.demo}」</p>
  </section>
}

function Checklist({ checked, change, children }: {
  checked: boolean; change: (next: boolean) => void; children: ReactNode
}) {
  return <label className="seal-check">
    <input type="checkbox" checked={checked} onChange={e => change(e.target.checked)} required />
    <span>{children}</span>
  </label>
}

export default function SealPanel(props: Props) {
  return <SealWorkspace key={props.actor.assignmentId + ':' + props.initial} {...props} />
}

function SealWorkspace({ actor, locale, data, tasks, openTask, initial, busy, run }: Props) {
  const t = translator(locale), w = words(locale)
  const { registry, purchases, requests } = data
  const { seals, changes, keepers } = registry
  const available = seals.filter(s => s.canApply && s.state === 'ACTIVE' && usableType(s.type))
  const approvals = changes.filter(c => c.canDecide).length
  const taskFor = (r: SealRequest) => tasks.find(q => q.id === r.id && q.kind === 'SEAL')
  const pending = (r: SealRequest) => r.canExecute || r.canReturn || !!taskFor(r)?.canDecide
  const pendingCount = requests.filter(pending).length
  const [now, setNow] = useState(Date.now)
  useEffect(() => {
    const tick = window.setInterval(() => setNow(Date.now()), 10000)
    return () => window.clearInterval(tick)
  }, [])
  const [tab, setTab] = useState<Tab>(() => {
    if (initial === 'registry' || initial === 'changes' || initial === 'requests') return initial
    if (initial === 'apply' && available.length) return 'apply'
    if (pendingCount) return 'requests'
    if (approvals) return 'changes'
    if (requests.length) return 'requests'
    return available.length ? 'apply' : 'registry'
  })
  const [selection, select] = useState('')
  const [draftSeal, setDraftSeal] = useState('')
  const [dialog, show] = useState<DialogState | null>(null)
  const [filter, setFilter] = useState<'all' | 'todo' | 'risk'>('all')
  const risk = (r: SealRequest) => r.stage === 'FLAGGED' || overdue(r, now)
  const ordered = [...requests].sort((a,b) =>
    Number(pending(b)) - Number(pending(a)) || Number(risk(b)) - Number(risk(a)) ||
    Date.parse(b.createdAt) - Date.parse(a.createdAt))
  const visible = ordered.filter(r => filter === 'all' || (filter === 'risk' ? risk(r) : pending(r)))
  const selected = visible.find(r => r.id === selection) ?? visible[0]
  const invalid = requests.filter(risk)
  const activeSeal = dialog?.page === 'change' && dialog.sealId ? seals.find(s => s.id === dialog.sealId) : undefined
  const proposal = dialog?.page === 'review' ? changes.find(c => c.id === dialog.id && c.canDecide) : undefined
  const request = dialog?.page === 'operation' ? requests.find(r => r.id === dialog.id) : undefined

  function apply(id: string) {
    setDraftSeal(id); setTab('apply')
  }
  const complete: Confirm = async (action, payload) => {
    if (busy || !await run(action, payload)) return
    show(null)
    if (action === 'seal.change' || action === 'seal.review') setTab('changes')
    else {
      setFilter('all'); select(typeof payload.id === 'string' ? payload.id : '')
      setDraftSeal(''); setTab('requests')
    }
  }
  function stage(r: SealRequest) {
    const state = overdue(r, now) ? 'OVERDUE' : expired(r, now) ? 'EXPIRED' : r.stage
    return <Status code={state}>{state === 'PENDING' && r.route !== 'DONE' ? w[r.route] : w[state]}</Status>
  }
  const tabs = [
    { key: 'requests', icon: FileText, count: pendingCount },
    { key: 'registry', icon: BookOpen, count: 0 },
    { key: 'changes', icon: ClipboardCheck, count: approvals }
  ] as const
  const close = () => { if (!busy) show(null) }
  const title = dialog?.page === 'change' ? w[dialog.kind] :
    dialog?.page === 'review' ? (dialog.decision === 'APPROVE' ? t('同意变更','同意變更','Approve change') : t('驳回变更','駁回變更','Reject change')) :
    dialog?.operation === 'cancel' ? w.cancelPermit : dialog?.operation === 'return' ? w.returned :
    request ? actionTitle(request.mode, w) : w.confirm

  return <div className="seal-root stack">
    <div className="seal-toolbar">
      <div className="seal-tabs" role="group" aria-label={t('印控功能','印控功能','Seal controls')}>
        {tabs.map(({ key, icon: Icon, count }) => <button key={key} aria-pressed={key === tab}
          disabled={busy} onClick={() => setTab(key)}>
          <Icon size={17} />{w[key]}{count > 0 && <b>{count}</b>}
        </button>)}
      </div>
      {available.length > 0 && tab !== 'apply' &&
        <button className="primary" disabled={busy} onClick={() => apply('')}><Plus size={17} />{w.apply}</button>}
      {registry.canCreate && <button className="primary" disabled={busy} onClick={() => show({page:'change',kind:'CREATE'})}>
        <Plus size={17} />{w.CREATE}</button>}
    </div>
    <div className="seal-notice"><ShieldCheck size={17} />{w.restriction}</div>
    {invalid.length > 0 && <button className="seal-risk" onClick={() => { setFilter('risk'); setTab('requests'); select('') }}>
      <AlertTriangle size={17} />
      {t('需核查的差异或逾期外借','需核查的差異或逾期借出','Discrepancies or overdue loans')} · {invalid.length}
      <ChevronRight size={17} />
    </button>}

    {tab === 'apply' && <div className="seal-grid">
      {available.length ? <ApplicationForm key={draftSeal} seals={available} initial={draftSeal}
        purchases={purchases} actor={actor} locale={locale} now={now} busy={busy} complete={complete} /> :
        <div className="panel empty">{t('暂无可申请的印章。','尚無可申請的印章。','No seals available to request.')}</div>}
      <Guidance t={t} w={w} />
    </div>}

    {tab === 'registry' && <div className="seal-grid">
      <section className="panel">
        <div className="seal-line">
          <h2 className="section-title">{w.registry} · {seals.length}</h2>
          <span className="muted">{dept(locale, actor.deptName)}</span>
        </div>
        {!seals.length && <div className="empty">{w.empty}</div>}
        {seals.map(s => {
          const pendingChange = changes.some(c => c.sealId === s.id && c.status === 'PENDING')
          const onLoan = requests.some(r => r.sealId === s.id && r.stage === 'LOANED')
          return <article className="seal-entry" key={s.id} data-seal={s.id}>
            <div className="seal-line">
              <div className="seal-item">
                <span className="seal-icon"><Stamp size={20} /></span>
                <div><strong>{s.name}</strong><small>{w[s.type]} · {s.id} · v{s.version}</small></div>
              </div>
              <Status code={onLoan ? 'LOANED' : s.state}>{onLoan ? w.LOANED : w[s.state]}</Status>
            </div>
            <div className="seal-line">
              <span className="muted">{w.keeper} · {s.keeperName}　{s.entityId} / {s.branchId} / {s.deptId}</span>
              {available.some(a => a.id === s.id) && <button className="secondary" disabled={busy} onClick={() => apply(s.id)}>{w.apply}</button>}
            </div>
            {!usableType(s.type) && <small>{t('仅登记，专职复核岗待配置。','僅登記，專職覆核職位待設定。','Registration only. Specialist review is not configured.')}</small>}
            {pendingChange && <Status code="PENDING">{t('变更待审批','變更待審批','Change pending')}</Status>}
            {s.canManage && !pendingChange && !onLoan && <div className="row">
              {actions(s).map(kind => <button key={kind} disabled={busy ||
                (kind === 'HANDOVER' && !keepers.some(k => k.id !== s.keeperId))}
                className={'secondary' + (kind === 'DESTROY' ? ' danger' : '')}
                onClick={() => show({ page:'change', kind, sealId:s.id })}>{w[kind]}</button>)}
            </div>}
          </article>
        })}
      </section>
      <div className="stack">
        <Guidance t={t} w={w} />
        {(registry.canCreate || actor.role === 'DIRECTOR') && <aside className="panel stack">
          <h3 className="section-title"><KeyRound size={18} />{w.changes}</h3>
          <p className="muted">{t('经理登记并指定保管人，总管批准后再单独申请启用。变更生效后，原许可失效。',
            '經理登記並指定保管人，總管批准後再單獨申請啟用。變更生效後，原許可失效。',
            'The manager registers a seal and assigns a custodian. Activation needs a separate review. Changes invalidate existing permits.')}</p>
          <button className="text-button" onClick={() => setTab('changes')}>{w.changes} · {changes.length}<ArrowRight size={16} /></button>
        </aside>}
      </div>
    </div>}

    {tab === 'changes' && <div className="seal-grid">
      <section className="panel">
        <h2 className="section-title">{w.changes} · {changes.length}</h2>
        {!changes.length && <div className="empty">{t('暂无变更提案','尚無變更提案','No change requests')}</div>}
        {[...changes].sort((a,b) => Number(b.canDecide) - Number(a.canDecide) ||
          Date.parse(b.createdAt) - Date.parse(a.createdAt)).map(c =>
          <article className="seal-entry" key={c.id} data-change={c.id}>
            <div className="seal-line">
              <strong>{w[c.kind]} · {c.sealName}</strong><Status code={c.status}>{w[c.status]}</Status>
            </div>
            <ChangeDetails change={c} locale={locale} w={w} />
            {c.canDecide && <div className="actions">
              <button className="secondary danger" disabled={busy} onClick={() => show({page:'review',id:c.id,decision:'REJECT'})}>{w.reject}</button>
              <button className="primary" disabled={busy} onClick={() => show({page:'review',id:c.id,decision:'APPROVE'})}>{w.approve}</button>
            </div>}
          </article>)}
      </section>
      <Guidance t={t} w={w} />
    </div>}

    {tab === 'requests' && <div className="seal-grid seal-records">
      <section className="panel">
        <div className="seal-line">
          <h2 className="section-title">{w.requests} · {visible.length}</h2>
          <select aria-label={t('筛选记录','篩選紀錄','Filter requests')} value={filter}
            onChange={e => {setFilter(e.target.value as typeof filter); select('')}}>
            <option value="all">{w.all}</option>
            <option value="todo">{t('待我处理','待我處理','Needs my action')}</option>
            <option value="risk">{t('异常与逾期','異常及逾期','Exceptions')}</option>
          </select>
        </div>
        {!visible.length && <div className="empty">{w.empty}</div>}
        <div className="seal-request-list">
          {visible.map(r => <button key={r.id} data-request={r.id} aria-pressed={r.id === selected?.id}
            onClick={() => select(r.id)}>
            <span className="seal-line"><strong>{r.title}</strong>{stage(r)}</span>
            <span className="muted">{r.sealName} · {w[r.mode]} · {r.applicant}</span>
            <small>{shownAt(r.createdAt, locale)}</small>
          </button>)}
        </div>
      </section>
      {selected ? <RequestDetails key={selected.id} r={selected} actor={actor} locale={locale} w={w}
        task={taskFor(selected)} badge={stage(selected)} now={now} busy={busy} openTask={openTask}
        purchase={purchases.find(p => p.id === selected.purchaseId)?.title}
        operate={operation => show({ page:'operation', operation, id:selected.id })} /> : <Guidance t={t} w={w} />}
    </div>}

    {dialog && <Modal title={title} label={w.close} close={close}>
      <div className="seal-root stack">
        {dialog.page === 'change' && (dialog.kind === 'CREATE' ? registry.canCreate :
          activeSeal && actions(activeSeal).includes(dialog.kind)) ?
          <ChangeForm kind={dialog.kind} seal={activeSeal} keepers={keepers} locale={locale}
            busy={busy} confirm={complete} /> :
        dialog.page === 'review' && proposal ?
          <div className="stack">
            <strong>{w[proposal.kind]} · {proposal.sealName}</strong>
            <ChangeDetails change={proposal} locale={locale} w={w} />
            <p className="seal-note">{dialog.decision === 'REJECT' ? t('驳回后台账保持不变。','駁回後臺帳保持不變。','The registry will remain unchanged.') :
              changeWarning(proposal.kind,t)}</p>
            <div className="actions">
              <button disabled={busy} className="secondary" onClick={close}>{w.cancel}</button>
              <button disabled={busy} className={'primary' + (dialog.decision === 'REJECT' || proposal.kind === 'DESTROY' ? ' danger' : '')}
                onClick={() => complete('seal.review',{id:proposal.id,decision:dialog.decision})}>{title}</button>
            </div>
          </div> :
        dialog.page === 'operation' && request && (
          dialog.operation === 'cancel' ? request.canCancel :
          dialog.operation === 'return' ? request.canReturn : request.canExecute && !expired(request,now)
        ) ? <OperationForm r={request} actor={actor} locale={locale} busy={busy}
              operation={dialog.operation} confirm={complete} title={title} /> :
          <p className="seal-risk">{t('记录已变化，请关闭后刷新核对。','紀錄已變更，請關閉後重新整理核對。','This record changed. Close and refresh before continuing.')}</p>}
      </div>
    </Modal>}
  </div>
}

function ChangeDetails({change:c,locale,w}: {change:Change; locale:Locale; w:Lexicon}) {
  return <div className="seal-meta">
    <span>{c.applicant} · {shownAt(c.createdAt,locale)}</span>
    <span>{w[c.sealType]} · {c.sealId}</span>
    {c.targetName && <span>{w.keeper} · {c.targetName}</span>}
  </div>
}

function changeWarning(kind: ChangeKind, t: T) {
  if (kind === 'CREATE') return t('登记通过后还需单独启用。','登記通過後還需單獨啟用。','Activation requires separate approval after registration.')
  if (kind === 'DESTROY') return t('销毁获批后不可恢复，现有许可作废。','銷毀獲批後無法復原，現有許可失效。','Destruction is permanent once approved. Existing permits will be void.')
  return t('批准后更新台账版本，旧许可立即失效。','批准後更新臺帳版本，舊許可立即失效。','Approval updates the register and invalidates earlier permits.')
}

function ChangeForm({kind, seal, keepers, locale, busy, confirm}: {
  kind: ChangeKind; seal?: Seal; keepers: RegistryView['keepers']; locale: Locale; busy: boolean; confirm: Confirm
}) {
  const t = translator(locale), w = words(locale)
  const [type, setType] = useState<SealType>('DEPARTMENT')
  const [name, setName] = useState('')
  const [keeperId, setKeeper] = useState('')
  const [checked, check] = useState(false)
  const needsKeeper = kind === 'CREATE' || kind === 'HANDOVER'
  const options = keepers.filter(k => k.id !== seal?.keeperId)
  const valid = (!needsKeeper || options.some(k => k.id === keeperId)) && (kind !== 'CREATE' || !!name.trim())
  function submit(e: FormEvent) {
    e.preventDefault()
    if (!checked || !valid || busy) return
    const payload = kind === 'CREATE' ? {kind,name:name.trim(),type,keeperId} :
      kind === 'HANDOVER' ? {kind,sealId:seal?.id,keeperId} : {kind,sealId:seal?.id}
    void confirm('seal.change',payload)
  }
  return <form className="stack" onSubmit={submit}>
    {seal && <div className="seal-meta"><strong>{seal.name} · v{seal.version}</strong>
      <span>{w[seal.type]} · {seal.id} · {w[seal.state]}</span><span>{w.keeper} · {seal.keeperName}</span></div>}
    {kind === 'CREATE' && <>
      <label className="field">{w.name}
        <input required maxLength={80} value={name} disabled={busy} onChange={e => {setName(e.target.value);check(false)}} />
      </label>
      <label className="field">{w.type}
        <select disabled={busy} value={type} onChange={e => {setType(e.target.value as SealType);check(false)}}>
          {sealTypes.map(k => <option key={k} value={k}>{w[k]}</option>)}
        </select>
        {!usableType(type) && <small>{t('本类型试点仅支持台账管理。','此類型試點僅支援臺帳管理。','This seal type is registry-only in the pilot.')}</small>}
      </label>
    </>}
    {needsKeeper && <label className="field">{kind === 'HANDOVER' ? t('新保管人','新保管人','New custodian') : w.keeper}
      <select required disabled={busy} value={keeperId} onChange={e => {setKeeper(e.target.value);check(false)}}>
        <option value="">{t('选择保管人','選擇保管人','Choose a custodian')}</option>
        {options.map(k => <option key={k.id} value={k.id}>{k.name} · {k.id}</option>)}
      </select>
    </label>}
    <p className="seal-note">{changeWarning(kind,t)}</p>
    <Checklist checked={checked} change={check}>{t('已核对变更，提交总管审批。','已核對變更，提交總管審批。','I verified this change for director review.')}</Checklist>
    <button className={'primary' + (kind === 'DESTROY' ? ' danger' : '')} disabled={busy || !valid || !checked}>{w.submit}</button>
  </form>
}

function ApplicationForm({seals,initial,purchases,actor,locale,now,busy,complete}: {
  seals: Seal[]; initial: string; purchases: SealView['purchases']; actor: Actor
  locale: Locale; now: number; busy: boolean; complete: Confirm
}) {
  const t = translator(locale), w = words(locale)
  const [id, choose] = useState(initial || seals.find(s => s.type === 'DEPARTMENT')?.id || seals[0].id)
  const [mode, setMode] = useState<Mode>('ELECTRONIC')
  const [title, setTitle] = useState('')
  const [body, setBody] = useState('')
  const [count, setCount] = useState('1')
  const [due, setDue] = useState(() => businessTime(now + 24 * 3600000))
  const [purchaseId, setPurchase] = useState('')
  const [review, setReview] = useState(false)
  const selected = seals.find(s => s.id === id)
  const purchase = purchases.find(p => p.id === purchaseId)
  const twoApprovals = mode === 'LOAN' || selected?.type === 'OFFICIAL'
  const dueMs = Date.parse(due + '+08:00')
  const latest = now + 7 * 86400000
  const validDue = mode !== 'LOAN' || (dueMs > now && dueMs <= latest)
  const valid = selected && !!title.trim() && !!body.trim() && validDue && (!purchaseId || purchase)
  const requested = mode === 'ELECTRONIC' ? 1 : Number(count)
  function submit(e: FormEvent) {
    e.preventDefault()
    if (!valid || busy) return
    if (!review) {setReview(true); return}
    const payload: Record<string, unknown> = {sealId:id,title:title.trim(),body,mode,count:requested}
    if (purchaseId) payload.purchaseId = purchaseId
    if (mode === 'LOAN') payload.dueAt = new Date(dueMs).toISOString()
    void complete('seal.apply',payload)
  }
  return <form className="panel stack" onSubmit={submit}>
    <div className="seal-line">
      <h2 className="section-title"><Stamp size={19} />{review ? t('核对用印内容','核對用印內容','Review request') : w.apply}</h2>
      <small>{dept(locale,actor.deptName)} · {actor.name}</small>
    </div>
    {review ? <>
      <strong>{title}</strong>
      <div className="seal-meta">
        <span>{selected?.name} · {w[mode]} · × {requested}</span>
        {mode === 'LOAN' && <span>{w.due} · {due.replace('T',' ')} UTC+8</span>}
        {purchase && <span>{w.purchaseLink} · {purchase.title} · {purchase.id}</span>}
      </div>
      <Original body={body} actor={actor} locale={locale} />
      {!valid && <p role="alert" className="seal-risk">{t('申请内容已失效，请返回核对。','申請內容已失效，請返回核對。','Details changed. Go back and check the request.')}</p>}
    </> : <>
      <label className="field">{w.name}
        <select disabled={busy} required value={selected?.id ?? ''} onChange={e => choose(e.target.value)}>
          {!selected && <option value="">{t('重新选择印章','重新選擇印章','Choose another seal')}</option>}
          {seals.map(s => <option key={s.id} value={s.id}>{s.name} · {w[s.type]} · {s.keeperName}</option>)}
        </select>
      </label>
      <div className="seal-pair">
        <label className="field">{t('用印方式','用印方式','Method')}
          <select disabled={busy} value={mode} onChange={e => setMode(e.target.value as Mode)}>
            {modes.map(m => <option value={m} key={m}>{w[m]}</option>)}
          </select>
        </label>
        <label className="field">{w.count}
          <select disabled={busy || mode === 'ELECTRONIC'} value={requested} onChange={e => setCount(e.target.value)}>
            {[1,2,3,4,5].map(v => <option key={v}>{v}</option>)}
          </select>
        </label>
      </div>
      {mode === 'LOAN' && <label className="field">{w.due} · UTC+8
        <input type="datetime-local" required disabled={busy} min={businessTime(now + 60000)}
          max={businessTime(latest)} value={due} onChange={e => setDue(e.target.value)} aria-invalid={!validDue} />
        <small>{t('请在未来 7 天内归还。','請於未來 7 天內歸還。','Choose a return time within the next 7 days.')}</small>
      </label>}
      <label className="field">{w.purchaseLink}
        <select disabled={busy || !purchases.length} value={purchaseId} onChange={e => setPurchase(e.target.value)}>
          <option value="">{purchases.length ? t('不关联','不關聯','None') :
            t('当前任职暂无已批采购','目前任職尚無已批採購','No approved purchases for this assignment')}</option>
          {purchases.map(p => <option key={p.id} value={p.id}>{p.title} · {p.id}</option>)}
        </select>
      </label>
      <label className="field">{t('文件标题','文件標題','Document title')}
        <input required maxLength={80} disabled={busy} value={title} onChange={e => setTitle(e.target.value)} />
      </label>
      <label className="field"><span className="seal-line">{w.original}<small>{body.length} / 2000</small></span>
        <textarea required rows={5} disabled={busy} maxLength={2000} value={body}
          placeholder={t('输入演示文本，核对时保留原文和换行。','輸入示範文字，核對時保留原文和換行。','Enter sample text. Line breaks are included in verification.')}
          onChange={e => setBody(e.target.value)} />
      </label>
    </>}
    <p className="seal-note">{twoApprovals ? t('经理审批 → 总管终审 → 保管人执行','經理審批 → 總管終審 → 保管人執行','Manager → Director → Custodian') :
      t('经理审批 → 保管人执行','經理審批 → 保管人執行','Manager → Custodian')}</p>
    <div className="actions">
      {review && <button type="button" className="secondary" disabled={busy} onClick={() => setReview(false)}>
        {t('返回修改','返回修改','Edit')}</button>}
      <button className="primary" disabled={busy || !valid}>{review ? w.submit : t('核对原文','核對原文','Review text')}<ArrowRight size={16} /></button>
    </div>
  </form>
}

// Highlight the changed span, retaining code points and all whitespace of the observed text.
function Difference({expected,observed,t}:{expected:string;observed:string;t:T}) {
  const comparison = useRef<HTMLDivElement>(null)
  // Keep the first change in view in both scroll panes without moving focus or scrolling the page.
  useLayoutEffect(() => {
    comparison.current?.querySelectorAll('mark').forEach(mark => {
      const pane = mark.parentElement!
      pane.scrollTop = mark.offsetTop - pane.clientHeight / 3
    })
  }, [expected, observed])
  const a=Array.from(expected), b=Array.from(observed)
  if(expected===observed)return null
  let start=0,endA=a.length,endB=b.length
  while(start<endA&&start<endB&&a[start]===b[start])start++
  while(endA>start&&endB>start&&a[endA-1]===b[endB-1]){endA--;endB--}
  const prefix = a.slice(0,start).join('')
  const lines = prefix.split('\n')
  const row = lines.length
  const column = Array.from(lines[row - 1]).length + 1
  const line = (label:string, v:string[], end:number) => <>
    <small>{label}</small>
    <p tabIndex={0} aria-label={label}>{prefix}<mark>{v.slice(start,end).join('') || t('〔空〕','〔空〕','[empty]')}</mark>{v.slice(end).join('')}</p>
  </>
  return <div className="seal-diff" ref={comparison}>
    <strong><AlertTriangle size={16} aria-hidden />{t('文本差异','文字差異','Text difference')} · {
      t('第 ' + row + ' 行，第 ' + column + ' 个字符','第 ' + row + ' 行，第 ' + column + ' 個字元','Line ' + row + ', character ' + column)
    }</strong>
    {line(t('终审定稿','終審定稿','Approved text'),a,endA)}
    {line(t('采集文本','擷取文字','Observed text'),b,endB)}
  </div>
}

function RequestDetails({r,actor,locale,w,task,badge,now,busy,purchase,openTask,operate}: {
  r:SealRequest; actor:Actor; locale:Locale; w:Lexicon; task?:Task; badge:ReactNode; now:number
  busy:boolean; purchase?:string; openTask:Props['openTask']; operate:(action:'execute'|'return'|'cancel')=>void
}) {
  const t = translator(locale)
  const permitExpired = expired(r,now)
  return <section className="panel stack">
    <div className="seal-line"><h2 className="section-title">{r.title}</h2>{badge}</div>
    <div className="seal-meta">
      <span>{r.applicant} · {r.sealName} · {w[r.mode]} · × {r.count}</span>
      <span>{r.id}</span>
      {r.purchaseId && <span>{w.purchaseLink} · {purchase && purchase + ' · '}{r.purchaseId}</span>}
      {r.dueAt && <span>{w.due} · {shownAt(r.dueAt,locale)} UTC+8</span>}
    </div>
    {r.stage === 'READY' && r.expiresAt && !permitExpired && <div className="seal-note">
      <Clock4 size={16} /> {t('许可截止','許可截止','Permit expires')} · {shownAt(r.expiresAt,locale)} UTC+8</div>}
    {(r.stage === 'EXPIRED' || r.stage === 'REVOKED' || permitExpired) && <div className="seal-risk">
      <AlertTriangle size={17} />{t('本次许可已失效，申请人可撤回重提。','本次許可已失效，申請人可撤回重提。','Permit no longer valid. The requester can withdraw and reapply.')}</div>}
    {overdue(r,now) && <div className="seal-risk"><AlertTriangle size={17} />
      {t('请立即联系借用人，归还前暂停其他用印。','請立即聯絡借用人，歸還前暫停其他用印。','Contact the borrower now. Further use is blocked until return.')}</div>}
    {r.stage === 'FLAGGED' && <div className="seal-risk"><AlertTriangle size={17} />
      {t('正文或次数有差异，需人工核查，未生成成功证明。','原文或次數有差異，需人工核查，未產生成功證明。','Text or count differs. Manual review required. No success receipt issued.')}</div>}
    {r.comparison&&<div className="stack">
      <p className="seal-note">{t('登记差异时已自动停用，恢复使用须重新审批。','登記差異時已自動停用，恢復使用須重新審批。','Automatically suspended on discrepancy. Reactivation requires approval.')}</p>
      <span>{t('核准次数','核准次數','Approved uses')} {r.count} · {t('实际次数','實際次數','Observed uses')} {r.comparison.actualCount}</span>
      <Difference expected={r.body} observed={r.comparison.observedText} t={t}/>
    </div>}
    {r.stage === 'ARCHIVED' && <p className="seal-note"><Archive size={16} /> {t('演示记录已归档。','示範紀錄已歸檔。','Demo record archived.')}</p>}
    <h3 className="seal-subheading"><LockKeyhole size={15} />{w.original}</h3>
    <Original body={r.body} actor={actor} locale={locale} digest={r.digest} />
    <div className="actions">
      {task && r.stage === 'PENDING' && (task.canDecide || task.canWithdraw) &&
        <button disabled={busy} className="primary" onClick={() => openTask(task)}>
          <ClipboardCheck size={16} />{task.canDecide ? t('查看并审批','檢視並審批','Review and decide') : t('查看审批单','檢視審批單','Open approval')}</button>}
      {r.canCancel && r.stage !== 'PENDING' &&
        <button className="secondary danger" disabled={busy} onClick={() => operate('cancel')}><Undo2 size={16} />{w.cancelPermit}</button>}
      {r.canExecute && !permitExpired && <button className="primary" disabled={busy} onClick={() => operate('execute')}>
        <Stamp size={16} />{actionTitle(r.mode,w)}</button>}
      {r.canReturn && <button className="primary" disabled={busy} onClick={() => operate('return')}>
        <Undo2 size={16} />{w.returned}</button>}
    </div>
  </section>
}

function OperationForm({r,operation,actor,locale,busy,title,confirm}: {
  r:SealRequest; operation:'execute'|'return'|'cancel'; actor:Actor; locale:Locale
  busy:boolean; title:string; confirm:Confirm
}) {
  const t = translator(locale), w = words(locale)
  const [before, setBefore] = useState('')
  const [after, setAfter] = useState('')
  const [actual, setActual] = useState('')
  const [checked, check] = useState(false)
  const needBefore = operation === 'execute' && r.mode !== 'ELECTRONIC'
  const needAfter = operation === 'return' || (operation === 'execute' && r.mode === 'ONSITE')
  const beforeOK = !needBefore || before === r.body
  const countOK = !needAfter || (actual !== '' && Number.isInteger(+actual) && +actual >= 0 && +actual <= 99)
  const mismatch = needAfter && (after !== r.body || (actual !== '' && Number(actual) !== r.count))
  const allowed = beforeOK && countOK && checked && !busy
  function submit(e:FormEvent) {
    e.preventDefault()
    if (!allowed) return
    const payload: Record<string,unknown> = {id:r.id}
    if (needBefore) payload.beforeText = before
    if (needAfter) {payload.afterText = after; payload.actualCount = +actual}
    if (operation === 'cancel') payload.decision = 'WITHDRAW'
    void confirm(operation === 'cancel' ? 'seal.decide' : 'seal.' + operation,payload)
  }
  function capture(prior: boolean) {
    const set = prior ? setBefore : setAfter
    return <div className="stack seal-capture">
      <label className="field">{prior ? t('用印前采集文本','用印前擷取文字','Before-use text') :
        t('用印后采集文本','用印後擷取文字','After-use text')}
        <textarea maxLength={2000} rows={3} disabled={busy} value={prior ? before : after}
          onChange={e => {set(e.target.value); check(false)}} />
      </label>
      <button type="button" className="text-button" disabled={busy} onClick={() => {set(r.body);check(false)}}>
        <FileText size={15} />{t('模拟采集相同文本','模擬擷取相同文字','Simulate matching text')}</button>
    </div>
  }
  return <form className="stack" onSubmit={submit}>
    <div className="seal-meta"><strong>{r.title}</strong>
      <span>{r.sealName} · {r.applicant} · {w[r.mode]} · × {r.count}</span>
      {r.dueAt && <span>{w.due} · {shownAt(r.dueAt,locale)} UTC+8</span>}
    </div>
    <Original body={r.body} actor={actor} locale={locale} digest={r.digest} />
    {operation === 'cancel' && <p className="seal-note">
      {t('撤回后本次许可不能再次使用。','撤回後本次許可無法再用。','Withdrawal invalidates this permit.')}</p>}
    {operation === 'execute' && r.mode === 'ELECTRONIC' && <p className="seal-note">{w.restriction}</p>}
    {operation === 'execute' && r.mode === 'LOAN' && <p className="seal-note">
      {t('借出期间暂停该章的其他用印和变更。','借出期間暫停該章其他用印及變更。','Other uses and registry changes are blocked until return.')}</p>}
    {needBefore && capture(true)}
    {!beforeOK && before !== '' && <div className="seal-risk" role="alert">
      {t('用印前文本与原文不符，禁止执行。','用印前文字與原文不符，禁止執行。','Before-use text differs. Execution blocked.')}</div>}
    {!beforeOK && before!=='' && <Difference expected={r.body} observed={before} t={t}/>}
    {needAfter && <>
      {capture(false)}
      <label className="field">{t('实际用印次数','實際用印次數','Actual uses')}
        <input type="number" min={0} max={99} required disabled={busy} value={actual}
          onChange={e => {setActual(e.target.value);check(false)}} />
      </label>
      {mismatch && <Difference expected={r.body} observed={after} t={t}/>}
      {mismatch && <div role="status" className="seal-risk"><AlertTriangle size={17} />
        {t('文本或次数不符将记为异常并立即停用此章。','文字或次數不符將記為異常並立即停用此章。','A text or count mismatch will suspend this seal immediately.')}</div>}
    </>}
    <Checklist checked={checked} change={check}>{mismatch ?
      t('确认按实际差异登记，不出具成功证明。','確認依實際差異登記，不出具成功證明。','Record the discrepancy without issuing a success receipt.') :
      t('我已核对原文和本次操作。','我已核對原文及此次操作。','I verified the original text and this action.')}</Checklist>
    <button className={'primary' + (mismatch || operation === 'cancel' ? ' danger' : '')} disabled={!allowed}>
      <Check size={16} />{mismatch ? t('确认登记差异','確認登記差異','Record discrepancy') : title}</button>
  </form>
}
