export interface ApiResponse<T> {
  success: boolean
  message: string
  data: T
  timestamp: string
}

export interface SystemStatusData {
  application: string
  version: string
  status: string
  environment: string
  timestamp: string
}
