# My Homepage Backend

## Local Development

The local profile uses Spring Boot Docker Compose support to run PostgreSQL for development.

Run `BackendApplication` from IntelliJ with the `local` profile. If no profile is provided, `local` is used by default.

Spring Boot reads `docker-compose.yaml` and starts the PostgreSQL container automatically when the application starts.

API documentation is available while the application is running:

```text
Swagger UI: http://localhost:8080/swagger-ui.html
OpenAPI JSON: http://localhost:8080/api-docs
```

## Owner Login

Owner-only APIs live under `/api/portfolio/**` and require the single owner's session (401 otherwise). Everything else stays public.

The frontend login page is the unlinked route `/owner`. The local profile logs in with `owner` / `local-owner-password`.

Production reads two environment variables, set as GitHub Secrets (`OWNER_USERNAME`, `OWNER_PASSWORD_HASH`). Store only a bcrypt hash, never the password:

```bash
docker run --rm httpd:2.4-alpine htpasswd -bnBC 12 "" 'your-long-random-password' | tr -d ':\n'
```

Paste the printed `$2y$12$...` value as `OWNER_PASSWORD_HASH`; a `{bcrypt}` prefix is optional. If either secret is missing, owner login is disabled and the public site keeps running. Five failed logins lock login for 15 minutes.

## Alex (bedside phone)

`GET /api/alex/market` returns KOSPI, NASDAQ Composite, USD/KRW and NVDA as read from KIS. A price that cannot be read keeps its last real value and time; before the first successful read it is null. `/api/alex/**` accepts only the phone's device token (`Authorization: Bearer ...`), and that token opens nothing else.

`GET /api/alex/briefing` returns the morning briefing: greeting, weather, US and Korean markets, own stocks with daily candles, up to three news items, closing. It is made at 06:15 KST, after New York has closed, and stored in `alex_briefings`. Gemini writes the paragraphs, but the server compares every percentage with the KIS price of the name it is said about, including up or down. A paragraph that does not match is replaced by the server's own plain sentence.

The weather and fine dust come from [Open-Meteo](https://open-meteo.com) (CC BY 4.0, free for non-commercial use, no key) and are read when the briefing is asked for, not at 06:15. The place is `alex.weather-place` in `application.yaml`, written as `name,latitude,longitude`. Without it Alex leaves the weather out. The dust grade is a forecast by a model, not a measurement.

`POST /api/alex/ask` answers `{"question": "...", "previous": [{"question": "...", "answer": "..."}]}` from live prices and news, at most 50 times a day. Questions only go to the paid Gemini key. Alex has its own budget of $2.00 a month, apart from the portfolio's. Quantities, average prices and amounts are never sent to the AI or to the phone.

`POST /api/alex/speech` turns `{"text": "..."}` into MP3 with Google Cloud Text-to-Speech (Chirp 3 HD). It stops at 900,000 characters a month, before the free million is used up. Without the GitHub Secret `ALEX_TTS_API_KEY` it answers 204 and the phone uses its own voice. Restrict that key to the Cloud Text-to-Speech API.

Create a token and its hash in PowerShell:

```powershell
$b = New-Object byte[] 20; [Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($b); $t = -join ($b | % { $_.ToString('x2') }); $h = -join ([Security.Cryptography.SHA256]::Create().ComputeHash([Text.Encoding]::ASCII.GetBytes($t)) | % { $_.ToString('x2') }); "token: $t"; "hash:  $h"
```

Type the token into the app and store only the hash as the GitHub Secret `ALEX_DEVICE_TOKEN_HASH`. Without the secret every request is refused. If the phone is lost, replace the secret and redeploy.

Local monitoring tools are also started by Docker Compose:

```text
Prometheus: http://localhost:9090
Grafana: http://localhost:3001
Grafana login: admin / admin
Spring metrics: http://localhost:8080/actuator/prometheus
```

Prometheus scrapes the local Spring application through `host.docker.internal:8080`, and Grafana is preconfigured with Prometheus as its default datasource.

To add real servers to the same Prometheus setup, copy the example target file and replace hosts:

```bash
cp monitoring/prometheus/real-servers.example monitoring/prometheus/targets/real-servers.yml
```

Each real server should expose a metrics endpoint such as `node_exporter` on port `9100`. Keep Prometheus and Grafana private; expose only the Spring API and frontend publicly.

The Spring backend also stores public monitoring snapshots for the homepage. It collects enabled LAN servers every 10 minutes and keeps only the latest 30 days of snapshots.

```text
Configured LAN targets:
raspi-observe  192.168.1.104:9100
raspi-redis    192.168.1.103:9100
lab-mini       192.168.1.102:9100
lab-main       192.168.1.105:9100
raspi-db       192.168.1.106:9100
```

Collection settings:

```text
MONITORING_COLLECTION_ENABLED=true
MONITORING_COLLECTION_FIXED_DELAY=10m
MONITORING_COLLECTION_INITIAL_DELAY=30s
MONITORING_COLLECTION_REQUEST_TIMEOUT=3s
MONITORING_RETENTION_PERIOD=30d
```

Default local database values:

```text
DB_URL=jdbc:postgresql://localhost:5432/my_homepage
DB_USERNAME=my_homepage
DB_PASSWORD=my_homepage
```

If your local values are different, add only the changed keys to IntelliJ:

```text
Edit Configurations > BackendApplication > Environment variables
```

Common local variables:

```text
SPRING_PROFILES_ACTIVE=local
DB_URL=jdbc:postgresql://localhost:5432/my_homepage
DB_USERNAME=my_homepage
DB_PASSWORD=my_homepage
JPA_DDL_AUTO=validate
JPA_SHOW_SQL=true
```

## Database Migration

This project uses Flyway instead of Hibernate DDL generation.

Migration files live in:

```text
src/main/resources/db/migration
```

Rules:

```text
V*_create_* files create tables and constraints.
V*_seed_* files insert initial read-only content.
spring.jpa.hibernate.ddl-auto stays validate.
```

When the local Docker database already has tables created by an older `ddl-auto` run, reset the local volume before first Flyway use:

```bash
docker compose down -v
```

## Dev Deployment

The `dev` profile does not use Spring Docker Compose.

In CI/CD or the deployment runtime, inject values as environment variables or secrets:

```text
SPRING_PROFILES_ACTIVE=dev
DB_URL=jdbc:postgresql://dev-db-host:5432/my_homepage
DB_USERNAME=secret-value
DB_PASSWORD=secret-value
JPA_DDL_AUTO=validate
JPA_SHOW_SQL=false
```

Do not commit real secrets to Git.

## Production Docker Deployment

CI/CD deploys only the Spring backend container. PostgreSQL should already be
running on the same server as a separate container.

Create one shared Docker network on the server and attach PostgreSQL, Nginx,
and the Spring backend to it:

```bash
docker network create my-homepage-net
```

The production compose file is:

```text
compose.prod.yml
```

The deploy workflow writes `/path/to/deploy/.env.production` on the server
from GitHub Actions secrets:

```text
DB_URL=jdbc:postgresql://postgres:5432/my_homepage
DB_USERNAME=secret-value
DB_PASSWORD=secret-value
```

Use the PostgreSQL container name in `DB_URL`. For example, if your DB
container is named `my-homepage-postgres`, use:

```text
DB_URL=jdbc:postgresql://my-homepage-postgres:5432/my_homepage
```

Nginx can proxy to the backend through the same Docker network:

```nginx
location /api/ {
    proxy_pass http://my-homepage-backend:8080;
    proxy_set_header Host $host;
    proxy_set_header X-Real-IP $remote_addr;
    proxy_set_header X-Forwarded-For $proxy_add_x_forwarded_for;
    proxy_set_header X-Forwarded-Proto $scheme;
}
```

GitHub repository secrets required for automatic deployment:

```text
DOCKERHUB_USERNAME
DOCKERHUB_TOKEN
TS_OAUTH_CLIENT_ID
TS_OAUTH_SECRET
DEPLOY_HOST
DEPLOY_USER
DEPLOY_SSH_PRIVATE_KEY
DEPLOY_PATH
DB_URL
DB_USERNAME
DB_PASSWORD
MONITORING_COLLECTION_ENABLED
```

The deploy workflow connects through Tailscale, copies `compose.prod.yml` to
`DEPLOY_PATH`, writes `.env.production` from GitHub Actions secrets, pulls the
new Docker Hub image, and restarts only the Spring backend container.
