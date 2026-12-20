import { beforeEach, describe, expect, it, vi } from 'vitest';
import { ApiError, Client } from './api';

const json = (status: number, body: unknown, headers: Record<string, string> = {}) =>
  new Response(body === null ? null : JSON.stringify(body), { status, headers });

const answer = { choices: [{ message: { content: 'Paris' } }] };

let saved: Map<string, string>;
let calls: string[];
let signedOut: ReturnType<typeof vi.fn<() => void>>;

/** A pretend gateway: each route answers with the next response in its list, then repeats the last. */
function client(routes: Record<string, (() => Response)[]>) {
  const storage = {
    getItem: (key: string) => saved.get(key) ?? null,
    setItem: (key: string, value: string) => void saved.set(key, value),
    removeItem: (key: string) => void saved.delete(key),
  };
  return new Client(storage, async (path, init) => {
    const name = `${init?.method ?? 'GET'} ${path}`;
    const authorization = new Headers(init?.headers).get('Authorization');
    calls.push(`${name} ${authorization}`);
    const responses = routes[name];
    if (!responses) throw new Error(`Unexpected call: ${name}`);
    return (responses.length > 1 ? responses.shift()! : responses[0]!)();
  }, signedOut);
}

beforeEach(() => {
  saved = new Map();
  calls = [];
  signedOut = vi.fn<() => void>();
});

describe('signing in', () => {
  it('keeps a secret only after the gateway accepts it', async () => {
    const wrong = client({ 'GET /admin/teams': [() => json(401, { error: { message: 'Invalid admin secret' } })] });
    await expect(wrong.signIn('nope')).rejects.toThrow('Invalid admin secret');
    expect(wrong.signedIn).toBe(false);

    const right = client({ 'GET /admin/teams': [() => json(200, [])] });
    await right.signIn('s3cret');
    expect(right.signedIn).toBe(true);
  });

  it('signs out when the gateway stops accepting the secret', async () => {
    saved.set('tollgate.secret', 'old');
    const c = client({ 'GET /admin/keys': [() => json(401, { error: { message: 'Invalid admin secret' } })] });
    await expect(c.keys()).rejects.toBeInstanceOf(ApiError);
    expect(signedOut).toHaveBeenCalledOnce();
    expect(c.signedIn).toBe(false);
  });

  it('says so when the gateway cannot be reached', async () => {
    const c = new Client({ getItem: () => 's', setItem: () => {}, removeItem: () => {} },
      async () => { throw new TypeError('Failed to fetch'); }, signedOut);
    await expect(c.keys()).rejects.toThrow("Can't reach Tollgate");
    expect(signedOut).not.toHaveBeenCalled();
  });
});

describe('the playground key', () => {
  beforeEach(() => saved.set('tollgate.secret', 's'));

  it('is made once, even when two things need it at the same time', async () => {
    const c = client({
      'POST /admin/keys': [() => json(201, { id: 'k1', key: 'tg_1' })],
      'GET /v1/models': [() => json(200, { data: [{ id: 'fast' }] })],
      'POST /v1/chat/completions': [() => json(200, answer)],
    });
    await Promise.all([c.models(), c.ask('hi', 'fast', true)]);
    expect(calls.filter((call) => call.startsWith('POST /admin/keys'))).toHaveLength(1);
  });

  it('is replaced once when someone turned it off', async () => {
    saved.set('tollgate.playground', JSON.stringify({ id: 'old', key: 'tg_old' }));
    const c = client({
      'POST /admin/keys': [() => json(201, { id: 'new', key: 'tg_new' })],
      'POST /v1/chat/completions': [() => json(401, { error: { message: 'Invalid API key' } }), () => json(200, answer)],
    });
    expect((await c.ask('hi', 'fast', true)).text).toBe('Paris');
    expect(calls.map((call) => call.split(' ').at(-1))).toEqual(['tg_old', 's', 'tg_new']);
    expect(signedOut).not.toHaveBeenCalled();
  });

  it('is turned off and forgotten on sign-out, even if the gateway is down', async () => {
    saved.set('tollgate.playground', JSON.stringify({ id: 'k1', key: 'tg_1' }));
    const c = client({ 'DELETE /admin/keys/k1': [() => json(500, {})] });
    await c.signOut();
    expect(calls[0]).toContain('DELETE /admin/keys/k1');
    expect(saved.size).toBe(0);
  });
});

describe('asking a question', () => {
  beforeEach(() => {
    saved.set('tollgate.secret', 's');
    saved.set('tollgate.playground', JSON.stringify({ id: 'k1', key: 'tg_1' }));
  });

  it('returns a refusal as a result, not an exception, so it can be explained', async () => {
    const c = client({
      'POST /v1/chat/completions': [() => json(402, { error: { message: 'Budget used' } }, { 'X-Tollgate-Cache': 'miss' })],
    });
    const result = await c.ask('hi', 'fast', true);
    expect(result).toMatchObject({ status: 402, text: null, error: 'Budget used' });
    expect(result.headers.get('X-Tollgate-Cache')).toBe('miss');
  });

  it('survives an error that is not JSON', async () => {
    const c = client({ 'POST /v1/chat/completions': [() => new Response('<html>', { status: 502 })] });
    expect((await c.ask('hi', 'fast', true)).error).toBe('Tollgate answered with status 502.');
  });
});
