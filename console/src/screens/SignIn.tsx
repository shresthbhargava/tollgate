import { useState } from 'react';
import type { Client } from '../api';
import { Button, Field, FIELD, Problem, useAction } from '../ui';

export function SignIn({ client, expired, onSignedIn, onBack }: {
  client: Client; expired: boolean; onSignedIn: () => void; onBack?: () => void;
}) {
  const [secret, setSecret] = useState('');
  const { busy, error, run } = useAction();
  return (
    <main className="grid min-h-dvh place-items-center bg-sign p-4">
      <form className="grid w-full max-w-md gap-5 rounded-lg bg-surface p-7"
        onSubmit={(event) => {
          event.preventDefault();
          void run(async () => { await client.signIn(secret.trim()); onSignedIn(); });
        }}>
        <div className="flex items-center gap-3">
          <img src="/icon.svg" alt="" className="size-11" />
          <h1 className="pt-1">Tollgate</h1>
        </div>
        <p>One address in front of every AI provider. It remembers answers, keeps to budgets, and switches provider when one fails.</p>
        {expired && !error && <Problem message="You were signed out because the admin secret is no longer accepted." />}
        {error && <Problem message={error} />}
        <Field label="Admin secret" hint="The ADMIN_SECRET value in your .env file. It stays in this tab until you sign out or close it.">
          {(props) => (
            <input {...props} type="password" autoComplete="off" required autoFocus value={secret} className={FIELD}
              onChange={(event) => setSecret(event.target.value)} />
          )}
        </Field>
        <Button type="submit" look="primary" disabled={busy || !secret.trim()}>{busy ? 'Signing in…' : 'Sign in'}</Button>
        {onBack && <Button look="quiet" onClick={onBack}>Back to the demo</Button>}
      </form>
    </main>
  );
}
