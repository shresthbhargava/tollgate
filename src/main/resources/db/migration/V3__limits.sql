-- Null means "use the default from config".
alter table api_keys add column rate_limit_per_minute integer;

create table team_budgets (
    team                  text        primary key,
    monthly_budget_micros bigint      not null check (monthly_budget_micros >= 0),
    updated_at            timestamptz not null default now()
);
