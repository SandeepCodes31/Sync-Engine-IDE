import http from 'k6/http'
import { check, group, sleep } from 'k6'
import { Rate, Trend } from 'k6/metrics'

const BASE_URL = __ENV.BASE_URL || 'http://localhost:8080/api/v1'
const TEST_EMAIL = __ENV.TEST_EMAIL || 'perf_user@example.com'
const TEST_PASSWORD = __ENV.TEST_PASSWORD || 'PerfPass123'

const errorRate = new Rate('rest_errors')
const apiLatency = new Trend('rest_api_ms', true)

export const options = {
  vus: Number(__ENV.VUS || 10),
  duration: __ENV.DURATION || '30s',
  thresholds: {
    http_req_failed: ['rate<0.02'],
    http_req_duration: ['p(95)<500', 'p(99)<1200'],
  },
}

export function setup() {
  const res = http.post(
    `${BASE_URL}/auth/login`,
    JSON.stringify({ email: TEST_EMAIL, password: TEST_PASSWORD }),
    { headers: { 'Content-Type': 'application/json' } },
  )
  check(res, { 'setup login ok': (r) => r.status === 200 })
  const token = res.json('data.accessToken')
  const wsRes = http.post(
    `${BASE_URL}/workspaces`,
    JSON.stringify({ name: `k6-bench-${Date.now()}`, description: 'k6 load workspace' }),
    { headers: { 'Content-Type': 'application/json', Authorization: `Bearer ${token}` } },
  )
  const workspaceId = wsRes.json('data.id')
  const fileRes = http.post(
    `${BASE_URL}/workspaces/${workspaceId}/files`,
    JSON.stringify({ name: 'Bench.ts', content: 'export const x = 1;' }),
    { headers: { 'Content-Type': 'application/json', Authorization: `Bearer ${token}` } },
  )
  return { token, workspaceId, fileId: fileRes.json('data.id') }
}

export default function (data) {
  const headers = {
    'Content-Type': 'application/json',
    Authorization: `Bearer ${data.token}`,
  }

  group('Workspace & Document Reads', () => {
    const wsList = http.get(`${BASE_URL}/workspaces`, { headers })
    apiLatency.add(wsList.timings.duration)
    errorRate.add(wsList.status >= 400)
    check(wsList, { 'list workspaces 200': (r) => r.status === 200 })

    const files = http.get(`${BASE_URL}/workspaces/${data.workspaceId}/files`, { headers })
    apiLatency.add(files.timings.duration)
    errorRate.add(files.status >= 400)

    const rev = http.get(
      `${BASE_URL}/workspaces/${data.workspaceId}/files/${data.fileId}/revisions?page=0&size=20`,
      { headers },
    )
    apiLatency.add(rev.timings.duration)
    errorRate.add(rev.status >= 400)

    const chat = http.get(
      `${BASE_URL}/workspaces/${data.workspaceId}/chat/messages?limit=30`,
      { headers },
    )
    apiLatency.add(chat.timings.duration)
    errorRate.add(chat.status >= 400)

    const caps = http.get(`${BASE_URL}/executions/capabilities`, { headers })
    apiLatency.add(caps.timings.duration)
    errorRate.add(caps.status >= 400)
  })

  sleep(0.2)
}
