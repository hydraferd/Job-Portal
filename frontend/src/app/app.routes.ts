import { Routes } from '@angular/router';
import { DashboardComponent } from './pages/dashboard.component';
import { JobsComponent } from './pages/jobs.component';
import { CompaniesComponent } from './pages/companies.component';
import { ProfileComponent } from './pages/profile.component';
// import { CredentialsComponent } from './pages/credentials.component';
import { SchedulerComponent } from './pages/scheduler.component';
import { KeywordsComponent } from './pages/keywords.component';
import { UsaGccComponent } from './pages/usa-gcc.component';
// import { ThirdPartyJobsComponent } from './pages/third-party-jobs.component';

export const routes: Routes = [
  { path: '', pathMatch: 'full', redirectTo: 'dashboard' },
  { path: 'dashboard', component: DashboardComponent },
  { path: 'jobs', component: JobsComponent, data: { applied: false } },
  { path: 'usa-gcc', component: UsaGccComponent },
  // { path: 'third-party-portals', component: ThirdPartyJobsComponent },
  { path: 'applied', component: JobsComponent, data: { applied: true } },
  { path: 'companies', component: CompaniesComponent },
  { path: 'profile', component: ProfileComponent },
  { path: 'profile-keywords', component: KeywordsComponent },
//   { path: 'credentials', component: CredentialsComponent },
  { path: 'scheduler', component: SchedulerComponent },
  { path: '**', redirectTo: 'dashboard' }
];
