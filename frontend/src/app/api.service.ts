import { Injectable, inject } from '@angular/core';
import { HttpClient } from '@angular/common/http';

export interface Company { id?: number; name: string; platform: string; boardToken?: string; careersUrl?: string; enabled: boolean; lastSyncAt?: string; openings?: number; category?: string; hqCountry?: string; syncStatus?: string; disabledReason?: string; }
export interface Job { id: number; company: Company; title: string; location: string; url: string; postedAt?: string; discoveredAt: string; matchScore: number; matched: boolean; applied: boolean; appliedAt?: string; experienceText?: string; extractedSkills?: string; preferredSkills?: string; education?: string; seniority?: string; }
export interface CategoryCompanyCount { id: number; name: string; hqCountry?: string; totalJobs: number; matchedJobs: number; }
export interface CategorySummary { category: string; totalJobs: number; matchedJobs: number; companies: CategoryCompanyCount[]; }
export interface ThirdPartyJob { id: number; portalName: string; companyName: string; title: string; location: string; url: string; postedAt?: string; discoveredAt: string; matchScore: number; matched: boolean; applied: boolean; appliedAt?: string; }
export interface ThirdPartySummary { totalRecent: number; matchedRecent: number; portals: string[]; syncing: boolean; }
export interface ThirdPartySyncResult { fetched: number; saved: number; matched: number; totalRecent: number; matchedRecent: number; errors: string[]; }
export interface Page<T> { content: T[]; totalElements: number; }
export interface Run { id: number; triggerType: string; startedAt: string; finishedAt?: string; status: string; companiesScanned: number; jobsFound: number; newJobs: number; matchedJobs: number; duplicates: number; failures: number; log?: string; }
export interface Stats { companies: number; discovered: number; matched: number; lastRun: Run | null; byCompany: { company: string; openings: number; matched: number }[]; }
export interface PlatformInfo { platform: string; discovery: boolean; autoApply: boolean; note: string; }
export interface Profile { fullName: string; email: string; phone: string; experienceYears: number; skills: string; locations: string; roles: string; expectedCtc: string; noticePeriodDays: number; minMatchScore: number; freshnessDays: number; /* resumeUrl: string; resumeFileName: string; */ defaultPortalUsername: string; defaultPortalEmail: string; defaultPortalPassword: string | null; defaultPortalPasswordSet: boolean; }
export interface KeywordSuggestion { keyword: string; jobCount: number; }
export interface ProfileSkillCoverage { keyword: string; jobsWithKeyword: number; jobsMissingKeyword: number; pointsLostPerMissingJob: number; }
export interface KeywordSummary { profileKeywords: string; jobsAnalyzed: number; profileSkillCoverage: ProfileSkillCoverage[]; missingCommonKeywords: KeywordSuggestion[]; }
export interface Credential { platform: string; username: string; password: string; updatedAt: string; }

@Injectable({ providedIn: 'root' })
export class ApiService {
  private http = inject(HttpClient);
  stats = () => this.http.get<Stats>('/api/stats');
  platforms = () => this.http.get<PlatformInfo[]>('/api/platforms');
  jobs = (matched: boolean | null, applied: boolean, page: number, size: number, serviceMnc = false,
          extra?: { category?: string; companyId?: number | null; q?: string; location?: string; skill?: string; sort?: string }) => {
    const params: Record<string, string | number | boolean> = {
      page, size, applied,
      ...(matched === null ? {} : { matched }),
      ...(serviceMnc ? { serviceMnc: true } : {}),
      ...(extra?.category ? { category: extra.category } : {}),
      ...(extra?.companyId ? { companyId: extra.companyId } : {}),
      ...(extra?.q ? { q: extra.q } : {}),
      ...(extra?.location ? { location: extra.location } : {}),
      ...(extra?.skill ? { skill: extra.skill } : {}),
      ...(extra?.sort ? { sort: extra.sort } : {})
    };
    return this.http.get<Page<Job>>('/api/jobs', { params });
  };
  categorySummary = (category: string) => this.http.get<CategorySummary>('/api/jobs/category-summary', { params: { category } });
  setApplied = (id: number, applied: boolean) => this.http.patch<Job>(`/api/jobs/${id}/applied`, { applied });
  thirdPartyJobs = (matched: boolean | null, portal: string, page: number, size: number) =>
    this.http.get<Page<ThirdPartyJob>>('/api/third-party-jobs', {
      params: { page, size, ...(matched === null ? {} : { matched }), ...(portal ? { portal } : {}) }
    });
  thirdPartySummary = () => this.http.get<ThirdPartySummary>('/api/third-party-jobs/summary');
  syncThirdPartyJobs = () => this.http.post<ThirdPartySyncResult>('/api/third-party-jobs/sync', {});
  setThirdPartyApplied = (id: number, applied: boolean) => this.http.patch<ThirdPartyJob>(`/api/third-party-jobs/${id}/applied`, { applied });
  companies = () => this.http.get<Company[]>('/api/companies');
  saveCompany = (c: Company) => c.id ? this.http.put<Company>(`/api/companies/${c.id}`, c) : this.http.post<Company>('/api/companies', c);
  deleteCompany = (id: number) => this.http.delete(`/api/companies/${id}`);
  profile = () => this.http.get<Profile>('/api/profile');
  saveProfile = (p: Profile) => this.http.put<Profile>('/api/profile', p);
  profileKeywords = () => this.http.get<KeywordSummary>('/api/profile/keywords');
  addProfileKeyword = (keyword: string) => this.http.post<KeywordSummary>('/api/profile/keywords/add', { keyword });
  // fetchResume = (url: string) => this.http.post<Profile>('/api/profile/resume/fetch', { url });
  // uploadResume = (f: File) => { const d = new FormData(); d.append('file', f); return this.http.post<Profile>('/api/profile/resume/upload', d); };
  credentials = () => this.http.get<Credential[]>('/api/credentials');
  saveCredential = (platform: string, username: string, password: string) => this.http.put<Credential>(`/api/credentials/${platform}`, { username, password });
  deleteCredential = (platform: string) => this.http.delete(`/api/credentials/${platform}`);
  runs = () => this.http.get<Run[]>('/api/runs');
  trigger = () => this.http.post('/api/runs/trigger', {});
}
