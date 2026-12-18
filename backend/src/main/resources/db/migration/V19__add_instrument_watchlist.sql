-- Optional watchlist flag and investment memo on portfolio_instruments so non-held US/KR securities
-- can also be auto-priced, backfilled, alerted on Discord, and analyzed in briefings & coach chats.
alter table portfolio_instruments
    add column watched boolean not null default false;

alter table portfolio_instruments
    add column watch_memo varchar(200);
