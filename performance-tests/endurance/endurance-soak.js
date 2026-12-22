import http from 'k6/http'
import { check, sleep } from 'k6'

const BASE_URL = __ENV.BASE_URL || 'http://localhost:8080/api/v1'
const JWT_TOKEN = __ENV.JWT_TOKEN || ''
const WORKSPACE_ID = __ENV.WORKSPACE_ID || ''

export const options = {
  vus: Number(__ENV.VUS || 10),
  duration: __ENV.DURATION || '5m',
  thresholds: {
    http_req_failed: ['rate<0.01'],
  },
}

export default function () {
  const headers = { Authorization: `Bearer ${JWT_TOKEN}` }
  const wsRes = http.get(`${BASE_URL}/workspaces/${WORKSPACE_ID}`, { headers })
  const chatRes = http.get(`${BASE_URL}/workspaces/${WORKSPACE_ID}/chat/messages?limit=25`, { headers })
  const metricsRes = http.get(`${BASE_URL}/system/sync-metrics`, { headers })
  check(wsRes, { 'ws 200': (r) => r.status === 200 })
  check(chatRes, { 'chat 200': (r) => r.status === 200 })
  check(metricsRes, { 'metrics 200': (r) => r.status === 200 })
  sleep(0.5)
}
