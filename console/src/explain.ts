import { providerName } from './format';

/** One place a question passes on its way to an answer. */
export interface Stop {
  name: string;
  outcome: string;
  /** answered: the answer came from here. failed: refused or broken here. unused: never needed. */
  state: 'passed' | 'answered' | 'failed' | 'unused';
}

export interface Story {
  headline: string;
  detail: string;
  stops: Stop[];
}

interface Difference { name: string; sentence: string }

/** The safety guard's checks, in words. */
const DIFFERENCES: Record<string, Difference> = {
  numbers: { name: 'numbers', sentence: 'the numbers differ' },
  contacts: { name: 'addresses', sentence: 'the email or web addresses differ' },
  quotes: { name: 'quoted text', sentence: 'the quoted text differs' },
  negation: { name: 'use of “not”', sentence: 'only one of them says “not”' },
  names: { name: 'names', sentence: 'the names differ' },
};

interface Reason { outcome: string; sentence: string }

/** Why a provider was passed over, in words. */
const REASONS: Record<string, Reason> = {
  rate_limited: { outcome: 'Busy', sentence: 'was busy' },
  timeout: { outcome: 'Too slow', sentence: 'took too long' },
  failed: { outcome: 'Failed', sentence: 'had a problem' },
  no_key: { outcome: 'No API key', sentence: 'has no API key' },
  circuit_open: { outcome: 'Paused', sentence: 'is paused after repeated failures' },
};

export function failureReason(code: string): string {
  return REASONS[code]?.outcome ?? code;
}

const list = (header: string | null) => (header ? header.split(',') : []);
const capitalise = (text: string) => text.charAt(0).toUpperCase() + text.slice(1);

/** Turns the response headers into what happened, for someone who has never heard of a semantic cache. */
export function explain({ status, headers }: { status: number; headers: Headers }): Story {
  const cache = headers.get('X-Tollgate-Cache');
  const provider = headers.get('X-Tollgate-Provider');
  const similarity = headers.get('X-Tollgate-Similarity');
  const similar = similarity ? `${Number((Number(similarity) * 100).toFixed(1))}% similar` : 'very similar';
  const failures = list(headers.get('X-Tollgate-Failed-Providers')).map((failure) => {
    const [name = '', code = ''] = failure.split(':');
    return { name: providerName(name), ...(REASONS[code] ?? { outcome: 'Failed', sentence: 'had a problem' }) };
  });

  if (!cache) {
    if (status === 429) {
      return {
        headline: 'Stopped at the rate limit',
        detail: 'This key has sent too many questions in the last minute. Wait a moment and ask again.',
        stops: [{ name: 'Rate limit', outcome: 'Reached', state: 'failed' }],
      };
    }
    return { headline: 'Not answered', detail: 'Tollgate stopped the request before it started.', stops: [] };
  }

  const unusedProvider: Stop = { name: 'Provider', outcome: 'Not needed', state: 'unused' };
  if (cache === 'exact') {
    return {
      headline: 'Answered from memory',
      detail: 'The same question was asked before, so Tollgate reused that answer. No provider was called.',
      stops: [{ name: 'Memory', outcome: 'Same question found', state: 'answered' }, unusedProvider],
    };
  }
  if (cache === 'semantic') {
    return {
      headline: 'Answered from memory',
      detail: `An earlier question was ${similar} and every detail matched, so Tollgate reused that answer. `
        + 'No provider was called.',
      stops: [
        { name: 'Memory', outcome: capitalise(similar), state: 'passed' },
        { name: 'Details check', outcome: 'All match', state: 'answered' },
        unusedProvider,
      ],
    };
  }

  const stops: Stop[] = [];
  let refusal = '';
  if (cache === 'guard') {
    const differences = list(headers.get('X-Tollgate-Guard'))
      .map((check) => DIFFERENCES[check] ?? { name: check, sentence: `the ${check} differ` });
    stops.push({ name: 'Memory', outcome: capitalise(similar), state: 'passed' }, {
      name: 'Details check',
      outcome: `Different ${differences.map((d) => d.name).join(' and ')}`,
      state: 'failed',
    });
    refusal = `An earlier question was ${similar}, but ${differences.map((d) => d.sentence).join(' and ')}. `
      + 'Reusing its answer could be wrong. ';
  } else if (cache === 'skip') {
    stops.push({ name: 'Memory', outcome: 'Not checked', state: 'unused' });
  } else {
    stops.push({ name: 'Memory', outcome: 'No match', state: 'passed' });
  }

  if (status === 402) {
    return {
      headline: 'Stopped at the budget',
      detail: 'This team has used its budget for the month. Remembered answers still work, because they are free.',
      stops: [...stops, { name: 'Budget', outcome: 'Used up', state: 'failed' }],
    };
  }

  stops.push(...failures.map(({ name, outcome }): Stop => ({ name, outcome, state: 'failed' })));
  const failed = failures.map(({ name, sentence }) => `${name} ${sentence}`).join(', and ');
  if (!provider) {
    return {
      headline: 'No provider could answer',
      detail: `${refusal}${failed ? `${failed}.` : 'Every provider was tried.'}`,
      stops,
    };
  }

  const name = providerName(provider);
  if (status >= 400) {
    return {
      headline: `${name} refused the request`,
      detail: 'The provider said the request itself is wrong, so asking another one would not help.',
      stops: [...stops, { name, outcome: 'Refused', state: 'failed' }],
    };
  }
  stops.push({ name, outcome: 'Answered', state: 'answered' });
  if (refusal) {
    return {
      headline: 'Similar, but not the same question',
      detail: `${refusal}${failed ? `${failed}, so ` : ''}${name} gave a fresh answer.`,
      stops,
    };
  }
  return failed
    ? { headline: `Answered by ${name}, the backup`, detail: `${failed}, so ${name} answered instead.`, stops }
    : {
        headline: `Answered by ${name}`,
        detail: cache === 'skip' ? 'Memory was not used for this question.' : 'No earlier answer could be reused, so a provider was called.',
        stops,
      };
}
