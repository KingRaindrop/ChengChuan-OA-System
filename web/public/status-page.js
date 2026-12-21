// Independent of React so a missing or unavailable application bundle is recoverable.
(() => {
  const byId = id => document.getElementById(id)
  const status = Number(document.querySelector('main').dataset.status)
  const language = byId('language')
  const copy = byId('copy-id')
  const id = byId('request-id')
  const headings = {
    400: ['请求内容有误', '請求內容有誤', 'Check your request'],
    401: ['请重新登录', '請重新登入', 'Sign in again'],
    403: ['访问受限', '存取受限', 'Access restricted'],
    404: ['找不到此页面', '找不到此頁面', 'Page not found'],
    405: ['请求方式不受支持', '請求方式不受支援', 'Request method not supported'],
    406: ['无法提供所需格式', '無法提供所需格式', 'Response format unavailable'],
    408: ['请求超时', '請求逾時', 'Request timed out'],
    409: ['数据已发生变化', '資料已變更', 'Data has changed'],
    413: ['提交内容过大', '提交內容過大', 'Request too large'],
    415: ['提交格式不受支持', '提交格式不受支援', 'Unsupported submission format'],
    429: ['请求过于频繁', '請求過於頻繁', 'Too many requests'],
    500: ['服务出现异常', '服務發生異常', 'Server error'],
    502: ['网关连接异常', '閘道連線異常', 'Gateway error'],
    503: ['服务暂不可用', '服務暫時無法使用', 'Service unavailable'],
    504: ['网关响应超时', '閘道回應逾時', 'Gateway timeout']
  }
  const guidance = {
    401: ['请返回工作台，重新选择身份。', '請返回工作臺，重新選擇身分。', 'Return to the workspace and sign in again.'],
    403: ['请核对当前任职和访问权限。', '請核對目前任職和存取權限。', 'Check your current assignment and access permissions.'],
    404: ['链接可能已失效。请从工作台重新打开所需页面。', '連結可能已失效。請從工作臺重新開啟所需頁面。', 'The link may have expired. Open the page again from your workspace.'],
    413: ['请缩减内容，再从工作台提交。', '請縮減內容，再從工作臺提交。', 'Reduce the size of the submission and try again from your workspace.'],
    429: ['请稍候，再返回工作台核对处理结果。', '請稍候，再返回工作臺核對處理結果。', 'Wait a moment, then check the result in your workspace.']
  }
  const messages = {
    brand: ['澄川办公', '澄川辦公', 'Clear OA'],
    headline: headings[status] || ['暂时无法打开页面', '暫時無法開啟頁面', 'Unable to open this page'],
    guidance: guidance[status] || [
      '请稍后返回工作台核对结果，避免重复提交。如需帮助，请向 IT 服务台提供请求编号。',
      '請稍後返回工作臺核對結果，避免重複提交。如需協助，請向 IT 服務台提供請求編號。',
      'Check your workspace before submitting again. If you need help, share the request ID with the IT service desk.'
    ],
    identifier: ['请求编号', '請求編號', 'Request ID'],
    'copy-id': ['复制编号', '複製編號', 'Copy ID'],
    'back-home': ['返回工作台', '返回工作臺', 'Return to workspace']
  }
  function translated(strings) {
    const lang = document.documentElement.lang
    return strings[lang === 'en-US' ? 2 : lang === 'zh-CN' ? 0 : 1]
  }
  function render() {
    language.value = document.documentElement.lang
    for (const [name, strings] of Object.entries(messages)) byId(name).textContent = translated(strings)
    document.title = status + ' · ' + translated(messages.headline) + ' · ' + translated(messages.brand)
    byId('feedback').textContent = ''
  }
  if (window.oaAppearance) {
    language.hidden = false
    language.addEventListener('change', () => window.oaAppearance.setLocale(language.value))
    window.oaAppearance.subscribe(render)
  }
  render()
  copy.hidden = false
  copy.addEventListener('click', async () => {
    const feedback = byId('feedback')
    try {
      await navigator.clipboard.writeText(id.textContent)
      feedback.textContent = translated(['请求编号已复制。', '請求編號已複製。', 'Request ID copied.'])
    } catch {
      id.focus()
      window.getSelection()?.selectAllChildren(id)
      feedback.textContent = translated(['请手动复制已选中的编号。', '請手動複製已選取的編號。', 'Copy the selected ID manually.'])
    }
  })
})()
