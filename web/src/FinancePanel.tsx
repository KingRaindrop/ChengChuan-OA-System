import { useState, type FormEvent } from 'react'
import { ArrowRight, ClipboardList, ReceiptText, ShoppingBag, Wallet } from 'lucide-react'
import { tr, type PanelProps, type Task } from './shared'
import './FinancePanel.css'
import { dept } from './labels'

export type FinanceView = {
  limitCents: number
  heldCents: number
  usedCents: number
  availableCents: number
  canSubmit: boolean
  budgetConfigured?: boolean
  details: Record<string, { project: string; invoiceTail: string; amountCents: number }>
}

function toCents(raw: string) {
  const value = /^(\d{1,6})(?:\.(\d{1,2}))?$/.exec(raw.trim())
  if (!value) return 0
  return Number(value[1]) * 100 + Number((value[2] || '').padEnd(2, '0'))
}

export default function FinancePanel(props: PanelProps<FinanceView>) {
  return <FinanceWorkspace key={props.actor.assignmentId + ':' + props.initial} {...props} />
}

function FinanceWorkspace({ actor, locale, data, run, busy, tasks, openTask, initial }: PanelProps<FinanceView>) {
  const t = (cn: string, tw: string, en: string) => tr(locale, cn, tw, en)
  const [purchase, setPurchase] = useState(initial === 'purchase')
  const [title, setTitle] = useState('')
  const [amount, setAmount] = useState('')
  const [reference, setReference] = useState('')
  const [filter, setFilter] = useState('ALL')
  const budget: FinanceView = data
  const fmt = new Intl.NumberFormat(locale, { style: 'currency', currency: 'CNY', currencyDisplay: 'narrowSymbol' })
  const money = (value: number) => fmt.format(value / 100)
  const cents = toCents(amount)
  const key = reference.normalize('NFKC').replace(/[\s_-]/g, '').toUpperCase()
  const validKey = (purchase ? /^[A-Z0-9]{2,48}$/ : /^[A-Z0-9]{6,64}$/).test(key)
  const tooMuch = cents > budget.availableCents
  const valid = budget.canSubmit && !!title.trim() && validKey && cents > 0 && !tooMuch
  const expenseLabel = t('费用报销', '費用報銷', 'Expense')
  const purchaseLabel = t('采购申请', '採購申請', 'Purchase')
  const entries = tasks.filter(x => (x.kind === 'PURCHASE' || x.kind === 'EXPENSE') && (filter === 'ALL' || x.kind === filter))
  const pct = (value: number) => String(100 * value / Math.max(budget.limitCents, 1)) + '%'
  const stages: Record<string, string> = {
    FIN_MANAGER: t('待经理审批', '待經理審批', 'Manager review'),
    FIN_DIRECTOR: t('待分部总管审批', '待分部總管審批', 'Director review'),
    FIN_CONTROL: t('待补财务内控岗', '待補財務內控崗', 'Finance reviewer needed'),
    FIN_COMMITTEE: t('待补内控和委员会', '待補內控和委員會', 'Finance and committee needed'),
    FIN_BLOCKED: t('需重新指派', '需重新指派', 'Reassignment needed'),
    FIN_COMMITTED: t('已批 · 保留冻结', '已批 · 保留凍結', 'Approved · reserved'),
    FIN_USED: t('已批 · 预算已用', '已批 · 預算已用', 'Approved · budget used'),
  }
  function stage(task: Task) {
    if (task.status === 'WITHDRAWN') return t('已撤回 · 已释放', '已撤回 · 已釋放', 'Withdrawn · released')
    if (task.status === 'REJECTED') return t('已驳回 · 已释放', '已駁回 · 已釋放', 'Rejected · released')
    return stages[task.progress] || t('待处理', '待處理', 'Pending')
  }
  function reset() {
    setTitle('')
    setAmount('')
    setReference('')
  }
  async function submit(event: FormEvent) {
    event.preventDefault()
    if (!valid || busy) return
    const ok = await run(purchase ? 'finance.purchase' : 'finance.expense', {
      title: title.trim(), amountCents: cents, [purchase ? 'project' : 'invoiceNo']: reference.trim()
    })
    if (ok) { reset(); setFilter('ALL') }
  }

  return <div className="fin-root stack">
    <section className="panel fin-budget">
      <div>
        <h2 className="section-title"><Wallet size={18} />{dept(locale,actor.deptName)} · {t('可用预算', '可用預算', 'Available budget')}</h2>
        <strong>{money(budget.availableCents)}</strong>
      </div>
      <div>
        <div className="fin-meter" aria-hidden="true">
          <span style={{ width: pct(budget.usedCents) }} />
          <span style={{ width: pct(budget.heldCents) }} />
        </div>
        <dl>
          <div><dt>{t('已用', '已用', 'Used')}</dt><dd>{money(budget.usedCents)}</dd></div>
          <div><dt>{t('冻结', '凍結', 'Reserved')}</dt><dd>{money(budget.heldCents)}</dd></div>
          <div><dt>{t('总额', '總額', 'Total')}</dt><dd>{money(budget.limitCents)}</dd></div>
        </dl>
      </div>
    </section>

    <div className="fin-grid">
      <form className="panel stack" onSubmit={submit}>
        <div className="fin-tabs">
          {[false, true].map(isPurchase => <button type="button" key={String(isPurchase)}
            disabled={busy} aria-pressed={purchase === isPurchase}
            onClick={() => { if (purchase !== isPurchase) { setPurchase(isPurchase); reset() } }}>
            {isPurchase ? <ShoppingBag size={17} /> : <ReceiptText size={17} />}
            {isPurchase ? purchaseLabel : expenseLabel}
          </button>)}
        </div>
        {budget.budgetConfigured === false ? <p className="fin-note" role="status">{t(
          '本部门尚未配置预算，暂不能发起申请。',
          '本部門尚未設定預算，暫時無法提出申請。',
          'Requests are unavailable until a budget is set for this department.'
        )}</p> : !budget.canSubmit ? <p className="fin-note" role="status">{t(
          '当前席位无独立上级，暂不能发起。可在单据列表处理待办。',
          '目前席位無獨立上級，暫不能發起。可在單據清單處理待辦。',
          'No independent supervisor is available for this seat. You can still review assigned requests.'
        )}</p> : <>
          <label className="field">{t('事由', '事由', 'Purpose')}
            <input required maxLength={80} value={title} disabled={busy} onChange={e => setTitle(e.target.value)}
              placeholder={purchase ? t('采购物品与用途', '採購物品與用途', 'Item and intended use') : t('简述费用用途', '簡述費用用途', 'Brief expense description')} />
          </label>
          <label className="field">{t('含税金额（元）', '含稅金額（元）', 'Amount incl. tax (CNY)')}
            <input required inputMode="decimal" placeholder="0.00" maxLength={9} value={amount} disabled={busy}
              onChange={e => setAmount(e.target.value)} aria-invalid={!!amount && (!cents || tooMuch)} />
            {amount && (!cents || tooMuch) && <small className="fin-alert" role="alert">
              {tooMuch ? t('超出部门可用预算', '超出部門可用預算', 'Exceeds available budget')
                : t('请输入正数，最多两位小数', '請輸入正數，最多兩位小數', 'Use a positive amount with up to two decimals')}
            </small>}
          </label>
          <label className="field">{purchase ? t('项目编号', '專案編號', 'Project code') : t('模拟票据号码', '模擬票據號碼', 'Test invoice number')}
            <input required maxLength={64} value={reference} autoComplete="off" disabled={busy} onChange={e => setReference(e.target.value)}
              placeholder={purchase ? 'PRJ-001' : 'TEST-000001'} aria-invalid={!!reference && !validKey} />
            <small className={reference && !validKey ? 'fin-alert' : 'muted'}>
              {purchase ? t('2–48 位英文字母或数字，同项目合并判档', '2–48 位英文字母或數字，同專案合併判檔', '2–48 letters or digits. Project totals determine review.')
                : t('6–64 位英文字母或数字，跨部门查重', '6–64 位英文字母或數字，跨部門查重', '6–64 letters or digits. Checked across departments.')}
            </small>
          </label>
          <div className="fin-note" aria-live="polite">
            {purchase ? t('关联采购合计满 1 万元需内控复核。试点缺岗时暂停，申请人可撤回。',
              '關聯採購合計滿 1 萬元需內控複核。試點缺崗時暫停，申請人可撤回。',
              'Related purchases of ¥10,000 or more wait for a finance reviewer. You can withdraw a paused request.')
              : t('批准后计入试点预算已用。仅使用模拟票据，不验真、不付款。',
                '批准後計入試點預算已用。僅使用模擬票據，不驗真、不付款。',
                'Approval uses the pilot budget. Use test invoices only. No verification or payment.')}
          </div>
          <button className="primary" disabled={busy || !valid} type="submit">
            {t('提交并冻结预算', '提交並凍結預算', 'Submit and reserve budget')}
          </button>
        </>}
      </form>
      <section className="panel fin-list">
        <div className="row">
          <h2 className="section-title"><ClipboardList size={18} />{t('相关单据', '相關單據', 'Requests')}</h2>
          <select value={filter} onChange={e => setFilter(e.target.value)} aria-label={t('单据类型', '單據類型', 'Request type')}>
            <option value="ALL">{t('全部类型', '全部類型', 'All types')}</option>
            <option value="EXPENSE">{expenseLabel}</option>
            <option value="PURCHASE">{purchaseLabel}</option>
          </select>
        </div>
        {!entries.length && <p className="empty">{t('暂无相关单据', '暫無相關單據', 'No matching requests')}</p>}
        {entries.map(task => {
          const detail = budget.details[task.id]
          return <button key={task.id} type="button" className="fin-record" onClick={() => openTask(task)}>
            <span><strong>{task.title}</strong>
              <small>{task.applicant} · {task.kind === 'PURCHASE' ? purchaseLabel : expenseLabel}
                {detail && ' · ' + (detail.project || '••••' + detail.invoiceTail)}</small>
            </span>
            <span><strong>{task.summary}</strong><small>{stage(task)}</small></span>
            <ArrowRight size={16} aria-hidden="true" />
          </button>
        })}
      </section>
    </div>
  </div>
}
