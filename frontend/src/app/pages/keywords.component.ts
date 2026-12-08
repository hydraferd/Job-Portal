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
  template: `
  <div class="page">
    <mat-card>
      <mat-card-header><mat-card-title>Profile keywords</mat-card-title></mat-card-header>
      <mat-card-content>
      <p class="muted">Insights below use recent job descriptions already pulled into the portal. Your listed skills determine the skill portion of the score; adding a keyword changes future and recalculated scores, so only add skills you actually have.</p>
        <mat-form-field class="full">
          <mat-label>Your skills and keywords (comma separated)</mat-label>
          <textarea matInput rows="4" [(ngModel)]="keywords"></textarea>
        </mat-form-field>
        <button mat-flat-button (click)="save()">Save keywords and recalculate matches</button>
      </mat-card-content>
    </mat-card>
    <mat-card>
      <mat-card-header><mat-card-title>Suggestions from your job descriptions</mat-card-title></mat-card-header>
      <mat-card-content>
        @if (summary(); as summary) {
          <p class="muted">Analyzed {{ summary.jobsAnalyzed }} recent job descriptions with available description text.</p>
          <h3>Your profile skills that are missing from job descriptions</h3>
          @if (summary.profileSkillCoverage.length) {
            <div class="scroll">
              <table class="full">
                <thead><tr><th>Profile keyword</th><th>Found in jobs</th><th>Missing from jobs</th><th>Score reduction per missing skill</th></tr></thead>
                <tbody>
                  @for (skill of summary.profileSkillCoverage; track skill.keyword) {
                    <tr>
                      <td>{{ skill.keyword }}</td>
                      <td>{{ skill.jobsWithKeyword }}</td>
                      <td>{{ skill.jobsMissingKeyword }}</td>
                      <td>{{ skill.pointsLostPerMissingJob }} points</td>
                    </tr>
                  }
                </tbody>
              </table>
            </div>
            <p class="muted">Score reduction is the skill-weight portion (50 points divided across your listed skills) when that keyword is absent from a job. Role, location, and experience checks are scored separately.</p>
          } @else {
            <p>Add skills to your profile to see which ones affect skill coverage.</p>
          }
          <h3>Common job keywords missing from your profile</h3>
          @if (summary.missingCommonKeywords.length) {
            <div style="display:flex;flex-wrap:wrap;gap:8px">
              @for (suggestion of summary.missingCommonKeywords; track suggestion.keyword) {
                <button mat-stroked-button type="button" (click)="add(suggestion.keyword)"
                  [title]="'Found in ' + suggestion.jobCount + ' job descriptions'">
                  + {{ suggestion.keyword }} · {{ suggestion.jobCount }}
                </button>
              }
            </div>
          } @else {
            <p>No additional supported skill keywords were found in recent job descriptions.</p>
          }
        } @else {
          <p class="muted">Loading keyword suggestions…</p>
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

  ngOnInit() {
    this.api.profile().subscribe(profile => {
      this.profile = profile;
      this.keywords = profile.skills ?? '';
    });
    this.api.profileKeywords().subscribe(summary => this.summary.set(summary));
  }

  add(keyword: string) {
    const current = this.keywords.split(',').map(value => value.trim()).filter(Boolean);
    if (!current.some(value => value.toLowerCase() === keyword.toLowerCase())) {
      this.keywords = [...current, keyword].join(', ');
    }
  }

  save() {
    if (!this.profile) return;
    this.api.saveProfile({ ...this.profile, skills: this.keywords }).subscribe(profile => {
      this.profile = profile;
      this.keywords = profile.skills ?? '';
      this.bar.open('Keywords saved; job matches recalculated', undefined, { duration: 3000 });
      this.api.profileKeywords().subscribe(summary => this.summary.set(summary));
    });
  }
}
