import { useEffect, useRef, useState } from 'react';
import type { Dispatch, SetStateAction } from 'react';
import type { Answer, Client, Demo } from '../api';
import { explain } from '../explain';
import { duration, usd } from '../format';
import { Road } from '../Road';
import { Button, Field, FIELD, Panel, Problem, useAction, useLoad } from '../ui';

export interface Asked { id: number; question: string; answer: Answer }

// Measured with nomic-embed-text: the reworded question is 99% similar, and Finland is 100%. So the last
// one is the mistake a plain semantic cache makes, and the details check stops.
const TOUR = [
  { what: 'Ask something', question: 'What is the capital of France?' },
  { what: 'Ask it again', question: 'What is the capital of France?' },
  { what: 'Ask it in other words', question: 'What is the capital city of France?' },
  { what: 'Change one detail', question: 'What is the capital of Finland?' },
];

/** @param demo the visitor's limits, or null for someone who signed in */
export function Playground({ client, demo, asked, setAsked }: {
  client: Client; demo: Demo | null; asked: Asked[]; setAsked: Dispatch<SetStateAction<Asked[]>>;
}) {
  const models = useLoad(async () => (demo ? [] : client.models()), [client, demo]);
  const [question, setQuestion] = useState('');
  const [chosen, setChosen] = useState('');
  const [useMemory, setUseMemory] = useState(true);
  const { busy, error, run } = useAction();
  const model = chosen || models.data?.[0] || '';
  const ready = !busy && (demo !== null || model !== '');

  // On a phone the answers start below the screen, so bring a new one into view.
  const newest = asked[0]?.id;
  const seen = useRef(newest);
  const answers = useRef<HTMLDivElement>(null);
  useEffect(() => {
    if (newest !== seen.current) answers.current?.firstElementChild?.scrollIntoView({ block: 'nearest' });
    seen.current = newest;
  }, [newest]);

  const ask = (text: string) => run(async () => {
    const answer = await (demo ? client.askAsVisitor(text, useMemory) : client.ask(text, model, useMemory));
    setAsked((before) => [{ id: (before[0]?.id ?? 0) + 1, question: text, answer }, ...before]);
  });

  return (
    <div className="grid gap-8">
      <div>
        <h1>Ask a question and see the road it takes</h1>
        {demo
          ? (
            <div className="mt-2 grid max-w-prose gap-2 text-muted">
              <p>Tollgate sits in front of AI providers. It remembers answers, keeps to budgets, and switches provider when one fails.</p>
              <p>
                You can ask {demo.questionsPerHour} questions an hour. Don’t type anything personal: questions go to an AI
                provider and are kept for a day.
              </p>
            </div>
          )
          : (
            <p className="mt-2 max-w-prose text-muted">
              Questions go through the real gateway and can use your providers’ free quota. Remembered answers don’t.
            </p>
          )}
      </div>

      <div className="grid items-start gap-6 lg:grid-cols-[1fr_20rem]">
        <Panel className="p-5">
          <form className="grid gap-4"
            onSubmit={(event) => { event.preventDefault(); if (ready && question.trim()) void ask(question.trim()); }}>
            <Field label="Your question">
              {(props) => (
                <textarea {...props} rows={3} value={question} maxLength={demo?.maxQuestionLength} className={`${FIELD} resize-y py-2`}
                  onChange={(event) => setQuestion(event.target.value)}
                  onKeyDown={(event) => {
                    if (event.key === 'Enter' && !event.shiftKey && !event.nativeEvent.isComposing) {
                      event.preventDefault();
                      event.currentTarget.form?.requestSubmit();
                    }
                  }} />
              )}
            </Field>
            <div className="flex flex-wrap items-end gap-x-6 gap-y-4">
              {!demo && (
                <Field label="Model">
                  {(props) => (
                    <select {...props} value={model} className={FIELD} onChange={(event) => setChosen(event.target.value)}>
                      {models.data?.map((name) => <option key={name}>{name}</option>)}
                    </select>
                  )}
                </Field>
              )}
              <label className="flex min-h-10 items-center gap-2 pt-0.5">
                <input type="checkbox" checked={useMemory} className="size-5 accent-action"
                  onChange={(event) => setUseMemory(event.target.checked)} />
                Use remembered answers
              </label>
              <Button type="submit" look="primary" className="ml-auto" disabled={!ready || !question.trim()}>
                {busy ? 'Asking…' : 'Ask'}
              </Button>
            </div>
          </form>
        </Panel>

        <section aria-labelledby="tour">
          <h2 id="tour">Try these in order</h2>
          <ol className="mt-3 grid gap-2">
            {TOUR.map(({ what, question: text }, i) => (
              <li key={what}>
                <button type="button" disabled={!ready} onClick={() => { setQuestion(text); void ask(text); }}
                  className="flex w-full gap-3 rounded-md border border-line bg-surface px-3 py-2 text-left hover:border-field disabled:opacity-55">
                  <span aria-hidden className="w-3 shrink-0 text-center text-xl font-bold text-muted">{i + 1}</span>
                  <span>
                    <span className="block font-semibold">{what}</span>
                    <span className="text-sm text-muted">{text}</span>
                  </span>
                </button>
              </li>
            ))}
          </ol>
        </section>
      </div>

      {models.error && <Problem message={models.error} onRetry={() => void models.reload()} />}
      {error && <Problem message={error} />}
      <div role="status" className="sr-only">{busy ? 'Asking' : asked[0] ? explain(asked[0].answer).headline : ''}</div>
      {/* New answers go on top. Without this the browser keeps the old ones in place and hides the new one above. */}
      <div ref={answers} className="grid gap-5 [overflow-anchor:none]">{asked.map((one) => <Result key={one.id} {...one} />)}</div>
    </div>
  );
}

function Result({ question, answer }: Asked) {
  const story = explain(answer);
  const cost = answer.headers.get('X-Tollgate-Cost-Usd');
  return (
    <article className="rounded-lg bg-surface p-5 sm:p-6">
      <p className="text-muted">{question}</p>
      <h2 className="mt-1 text-2xl">{story.headline}</h2>
      <p className="mt-1 max-w-prose">{story.detail}</p>
      <div className="my-6"><Road stops={story.stops} /></div>
      {answer.error
        ? <p className="border-l-4 border-fail pl-4">{answer.error}</p>
        : <p className="max-w-prose whitespace-pre-wrap">{answer.text}</p>}
      <dl className="mt-5 flex flex-wrap gap-x-10 gap-y-2 border-t border-line pt-4">
        <div><dt className="text-sm text-muted">Time</dt><dd className="text-xl font-bold">{duration(answer.ms)}</dd></div>
        {cost !== null && (
          <div><dt className="text-sm text-muted">Cost at paid prices</dt><dd className="text-xl font-bold">{usd(Number(cost))}</dd></div>
        )}
      </dl>
    </article>
  );
}
