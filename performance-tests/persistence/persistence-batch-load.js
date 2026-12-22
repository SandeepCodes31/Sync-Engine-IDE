import http from 'k6/http'
import { check, sleep } from 'k6'
import { Trend } from 'k6/metrics'

const BASE_URL = __ENV.BASE_URL || 'http://localhost:8080/api/v1'
const JWT_TOKEN = __ENV.JWT_TOKEN || ''
const WORKSPACE_ID = __ENV.WORKSPACE_ID || ''
const FILE_ID = __ENV.FILE_ID || ''

const materializeLatency = new Trend('persistence_materialize_ms', true)
const metricsPollLatency = new Trend('sync_metrics_poll_ms', true)

export const options = {
  vus: Number(__ENV.VUS || 5),
  duration: __ENV.DURATION || '30s',
}

export default function () {
  const headers = {
    'Content-Type': 'application/json',
    Authorization: `Bearer ${JWT_TOKEN}`,
  }

  const metricsRes = http.get(`${BASE_URL}/system/sync-metrics`, { headers })
  metricsPollLatency.add(metricsRes.timings.duration)
  check(metricsRes, { 'sync-metrics 200': (r) => r.status === 200 })

  const docRes = http.get(`${BASE_URL}/workspaces/${WORKSPACE_ID}/files/${FILE_ID}`, { headers })
  materializeLatency.add(docRes.timings.duration)
  check(docRes, { 'doc get 200': (r) => r.status === 200 })

  sleep(0.3)
}
