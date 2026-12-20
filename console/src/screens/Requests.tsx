import { Fragment, useState } from 'react';
import type { Client, PastRequest } from '../api';
import { failureReason } from '../explain';
import { dateTime, duration, providerName, usd } from '../format';
import { Button, Field, FIELD, Mark, Panel, Problem, TableBox, useAction, useLoad } from '../ui';

const RESULTS = [
  ['', 'Anything'], ['failed', 'Not answered'], ['exact', 'From memory, same question'], ['semantic', 'From memory, reworded'],
  ['guard', 'Similar question refused'], ['miss', 'New question'], ['skip', 'Memory not used'],
] as const;

export function Requests({ client }: { client: Client }) {
  const [team, setTeam] = useState('');
  const [result, setResult] = useState('');
  const teams = useLoad(() => client.teams(), [client]);
  const filters = { team, ...(result === 'failed' ? { failed: 'true' } : { cache: result }) };
  const { data, error, reload } = useLoad(() => client.requests(filters), [client, team, result]);

  return (
    <div className="grid gap-6">
      <div className="flex flex-wrap items-end justify-between gap-4">
        <div>
          <h1>Requests</h1>
          <p className="mt-2 text-muted">What happened to each one. The questions and answers are never part of this history.</p>
        </div>
        <Button onClick={() => void reload()}>Refresh</Button>
      </div>
      <div className="flex flex-wrap gap-4">
        <Field label="Team">
          {(props) => (
            <select {...props} value={team} className={FIELD} onChange={(event) => setTeam(event.target.value)}>
              <option value="">All teams</option>
              {teams.data?.map((one) => <option key={one.team}>{one.team}</option>)}
            </select>
          )}
        </Field>
        <Field label="What happened">
          {(props) => (
            <select {...props} value={result} className={FIELD} onChange={(event) => setResult(event.target.value)}>
              {RESULTS.map(([value, label]) => <option key={value} value={value}>{label}</option>)}
            </select>
          )}
        </Field>
      </div>
      {error && <Problem message={error} onRetry={() => void reload()} />}
      {data && (data.requests.length === 0
        ? <Panel className="p-5"><p className="text-muted">{team || result ? 'No requests match these filters.' : 'No requests yet. Ask something in the playground first.'}</p></Panel>
        // A new key for new data, so pages loaded under other filters are dropped.
        : <History key={`${team} ${result} ${data.requests[0]?.id}`} client={client} filters={filters} first={data.requests} next={data.next} />)}
    </div>
  );
}

function History({ client, filters, first, next }: {
  client: Client; filters: Record<string, string>; first: PastRequest[]; next: string | null;
}) {
  const [older, setOlder] = useState<PastRequest[]>([]);
  const [cursor, setCursor] = useState(next);
  const [open, setOpen] = useState<string | null>(null);
  const { busy, error, run } = useAction();
  return (
    <Panel className="pt-2">
      <TableBox label="Requests">
        <table className="w-full">
          <thead>
            <tr>
              <th>Time</th><th>Team</th><th>What happened</th><th className="text-right!">Took</th>
              <th className="text-right!">Cost</th><th><span className="sr-only">Details</span></th>
            </tr>
          </thead>
          <tbody>
            {[...first, ...older].map((request) => (
              <Fragment key={request.id}>
                <tr className="border-t border-line">
                  <td className="whitespace-nowrap tabular-nums">{dateTime(request.occurredAt)}</td>
                  <td>{request.team}</td>
                  <td className="min-w-56"><Outcome request={request} /></td>
                  <td className="text-right whitespace-nowrap tabular-nums">{duration(request.latencyMs)}</td>
                  <td className="text-right whitespace-nowrap tabular-nums">{usd(request.costUsd)}</td>
                  <td className="py-1! text-right">
                    <Button look="quiet" aria-expanded={open === request.id} aria-label={`Details of the request at ${dateTime(request.occurredAt)}`}
                      onClick={() => setOpen(open === request.id ? null : request.id)}>{open === request.id ? 'Hide' : 'Details'}</Button>
                  </td>
                </tr>
                {open === request.id && <tr><td colSpan={6} className="pb-5"><Details request={request} /></td></tr>}
              </Fragment>
            ))}
          </tbody>
        </table>
      </TableBox>
      {error && <div className="p-4"><Problem message={error} /></div>}
      {cursor && (
        <div className="p-4 text-center">
          <Button disabled={busy} onClick={() => void run(async () => {
            const page = await client.requests({ ...filters, before: cursor });
            setOlder((before) => [...before, ...page.requests]);
            setCursor(page.next);
          })}>{busy ? 'Loading…' : 'Show older requests'}</Button>
        </div>
      )}
    </Panel>
  );
}

const REFUSALS: Record<number, string> = { 400: 'The request was wrong', 402: 'Over budget', 429: 'Rate limit reached' };

function Outcome({ request }: { request: PastRequest }) {
  if (request.status >= 400) return <Mark tone="fail">{REFUSALS[request.status] ?? 'Not answered'}</Mark>;
  if (request.errorType) return <Mark tone="fail">The answer was cut off</Mark>;
  if (request.cache === 'exact') return <Mark tone="memory">From memory, same question</Mark>;
  if (request.cache === 'semantic') return <Mark tone="memory">From memory, reworded</Mark>;
  return (
    <Mark tone="provider">
      Answered by {providerName(request.provider ?? 'a provider')}{request.failedProviders.length > 0 && ', the backup'}
      {request.cache === 'guard' && '. Similar question refused.'}
    </Mark>
  );
}

function Details({ request }: { request: PastRequest }) {
  const used = request.promptTokens + request.completionTokens > 0;
  const asked = `Asked for ${request.route === 'direct' ? 'one provider' : request.route ?? 'an unknown model'}`;
  const facts: [string, string][] = [
    ['Request id', request.id],
    ['Model', request.model ? `${request.model}. ${asked}.` : `${asked}.`],
    ['Status', `${request.status}${request.errorType ? ` (${request.errorType})` : ''}`],
    ['Passed over', request.failedProviders.map((failure) => {
      const [name = '', reason = ''] = failure.split(':');
      return `${providerName(name)} (${failureReason(reason).toLowerCase()})`;
    }).join(', ') || 'No provider'],
    ['Tokens', !used ? 'None used' : `${request.promptTokens.toLocaleString('en-US')} in, ${request.completionTokens.toLocaleString('en-US')} out${request.tokensEstimated ? ' (estimate)' : ''}`],
    ['Saved (estimate)', usd(request.savedUsd)],
  ];
  return (
    <dl className="grid gap-x-8 gap-y-2 rounded-md bg-page p-4 sm:grid-cols-2">
      {facts.map(([name, value]) => (
        <div key={name}><dt className="text-sm text-muted">{name}</dt><dd className="break-words">{value}</dd></div>
      ))}
    </dl>
  );
}
