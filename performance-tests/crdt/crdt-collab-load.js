import ws from 'k6/ws'
import { check } from 'k6'
import { Trend } from 'k6/metrics'

const WS_URL = __ENV.WS_URL || 'ws://localhost:8080/ws'
const JWT_TOKEN = __ENV.JWT_TOKEN || ''
const WORKSPACE_ID = __ENV.WORKSPACE_ID || ''
const FILE_ID = __ENV.FILE_ID || ''

const crdtAckLatency = new Trend('crdt_durable_ack_ms', true)

export const options = {
  vus: Number(__ENV.EDITORS || 5),
  iterations: Number(__ENV.ITERATIONS || 25),
}

function buildStompFrame(command, headers, body = '') {
  const headerLines = Object.entries(headers).map(([k, v]) => `${k}:${v}`)
  return `${command}\n${headerLines.join('\n')}\n\n${body}\u0000`
}

export default function () {
  ws.connect(WS_URL, {}, function (socket) {
    let sentAt = 0
    let counter = 1
    let prevId = null
    const replicaId = `k6-rep-${__VU}`

    socket.on('open', () => {
      socket.send(
        buildStompFrame('CONNECT', {
          'accept-version': '1.2',
          Authorization: `Bearer ${JWT_TOKEN}`,
        }),
      )
    })

    socket.on('message', (data) => {
      if (data.startsWith('CONNECTED')) {
        socket.send(buildStompFrame('SUBSCRIBE', { id: 'sub-0', destination: '/user/queue/ws' }))
        socket.send(
          buildStompFrame(
            'SEND',
            { destination: '/app/ws', 'content-type': 'application/json' },
            JSON.stringify({
              protocolVersion: 1,
              messageId: `c-${__VU}-${__ITER}`,
              type: 'CONNECTED',
              timestamp: new Date().toISOString(),
              payload: {},
            }),
          ),
        )
      } else if (data.includes('"CONNECTION_ACK"')) {
        socket.send(
          buildStompFrame(
            'SEND',
            { destination: '/app/ws', 'content-type': 'application/json' },
            JSON.stringify({
              protocolVersion: 1,
              messageId: `j-${__VU}-${__ITER}`,
              type: 'JOIN_ROOM',
              roomId: WORKSPACE_ID,
              timestamp: new Date().toISOString(),
              payload: { roomId: WORKSPACE_ID },
            }),
          ),
        )
      } else if (data.includes('"ROOM_JOINED"')) {
        socket.send(
          buildStompFrame(
            'SEND',
            { destination: '/app/ws', 'content-type': 'application/json' },
            JSON.stringify({
              protocolVersion: 1,
              messageId: `s-${__VU}-${__ITER}`,
              type: 'DOCUMENT_SYNC_REQUEST',
              roomId: WORKSPACE_ID,
              timestamp: new Date().toISOString(),
              payload: { documentId: FILE_ID, replicaId, versionVector: {} },
            }),
          ),
        )
      } else if (data.includes('"DOCUMENT_SYNC_RESPONSE"')) {
        const opId = `k6op-${__VU}-${__ITER}-${counter}`
        const elId = { counter: counter++, replicaId }
        sentAt = Date.now()
        socket.send(
          buildStompFrame(
            'SEND',
            { destination: '/app/ws', 'content-type': 'application/json' },
            JSON.stringify({
              protocolVersion: 1,
              messageId: opId,
              type: 'DOCUMENT_OPERATION',
              roomId: WORKSPACE_ID,
              timestamp: new Date().toISOString(),
              payload: {
                documentId: FILE_ID,
                operation: {
                  operationId: opId,
                  documentId: FILE_ID,
                  type: 'INSERT',
                  elementId: elId,
                  predecessorId: prevId,
                  targetElementId: null,
                  content: 'x',
                },
              },
            }),
          ),
        )
        prevId = elId
      } else if (data.includes('"DOCUMENT_OPERATION_ACK"') && data.includes('"persisted":true')) {
        if (sentAt > 0) crdtAckLatency.add(Date.now() - sentAt)
        socket.close()
      }
    })
    socket.setTimeout(() => socket.close(), 8000)
  })
  check(true, { 'crdt iteration done': (v) => v })
}
