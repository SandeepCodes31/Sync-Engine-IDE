import { WebSocketClient } from './WebSocketClient'

/**
 * Process-wide singleton manager preventing duplicate WebSocket connections across
 * React StrictMode double-mounts and component re-renders.
 */
class WebSocketConnectionManager {
  private sharedClient: WebSocketClient | null = null

  public getClient(): WebSocketClient {
    if (!this.sharedClient) {
      this.sharedClient = new WebSocketClient()
    }
    return this.sharedClient
  }

  public resetOnAuthChange(): void {
    if (this.sharedClient) {
      this.sharedClient.disconnect()
    }
  }

  public resetForTests(): void {
    if (this.sharedClient) {
      this.sharedClient.disconnect()
      this.sharedClient = null
    }
  }
}

export const webSocketManager = new WebSocketConnectionManager()
