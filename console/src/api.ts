export interface Key {
  id: string; team: string; hint: string | null; rateLimitPerMinute: number; defaultRateLimit: boolean;
  createdAt: string; lastUsedAt: string | null; revokedAt: string | null;
}
export interface NewKey { id: string; team: string; key: string }
export interface Team {
  team: string; requests: number; spentUsd: number; budgetUsd: number; defaultBudget: boolean; activeKeys: number;
}
export interface Slot { start: string; answered: number; remembered: number; failed: number }
export interface Provider {
  name: string; hasKey: boolean; circuit: string; answered: number; failures: Record<string, number>;
}
export interface OverviewData {
  hours: number;
  totals: {
    requests: number; answered: number; remembered: number; failed: number;
    costUsd: number; savedUsd: number; modelMs: number | null; cacheMs: number | null;
  };
  traffic: Slot[];
  providers: Provider[];
}
export interface PastRequest {
  id: string; occurredAt: string; team: string; route: string | null; provider: string | null; model: string | null;
  status: number; errorType: string | null; cache: string | null; promptTokens: number; completionTokens: number;
  tokensEstimated: boolean; costUsd: number; savedUsd: number; latencyMs: number; streamed: boolean;
  failedProviders: string[];
}
export interface Page { requests: PastRequest[]; next: string | null }
export interface Demo { enabled: boolean; questionsPerHour: number; maxQuestionLength: number }

/** What came back from asking a question, whether it was answered or refused. */
export interface Answer {
  status: number; headers: Headers; ms: number; text: string | null; error: string | null;
}

export class ApiError extends Error {
  constructor(readonly status: number, message: string) {
    super(message);
  }
}

type Store = Pick<Storage, 'getItem' | 'setItem' | 'removeItem'>;
type Fetch = (path: string, init?: RequestInit) => Promise<Response>;

const SECRET = 'tollgate.secret';
const PLAYGROUND = 'tollgate.playground';
const VISIT = 'tollgate.visit';
const PLAYGROUND_TEAM = 'playground';
const PLAYGROUND_LIMIT = 30;
/** Short answers are quicker to read and use less of the free quota. */
const SHORT_ANSWERS = 'Answer in at most three short sentences of plain text.';

/** Every call to the gateway. The admin secret lives in the tab's session storage and goes nowhere else. */
export class Client {
  /** Shared, so two callers at once make one key and not two. */
  private playgroundKey: Promise<{ id: string; key: string }> | null = null;

  constructor(private readonly store: Store, private readonly http: Fetch, private readonly onSignedOut: () => void) {}

  get signedIn(): boolean {
    return this.store.getItem(SECRET) !== null;
  }

  /** Whether people without the secret may look around. If it can't be read, they may not. */
  async demo(): Promise<Demo | null> {
    try {
      const demo = await this.send('GET', '/demo', null) as Demo;
      return demo.enabled ? demo : null;
    } catch {
      return null;
    }
  }

  async signIn(secret: string): Promise<void> {
    await this.send('GET', '/admin/teams', secret);
    this.store.setItem(SECRET, secret);
  }

  async signOut(): Promise<void> {
    const saved = this.store.getItem(PLAYGROUND);
    try {
      if (saved) await this.send('DELETE', `/admin/keys/${JSON.parse(saved).id}`, this.store.getItem(SECRET));
    } catch {
      // Signing out must always work. The key stays in the list, where it can be turned off.
    }
    this.forget();
  }

  keys = () => this.admin<Key[]>('GET', '/admin/keys');
  teams = () => this.admin<Team[]>('GET', '/admin/teams');
  createKey = (team: string, rateLimitPerMinute: number | null) =>
    this.admin<NewKey>('POST', '/admin/keys', { team, rateLimitPerMinute });
  turnOffKey = (id: string) => this.admin<null>('DELETE', `/admin/keys/${id}`);
  setBudget = (team: string, monthlyUsd: number) =>
    this.admin<unknown>('PUT', `/admin/teams/${encodeURIComponent(team)}/budget`, { monthlyUsd });
  overview = (hours: number, team: string) =>
    this.admin<OverviewData>('GET', `/admin/overview?${query({
      hours: String(hours), team, zone: Intl.DateTimeFormat().resolvedOptions().timeZone,
    })}`);
  requests = (filters: Record<string, string>) => this.admin<Page>('GET', `/admin/requests?${query(filters)}`);

  async models(): Promise<string[]> {
    const response = await this.withPlaygroundKey((key) => this.fetch('GET', '/v1/models', key));
    const body = await read(response);
    if (!response.ok) throw failure(response, body);
    return (body as { data: { id: string }[] }).data.map((model) => model.id);
  }

  /** A visitor's question. The gateway chooses the model and everything else. */
  askAsVisitor = (question: string, useMemory: boolean): Promise<Answer> =>
    this.answer(() => this.fetch('POST', '/demo/ask', null, { question, useMemory, visit: this.visit() }));

  /** Random, and the same until the tab closes. The gateway remembers answers per visit, so visitors never share them. */
  private visit(): string {
    const visit = this.store.getItem(VISIT) ?? crypto.randomUUID();
    this.store.setItem(VISIT, visit);
    return visit;
  }

  async ask(question: string, model: string, useMemory: boolean): Promise<Answer> {
    const body = {
      model,
      messages: [{ role: 'system', content: SHORT_ANSWERS }, { role: 'user', content: question }],
    };
    return this.answer((start) => this.withPlaygroundKey((key) => {
      start();
      return this.fetch('POST', '/v1/chat/completions', key, body, useMemory ? {} : { 'X-Tollgate-Cache': 'off' });
    }));
  }

  /** @param send may call "start" to begin the clock later, so making a key first isn't counted */
  private async answer(send: (start: () => void) => Promise<Response>): Promise<Answer> {
    let started = performance.now();
    const response = await send(() => { started = performance.now(); });
    const content = await read(response);
    const ms = performance.now() - started;
    const common = { status: response.status, headers: response.headers, ms };
    if (!response.ok) return { ...common, text: null, error: failure(response, content).message };
    const text = (content as { choices?: { message?: { content?: string } }[] } | null)?.choices?.[0]?.message?.content;
    return { ...common, text: text ?? '', error: null };
  }

  private async withPlaygroundKey(call: (key: string) => Promise<Response>): Promise<Response> {
    const response = await call((await this.ensurePlaygroundKey()).key);
    if (response.status !== 401) return response;
    // Someone turned the key off. Make a new one and try once more.
    this.store.removeItem(PLAYGROUND);
    this.playgroundKey = null;
    return call((await this.ensurePlaygroundKey()).key);
  }

  private ensurePlaygroundKey(): Promise<{ id: string; key: string }> {
    const saved = this.store.getItem(PLAYGROUND);
    if (saved) return Promise.resolve(JSON.parse(saved));
    this.playgroundKey ??= this.createKey(PLAYGROUND_TEAM, PLAYGROUND_LIMIT).then(({ id, key }) => {
      this.store.setItem(PLAYGROUND, JSON.stringify({ id, key }));
      return { id, key };
    }).finally(() => { this.playgroundKey = null; });
    return this.playgroundKey;
  }

  private async admin<T>(method: string, path: string, body?: unknown): Promise<T> {
    try {
      return await this.send(method, path, this.store.getItem(SECRET), body) as T;
    } catch (error) {
      if (error instanceof ApiError && error.status === 401 && this.signedIn) {
        this.forget();
        this.onSignedOut();
      }
      throw error;
    }
  }

  private async send(method: string, path: string, token: string | null, body?: unknown): Promise<unknown> {
    const response = await this.fetch(method, path, token, body);
    const content = await read(response);
    if (!response.ok) throw failure(response, content);
    return content;
  }

  private async fetch(method: string, path: string, token: string | null, body?: unknown,
                      headers: Record<string, string> = {}): Promise<Response> {
    try {
      return await this.http(path, {
        method,
        headers: {
          ...(token === null ? {} : { Authorization: `Bearer ${token}` }), ...(body === undefined ? {} : { 'Content-Type': 'application/json' }), ...headers,
        },
        ...(body === undefined ? {} : { body: JSON.stringify(body) }),
      });
    } catch {
      throw new ApiError(0, "Can't reach Tollgate. Check that it is running, then try again.");
    }
  }

  private forget() {
    this.store.removeItem(SECRET);
    this.store.removeItem(PLAYGROUND);
  }
}

function query(values: Record<string, string>): string {
  return new URLSearchParams(Object.entries(values).filter(([, value]) => value !== '')).toString();
}

async function read(response: Response): Promise<unknown> {
  const text = await response.text();
  try {
    return text ? JSON.parse(text) : null;
  } catch {
    return null;
  }
}

function failure(response: Response, body: unknown): ApiError {
  const error = (body as { error?: { message?: string } } | null)?.error;
  return new ApiError(response.status, error?.message ?? `Tollgate answered with status ${response.status}.`);
}
