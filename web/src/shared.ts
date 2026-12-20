export type Locale = 'zh-CN' | 'zh-HK' | 'zh-TW' | 'en-US'
export interface Actor {
  personId: string
  empNo: string
  name: string
  assignmentId: string
  deptId: string
  deptName: string
  role: 'EMPLOYEE' | 'MANAGER' | 'DIRECTOR' | 'AUDITOR' | 'HR' | 'FINANCE' | 'LEGAL'
  managerId: string | null
}
export interface Task {
  id: string
  kind: 'LEAVE' | 'PURCHASE' | 'EXPENSE' | 'SEAL' | 'OVERTIME'
  title: string
  applicant: string
  deptName: string
  summary: string
  createdAt: string
  status: 'PENDING' | 'APPROVED' | 'REJECTED' | 'WITHDRAWN'
  canDecide: boolean
  canWithdraw: boolean
  own: boolean
  progress: string
}
export type PanelProps<Data = unknown> = {
  actor: Actor
  locale: Locale
  data: Data
  run: (action: string, payload: Record<string, unknown>) => Promise<boolean>
  busy: boolean
  openTask: (task: Task) => void
  tasks: Task[]
  initial?: string
}
export const tr = (locale: Locale, cn: string, tw: string, en: string) =>
  locale === 'en-US' ? en : locale === 'zh-CN' ? cn : tw
