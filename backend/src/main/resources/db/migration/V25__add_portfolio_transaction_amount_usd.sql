-- Dollars that moved in the account; null means the entry moved won. amount stays the KRW equivalent.
alter table portfolio_transactions add column amount_usd numeric(19, 2);
alter table portfolio_transactions add constraint ck_portfolio_transactions_amount_usd check (amount_usd is null or amount_usd >= 0);
