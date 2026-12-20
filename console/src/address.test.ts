import { describe, expect, it } from 'vitest';
import { filterIn, screenIn, withFilter } from './address';

describe('the address after "#"', () => {
  it('names the screen, with or without filters', () => {
    expect(screenIn('#/requests')).toBe('requests');
    expect(screenIn('#/requests?team=shop')).toBe('requests');
    expect(screenIn('')).toBe('');
  });

  it('gives a filter back exactly as it was set', () => {
    const hash = withFilter('#/requests', 'team', 'R&D = 100% ?');
    expect(filterIn(hash, 'team')).toBe('R&D = 100% ?');
    expect(screenIn(hash)).toBe('requests');
  });

  it('keeps the other filters when one changes', () => {
    const hash = withFilter('#/requests?team=shop&result=guard', 'result', 'failed');
    expect(hash).toBe('#/requests?team=shop&result=failed');
  });

  it('is short again once every filter is empty', () => {
    expect(withFilter('#/requests?team=shop', 'team', '')).toBe('#/requests');
  });

  it('has no value for a filter that is not set', () => {
    expect(filterIn('#/requests', 'team')).toBe('');
  });
});
