import { useEffect, useState } from 'react'

export interface Remote<T> { loading: boolean; value: T | null; error: unknown; reload: () => void }
export function useLoad<T>(key: string, load: (signal: AbortSignal) => Promise<T>): Remote<T> {
  const [revision, setRevision] = useState(0)
  const [state, setState] = useState<{ loading: boolean; value: T | null; error: unknown }>({ loading: true, value: null, error: null })
  useEffect(() => {
    const controller = new AbortController()
    setState(previous => ({ loading: true, value: previous.value, error: null }))
    load(controller.signal).then(value => { if (!controller.signal.aborted) setState({ loading: false, value, error: null }) })
      .catch(error => { if (!controller.signal.aborted) setState({ loading: false, value: null, error }) })
    return () => controller.abort()
    // Loader identity is represented by key and revision; callers provide a stable API instance.
  }, [key, revision])
  return { ...state, reload: () => setRevision(value => value + 1) }
}
