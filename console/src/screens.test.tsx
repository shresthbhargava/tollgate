// @vitest-environment jsdom
import { act } from 'react';
import type { ReactNode } from 'react';
import { createRoot } from 'react-dom/client';
import type { Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { App } from './App';
import type { Client, Slot } from './api';
import { TeamsAndKeys } from './screens/TeamsAndKeys';
import { TrafficChart } from './TrafficChart';

let root: Root;
let page: HTMLElement;

beforeEach(() => {
  vi.stubGlobal('IS_REACT_ACT_ENVIRONMENT', true);
  // Missing from the simulated browser.
  HTMLDialogElement.prototype.showModal = () => {};
  HTMLDialogElement.prototype.close = () => {};
  HTMLElement.prototype.scrollIntoView = () => {};
  window.scrollTo = () => {};
  page = document.body.appendChild(document.createElement('div'));
  root = createRoot(page);
});

afterEach(async () => {
  await act(async () => root.unmount());
  page.remove();
  sessionStorage.clear();
  vi.unstubAllGlobals();
});

const show = (screen: ReactNode) => act(async () => root.render(screen));
const button = (name: string) => [...page.querySelectorAll('button')].find((one) => one.textContent === name)!;
const click = (name: string) => act(async () => button(name).click());

async function type(selector: string, value: string) {
  const field = page.querySelector<HTMLInputElement | HTMLTextAreaElement>(selector)!;
  // React listens for changes made the way a person makes them, past its own value setter.
  Object.getOwnPropertyDescriptor(Object.getPrototypeOf(field), 'value')!.set!.call(field, value);
  await act(async () => field.dispatchEvent(new Event('input', { bubbles: true })));
}

describe('signing in again after the session expired', () => {
  it("doesn't show the answers from before", async () => {
    let secretWorks = true;
    const json = (status: number, body: unknown) => new Response(JSON.stringify(body), { status });
    vi.stubGlobal('fetch', async (path: string) => {
      if (path === '/v1/models') return json(200, { data: [{ id: 'fast' }] });
      if (path === '/v1/chat/completions') return json(200, { choices: [{ message: { content: 'A private answer' } }] });
      if (!secretWorks) return json(401, { error: { message: 'Wrong secret' } });
      return json(200, []);
    });
    sessionStorage.setItem('tollgate.secret', 'the-secret');
    sessionStorage.setItem('tollgate.playground', JSON.stringify({ id: '1', key: 'tg_1' }));
    window.location.hash = '#/playground';
    await show(<App />);
    await type('textarea', 'A private question');
    await click('Ask');
    expect(page.textContent).toContain('A private answer');

    const goTo = (hash: string) => act(async () => {
      window.location.hash = hash;
      window.dispatchEvent(new Event('hashchange'));
    });
    secretWorks = false;
    await goTo('#/teams');
    expect(page.textContent).toContain('You were signed out');
    secretWorks = true;
    await type('input[type=password]', 'the-secret');
    await click('Sign in');
    await goTo('#/playground');

    expect(page.textContent).toContain('Ask a question and see the road it takes');
    expect(page.textContent).not.toContain('A private answer');
  });
});

describe('someone without the secret', () => {
  const limits = { enabled: true, questionsPerHour: 20, maxQuestionLength: 500 };
  let calls: string[];

  async function visit(demo: unknown, hash = '#/playground') {
    calls = [];
    vi.stubGlobal('fetch', async (path: string, init?: RequestInit) => {
      calls.push(`${init?.method} ${path}`);
      const json = (body: unknown) => new Response(JSON.stringify(body), { status: 200 });
      if (path === '/demo') return json(demo);
      if (path === '/demo/ask') return json({ choices: [{ message: { content: 'Paris.' } }] });
      return json({ requests: [], next: null });
    });
    window.location.hash = hash;
    await show(<App />);
  }

  it('can ask straight away when the demo is on', async () => {
    await visit(limits);
    expect(page.textContent).toContain('You can ask 20 questions an hour');
    expect(page.querySelector('textarea')!.maxLength).toBe(500);
    expect(page.querySelector('select')).toBeNull();
    await type('textarea', 'What is the capital of France?');
    await click('Ask');
    expect(page.textContent).toContain('Paris.');
    expect(calls).toEqual(['GET /demo', 'POST /demo/ask']);
  });

  it('sees no teams or keys, not even through the address', async () => {
    await visit(limits, '#/teams');
    expect([...page.querySelectorAll('nav a')].map((link) => link.textContent)).toEqual(['Playground', 'Overview', 'Requests']);
    expect(page.textContent).toContain('Ask a question and see the road it takes');
    expect(calls).toEqual(['GET /demo']);
  });

  it('sees the history without a list of teams to pick from', async () => {
    await visit(limits, '#/requests');
    expect(page.textContent).toContain('No requests yet');
    expect(page.textContent).not.toContain('All teams');
    expect(calls).toEqual(['GET /demo', 'GET /admin/requests?']);
  });

  it('can go to the sign-in and back', async () => {
    await visit(limits);
    await click('Sign in');
    expect(page.querySelector('input[type=password]')).not.toBeNull();
    await click('Back to the demo');
    expect(page.textContent).toContain('Ask a question and see the road it takes');
  });

  it('must sign in when the demo is off', async () => {
    await visit({ ...limits, enabled: false });
    expect(page.querySelector('input[type=password]')).not.toBeNull();
    expect(page.textContent).not.toContain('Back to the demo');
  });
});

describe('the traffic chart', () => {
  const slot = (hour: number, answered: number): Slot =>
    ({ start: `2026-12-20T${String(hour).padStart(2, '0')}:00:00Z`, answered, remembered: 0, failed: 0 });
  const read = () => page.querySelector('[role=status]')!.textContent;

  it('keeps reading the same hour when a new hour starts', async () => {
    await show(<TrafficChart daily={false} slots={[slot(1, 10), slot(2, 20), slot(3, 30)]} />);
    const chart = page.querySelector('[role=group]')!;
    const press = (key: string) => act(async () => chart.dispatchEvent(new KeyboardEvent('keydown', { key, bubbles: true })));
    await press('ArrowRight');
    await press('ArrowRight');
    expect(read()).toContain('Answered by a provider: 20');

    await show(<TrafficChart daily={false} slots={[slot(2, 20), slot(3, 30), slot(4, 40)]} />);
    expect(read()).toContain('Answered by a provider: 20');

    await show(<TrafficChart daily={false} slots={[slot(3, 30), slot(4, 40), slot(5, 50)]} />);
    expect(read()).toBe('');
  });
});

describe('copying a new key', () => {
  async function createKey(clipboard: unknown) {
    vi.stubGlobal('navigator', { clipboard });
    const client = {
      teams: async () => [], keys: async () => [], createKey: async () => ({ id: '1', team: 'shop', key: 'tg_new' }),
    } as unknown as Client;
    await show(<TeamsAndKeys client={client} />);
    await click('Create a key');
    await type('input[list]', 'shop');
    await act(async () => page.querySelector('form')!.dispatchEvent(new Event('submit', { bubbles: true, cancelable: true })));
    expect(page.textContent).toContain('tg_new');
    await click('Copy');
  }

  it('says when it worked', async () => {
    const writeText = vi.fn(async () => {});
    await createKey({ writeText });
    expect(writeText).toHaveBeenCalledWith('tg_new');
    expect(page.textContent).toContain('Key copied');
  });

  it.each([
    ['the browser offers no clipboard, as on a plain http address', undefined],
    ['the browser refuses', { writeText: async () => { throw new Error('denied'); } }],
  ])('says to copy by hand when %s', async (_, clipboard) => {
    await createKey(clipboard);
    expect(page.querySelector('[role=alert]')?.textContent).toContain('Select the key');
    expect(page.textContent).not.toContain('Key copied');
  });
});
