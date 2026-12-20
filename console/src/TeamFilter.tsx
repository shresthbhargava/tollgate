import type { Client } from './api';
import { Field, FIELD, useLoad } from './ui';

export function TeamFilter({ client, team, onChange }: { client: Client; team: string; onChange: (team: string) => void }) {
  const { data } = useLoad(() => client.teams(), [client]);
  const names = data?.map((one) => one.team) ?? [];
  // A team from the address may not be in the list. Show it anyway, so the screen never says "All teams" wrongly.
  const shown = team && !names.includes(team) ? [team, ...names] : names;
  return (
    <Field label="Team">
      {(props) => (
        <select {...props} value={team} className={FIELD} onChange={(event) => onChange(event.target.value)}>
          <option value="">All teams</option>
          {shown.map((name) => <option key={name}>{name}</option>)}
        </select>
      )}
    </Field>
  );
}
