# 투자 포트폴리오(Owner 전용 자산 대시보드) 설계

> 상태: **운영 코드 기준 (main, 마이그레이션 V21까지)** · 갱신일 2026-12-25
> 대상 저장소: `my-homepage-web` (backend: Spring Boot 4.0.6 / Java 17, frontend: React 19 + Vite + TS + Tailwind)

---

## 0. 확정 정책 요약

| 영역 | 결정 |
|---|---|
| 인증 | 소유자 1명, 환경변수 계정(bcrypt 해시), **서버 세션 쿠키**, 히든 로그인 `/owner`, 2FA는 v2 |
| 데이터 원본 | **거래 원장(Transaction Ledger)**. 보유 수량·평단·잔액은 거래를 다시 합산해 계산 |
| 데이터 구조 | 원장(계좌·종목·거래·수동 평가), 시세·환율·스냅샷, 공급자 토큰, AI 리포트·코치, 알림 (3.9 참고) |
| 시작 방식 | **기초잔고(OPENING)**로 현금과 보유 수량을 등록. 매입 평단을 모르면 최근 시세와 환율을 추적 시작 기준으로 사용 |
| 주력 자산 | **국내 ETF**(주력), 국내 주식, 해외 주식(가끔). 가상자산은 v2 |
| 시세 | **KIS Open API**로 국내·미국 보유 종목을 정규장 중 5분마다 수집. 관심종목 포함, 휴장일 제외 |
| 환율 | **KIS 원·달러 시세** (10분마다), 실패하면 한국수출입은행 환율 API |
| API 키 | 모든 외부 연동은 선택 사항이며 키는 환경변수로만 주입. 키가 없으면 해당 기능만 건너뛰고 시세는 수동 입력으로 운영 |
| 자산 추적 | 추정 순자산, 오늘·이번 달 증감, 투자 계좌 순입금과 입출금 제외 증감. XIRR·TWR은 상세 보기 |
| 거래 입력 | 증권사 앱 잔고 캡처를 읽어 원장과 다른 부분만 기록(6.1 아래 설명), 첫 등록·일괄 입력용 CSV, 단건 입력 |
| 스냅샷 | **평일 18:00 KST** 자동 저장 + 수동 저장 버튼 |
| 금액 | 전부 `BigDecimal` / `numeric`, 기준 통화 KRW, 계산은 서버에서만 |
| 화면 | 기존 다크 테마, 손익 색 **한국식(상승 빨강·하락 파랑)**, 금액 숨김 토글, Recharts |
| 세금 | 평가손익·수익률은 **세전** 표시. 배당·이자의 원천징수와 ISA 비과세 한도는 별도로 추적 |
| AI·알림 | Gemini 브리핑·주간 리포트·캡처 읽기, GPT 투자 코치, AI별 월 예산, Discord 알림. 계좌명·기관명·계좌번호는 AI에 보내지 않음. 예외: 소유자가 올린 잔고 캡처는 사진 그대로 전송 (10장) |

---

## 1. 기존 코드베이스 분석 (구현 전 기록)

> 포트폴리오를 만들기 전(2026-11-06)에 조사한 내용입니다. 인증, 차트, 로컬 proxy, `apiClient` 헤더 항목은 이후 구현에서 바뀌었습니다.

### 1.1 프론트엔드

| 항목 | 현재 상태 | 근거 |
|---|---|---|
| 라우터 | `BrowserRouter` + `App.tsx`의 `<Routes>` 단일 목록 (react-router-dom 7) | `frontend/src/main.tsx`, `frontend/src/App.tsx` |
| 네비게이션 | `config/navigation.ts`의 정적 배열 → `Header.tsx`가 `enabled` 필터 + `order` 정렬 | `frontend/src/components/layout/Header.tsx:11` |
| 레이아웃 | `Header` / `main` / `Footer` 고정 셸, 다크 테마 `bg-surface-950`, emerald/cyan 포인트 | `tailwind.config.js`, `Card.tsx` |
| 재사용 컴포넌트 | `Card`, `MetricCard`(label/value/detail), `Badge`, `StatusBadge`, `SectionTitle`, `Container` | `components/common/*` |
| API 클라이언트 | `fetchJson()` 한 개, base `/api` | `services/apiClient.ts` |
| 데이터 훅 | `useApiFallback`: **API 실패 시 정적 fallback 데이터를 보여줌** | `hooks/useApiFallback.ts` |
| 차트 라이브러리 | **없음** | `package.json` |
| 배포/프록시 | Vercel이 `/api/*` → `https://api.zerojae.cloud/api/*` 로 rewrite, 로컬은 Vite proxy가 같은 곳으로 | `vercel.json`, `vite.config.ts` |

> 브라우저 입장에서 API는 **항상 같은 Origin**(`/api`)입니다. 쿠키 기반 인증이 CORS나 서드파티 쿠키 문제 없이 그대로 동작합니다.

### 1.2 백엔드

| 항목 | 현재 상태 |
|---|---|
| 인증/인가 | **없음.** `spring-boot-starter-security` 미포함 |
| 공개 API | `/api/pages/**`, `/api/monitoring/**`, `/api/llm/{status,wake,chat}` 전부 무인증 |
| 기타 공개 엔드포인트 | Swagger(`/swagger-ui.html`, `/api-docs`), Actuator(`health,info,metrics,prometheus`) |
| 구조 컨벤션 | `domain/{name}/{controller,dto,entity,repository,service}`, Service 인터페이스 + `Impl`, DTO는 `record`, 엔티티는 Lombok `@Builder` + protected 생성자 |
| DB | PostgreSQL + Flyway (`V1`~`V10`), `ddl-auto: validate` |
| 외부 수집 패턴 | **`MonitoringCollectScheduler` + `NodeExporterClient`**: 스케줄러가 외부 HTTP를 주기 호출해 DB에 저장. **시세 수집이 이 패턴을 그대로 따름** |
| 배포 | GitHub Actions → Docker Hub → SSH로 `.env.production` 생성 후 `compose up` |

### 1.3 설계에 영향을 주는 발견 사항

1. **Spring Security를 추가하면 기본값이 "전부 잠금"**입니다. 기존 공개 API가 깨지지 않도록 `permitAll` 범위를 명시해야 합니다.
2. `useApiFallback`을 포트폴리오에 쓰면 **API 실패 시 가짜 자산 데이터가 표시**됩니다. 포트폴리오는 fallback 없이 에러나 로그인 상태만 표시합니다.
3. `fetchJson`은 `...init`을 `headers` 뒤에 펼쳐서, `init.headers`를 넘기면 `Accept`가 사라집니다. CSRF 헤더를 추가할 때 순서를 고쳐야 합니다.
4. 로컬 Vite proxy가 **운영 백엔드**를 가리킵니다. 로컬 개발은 로컬 백엔드로 전환합니다.
5. (범위 밖, 참고) `/api/llm/wake`도 누구나 호출할 수 있습니다. 인증이 생기면 Owner 전용으로 옮길 수 있습니다.

---

## 2. 1인 Owner 전용 인증·보안

### 2.1 방식: Spring Security + 환경변수 계정 1개 + 서버 세션(HttpOnly 쿠키)

| 선택지 | 판단 |
|---|---|
| **세션 쿠키 (채택)** | 같은 Origin 구조라 그대로 동작. JS가 토큰에 접근할 수 없어 XSS로 탈취되지 않음. 로그아웃은 세션 무효화로 즉시 끝남 |
| JWT | 사용자 1명, 서버 1대라 stateless의 이점이 없고, 저장·갱신·폐기 로직만 늘어남 → 미채택 |
| 회원 테이블 | 불필요. `InMemoryUserDetailsManager`에 환경변수로 1명 등록 |

```
OWNER_USERNAME=...
OWNER_PASSWORD_HASH={bcrypt}$2a$12$...   # 평문 비밀번호는 어디에도 저장하지 않음
```

### 2.2 인증 흐름

```
POST /api/auth/login {username,password}
  ├ 실패: 401 (+ 실패 카운트)          ※ 아이디/비밀번호 중 무엇이 틀렸는지 구분하지 않음
  └ 성공: 세션 ID 재발급(세션 고정 공격 방지) → 204 + Set-Cookie: JSESSIONID
GET  /api/auth/me      → {"owner": true|false}  (항상 200)
POST /api/auth/logout  → 세션 invalidate, 204
```

```yaml
server:
  servlet:
    session:
      timeout: 2h
      cookie: { http-only: true, secure: true, same-site: strict }   # Domain 미지정 → host-only
```

- 세션 저장소는 메모리입니다. 컨테이너가 재시작되거나 2시간 동안 쓰지 않으면 세션이 끝납니다.
- **로그인 유지(선택):** 로그인 화면에서 체크한 기기만 30일 유지합니다. Spring Security의 `TokenBasedRememberMeServices`가 비밀번호 해시로 서명한 `remember-me` 쿠키(HttpOnly, Secure, SameSite=Strict)로 세션을 다시 만듭니다. DB에는 저장하지 않습니다.
  - 로그아웃은 그 기기의 쿠키만 지웁니다. 기기를 잃어버리면 `OWNER_PASSWORD_HASH`를 새 비밀번호의 해시로 바꾸고 재배포합니다. 그러면 유지 중인 모든 기기가 로그아웃됩니다.
- **CSRF:** `CookieCsrfTokenRepository`(`XSRF-TOKEN` 쿠키 / `X-XSRF-TOKEN` 헤더)를 `/api/auth/**`와 `/api/portfolio/**`의 변경 요청에만 적용합니다. 기존 공개 POST는 토큰 없이 동작합니다.
- **무차별 대입:** 계정 단위로 5회 실패 시 15분 잠금(429). Vercel 경유 구조라 IP 판정을 신뢰할 수 없어 전역 카운터로 합니다.
  - `// ponytail:` 공격자가 고의로 15분 잠글 수는 있음(데이터 유출은 없음). 문제가 되면 2FA 도입 후 완화.

### 2.3 접근 제어

**백엔드 SecurityFilterChain**

```
/api/portfolio/**               → hasRole("OWNER")
그 외 전부                      → permitAll   (/api/auth/** 포함, 기존 공개 동작 유지)
```

- `formLogin`과 `httpBasic`은 끕니다. 미인증은 **401 JSON**(`HttpStatusEntryPoint`), 권한 부족은 403입니다.
- `springdoc.paths-to-exclude: /api/portfolio/**, /api/auth/**`로 운영 Swagger에서 숨깁니다.
- 포트폴리오 응답에는 `Cache-Control: no-store`가 붙습니다 (Security 기본값).

**프론트엔드**

| 장치 | 내용 |
|---|---|
| `useOwner()` | 앱 시작 시 `/api/auth/me` 1회 호출, Context로 공유 |
| 메뉴 숨김 | `NavigationItem.ownerOnly`를 추가하고, Header 필터에 `!ownerOnly \|\| owner` 조건을 더함 |
| Route Guard | `<RequireOwner>`: 비로그인이면 **`/`로 리다이렉트**. 홈 화면 실행(`?launch=home`)과 브리핑 링크(`?briefing={id}`)만 `/owner`로 보내고 로그인 후 복귀 |
| 코드 분리 | 포트폴리오 페이지와 Recharts를 `React.lazy`로 분리. 일반 방문자는 대시보드 번들을 받지 않음 |
| 세션 만료 | 포트폴리오 API가 401을 받으면 owner를 false로 바꾸고 `/owner`로 이동 |
| 히든 로그인 | `/owner`는 어디에도 링크하지 않고 `noindex`. **숨김은 UX일 뿐, 보안은 백엔드가 담당** |
| 단축키 | 모든 페이지에서 `Ctrl+Alt+O`: `/owner`, 로그인 상태면 `/portfolio`. 입력 중에는 무시 |

---

## 3. 데이터 모델

### 3.1 설계 원칙

- **거래 원장이 유일한 원본**입니다. 보유 수량, 평균단가, 현금 잔액, 대출 잔액은 거래를 시간순으로 다시 합산해서 구합니다.
- 시세, 환율, 스냅샷은 **원장 위에 얹는 계산 재료와 결과**입니다. 한 번 찍힌 과거 스냅샷은 다시 계산하지 않습니다 (3.8).
- 실제 자산 데이터는 저장소에 커밋하지 않습니다. 시드 데이터는 가상 값만 씁니다. 계좌번호는 끝 4자리만 저장합니다.

> **구현 반영 (2단계, `V11__create_portfolio_ledger_tables.sql`)**
> - 다른 도메인과 섞이지 않도록 실제 테이블명에 `portfolio_` 접두어를 붙였습니다: `portfolio_accounts`, `portfolio_instruments`, `portfolio_transactions`, `portfolio_manual_valuations`.
> - 대출 계좌에는 `LOAN_DRAW` / `LOAN_REPAY`만 허용합니다. 시작 잔액도 `LOAN_DRAW`로 기록하므로 `OPENING`은 대출 계좌에 쓰지 않습니다.
> - 종목의 거래 통화는 시장에서 자동으로 정합니다 (KRX → KRW, 미국 거래소 → USD).
> - 수동 평가는 v1에서 보험 계좌에만 허용합니다.
> - 이체는 전용 API로 출금·입금 쌍을 한 번에 만들고, 한쪽을 지우면 양쪽이 함께 지워집니다. 이체는 수정할 수 없고 삭제 후 재등록합니다.
> - 모든 거래 변경 후 해당 계좌의 원장을 다시 재생해서, 초과 매도나 초과 상환이 생기면 400으로 거부하고 롤백합니다.
> - 원장을 쓰거나 스냅샷을 찍는 작업은 계좌 행을 같은 순서로 잠가(`lockAllForLedgerWrite`) 순서대로 처리합니다.

### 3.2 엔티티 관계

```
accounts 1 ──< transactions >── 0..1 instruments 1 ──< prices
    │                                                    fx_rates (통화별)
    └──< manual_valuations (보험 해약환급금 등)
portfolio_snapshots (일별, 전체 포트폴리오 단위)
```

### 3.3 계좌 (`accounts`)

| 컬럼 | 타입 | 비고 |
|---|---|---|
| id | bigint identity | |
| name | varchar(100) not null | "ISA 중개형", "급여통장" |
| institution | varchar(100) not null | 증권사·은행·보험사 |
| account_type | varchar(30) not null | 아래 enum |
| account_number_last4 | varchar(4) | 끝 4자리만 |
| interest_rate | numeric(7,4) | 연 %. 예적금·대출 |
| monthly_payment | numeric(19,2) | 적금 월납입액, 대출 월상환액 |
| repayment_type | varchar(30) | 대출: EQUAL_PAYMENT(원리금균등) / EQUAL_PRINCIPAL(원금균등) / BULLET(만기일시) |
| isa_benefit_type | varchar(20) | ISA 비과세 유형: GENERAL(200만 원) / LOW_INCOME(400만 원). `V18` |
| opened_at / maturity_date / closed_at | date | |
| display_order, memo, created_at, updated_at | | |

**계좌 유형과 자산군 매핑**

| AccountType | 자산군 (대시보드 그룹) | 수익률(XIRR/TWR) 범위 |
|---|---|---|
| `BROKERAGE` (일반 위탁), `ISA` | 종목은 **투자**, 예수금은 **현금성** | ✅ 포함 |
| `PENSION_SAVINGS`, `IRP` | 계좌 전체를 **연금·보장** (인출 제한이 있어 계좌 단위로 묶음) | ✅ 포함 |
| `BANK`(입출금), `CMA`, `TIME_DEPOSIT`(예금), `INSTALLMENT_SAVINGS`(적금) | **현금성** | ❌ |
| `INSURANCE` | **연금·보장** (해약환급금 기준) | ❌ |
| `LOAN` | **부채** | ❌ |
| `CRYPTO_EXCHANGE` | 투자 | v2 |

### 3.4 종목 마스터 (`instruments`)

ETF 중심 포트폴리오라 **"어디에 상장됐는가"와 "실제로 무엇에 투자하는가"를 분리**합니다.

| 컬럼 | 타입 | 예시: TIGER 미국S&P500 |
|---|---|---|
| id | bigint identity | |
| symbol | varchar(20) not null | `360750` (KRX 6자리) / `AAPL` |
| name | varchar(100) not null | TIGER 미국S&P500 |
| market | varchar(10) not null | `KRX` / `NASDAQ` / `NYSE` / `AMEX` |
| trading_currency | varchar(3) not null | `KRW` |
| instrument_type | varchar(10) not null | `ETF` / `STOCK` |
| underlying_asset_class | varchar(20) not null | `EQUITY` / `BOND` / `COMMODITY` / `REIT` / `CASH_LIKE` / `MIXED` |
| exposure_region | varchar(10) not null | `US` (KR / US / GLOBAL / DM / EM / CN / JP / OTHER) |
| fx_hedged | boolean not null | `false` (종목명에 `(H)`가 있으면 true) |
| tax_type | varchar(30) not null | `OTHER_ETF` (DOMESTIC_EQUITY_ETF / OTHER_ETF / DOMESTIC_STOCK / FOREIGN_STOCK) |
| price_source | varchar(10) not null default `KIS` | `KIS` / `MANUAL` |
| active | boolean not null | |
| watched | boolean not null default false | 관심종목. 보유하지 않아도 시세 수집·알림·브리핑 대상. `V19` |
| watch_memo | varchar(200) | 관심 이유 메모 |

unique `(market, symbol)`

**통화 노출 규칙:** 해외 직접 보유분은 `trading_currency`를 따릅니다. 국내 상장 해외 ETF 중 환노출형은 기초자산 통화(US → USD)로, 환헤지형은 KRW로 집계합니다.

### 3.5 거래 원장 (`transactions`)

| 컬럼 | 타입 | 비고 |
|---|---|---|
| id | bigint identity | |
| account_id | bigint not null FK | |
| type | varchar(20) not null | 아래 표 |
| trade_date | date not null | KST 기준, 미래 날짜 불가 |
| instrument_id | bigint FK | BUY/SELL/DIVIDEND/OPENING(종목)일 때 |
| quantity | numeric(28,8) | |
| price | numeric(19,4) | **거래 통화 기준** 체결가 |
| fx_rate | numeric(19,6) not null default 1 | 거래 통화 → KRW 체결 환율 |
| amount | numeric(19,2) not null | **실제 정산금액(KRW, 항상 양수)**. 부호는 type이 결정. 기본값은 자동 계산하고, 증권사 정산금액과 다르면 수정 가능 |
| fee | numeric(19,2) not null default 0 | |
| tax | numeric(19,2) not null default 0 | 거래세, 원천징수세 |
| transfer_group_id | uuid | 내 계좌 간 이체 쌍을 연결 |
| memo, created_at, updated_at | | |

**거래 유형**

| type | 현금 | 보유 수량 | 외부 현금흐름 (XIRR) | 설명 |
|---|---|---|---|---|
| `OPENING` | +amount 또는 종목 수량·평단 설정 | 설정 | ✅ 기준일 유입 | 기초잔고 |
| `DEPOSIT` / `WITHDRAW` | + / − | | ✅ | 외부 입출금 (급여 등) |
| `TRANSFER_IN` / `TRANSFER_OUT` | + / − | | 수익률 범위 경계를 넘을 때만 ✅ | 내 계좌 간 이동. 쌍으로 기록 |
| `BUY` | −(qty×price×fx + fee) | +qty | | |
| `SELL` | +(qty×price×fx − fee − tax) | −qty | | 보유 수량 초과 매도 불가 |
| `DIVIDEND` | +amount (세후 입금액) | | | ETF 분배금, 배당. `tax` = 원천징수 |
| `INTEREST` | +amount | | | 예적금·CMA 이자 |
| `FEE` / `TAX` | − | | | 별도 청구분 |
| `LOAN_DRAW` / `LOAN_REPAY` | 부채 +/− | | | 대출 실행 / 원금 상환 |

- DB check 제약: BUY/SELL은 `instrument_id`, `quantity > 0`, `price > 0` 필수. `amount >= 0`.
- 현금은 계좌마다 **원화와 달러를 따로** 계산합니다. 달러로 움직인 거래는 `amount_usd`에 달러를, `amount`·`fee`·`tax`에 `fx_rate`로 바꾼 원화를 함께 저장합니다. `amount_usd`가 없으면 원화 거래이며, 이전 기록은 그대로 원화 거래입니다.
- 달러 현금은 기준일의 최근 저장 환율로 평가하고, 환율 때문에 변한 금액은 `cashFxGain`(투자로 번 돈에 포함)으로 보여 줍니다.
- 환전은 같은 계좌의 TRANSFER_OUT / TRANSFER_IN 쌍입니다. 원화 금액이 같아서 손익과 입출금에 영향을 주지 않습니다.
- `// ponytail:` 원화로 주문한 해외주식은 환전과 달러 매수로 나누지 않고 원화 거래 1건으로 저장합니다.

### 3.6 수동 평가 (`manual_valuations`)

거래로 계산할 수 없는 가치를 입력합니다 (보험 해약환급금 등). 현금흐름이 아니므로 원장과 분리합니다.

| account_id | valuation_date | amount | memo |
|---|---|---|---|

unique `(account_id, valuation_date)`. 평가 시점에는 해당 일자 이전의 최신 값을 씁니다.

### 3.7 시세·환율 이력

**`prices`**: unique `(instrument_id, price_date)`

| 컬럼 | 비고 |
|---|---|
| close_price numeric(19,4) | 장중에는 같은 날짜 행을 계속 갱신, 장 마감 후 종가로 확정 |
| source varchar(10) | `KIS` / `MANUAL` |
| is_final boolean | 종가 확정 여부 |
| captured_at timestamp | |

**`fx_rates`**: unique `(currency, rate_date)`. 컬럼은 `rate_to_krw numeric(19,6)`(외화 1단위당 원화), `source`(`KIS`/`KEXIM`/`MANUAL`), `captured_at`.

- 수출입은행은 JPY를 100엔 단위로 주므로 **저장 전에 1단위로 정규화**합니다.
- 날짜당 한 행만 저장하며, **자동 수집은 수동 값을 덮어쓰지 않습니다** (소유자의 정정으로 간주).
- 평가 기준 시세는 "평가일 이전의 가장 최근 값"입니다. 7일 이상 지난 값이면 화면에 "시세 오래됨" 배지를 붙입니다.

### 3.8 일별 스냅샷 (`portfolio_snapshots`)

| 컬럼 | 비고 |
|---|---|
| snapshot_date date **unique** | |
| cash_equivalent, investment, pension_insurance | 자산군별 평가액 |
| total_assets, total_liabilities, net_worth | |
| scope_value | 수익률 범위(투자 계좌) 평가액 |
| scope_net_flow | 직전 스냅샷 이후 수익률 범위의 순 외부 현금흐름 |
| scope_cumulative_flow | 스냅샷 시점까지의 누적 투자금. `V13` |
| price_as_of date | 사용된 시세 중 가장 오래된 날짜 |
| computed_at timestamp | |

- **스케줄:** 평일 18:00 KST (시간외 거래 종료 후. 공식 종가는 15:30에 확정)에 국내 당일 종가와 미국 전일 종가로 계산합니다.
- **휴장일 처리:** 직전 스냅샷 이후 시세·환율·거래·평가 중 아무것도 바뀌지 않았으면 저장하지 않습니다. 시세 수집 쪽은 휴장일 달력을 씁니다 (5.2).
- **수동 저장:** "지금 스냅샷 저장" 버튼. 같은 날짜면 덮어씁니다.
- **고정 (변경된 정책):** 한 번 찍힌 스냅샷은 다시 계산하지 않습니다 (오늘 스냅샷만 다시 찍기 가능).
  - **수정 가능 범위:** 마지막 스냅샷 이후에 입력한 거래·보험 평가만 수정·삭제할 수 있습니다. 그 전 입력은 잠기고, 정정은 반대 거래로 합니다. 스냅샷이 하나도 없는 초기 입력 기간에는 전부 수정할 수 있습니다.
  - **과거 날짜 입력:** 새로 입력하는 것은 언제나 가능하며, 이미 찍힌 스냅샷에는 반영되지 않고 다음 스냅샷부터 반영됩니다.
  - **TWR 보정 (`V13`):** 스냅샷마다 그때까지의 누적 투자금(`scope_cumulative_flow`)을 저장하고, 구간 순입금 = 이번 누적 − 직전 누적으로 계산합니다. 나중에 과거 날짜로 넣은 입금이 수익으로 잡히지 않습니다.
  - 시세·환율 수동 정정은 언제든 가능하며, 이미 찍힌 스냅샷은 바꾸지 않습니다.

### 3.9 추가 테이블 (V14~V24)

| 마이그레이션 | 테이블·컬럼 | 용도 |
|---|---|---|
| V14 | `portfolio_provider_tokens` | KIS 접근 토큰 보관. 재배포해도 토큰을 다시 발급하지 않음. 앱키는 저장하지 않고 SHA-256 지문만 비교 |
| V15 | `portfolio_ai_reports` | 브리핑·리포트. 상태 `GENERATING` → `READY` / `FAILED`, 본문과 입력 스냅샷은 JSON |
| V16 | `portfolio_alert_rules`, `portfolio_notification_logs` | 알림 규칙과 발송 기록 |
| V17 | `portfolio_investor_profile`, `portfolio_advisor_threads`, `portfolio_advisor_messages` | 투자 성향(1행)과 코치 대화 |
| V18 | `portfolio_accounts.isa_benefit_type` | ISA 비과세 유형 |
| V19 | `portfolio_instruments.watched`, `watch_memo` | 관심종목 |
| V20 | `portfolio_alert_rule_triggers` | 전체 종목 규칙의 종목별 재알림 대기 시간 |
| V21 | `portfolio_ai_usage` | AI 호출별 모델, 토큰 수, 추정 비용. 질문과 답변 내용은 저장하지 않음 |
| V24 | `portfolio_stock_events` | 종목별 일정(실적·배당·주총·회사 행사·직접 등록). 확인할 내용은 `checklist`에 한 줄에 하나씩, 끝난 줄은 앞에 `[x] ` |
| V24 | `portfolio_stock_filings` | SEC 공시와 쉬운 말 요약, 알림 상태. 종목과 접수번호로 중복을 막음 |
| V24 | `portfolio_stock_profiles` | 종목별 SEC 번호, 분야, 알림 설정, 출처별 마지막 성공 시각과 실패 이유 |

---

## 4. 계산 로직

모든 계산은 서버의 순수 계산 클래스에서 합니다.
- `HoldingsCalculator`: 원장 재생, 종목 평가
- `PortfolioValuator`: 특정 날짜의 전체 자산 평가, 투자 계좌 외부 현금흐름
- `ReturnCalculator`: XIRR, TWR
- `PortfolioAttributionCalculator`: 기간별 손익 원인
- `PortfolioCashflowCalculator`: 배당·이자, ISA 한도
- `CandleMetricsCalculator`: 종목 일봉 지표

프론트는 받은 값을 표시만 합니다.

### 4.1 보유 종목 (원장 재생, 이동평균법)

거래를 `(trade_date, id)` 순서로 재생합니다. 국내 증권사 앱의 평단 표시와 같은 방식입니다.

```
BUY  : qty      += q
       cost_krw += q × price × fx + fee          (매수 수수료는 평단에 포함)
       cost_loc += q × price                     (현지통화 평단 표시용)
SELL : avg_krw   = cost_krw / qty
       realized += (q × price × fx − fee − tax) − avg_krw × q
       cost_krw −= avg_krw × q ;  cost_loc −= (cost_loc / qty) × q ;  qty −= q
```

### 4.2 평가

```
평가금액(KRW)  = qty × close(평가일) × fx(평가일)          (KRW 종목은 fx = 1)
평가손익       = 평가금액 − cost_krw
수익률(%)      = 평가손익 / cost_krw × 100                 (cost 0이면 null)

해외 종목 손익 분해 (주가 효과 + 환율 효과 = 평가손익)
  avg_loc  = cost_loc / qty,   avg_fx = cost_krw / cost_loc
  주가 효과 = qty × (close − avg_loc) × fx_now
  환율 효과 = qty × avg_loc × (fx_now − avg_fx)

계좌 현금 = Σ type별 부호 × amount
보험 등   = 최신 manual_valuation
부채 잔액 = Σ LOAN_DRAW − Σ LOAN_REPAY
```

### 4.3 포트폴리오 지표

```
총자산      = Σ 자산 평가액 (부채 제외)
총부채      = Σ 부채 잔액
순자산      = 총자산 − 총부채
자산군 비중 = 그룹 평가액 / 총자산 × 100
노출 비중   = 지역별·통화별·기초자산별 평가액 / 수익률 범위 종목 평가액 합 × 100
평가손익    = Σ (평가금액 − cost_krw)
실현손익    = Σ realized
분배금 수익 = Σ DIVIDEND.amount
오늘 증감   = 현재 순자산 − 오늘 이전 마지막 스냅샷 순자산
월 증감     = 현재 순자산 − 지난달 말까지의 마지막 스냅샷 순자산
```

### 4.4 XIRR (상세 수익률)

**범위:** 투자 계좌(`BROKERAGE`, `ISA`, `PENSION_SAVINGS`, `IRP`)

**현금흐름 (투자자 관점)**
- `OPENING`, `DEPOSIT`, 범위 밖에서 들어온 `TRANSFER_IN`: **음수** (내가 넣은 돈)
- `WITHDRAW`, 범위 밖으로 나간 `TRANSFER_OUT`: **양수**
- 평가일 현재 `scope_value`: 마지막 **양수** 흐름

```
Σ CF_i / (1 + r)^((d_i − d_0) / 365) = 0  을 만족하는 r
```

- 풀이: Newton-Raphson 방식으로 구하고, 수렴하지 않으면 이분법 `[-0.99, 10]`으로 대체합니다. 허용오차 1e-7, 최대 100회.
- 이자율 풀이에는 `double`을 써도 됩니다. 금액은 `BigDecimal`로 유지합니다.
- **투자 기간이 1년 미만이면 연환산하지 않고** 기간 수익률 `(1 + r)^(days/365) − 1`로 표시합니다. 응답에 `xirrAnnualized: false`를 넣습니다.
- 범위 안의 계좌끼리 옮긴 돈(예: 일반 → ISA)은 현금흐름에서 **제외**합니다.

### 4.5 TWR (보조 수익률)

스냅샷 사이 구간 수익률을 연결합니다.

```
r_i = (V_i − V_{i-1} − F_i) / (V_{i-1} + 0.5 × F_i)     # 구간 내 흐름은 중간 시점으로 가정 (Modified Dietz)
TWR = Π (1 + r_i) − 1
```

- `V` = `scope_value`, `F` = `scope_net_flow`입니다.
- 일별 스냅샷이면 구간이 하루라서 근사 오차가 사실상 없습니다. 키가 없어 스냅샷 간격이 벌어진 기간도 같은 식으로 근사 처리합니다.

### 4.6 예적금 부가정보 (표시용)

```
만기 D-day         = maturity_date − today
정기예금 세후 이자 ≈ 원금 × 금리 × (기간일수 / 365) × (1 − 0.154)
적금(단리) 세후 이자 ≈ 월납입액 × 금리/12 × n(n+1)/2 × (1 − 0.154)       (n = 납입 개월 수)
```

### 4.7 기간별 손익 원인

```
순자산 변화 = 순입금 + 시세 손익 + 배당·이자        (기간: 1D / 1W / 1M / 1Y)
```

- 기준일이 추적 시작일(첫 거래일)보다 앞서면 추적 시작일로 당깁니다. 기초잔고가 기간 입금이나 손익으로 잡히지 않습니다.
- 같은 종목을 여러 계좌에 보유하면 종목 기여도는 합쳐서, 계좌별 기여도는 따로 보여줍니다. 지난 기간으로 이동해 볼 수 있습니다.
- **번 돈과 움직인 돈을 한 숫자에 합치지 않습니다.** 화면의 큰 숫자와 %는 투자로 번 돈(시세 손익 + 배당·이자)만 뜻합니다. 넣고 뺀 돈, 산 금액, 판 금액은 `무엇 때문에 변했나?`에만 따로 적고, 모두 0이면 숨깁니다. Discord의 순자산 줄도 같습니다.
- **기간은 오늘 날짜가 아니라 마지막으로 장이 열린 날에서 셉니다.** 저장된 시세 날짜로 판단합니다. 새 달이나 새해의 첫 장 전에는 0% 대신 끝난 달·해를 보여 주고 첫 장 날짜를 적습니다. 1D에서 두 시장의 마지막 장 날짜가 다르면 합치지 않고, 합계에 없는 종목은 `합계에 안 들어간 종목`에 마지막 장의 변동을 적습니다. 기간 안에 장이 없던 종목은 `장 전`으로 적습니다. 쉬는 동안의 입금과 환율 변동은 새 달의 첫 장부터 그 달에 들어갑니다.
- **1D는 종목마다 어느 장의 변동인지 적습니다**(`오늘`, `어제`, `어젯밤`, `1/1 장`). 국내 장이 열려 기준일이 넘어가면 간밤의 미국 장은 오늘 번 돈에서 빠지므로, 전날 보기와 같은 계산으로 구해 `어젯밤`으로 따로 보여 주고 남은 변동은 `오늘 환율`로 적습니다. 오늘 번 돈에는 더하지 않습니다.

### 4.8 배당·이자와 ISA

- `DIVIDEND`·`INTEREST` 거래를 연·월·종목·계좌별로 집계하고 원천징수 세액을 함께 보여줍니다.
- ISA는 국내 주식과 국내주식형 ETF의 매매차익을 제외하고 배당·이자와 기타 ETF·해외 상품의 실현손익을 통산합니다. 비과세 한도(일반 200만 원, 서민형 400만 원), 초과분 9.9%, 연 납입 2,000만 원, 총 납입 1억 원, 의무 보유 3년을 기준으로 한 **추정치**입니다. 세법이 바뀌면 `PortfolioCashflowCalculator`의 상수를 고칩니다.

### 4.9 반올림

- 내부 계산은 scale 8로 합니다.
- 응답의 KRW 금액은 정수(`HALF_UP`), 비율은 소수 2자리, 현지통화 가격은 소수 4자리입니다.

---

## 5. 시세·환율 연동

### 5.1 원칙

- 키는 환경변수로만 받습니다.
- **키가 비어 있으면** 수집 스케줄러가 "미설정"을 1회 로그로 남기고 매 회차를 건너뜁니다. 그동안 시세와 환율은 수동 입력으로 운영합니다. 앱 기동은 실패하지 않습니다.
- 키를 등록하고 재배포하면 **코드 변경 없이** 자동 수집이 시작됩니다.
- 기존 `MonitoringCollectScheduler` + `NodeExporterClient` 패턴(Spring `RestClient`, timeout 설정)을 그대로 따릅니다.

| 연동 | 환경변수 | 없을 때 |
|---|---|---|
| KIS 시세 | `KIS_APP_KEY`, `KIS_APP_SECRET` | 수동 시세 입력 |
| 수출입은행 환율 | `KEXIM_API_KEY` | 수동 환율 입력 |
| Toss 종목 분석 | `TOSS_CLIENT_ID`, `TOSS_CLIENT_SECRET` | 저장된 시세 이력으로 지표 계산 |
| Gemini | `GEMINI_API_KEY` (선택: `GEMINI_FREE_API_KEY`, `GEMINI_MODEL`, `GEMINI_PRO_MODEL`) | 브리핑·리포트·캡처 읽기 비활성 |
| OpenAI GPT | `OPENAI_API_KEY` | 투자 코치를 Gemini가 답변 |
| Discord | `DISCORD_WEBHOOK_URL` (선택: `PORTFOLIO_PUBLIC_URL`, 시장 조사만 다른 채널로 보내는 `DISCORD_MARKET_WEBHOOK_URL`, 종목 일정과 공시만 다른 채널로 보내는 `DISCORD_EVENT_WEBHOOK_URL`) | 알림 미발송 |
| Alpha Vantage 실적 달력 (선택) | `ALPHA_VANTAGE_API_KEY` | 회사 일정과 SEC 이력만으로 실적일을 정함. 회사 일정이 없는 종목은 `예상`까지만 표시 |
| SEC 공시 | `SEC_USER_AGENT` (키가 아니라 요청에 적는 이름과 연락처, 예: `StockCalendar 이메일주소`) | 일반 이름으로 요청. SEC가 종목번호표와 공시 원문을 거절할 수 있음 |
| OpenDART 국내 공시 | `OPENDART_API_KEY` | 국내 종목의 실적일과 공시를 확인하지 않음 |
| FRED 미국 경제 지표 | `FRED_API_KEY` | 근원 PCE 물가, VIX, 다음 발표 날짜를 숨김. 나머지 경제 지표는 키 없이 표시 |

기본값과 나머지 설정은 `application.yaml`의 `portfolio:` 항목에 있습니다.

키 등록 경로: GitHub Secrets → `backend-ci-cd.yml`의 `deploy.env` 생성 단계 → `.env.production`. 값에 `$`가 들어갈 수 있어 heredoc이 아니라 `printf`와 작은따옴표로 기록합니다.

**정기 작업** (`portfolio.schedule.*`로 변경 가능)

| 시각 (KST) | 작업 |
|---|---|
| 평일 09:00~15:40, 5분마다 | 국내 시세 |
| 뉴욕 평일 09:30~16:10, 5분마다 | 미국 시세 (서머타임 적용) |
| 화~토 07:00 | 미국 장 마감 후 시세 |
| 매일 07:05, 주말 09:35 (10:35까지 30분마다 재시도) | 밤사이 시세 알림 모아 보내기. 보낼 것이 없으면 건너뜀 |
| 10분마다 | 보유·관심 종목의 새 공시 확인과 알림(SEC는 뉴욕 평일 06~22시, DART는 한국 평일 07~20시), 새로 등록한 종목의 일정 찾기 |
| 매일 06:30 | 실적일·배당·주총·회사 일정 갱신 |
| 매일 07:30, 주말 09:30 (10:30까지 매시 30분 재시도) | 내 종목 일정 알림(하루 1건, 보낼 것이 없으면 건너뜀), 7일 뒤 미국 금리 결정 |
| 매일 21:00 (23:00까지 매시 재시도) | 오늘 밤 미국 종목 일정, 내일 새벽 미국 금리 결정. 있을 때만 보냄 |
| 일 11:20 | 종목 분야(Toss) 갱신 |
| 평일 07:40 · 16:00 | 시장 레이더 캐시 준비 |
| 평일 07:45 | 미국 장 중심 아침 브리핑 |
| 월~토 10분마다 | 환율 |
| 평일 16:05 | 국내 장 마감 브리핑 |
| 평일 17:45 (서버 시작 시에도) | 빠진 과거 종가 보충 |
| 평일 18:00 | 스냅샷 |
| 토 10:00 | 주간 리포트 |

> **구현 반영 (3단계, `V12__create_portfolio_market_data_tables.sql`)**
> - 테이블: `portfolio_prices`, `portfolio_fx_rates`, `portfolio_snapshots`. 시세·환율은 종목(통화)·날짜당 1행이고, **수집기는 MANUAL 행을 덮어쓰지 않습니다** (같은 날 자동·수동 값을 둘 다 두지 않고 1행으로 단순화).
> - 요약 화면에서 `GET /api/portfolio/dashboard`로 평가액, `GET /api/portfolio/integrations`로 마지막 수집 결과를 조회합니다.
> - 두 시장 모두 정규장 종료 이후 수집분을 `is_final`로 기록하고, 미국 자동 수집 행은 뉴욕 날짜를 사용합니다.
> - 시세가 없는 종목은 원장의 기준 평단으로 평가하고 배지를 표시합니다. 외화 종목에 적용할 환율이 없으면 매입 평균 환율을 사용합니다.
> - KEXIM은 키가 URL에 들어가므로, 요청 실패 메시지에서 키를 가린 뒤에만 로그에 남깁니다.
> - 키 없이 검증: 응답 예시 픽스처로 `MockRestServiceServer` 테스트를 했고, 키 미설정 시 수집이 건너뛰어지는 것도 테스트로 확인했습니다. 공급사가 응답 형식을 바꾸면 이 테스트만으로는 알 수 없으므로 연동 상태 화면의 마지막 수집 결과를 함께 확인합니다.

### 5.2 KIS (국내·해외 시세)

| 구성요소 | 역할 |
|---|---|
| `KisClient` | 국내·미국 현재가, 일별 시세, 거래대금 상위 조회. 토큰은 DB에 보관하고 만료 10분 전에 재발급. 호출 한도 오류는 최대 2회 재시도 |
| `MarketDataSyncService` | 정기 수집, 수동 동기화, 빠진 종가 보충. 동시에 하나만 실행 |
| `PortfolioMarketCalendar` / `PortfolioMarketHours` | 국내·미국 휴장일과 정규장 시간 판단 |
| `PortfolioCollectScheduler` | 정기 작업 실행 |

**보안 정책**
- KIS 실전 앱키는 **주문도 낼 수 있는 키**입니다. 코드에는 **주문·잔고 API를 아예 넣지 않고** 시세 조회만 구현합니다.
- 키와 토큰은 로그에 남기지 않습니다. 응답 로그에서도 마스킹합니다.
- 계좌번호는 시세 조회에 필요 없으므로 설정에 넣지 않습니다.

**운영 정책**
- 정기 수집 대상은 `price_source = KIS`인 활성 보유 종목과 관심종목입니다. 종목별로 순차 호출하며 호출 사이에 간격을 둡니다.
- 실패하면 해당 종목만 건너뜁니다. 직전 시세를 유지하고, 오래되면 배지로 알립니다. 한 종목이 실패해도 전체 수집은 멈추지 않습니다.
- 시세 날짜는 수집에 적용한 시장 날짜이며 저장 시각은 KST로 표시합니다. 공급사 체결 시각이나 시세 지연 시간은 응답에 포함되지 않습니다. 장중 수집은 휴장일을 건너뜁니다.
- **휴장일 달력:** 고정 공휴일과 연말 휴장은 계산하고, 국내 음력 명절·대체공휴일·선거일은 **2025~2030년만** 코드에 등록되어 있습니다. 등록되지 않은 국내 임시공휴일은 Toss 장 운영 정보로 확인해 시세를 저장하지 않습니다(Toss가 답하지 않으면 달력만 씁니다). 2031년이 되기 전에 `PortfolioMarketCalendar`를 갱신해야 합니다. 조기 폐장은 반영하지 않습니다.
- **종가 보충:** 최근 14일 안에 빠진 거래일이 있으면 KIS 일별 시세로 채웁니다. 화면에서 직접 실행하면 최대 90일까지 조회합니다. 이미 찍힌 스냅샷은 바뀌지 않습니다.
- 오늘 날짜의 보유 종목 `OPENING`에 `useLatestPrice: true`를 보내면 서버가 최근 시세와 환율로 기준금액을 계산합니다. 저장된 값이 없을 때 키가 있으면 조회를 시도하고, 사용 가능한 값이 없으면 직접 입력하도록 안내합니다. 7일보다 오래된 가격이나 환율도 직접 확인을 안내합니다. 기준가는 거래 가격과 메모에 기록되며 CSV로 내보낼 수 있습니다. 이 방식의 손익은 등록 기준가부터 계산합니다.

### 5.3 한국수출입은행 (환율)

- **새로 산 종목:** 매수나 기초잔고를 저장하면(캡처·CSV 포함) 장이 닫혀 있어도 그 종목의 시세와 환율을 바로 한 번 가져옵니다.
- 원·달러 환율은 월~토 10분마다 KIS 시세로 오늘 값을 갱신합니다. 과거 날짜의 값은 그날 마지막으로 저장한 환율입니다.
- `KeximFxClient`: KIS 조회가 실패하거나 USD 외의 통화가 있을 때 사용합니다.
- 응답의 환율 값은 쉼표가 들어간 문자열이므로 파싱하고, JPY(100)은 1단위로 정규화합니다.
- 휴일이나 고시 전에는 빈 응답이 옵니다. 최근 고시 환율을 찾고, 없으면 저장된 직전 값을 씁니다.

### 5.4 Toss 종목 분석

`TossInvestClient`는 종목 정보, 60일 일봉, 투자 유의 사항, 투자자별 매매, 장 달력만 조회합니다. 주문 API는 쓰지 않습니다. 결과는 장중 10분, 장외 60분 동안 메모리에 보관합니다. 종목 창의 3개월·6개월·1년·5년 차트는 KIS 과거 일봉으로 빈 날을 채우므로, 토스가 응답하지 않거나 최근에 산 종목이어도 그려집니다. 마감된 날의 KIS 일봉은 다음 장이 마감될 때까지 메모리에 두고 네 기간이 함께 쓰며, 최근 10일만 10분~60분마다 다시 받습니다. 주식 분할이 있으면 과거 가격도 바뀌므로 DB에 저장하지 않습니다.

종목 분석에는 KIS 값도 함께 씁니다. 보관 시간은 같고, 조회에 실패하면 10분 동안 다시 묻지 않고 그 값만 비워 둡니다.

- **PER·PBR·52주 범위:** 국내는 `inquire-price`, 미국은 `price-detail`(`HHDFS76200200`). 0 이하는 값이 없는 것으로 봅니다(ETF, 적자 기업).
- **시장 대비 성과:** 종목의 20일·60일 등락률에서 같은 날짜까지의 비교 ETF 등락률을 뺍니다(퍼센트포인트). 국내 주식은 KODEX 200(069500), 국내 상장 미국 상품은 TIGER 미국S&P500(360750), 미국 상장 종목은 SPY와 비교합니다. 채권과 그 밖의 지역, 마지막 거래일이 서로 다른 경우는 비워 둡니다.
- **수익률 구성:** 외화로 거래하는 종목만 주가 몫과 환율 몫으로 나눕니다. 매수 수수료는 환율 몫에 들어갑니다. 국내 상장 미국 ETF는 원화로 거래하므로 나누지 않습니다.

### 5.4.1 종목 일정과 공시

보유 종목과 관심종목을 자동으로 따라갑니다. 팔거나 관심을 해제하면 수집과 알림이 멈추고 기록은 남습니다.

| 정보 | 출처 |
|---|---|
| 미국 실적 발표일 | 회사 일정(지원하는 8개 회사) → SEC 과거 발표일과 Alpha Vantage 비교 |
| 국내 실적 발표일 | DART의 결산실적공시 예고 → 실적 관련 기업설명회 공시 → DART 과거 발표일 |
| 회사 행사 | 회사 IR 일정 피드 (같은 8개 회사) |
| 배당·주총 등 | KIS |
| 공시 | 미국 SEC EDGAR, 국내 OpenDART |
| 분야 | Toss |

- **실적일 상태:** 회사가 알린 날짜는 `확정`, 두 출처가 비슷하면 `유력`, 하나뿐이거나 서로 다르면 `예상`(기간), 못 찾으면 `날짜 모름`입니다. 날짜가 지나도 결과 공시가 없으면 `발표 대기`, 결과 공시(8-K 2.02)가 나오면 `완료`가 됩니다.
- **날짜 계산:** 지난해 같은 분기의 발표일에 52주를 더합니다. 21개 회사 158개 분기로 확인했을 때 82%가 3일 안, 99%가 7일 안이었습니다. 그래서 다른 출처가 없으면 앞뒤 1주를 기간으로 표시합니다.
- **소유자가 직접 고친 날짜는 자동 수집이 덮어쓰지 않습니다.** 날짜를 비우면 다시 자동으로 찾습니다.
- **출처가 실패하면** 이전 날짜를 그대로 두고 실패 이유를 기록합니다. 화면에서 "일정 없음"과 "확인 실패"를 구분합니다.
- **공시 등급:** 긴급은 8-K 4.02(과거 재무제표를 믿을 수 없음), 1.03(파산), 3.01(상장 유지 문제)입니다. 정기 보고서, 실적, 임원 변경 등은 중요, 내부자 매매 등은 참고입니다. 규칙은 `FilingRules`에 있습니다.
- **국내 공시(`DartRules`):** 공시 이름으로만 등급을 정합니다. 긴급은 상장폐지, 관리종목, 횡령·배임, 부도, 회생, 파산, 영업정지, 자본잠식, 감사의견 문제입니다. 실적, 정기 보고서, 증자, 합병, 공급계약, 자기주식 등은 중요, 나머지는 참고입니다. DART는 접수 날짜만 주므로 시각은 저장하지 않습니다(당일 공시는 발견한 시각).
- **국내 실적일:** 회사가 예고한 날은 `확정`, 예상일에서 12일 안에 있는 실적 관련 기업설명회 날짜는 `유력`, 둘 다 없으면 지난해 발표일에 52주를 더해 `예상`(앞뒤 1주)입니다. 지난해 발표는 연결 잠정실적, 별도 잠정실적(1년에 6건 이하일 때만. 더 많으면 월별 매출로 봅니다), 정기 보고서 순서로 찾습니다. 이 규칙의 적중률은 아직 재지 않았습니다.
- 처음 등록한 종목은 최근 90일 공시를 알림 없이 저장합니다.
- **SEC 접근 제한:** 요청 간격을 0.2초로 두고, 403이나 429를 받으면 그 주소(목록용 `data.sec.gov`, 종목번호표·원문용 `www.sec.gov`)에는 11분 동안 요청하지 않습니다. SEC는 요청 이름에 연락처를 적도록 안내합니다. 소유자가 `SEC_USER_AGENT`에 넣은 값만 보내며, 비어 있으면 연락처 없이 요청합니다.
- **한계:** Nasdaq 실적 달력은 자동 프로그램의 요청에 응답하지 않아 쓰지 않습니다. ETF는 실적과 공시를 확인하지 않습니다.
- **메모 붙여넣기:** Gemini가 일정으로 나눈 결과를 먼저 보여 주고, 소유자가 확인한 것만 저장합니다. 무료 키로는 보내지 않습니다.

#### 5.4.2 미국 경제 지표와 종목 가격 분석

`GET /api/portfolio/economy`가 숫자를, `GET /api/portfolio/economy/comment`가 AI 분석을 돌려줍니다. 시장 화면 맨 위에 기준금리, 10년물 금리, 소비자물가, 다음 금리 결정일을 한 줄로 두고, 누르면 전체 지표가 펼쳐집니다. AI 분석도 펼칠 때만 불러옵니다. 지표를 누르면 뜻과 1년 흐름 그래프가 나옵니다.

| 출처 | 지표 | AI 설명 |
|---|---|---|
| 뉴욕 연방준비은행 | 기준금리 | 있음 |
| 미국 재무부 | 2년·10년 국채 금리 | 있음 |
| 미국 노동통계국 | 소비자물가, 근원 소비자물가, 실업률, 새 일자리 | 있음 |
| FRED | 근원 PCE 물가, VIX, 다음 발표 날짜 | 없음 (직접 쓴 뜻풀이만) |

- 앞의 세 기관은 키 없이 받고 3시간 동안 메모리에 둡니다. 한 기관이 실패하면 마지막 값을 보여 주고 20분 뒤 다시 시도합니다. 노동통계국은 키 없는 요청 횟수를 하루 단위로 제한합니다.
- 금리 결정일은 연방준비제도 [일정 페이지](https://www.federalreserve.gov/monetarypolicy/fomccalendars.htm)에서 12시간마다 읽습니다(`FomcCalendar`). 날짜가 바뀌는 일이 있어 코드에 적어 두지 않으며, 금리를 정하지 않는 전략 회의는 뺍니다.
- 결정 7일 전 아침 07:30과 하루 전 저녁 21:00에 시장 일정 채널로 알립니다(`RateDecisionNotifier`). 보낸 알림은 발송 기록의 제목으로 확인해 다시 보내지 않습니다.
- 정부 업무 중단으로 발표되지 않은 달(2025년 10월 물가)은 빈칸으로 두고 계산하지 않습니다.
- **숫자는 서버가 채우고 AI는 문장만 씁니다.** 경제 설명은 숫자가 바뀔 때만 새로 만듭니다.
- **단어 뜻에는 AI를 쓰지 않습니다.** 종목 창, 리포트의 숫자 점검, 경제 지표에서 단어 옆 `?`를 누르면 화면에 적어 둔 짧은 뜻이 펼쳐집니다(`FactRows.tsx`).
- 종목 창의 `가격 판단`(`GET /api/portfolio/instruments/{id}/judgement`)는 가격 수준(싼 편·보통·비싼 편)과 위험도(낮음·보통·높음)를 근거와 함께 판단합니다. 근거가 부족하면 `판단 어려움`입니다. 누르면 시세와 PER·PBR을 새로 받아 분석하고, 숫자가 그대로면 앞의 분석을 다시 씁니다. 화면의 지표 목록은 AI가 받은 숫자와 같습니다. 보유 수량, 평단, 수익률은 넣지 않습니다.
- 판단에는 서버가 계산한 장기 가격 위치(5년), 1년 최대 하락폭, 하루 평균 움직임(비교 지수와 함께)도 씁니다. 이익수익률(1 ÷ PER)과 미국 기준금리, 10년물 금리도 넣어 이익이 국채보다 나은지 비교합니다. 국내 종목은 국내 금리가 아니므로 참고로만 씁니다. 업종 평균 PER과 이익 성장률은 아직 모으지 않아 빠져 있고, 화면에도 그렇게 적습니다.
- **FRED 값은 저장하거나 AI에 넣지 않습니다.** [FRED 이용약관](https://fred.stlouisfed.org/legal/)이 저장·캐시와 AI 관련 사용을 막고 있어, 화면을 열 때마다 새로 불러오고 리포트, 코치, Discord에는 쓰지 않습니다.
- 약관이 요구하는 안내 문구를 화면에 표시합니다. VIX는 Cboe의 저작물이라 출처를 적습니다.
- 지표 하나가 실패하면 그 칸만 `불러오지 못했습니다`로 표시합니다.

### 5.5 키 없이 검증하는 방법

- 각 클라이언트는 **공식 문서의 응답 예시를 JSON 픽스처로 저장**하고, `MockRestServiceServer`로 파싱과 정규화를 테스트합니다.
- 새 엔드포인트를 추가할 때 경로, TR ID, 응답 필드명은 **공식 문서로 확인**합니다.

---

## 6. API 및 DTO

### 6.1 엔드포인트 (`/api/portfolio/**`는 전부 Owner 전용)

| Method | Path | 설명 |
|---|---|---|
| POST | `/api/auth/login` · `/api/auth/logout` | 로그인 / 로그아웃 |
| GET | `/api/auth/me` | `{owner}` |
| GET | `/api/portfolio/dashboard?range=1Y&period=1D` | 대시보드 전체 1회 호출 (range: 1M/3M/6M/1Y/ALL, period: 1D/1W/1M/1Y) |
| GET | `/api/portfolio/dashboard/attribution?period&asOf` | 지난 기간의 손익 원인 |
| GET | `/api/portfolio/cashflow` | 배당·이자와 ISA 한도 |
| GET / POST / PUT | `/api/portfolio/accounts[/{id}]` | 계좌. 삭제 대신 `closed_at`으로 해지 |
| GET / POST / PUT | `/api/portfolio/instruments[/{id}]` | 종목 마스터 |
| GET | `/api/portfolio/transactions?accountId&from&to&type` | 거래 내역 (페이징) |
| POST / PUT / DELETE | `/api/portfolio/transactions[/{id}]` | 거래 입력·수정·삭제. 마지막 스냅샷 이후 입력분만 수정·삭제 가능 |
| POST | `/api/portfolio/transfers` | 내 계좌 간 이체 (TRANSFER_OUT / TRANSFER_IN 쌍 생성) |
| POST | `/api/portfolio/exchanges` | 같은 계좌의 원화·달러 환전 (TRANSFER_OUT / TRANSFER_IN 쌍 생성) |
| GET | `/api/portfolio/transactions/csv/{template,export}` | 거래 CSV 양식 또는 전체 원장 다운로드용 파일 (`filename`, `content`) |
| POST | `/api/portfolio/transactions/csv/{preview,import}` | 거래 CSV 미리보기 또는 일괄 저장 (`content`) |
| POST | `/api/portfolio/holdings-import/parse` | 잔고 캡처 1장(JPEG base64)에서 종목·수량·평단·현재가·예수금 읽기. 저장하지 않음 |
| POST | `/api/portfolio/holdings-import/{preview,apply}` | 원장과 비교한 추정 거래 목록, 확인한 거래 일괄 저장 |
| GET | `/api/portfolio/holdings` | 원가 기준 보유 현황 (수량·평단·원가·실현손익·분배금, 계좌별 현금·대출 잔액) |
| PUT | `/api/portfolio/prices` | 시세 일괄 수동 입력 `{date, items:[{instrumentId, closePrice}]}` |
| PUT | `/api/portfolio/fx-rates` | 환율 수동 입력 `{date, items:[{currency, rateToKrw}]}` |
| POST | `/api/portfolio/prices/sync` · `/fx-rates/sync` | 시세·환율 즉시 수집. 키가 없으면 400, 이미 실행 중이면 409 |
| POST | `/api/portfolio/prices/backfill?days=30` | 빠진 과거 종가 보충 |
| GET / POST | `/api/portfolio/accounts/{id}/valuations` | 수동 평가 (보험) |
| POST | `/api/portfolio/snapshots` | 오늘 스냅샷 저장/덮어쓰기 |
| GET | `/api/portfolio/integrations` | 외부 연동 설정 여부와 최근 결과, AI별 상태(`OK`·`LOW`·`STOPPED`) (키 값은 절대 반환하지 않음) |
| GET | `/api/portfolio/instruments/{id}/insight` | 종목 일봉 지표·유의 사항·수급 |
| PATCH | `/api/portfolio/instruments/{id}/watch` | 관심종목 설정 |
| GET | `/api/portfolio/stock-events` | 보유·관심 종목의 앞으로 90일 일정과 종목별 수집 상태 |
| GET / POST | `/api/portfolio/instruments/{id}/events` | 한 종목의 일정·공시·설정 / 일정 여러 건 저장 |
| POST | `/api/portfolio/instruments/{id}/events/parse` | 메모를 일정으로 나누기. 저장하지 않음 |
| PUT | `/api/portfolio/instruments/{id}/event-settings` | 종목별 알림 켜기와 7일 전·하루 전 알림 |
| PUT / DELETE | `/api/portfolio/stock-events/{id}` | 일정 수정 / 직접 등록한 일정 삭제 |
| GET / POST | `/api/portfolio/watchlist` · `/watchlist/quick-add` | 관심종목 목록 / 등록과 시세 수집 (최대 30개) |
| GET | `/api/portfolio/economy` | 미국 금리·물가·고용 숫자 |
| GET | `/api/portfolio/economy/comment` | 위 숫자가 주식 시장에 부담인지 도움인지 AI 분석 (FRED 값 제외) |
| GET | `/api/portfolio/instruments/{id}/judgement` | 종목의 가격 수준과 위험도 AI 분석 (보유 정보 제외) |
| GET | `/api/portfolio/market-radar` | 국내·미국 대표 지수, 업종 대표주, 거래대금 상위 |
| GET / POST / DELETE | `/api/portfolio/reports[/page, /generate, /{id}]` | AI 리포트. 생성은 202로 접수하고 상태를 조회 |
| GET / PUT | `/api/portfolio/advisor/profile` | 투자 성향 |
| GET / DELETE | `/api/portfolio/advisor/threads[/{id}]` | 코치 대화 |
| POST | `/api/portfolio/advisor/ask` · `/advisor/messages/{id}/share-discord` | 코치에게 질문 (202) / 답변을 Discord로 보내기 |
| GET / POST / PUT / DELETE | `/api/portfolio/alerts[/{id}]` | 알림 규칙 |
| GET / POST | `/api/portfolio/notifications/logs` · `/notifications/test` | 발송 기록 / 시험 발송 |

### 거래 원장 CSV

- 거래 입력 탭에서 양식을 내려받아 작성하고, 미리보기에서 저장할 행과 기존 기록을 확인한 뒤 가져옵니다. 파일은 최대 5MB이며 UTF-8과 한글 Windows CSV를 읽습니다. 다운로드는 UTF-8 BOM과 CRLF를 사용합니다.
- 계좌·종목을 먼저 등록합니다. `계좌`에는 사이트 계좌 ID를, `종목`에는 `KRX/069500`처럼 시장과 종목코드를 입력합니다. 이체는 한 행에 출금 계좌와 입금 계좌를 적고, 원장에는 두 거래로 저장합니다.
- 서버가 원장 검증을 통과한 파일을 한 트랜잭션으로 저장합니다. 기존 원장과 내용이 같은 행은 기존 건수만큼 건너뜁니다. 같은 조건의 체결이 여러 건인 파일은 행 수를 보존합니다. 정산금액·수수료·세금은 원 단위로 입력합니다.
- 내보내기에는 전체 거래 원장이 포함됩니다. 등록 계좌·종목, 시세·환율, 보험 평가, 스냅샷은 별도 데이터입니다.

### 잔고 캡처로 맞추기

- 흐름은 사진 선택 → 읽은 값 확인·수정 → 원장과의 차이 확인 → 저장입니다. `apply` 전에는 거래를 저장하지 않습니다. 목록에 있지만 미등록인 종목은 비교할 때 등록합니다.
- 브라우저가 사진을 JPEG로 줄이고 가린 부분을 검게 칠한 뒤 한 장씩 보냅니다. 요청은 1MB보다 작고, 서버는 모델 두 개를 26초씩만 시도합니다(프록시 기본 제한 1MB·60초). 사진은 저장하거나 로그에 남기지 않습니다.
- AI가 읽은 이름은 등록 종목·내장 목록과 **전체가 같을 때만** 연결하고, 아니면 소유자가 고릅니다. 사진의 통화가 종목 통화와 다르면 가격을 버리고 다시 입력받습니다.
- 비교는 `HoldingsReconciler`가 합니다. 입력이 캡처인지 계좌 API인지 구분하지 않습니다.

| 차이 | 제안 |
|---|---|
| 거래가 없는 계좌 | `OPENING` (평단) |
| 새 종목 | `BUY` (평단) |
| 수량 증가 | `BUY`. 가격 = (화면 수량 × 화면 평단 − 원장 원가) ÷ 늘어난 수량. 음수이거나 현재가와 30% 넘게 다르면 현재가 |
| 수량 감소 | `SELL` (현재가로 채우고 확인 요청) |
| 캡처에 없음 | 소유자가 '모두 들어 있음'을 선택했을 때만 전량 `SELL` 후보, 기본은 선택 안 함 |

- 예수금 차이는 입금·이자·분배금·출금 중 무엇인지 소유자가 고릅니다. 캡처만으로는 구분할 수 없습니다.
- `apply`는 비교 때 받은 `ledgerVersion`이 달라졌으면 409로 거절하고(두 번 저장 방지), 한 건이라도 잘못되면 전부 저장하지 않습니다.
- 한계: 거래일과 매도가는 추정값이고, 두 캡처 사이에 사고판 거래는 보이지 않습니다.

### 6.2 응답 규칙

- 필드 정의는 코드가 기준입니다: `DashboardDtos`, `CashflowDtos`, `TransactionDtos` 등 `domain/portfolio/dto`. 프론트 타입은 `services/portfolioApi.ts`에서 맞춥니다.
- 비교 대상이 없거나 계산할 수 없는 값은 0이 아니라 `null`로 보냅니다.
- 유형별 필수값, 초과 매도, 잠긴 거래 수정은 400 ProblemDetail로 거부하고 한글 사유를 `detail`에, 필드별 메시지를 `errors`에 담습니다.

### 6.3 백엔드 패키지

```
config/        SecurityConfig, OwnerProperties
domain/auth/   AuthController, LoginAttemptGuard
domain/portfolio/
  controller/  dto/  entity/  repository/
  service/     컨트롤러용 Service 인터페이스 + Impl, SnapshotService, 순수 계산 클래스(4장)
  client/      Kis, KeximFx, TossInvest, GeminiReport, OpenAi, MarketNewsRss, DiscordNotificationSender
  scheduler/   PortfolioCollectScheduler
  config/      PortfolioProperties
```

---

## 7. UI/UX

소유자 설정에서 홈 화면 설치 방법을 확인한다. 설치 앱은 온라인 전용이며
`/portfolio?launch=home`으로 시작한다. 세션이 만료되면 소유자 로그인 후 포트폴리오로 복귀한다.

### 7.1 톤앤매너

- 배경 `surface-950`, 기존 `Card`·`MetricCard`, 포인트 emerald/cyan을 그대로 씁니다.
- 숫자는 `font-mono tabular-nums`로 자릿수를 정렬합니다.
- 자산군 색: 현금성 emerald, 투자 cyan, 연금·보장 violet, 부채 rose.
- 손익 색: **상승 빨강(rose-400) / 하락 파랑(sky-400)**.
- 차트는 **Recharts 3.x**를 쓰고 lazy chunk에만 포함합니다. 거래·브리핑·설정 탭과 코치 창도 각각 나눠서 불러옵니다.

### 7.2 레이아웃 (`/portfolio`)

| 탭 | 내용 |
|---|---|
| 대시보드 | 순자산·증감, 손익 원인, 비중·추이 차트, 보유 종목, 관심종목·시장 레이더, 배당·ISA |
| 거래 기록 | 잔고 캡처로 맞추기, 단건 입력, 내역, CSV |
| 브리핑 보관함 | AI 브리핑·리포트 목록과 주제별 탭으로 나눈 상세 |
| 알림 · 설정 | Discord 알림, 계좌, 종목, 시세·환율·연동, AI 상태 |

모바일은 하단 탭과 카드형 목록, 바텀시트를 쓰고 데스크톱은 상단 탭과 표를 씁니다. AI 코치는 모든 탭에서 팝업으로 엽니다.

- 대시보드 상단에 현재 추정 순자산, 총자산·부채, 오늘과 이번 달의 순자산 변화를 표시합니다. 매매·입출금 기록 버튼은 거래 기록 탭을 엽니다.
- 오늘은 오늘 이전의 마지막 스냅샷, 이번 달은 지난달 말까지의 마지막 스냅샷과 비교합니다. 비교 날짜를 표시하고, 기준 스냅샷이 없으면 증감을 비워 둡니다.
- 투자 계좌의 입출금 제외 증감은 `현재 투자 계좌 가치 - 기준 스냅샷 가치 - 구간 순입금`으로 계산합니다. 순입금은 누적 투자금 차이로 계산하여 나중에 입력한 과거 입금도 반영합니다. 투자 계좌끼리의 이체는 순입금에서 제외합니다.
- 보유 종목별 시세 기록일·저장 시각과 적용 환율을 표시합니다. 시세가 없거나 7일보다 오래된 경우, 또는 개장 후 15분이 지난 정규장 중 최근 자동 수집이 15분을 넘은 경우 시세 확인 배지를 표시합니다.
- 요약 화면이 보이는 동안 1분마다 서버의 평가값을 다시 읽고, 숨겨진 탭에서 돌아오면 즉시 갱신합니다. 새 조회가 실패하면 이전 평가액과 마지막으로 갱신한 시각을 함께 표시합니다.

### 7.3 위젯과 화면

| 요소 | 구현 | 데이터 |
|---|---|---|
| 자산 증감 | `MetricCard` 재사용, 순자산과 투자 증감 표시 | `summary` |
| 비중 도넛 | Recharts `PieChart`. 탭으로 자산군/지역/통화/기초자산 전환 | `allocation`, `exposure` |
| 순자산 추이 | Recharts `ComposedChart` (`Line` + `Area`) | `history` |
| 보유 종목 | 테이블, 계좌별 그룹 토글, 시세 오래됨 배지 | `holdings` |
| 잔고 캡처 시트 | 모바일은 하단 시트, PC는 모달. 3단계 진행 표시와 하단 고정 버튼 | `HoldingsImportDtos` |
| 거래 기록 탭 | 거래 유형별 단건 입력과 내역 수정·삭제, 초기 일괄 등록용 CSV | `TransactionRequest` |
| 설정 > 시세·환율 | 등록 종목의 날짜·가격과 환율 입력. 기초잔고 등록 전에도 입력 가능 | `PUT /prices`, `PUT /fx-rates` |
| 다가오는 일정 | 내 주식 화면의 카드. 누르면 종목 창이 열림 | `GET /stock-events` |
| 종목 창 > 종목 일정 | 일정과 체크리스트, 직접 추가, 메모 붙여넣기, 공시, 알림 설정 | `/instruments/{id}/events` |
| 설정 > 종목 일정 수집 상태 | 종목·출처별 마지막 성공 시각과 실패 이유 | `GET /stock-events` |
| 계좌·종목 관리 | 간단한 목록 + 폼 모달 | CRUD API |

### 7.4 UX 디테일

관심종목과 거래 입력에서 등록된 종목과 대표 종목 사전을 이름·별칭·코드로 검색한다.
시장과 코드를 함께 식별자로 사용하고 기존 종목 분류를 우선한다. 신규 관심종목은
quick-add로 시세 수집을 시작한다. 거래 입력은 종목을 명시적으로 등록·선택한 후 별도로 저장한다.

- **금액 숨김:** 금액을 `₩•••••`로 마스킹하고 비율만 보여줍니다. 설정은 localStorage에 기억합니다.
- **빈 상태:** 추이를 그릴 스냅샷이 부족하면 차트 대신 안내 문구를 표시합니다.
- **상세 수익률:** 요약의 접이식 영역에서 XIRR·TWR과 누적 손익을 봅니다. 1년 미만 XIRR은 "기간 수익률"로 표시합니다.
- **로그인 페이지(`/owner`):** 가운데 `Card` 하나에 아이디/비밀번호와 실패 메시지만 둡니다.
- **매매 기록:** 종목 창 아래에 그 종목의 기초잔고·매수·매도를 최신순으로 모두 보여주고, 거래마다 평단이 어떻게 바뀌었는지 표시합니다. 평단은 모든 계좌를 합친 값입니다.

### 7.5 데이터 내보내기 PDF

**목적:** 서버에 쌓인 내 투자 데이터를 빠짐없이 정확하게 꺼내 다른 곳에서 다시 분석합니다. 화면 모양은 옮기지 않습니다.

**방식:** 서버가 DB에서 직접 읽어 PDF를 만들고 버튼 하나로 내려받습니다. 대시보드 응답은 원 단위로 반올림하고 요약한 값이라 쓰지 않습니다.

| 후보 | 판단 |
|---|---|
| **서버에서 생성** | 채택. 한 시점의 데이터를 읽고, 저장된 자릿수를 유지하고, 만든 PDF를 테스트가 다시 읽어 DB와 대조할 수 있음 |
| 브라우저 인쇄 | 화면용 응답을 여러 번 받아야 해서 시세 수집과 겹치면 서로 다른 시점의 값이 섞임. 기기마다 결과가 다름 |

**파일 (소유자 전용)**

| API | 내용 |
|---|---|
| `GET /api/portfolio/export/portfolio` | 1~9번. 시세 이력을 뺀 전부 |
| `GET /api/portfolio/export/prices` | 등록한 모든 종목의 일별 시세 전체. 행이 많아 따로 나누며 줄이지 않음 |

| 순서 | 내용 | 원본 | 종류 |
|---|---|---|---|
| 1 | 읽는 법: 기준 시각, 단위, 코드 뜻, 계산식(4장), 데이터의 한계 | | 설명 |
| 2 | 계좌: 유형, 금리, 월 납입·상환, ISA 유형, 개설·만기·해지일 | `accounts` | 저장값 |
| 3 | 종목: 시장, 통화, 자산군, 투자 지역, 환헤지, 세금 유형, 관심 여부 | `instruments` | 저장값 |
| 4 | 거래 원장 전체: 수량, 체결가, 환율, 정산금액, 수수료, 세금, 이체 짝 | `transactions` | 저장값 |
| 5 | 현재 보유: 수량, 평단, 원가, 현재가와 시세일, 환율, 평가액, 평가·실현손익, 분배금 | `PortfolioValuator` | 계산값 |
| 6 | 계좌별 현금·대출 잔액·보험 평가, 총자산·부채·순자산, XIRR·TWR | 위와 같음 | 계산값 |
| 7 | 일별 자산 기록, 보험 평가 이력, 환율 이력 | `snapshots`, `manual_valuations`, `fx_rates` | 저장값 |
| 8 | 투자 성향·목표, 월 투자금, 켜 둔 알림 조건, 메모 | `investor_profile`, `alert_rules` | 저장값 |
| 9 | 검산표 | | 계산값 |

**정확성 규칙**
- 모든 표를 `REPEATABLE READ` 읽기 트랜잭션 하나에서 읽습니다. 만드는 중에 시세가 바뀌어도 섞이지 않습니다.
- 저장값은 DB에 있는 자릿수 그대로 씁니다. 계산값은 화면용 반올림 전의 값을 쓰고, 저장값과 다른 표에 둡니다.
- 값이 없으면 `없음`으로 적습니다. 0과 구분하기 위해서입니다. 시세가 없어 평단으로 평가한 종목과 오래된 시세도 표시합니다.
- **검산표:** 표마다 DB 행 수와 PDF에 쓴 행 수, 계좌별 합계와 총자산, 보유 원가 합계를 대조합니다. 하나라도 다르면 PDF를 주지 않고 오류를 보여줍니다.
- **자동 테스트:** 가상 데이터로 만든 PDF에서 글자를 다시 뽑아 거래 원장의 모든 칸이 DB와 같은지 비교합니다.

**다시 읽기 쉬운 형식**
- 기록 하나를 `| 값 | 값 |` 형식의 끊기지 않는 글자 한 줄로 씁니다. 칸을 따로 그린 표와 공백으로 칸을 맞춘 표는 PDF 읽기 도구에 따라 행이 섞이거나 끊겼습니다.
- 쪽 너비는 가장 긴 줄에 맞춥니다. 줄바꿈이나 잘림이 없습니다.
- 날짜는 `2026-12-28`, 숫자는 쉼표와 통화 기호 없이 `23110.5`. 단위는 열 제목에 씁니다.
- 줄이 길어지는 메모는 각 기록의 ID와 함께 따로 모읍니다. 글꼴에 없는 이모지는 `[U+1F4C8]`처럼 번호로 적습니다.
- 쪽을 넘어가면 열 제목을 반복합니다. 차트, 색, 그림은 넣지 않습니다.

**넣지 않는 것**
- 계좌번호 끝 4자리, 기관명, API 토큰. 내보낸 파일을 외부 AI에 올릴 수 있어서입니다. 계좌 이름과 메모는 적은 그대로 나옵니다.
- AI 리포트, 코치 대화, 시장 뉴스. 기존 AI의 의견이 섞이면 새 분석이 그쪽으로 치우칩니다. 필요하면 별도 파일로 추가합니다.

**구현:** 화면은 설정의 "내 데이터 내보내기"에 버튼 2개. PDF는 OpenPDF 2.0.x(Java 17, MPL/LGPL), 글꼴은 나눔고딕(OFL)을 함께 배포합니다. 실행 이미지에 한글 글꼴이 없기 때문입니다.

**읽기용 종목 분석 PDF** (`GET /api/portfolio/export/analysis`): 보유 종목마다 한 쪽. `항목: 값` 줄로 써서 사람과 AI가 모두 읽을 수 있습니다. 위 두 파일과 달리 반올림합니다.

| 질문 | 내용 |
|---|---|
| 지금 비싼 편인가 | PER, PBR, 1년 가격 범위와 위치, 20일 평균·60일 최고가 대비. 업종 평균은 없어서 비싸다/싸다로 단정하지 않음 |
| 시장보다 잘했나 | 산 날마다 같은 금액으로 지수 ETF(코스피200, 국내 상장 S&P500, 미국 S&P500)를 샀을 때와 비교 (`MarketTwin`). 매도는 같은 비율로 판 것으로 계산하고 배당은 양쪽 모두 제외 |
| 왜 샀나 | 거래별 메모와 관심 종목 메모 |

- 기초잔고는 실제 매수일을 모르므로 평단이 아니라 등록일의 시장 가격에서 비교를 시작합니다.
- 채권, 원자재, 한국·미국 외 지역은 알맞은 지수가 없어 비교하지 않고 그 이유를 적습니다.
- 메모는 스냅샷으로 잠긴 거래도 고칠 수 있습니다 (`PUT /api/portfolio/transactions/{id}/memo`). 금액에 영향이 없고 새 스냅샷도 만들지 않습니다. CSV를 다시 가져올 때 메모는 중복 판단에서 뺍니다.

**확인한 것 (2026-12-28):** 가상 거래 85건을 PDF에서 다시 뽑아 DB와 비교했고, 다른 도구(pdftotext)로도 값과 순서가 같았습니다. 시세 10만 행은 힙 128MB에서 약 4초 걸렸습니다.

---

## 8. 구현 이력

| 시기 | 범위 |
|---|---|
| 2026-11 | 소유자 인증, 거래 원장, 시세·스냅샷·수익률, 대시보드, 거래 CSV, 장중 시세 수집 |
| 2026-12-16~18 | KIS 토큰 보관과 수동 동기화, Toss 분석, Gemini 리포트·코치, Discord 알림, 4개 탭과 모바일 화면, 손익 원인, 휴장일 달력과 종가 보충, 배당·ISA, 관심종목·시장 레이더 |
| 2026-12-21~22 | 종목별 알림 대기 시간, 홈 화면 설치, 종목 검색, Gemini 시간 초과 대체, 브리핑 분리 생성(PR #10) 후 종합 생성으로 복구(PR #11) |
| 2026-12-22 | 증권사 잔고 캡처로 원장 맞추기, GPT 투자 코치, AI 사용액 기록과 월 예산, 리포트 근거 표시·수치 검증·지난 의견 점검 |
| 2026-12-25 | 밤사이 시세 알림 모아 보내기, 시세 수집 실패·복구 알림, 로그인 유지, 리포트 주제별 탭과 Discord 메시지, 숫자 점검(PER·PBR, 52주 위치, 시장 대비 성과, 주가·환율 구성), 코치에 뉴스·수급 전달 |
| 2026-12-26 | 리포트를 시장 조사와 내 주식으로 분리, 시장 조사용 Discord 채널, 대시보드도 내 주식과 시장으로 분리 |
| 2026-12-28 | 종목 창에 매매 기록과 거래별 평단 변화 |
| 2026-12-28 | 데이터 내보내기 PDF 2종 (저장값 그대로, 검산, 글자 재추출 테스트) |
| 2026-12-28 | 읽기용 종목 분석 PDF, 거래별 이유 적기 |
| 2026-12-29 | 종목 일정(실적·배당·행사·직접 등록), SEC 공시 알림, 이유를 모르는 큰 움직임 알림, 수집 상태 화면 |

### 아직 하지 않은 것

가상자산, 증권사별 CSV 자동 변환, 포트폴리오 전체의 세후 수익과 위험 지표(변동성·MDD), 벤치마크 대비 수익률, 목표 비중과 리밸런싱, 유동 순자산, TOTP 2FA, 변경 이력(audit log), Spring Session JDBC.

---

## 9. 소유자가 준비할 것

### 9.1 계정·키

1. 한국투자증권 비대면 계좌 개설 → KIS Developers에서 Open API 신청 → 실전투자 앱키·시크릿 발급
2. 한국수출입은행 환율 API 인증키 신청 (계좌 불필요)
3. 선택: Toss Open API, Gemini API 키, Discord 웹훅, Alpha Vantage 무료 키 (환경변수 이름은 5.1)
4. 키는 채팅이나 저장소에 넣지 않고 **GitHub Secrets에 직접 등록**합니다.

### 9.2 기초 데이터 (기준일 1회)

| 대상 | 준비할 값 |
|---|---|
| 계좌 | 기관, 계좌 유형, 별칭, 끝 4자리 |
| 증권 계좌 (일반·ISA·연금저축·IRP) | 기준일 보유 종목, 수량, 평균단가, 예수금. 해외 종목은 매입환율 (모르면 기준일 환율로 대체) |
| 예금·적금·CMA | 원금 또는 잔액, 금리, 가입일, 만기일, 적금 월납입액 |
| 보험 | 납입 누계, 현재 해약환급금 (보험사 앱 / 내보험다보여) |
| 연금 | 납입 누계 (통합연금포털에서 확인 가능) |
| 대출 | 잔액, 금리, 상환방식, 월상환액, 만기일 |

이후에는 매수·매도·분배금·입출금을 잔고 캡처, 거래 입력 폼, CSV 양식으로 기록합니다.

---

## 10. AI 리포트와 알림

### 10.1 브리핑·리포트

| 유형 | 생성 | 중심 내용 |
|---|---|---|
| `MORNING_BRIEF` | 평일 07:45 | 밤사이 미국 시장과 보유·관심종목 |
| `DAILY_BRIEF` | 평일 16:05 | 국내 장 마감과 오늘의 손익 |
| `WEEKLY` | 토 10:00 | 한 주 정리 |
| `ON_DEMAND` | 화면에서 요청 | 현재 포트폴리오 점검 |

- 국장·미장 브리핑은 각 시장의 종합 프롬프트를 **한 번** 실행해 시장 요약과 종목 분석을 한 보고서로 저장합니다. 웹에서는 주제별 탭으로, Discord에서는 주제별 메시지로 나눠 보여 줍니다. PR #10에서 저장된 방향별 보고서도 읽을 수 있습니다. 분리 생성 설계는 [기록](briefing-prompt-split-design.md)으로 남겨 둡니다.
- 생성은 백그라운드에서 한 건씩 처리합니다. 서버가 도중에 재시작되면 시작할 때 `GENERATING`에 멈춘 항목을 정리합니다.
- 뉴스는 공개 RSS에서 가져옵니다. 최근 브리핑에서 다룬 주제는 새 소식과 구분해 전달합니다.
- 모델 응답이 시간을 넘기면 같은 모델을 다시 기다리지 않고 Flash Lite를 시도하고, 남은 시간이 있으면 사용 가능한 다른 모델을 찾습니다. 전체 제한은 180초입니다. 로그에는 브리핑 ID, 모델, 상태, 소요 시간만 남깁니다.

**리포트 주제 (탭과 Discord 메시지)**

리포트는 **시장 조사**와 **내 주식** 두 묶음으로 나뉩니다. 웹에서는 위쪽 버튼으로 고르고, Discord에서는 제목이 `[시장 조사]`나 `[내 주식]`으로 시작합니다.

| 묶음 | 주제 | 내용 | Discord |
|---|---|---|---|
| 시장 조사 | 요약 | 총평, 3줄 요약, 주요 지수(Discord만), 시장 흐름, 이미 알고 있는 흐름 | 1건 |
| 시장 조사 | 호재·악재 | 호재, 악재, 미보유 주목주 | 호재 1건, 악재 1건 |
| 내 주식 | 요약 | 내 계좌 변화(`mySummary`), 추천 행동, 시장 주목주와 내 계좌의 관계 | 1건 (주간·종합은 순자산 포함) |
| 내 주식 | 종목 진단 | 보유·관심 종목 진단, 지난 의견 채점 | 1건 |
| 내 주식 | 숫자 점검 | 보유 종목별 등락, 60일·52주 가격 범위와 위치, 시장 대비 성과, PER·PBR, 주가·환율 수익률 구성, 거래량, 수급, 유의사항. 미장 브리핑에는 없음 | 1건 |

- 시장 조사에는 내 계좌 이야기를 쓰지 않도록 AI에 지시합니다. 그래도 섞인 문장은 `ReportFactChecker`가 `mySummary`로 옮깁니다. 제목은 옮기지 않습니다. 2026-12-26 이전 리포트는 요약에 두 내용이 섞여 있을 수 있습니다.
- 정보가 많아지면 줄이지 않고 주제를 나눕니다. 보유 종목이 많아 한 메시지에 다 담지 못하면 "(1/2)", "(2/2)"로 나눠 보냅니다.
- **주제 추가:** 서버가 값을 채우는 주제는 `ReportSections`에 메서드 하나를 만들고 묶음(`ReportGroup`)을 정해 `TOPICS`에 넣습니다. 웹 탭과 Discord 메시지는 자동으로 생깁니다. 저장된 리포트의 `sections`를 그대로 그리므로 DB 변경도 없습니다.
- 전용 화면이 필요한 주제는 `ReportTabs.tsx`의 `reportTabs`와 `BriefingMessages`의 `TOPICS`에 한 항목씩 넣습니다.
- 이 값은 AI를 거치지 않으므로 검증 대상이 아니고 AI 비용도 들지 않습니다. 60일 수치는 일봉이 55개 이상일 때만 계산합니다.

**리포트 자료와 검증**

- 주간 리포트는 최근 7일 브리핑에 저장된 뉴스(`weeklyHeadlines`)와 지수의 한 주 등락률(`weeklyBenchmarks`, KIS 일봉)을 씁니다. 즉시 리포트는 그 시점의 한국·미국 뉴스와 지수를 씁니다.
- 뉴스마다 `N1` 같은 번호를 붙여 보내고, AI는 근거 번호를 답에 적습니다. 서버(`ReportFactChecker`)가 번호를 기사 링크로 바꿉니다.
- 근거가 없는 호재·악재, 입력에 없는 종목, 입력에 없는 퍼센트가 든 문장은 뺍니다. 뺀 개수는 리포트 아래에 표시합니다. 주목 종목의 등락률은 AI 답이 아니라 시세로 채우고, 이유를 뉴스로 확인하지 못하면 "확인된 이유 없음"으로 씁니다.
- 검증하지 않는 것: 원화 금액과 가격, 기사 내용을 AI가 올바르게 해석했는지 여부.
- 주간 리포트의 "지난 의견은 맞았을까"는 최근 13주의 긍정(양호·긍정·매수검토)과 주의 의견을 1주·4주 뒤 시세와 비교해 서버(`OpinionReviewer`)가 계산합니다. 같은 종목의 같은 의견은 한 주에 한 번만 셉니다. 시장 전체 등락과 액면분할은 보정하지 않습니다.
- 직전 미국 거래일이 휴장이면 아침 예약 브리핑을 건너뜁니다. 버튼으로는 만들 수 있습니다.

### 10.2 투자 코치

투자 성향과 현재 포트폴리오를 바탕으로 여러 번 이어서 질문할 수 있습니다. 최근 메시지 8개를 문맥으로 보냅니다. IRP는 위험자산 비중을 계산해 68% 이상이면 한도(70%)에 가깝다고 알립니다.

코치에게는 보유·관심 종목의 시세 기준일, 등락, PER·PBR, 시장 대비 성과, 수급과 최근 뉴스 제목을 함께 보냅니다. 뉴스는 질문에 나온 종목을 먼저 찾습니다.

코치 답변은 GPT(`gpt-6.2-sol`)가 맡고, 나머지 AI 기능은 Gemini가 맡습니다. `OPENAI_API_KEY`가 없으면 Gemini가 답변합니다. 키가 있는데 GPT 호출이 실패하면 Gemini로 넘기지 않고 실패 이유를 보여 줍니다.

**Gemini 무료·유료 구분**

- `GEMINI_FREE_API_KEY`(결제를 연결하지 않은 Google 프로젝트의 키)가 있으면 아침 미국 증시 브리핑을 무료 키로 먼저 만들고, 실패하면 유료 키로 다시 만듭니다.
- 무료 등급에 보낸 내용은 Google 제품 개선에 쓰입니다. 그래서 이때는 평단·수익률·비중, 투자 성향, 퇴직연금 위험 비중, 관심종목 메모, 다른 브리핑의 내용을 빼고 종목명과 시장 데이터만 보냅니다.
- 오후 브리핑, 주간·종합 리포트, 잔고 캡처는 항상 유료 키(`GEMINI_API_KEY`)를 씁니다.

**AI별 월 예산** (Gemini $1.60, GPT $0.65. 선불 크레딧 약 $5와 $2를 3개월로 나눈 값. `GEMINI_MONTHLY_BUDGET_USD`, `OPENAI_MONTHLY_BUDGET_USD`로 변경)

- 호출이 끝날 때마다 토큰 수와 추정 비용을 `portfolio_ai_usage`에 기록합니다. 기준은 KST 월 1일입니다.
- 80%와 100%에 닿을 때 Discord로 한 번씩 알립니다. 화면에는 설정 > AI 상태에 금액 없이 상태만 표시합니다.
- 80%를 넘으면 저렴한 모델(`gpt-6-luna`, Gemini Flash Lite)로 바꾸고, 100%가 되면 다음 달까지 그 AI의 유료 호출을 멈춥니다. 무료 키 호출은 계속됩니다.
- 단가는 `AiUsageService.rateOf`에 있으며 가격이 바뀌면 직접 고칩니다. 모르는 모델은 비싼 단가로 계산합니다.
- 시간 초과로 끊긴 호출은 기록되지 않지만 청구될 수 있습니다. 실제 상한은 자동 충전을 끈 선불 크레딧입니다.

### 10.3 외부로 보내는 데이터

| 대상 | 보내는 것 | 보내지 않는 것 |
|---|---|---|
| Gemini | 종목·수량·평단·평가금액·손익, 순자산, 계좌 **유형별** 금액, 투자 성향과 목표, 관심종목 메모, 소유자가 올린 잔고 캡처, 일정으로 나누려고 붙여넣은 메모, SEC·DART 공시 원문, 설명을 요청한 종목의 이름과 시세 지표, 미국 경제 지표(FRED 제외). GPT 키가 없을 때는 코치 질문도 | 계좌명, 기관명, 계좌번호, API 키 (캡처에 보이는 내용은 예외) |
| OpenAI | 코치 질문과 최근 대화, 종목·수량·평단·평가금액·손익, 순자산, 계좌 **유형별** 금액, 투자 성향과 목표. `store: false`로 요청하며, OpenAI의 악용 감시 기록은 최대 30일 남을 수 있음 | 계좌명, 기관명, 계좌번호, API 키, 잔고 캡처 |
| Discord | 평일 브리핑의 호재·악재와 종목 설명, 3줄 요약, 보유·관심 종목 진단, 보유 종목의 시세 지표와 수익률 구성(퍼센트), 추천 행동, 주간·종합 리포트의 요약과 **순자산**, 알림 종목과 조건, 공유를 누른 코치 답변, 종목 일정과 체크리스트, 공시 요약과 **보유 수량·비중** | API 키 |
| KIS · Toss | 조회할 종목코드 | 보유 수량, 금액 |
| SEC · 회사 IR 사이트 | 조회할 종목코드나 회사 번호, 프로그램 이름. SEC에는 `SEC_USER_AGENT`에 직접 넣은 연락처도 | 보유 여부, 수량, 금액 |
| OpenDART | API 키, 조회할 회사의 고유번호와 공시 접수번호 | 보유 여부, 수량, 금액 |
| FRED | API 키, 지표 이름 | 종목, 보유 수량, 금액 |
| 뉴욕 연방준비은행 · 미국 재무부 · 미국 노동통계국 | 지표 이름과 기간 | 종목, 보유 수량, 금액 |
| Alpha Vantage | API 키. 전체 달력을 한 번에 받으므로 종목코드도 보내지 않음 | 종목코드, 보유 수량, 금액 |

투자 목표, 관심종목 메모, 코치 질문은 **입력한 문장 그대로** Gemini나 OpenAI로 전송됩니다. 계좌번호 같은 개인정보를 적지 않습니다. 잔고 캡처도 가리지 않은 부분은 그대로 전송되므로 이름과 계좌번호를 가리거나 잘라낸 뒤 올립니다.

### 10.4 Discord 알림

- 채널: 시장 조사 리포트, 종목 일정·공시, 그 밖의 모든 알림(내 주식)으로 나뉩니다. 앞의 두 채널은 주소가 비어 있으면 내 주식 채널로 보냅니다. 테스트 알림은 연결된 모든 채널로 갑니다.
- 규칙: 가격 이상·이하, 하루 등락률, 수익률 이상·이하. 종목을 지정하지 않으면 전체 종목에 적용합니다.
- 같은 규칙은 기본 240분 동안 다시 울리지 않으며, 전체 종목 규칙은 종목마다 따로 셉니다. 한 번만 울리는 규칙도 만들 수 있습니다.
- 대기 시간은 발송에 성공했거나 밤사이 알림으로 보류했을 때 시작합니다.
- 한 메시지에 다 담지 못하면 "(1/2)", "(2/2)"로 나눠 보냅니다. Discord가 잠시 기다리라고 응답하면 그만큼 기다렸다가 이어서 보냅니다.
- 예약된 시세 수집이 시장(국내·미국)별로 3회 연속 전부 실패하면 한 번, 복구되면 한 번 알립니다. 방해금지 시간에는 아침까지 미룹니다. 일부 종목만 실패한 경우는 알리지 않습니다.
- 방해금지 시간은 자정~07:00 KST이고 주말에는 09:30까지입니다. 미국 장이 열린 직후(겨울 23:30, 여름 22:30)는 바로 알립니다. 자정 이후의 미국 정규장은 여기에 들어가므로, 이때 조건에 도달한 종목은 발송 기록에 보류로 남겼다가 아침 07:05(주말 09:35)에 도달 시각과 함께 1건으로 보냅니다. 밤에는 규칙의 대기 시간이 짧아도 최소 240분을 적용합니다. 화면에서 직접 요청한 종합 리포트는 이 시간에도 보냅니다. 웹훅 주소는 오류 기록에서 가립니다.
- **보유 종목의 큰 움직임:** 보유 종목(ETF 포함)이 하루 10% 이상 움직이면 이유가 알려졌는지, 방해금지 시간인지와 관계없이 바로 보냅니다. 종목과 방향마다 장 하루에 한 번입니다. 장이 열리고 5분 동안은 전날 등락률이 남아 있을 수 있어 보내지 않습니다. 종목 알림을 끈 종목은 보내지 않습니다.
- **오늘 밤 미국 일정:** 보유·관심 미국 종목에 그날 일정이 있으면 21:00에 보냅니다.
- **종목 일정:** 07:30(주말 09:30)에 바뀐 일정, 오늘·내일·7일 뒤 일정, 7일 넘게 날짜를 못 찾은 종목, 하루 넘게 자료를 못 가져온 종목을 1건으로 보냅니다. 가까운 날짜부터 나오고, 이모지는 메시지 제목에만 씁니다.
- **공시:** 긴급은 방해금지 시간에도 바로 보냅니다. 중요는 낮에는 10분 안에, 밤에는 아침 07:05(주말 09:35)에 모아 보냅니다. 참고는 화면에만 남깁니다. 요약에 실패하면 제목과 원문 링크만 보냅니다.
- **이유를 모르는 큰 움직임:** 하루 5% 이상 움직였는데 알려진 일정이나 최근 36시간의 중요한 공시가 없으면 관련 뉴스와 함께 종목마다 하루 한 번 보냅니다. 밤에는 07:05로 미룹니다.
