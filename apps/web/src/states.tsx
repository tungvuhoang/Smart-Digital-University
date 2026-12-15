import type { ReactNode } from 'react'
import { ApiError, messageForError } from './transport'

export function PageState({ title, children, action }: { title: string; children: ReactNode; action?: ReactNode }) {
  return <section className="state" role="status"><h2>{title}</h2><p>{children}</p>{action}</section>
}
export function LoadingState() { return <PageState title="Đang tải dữ liệu">Vui lòng chờ trong giây lát.</PageState> }
export function EmptyState({ label }: { label: string }) { return <PageState title="Chưa có dữ liệu">{label}</PageState> }
export function ErrorState({ error, onRetry }: { error: unknown; onRetry?: () => void }) {
  const message = error instanceof ApiError ? messageForError(error) : 'Không thể tải dữ liệu. Vui lòng thử lại.'
  return <PageState title="Không thể hoàn tất" action={onRetry && <button type="button" onClick={onRetry}>Thử lại</button>}>
    {message}{error instanceof ApiError && error.traceId && <small> Mã đối chiếu: {error.traceId}</small>}
  </PageState>
}
