import { useEffect, useState } from 'react';
import type { Client, OverviewData, Provider } from '../api';
import { failureReason } from '../explain';
import { count, duration, percent, providerName, usd } from '../format';
import { TrafficChart } from '../TrafficChart';
import { Field, FIELD, Mark, Panel, Problem, TableBox, useLoad } from '../ui';

const PERIODS = [
  { hours: 24, label: 'Last 24 hours' }, { hours: 168, label: 'Last 7 days' }, { hours: 720, label: 'Last 30 days' },
];
const REFRESH_MS = 10_000;

export function Overview({ client }: { client: Client }) {
  const [hours, setHours] = useState(24);
  const [team, setTeam] = useState('');
  const teams = useLoad(() => client.teams(), [client]);
  const { data, error, reload } = useLoad(() => client.overview(hours, team), [client, hours, team]);

  useEffect(() => {
    const timer = setInterval(() => { if (!document.hidden) void reload(); }, REFRESH_MS);
    return () => clearInterval(timer);
  }, [reload]);

  return (
    <div className="grid gap-8">
      <div className="flex flex-wrap items-end justify-between gap-4">
        <h1>Overview</h1>
        <div className="flex flex-wrap gap-4">
          <Field label="Period">
            {(props) => (
              <select {...props} value={hours} className={FIELD} onChange={(event) => setHours(Number(event.target.value))}>
                {PERIODS.map((period) => <option key={period.hours} value={period.hours}>{period.label}</option>)}
              </select>
            )}
          </Field>
          <Field label="Team">
            {(props) => (
              <select {...props} value={team} className={FIELD} onChange={(event) => setTeam(event.target.value)}>
                <option value="">All teams</option>
                {teams.data?.map((one) => <option key={one.team}>{one.team}</option>)}
              </select>
            )}
          </Field>
        </div>
      </div>
      {error && <Problem message={error} onRetry={() => void reload()} />}
      {data && <Figures data={data} />}
      {data && (
        <Panel className="p-5">
          <h2 className="mb-3">Questions over time</h2>
          {data.totals.requests === 0
            ? (
              <p className="text-muted">
                No questions in this period. <a className="underline" href="#/playground">Ask one in the playground</a> and it will show here.
              </p>
            )
            : <TrafficChart slots={data.traffic} daily={data.hours > 48} />}
        </Panel>
      )}
      {data && <Providers providers={data.providers} />}
    </div>
  );
}

function Figures({ data: { totals } }: { data: OverviewData }) {
  const good = totals.answered + totals.remembered;
  return (
    <Panel className="p-5">
      <p className="max-w-prose text-2xl font-bold text-balance">
        {count(totals.requests, 'question')}
        {good > 0 && `. Memory answered ${percent(totals.remembered, good)} of ${
          totals.failed === 0 ? 'them' : `the ${good.toLocaleString('en-US')} that got an answer`}.`}
      </p>
      <dl className="mt-5 grid gap-x-8 gap-y-4 sm:grid-cols-2 lg:grid-cols-4">
        <Figure label="Saved by memory (estimate)" value={usd(totals.savedUsd)} note={`${usd(totals.costUsd)} spent. Both at paid prices.`} />
        <Figure label="Typical time from a provider" value={duration(totals.modelMs)} />
        <Figure label="Typical time from memory" value={duration(totals.cacheMs)} />
        <Figure label="Not answered" value={totals.failed.toLocaleString('en-US')} note="Over a limit or budget, or every provider failed." />
      </dl>
    </Panel>
  );
}

function Figure({ label, value, note }: { label: string; value: string; note?: string }) {
  return (
    <div>
      <dt className="text-sm text-muted">{label}</dt>
      <dd className="text-2xl font-bold">{value}</dd>
      {note && <dd className="text-sm text-muted">{note}</dd>}
    </div>
  );
}

function health({ hasKey, circuit }: Provider): { tone: 'provider' | 'fail' | 'none'; text: string } {
  if (!hasKey) return { tone: 'none', text: 'No API key' };
  if (circuit === 'open') return { tone: 'fail', text: 'Paused after failures' };
  if (circuit === 'half_open') return { tone: 'none', text: 'Being tried again' };
  return { tone: 'provider', text: 'Ready' };
}

function Providers({ providers }: { providers: Provider[] }) {
  return (
    <Panel className="pt-5">
      <h2 className="px-5">Providers</h2>
      <TableBox label="Providers">
        <table className="mt-2 w-full">
          <thead><tr><th>Provider</th><th>Now</th><th className="text-right!">Answered</th><th>Passed over</th></tr></thead>
          <tbody>
            {providers.map((provider) => {
              const { tone, text } = health(provider);
              const failures = Object.entries(provider.failures);
              return (
                <tr key={provider.name} className="border-t border-line">
                  <td className="font-semibold">{providerName(provider.name)}</td>
                  <td className="whitespace-nowrap"><Mark tone={tone}>{text}</Mark></td>
                  <td className="text-right tabular-nums">{provider.answered.toLocaleString('en-US')}</td>
                  <td>{failures.length === 0 ? 'Never' : failures.map(([reason, times]) => `${failureReason(reason)}: ${count(times, 'time')}`).join(', ')}</td>
                </tr>
              );
            })}
          </tbody>
        </table>
      </TableBox>
    </Panel>
  );
}
