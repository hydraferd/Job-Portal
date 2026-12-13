import { Component, OnInit, inject, signal } from '@angular/core';
import { DatePipe } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { MatCardModule } from '@angular/material/card';
import { MatTableModule } from '@angular/material/table';
import { MatPaginatorModule, PageEvent } from '@angular/material/paginator';
import { MatButtonToggleModule } from '@angular/material/button-toggle';
import { MatChipsModule } from '@angular/material/chips';
import { MatIconModule } from '@angular/material/icon';
import { MatButtonModule } from '@angular/material/button';
import { MatCheckboxModule } from '@angular/material/checkbox';
import { MatFormFieldModule } from '@angular/material/form-field';
import { MatInputModule } from '@angular/material/input';
import { MatSelectModule } from '@angular/material/select';
import { ApiService, CategorySummary, Job } from '../api.service';

@Component({
  standalone: true,
  imports: [
    FormsModule,
    MatCardModule,
    MatTableModule,
    MatPaginatorModule,
    MatButtonToggleModule,
    MatChipsModule,
    MatIconModule,
    MatButtonModule,
    MatCheckboxModule,
    MatFormFieldModule,
    MatInputModule,
    MatSelectModule,
    DatePipe
  ],
  styles: [`
    .gcc-header { display: flex; flex-wrap: wrap; justify-content: space-between; align-items: flex-start; gap: 12px; margin-bottom: 12px; }
    .gcc-title { margin: 0; font-size: 20px; font-weight: 500; }
    .gcc-stats { display: flex; flex-wrap: wrap; gap: 8px; }
    .filters-row { display: flex; flex-wrap: wrap; gap: 12px; align-items: center; margin-bottom: 12px; }
    .filters-row mat-form-field { flex: 1 1 180px; }
    .skill-text { font-size: 12px; color: #374151; max-width: 240px; display: inline-block; }
    @media (max-width: 600px) {
      .filters-row mat-form-field { flex: 1 1 100%; }
    }
  `],
  template: `
  <div class="page">
    <mat-card>
      <mat-card-content>
        <div class="gcc-header">
          <div>
            <h2 class="gcc-title">USA GCC Companies in India</h2>
            <p class="muted" style="margin:4px 0 0">
              Verified USA-headquartered companies operating Global Capability / Engineering Centers in India.
            </p>
          </div>
          @if (summary(); as s) {
            <div class="gcc-stats">
              <mat-chip>{{ s.companies.length }} Active USA GCCs</mat-chip>
              <mat-chip>{{ s.totalJobs }} Recent Jobs</mat-chip>
              <mat-chip highlighted>{{ s.matchedJobs }} Matched</mat-chip>
            </div>
          }
        </div>

        <div class="filters-row">
          <mat-button-toggle-group [value]="matchedFilter" (change)="setMatchedFilter($event.value)">
            <mat-button-toggle value="all">All ({{ summary()?.totalJobs ?? total() }})</mat-button-toggle>
            <mat-button-toggle value="matched">Matched ({{ summary()?.matchedJobs ?? 0 }})</mat-button-toggle>
          </mat-button-toggle-group>

          <mat-form-field appearance="outline" subscriptSizing="dynamic">
            <mat-label>Search title, company, skill</mat-label>
            <input matInput [(ngModel)]="q" (keyup.enter)="applyFilters()" placeholder="e.g. Java, Databricks, Bengaluru">
          </mat-form-field>

          <mat-form-field appearance="outline" subscriptSizing="dynamic">
            <mat-label>Company</mat-label>
            <mat-select [(ngModel)]="companyId" (selectionChange)="applyFilters()">
              <mat-option [value]="null">All USA GCCs</mat-option>
              @for (c of summary()?.companies ?? []; track c.id) {
                <mat-option [value]="c.id">{{ c.name }} ({{ c.totalJobs }})</mat-option>
              }
            </mat-select>
          </mat-form-field>

          <mat-form-field appearance="outline" subscriptSizing="dynamic">
            <mat-label>Location</mat-label>
            <input matInput [(ngModel)]="location" (keyup.enter)="applyFilters()" placeholder="e.g. Bengaluru, Hyderabad">
          </mat-form-field>

          <mat-form-field appearance="outline" subscriptSizing="dynamic">
            <mat-label>Sort by</mat-label>
            <mat-select [(ngModel)]="sort" (selectionChange)="applyFilters()">
              <mat-option value="recent">Posted Date (Newest)</mat-option>
              <mat-option value="score">Match Score</mat-option>
              <mat-option value="company">Company Name</mat-option>
              <mat-option value="title">Job Title</mat-option>
            </mat-select>
          </mat-form-field>

          <button mat-flat-button color="primary" (click)="applyFilters()">Apply</button>
          <button mat-stroked-button (click)="resetFilters()">Reset</button>
        </div>

        <div class="scroll">
          <table mat-table [dataSource]="rows()" class="full">
            <ng-container matColumnDef="applied">
              <th mat-header-cell *matHeaderCellDef>Applied</th>
              <td mat-cell *matCellDef="let j"><mat-checkbox [checked]="j.applied" (change)="toggle(j, $event.checked)" /></td>
            </ng-container>
            <ng-container matColumnDef="company">
              <th mat-header-cell *matHeaderCellDef>Company</th>
              <td mat-cell *matCellDef="let j">{{ j.company.name }}</td>
            </ng-container>
            <ng-container matColumnDef="title">
              <th mat-header-cell *matHeaderCellDef>Title</th>
              <td mat-cell *matCellDef="let j"><a [href]="j.url" target="_blank" rel="noopener">{{ j.title }}</a></td>
            </ng-container>
            <ng-container matColumnDef="location">
              <th mat-header-cell *matHeaderCellDef>Location</th>
              <td mat-cell *matCellDef="let j">{{ j.location || 'India' }}</td>
            </ng-container>
            <ng-container matColumnDef="experience">
              <th mat-header-cell *matHeaderCellDef>Experience</th>
              <td mat-cell *matCellDef="let j">{{ j.experienceText || (j.minExperienceYears != null ? j.minExperienceYears + '+ yrs' : '—') }}</td>
            </ng-container>
            <ng-container matColumnDef="skills">
              <th mat-header-cell *matHeaderCellDef>Skills</th>
              <td mat-cell *matCellDef="let j"><span class="skill-text">{{ j.extractedSkills || '—' }}</span></td>
            </ng-container>
            <ng-container matColumnDef="score">
              <th mat-header-cell *matHeaderCellDef>Score</th>
              <td mat-cell *matCellDef="let j"><mat-chip [highlighted]="j.matched">{{ j.matchScore }}</mat-chip></td>
            </ng-container>
            <ng-container matColumnDef="posted">
              <th mat-header-cell *matHeaderCellDef>Posted</th>
              <td mat-cell *matCellDef="let j" [title]="(j.postedAt || j.discoveredAt) | date:'medium'">{{ age(j) }}</td>
            </ng-container>
            <ng-container matColumnDef="apply">
              <th mat-header-cell *matHeaderCellDef></th>
              <td mat-cell *matCellDef="let j"><a mat-stroked-button [href]="j.url" target="_blank" rel="noopener">Apply</a></td>
            </ng-container>
            <tr mat-header-row *matHeaderRowDef="cols"></tr>
            <tr mat-row *matRowDef="let r; columns: cols"></tr>
          </table>
        </div>

        <mat-paginator [length]="total()" [pageSize]="size" [pageIndex]="page" [pageSizeOptions]="[10,25,50,100]" (page)="onPage($event)" />
      </mat-card-content>
    </mat-card>
  </div>`
})
export class UsaGccComponent implements OnInit {
  private api = inject(ApiService);
  rows = signal<Job[]>([]);
  total = signal(0);
  summary = signal<CategorySummary | null>(null);
  cols = ['applied', 'company', 'title', 'location', 'experience', 'skills', 'score', 'posted', 'apply'];

  matchedFilter: 'all' | 'matched' = 'all';
  companyId: number | null = null;
  q = '';
  location = '';
  sort = 'recent';
  page = 0;
  size = 25;

  ngOnInit() {
    this.api.categorySummary('USA_GCC').subscribe(s => this.summary.set(s));
    this.load();
  }

  setMatchedFilter(v: 'all' | 'matched') {
    this.matchedFilter = v;
    this.page = 0;
    this.load();
  }

  applyFilters() {
    this.page = 0;
    this.load();
  }

  resetFilters() {
    this.matchedFilter = 'all';
    this.companyId = null;
    this.q = '';
    this.location = '';
    this.sort = 'recent';
    this.page = 0;
    this.load();
  }

  onPage(e: PageEvent) {
    this.page = e.pageIndex;
    this.size = e.pageSize;
    this.load();
  }

  toggle(j: Job, checked: boolean) {
    this.api.setApplied(j.id, checked).subscribe(() => this.load());
  }

  age(j: Job): string {
    const d = Math.floor((Date.now() - new Date(j.postedAt ?? j.discoveredAt).getTime()) / 86400000);
    const when = d <= 0 ? 'today' : d === 1 ? '1 day ago' : `${d} days ago`;
    return (j.postedAt ? 'Posted ' : 'Found ') + when;
  }

  load() {
    const matched = this.matchedFilter === 'matched' ? true : null;
    this.api.jobs(matched, false, this.page, this.size, false, {
      category: 'USA_GCC',
      companyId: this.companyId,
      q: this.q,
      location: this.location,
      sort: this.sort
    }).subscribe(p => {
      this.rows.set(p.content);
      this.total.set(p.totalElements);
    });
  }
}
