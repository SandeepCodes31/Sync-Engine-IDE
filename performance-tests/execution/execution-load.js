import http from 'k6/http'
import { check, sleep } from 'k6'
import { Trend } from 'k6/metrics'

const BASE_URL = __ENV.BASE_URL || 'http://localhost:8080/api/v1'
const JWT_TOKEN = __ENV.JWT_TOKEN || ''
const WORKSPACE_ID = __ENV.WORKSPACE_ID || ''

const execSubmitMs = new Trend('exec_submit_ms', true)

export const options = {
  vus: Number(__ENV.CONCURRENCY || 2),
  iterations: Number(__ENV.ITERATIONS || 4),
}

export default function () {
  const headers = {
    'Content-Type': 'application/json',
    Authorization: `Bearer ${JWT_TOKEN}`,
  }

  const res = http.post(
    `${BASE_URL}/executions`,
    JSON.stringify({
      workspaceId: WORKSPACE_ID,
      language: 'python',
      fileName: 'main.py',
      sourceCode: 'print(sum(range(100)))',
      stdin: '',
    }),
    { headers },
  )
  execSubmitMs.add(res.timings.duration)
  check(res, { 'exec queued 202 or throttled 429': (r) => r.status === 202 || r.status === 429 })
  sleep(1)
}
