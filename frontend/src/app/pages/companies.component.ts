import { Component, OnInit, inject, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { DatePipe } from '@angular/common';
import { MatCardModule } from '@angular/material/card';
import { MatTableModule } from '@angular/material/table';
import { MatFormFieldModule } from '@angular/material/form-field';
import { MatInputModule } from '@angular/material/input';
import { MatSelectModule } from '@angular/material/select';
import { MatButtonModule } from '@angular/material/button';
import { MatIconModule } from '@angular/material/icon';
import { MatSlideToggleModule } from '@angular/material/slide-toggle';
import { MatSnackBar } from '@angular/material/snack-bar';
import { ApiService, Company, PlatformInfo } from '../api.service';

@Component({
  standalone: true,
  imports: [FormsModule, DatePipe, MatCardModule, MatTableModule, MatFormFieldModule, MatInputModule, MatSelectModule, MatButtonModule, MatIconModule, MatSlideToggleModule],
  template: `
  <div class="page">
    <mat-card><mat-card-header><mat-card-title>{{ form.id ? 'Edit' : 'Add' }} company</mat-card-title></mat-card-header>
    <mat-card-content>
      <div class="row">
        <mat-form-field><mat-label>Name</mat-label><input matInput [(ngModel)]="form.name"></mat-form-field>
        <mat-form-field><mat-label>Platform</mat-label>
          <mat-select [(ngModel)]="form.platform">
            @for (p of platforms(); track p.platform) { <mat-option [value]="p.platform">{{ p.platform }}{{ p.discovery ? '' : ' (unsupported)' }}</mat-option> }
          </mat-select></mat-form-field>
        <mat-form-field>        <mat-label>{{ tokenLabel() }}</mat-label><input matInput [(ngModel)]="form.boardToken" [placeholder]="boardTokenPlaceholder()" [disabled]="isBuiltIn() || form.platform === 'WORKDAY'"></mat-form-field>
        <mat-form-field><mat-label>{{ careersUrlLabel() }}</mat-label><input matInput [(ngModel)]="form.careersUrl" [placeholder]="careersUrlPlaceholder()" [disabled]="isBuiltIn()"></mat-form-field>
        <mat-slide-toggle [(ngModel)]="form.enabled">Enabled</mat-slide-toggle>
        <button mat-flat-button (click)="save()">Save</button>
        @if (form.id) { <button mat-button (click)="reset()">Cancel</button> }
      </div>
      <p class="muted">{{ selectedPlatformNote() }}</p>
    </mat-card-content></mat-card>
    <mat-card><mat-card-content class="scroll">
      <table mat-table [dataSource]="rows()" class="full">
        <ng-container matColumnDef="name"><th mat-header-cell *matHeaderCellDef>Name</th><td mat-cell *matCellDef="let c">{{ c.name }}</td></ng-container>
        <ng-container matColumnDef="platform"><th mat-header-cell *matHeaderCellDef>Platform</th><td mat-cell *matCellDef="let c">{{ c.platform }}</td></ng-container>
        <ng-container matColumnDef="openings"><th mat-header-cell *matHeaderCellDef>Openings (10 days)</th><td mat-cell *matCellDef="let c">{{ c.openings ?? 0 }}</td></ng-container>
        <ng-container matColumnDef="enabled"><th mat-header-cell *matHeaderCellDef>Enabled</th><td mat-cell *matCellDef="let c">{{ c.enabled ? 'Yes' : 'No' }}</td></ng-container>
        <ng-container matColumnDef="sync"><th mat-header-cell *matHeaderCellDef>Last sync</th><td mat-cell *matCellDef="let c">{{ c.lastSyncAt ? (c.lastSyncAt | date:'short') : '-' }}</td></ng-container>
        <ng-container matColumnDef="actions"><th mat-header-cell *matHeaderCellDef></th><td mat-cell *matCellDef="let c">
          <button mat-icon-button (click)="edit(c)"><mat-icon>edit</mat-icon></button>
          <button mat-icon-button (click)="remove(c)"><mat-icon>delete</mat-icon></button></td></ng-container>
        <tr mat-header-row *matHeaderRowDef="cols"></tr><tr mat-row *matRowDef="let r; columns: cols"></tr>
      </table>
    </mat-card-content></mat-card>
  </div>`
})
export class CompaniesComponent implements OnInit {
  private api = inject(ApiService); private bar = inject(MatSnackBar);
  rows = signal<Company[]>([]); platforms = signal<PlatformInfo[]>([]);
  cols = ['name', 'platform', 'openings', 'enabled', 'sync', 'actions'];
  form: Company = this.blank();
  blank(): Company { return { name: '', platform: 'GREENHOUSE', boardToken: '', careersUrl: '', enabled: true }; }
  isBuiltIn() {
    if (['INFOSYS', 'CAPGEMINI', 'MPHASIS', 'LTIMINDTREE', 'ADIDAS', 'VODAFONE_IDEA', 'MAKEMYTRIP', 'CISCO', 'NTT_DATA'].includes(this.form.platform)) return true;
    if (this.form.platform === 'ORACLE_RECRUITING'
      && this.form.name.trim().toLowerCase() === 'jpmorgan chase') return true;
    return this.form.platform === 'WORKDAY'
      && ['Nike', 'T-Mobile', 'CVS Health', 'Wells Fargo', 'PUMA', 'BD India',
        'Syneos Health', 'ReSource Pro', 'Assurant', 'RTX', 'Pfizer', 'Medtronic',
        'Johnson & Johnson', 'Ensemble Health Partners']
        .some(name => name.toLowerCase() === this.form.name.trim().toLowerCase());
  }
  tokenLabel() {
    if (this.form.platform === 'WORKDAY') return 'Not used for Workday';
    if (this.form.platform === 'ORACLE_RECRUITING') return 'Not used for Oracle Recruiting';
    if (this.isBuiltIn()) return 'Not used for built-in feed';
    if (this.form.platform === 'PERSONIO') return 'Personio subdomain';
    if (this.form.platform === 'WORKABLE') return 'Workable account slug';
    if (this.form.platform === 'RECRUITEE') return 'Recruitee subdomain';
    return 'Board token / company id';
  }
  careersUrlLabel() {
    if (this.isBuiltIn()) return 'Careers URL (configured automatically)';
    return this.form.platform === 'WORKDAY' || this.form.platform === 'CUSTOM'
      || this.form.platform === 'ORACLE_RECRUITING'
      ? 'Careers URL (required)' : 'Careers URL (optional)';
  }
  careersUrlPlaceholder() {
    return this.form.platform === 'WORKDAY'
      ? 'Complete *.myworkdayjobs.com site URL'
      : this.form.platform === 'ORACLE_RECRUITING'
      ? this.isBuiltIn() ? 'India jobs feed is configured automatically'
        : 'Oracle Candidate Experience URL; use ?location=India for India roles'
      : this.form.platform === 'INFOSYS' ? 'https://career.infosys.com/jobs?countrycode=IN'
      : this.form.platform === 'ADIDAS' ? 'Global jobs feed is configured automatically'
      : this.form.platform === 'CISCO' ? 'Global jobs feed is configured automatically'
      : this.isBuiltIn() ? 'India jobs feed is configured automatically'
      : this.form.platform === 'CUSTOM' ? 'https://company.example/careers' : '';
  }
  boardTokenPlaceholder() {
    if (this.form.platform === 'WORKABLE') return 'e.g. huggingface';
    if (this.form.platform === 'PERSONIO') return 'e.g. personio';
    if (this.form.platform === 'RECRUITEE') return 'e.g. jobs';
    return '';
  }
  selectedPlatformNote() {
    const info = this.platforms().find(p => p.platform === this.form.platform);
    return info?.note || 'Choose a supported public job-board platform. Credentials do not enable unsupported private portals.';
  }
  ngOnInit() { this.api.platforms().subscribe(p => this.platforms.set(p)); this.load(); }
  load() { this.api.companies().subscribe(c => this.rows.set(c)); }
  save() {
    const company = { ...this.form };
    delete company.openings;
    this.api.saveCompany(company).subscribe({
      next: () => { this.bar.open('Saved', undefined, { duration: 2000 }); this.reset(); this.load(); },
      error: (err) => this.bar.open(err?.error?.error || 'Failed to save company', 'OK', { duration: 4000 })
    });
  }
  edit(c: Company) { this.form = { ...c }; }
  reset() { this.form = this.blank(); }
  remove(c: Company) { if (confirm(`Delete ${c.name} and its stored jobs?`)) this.api.deleteCompany(c.id!).subscribe(() => this.load()); }
}
