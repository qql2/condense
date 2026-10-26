// 前端可观测（2026-10-25）
//
// 起因：手机上聊到一半报 `NetworkError when attempting to fetch resource.`，
// 但服务端一行日志都没有——不知道是谁、在哪个页面、请求哪个接口挂的，
// 现场完全没法还原。这里把用户侧真实发生的异常回传到 `/api/log/client`，
// 落到和服务端同一份 `logs/serve-YYYY-MM-DD.log` 里。
//
// 设计取舍：
// - 不改任何调用点的 fetch：直接包一层 window.fetch。7 个文件几十处调用，
//   逐个加 try/catch 既吵又容易漏，包一层是唯一能做到「零遗漏 + 零侵入」的办法。
// - 不改调用点就不会引入回归；要撤掉只需删掉 main.jsx 里那一行 installObs()。
// - 去重：同一个错误 10 秒内只报一次，避免一个坏接口刷爆日志。
// - 上报本身绝不能再抛错，也不能再触发自己（用装包前保存的原始 fetch）。

const ENDPOINT = '/api/log/client'
const DEDUP_MS = 10_000
const MAX_DETAIL = 1200

let origFetch = typeof window !== 'undefined' && window.fetch ? window.fetch.bind(window) : null
let installed = false
const seen = new Map()
let seq = 0

function hashInfo() {
  // #/node/标题?s=会话id  →  { view:'#/node/标题?s=…', node:'标题' }
  // 日志是给人看的，先把 %E7%9A%84 这类编码还原成中文，否则一行里大半是乱码
  const h = (typeof location !== 'undefined' && location.hash) || ''
  let pretty = h
  try {
    pretty = decodeURIComponent(h)
  } catch {
    pretty = h
  }
  if (pretty.startsWith('#/node/')) {
    const raw = pretty.slice('#/node/'.length)
    const q = raw.indexOf('?')
    const title = q < 0 ? raw : raw.slice(0, q)
    return { view: pretty.slice(0, 200), node: title.slice(0, 120) }
  }
  return { view: pretty.slice(0, 200) || '#/', node: '' }
}

function isLocalUrl(url) {
  if (!url) return false
  if (url.startsWith('data:') || url.startsWith('blob:')) return false
  try {
    const u = new URL(url, location.href)
    return u.origin === location.origin
  } catch {
    return false
  }
}

// 版本号（2026-10-26）：手机上出问题时，第一个要排除的就是「跑的是不是旧包」。
// 前端是 hash 文件名 + 强缓存，旧标签页/旧缓存可能一直在跑几天前那版，
// 于是「我修好了你却说还报错」和「你没修」在日志里长得一模一样。
// 每条上报都带上构建版本，一眼就能分辨。
function buildVer() {
  try {
    if (typeof __BUILD_INFO__ !== 'undefined' && __BUILD_INFO__ && __BUILD_INFO__.version) {
      return String(__BUILD_INFO__.version).slice(0, 24)
    }
  } catch {
    /* define 没注入（非 vite 环境）就当 dev */
  }
  return 'dev'
}

// 原始 UA 有 120+ 字符，在手机屏幕上一条记录能被它撑成一屏，反而看不清报错本身。
// 这里压成「设备 · 系统 · 浏览器」，做现场还原够用（要原始串再临时加回）。
function uaBrief() {
  const ua = (typeof navigator !== 'undefined' && navigator.userAgent) || ''
  if (!ua) return ''
  let os = '未知系统'
  if (/iPhone/.test(ua)) os = 'iPhone'
  else if (/iPad/.test(ua)) os = 'iPad'
  else if (/Android/.test(ua)) os = 'Android'
  else if (/Mac OS X/.test(ua)) os = 'macOS'
  else if (/Windows/.test(ua)) os = 'Windows'

  let br = '未知浏览器'
  if (/MicroMessenger/.test(ua)) br = '微信'
  else if (/Edg\//.test(ua)) br = 'Edge'
  else if (/Chrome\//.test(ua)) br = 'Chrome'
  else if (/Firefox\//.test(ua)) br = 'Firefox'
  // iOS 上所有浏览器都是 WebKit，Safari 串里没有 Chrome 也没有版本标记
  else if (/Safari\//.test(ua)) br = 'Safari'

  // 三种系统版本号写法各不一样：iOS「CPU iPhone OS 17_0」、macOS「Mac OS X 10_15_7」、
  // Android「Android 13」（版本号可能只有主版本，所以小数点部分要可选）
  const osv = ua.match(/(?:CPU (?:iPhone )?OS|Mac OS X|Android)[ /](\d+(?:[._]\d+)?)/)
  return os + (osv ? ' ' + osv[1].replace('_', '.') : '') + ' · ' + br
}

/** 上报一条用户侧事件。kind 用短标识：js_error / promise / fetch_fail / http_404 / res_fail */
export function reportClient(kind, detail) {
  try {
    const k = String(kind || 'unknown').slice(0, 40)
    const d = String(detail == null ? '' : detail).slice(0, MAX_DETAIL)
    if (!d) return

    const key = k + '|' + d
    const now = Date.now()
    const last = seen.get(key)
    if (last && now - last < DEDUP_MS) return
    if (seen.size > 300) seen.clear()
    seen.set(key, now)

    const { view, node } = hashInfo()
    const payload = JSON.stringify({
      kind: k,
      detail: d,
      view,
      node,
      ua: uaBrief(),
      ver: buildVer(),
      seq: ++seq,
      at: new Date().toISOString(),
    })

    // sendBeacon 在页面被关掉/跳走时也能发出去；不支持就退回 fetch
    if (navigator && navigator.sendBeacon) {
      const blob = new Blob([payload], { type: 'application/json' })
      if (navigator.sendBeacon(ENDPOINT, blob)) return
    }
    if (origFetch) {
      origFetch(ENDPOINT, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: payload,
        keepalive: true,
      }).catch(() => {})
    }
  } catch {
    /* 上报失败就算了，绝不让观测代码把主流程带崩 */
  }
}

export function installObs() {
  if (installed || typeof window === 'undefined') return
  installed = true

  // ① 网络层：fetch 抛异常（NetworkError / 断网 / 被拦）和 4xx-5xx 都记下来
  if (origFetch) {
    window.fetch = function (input, init) {
      const url = typeof input === 'string' ? input : (input && input.url) || ''
      const method = (init && init.method) || (input && input.method) || 'GET'
      // 上报接口自己失败不要再上报，否则死循环
      const skip = !url || url.indexOf(ENDPOINT) >= 0 || !isLocalUrl(url)
      return origFetch(input, init).then(
        (res) => {
          if (!skip && !res.ok) reportClient('http_' + res.status, method + ' ' + url)
          return res
        },
        (err) => {
          if (!skip) {
            reportClient('fetch_fail', method + ' ' + url + ' :: ' + ((err && err.message) || err))
          }
          throw err
        }
      )
    }
  }

  // ② 脚本异常 / 资源加载失败（捕获阶段才能收到 img·script 的 error）
  window.addEventListener(
    'error',
    (e) => {
      const t = e.target
      if (t && t !== window && (t.src || t.href)) {
        const src = t.src || t.href
        if (String(src).indexOf('favicon') >= 0) return
        reportClient('res_fail', (t.tagName || '?') + ' ' + src)
        return
      }
      reportClient('js_error', (e.message || '未知错误') + ' @ ' + (e.filename || '?') + ':' + (e.lineno || 0))
    },
    true
  )

  // ③ Promise 未捕获拒绝（异步链路里最常见的静默失败）
  window.addEventListener('unhandledrejection', (e) => {
    const r = e.reason
    const msg = (r && (r.stack || r.message)) || String(r)
    reportClient('promise', msg)
  })
}
