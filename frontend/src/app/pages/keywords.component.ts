import { Component, OnInit, inject, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { MatButtonModule } from '@angular/material/button';
import { MatCardModule } from '@angular/material/card';
import { MatFormFieldModule } from '@angular/material/form-field';
import { MatInputModule } from '@angular/material/input';
import { MatSnackBar } from '@angular/material/snack-bar';
import { ApiService, KeywordSummary, Profile } from '../api.service';

@Component({
  standalone: true,
  imports: [FormsModule, MatButtonModule, MatCardModule, MatFormFieldModule, MatInputModule],
  styles: [`
    .keywords-page { display: flex; flex-direction: column; gap: 16px; }
    .card-header { padding: 16px 16px 8px; }
    .card-subtitle { margin: 4px 0 0; color: #5f6368; font-size: 13px; line-height: 1.5; }
    .section-heading { margin: 20px 0 8px; font-size: 16px; font-weight: 500; color: #1f2937; }
    .actions-row { display: flex; flex-wrap: wrap; gap: 12px; align-items: center; margin-top: 8px; }
    .chip-grid { display: flex; flex-wrap: wrap; gap: 8px; margin-top: 10px; }
    .chip-btn { border-radius: 20px; font-size: 13px; }
    .coverage-table { width: 100%; min-width: 520px; border-collapse: collapse; margin-top: 8px; }
    .coverage-table th, .coverage-table td { text-align: left; padding: 10px 12px; border-bottom: 1px solid #e5e7eb; font-size: 13px; }
    .coverage-table th { font-weight: 500; color: #4b5563; background: #f9fafb; }
    @media (max-width: 600px) {
      .card-header { padding: 12px 12px 4px; }
      .actions-row button { width: 100%; }
      .section-heading { font-size: 15px; }
    }
  `],
  template: `
  <div class="page keywords-page">
    <mat-card>
      <mat-card-header class="card-header">
        <mat-card-title>Profile Keywords &amp; Skills</mat-card-title>
        <mat-card-subtitle class="card-subtitle">
          Skills listed here are synced with your Profile Skills and immediately recalculate job match scores across the portal.
        </mat-card-subtitle>
      </mat-card-header>
      <mat-card-content>
        <mat-form-field class="full" appearance="outline">
          <mat-label>Your skills and keywords (comma separated)</mat-label>
          <textarea matInput rows="4" [(ngModel)]="keywords"></textarea>
        </mat-form-field>
        <div class="actions-row">
          <button mat-flat-button color="primary" [disabled]="saving()" (click)="save()">
            {{ saving() ? 'Saving...' : 'Save keywords and recalculate matches' }}
          </button>
        </div>
      </mat-card-content>
    </mat-card>

    <mat-card>
      <mat-card-header class="card-header">
        <mat-card-title>Suggestions from Job Descriptions</mat-card-title>
        <mat-card-subtitle class="card-subtitle">
          Click any suggested keyword to add it directly to your saved Profile Skills and recalculate job matches.
        </mat-card-subtitle>
      </mat-card-header>
      <mat-card-content>
        @if (summary(); as summary) {
          <p class="muted">Analyzed {{ summary.jobsAnalyzed }} recent job descriptions with available description text.</p>

          <h3 class="section-heading">Common job keywords missing from your profile</h3>
          @if (summary.missingCommonKeywords.length) {
            <div class="chip-grid">
              @for (suggestion of summary.missingCommonKeywords; track suggestion.keyword) {
                <button mat-stroked-button class="chip-btn" type="button"
                  [disabled]="saving()"
                  (click)="add(suggestion.keyword)"
                  [title]="'Found in ' + suggestion.jobCount + ' job descriptions'">
                  + {{ suggestion.keyword }} ({{ suggestion.jobCount }})
                </button>
              }
            </div>
          } @else {
            <p class="muted">No additional supported skill keywords were found in recent job descriptions.</p>
          }

          <h3 class="section-heading">Your profile skill coverage</h3>
          @if (summary.profileSkillCoverage.length) {
            <div class="scroll">
              <table class="coverage-table">
                <thead>
                  <tr>
                    <th>Profile keyword</th>
                    <th>Found in jobs</th>
                    <th>Missing from jobs</th>
                    <th>Score impact per missing skill</th>
                  </tr>
                </thead>
                <tbody>
                  @for (skill of summary.profileSkillCoverage; track skill.keyword) {
                    <tr>
                      <td><strong>{{ skill.keyword }}</strong></td>
                      <td>{{ skill.jobsWithKeyword }}</td>
                      <td>{{ skill.jobsMissingKeyword }}</td>
                      <td>-{{ skill.pointsLostPerMissingJob }} pts</td>
                    </tr>
                  }
                </tbody>
              </table>
            </div>
            <p class="muted" style="margin-top: 10px;">
              Score impact reflects the skill-weight portion (50 points divided across your listed skills) when a keyword is absent from a job.
            </p>
          } @else {
            <p class="muted">Add skills to your profile to see which ones affect skill coverage.</p>
          }
        } @else {
          <p class="muted">Loading keyword suggestions...</p>
        }
      </mat-card-content>
    </mat-card>
  </div>`
})
export class KeywordsComponent implements OnInit {
  private api = inject(ApiService);
  private bar = inject(MatSnackBar);
  keywords = '';
  private profile: Profile | null = null;
  summary = signal<KeywordSummary | null>(null);
  saving = signal(false);

  ngOnInit() {
    this.api.profile().subscribe(profile => {
      this.profile = profile;
      this.keywords = profile.skills ?? '';
    });
    this.api.profileKeywords().subscribe(summary => this.summary.set(summary));
  }

  add(keyword: string) {
    if (this.saving()) return;
    this.saving.set(true);
    this.api.addProfileKeyword(keyword).subscribe({
      next: summary => {
        this.summary.set(summary);
        this.keywords = summary.profileKeywords ?? this.keywords;
        if (this.profile) {
          this.profile = { ...this.profile, skills: this.keywords };
        }
        this.saving.set(false);
        this.bar.open(`Added "${keyword}" to Profile Skills and recalculated matches`, undefined, { duration: 3000 });
      },
      error: () => {
        this.saving.set(false);
        this.bar.open(`Failed to add "${keyword}"`, undefined, { duration: 3000 });
      }
    });
  }

  save() {
    if (!this.profile || this.saving()) return;
    this.saving.set(true);
    this.api.saveProfile({ ...this.profile, skills: this.keywords }).subscribe({
      next: profile => {
        this.profile = profile;
        this.keywords = profile.skills ?? '';
        this.bar.open('Keywords saved to Profile Skills; job matches recalculated', undefined, { duration: 3000 });
        this.api.profileKeywords().subscribe(summary => {
          this.summary.set(summary);
          this.saving.set(false);
        });
      },
      error: () => {
        this.saving.set(false);
        this.bar.open('Failed to save keywords', undefined, { duration: 3000 });
      }
    });
  }
}
