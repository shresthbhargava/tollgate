import { useEffect, useRef, useState } from 'react';
import type { ReactNode } from 'react';
import type { Client, Key, NewKey, Team } from '../api';
import { ago, count, usd } from '../format';
import { Button, Dialog, Field, FIELD, Loading, Panel, Problem, TableBox, useAction, useLoad } from '../ui';

type Open = { what: 'create' } | { what: 'turn off'; key: Key } | { what: 'budget'; team: Team } | null;

export function TeamsAndKeys({ client }: { client: Client }) {
  const teams = useLoad(() => client.teams(), [client]);
  const keys = useLoad(() => client.keys(), [client]);
  const [open, setOpen] = useState<Open>(null);
  const [created, setCreated] = useState<NewKey | null>(null);

  const close = () => setOpen(null);
  const changed = () => {
    close();
    void teams.reload();
    void keys.reload();
  };
  const error = teams.error ?? keys.error;

  return (
    <div className="grid gap-8">
      <div className="flex flex-wrap items-center justify-between gap-4">
        <h1>Teams and keys</h1>
        <Button look="primary" onClick={() => setOpen({ what: 'create' })}>Create a key</Button>
      </div>
      {error && <Problem message={error} onRetry={changed} />}
      {!error && !(teams.data && keys.data) && <Loading />}
      {created && <NewKeyNotice key={created.id} created={created} onDone={() => setCreated(null)} />}
      {teams.data && <TeamList teams={teams.data} onChangeBudget={(team) => setOpen({ what: 'budget', team })} />}
      {keys.data && <KeyList keys={keys.data} onTurnOff={(key) => setOpen({ what: 'turn off', key })} />}

      {open?.what === 'create' && (
        <CreateKey client={client} teams={teams.data ?? []} onClose={close} onCreated={(key) => { setCreated(key); changed(); }} />
      )}
      {open?.what === 'turn off' && <TurnOff client={client} target={open.key} onClose={close} onDone={changed} />}
      {open?.what === 'budget' && <ChangeBudget client={client} team={open.team} onClose={close} onDone={changed} />}
    </div>
  );
}

function TeamList({ teams, onChangeBudget }: { teams: Team[]; onChangeBudget: (team: Team) => void }) {
  return (
    <Panel className="pt-5">
      <h2 className="px-5">Teams this month</h2>
      {teams.length === 0 ? <p className="p-5 pt-2 text-muted">No teams yet. A team starts when you create its first key.</p> : (
        <TableBox label="Teams this month">
          <table className="mt-2 w-full">
            <thead>
              <tr>
                <th>Team</th><th className="text-right!">Questions</th><th>Spent of budget</th>
                <th className="text-right!">Working keys</th><th><span className="sr-only">Actions</span></th>
              </tr>
            </thead>
            <tbody>
              {teams.map((team) => (
                <tr key={team.team} className="border-t border-line">
                  <td className="font-semibold">{team.team}</td>
                  <td className="text-right tabular-nums">{team.requests.toLocaleString('en-US')}</td>
                  <td><Budget team={team} /></td>
                  <td className="text-right tabular-nums">{team.activeKeys}</td>
                  <td className="py-1! text-right">
                    <Button look="quiet" aria-label={`Change budget for ${team.team}`} onClick={() => onChangeBudget(team)}>Change budget</Button>
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </TableBox>
      )}
    </Panel>
  );
}

function Budget({ team }: { team: Team }) {
  const used = team.budgetUsd === 0 ? 1 : Math.min(1, team.spentUsd / team.budgetUsd);
  return (
    <div className="min-w-44">
      <p className="whitespace-nowrap">{usd(team.spentUsd)} of {usd(team.budgetUsd)}{team.defaultBudget && ' (default)'}</p>
      <div aria-hidden className="mt-1 h-1.5 max-w-64 overflow-hidden rounded-full bg-line">
        <div className={`h-full ${used >= 1 ? 'bg-fail' : 'bg-provider'}`} style={{ width: `${used * 100}%` }} />
      </div>
      {used >= 1 && <p className="mt-1 text-sm font-semibold text-fail-ink">Used up. Only remembered answers work.</p>}
    </div>
  );
}

function KeyList({ keys, onTurnOff }: { keys: Key[]; onTurnOff: (key: Key) => void }) {
  const [showOff, setShowOff] = useState(false);
  const working = keys.filter((key) => !key.revokedAt);
  const off = keys.filter((key) => key.revokedAt);
  const rows = showOff ? [...working, ...off] : working;
  return (
    <Panel className="pt-5">
      <h2 className="px-5">Keys</h2>
      {working.length === 0 && <p className="p-5 pt-2 text-muted">No working keys. Create one to connect an app.</p>}
      {rows.length > 0 && (
        <TableBox label="Keys">
          <table className="mt-2 w-full">
            <thead>
              <tr><th>Team</th><th>Key</th><th>Limit</th><th>Created</th><th>Last used</th><th><span className="sr-only">Actions</span></th></tr>
            </thead>
            <tbody>
              {rows.map((key) => (
                <tr key={key.id} className={`border-t border-line whitespace-nowrap ${key.revokedAt ? 'text-muted' : ''}`}>
                  <td className="font-semibold">{key.team}</td>
                  <td>{key.hint ? <code>tg_…{key.hint}</code> : 'Made before endings were kept'}</td>
                  <td>{key.rateLimitPerMinute.toLocaleString('en-US')} a minute{key.defaultRateLimit && ' (default)'}</td>
                  <td>{ago(key.createdAt)}</td>
                  <td>{ago(key.lastUsedAt)}</td>
                  {key.revokedAt ? <td className="text-right">Turned off {ago(key.revokedAt).toLowerCase()}</td> : (
                    <td className="py-1! text-right">
                      <Button look="quiet" aria-label={`Turn off the ${key.team} key ${key.hint ? `ending ${key.hint}` : `made ${ago(key.createdAt)}`}`}
                        onClick={() => onTurnOff(key)}>Turn off</Button>
                    </td>
                  )}
                </tr>
              ))}
            </tbody>
          </table>
        </TableBox>
      )}
      {off.length > 0 && (
        <div className="px-4 pb-3">
          <Button look="quiet" aria-expanded={showOff} onClick={() => setShowOff(!showOff)}>
            {showOff ? 'Hide turned-off keys' : `Show ${count(off.length, 'turned-off key')}`}
          </Button>
        </div>
      )}
    </Panel>
  );
}

function NewKeyNotice({ created, onDone }: { created: NewKey; onDone: () => void }) {
  const [copied, setCopied] = useState<'yes' | 'failed' | null>(null);
  const heading = useRef<HTMLHeadingElement>(null);
  // It appears above the list, so bring the person to it.
  useEffect(() => heading.current?.focus(), []);
  const copy = async () => {
    try {
      // Browsers offer this only on https and localhost, and may still refuse.
      await navigator.clipboard.writeText(created.key);
      setCopied('yes');
    } catch {
      setCopied('failed');
    }
  };
  return (
    <section aria-labelledby="new-key" className="grid gap-3 rounded-lg border-2 border-action bg-surface p-5">
      <h2 id="new-key" ref={heading} tabIndex={-1} className="outline-none">Copy the new key for {created.team} now</h2>
      <p>Tollgate keeps only a fingerprint of it, so this is the one time it can be shown.</p>
      <div className="flex flex-wrap gap-3">
        <code className="min-w-0 flex-1 basis-72 rounded-md bg-page px-3 py-2 break-all select-all">{created.key}</code>
        <Button onClick={() => void copy()}>{copied === 'yes' ? 'Copied' : 'Copy'}</Button>
        <Button look="primary" onClick={onDone}>I’ve saved it</Button>
      </div>
      <div role="status" className="sr-only">{copied === 'yes' && 'Key copied'}</div>
      {copied === 'failed' && <Problem message="The browser didn’t allow copying. Select the key above and copy it yourself." />}
      <p className="text-sm text-muted">Apps use it with the address <code className="select-all">{window.location.origin}/v1</code></p>
    </section>
  );
}

function CreateKey({ client, teams, onClose, onCreated }: {
  client: Client; teams: Team[]; onClose: () => void; onCreated: (key: NewKey) => void;
}) {
  const [team, setTeam] = useState('');
  const [limit, setLimit] = useState('');
  const { busy, error, run } = useAction();
  return (
    <Dialog title="Create a key" onClose={onClose}>
      <form className="grid gap-4" onSubmit={(event) => {
        event.preventDefault();
        void run(async () => onCreated(await client.createKey(team.trim(), limit === '' ? null : Number(limit))));
      }}>
        <Field label="Team" hint="An existing team or a new name. A team shares one budget and its remembered answers.">
          {(props) => (
            <>
              <input {...props} list="teams" required maxLength={60} autoComplete="off" value={team} className={FIELD}
                onChange={(event) => setTeam(event.target.value)} />
              <datalist id="teams">{teams.map((one) => <option key={one.team} value={one.team} />)}</datalist>
            </>
          )}
        </Field>
        <Field label="Questions a minute (optional)" hint="Leave empty for the default.">
          {(props) => (
            <input {...props} type="number" min={1} max={1_000_000} step={1} value={limit} className={FIELD}
              onChange={(event) => setLimit(event.target.value)} />
          )}
        </Field>
        {error && <Problem message={error} />}
        <Choices onClose={onClose}><Button type="submit" look="primary" disabled={busy || !team.trim()}>Create the key</Button></Choices>
      </form>
    </Dialog>
  );
}

function TurnOff({ client, target, onClose, onDone }: { client: Client; target: Key; onClose: () => void; onDone: () => void }) {
  const { busy, error, run } = useAction();
  return (
    <Dialog title="Turn off this key?" onClose={onClose}>
      <div className="grid gap-4">
        <p>
          Any app using the <strong>{target.team}</strong> key {target.hint && <>ending <code>{target.hint}</code> </>}stops working at once.
          It can’t be turned on again.
        </p>
        {error && <Problem message={error} />}
        <Choices onClose={onClose}>
          <Button look="danger" disabled={busy} onClick={() => void run(async () => { await client.turnOffKey(target.id); onDone(); })}>
            Turn off the key
          </Button>
        </Choices>
      </div>
    </Dialog>
  );
}

function ChangeBudget({ client, team, onClose, onDone }: { client: Client; team: Team; onClose: () => void; onDone: () => void }) {
  const [amount, setAmount] = useState(String(team.budgetUsd));
  const { busy, error, run } = useAction();
  return (
    <Dialog title={`Budget for ${team.team}`} onClose={onClose}>
      <form className="grid gap-4" onSubmit={(event) => {
        event.preventDefault();
        void run(async () => { await client.setBudget(team.team, Number(amount)); onDone(); });
      }}>
        <Field label="US dollars a month" hint={`Spent this month: ${usd(team.spentUsd)}. With 0, only remembered answers work.`}>
          {(props) => (
            <input {...props} type="number" required min={0} max={1_000_000} step="any" value={amount} className={FIELD}
              onChange={(event) => setAmount(event.target.value)} />
          )}
        </Field>
        {error && <Problem message={error} />}
        <Choices onClose={onClose}><Button type="submit" look="primary" disabled={busy || amount === ''}>Save the budget</Button></Choices>
      </form>
    </Dialog>
  );
}

function Choices({ onClose, children }: { onClose: () => void; children: ReactNode }) {
  return <div className="mt-2 flex flex-wrap justify-end gap-3"><Button onClick={onClose}>Cancel</Button>{children}</div>;
}
