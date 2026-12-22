-- What Alex says in the morning, one row per day (KST). Prices, news and sentences only, no holdings or amounts.
create table alex_briefings (
    briefing_date date not null,
    created_at timestamp with time zone not null,
    complete boolean not null,
    content_json text not null,
    constraint pk_alex_briefings primary key (briefing_date)
);

-- How much of a limit is used up, such as questions of a day or spoken characters of a month.
create table alex_counters (
    name varchar(40) not null,
    used integer not null,
    constraint pk_alex_counters primary key (name)
);
