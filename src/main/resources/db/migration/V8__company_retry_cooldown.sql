alter table company
  add column if not exists next_retry_at timestamp with time zone,
  add column if not exists last_http_status int;

create index if not exists idx_company_next_retry on company(next_retry_at);
