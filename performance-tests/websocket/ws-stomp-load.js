import ws from 'k6/ws'
import { check } from 'k6'
import { Counter, Trend } from 'k6/metrics'

const WS_URL = __ENV.WS_URL || 'ws://localhost:8080/ws'
const JWT_TOKEN = __ENV.JWT_TOKEN || ''
const WORKSPACE_ID = __ENV.WORKSPACE_ID || ''

const connectLatency = new Trend('ws_connect_ms', true)
const pingLatency = new Trend('ws_pong_ms', true)
const connectFailures = new Counter('ws_connect_failures')

export const options = {
  vus: Number(__ENV.WS_CONNECTIONS || 10),
  duration: __ENV.DURATION || '30s',
}

function buildStompFrame(command, headers, body = '') {
  const headerLines = Object.entries(headers).map(([k, v]) => `${k}:${v}`)
  return `${command}\n${headerLines.join('\n')}\n\n${body}\u0000`
}

export default function () {
  const started = Date.now()
  const res = ws.connect(WS_URL, {}, function (socket) {
    let pingSentAt = 0

    socket.on('open', () => {
      connectLatency.add(Date.now() - started)
      socket.send(
        buildStompFrame('CONNECT', {
          'accept-version': '1.2',
          Authorization: `Bearer ${JWT_TOKEN}`,
        }),
      )
    })

    socket.on('message', (data) => {
      if (data.startsWith('CONNECTED')) {
        socket.send(
          buildStompFrame('SUBSCRIBE', {
            id: 'sub-0',
            destination: '/user/queue/ws',
          }),
        )
        socket.send(
          buildStompFrame(
            'SEND',
            { destination: '/app/ws', 'content-type': 'application/json' },
            JSON.stringify({
              protocolVersion: 1,
              messageId: `conn-${__VU}-${__ITER}`,
              type: 'CONNECTED',
              roomId: null,
              timestamp: new Date().toISOString(),
              payload: {},
            }),
          ),
        )
      } else if (data.includes('"CONNECTION_ACK"') && WORKSPACE_ID) {
        socket.send(
          buildStompFrame(
            'SEND',
            { destination: '/app/ws', 'content-type': 'application/json' },
            JSON.stringify({
              protocolVersion: 1,
              messageId: `join-${__VU}-${__ITER}`,
              type: 'JOIN_ROOM',
              roomId: WORKSPACE_ID,
              timestamp: new Date().toISOString(),
              payload: { roomId: WORKSPACE_ID },
            }),
          ),
        )
      } else if (data.includes('"ROOM_JOINED"')) {
        pingSentAt = Date.now()
        socket.send(
          buildStompFrame(
            'SEND',
            { destination: '/app/ws', 'content-type': 'application/json' },
            JSON.stringify({
              protocolVersion: 1,
              messageId: `ping-${__VU}-${__ITER}`,
              type: 'PING',
              roomId: null,
              timestamp: new Date().toISOString(),
              payload: {},
            }),
          ),
        )
      } else if (data.includes('"PONG"') && pingSentAt > 0) {
        pingLatency.add(Date.now() - pingSentAt)
        socket.close()
      }
    })

    socket.on('error', () => {
      connectFailures.add(1)
    })

    socket.setTimeout(() => socket.close(), 5000)
  })

  check(res, { 'ws status 101': (r) => r && r.status === 101 })
}
