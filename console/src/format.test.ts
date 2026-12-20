import { describe, expect, it } from 'vitest';
import { ago, duration, percent, providerName, usd } from './format';

describe('usd', () => {
  it('shows tiny costs in full, because rounding them to $0.00 would be wrong', () => {
    expect(usd(0.000011)).toBe('$0.000011');
    expect(usd(0.0012)).toBe('$0.0012');
  });
  it('shows ordinary amounts with cents', () => {
    expect(usd(5)).toBe('$5.00');
    expect(usd(1234.5)).toBe('$1,234.50');
  });
  it('shows zero simply', () => expect(usd(0)).toBe('$0'));
});

describe('duration', () => {
  it('uses milliseconds below a second and seconds above', () => {
    expect(duration(0)).toBe('0 ms');
    expect(duration(29.4)).toBe('29 ms');
    expect(duration(999.7)).toBe('1.0 s');
    expect(duration(1835)).toBe('1.8 s');
  });
  it('says so when there is nothing to show', () => expect(duration(null)).toBe('No data'));
});

describe('percent', () => {
  it('handles nothing out of nothing', () => expect(percent(0, 0)).toBe('0%'));
  it('never rounds a part up to the whole, or a little down to none', () => {
    expect(percent(999, 1000)).toBe('99%');
    expect(percent(1, 1000)).toBe('1%');
    expect(percent(1000, 1000)).toBe('100%');
  });
});

describe('ago', () => {
  const now = Date.parse('2026-12-20T10:00:00Z');
  it('gets less exact as time passes', () => {
    expect(ago('2026-12-20T09:59:40Z', now)).toBe('Just now');
    expect(ago('2026-12-20T09:59:00Z', now)).toBe('1 minute ago');
    expect(ago('2026-12-20T07:00:00Z', now)).toBe('3 hours ago');
    expect(ago('2026-12-18T10:00:00Z', now)).toBe('2 days ago');
  });
  it('copes with a clock that is slightly behind the server', () =>
    expect(ago('2026-12-20T10:00:05Z', now)).toBe('Just now'));
  it('says never when there is no date', () => expect(ago(null, now)).toBe('Never'));
});

it('providerName capitalises names from the config', () => expect(providerName('groq')).toBe('Groq'));
