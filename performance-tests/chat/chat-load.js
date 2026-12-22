import http from 'k6/http'
import { check, sleep } from 'k6'
import { Trend } from 'k6/metrics'

const BASE_URL = __ENV.BASE_URL || 'http://localhost:8080/api/v1'
const JWT_TOKEN = __ENV.JWT_TOKEN || ''
const WORKSPACE_ID = __ENV.WORKSPACE_ID || ''

const chatSendMs = new Trend('chat_send_ms', true)
const chatHistoryMs = new Trend('chat_history_ms', true)

export const options = {
  vus: Number(__ENV.VUS || 10),
  duration: __ENV.DURATION || '30s',
}

export default function () {
  const headers = {
    'Content-Type': 'application/json',
    Authorization: `Bearer ${JWT_TOKEN}`,
  }

  const postRes = http.post(
    `${BASE_URL}/workspaces/${WORKSPACE_ID}/chat/messages`,
    JSON.stringify({
      content: `k6 load message vu=${__VU} iter=${__ITER}`,
      messageType: 'TEXT',
      clientMessageId: `k6-chat-${__VU}-${__ITER}-${Date.now()}`,
    }),
    { headers },
  )
  chatSendMs.add(postRes.timings.duration)
  check(postRes, { 'chat post 201 or 429': (r) => r.status === 201 || r.status === 429 })

  const histRes = http.get(`${BASE_URL}/workspaces/${WORKSPACE_ID}/chat/messages?limit=50`, { headers })
  chatHistoryMs.add(histRes.timings.duration)
  check(histRes, { 'chat history 200': (r) => r.status === 200 })

  sleep(0.5)
}
