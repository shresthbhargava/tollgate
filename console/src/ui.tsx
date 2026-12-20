import { useCallback, useEffect, useId, useLayoutEffect, useRef, useState } from 'react';
import type { ButtonHTMLAttributes, ReactNode } from 'react';

const BUTTON = {
  primary: 'bg-action text-white hover:bg-action-hover px-4',
  danger: 'bg-danger text-white hover:brightness-90 px-4',
  plain: 'border border-field hover:bg-page px-4',
  quiet: 'underline underline-offset-4 decoration-field hover:decoration-ink px-1',
};

export function Button({ look = 'plain', className = '', ...props }:
  ButtonHTMLAttributes<HTMLButtonElement> & { look?: keyof typeof BUTTON }) {
  return (
    <button type="button" {...props}
      className={`min-h-10 rounded-md pt-0.5 font-semibold whitespace-nowrap disabled:opacity-55 ${BUTTON[look]} ${className}`} />
  );
}

export const FIELD = 'min-h-10 w-full rounded-md border border-field bg-surface px-3 pt-0.5 text-ink';

export function Field({ label, hint, children }: {
  label: string; hint?: string; children: (props: { id: string; 'aria-describedby'?: string }) => ReactNode;
}) {
  const id = useId();
  return (
    <div className="grid content-start gap-1">
      <label htmlFor={id} className="font-semibold">{label}</label>
      {children(hint ? { id, 'aria-describedby': `${id}-hint` } : { id })}
      {hint && <p id={`${id}-hint`} className="text-sm text-muted">{hint}</p>}
    </div>
  );
}

export function Panel({ children, className = '' }: { children: ReactNode; className?: string }) {
  return <section className={`min-w-0 rounded-lg bg-surface ${className}`}>{children}</section>;
}

/**
 * A table that scrolls inside its own box on a narrow screen. Focusable, so the keyboard can scroll it.
 * "relative" keeps the hidden headings inside too: without it they make the whole page scroll sideways.
 */
export function TableBox({ label, children }: { label: string; children: ReactNode }) {
  return <div role="region" aria-label={label} tabIndex={0} className="relative overflow-x-auto pb-2">{children}</div>;
}

export function Problem({ message, onRetry }: { message: string; onRetry?: () => void }) {
  return (
    <div role="alert" className="flex flex-wrap items-center gap-x-4 gap-y-2 rounded-md border-l-4 border-fail bg-surface px-4 py-3">
      <p>{message}</p>
      {onRetry && <Button onClick={onRetry}>Try again</Button>}
    </div>
  );
}

export function Loading() {
  return <p role="status" className="loading text-muted">Loading…</p>;
}

/** Colour plus words: the dot alone would mean nothing to someone who can't tell the colours apart. */
export function Mark({ tone, children }: { tone: 'provider' | 'memory' | 'fail' | 'none'; children: ReactNode }) {
  const dot = { provider: 'bg-provider', memory: 'bg-memory', fail: 'bg-fail', none: 'border-2 border-field' }[tone];
  return (
    <span className="inline-flex items-baseline gap-2">
      <span aria-hidden className={`size-2.5 shrink-0 rounded-full ${dot}`} /><span>{children}</span>
    </span>
  );
}

/** The browser's own dialog: it keeps the keyboard inside, closes on Escape and returns focus. */
export function Dialog({ title, onClose, children }: { title: string; onClose: () => void; children: ReactNode }) {
  const ref = useRef<HTMLDialogElement>(null);
  const id = useId();
  // A layout effect, because it must close while it is still on the page. Otherwise the browser can't
  // give the keyboard back to the button that opened it.
  useLayoutEffect(() => {
    const dialog = ref.current;
    dialog?.showModal();
    return () => dialog?.close();
  }, []);
  return (
    <dialog ref={ref} aria-labelledby={id} onCancel={(event) => { event.preventDefault(); onClose(); }}
      className="m-auto w-[min(28rem,calc(100vw-2rem))] rounded-lg bg-surface p-6 text-ink">
      <h2 id={id} className="mb-4">{title}</h2>
      {children}
    </dialog>
  );
}

/** Loads something, and again when the inputs change. Only the newest answer counts. */
export function useLoad<T>(load: () => Promise<T>, inputs: unknown[]) {
  const [data, setData] = useState<T | null>(null);
  const [error, setError] = useState<string | null>(null);
  const newest = useRef(0);
  const reload = useCallback(async () => {
    const mine = ++newest.current;
    try {
      const loaded = await load();
      if (mine === newest.current) { setData(loaded); setError(null); }
    } catch (e) {
      if (mine === newest.current) setError(e instanceof Error ? e.message : String(e));
    }
  }, inputs);
  useEffect(() => {
    void reload();
    return () => { newest.current++; };
  }, [reload]);
  return { data, error, reload };
}

/** Runs something the user asked for, and keeps track of whether it is busy or failed. */
export function useAction() {
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const run = async (action: () => Promise<void>) => {
    setBusy(true);
    setError(null);
    try {
      await action();
    } catch (e) {
      setError(e instanceof Error ? e.message : String(e));
    } finally {
      setBusy(false);
    }
  };
  return { busy, error, run };
}
