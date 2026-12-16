-- Persistent OAuth access tokens for external market-data providers (e.g. KIS).
-- Keeps tokens across backend container restarts so frequent deploys do not trip KIS's 1-token/min limit.
-- key_fingerprint stores SHA-256(baseUrl + ":" + appKey), never the raw key or secret.

create table portfolio_provider_tokens (
    provider varchar(20) not null,
    key_fingerprint varchar(64) not null,
    access_token text not null,
    expires_at timestamp with time zone not null,
    updated_at timestamp with time zone not null,
    constraint pk_portfolio_provider_tokens primary key (provider)
);
