export interface CanonicalError { code: string; message: string; traceId: string; details?: unknown }
export class ApiError extends Error {
  constructor(public status: number, public code: string, message: string, public traceId: string, public details?: unknown) { super(message) }
}

const statuses: Record<number, string> = {
  401: 'Phiên đăng nhập không hợp lệ. Vui lòng đăng nhập lại.', 403: 'Bạn không có quyền thực hiện thao tác này.',
  404: 'Không tìm thấy dữ liệu hoặc bạn không có quyền xem.', 409: 'Thao tác không thể hoàn tất do trạng thái hiện tại.',
  412: 'Phiên bản dữ liệu đã thay đổi. Vui lòng tải lại.', 428: 'Cần phiên bản hiện tại trước khi cập nhật.',
  429: 'Quá nhiều yêu cầu. Vui lòng thử lại sau.', 503: 'Dịch vụ tạm thời không khả dụng. Vui lòng thử lại.',
}
export function messageForError(error: ApiError): string {
  const business: Record<string, string> = {
    SECTION_FULL: 'Lớp đã hết chỗ.', ALREADY_ENROLLED: 'Bạn đã đăng ký môn hoặc lớp này.',
    CREDIT_LIMIT_EXCEEDED: 'Đăng ký vượt giới hạn tín chỉ.', SCHEDULE_CONFLICT: 'Lịch học bị trùng.',
    STUDENT_INACTIVE: 'Hồ sơ sinh viên chưa đủ điều kiện đăng ký.',
    REQUEST_IN_PROGRESS: 'Yêu cầu đang được xử lý. Có thể kiểm tra lại bằng cùng mã yêu cầu.',
    IDEMPOTENCY_KEY_REUSED: 'Mã yêu cầu đã dùng cho nội dung khác.',
  }
  return business[error.code] ?? statuses[error.status] ?? error.message
}

interface RequestOptions {
  token: string; method?: 'GET' | 'POST' | 'PUT' | 'PATCH' | 'DELETE'; body?: unknown;
  idempotencyKey?: string; ifMatch?: string; signal?: AbortSignal; fetcher?: typeof fetch;
  correlationId?: string
}
export async function apiRequest<T>(path: string, options: RequestOptions): Promise<T> {
  return (await apiResponse<T>(path, options)).body
}
export async function apiResponse<T>(path: string, options: RequestOptions): Promise<{ body: T; headers: Headers; status: number }> {
  if (!path.startsWith('/api/v1/') || path.startsWith('//')) throw new Error('Chỉ gọi public API qua Gateway')
  const base = (import.meta.env.VITE_API_BASE_URL as string | undefined)?.replace(/\/$/, '') ?? ''
  const headers = new Headers({ Authorization: `Bearer ${options.token}`, 'X-Correlation-Id': options.correlationId ?? crypto.randomUUID() })
  if (options.body !== undefined) headers.set('Content-Type', 'application/json')
  if (options.idempotencyKey) headers.set('Idempotency-Key', options.idempotencyKey)
  if (options.ifMatch) headers.set('If-Match', options.ifMatch)
  const response = await (options.fetcher ?? fetch)(`${base}${path}`, { method: options.method ?? 'GET', headers,
    body: options.body === undefined ? undefined : JSON.stringify(options.body), signal: options.signal })
  if (!response.ok) {
    let canonical: Partial<CanonicalError> = {}
    try { canonical = await response.json() as Partial<CanonicalError> } catch { /* use HTTP status */ }
    throw new ApiError(response.status, canonical.code ?? 'HTTP_ERROR', canonical.message ?? response.statusText,
      canonical.traceId ?? response.headers.get('X-Correlation-Id') ?? '', canonical.details)
  }
  return { body: response.status === 204 ? undefined as T : await response.json() as T,
    headers: response.headers, status: response.status }
}
