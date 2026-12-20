/** Small amounts are shown in full: rounding $0.000011 to $0.00 would be wrong. */
export function usd(amount: number): string {
  if (amount === 0) return '$0';
  const decimals = Math.abs(amount) < 0.01 ? { maximumFractionDigits: 6 } : { minimumFractionDigits: 2, maximumFractionDigits: 2 };
  return '$' + amount.toLocaleString('en-US', decimals);
}

export function duration(ms: number | null): string {
  if (ms === null) return 'No data';
  const rounded = Math.round(ms);
  return rounded < 1000 ? `${rounded} ms` : `${(rounded / 1000).toFixed(1)} s`;
}

/** Whole percent, but a part is never shown as 0% or 100%. */
export function percent(part: number, whole: number): string {
  if (whole === 0 || part === 0) return '0%';
  if (part === whole) return '100%';
  return `${Math.min(99, Math.max(1, Math.round((part / whole) * 100)))}%`;
}

export function count(n: number, one: string, many = `${one}s`): string {
  return `${n.toLocaleString('en-US')} ${n === 1 ? one : many}`;
}

export function ago(date: string | null, now = Date.now()): string {
  if (!date) return 'Never';
  const minutes = Math.floor((now - Date.parse(date)) / 60_000);
  if (minutes < 1) return 'Just now';
  if (minutes < 60) return `${count(minutes, 'minute')} ago`;
  if (minutes < 24 * 60) return `${count(Math.floor(minutes / 60), 'hour')} ago`;
  return `${count(Math.floor(minutes / (24 * 60)), 'day')} ago`;
}

export function dateTime(date: string): string {
  return new Date(date).toLocaleString(undefined, {
    day: 'numeric', month: 'short', hour: '2-digit', minute: '2-digit', second: '2-digit',
  });
}

/** Provider names come from the config file: "groq". */
export function providerName(name: string): string {
  return name.charAt(0).toUpperCase() + name.slice(1);
}
