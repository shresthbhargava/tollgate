import { useEffect, useState } from 'react';

// The screen and its filters are in the address after "#", like "#/requests?team=shop". So refresh,
// back, bookmarks and shared links all work, without any server setup.

function split(hash: string): [string, URLSearchParams] {
  const [screen = '', filters = ''] = hash.replace(/^#\/?/, '').split(/\?(.*)/s);
  return [screen, new URLSearchParams(filters)];
}

export const screenIn = (hash: string): string => split(hash)[0];

export const filterIn = (hash: string, name: string): string => split(hash)[1].get(name) ?? '';

export function withFilter(hash: string, name: string, value: string): string {
  const [screen, filters] = split(hash);
  if (value) filters.set(name, value);
  else filters.delete(name);
  return filters.size > 0 ? `#/${screen}?${filters}` : `#/${screen}`;
}

/** Like useState, but kept in the address. An empty value means "no filter". */
export function useFilter(name: string): [string, (value: string) => void] {
  const [value, setValue] = useState(() => filterIn(window.location.hash, name));
  useEffect(() => {
    const update = () => setValue(filterIn(window.location.hash, name));
    window.addEventListener('hashchange', update);
    return () => window.removeEventListener('hashchange', update);
  }, [name]);
  return [value, (next) => {
    // Replaces the address, so "back" leaves the screen instead of undoing filters one by one.
    window.history.replaceState(null, '', withFilter(window.location.hash, name, next));
    setValue(next);
  }];
}
