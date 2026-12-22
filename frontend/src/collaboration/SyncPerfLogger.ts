export interface SyncPerfSummary {
  sampleCount: number
  lastMs: number | null
  p50Ms: number | null
  p95Ms: number | null
  maxMs: number | null
}

export interface DocumentSyncPerfSnapshot {
  batchFlushCount: number
  indexedDbPersist: SyncPerfSummary
  stompPublish: SyncPerfSummary
  ackRtt: SyncPerfSummary
  remoteApply: SyncPerfSummary
}

declare global {
  interface Window {
    __SYNC_ENGINE_PERF_DEBUG__?: boolean
  }
}

const MAX_SAMPLES = 64

function nowPerfMs(): number {
  if (typeof performance !== 'undefined' && typeof performance.now === 'function') {
    return performance.now()
  }
  return Date.now()
}

function summarize(samples: readonly number[], lastMs: number | null): SyncPerfSummary {
  if (samples.length === 0) {
    return {
      sampleCount: 0,
      lastMs,
      p50Ms: null,
      p95Ms: null,
      maxMs: null,
    }
  }
  const sorted = [...samples].sort((a, b) => a - b)
  const p50Idx = Math.min(sorted.length - 1, Math.floor(sorted.length * 0.5))
  const p95Idx = Math.min(sorted.length - 1, Math.ceil(sorted.length * 0.95) - 1)
  return {
    sampleCount: sorted.length,
    lastMs,
    p50Ms: Number(sorted[Math.max(0, p50Idx)].toFixed(2)),
    p95Ms: Number(sorted[Math.max(0, p95Idx)].toFixed(2)),
    maxMs: Number(sorted[sorted.length - 1].toFixed(2)),
  }
}

function pushSample(target: number[], valueMs: number): number {
  const clamped = Number(Math.max(0, valueMs).toFixed(2))
  target.push(clamped)
  if (target.length > MAX_SAMPLES) {
    target.shift()
  }
  return clamped
}

/**
 * Lightweight development and benchmark telemetry for measuring end-to-end Yjs collaboration stages:
 * batch generation -> IndexedDB enqueue/persist -> STOMP send -> server ACK RTT -> remote apply.
 */
export class SyncPerfLogger {
  private readonly docs = new Map<
    string,
    {
      batchFlushCount: number
      idbSamples: number[]
      lastIdbMs: number | null
      stompSamples: number[]
      lastStompMs: number | null
      ackSamples: number[]
      lastAckMs: number | null
      remoteApplySamples: number[]
      lastRemoteApplyMs: number | null
      sendPerfMsByUpdateId: Map<string, number>
    }
  >()

  private isDebugEnabled(): boolean {
    if (typeof window !== 'undefined' && window.__SYNC_ENGINE_PERF_DEBUG__ === true) {
      return true
    }
    return import.meta.env.VITE_SYNC_PERF_LOG === 'true'
  }

  private getBucket(docKey: string) {
    let bucket = this.docs.get(docKey)
    if (!bucket) {
      bucket = {
        batchFlushCount: 0,
        idbSamples: [],
        lastIdbMs: null,
        stompSamples: [],
        lastStompMs: null,
        ackSamples: [],
        lastAckMs: null,
        remoteApplySamples: [],
        lastRemoteApplyMs: null,
        sendPerfMsByUpdateId: new Map(),
      }
      this.docs.set(docKey, bucket)
    }
    return bucket
  }

  public nowMs(): number {
    return nowPerfMs()
  }

  public recordBatchFlushed(docKey: string, updateId: string, payloadChars: number): void {
    const bucket = this.getBucket(docKey)
    bucket.batchFlushCount += 1
    if (this.isDebugEnabled()) {
      console.debug('[sync-perf] batch', { docKey, updateId, payloadChars })
    }
  }

  public recordIndexedDbPersist(docKey: string, updateId: string, durationMs: number): void {
    const bucket = this.getBucket(docKey)
    bucket.lastIdbMs = pushSample(bucket.idbSamples, durationMs)
    if (this.isDebugEnabled()) {
      console.debug('[sync-perf] idb_persist', { docKey, updateId, durationMs: bucket.lastIdbMs })
    }
  }

  public markStompPublishStart(docKey: string, updateId: string): number {
    const start = nowPerfMs()
    const bucket = this.getBucket(docKey)
    bucket.sendPerfMsByUpdateId.set(updateId, start)
    return start
  }

  public recordStompPublishComplete(docKey: string, updateId: string, startMs: number): void {
    const bucket = this.getBucket(docKey)
    bucket.lastStompMs = pushSample(bucket.stompSamples, nowPerfMs() - startMs)
    if (this.isDebugEnabled()) {
      console.debug('[sync-perf] stomp_send', { docKey, updateId, durationMs: bucket.lastStompMs })
    }
  }

  public recordServerAck(docKey: string, updateId: string, sequence: number): number | null {
    const bucket = this.getBucket(docKey)
    const start = bucket.sendPerfMsByUpdateId.get(updateId)
    bucket.sendPerfMsByUpdateId.delete(updateId)
    if (typeof start !== 'number') {
      return null
    }
    const rttMs = pushSample(bucket.ackSamples, nowPerfMs() - start)
    bucket.lastAckMs = rttMs
    if (this.isDebugEnabled()) {
      console.debug('[sync-perf] server_ack', { docKey, updateId, sequence, rttMs })
    }
    return rttMs
  }

  public recordRemoteApply(docKey: string, updateId: string | null | undefined, durationMs: number): void {
    const bucket = this.getBucket(docKey)
    bucket.lastRemoteApplyMs = pushSample(bucket.remoteApplySamples, durationMs)
    if (this.isDebugEnabled()) {
      console.debug('[sync-perf] remote_apply', {
        docKey,
        updateId: updateId ?? null,
        durationMs: bucket.lastRemoteApplyMs,
      })
    }
  }

  public getSnapshot(docKey: string): DocumentSyncPerfSnapshot {
    const bucket = this.docs.get(docKey)
    if (!bucket) {
      return {
        batchFlushCount: 0,
        indexedDbPersist: summarize([], null),
        stompPublish: summarize([], null),
        ackRtt: summarize([], null),
        remoteApply: summarize([], null),
      }
    }
    return {
      batchFlushCount: bucket.batchFlushCount,
      indexedDbPersist: summarize(bucket.idbSamples, bucket.lastIdbMs),
      stompPublish: summarize(bucket.stompSamples, bucket.lastStompMs),
      ackRtt: summarize(bucket.ackSamples, bucket.lastAckMs),
      remoteApply: summarize(bucket.remoteApplySamples, bucket.lastRemoteApplyMs),
    }
  }

  public clearDocument(docKey: string): void {
    this.docs.delete(docKey)
  }
}
