-- Optional ISA benefit tier (GENERAL: 2M KRW tax-free, LOW_INCOME: 4M KRW tax-free).
alter table portfolio_accounts
    add column isa_benefit_type varchar(20);
