import { describe, expect, it } from 'vitest';
import { explain } from './explain';

const story = (status: number, headers: Record<string, string>) =>
  explain({ status, headers: new Headers(headers) });

describe('explain', () => {
  it('a miss is answered by a provider', () => {
    const { headline, stops } = story(200, { 'X-Tollgate-Cache': 'miss', 'X-Tollgate-Provider': 'groq' });
    expect(headline).toBe('Answered by Groq');
    expect(stops).toEqual([
      { name: 'Memory', outcome: 'No match', state: 'passed' },
      { name: 'Groq', outcome: 'Answered', state: 'answered' },
    ]);
  });

  it('an exact repeat stops at memory and needs no provider', () => {
    const { headline, stops } = story(200, { 'X-Tollgate-Cache': 'exact' });
    expect(headline).toBe('Answered from memory');
    expect(stops).toEqual([
      { name: 'Memory', outcome: 'Same question found', state: 'answered' },
      { name: 'Provider', outcome: 'Not needed', state: 'unused' },
    ]);
  });

  it('a reworded question passes the details check', () => {
    const { detail, stops } = story(200, { 'X-Tollgate-Cache': 'semantic', 'X-Tollgate-Similarity': '0.957' });
    expect(detail).toContain('95.7% similar');
    expect(stops.map((s) => [s.name, s.state])).toEqual([
      ['Memory', 'passed'], ['Details check', 'answered'], ['Provider', 'unused'],
    ]);
  });

  it('a refused match says which details differ', () => {
    const { headline, detail, stops } = story(200, {
      'X-Tollgate-Cache': 'guard', 'X-Tollgate-Similarity': '0.998', 'X-Tollgate-Guard': 'numbers,names',
      'X-Tollgate-Provider': 'groq',
    });
    expect(headline).toBe('Similar, but not the same question');
    expect(detail).toContain('99.8% similar');
    expect(detail).toContain('the numbers differ and the names differ');
    expect(stops[1]).toEqual({ name: 'Details check', outcome: 'Different numbers and names', state: 'failed' });
    expect(stops[2]).toEqual({ name: 'Groq', outcome: 'Answered', state: 'answered' });
  });

  it('a fallback shows who failed, why, and who answered', () => {
    const { headline, detail, stops } = story(200, {
      'X-Tollgate-Cache': 'miss', 'X-Tollgate-Failed-Providers': 'groq:rate_limited', 'X-Tollgate-Provider': 'gemini',
    });
    expect(headline).toBe('Answered by Gemini, the backup');
    expect(detail).toContain('Groq was busy');
    expect(stops.slice(1)).toEqual([
      { name: 'Groq', outcome: 'Busy', state: 'failed' },
      { name: 'Gemini', outcome: 'Answered', state: 'answered' },
    ]);
  });

  it('memory that was turned off is not shown as checked', () => {
    expect(story(200, { 'X-Tollgate-Cache': 'skip', 'X-Tollgate-Provider': 'groq' }).stops[0])
      .toEqual({ name: 'Memory', outcome: 'Not checked', state: 'unused' });
  });

  it('over the rate limit stops before memory', () => {
    const { headline, stops } = story(429, {});
    expect(headline).toBe('Stopped at the rate limit');
    expect(stops).toEqual([{ name: 'Rate limit', outcome: 'Reached', state: 'failed' }]);
  });

  it('a 429 from every provider is not blamed on the key\'s own limit', () => {
    const { headline, stops } = story(429, {
      'X-Tollgate-Cache': 'miss', 'X-Tollgate-Failed-Providers': 'groq:rate_limited,gemini:rate_limited',
    });
    expect(headline).toBe('No provider could answer');
    expect(stops.map((s) => s.name)).toEqual(['Memory', 'Groq', 'Gemini']);
  });

  it('over budget stops after memory, because remembered answers stay free', () => {
    const { headline, stops } = story(402, { 'X-Tollgate-Cache': 'miss' });
    expect(headline).toBe('Stopped at the budget');
    expect(stops.map((s) => s.name)).toEqual(['Memory', 'Budget']);
  });

  it('a provider that rejected the request is not shown as a success', () => {
    const { headline, stops } = story(400, { 'X-Tollgate-Cache': 'miss', 'X-Tollgate-Provider': 'groq' });
    expect(headline).toBe('Groq refused the request');
    expect(stops.at(-1)).toEqual({ name: 'Groq', outcome: 'Refused', state: 'failed' });
  });
});
