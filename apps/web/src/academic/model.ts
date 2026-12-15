import type { Page, Section, Term } from '../student/model'

export type { Page, Section, Term }
export interface Course { courseId: string; code: string; name: string; defaultCredits: number; version: number }
export interface Preparation { termId: string; preparationStatus: string; registrationStatus: string | null;
  registrationVersion: number; expectedSections: number; receivedSections: number; closureId: string | null;
  lastErrorCode: string | null; updatedAt: string }
export type TermInput = Pick<Term, 'code' | 'name' | 'registrationOpenAt' | 'registrationCloseAt' | 'paymentDueAt'>
export type CourseInput = Pick<Course, 'code' | 'name' | 'defaultCredits'>
export type SectionInput = Pick<Section, 'termId' | 'courseId' | 'sectionCode' | 'credits' | 'capacity' | 'scheduleSlots'>

export function conditionalVersion(version: number): string {
  if (!Number.isSafeInteger(version) || version < 1) throw new Error('Phiên bản dữ liệu không hợp lệ')
  return `"${version}"`
}
export function canOpenTerm(term: Pick<Term, 'registrationStatus' | 'registrationOpenAt' | 'registrationCloseAt'>, now: number): boolean {
  return term.registrationStatus === 'READY' && now >= Date.parse(term.registrationOpenAt) && now < Date.parse(term.registrationCloseAt)
}
export function canCloseTerm(term: Pick<Term, 'registrationStatus' | 'registrationOpenAt' | 'registrationCloseAt'>, now: number): boolean {
  return term.registrationStatus === 'OPEN' && now >= Date.parse(term.registrationCloseAt)
}
