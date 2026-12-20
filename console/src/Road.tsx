import type { Stop } from './explain';

const MARKS: Record<Stop['state'], { path: string; says: string }> = {
  passed: { path: 'M6 3.5 10.5 8 6 12.5', says: 'Passed' },
  answered: { path: 'M3.5 8.5 6.5 11.5 12.5 4.5', says: 'Answered here' },
  failed: { path: 'M4 4 12 12M12 4 4 12', says: 'Failed here' },
  unused: { path: 'M4 8h8', says: 'Not used' },
};

function colour({ name, state }: Stop): string {
  if (state === 'failed') return 'bg-fail';
  if (state === 'unused') return 'bg-field';
  if (state === 'passed') return 'bg-road ring-2 ring-white';
  return name === 'Memory' || name === 'Details check' ? 'bg-memory' : 'bg-provider';
}

/** The road one question took through the gateway, and where its answer came from. */
export function Road({ stops }: { stops: Stop[] }) {
  return (
    <ol className="flex flex-col sm:flex-row" aria-label="The road this question took">
      {stops.map((stop, i) => (
        <li key={stop.name} className={`stop ${stop.state}`} style={{ animationDelay: `${i * 140}ms` }}>
          <span className={`stop-mark ${colour(stop)}`}>
            <svg viewBox="0 0 16 16" className="size-4" fill="none" stroke="currentColor" strokeWidth="2.2"
              strokeLinecap="round" strokeLinejoin="round" aria-hidden><path d={MARKS[stop.state].path} /></svg>
            <span className="sr-only">{MARKS[stop.state].says}</span>
          </span>
          <p className="font-bold">{stop.name}</p>
          <p className="text-muted">{stop.outcome}</p>
        </li>
      ))}
    </ol>
  );
}
