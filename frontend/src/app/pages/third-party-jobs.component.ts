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
import { MatSelectModule } from '@angular/material/select';
import { MatSnackBar } from '@angular/material/snack-bar';
import { ApiService, ThirdPartyJob, ThirdPartySummary } from '../api.service';

@Component({
  standalone: true,
  imports: [
    FormsModule, DatePipe, MatCardModule, MatTableModule, MatPaginatorModule,
    MatButtonToggleModule, MatChipsModule, MatIconModule, MatButtonModule,
    MatCheckboxModule, MatFormFieldModule, MatSelectModule
  ],
  template: `
  <div class="page"><mat-card><mat-card-content>
    <div class="row" style="align-items:center;justify-content:space-between;flex-wrap:wrap;gap:12px">
      <div class="row" style="align-items:center;flex-wrap:wrap;gap:12px">
        <mat-button-toggle-group [value]="filter" (change)="setFilter($event.value)">
          <mat-button-toggle value="matched">Matched to profile</mat-button-toggle>
          <mat-button-toggle value="all">All pulled</mat-button-toggle>
          <mat-button-toggle value="unmatched">Below threshold</mat-button-toggle>
        </mat-button-toggle-group>
        <mat-form-field subscriptSizing="dynamic" style="min-width:170px">
          <mat-label>Portal</mat-label>
          <mat-select [value]="portal" (selectionChange)="setPortal($event.value)">
            <mat-option value="">All portals</mat-option>
            @for (p of portals(); track p) {
              <mat-option [value]="p">{{ p }}</mat-option>
            }
          </mat-select>
        </mat-form-field>
      </div>
      <button mat-flat-button color="primary" [disabled]="syncing()" (click)="sync()">
        {{ syncing() ? 'Syncing…' : 'Sync 3rd party portals' }}
      </button>
    </div>

    <p class="muted" style="margin-top:8px">
      Open remote/global job portals (Remotive, Jobicy, Himalayas, Arbeitnow) filtered against your saved Profile roles, skills, locations, experience, minimum match score, and freshness window—kept separate from your main Jobs (Matched / All) views.
      @if (summary(); as s) {
        <span> ({{ s.matchedRecent }} matched out of {{ s.totalRecent }} recent pulled listings.)</span>
      }
    </p>

    <div class="scroll"><table mat-table [dataSource]="rows()" class="full">
      <ng-container matColumnDef="applied"><th mat-header-cell *matHeaderCellDef>Applied</th>
        <td mat-cell *matCellDef="let j"><mat-checkbox [checked]="j.applied" (change)="toggle(j, $event.checked)" /></td></ng-container>
      <ng-container matColumnDef="portal"><th mat-header-cell *matHeaderCellDef>Portal</th><td mat-cell *matCellDef="let j">{{ j.portalName }}</td></ng-container>
      <ng-container matColumnDef="company"><th mat-header-cell *matHeaderCellDef>Company</th><td mat-cell *matCellDef="let j">{{ j.companyName || '-' }}</td></ng-container>
      <ng-container matColumnDef="title"><th mat-header-cell *matHeaderCellDef>Title</th><td mat-cell *matCellDef="let j"><a [href]="j.url" target="_blank" rel="noopener">{{ j.title }}</a></td></ng-container>
      <ng-container matColumnDef="location"><th mat-header-cell *matHeaderCellDef>Location</th><td mat-cell *matCellDef="let j">{{ j.location || '-' }}</td></ng-container>
      <ng-container matColumnDef="score"><th mat-header-cell *matHeaderCellDef>Score</th>
        <td mat-cell *matCellDef="let j"><mat-chip [highlighted]="j.matched">{{ j.matchScore }}</mat-chip></td></ng-container>
      <ng-container matColumnDef="found"><th mat-header-cell *matHeaderCellDef>Age</th><td mat-cell *matCellDef="let j" [title]="(j.postedAt || j.discoveredAt) | date:'medium'">{{ age(j) }}</td></ng-container>
      <ng-container matColumnDef="apply"><th mat-header-cell *matHeaderCellDef></th>
        <td mat-cell *matCellDef="let j"><a mat-stroked-button [href]="j.url" target="_blank" rel="noopener">Apply</a></td></ng-container>
      <tr mat-header-row *matHeaderRowDef="cols"></tr><tr mat-row *matRowDef="let r; columns: cols"></tr>
    </table></div>
    @if (!rows().length) {
      <p class="muted" style="margin-top:12px">
        @if ((summary()?.totalRecent ?? 0) === 0) {
          No 3rd-party jobs pulled yet. Click "Sync 3rd party portals" to fetch open listings.
        } @else {
          No jobs match this filter. Try adding "remote" to Preferred locations in Profile if you want worldwide remote matches, or switch to "All pulled".
        }
      </p>
    }
    <mat-paginator [length]="total()" [pageSize]="size" [pageSizeOptions]="[10,25,50,100]" (page)="onPage($event)" />
  </mat-card-content></mat-card></div>`
})
export class ThirdPartyJobsComponent implements OnInit {
  private api = inject(ApiService);
  private bar = inject(MatSnackBar);

  rows = signal<ThirdPartyJob[]>([]);
  total = signal(0);
  summary = signal<ThirdPartySummary | null>(null);
  portals = signal<string[]>(['Remotive', 'Jobicy', 'Himalayas', 'Arbeitnow']);
  syncing = signal(false);

  cols = ['applied', 'portal', 'company', 'title', 'location', 'score', 'found', 'apply'];
  filter: 'matched' | 'all' | 'unmatched' = 'matched';
  portal = '';
  page = 0;
  size = 25;

  ngOnInit() {
    this.loadSummary();
    this.load();
  }

  setFilter(f: 'matched' | 'all' | 'unmatched') {
    this.filter = f;
    this.page = 0;
    this.load();
  }

  setPortal(p: string) {
    this.portal = p;
    this.page = 0;
    this.load();
  }

  onPage(e: PageEvent) {
    this.page = e.pageIndex;
    this.size = e.pageSize;
    this.load();
  }

  toggle(j: ThirdPartyJob, checked: boolean) {
    this.api.setThirdPartyApplied(j.id, checked).subscribe(() => this.load());
  }

  sync() {
    this.syncing.set(true);
    this.api.syncThirdPartyJobs().subscribe({
      next: res => {
        this.syncing.set(false);
        const note = res.errors.length ? ` (${res.errors.length} portal warning)` : '';
        this.bar.open(`Synced ${res.fetched} listings: ${res.saved} new, ${res.matched} matched${note}`, undefined, { duration: 4000 });
        this.loadSummary();
        this.load();
      },
      error: err => {
        this.syncing.set(false);
        this.bar.open(err?.error?.error || 'Failed to sync 3rd party portals', 'OK', { duration: 4000 });
      }
    });
  }

  age(j: ThirdPartyJob): string {
    const d = Math.floor((Date.now() - new Date(j.postedAt ?? j.discoveredAt).getTime()) / 86400000);
    const when = d <= 0 ? 'today' : d === 1 ? '1 day ago' : `${d} days ago`;
    return (j.postedAt ? 'Posted ' : 'Found ') + when;
  }

  private loadSummary() {
    this.api.thirdPartySummary().subscribe(s => {
      this.summary.set(s);
      if (s.portals?.length) this.portals.set(s.portals);
    });
  }

  load() {
    const m = this.filter === 'all' ? null : this.filter === 'matched';
    this.api.thirdPartyJobs(m, this.portal, this.page, this.size).subscribe(p => {
      this.rows.set(p.content);
      this.total.set(p.totalElements);
    });
  }
}
