import { useEffect, useRef, useState, type ClipboardEvent } from 'react'
import { Check, Clock4, FileText, Forward, Headphones, LockKeyhole, Mail, MessageCircle, ScanLine, Send, X } from 'lucide-react'
import { tr, type PanelProps } from './shared'
import { LiveSupportMonitor } from './SupportMonitor'
import type { Fault } from './api'
import './CollabPanel.css'
import './document-theme.css'
import { dept } from './labels'

type Tab = 'im' | 'mail' | 'docs' | 'ticket'
type Doc = { id: string; title: string; classification: 'INTERNAL' | 'RESTRICTED' }
type Contact = { id: string; name: string; deptName: string }
type Mail = {
  id: string; subject: string; contents: string; sender: string; channel: 'IM' | 'MAIL'
  unread: boolean; sent: boolean; createdAt: string; documentId?: string; sourceId?: string
}
type Delivery = { message: Mail; to: string[]; cc: string[]; bcc: string[]; forwardTargets: string[] }
type Route = { site: string; category: string; queue: string }
type Ticket = Route & {
  id: string; state: string; createdAt: string; updatedAt?: string; reports?: number; p0?: boolean; incidentId?: string
}
export type CollabData = {
  unread: number
  canMonitor: boolean
  contacts: Contact[]; messages: Delivery[]; canBcc: boolean; documents: Doc[]
  preview?: { id: string; contents: string; watermark: string; expiresAt: string }
  tickets: Ticket[]; routes: Route[]; incidents: Ticket[]
}

type Props = PanelProps<CollabData> & {
  onTab: (tab:Tab)=>void; sources:string[]; onOvertime:(incidentId:string)=>void
  onCompliance?:()=>void; onSessionExpired?:(fault:Fault)=>void
}

// Native text controls insert only the plain representation and preserve undo, selection and maxlength.
function plainTextPaste(event: ClipboardEvent<HTMLInputElement | HTMLTextAreaElement>) {
  if (!event.clipboardData.types.includes('text/plain')) event.preventDefault()
}

export default function CollabPanel(props: Props) {
  return <Workspace key={props.actor.assignmentId} {...props} />
}

function Workspace({ data, locale, actor, busy, run, initial, onTab, sources, onOvertime, onCompliance, onSessionExpired }: Props) {
  const t = (cn: string, tw: string, en: string) => tr(locale, cn, tw, en)
  const dt = (iso: string) => new Date(iso).toLocaleString(locale, {
    month: 'short', day: 'numeric', hour: '2-digit', minute: '2-digit', timeZone: 'Asia/Shanghai'
  })
  const model: CollabData = data
  const tabs = [
    { key: 'mail', icon: Mail, label: t('内部邮件', '內部郵件', 'Mail') },
    { key: 'im', icon: MessageCircle, label: t('即时消息', '即時訊息', 'Chat') },
    { key: 'docs', icon: FileText, label: t('部门文档', '部門文件', 'Documents') },
    { key: 'ticket', icon: Headphones, label: t('服务台', '服務台', 'Service desk') }
  ] as const
  const tab = tabs.find(i => i.key === initial)?.key ?? 'mail'
  const panel = useRef<HTMLDivElement>(null)
  const [opened, setOpened] = useState('')
  const [requested, setRequested] = useState('')
  const [forward, setForward] = useState('')
  const [to, setTo] = useState('')
  const [cc, setCc] = useState('')
  const [bcc, setBcc] = useState('')
  const [subject, setSubject] = useState('')
  const [contents, setContents] = useState('')
  const [attachment, setAttachment] = useState('')
  // Diagnostic tickets can only originate from the dedicated error report flow.
  const routes = model.routes.filter(r => r.site !== 'OA-SERVICE' && r.category !== 'DIAGNOSTIC')
  const [site, setSite] = useState(routes[0]?.site ?? '')
  const [category, setCategory] = useState('OA')
  const chat = tab === 'im'
  const messages = model.messages.filter(item => item.message.channel === (chat ? 'IM' : 'MAIL'))
  const source = messages.find(item => item.message.id === forward)
  const preview = model.preview?.id === requested ? model.preview : undefined
  // The server appends the short preview reference to the visible watermark.
  const previewRef = preview?.watermark.match(/\b[0-9a-f]{8}$/i)?.[0]
  const title = (id: string) => model.documents.find(doc => doc.id === id)?.title
  const display = (id: string) => id === actor.assignmentId ? actor.name :
    model.contacts.find(person => person.id === id)?.name ?? t('受限', '受限', 'Restricted')

  useEffect(() => {
    if (!preview) return
    const timer = window.setTimeout(() => setRequested(''), Math.max(0, Date.parse(preview.expiresAt) - Date.now()))
    return () => window.clearTimeout(timer)
  }, [preview])

  function clearDraft() {
    setForward(''); setTo(''); setCc(''); setBcc(''); setSubject(''); setContents(''); setAttachment('')
  }
  function switchTab(next: Tab) {
    if (tab === next) return
    if ((contents || subject || attachment) && !window.confirm(t('放弃未发送的草稿？', '放棄未傳送的草稿？', 'Discard this draft?'))) return
    clearDraft(); onTab(next); setOpened(''); setRequested('')
  }
  async function openDoc(id: string) {
    setRequested('')
    if (await run('collab.preview', { id }) && panel.current) {
      setRequested(id); onTab('docs')
    }
  }
  async function send() {
    const payload: Record<string, unknown> = { channel: chat ? 'IM' : 'MAIL', to: [to] }
    if (!chat && cc) payload.cc = [cc]
    if (!chat && bcc) payload.bcc = [bcc]
    if (source) payload.sourceId = source.message.id
    else {
      if (!chat) payload.subject = subject
      payload.contents = contents
      if (attachment) payload.documentId = attachment
    }
    if (await run('collab.send', payload)) clearDraft()
  }
  function address(label: string, current: string, change: (value: string) => void, required = false) {
    return <label className="field">{label}
      <select required={required} value={current} onChange={e => change(e.target.value)}>
        <option value="">{required ? t('选择联系人', '選擇聯絡人', 'Select a contact') : '—'}</option>
        {model.contacts.filter(c => !source || source.forwardTargets.includes(c.id)).map(c =>
          <option key={c.id} value={c.id} disabled={current !== c.id && [to, cc, bcc].includes(c.id)}>
            {c.name} · {dept(locale,c.deptName)}
          </option>)}
      </select>
    </label>
  }

  const route = routes.find(r => r.site === site && r.category === category)
  const locations: Record<string, string> = {
    'OA-SERVICE': t('OA 系统服务', 'OA 系統服務', 'OA service'),
    'SH-A03': t('上海园区 · A 座 3 层', '上海園區 · A 座 3 樓', 'Shanghai · A, floor 3'),
    'SH-B08': t('上海园区 · B 座 8 层', '上海園區 · B 座 8 樓', 'Shanghai · B, floor 8')
  }
  const categories: Record<string, string> = {
    DIAGNOSTIC: t('IT · 异常诊断', 'IT · 異常診斷', 'IT · Error report'),
    OA: t('IT · OA 无法访问', 'IT · OA 無法存取', 'IT · OA unavailable'),
    VPN: t('IT · VPN 断连', 'IT · VPN 中斷', 'IT · VPN disconnected'),
    EQUIPMENT: t('IT · 设备报修', 'IT · 設備報修', 'IT · Equipment repair'),
    LIGHT: t('行政 · 照明故障', '行政 · 照明故障', 'Facilities · Lighting failure'),
    AC: t('行政 · 空调异常', '行政 · 空調異常', 'Facilities · Air conditioning')
  }
  const states: Record<string, string> = {
    OPEN: t('已受理', '已受理', 'Received'), PROCESSING: t('处理中', '處理中', 'In progress'),
    RESOLVED: t('待验收', '待驗收', 'Awaiting confirmation'), CLOSED: t('已确认', '已確認', 'Confirmed')
  }
  function ticketList(rows: Ticket[], handler: boolean) {
    return rows.length ? rows.map(item => <article className="cl-ticket" key={item.id}>
      <div className="cl-line"><strong>{item.p0 && <span className="pill danger">P0</span>} {categories[item.category] ?? item.category}</strong><span className="pill">{states[item.state] ?? item.state}</span></div>
      <span>{locations[item.site]} · {item.queue}</span>
      <div className="cl-identifiers">
        {!handler && <span>{t('回执号','回執號','Request ID')} <code dir="ltr">{item.id}</code></span>}
        {(handler || item.incidentId) && <span>{t('主工单号','主工單號','Incident ID')} <code dir="ltr">{handler ? item.id : item.incidentId}</code></span>}
      </div>
      {!handler && item.p0 && item.incidentId && sources.includes(item.incidentId) &&
        <button className="text-button" disabled={busy} onClick={()=>onOvertime(item.incidentId!)}>
          {t('补报加班','補報加班','Claim overtime')} · {item.incidentId}</button>}
      <div className="cl-line">
        <span className="muted">{dt(item.updatedAt ?? item.createdAt)}
          {handler && ' · ' + item.reports + t(' 条上报', ' 則回報', ' reports')}
        </span>
        {handler ? <button className="secondary" disabled={busy} onClick={() => run('collab.progress',
          { id: item.id, state: item.state === 'OPEN' ? 'PROCESSING' : 'RESOLVED' })}>
          {item.state === 'OPEN' ? t('接单', '接單', 'Accept') : t('标记恢复', '標記恢復', 'Mark restored')}
        </button> : item.state === 'RESOLVED' && <button className="secondary" disabled={busy}
          onClick={() => run('collab.confirm', { id: item.id })}>
          <Check size={16} />{t('验收通过', '驗收通過', 'Confirm fix')}
        </button>}
      </div>
    </article>) : <div className="empty">{t('还没有报修记录', '尚無報修記錄', 'No requests yet')}</div>
  }

  return <div className="cl-root stack" ref={panel}>
    <div className="cl-tabs" role="group" aria-label={t('协作频道', '協作頻道', 'Collaboration')}>
      {tabs.map(({ key, label, icon: Icon }) => {
        const count = model.messages.filter(x => x.message.channel === key.toUpperCase() && x.message.unread).length
        return <button key={key} disabled={busy} aria-pressed={key === tab} onClick={() => switchTab(key)}>
          <Icon size={17} />{label}{count > 0 && <span>{count}</span>}
        </button>
      })}
    </div>

    {(chat || tab === 'mail') && <div className="cl-grid">
      <section className="panel cl-list">
        <div className="cl-line">
          <h2 className="section-title">{chat ? t('消息记录','訊息記錄','Chat history') : t('往来邮件','往來郵件','Mailbox')}</h2>
          <span className="muted">{dept(locale,actor.deptName)} · {actor.name}</span>
        </div>
        {!messages.length && <div className="empty">{t('暂无往来记录', '暫無往來記錄', 'No messages yet')}</div>}
        {messages.map(({ message: m, to: targets, cc: copy, bcc: hidden, forwardTargets }) =>
          <article className="cl-message" key={m.id}>
            <button className="cl-row" disabled={busy} aria-expanded={opened === m.id}
              onClick={async () => {
                if (opened === m.id) setOpened('')
                else if (!m.unread || await run('collab.read', { id: m.id })) setOpened(m.id)
              }}>
              <span className="cl-line">
                <strong>{m.unread && <i aria-label={t('未读','未讀','Unread')} />}
                  {m.sent ? '→ ' + targets.map(display).join(', ') : display(m.sender)}</strong>
                <time className="muted">{dt(m.createdAt)}</time>
              </span>
              <span className="cl-ellipsis">
                {m.documentId && <FileText size={14} />}{m.sourceId && <Forward size={14} />}{m.subject || m.contents}
              </span>
            </button>
            {opened === m.id && <div className="cl-body">
              {!chat && <div className="muted">
                {targets.length > 0 && <div>{t('收件人','收件人','To')} · {targets.map(display).join(', ')}</div>}
                {copy.length > 0 && <div>CC · {copy.map(display).join(', ')}</div>}
                {hidden.length > 0 && <div>BCC · {hidden.map(display).join(', ')}</div>}
              </div>}
              <p className="cl-plain" dir="auto">{m.contents}</p>
              <div className="row">
                {m.documentId && <button disabled={busy} className="secondary" onClick={() => openDoc(m.documentId!)}>
                  <LockKeyhole size={15} />{title(m.documentId)}
                </button>}
                {forwardTargets.length > 0 && <button disabled={busy || !!(subject || contents || attachment)}
                  className="secondary" onClick={() => {
                    clearDraft(); setForward(m.id); setTo(forwardTargets[0])
                    document.getElementById('cl-compose')?.scrollIntoView({ block: 'nearest' })
                  }}>
                  <Forward size={15} />{t('受控转发','受控轉寄','Forward')}
                </button>}
              </div>
            </div>}
          </article>)}
      </section>
      <form id="cl-compose" className="panel stack" onSubmit={event => { event.preventDefault(); void send() }}>
        <div className="cl-line">
          <h2 className="section-title">{source ? t('转发原件','轉寄原件','Forward original') :
            chat ? t('发送消息','傳送訊息','New message') : t('写邮件','撰寫郵件','New mail')}</h2>
          {source && <button type="button" className="secondary" onClick={clearDraft}>{t('取消','取消','Cancel')}</button>}
        </div>
        {address(t('收件人','收件人','To'), to, setTo, true)}
        {!chat && <div className="cl-copy">{address(t('抄送','副本','CC'), cc, setCc)}
          {model.canBcc && address(t('密送','密件副本','BCC'), bcc, setBcc)}</div>}
        {source ? <div className="cl-note">
          <strong>{source.message.subject}</strong>
          <p>{t('原件及附件保持不变，仅可转给原可见收件人。','原件及附件保持不變，僅可轉寄給原可見收件人。','The original and its attachments can only go to eligible original recipients.')}</p>
        </div> : <>
          {!chat && <label className="field">{t('主题','主旨','Subject')}
            <input maxLength={120} required value={subject} onPaste={plainTextPaste} onChange={e => setSubject(e.target.value)} />
          </label>}
          <div className="field">
            <label htmlFor="cl-contents">{chat ? t('消息','訊息','Message') : t('正文','內文','Body')}</label>
            <textarea id="cl-contents" className="cl-plain" dir="auto" maxLength={4000} required rows={4} value={contents}
              aria-describedby={chat ? undefined : 'cl-paste-hint'}
              onPaste={plainTextPaste} onChange={e => setContents(e.target.value)} />
            {!chat && <small id="cl-paste-hint">{t('仅粘贴纯文本，保留换行。','僅貼上純文字，保留換行。','Paste plain text only. Line breaks are preserved.')}</small>}
          </div>
          <label className="field">{t('本部门资料引用','本部門文件引用','Department reference')}
            <select value={attachment} onChange={e => setAttachment(e.target.value)}>
              <option value="">{t('不附资料','不附文件','None')}</option>
              {model.documents.filter(d => d.classification === 'INTERNAL')
                .map(d => <option key={d.id} value={d.id}>{d.title}</option>)}
            </select>
          </label>
        </>}
        <div className="cl-line">
          <span className="muted">{t('仅同部门同级或直属上下级','限同部門同級或直屬上下級','Peers or direct reporting lines only')}</span>
          <button className="primary" disabled={busy || !to || !!(forward && !source)}><Send size={16} />{t('发送','傳送','Send')}</button>
        </div>
      </form>
    </div>}

    {tab === 'docs' && <div className="cl-grid">
      <section className="panel">
        <h2 className="section-title">{dept(locale,actor.deptName)}</h2>
        {onCompliance&&<div className="cl-note">
          <p>{t('查阅部门机密还需完成本岗位的制度签收与测验。','查閱部門機密還須完成本職位的制度簽收及測驗。','Restricted documents also require a policy acknowledgement and quiz for this assignment.')}</p>
          <button className="text-button" data-open="compliance" disabled={busy} onClick={onCompliance}>
            {t('前往合规培训','前往合規培訓','Open compliance training')}
          </button>
        </div>}
        {model.documents.map(doc => <article key={doc.id} className="cl-ticket">
          <strong>{doc.title}</strong>
          <div className="cl-line">
            <span className="muted">{doc.classification === 'INTERNAL' ? t('内部','內部','Internal') :
              t('部门机密 · 管理岗','部門機密 · 管理職','Restricted · Managers')}</span>
            <button className="secondary" disabled={busy} onClick={() => openDoc(doc.id)}>
              <LockKeyhole size={15} />{t('在线预览','線上預覽','Preview')}
            </button>
          </div>
        </article>)}
      </section>
      <section className="panel cl-reader">
        {preview ? <>
          <div className="cl-line">
            <strong>{title(preview.id)}</strong>
            <button className="secondary" onClick={() => setRequested('')} aria-label={t('关闭','關閉','Close')}><X size={16} /></button>
          </div>
          <div className="doc-paper cl-document">
            <p tabIndex={0} aria-label={title(preview.id)}>{preview.contents}</p>
            <span className="doc-mark cl-mark">{preview.watermark}</span>
          </div>
          <small className="doc-trace">
            {previewRef && <span><ScanLine size={15} aria-hidden />{t('预览流水','預覽流水','Preview ID')} · {previewRef}</span>}
            <span><Clock4 size={15} aria-hidden />{t('有效至','有效至','Expires')}
              <time dateTime={preview.expiresAt}>{new Date(preview.expiresAt).toLocaleTimeString(locale, {
                hourCycle: 'h23', timeZone: 'Asia/Shanghai'
              })} UTC+8</time>
            </span>
          </small>
        </> : <div className="empty"><LockKeyhole size={22} />
          <p>{t('选择文档，带水印预览 90 秒。','選取文件，加浮水印預覽 90 秒。','Choose a document for a 90-second watermarked preview.')}</p>
        </div>}
      </section>
    </div>}

    {tab === 'ticket' && model.canMonitor && <LiveSupportMonitor locale={locale} onSessionExpired={onSessionExpired}/>}
    {tab === 'ticket' && <div className="cl-grid">
      <form className="panel stack" onSubmit={e => { e.preventDefault(); void run('collab.ticket', { site, category }) }}>
        <h2 className="section-title">{t('提交报修','提交報修','Report an issue')}</h2>
        <label className="field">{t('实际故障地点','實際故障地點','Affected location')}
          <select required value={site} onChange={e => setSite(e.target.value)}>
            {[...new Set(routes.map(r => r.site))].map(id => <option key={id} value={id}>{locations[id]}</option>)}
          </select>
        </label>
        <label className="field">{t('故障类别','故障類別','Issue')}
          <select required value={category} onChange={e => setCategory(e.target.value)}>
            {routes.filter(r => r.site === site).map(r => <option key={r.category} value={r.category}>{categories[r.category]}</option>)}
          </select>
        </label>
        <div className="cl-note">{t('服务队列','服務佇列','Service queue')} · {route?.queue}</div>
        <div className="cl-line">
          <span className="muted">{t('同地点同类故障在 5 分钟内合并。','同地點同類故障在 5 分鐘內合併。','Same issue and location are grouped for 5 minutes.')}</span>
          <button className="primary" disabled={busy || !route}>{t('提交报修','提交報修','Submit')}</button>
        </div>
      </form>
      <div className="stack">
        <section className="panel">
          <h2 className="section-title">{t('我的回执','我的回執','My requests')}</h2>
          {ticketList(model.tickets, false)}
        </section>
        {model.incidents.length > 0 && <section className="panel">
          <h2 className="section-title">{t('值班队列','值班佇列','On duty')}</h2>
          {ticketList(model.incidents, true)}
        </section>}
      </div>
    </div>}
  </div>
}
