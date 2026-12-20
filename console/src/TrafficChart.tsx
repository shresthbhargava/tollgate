import { useState } from 'react';
import type { Slot } from './api';
import { count } from './format';
import { Button, Mark, TableBox } from './ui';

const SERIES = [
  { key: 'answered', label: 'Answered by a provider', tone: 'provider', fill: 'bg-provider' },
  { key: 'remembered', label: 'Answered from memory', tone: 'memory', fill: 'bg-memory' },
  { key: 'failed', label: 'Not answered', tone: 'fail', fill: 'bg-fail' },
] as const;

const total = (slot: Slot) => slot.answered + slot.remembered + slot.failed;

/** A round number to mark halfway up, so the top line is round too. */
function halfway(highest: number): number {
  const target = Math.max(1, highest / 2);
  const power = 10 ** Math.floor(Math.log10(target));
  return [1, 2, 3, 4, 5, 6, 8, 10].map((step) => step * power).find((step) => step >= target) ?? target;
}

export function TrafficChart({ slots, daily }: { slots: Slot[]; daily: boolean }) {
  // The start of the marked slot and not its position, which shifts when a new hour begins.
  const [marked, setMarked] = useState<string | null>(null);
  const [asTable, setAsTable] = useState(false);
  const half = halfway(Math.max(...slots.map(total)));
  const every = slots.length <= 8 ? 1 : slots.length <= 24 ? 4 : 5;

  const label = (slot: Slot) => new Date(slot.start).toLocaleString(undefined,
    daily ? { day: 'numeric', month: 'short' } : { hour: '2-digit', minute: '2-digit' });
  const active = slots.findIndex((slot) => slot.start === marked);
  const shown = slots[active];

  const move = (step: number) => {
    const next = active === -1 ? (step > 0 ? 0 : slots.length - 1) : active + step;
    setMarked(slots[Math.min(slots.length - 1, Math.max(0, next))]?.start ?? null);
  };

  return (
    <div>
      <div className="flex flex-wrap items-center justify-between gap-x-6 gap-y-2">
        <ul className="flex flex-wrap gap-x-6 gap-y-1 text-sm">
          {SERIES.map(({ key, label: name, tone }) => <li key={key}><Mark tone={tone}>{name}</Mark></li>)}
        </ul>
        <Button look="quiet" onClick={() => setAsTable(!asTable)}>{asTable ? 'Show as a chart' : 'Show as a table'}</Button>
      </div>

      {asTable ? (
        <TableBox label="Questions over time">
          <table className="mt-3 w-full tabular-nums">
            <thead>
              <tr>
                <th>{daily ? 'Day' : 'Hour from'}</th>
                {SERIES.map(({ key, label: name }) => <th key={key} className="text-right!">{name}</th>)}
              </tr>
            </thead>
            <tbody>
              {slots.map((slot) => (
                <tr key={slot.start} className="border-t border-line">
                  <td>{label(slot)}</td>
                  {SERIES.map(({ key }) => <td key={key} className="text-right">{slot[key].toLocaleString('en-US')}</td>)}
                </tr>
              ))}
            </tbody>
          </table>
        </TableBox>
      ) : (
        <div className="mt-5 grid grid-cols-[auto_1fr] gap-x-3">
          <div aria-hidden className="relative h-52 text-right text-sm text-muted tabular-nums">
            <span className="invisible">{(half * 2).toLocaleString('en-US')}</span>
            {[2, 1, 0].map((n) => (
              <span key={n} className="absolute right-0 -translate-y-1/2" style={{ top: `${100 - n * 50}%` }}>
                {(half * n).toLocaleString('en-US')}
              </span>
            ))}
          </div>
          <div className="relative h-52" tabIndex={0} role="group"
            aria-label={`Chart of ${count(slots.reduce((sum, slot) => sum + total(slot), 0), 'question')} over time. Left and right arrow keys read each bar.`}
            onMouseLeave={() => setMarked(null)} onBlur={() => setMarked(null)}
            onKeyDown={(event) => {
              if (event.key !== 'ArrowLeft' && event.key !== 'ArrowRight') return;
              event.preventDefault();
              move(event.key === 'ArrowRight' ? 1 : -1);
            }}>
            {[0, 50, 100].map((top) => <div key={top} className="absolute inset-x-0 border-t border-line" style={{ top: `${top}%` }} />)}
            <div aria-hidden className="absolute inset-0 flex">
              {slots.map((slot, i) => (
                <div key={slot.start} onMouseEnter={() => setMarked(slot.start)}
                  className={`flex flex-1 items-end justify-center px-px ${i === active ? 'bg-ink/8' : ''}`}>
                  <div className="flex w-full max-w-6 flex-col-reverse gap-0.5" style={{ height: `${(total(slot) / (half * 2)) * 100}%` }}>
                    {SERIES.filter(({ key }) => slot[key] > 0).map(({ key, fill }) => (
                      <div key={key} className={`min-h-0.5 basis-0 last:rounded-t ${fill}`} style={{ flexGrow: slot[key] }} />
                    ))}
                  </div>
                </div>
              ))}
            </div>
            {shown && (
              <div aria-hidden className="pointer-events-none absolute bottom-full z-10 mb-1 w-max rounded-md border border-line bg-surface px-3 py-2 text-sm shadow-md"
                style={active < slots.length / 2
                  ? { left: `${(active / slots.length) * 100}%` }
                  : { right: `${100 - ((active + 1) / slots.length) * 100}%` }}>
                <p className="font-semibold">{label(shown)}</p>
                {SERIES.map(({ key, label: name, tone }) => (
                  <p key={key} className="flex justify-between gap-6">
                    <Mark tone={tone}>{name}</Mark><span className="tabular-nums">{shown[key].toLocaleString('en-US')}</span>
                  </p>
                ))}
              </div>
            )}
            <div role="status" className="sr-only">
              {shown && `${label(shown)}. ${SERIES.map(({ key, label: name }) => `${name}: ${shown[key]}`).join(', ')}`}
            </div>
          </div>
          <div aria-hidden className="col-start-2 mt-2 flex h-5 text-sm text-muted">
            {slots.map((slot, i) => (
              <span key={slot.start} className="relative flex-1">
                {i % every === 0 && <span className="absolute left-1/2 -translate-x-1/2 whitespace-nowrap">{label(slot)}</span>}
              </span>
            ))}
          </div>
        </div>
      )}
    </div>
  );
}
