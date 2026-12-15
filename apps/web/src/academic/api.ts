import { apiRequest } from '../transport'
import { conditionalVersion, type Course, type CourseInput, type Page, type Preparation, type Section, type SectionInput, type Term, type TermInput } from './model'

export function createAcademicApi(token: () => Promise<string | null>) {
  async function call<T>(path: string, method: 'GET' | 'POST' | 'PATCH' = 'GET', body?: unknown, version?: number): Promise<T> {
    const access = await token()
    if (!access) throw new Error('Phiên đăng nhập đã hết hạn.')
    return apiRequest<T>(path, { token: access, method, body, ifMatch: version === undefined ? undefined : conditionalVersion(version) })
  }
  return {
    terms: (page = 0) => call<Page<Term>>(`/api/v1/terms?page=${page}&size=100`),
    courses: (page = 0) => call<Page<Course>>(`/api/v1/admin/courses?page=${page}&size=100`),
    sections: (termId: string, page = 0) => call<Page<Section>>(`/api/v1/sections?termId=${termId}&page=${page}&size=100`),
    createTerm: (input: TermInput) => call<Term>('/api/v1/admin/terms', 'POST', input),
    patchTerm: (term: Term, input: Partial<Omit<TermInput, 'code'>>) => call<Term>(`/api/v1/admin/terms/${term.termId}`, 'PATCH', input, term.version),
    createCourse: (input: CourseInput) => call<Course>('/api/v1/admin/courses', 'POST', input),
    patchCourse: (course: Course, input: Partial<CourseInput>) => call<Course>(`/api/v1/admin/courses/${course.courseId}`, 'PATCH', input, course.version),
    createSection: (input: SectionInput) => call<Section>('/api/v1/admin/sections', 'POST', input),
    patchSection: (section: Section, input: Partial<Omit<SectionInput, 'termId'>>) => call<Section>(`/api/v1/admin/sections/${section.sectionId}`, 'PATCH', input, section.version),
    publish: (id: string) => call<Section>(`/api/v1/admin/sections/${id}/publish`, 'POST', {}),
    prepare: (id: string) => call<unknown>(`/api/v1/admin/terms/${id}/prepare`, 'POST', {}),
    status: (id: string) => call<Preparation>(`/api/v1/admin/terms/${id}/registration-status`),
    open: (id: string) => call<unknown>(`/api/v1/admin/terms/${id}/open`, 'POST', {}),
    close: (id: string) => call<unknown>(`/api/v1/admin/terms/${id}/close`, 'POST', {}),
  }
}
