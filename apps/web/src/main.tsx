import { createRoot } from 'react-dom/client'

const root = document.getElementById('root')
if (root === null) {
  throw new Error('SDU root element is missing')
}

createRoot(root).render(
  <main>
    <h1>SDU</h1>
  </main>,
)
