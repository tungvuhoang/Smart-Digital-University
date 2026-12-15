import { useId, type ReactNode } from 'react'

export function FormField({ label, hint, error, children }: { label: string; hint?: string; error?: string; children: (id: string, describedBy?: string) => ReactNode }) {
  const id = useId()
  const describedBy = hint || error ? `${id}-description` : undefined
  return <div className="form-field"><label htmlFor={id}>{label}</label>{children(id, describedBy)}
    {hint && !error && <small id={describedBy}>{hint}</small>}{error && <small id={describedBy} role="alert" className="field-error">{error}</small>}
  </div>
}

export function FormActions({ busy, submitLabel, children }: { busy: boolean; submitLabel: string; children?: ReactNode }) {
  return <div className="form-actions"><button type="submit" disabled={busy}>{busy ? 'Đang xử lý…' : submitLabel}</button>{children}</div>
}
