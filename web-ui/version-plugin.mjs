// 版本号注入：build 时读 web-ui/VERSION + git 描述 + 构建时间，define 进前端。
// 发版纪律：每次改动前端并推送前，改 VERSION 文件（ SemVer 心意即可，如 v0.9.16 ），
// 用户顶栏点版本徽标能看到「当前版本 + 构建时间」，用来核对手机端是否同步。
import { execSync } from 'node:child_process'
import { readFileSync } from 'node:fs'
import { fileURLToPath } from 'node:url'
import { dirname, join } from 'node:path'

const here = dirname(fileURLToPath(import.meta.url))

function buildInfo() {
  let ver = 'v0.0.0-dev'
  try {
    ver = readFileSync(join(here, 'VERSION'), 'utf8').trim() || ver
  } catch {}
  let commit = ''
  try {
    commit = execSync('git rev-parse --short HEAD', { cwd: here, stdio: ['ignore', 'pipe', 'ignore'] })
      .toString()
      .trim()
  } catch {}
  const builtAt = new Date().toISOString().slice(0, 16).replace('T', ' ') + ' UTC'
  return { ver, commit, builtAt }
}

export function versionDefine() {
  const { ver, commit, builtAt } = buildInfo()
  const info = { version: ver, commit, builtAt }
  return {
    name: 'condense-version',
    // define 是顶层配置不是 plugin 钩子——必须从 config() 钩子返回才会生效
    config() {
      return {
        define: {
          __BUILD_INFO__: JSON.stringify(info),
        },
      }
    },
  }
}
