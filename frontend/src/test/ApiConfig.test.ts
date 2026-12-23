import { describe, expect, it } from 'vitest'
import {
  deriveWebSocketUrl,
  normalizeApiBaseUrl,
  normalizeWsUrl,
  resolveApiBaseUrl,
} from '../services/apiConfig'

describe('apiConfig production and local URL resolution', () => {
  it('preserves localhost development and test URLs', () => {
    const devApi = resolveApiBaseUrl({
      mode: 'development',
      location: { hostname: 'localhost', port: '5173' },
    })
    expect(devApi).toBe('http://localhost:8080/api/v1')
    expect(
      deriveWebSocketUrl(devApi, {
        mode: 'development',
        location: {
          hostname: 'localhost',
          port: '5173',
          protocol: 'http:',
          host: 'localhost:5173',
        },
      }),
    ).toBe('ws://localhost:8080/ws')
  })

  it('routes Vercel deployment traffic directly to Render backend and derives wss://', () => {
    const vercelApi = resolveApiBaseUrl({
      mode: 'production',
      envApiBaseUrl: '',
      runtimeApiBaseUrl: '',
      location: { hostname: 'sync-engine-ide.vercel.app', port: '' },
    })
    expect(vercelApi).toBe('https://sync-engine-backend-498c.onrender.com/api/v1')
    expect(
      deriveWebSocketUrl(vercelApi, {
        mode: 'production',
        envWsUrl: '',
        runtimeWsUrl: '',
        location: {
          hostname: 'sync-engine-ide.vercel.app',
          port: '',
          protocol: 'https:',
          host: 'sync-engine-ide.vercel.app',
        },
      }),
    ).toBe('wss://sync-engine-backend-498c.onrender.com/ws')
  })

  it('respects explicit VITE_API_BASE_URL / VITE_WS_URL and normalizes bare origins', () => {
    expect(normalizeApiBaseUrl('https://sync-engine-backend-498c.onrender.com/')).toBe(
      'https://sync-engine-backend-498c.onrender.com/api/v1',
    )
    expect(normalizeWsUrl('wss://sync-engine-backend-498c.onrender.com/')).toBe(
      'wss://sync-engine-backend-498c.onrender.com/ws',
    )

    const envApi = resolveApiBaseUrl({
      mode: 'production',
      envApiBaseUrl: 'https://api.custom-sync.example.com',
      location: { hostname: 'sync-engine-ide.vercel.app', port: '' },
    })
    expect(envApi).toBe('https://api.custom-sync.example.com/api/v1')
    expect(
      deriveWebSocketUrl(envApi, {
        mode: 'production',
        location: {
          hostname: 'sync-engine-ide.vercel.app',
          port: '',
          protocol: 'https:',
          host: 'sync-engine-ide.vercel.app',
        },
      }),
    ).toBe('wss://api.custom-sync.example.com/ws')
  })

  it('prefers Nginx runtime-config over env vars for Docker same-origin proxy deployments', () => {
    const dockerApi = resolveApiBaseUrl({
      mode: 'production',
      runtimeApiBaseUrl: '/api/v1',
      envApiBaseUrl: 'https://sync-engine-backend-498c.onrender.com/api/v1',
      location: { hostname: 'sync.example.com', port: '' },
    })
    expect(dockerApi).toBe('/api/v1')
    expect(
      deriveWebSocketUrl(dockerApi, {
        mode: 'production',
        location: {
          hostname: 'sync.example.com',
          port: '',
          protocol: 'https:',
          host: 'sync.example.com',
        },
      }),
    ).toBe('wss://sync.example.com/ws')
  })
})
