import http from 'k6/http'
import { check, sleep } from 'k6'

const BASE_URL = __ENV.BASE_URL || 'http://localhost:8080/api/v1'
const JWT_TOKEN = __ENV.JWT_TOKEN || ''
const WORKSPACE_ID = __ENV.WORKSPACE_ID || ''

export const options = {
  stages: [
    { duration: '20s', target: 10 },
    { duration: '30s', target: 25 },
    { duration: '30s', target: 50 },
    { duration: '30s', target: 100 },
    { duration: '20s', target: 0 },
  ],
}

export default function () {
  const headers = { Authorization: `Bearer ${JWT_TOKEN}` }
  const res = http.get(`${BASE_URL}/workspaces/${WORKSPACE_ID}/files`, { headers })
  check(res, { 'status < 500': (r) => r.status < 500 })
  sleep(0.1)
}
