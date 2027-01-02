import { fetchBlob, fetchJson, sendRequest } from "./apiClient";

export type ExportKind = "analysis" | "portfolio" | "prices";

export type AccountType =
  | "BROKERAGE"
  | "ISA"
  | "PENSION_SAVINGS"
  | "IRP"
  | "BANK"
  | "CMA"
  | "TIME_DEPOSIT"
  | "INSTALLMENT_SAVINGS"
  | "INSURANCE"
  | "LOAN";
export type RepaymentType = "EQUAL_PAYMENT" | "EQUAL_PRINCIPAL" | "BULLET";
export type IsaBenefitType = "GENERAL" | "LOW_INCOME";
export type TransactionType =
  | "OPENING"
  | "DEPOSIT"
  | "WITHDRAW"
  | "TRANSFER_IN"
  | "TRANSFER_OUT"
  | "BUY"
  | "SELL"
  | "DIVIDEND"
  | "INTEREST"
  | "FEE"
  | "TAX"
  | "LOAN_DRAW"
  | "LOAN_REPAY";
export type Market = "KRX" | "NASDAQ" | "NYSE" | "AMEX";
export type InstrumentType = "ETF" | "STOCK";
export type AssetClass = "EQUITY" | "BOND" | "COMMODITY" | "REIT" | "CASH_LIKE" | "MIXED";
export type Region = "KR" | "US" | "GLOBAL" | "DM" | "EM" | "CN" | "JP" | "OTHER";
export type TaxType = "DOMESTIC_EQUITY_ETF" | "OTHER_ETF" | "DOMESTIC_STOCK" | "FOREIGN_STOCK";
export type PriceSource = "KIS" | "MANUAL";
export type AssetGroup = "CASH_EQUIVALENT" | "INVESTMENT" | "PENSION_INSURANCE" | "LIABILITY";

export type AccountInput = {
  name: string;
  institution: string;
  accountType: AccountType;
  accountNumberLast4: string | null;
  interestRate: number | null;
  monthlyPayment: number | null;
  repaymentType: RepaymentType | null;
  isaBenefitType?: IsaBenefitType | null;
  openedAt: string | null;
  maturityDate: string | null;
  closedAt: string | null;
  displayOrder: number | null;
  memo: string | null;
};
export type Account = AccountInput & { id: number; investment: boolean; displayOrder: number };

export type Valuation = { id: number; accountId: number; valuationDate: string; amount: number; memo: string | null };

export type InstrumentInput = {
  symbol: string;
  name: string;
  market: Market;
  instrumentType: InstrumentType;
  underlyingAssetClass: AssetClass;
  exposureRegion: Region;
  fxHedged: boolean;
  taxType: TaxType;
  priceSource: PriceSource;
  active: boolean;
  watched?: boolean;
  watchMemo?: string | null;
};
export type Instrument = InstrumentInput & {
  id: number;
  tradingCurrency: string;
  watched: boolean;
  watchMemo: string | null;
};

export type TransactionInput = {
  accountId: number;
  type: TransactionType;
  tradeDate: string;
  instrumentId: number | null;
  quantity: number | null;
  price: number | null;
  fxRate: number | null;
  amount: number | null;
  fee: number | null;
  tax: number | null;
  memo: string | null;
  useLatestPrice?: boolean;
  /** USD: amount, fee and tax are dollars and the dollar cash moves. */
  currency?: Currency | null;
};
export type Currency = "KRW" | "USD";
export type Transaction = TransactionInput & {
  id: number;
  amount: number;
  /** Dollars that moved; amount, fee and tax are then won at fxRate. */
  amountUsd?: number | null;
  fee: number;
  tax: number;
  transferGroupId: string | null;
  editable: boolean;
};
/** What the AI read from one broker-app screenshot; unread values are null. */
export type ParsedHolding = {
  name: string;
  code: string | null;
  quantity: number | null;
  avgPrice: number | null;
  currentPrice: number | null;
  currency: "KRW" | "USD";
};
export type HoldingsPreviewLine = {
  instrumentId: number;
  change: "NEW" | "INCREASED" | "DECREASED" | "MISSING" | "SAME";
  ledgerQuantity: number;
  screenQuantity: number;
  type: "OPENING" | "BUY" | "SELL" | null;
  quantity: number | null;
  price: number | null;
  fxRate: number | null;
  note: string | null;
};
export type HoldingsPreview = {
  ledgerVersion: string;
  firstImport: boolean;
  ledgerCash: number;
  lines: HoldingsPreviewLine[];
};
export type TransactionPage = { items: Transaction[]; page: number; size: number; totalElements: number };
export type TransactionCsvFile = { filename: string; content: string };
export type TransactionCsvImport = {
  newRows: number;
  duplicateRows: number;
  rows: {
    line: number;
    tradeDate: string;
    account: string;
    type: string;
    instrument: string | null;
    amount: string;
    toAccount: string | null;
    duplicate: boolean;
  }[];
};
export type ExchangeInput = { accountId: number; tradeDate: string; toUsd: boolean; amountUsd: number; amountKrw: number | null; memo: string | null };
export type LedgerBalances = {
  balances: { accountId: number; cashKrw: number | null; cashUsd: number | null }[];
  usdRate: number | null;
};
export type TransferInput = { fromAccountId: number; toAccountId: number; tradeDate: string; amount: number; memo: string | null; currency: Currency; fxRate: number | null };

export type Holding = {
  instrumentId: number;
  symbol: string;
  name: string;
  market: Market;
  tradingCurrency: string;
  accountId: number;
  accountName: string;
  quantity: number;
  avgPriceLocal: number;
  closePrice: number;
  priceDate: string | null;
  priceStale: boolean;
  priceSource: "KIS" | "MANUAL" | null;
  priceCollectedAt: string | null;
  marketValueKrw: number;
  costKrw: number;
  unrealizedProfit: number;
  returnRate: number | null;
  priceEffect: number | null;
  fxEffect: number | null;
  weightPercent: number | null;
  periodChangeKrw?: number | null;
  periodReturnRate?: number | null;
  /** 1D only. lastSessionKrw is set when periodChangeKrw no longer covers this stock's last market day. */
  dayChange?: { label: string; lastSessionKrw: number | null; lastSessionRate: number | null; sinceLabel: string | null } | null;
};
export type ExposureItem = { key: string; amount: number; weightPercent: number | null };
export type HistoryRange = "1M" | "3M" | "6M" | "1Y" | "ALL";
export type AttributionPeriod = "1D" | "1W" | "1M" | "1Y";
export type HoldingContribution = {
  instrumentId: number;
  symbol: string;
  name: string;
  quantity: number;
  accountCount: number;
  startValueKrw: number;
  endValueKrw: number;
  contributionKrw: number;
  returnRate: number | null;
  priceDate?: string | null;
  lastSessionKrw?: number | null;
  lastSessionRate?: number | null;
};
export type AccountContribution = {
  accountId: number;
  accountName: string;
  accountType: AccountType;
  startValueKrw: number;
  endValueKrw: number;
  netFlowKrw: number;
  investmentGainKrw: number;
  incomeGainKrw: number;
  returnRate: number | null;
};
export type PeriodAttribution = {
  period: AttributionPeriod;
  periodLabel: string;
  baseDate: string;
  asOfDate: string;
  trackingStartDate: string | null;
  clampedToTrackingStart: boolean;
  currentPeriod: boolean;
  prevAsOf: string | null;
  nextAsOf: string | null;
  baseNetWorth: number;
  endNetWorth: number;
  netWorthChange: number;
  netContribution: number;
  marketGain: number;
  incomeGain: number;
  investmentGain: number;
  boughtAmount: number;
  soldAmount: number;
  cashFxGain?: number;
  returnRate: number | null;
  holdings: HoldingContribution[];
  accounts: AccountContribution[];
  /** Set while the new month or year has had no market day yet and the finished one is shown. */
  sessionNotice?: string | null;
};
export type PeriodChange = {
  baseDate: string;
  netWorthChange: number;
  investmentChange: number;
  netContribution: number;
  investmentGain: number;
};
export type CashflowSummary = {
  yearTotalNetKrw: number;
  yearDividendKrw: number;
  yearInterestKrw: number;
  yearTotalTaxKrw: number;
  yearMonthlyAverageKrw: number;
  prevYearTotalNetKrw: number;
  yearOverYearPct: number | null;
  allTimeTotalNetKrw: number;
  yearEventCount: number;
};
export type MonthlyCashflow = {
  month: number;
  dividendKrw: number;
  interestKrw: number;
  taxKrw: number;
  totalNetKrw: number;
};
export type InstrumentCashflow = {
  instrumentId: number;
  symbol: string;
  name: string;
  totalNetKrw: number;
  totalTaxKrw: number;
  paymentCount: number;
  weightPct: number | null;
};
export type AccountCashflow = {
  accountId: number;
  accountName: string;
  accountType: AccountType;
  dividendKrw: number;
  interestKrw: number;
  totalNetKrw: number;
};
export type IsaTaxSummary = {
  accountId: number;
  accountName: string;
  benefitType: IsaBenefitType;
  taxFreeLimitKrw: number;
  taxableDividendInterestKrw: number;
  taxableEtfRealizedKrw: number;
  netTaxableProfitKrw: number;
  remainingTaxFreeKrw: number;
  taxFreeUsedPct: number;
  estimatedTaxSavedKrw: number;
  annualContributionKrw: number;
  annualContributionLimitKrw: number;
  totalContributionKrw: number;
  totalContributionLimitKrw: number;
  openedAt: string | null;
  mandatoryMaturityDate: string | null;
  daysUntilMandatoryMaturity: number | null;
};
export type CashflowResponse = {
  year: number;
  availableYears: number[];
  summary: CashflowSummary;
  monthly: MonthlyCashflow[];
  byInstrument: InstrumentCashflow[];
  byAccount: AccountCashflow[];
  isa: IsaTaxSummary | null;
};

export type Dashboard = {
  summary: {
    totalAssets: number;
    totalLiabilities: number;
    netWorth: number;
    monthOverMonthChange: number | null;
    monthOverMonthRate: number | null;
    dayChange: PeriodChange | null;
    monthChange: PeriodChange | null;
  };
  performance: {
    xirr: number | null;
    xirrAnnualized: boolean | null;
    since: string | null;
    twr: number | null;
    twrSince: string | null;
    unrealizedProfit: number;
    realizedProfit: number;
    dividendIncome: number;
    netContribution: number;
  };
  attribution?: PeriodAttribution | null;
  allocation: { group: AssetGroup; amount: number; weightPercent: number | null }[];
  exposure: Record<"byRegion" | "byCurrency" | "byAssetClass", ExposureItem[]>;
  history: { date: string; totalAssets: number; totalLiabilities: number; netWorth: number }[];
  holdings: Holding[];
  accounts: { id: number; name: string; institution: string; accountType: AccountType; group: AssetGroup; valueKrw: number }[];
  upcomingMaturities: {
    accountId: number;
    name: string;
    accountType: AccountType;
    maturityDate: string;
    daysLeft: number;
    expectedInterestAfterTax: number | null;
  }[];
  /** Missing until the server that knows it is live. */
  cash?: { accountId: number; accountName: string; krw: number; usd: number; usdKrw: number }[];
  soldStocks?: {
    instrumentId: number;
    symbol: string;
    name: string;
    lastSoldOn: string;
    quantity: number;
    realizedProfit: number;
    dividends: number;
  }[];
  freshness: {
    oldestPriceDate: string | null;
    latestPriceDate: string | null;
    staleHoldings: number;
    latestCollectedAt: string | null;
    fxRates: { currency: string; rateToKrw: number; rateDate: string }[];
  };
  calculatedAt: string;
};
export type SourceStatus = { configured: boolean; lastRunAt: string | null; lastResult: string | null };
export type Integrations = {
  kis: SourceStatus;
  kexim: SourceStatus;
  toss?: SourceStatus | null;
  gemini?: SourceStatus | null;
  openai?: SourceStatus | null;
  discord?: SourceStatus | null;
  aiStatus?: { gemini: AiState; openai: AiState } | null;
};
export type AiState = "OK" | "LOW" | "STOPPED";
export type PriceSyncScope = "ALL" | "KR" | "US";
export type SyncFailure = { instrumentId: number; symbol: string; name: string; reason: string };
export type PriceSyncResult = {
  scope: PriceSyncScope;
  targetCount: number;
  savedCount: number;
  skippedManualCount: number;
  failedCount: number;
  timedOut: boolean;
  failures: SyncFailure[];
  syncedAt: string;
};
export type PriceBackfillResult = {
  lookbackDays: number;
  checkedInstruments: number;
  backfilledInstruments: number;
  savedPriceRows: number;
  skippedExistingRows: number;
  failedCount: number;
  timedOut: boolean;
  failures: SyncFailure[];
  syncedAt: string;
};
export type FxSyncResult = {
  rateDate: string | null;
  targetCount: number;
  savedCount: number;
  skippedManualCount: number;
  message: string;
  syncedAt: string;
};

export type CandleMetrics = {
  latestClose: number | null;
  return1dPct: number | null;
  return5dPct: number | null;
  return20dPct: number | null;
  return60dPct: number | null;
  ma20: number | null;
  ma20DisparityPct: number | null;
  high60d: number | null;
  low60d: number | null;
  drawdownFromHigh60dPct: number | null;
  volumeRatio20d: number | null;
};
export type InvestorFlow = {
  date: string | null;
  foreignerNetBuy: number | null;
  institutionNetBuy: number | null;
  individualNetBuy: number | null;
};
export type CandlePoint = {
  date: string;
  open: number;
  high: number;
  low: number;
  close: number;
  volume: number | null;
};
/** avgPriceAfter covers all accounts; null once everything is sold. */
export type TradeRecord = {
  id: number;
  date: string;
  type: "OPENING" | "BUY" | "SELL";
  accountId: number;
  quantity: number;
  price: number;
  quantityAfter: number;
  avgPriceAfter: number | null;
  memo: string | null;
};
export type InsightRange = "3M" | "6M" | "1Y" | "ALL";
export type InstrumentInsight = {
  instrumentId: number;
  symbol: string;
  name: string;
  market: Market;
  tradingCurrency: string;
  source: "TOSS" | "STORED_PRICES" | string;
  range?: InsightRange;
  holdingQuantity: number | null;
  avgBuyPriceLocal: number | null;
  returnFromAvgPct: number | null;
  periodReturnPct?: number | null;
  periodHigh?: number | null;
  periodLow?: number | null;
  metrics: CandleMetrics | null;
  warnings: string[];
  investorFlow: InvestorFlow | null;
  candles: CandlePoint[];
  /** Newest first. Missing while the backend is still on the previous version. */
  trades?: TradeRecord[];
  /** The figures written out for reading. Missing while the backend is still on the previous version. */
  facts?: ReportFact[];
  fetchedAt: string;
};

export type AlertRuleType =
  | "PRICE_ABOVE"
  | "PRICE_BELOW"
  | "DAILY_CHANGE_PCT"
  | "RETURN_RATE_ABOVE"
  | "RETURN_RATE_BELOW";
export type AlertRuleInput = {
  instrumentId: number | null;
  ruleType: AlertRuleType;
  thresholdValue: number;
  oneShot: boolean;
  cooldownMinutes: number;
  enabled: boolean;
  memo: string | null;
};
export type AlertRule = AlertRuleInput & {
  id: number;
  instrumentSymbol: string | null;
  instrumentName: string | null;
  lastTriggeredAt: string | null;
};
export type NotificationLog = {
  id: number;
  channel: "DISCORD";
  eventType: string;
  alertRuleId: number | null;
  reportId: number | null;
  title: string;
  bodyPreview: string | null;
  status: "SENT" | "FAILED" | "SUPPRESSED";
  errorMessage: string | null;
  sentAt: string;
};

export type ReportType = "MORNING_BRIEF" | "DAILY_BRIEF" | "WEEKLY" | "ON_DEMAND";
export type AiReportCategory = "ALL" | "US" | "KR" | "WEEKLY";
export type ReportStatus = "GENERATING" | "READY" | "FAILED";
export type ReportDataSource = "TOSS_AND_KIS" | "KIS_ONLY";
export type WatchlistSignal = {
  symbol: string;
  name: string;
  stance: string;
  summary: string;
  actionNote?: string | null;
};
export type MarketSpotlight = {
  symbol: string;
  name: string;
  sector: string;
  sentiment?: string | null;
  changeSummary: string;
  whyHot: string;
  relationToMe?: string | null;
  sources?: ReportSource[] | null;
};
/** url is null for market quotes used as evidence. */
export type ReportSource = { publisher: string; title: string; url: string | null; publishedAt: string | null };
/** How prices moved some weeks after the coach's opinions. */
export type OpinionResult = { positive: boolean; weeks: number; count: number; matched: number; averageChangePct: number };
/** The market the AI researched, or the owner's own stocks. */
export type ReportGroup = "MARKET" | "MINE";
export type ReportFact = { label: string; value: string };
export type ReportSection = { id: string; title: string; group?: ReportGroup | null; items: { name: string; facts: ReportFact[] }[] };
export type StructuredReportContent = {
  headline: string;
  overallSummary: string;
  marketContext: string;
  ongoingContextSummary?: string | null;
  finalEasySummary?: string | null;
  riskAlerts: { severity: string; sentiment?: string | null; title: string; detail: string; sources?: ReportSource[] | null }[];
  holdingAnalyses: { symbol: string; name: string; stance: string; summary: string; watchPoint: string }[];
  watchlistSignals?: WatchlistSignal[];
  marketSpotlights?: MarketSpotlight[];
  actionChecklist: string[];
  removedCount?: number | null;
  opinionResults?: OpinionResult[] | null;
  /** The owner's account and stocks; missing on older reports. */
  mySummary?: string | null;
  /** Topics the server fills in. Each one gets its own tab. */
  sections?: ReportSection[] | null;
  directionalBriefings?: {
    tradingDate: string;
    bullish: BriefingSide;
    bearish: BriefingSide;
  } | null;
};

export type BriefingSide = {
  model: string | null;
  errorMessage: string | null;
  items: {
    symbol: string;
    name: string;
    changePct: number;
    priceSource: string;
    comparisonName: string | null;
    comparisonPct: number | null;
    event: string | null;
    explanation: string;
    watchPoint: string | null;
    sources: { publisher: string; title: string; url: string | null; publishedAt: string }[];
  }[];
};

export type EconomyIndicator = {
  name: string;
  unit: string;
  meaning: string;
  monthly: boolean;
  value: number | null;
  previous: number | null;
  yearAgo: number | null;
  date: string | null;
  /** The past year, oldest first. */
  history: { date: string; value: number }[];
};
export type Commentary = {
  summary: string;
  comments: { label: string; value: string; comment: string }[];
  writtenAt: string;
};
export type StockJudgement = {
  summary: string;
  priceLevel: string;
  priceReasons: string[];
  riskLevel: string;
  riskReasons: string[];
  watch: string;
  /** Exactly what the AI was given. */
  facts?: ReportFact[];
  priceDate?: string | null;
  writtenAt: string;
};
export type EconomyResponse = {
  indicators: EconomyIndicator[];
  releases: { name: string; date: string }[];
  /** When the Fed next announces its rate. */
  nextRateDecision: string | null;
};
export type RadarQuoteItem = {
  symbol: string;
  name: string;
  sector: string;
  market: Market;
  tradingCurrency: string;
  price: number;
  dailyChangePct: number | null;
  tradingValue: number | null;
  held: boolean;
  watched: boolean;
  instrumentId: number | null;
};
export type WatchlistItem = {
  instrumentId: number;
  symbol: string;
  name: string;
  market: Market;
  tradingCurrency: string;
  closePrice: number | null;
  dailyChangePct: number | null;
  priceDate: string | null;
  held: boolean;
  watchMemo: string | null;
  activeAlertCount: number;
};
export type QuickWatchInput = Partial<Pick<InstrumentInput, "exposureRegion" | "underlyingAssetClass" | "fxHedged" | "taxType">> & {
  symbol: string;
  name: string;
  market: Market;
  instrumentType?: InstrumentType;
  watchMemo?: string | null;
};
export type MarketRadarResponse = {
  kisConfigured: boolean;
  usBenchmarks: RadarQuoteItem[];
  usSectorLeaders: RadarQuoteItem[];
  usTopTraded: RadarQuoteItem[];
  krBenchmarks: RadarQuoteItem[];
  krSectorLeaders: RadarQuoteItem[];
  krTopTraded: RadarQuoteItem[];
  watchlist: WatchlistItem[];
  fetchedAt: string;
};
export type AiReportSummary = {
  id: number;
  reportDate: string;
  reportType: ReportType;
  status: ReportStatus;
  modelName: string;
  marketDataSource: ReportDataSource;
  headline: string | null;
  errorMessage: string | null;
  createdAt: string;
  completedAt: string | null;
};
export type AiReportPage = {
  items: AiReportSummary[];
  page: number;
  size: number;
  totalElements: number;
  totalPages: number;
  hasNext: boolean;
  categoryCounts: Record<AiReportCategory, number>;
};
export type AiReportDetail = AiReportSummary & {
  content: StructuredReportContent | null;
};

export type InvestorHorizon = "SHORT" | "MEDIUM" | "LONG";
export type RiskTolerance = "CONSERVATIVE" | "BALANCED" | "AGGRESSIVE";
export type AdvisorContextSummary = {
  netWorthKrw: number;
  usExposurePct: number | null;
  dcTotalKrw: number;
  dcRiskAssetPct: number | null;
  dcSafeAssetPct: number | null;
  dcRiskLimitWarning: boolean;
  topHoldingName: string | null;
  topHoldingWeightPct: number | null;
};
export type InvestorProfileInput = {
  monthlyContributionKrw: number;
  horizon: InvestorHorizon;
  riskTolerance: RiskTolerance;
  investmentGoal: string | null;
};
export type InvestorProfile = InvestorProfileInput & {
  contextSummary: AdvisorContextSummary;
};
export type AdvisorThreadSummary = {
  id: number;
  title: string;
  updatedAt: string;
};
export type AdvisorMessage = {
  id: number;
  role: "USER" | "ASSISTANT";
  status: "READY" | "GENERATING" | "FAILED";
  contentMarkdown: string;
  modelName: string | null;
  errorMessage: string | null;
  createdAt: string;
};
export type AdvisorThreadDetail = {
  id: number;
  title: string;
  messages: AdvisorMessage[];
  updatedAt: string;
};

/** No dateFrom means it can be checked at any time. checklist: one item per line, "[x] " in front when finished. */
export type StockEventInput = {
  title: string;
  dateFrom: string | null;
  dateTo: string | null;
  confirmed: boolean;
  checklist: string | null;
  muted: boolean;
  done: boolean;
};
export type StockEvent = {
  id: number;
  instrumentId: number;
  stockName: string;
  type: "EARNINGS" | "DIVIDEND" | "MEETING" | "COMPANY" | "CUSTOM";
  title: string;
  dateFrom: string | null;
  dateTo: string | null;
  status: "CONFIRMED" | "LIKELY" | "ESTIMATED" | "UNKNOWN" | "OVERDUE" | "DONE";
  source: string | null;
  sourceUrl: string | null;
  checklist: string | null;
  muted: boolean;
  automatic: boolean;
};
export type StockFiling = {
  id: number;
  form: string;
  level: "URGENT" | "IMPORTANT" | "REFERENCE";
  title: string;
  summary: string | null;
  url: string;
  filedAt: string;
};
export type SourceCheck = { name: string; state: "OK" | "FAILED" | "WAITING" | "OFF"; okAt: string | null; note: string | null };
export type ReminderSettings = { alertsEnabled: boolean; remindWeek: boolean; remindDay: boolean };
export type StockEvents = {
  tracked: boolean;
  sectors: string | null;
  settings: ReminderSettings | null;
  sources: SourceCheck[];
  events: StockEvent[];
  filings: StockFiling[];
};
export type StockEventOverview = {
  events: StockEvent[];
  stocks: { instrumentId: number; stockName: string; sources: SourceCheck[] }[];
};

function json(method: "POST" | "PUT", body: unknown): RequestInit {
  return { method, headers: { "Content-Type": "application/json" }, body: JSON.stringify(body) };
}

export const portfolioApi = {
  getAccounts: () => fetchJson<Account[]>("/portfolio/accounts"),
  createAccount: (input: AccountInput) => fetchJson<Account>("/portfolio/accounts", json("POST", input)),
  updateAccount: (id: number, input: AccountInput) => fetchJson<Account>(`/portfolio/accounts/${id}`, json("PUT", input)),
  getValuations: (accountId: number) => fetchJson<Valuation[]>(`/portfolio/accounts/${accountId}/valuations`),
  saveValuation: (accountId: number, input: { valuationDate: string; amount: number; memo: string | null }) =>
    fetchJson<Valuation>(`/portfolio/accounts/${accountId}/valuations`, json("POST", input)),

  getInstruments: () => fetchJson<Instrument[]>("/portfolio/instruments"),
  createInstrument: (input: InstrumentInput) => fetchJson<Instrument>("/portfolio/instruments", json("POST", input)),
  updateInstrument: (id: number, input: InstrumentInput) =>
    fetchJson<Instrument>(`/portfolio/instruments/${id}`, json("PUT", input)),
  updateInstrumentWatch: (id: number, watched: boolean, watchMemo: string | null = null) =>
    fetchJson<Instrument>(`/portfolio/instruments/${id}/watch`, {
      method: "PATCH",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ watched, watchMemo }),
    }),
  getMarketRadar: (refresh = false) =>
    fetchJson<MarketRadarResponse>(`/portfolio/market-radar?refresh=${refresh}`),
  getEconomy: () => fetchJson<EconomyResponse>("/portfolio/economy"),
  getEconomyComment: () => fetchJson<Commentary>("/portfolio/economy/comment"),
  getInstrumentJudgement: (instrumentId: number) => fetchJson<StockJudgement>(`/portfolio/instruments/${instrumentId}/judgement`),
  getWatchlist: () => fetchJson<WatchlistItem[]>("/portfolio/watchlist"),
  quickAddWatch: (input: QuickWatchInput) =>
    fetchJson<WatchlistItem>("/portfolio/watchlist/quick-add", json("POST", input)),

  getTransactions: (params: { accountId?: number; page?: number; size?: number }) => {
    const query = new URLSearchParams();
    if (params.accountId) query.set("accountId", String(params.accountId));
    query.set("page", String(params.page ?? 0));
    query.set("size", String(params.size ?? 50));
    return fetchJson<TransactionPage>(`/portfolio/transactions?${query}`);
  },
  getTransactionCsvTemplate: () => fetchJson<TransactionCsvFile>("/portfolio/transactions/csv/template"),
  updateTransactionMemo: (id: number, memo: string) =>
    sendRequest(`/portfolio/transactions/${id}/memo`, json("PUT", { memo })),
  exportPdf: (kind: ExportKind) => fetchBlob(`/portfolio/export/${kind}`),
  exportTransactionsCsv: () => fetchJson<TransactionCsvFile>("/portfolio/transactions/csv/export"),
  previewTransactionsCsv: (content: string) =>
    fetchJson<TransactionCsvImport>("/portfolio/transactions/csv/preview", json("POST", { content })),
  importTransactionsCsv: (content: string) =>
    fetchJson<TransactionCsvImport>("/portfolio/transactions/csv/import", json("POST", { content })),
  parseHoldingsImage: (jpegBase64: string) =>
    fetchJson<{ rows: ParsedHolding[]; cash: number | null }>("/portfolio/holdings-import/parse", json("POST", { jpegBase64 })),
  previewHoldingsImport: (input: {
    accountId: number;
    rows: { instrumentId: number; quantity: number; avgPrice: number; currentPrice: number | null }[];
    complete: boolean;
  }) => fetchJson<HoldingsPreview>("/portfolio/holdings-import/preview", json("POST", input)),
  applyHoldingsImport: (input: { accountId: number; ledgerVersion: string; transactions: TransactionInput[] }) =>
    fetchJson<{ saved: number }>("/portfolio/holdings-import/apply", json("POST", input)),
  createTransaction: (input: TransactionInput) => fetchJson<Transaction>("/portfolio/transactions", json("POST", input)),
  updateTransaction: (id: number, input: TransactionInput) =>
    fetchJson<Transaction>(`/portfolio/transactions/${id}`, json("PUT", input)),
  deleteTransaction: (id: number) => sendRequest(`/portfolio/transactions/${id}`, { method: "DELETE" }),
  createTransfer: (input: TransferInput) => fetchJson<Transaction[]>("/portfolio/transfers", json("POST", input)),

  createExchange: (input: ExchangeInput) => fetchJson<Transaction[]>("/portfolio/exchanges", json("POST", input)),
  getLedgerBalances: () => fetchJson<LedgerBalances>("/portfolio/holdings"),

  getDashboard: (range = "1Y", period: AttributionPeriod = "1D") =>
    fetchJson<Dashboard>(`/portfolio/dashboard?range=${range}&period=${period}`),
  getAttribution: (period: AttributionPeriod, asOf?: string) => {
    const query = new URLSearchParams({ period });
    if (asOf) query.set("asOf", asOf);
    return fetchJson<PeriodAttribution>(`/portfolio/dashboard/attribution?${query}`);
  },
  getCashflow: (year?: number) => {
    const suffix = year != null ? `?year=${year}` : "";
    return fetchJson<CashflowResponse>(`/portfolio/cashflow${suffix}`);
  },
  savePrices: (date: string, items: { instrumentId: number; closePrice: number }[]) =>
    sendRequest("/portfolio/prices", json("PUT", { date, items })),
  saveFxRates: (date: string, items: { currency: string; rateToKrw: number }[]) =>
    sendRequest("/portfolio/fx-rates", json("PUT", { date, items })),
  syncPrices: (scope: PriceSyncScope = "ALL", force = false) =>
    fetchJson<PriceSyncResult>(`/portfolio/prices/sync?scope=${scope}&force=${force}`, { method: "POST" }),
  backfillPrices: (days = 30) =>
    fetchJson<PriceBackfillResult>(`/portfolio/prices/backfill?days=${days}`, { method: "POST" }),
  syncFxRates: (force = false) =>
    fetchJson<FxSyncResult>(`/portfolio/fx-rates/sync?force=${force}`, { method: "POST" }),
  captureSnapshot: () => fetchJson<{ snapshotDate: string; netWorth: number }>("/portfolio/snapshots", { method: "POST" }),
  getIntegrations: () => fetchJson<Integrations>("/portfolio/integrations"),

  getInstrumentInsight: (instrumentId: number, range: InsightRange = "3M") =>
    fetchJson<InstrumentInsight>(`/portfolio/instruments/${instrumentId}/insight?range=${range}`),

  getStockEventOverview: () => fetchJson<StockEventOverview>("/portfolio/stock-events"),
  getStockEvents: (instrumentId: number) => fetchJson<StockEvents>(`/portfolio/instruments/${instrumentId}/events`),
  addStockEvents: (instrumentId: number, events: StockEventInput[]) =>
    sendRequest(`/portfolio/instruments/${instrumentId}/events`, json("POST", { events })),
  parseStockEvents: (instrumentId: number, text: string) =>
    fetchJson<StockEventInput[]>(`/portfolio/instruments/${instrumentId}/events/parse`, json("POST", { text })),
  updateStockEvent: (id: number, input: StockEventInput) => sendRequest(`/portfolio/stock-events/${id}`, json("PUT", input)),
  deleteStockEvent: (id: number) => sendRequest(`/portfolio/stock-events/${id}`, { method: "DELETE" }),
  updateReminderSettings: (instrumentId: number, input: ReminderSettings) =>
    sendRequest(`/portfolio/instruments/${instrumentId}/event-settings`, json("PUT", input)),

  getAlerts: () => fetchJson<AlertRule[]>("/portfolio/alerts"),
  createAlert: (input: AlertRuleInput) => fetchJson<AlertRule>("/portfolio/alerts", json("POST", input)),
  updateAlert: (id: number, input: AlertRuleInput) => fetchJson<AlertRule>(`/portfolio/alerts/${id}`, json("PUT", input)),
  deleteAlert: (id: number) => sendRequest(`/portfolio/alerts/${id}`, { method: "DELETE" }),
  getNotificationLogs: () => fetchJson<NotificationLog[]>("/portfolio/notifications/logs"),
  sendTestNotification: () => fetchJson<NotificationLog>("/portfolio/notifications/test", { method: "POST" }),

  getAiReports: () => fetchJson<AiReportSummary[]>("/portfolio/reports"),
  getAiReportsPage: (params: {
    category?: AiReportCategory;
    fromDate?: string;
    toDate?: string;
    page?: number;
    size?: number;
  } = {}) => {
    const query = new URLSearchParams();
    query.set("category", params.category ?? "ALL");
    if (params.fromDate) query.set("fromDate", params.fromDate);
    if (params.toDate) query.set("toDate", params.toDate);
    query.set("page", String(params.page ?? 0));
    query.set("size", String(params.size ?? 10));
    return fetchJson<AiReportPage>(`/portfolio/reports/page?${query}`);
  },
  getAiReport: (id: number) => fetchJson<AiReportDetail>(`/portfolio/reports/${id}`),
  generateAiReport: (type: ReportType = "ON_DEMAND", notifyDiscord = false) =>
    fetchJson<AiReportDetail>(`/portfolio/reports/generate?type=${type}&notifyDiscord=${notifyDiscord}`, { method: "POST" }),
  deleteAiReport: (id: number) => sendRequest(`/portfolio/reports/${id}`, { method: "DELETE" }),

  getAdvisorProfile: () => fetchJson<InvestorProfile>("/portfolio/advisor/profile"),
  updateAdvisorProfile: (input: InvestorProfileInput) =>
    fetchJson<InvestorProfile>("/portfolio/advisor/profile", json("PUT", input)),
  getAdvisorThreads: () => fetchJson<AdvisorThreadSummary[]>("/portfolio/advisor/threads"),
  getAdvisorThread: (id: number) => fetchJson<AdvisorThreadDetail>(`/portfolio/advisor/threads/${id}`),
  deleteAdvisorThread: (id: number) => sendRequest(`/portfolio/advisor/threads/${id}`, { method: "DELETE" }),
  askAdvisor: (input: { threadId: number | null; question: string }) =>
    fetchJson<AdvisorThreadDetail>("/portfolio/advisor/ask", json("POST", input)),
  shareAdvisorMessageToDiscord: (messageId: number) =>
    fetchJson<NotificationLog>(`/portfolio/advisor/messages/${messageId}/share-discord`, { method: "POST" }),
};
