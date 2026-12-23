-- App-configurable TTS settings for the Alex bedside app (singleton row id = 1).
-- API key stays in server env (ALEX_TTS_API_KEY); the app toggles enabled/provider/voice/style/speed.

create table alex_voice_settings (
    id smallint primary key,
    enabled boolean not null default true,
    provider varchar(20) not null default 'GEMINI_TTS',
    voice_name varchar(60) not null default 'Kore',
    style_prompt varchar(200),
    speaking_rate numeric(4, 2) not null default 1.00,
    updated_at timestamp with time zone not null
);
