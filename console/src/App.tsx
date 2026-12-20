import { useEffect, useMemo, useState } from 'react';
import { screenIn } from './address';
import { Client } from './api';
import type { Demo } from './api';
import { Overview } from './screens/Overview';
import { Playground } from './screens/Playground';
import type { Asked } from './screens/Playground';
import { Requests } from './screens/Requests';
import { SignIn } from './screens/SignIn';
import { TeamsAndKeys } from './screens/TeamsAndKeys';
import { Loading } from './ui';

const SCREENS = { playground: 'Playground', overview: 'Overview', teams: 'Teams and keys', requests: 'Requests' } as const;
type Screen = keyof typeof SCREENS;

function currentScreen(): Screen {
  const name = screenIn(window.location.hash);
  return Object.hasOwn(SCREENS, name) ? name as Screen : 'playground';
}

function useScreen(): Screen {
  const [screen, setScreen] = useState(currentScreen);
  useEffect(() => {
    const update = () => {
      setScreen(currentScreen());
      window.scrollTo(0, 0);
    };
    window.addEventListener('hashchange', update);
    return () => window.removeEventListener('hashchange', update);
  }, []);
  return screen;
}

export function App() {
  const [expired, setExpired] = useState(false);
  const [signedIn, setSignedIn] = useState(() => new Client(sessionStorage, fetch, () => {}).signedIn);
  const client = useMemo(() => new Client(sessionStorage, (path, init) => fetch(path, init), () => {
    setSignedIn(false);
    setExpired(true);
  }), []);
  const asked = useScreen();
  // Undefined until the gateway has said whether visitors are welcome.
  const [demo, setDemo] = useState<Demo | null>();
  const [wantsSignIn, setWantsSignIn] = useState(false);
  useEffect(() => { void client.demo().then(setDemo); }, [client]);

  const visiting = !signedIn && !!demo && !wantsSignIn && !expired;
  const screen = visiting && asked === 'teams' ? 'playground' : asked;
  useEffect(() => {
    document.title = signedIn || visiting ? `${SCREENS[screen]} - Tollgate` : 'Sign in - Tollgate';
  }, [screen, signedIn, visiting]);

  if (!signedIn && demo === undefined) return <div className="p-8"><Loading /></div>;
  if (!signedIn && !visiting) {
    const leave = () => { setExpired(false); setWantsSignIn(false); };
    return (
      <SignIn client={client} expired={expired} onSignedIn={() => { setSignedIn(true); leave(); }}
        {...(demo ? { onBack: leave } : {})} />
    );
  }

  const signOut = async () => {
    await client.signOut();
    setSignedIn(false);
  };
  return visiting
    ? <Console key="visitor" client={client} screen={screen} demo={demo} onLeave={() => setWantsSignIn(true)} />
    : <Console key="owner" client={client} screen={screen} demo={null} onLeave={() => void signOut()} />;
}

/**
 * The screens. They go away when the session ends, and the answers go with them.
 * @param demo the visitor's limits, or null for someone who signed in
 */
function Console({ client, screen, demo, onLeave }: {
  client: Client; screen: Screen; demo: Demo | null; onLeave: () => void;
}) {
  // Kept here so the answers survive a look at another screen.
  const [asked, setAsked] = useState<Asked[]>([]);
  return (
    <>
      <a href="#main" onClick={(event) => { event.preventDefault(); document.getElementById('main')?.focus(); }}
        className="sr-only focus:not-sr-only focus:absolute focus:z-10 focus:bg-surface focus:p-3">Skip to content</a>
      <header className="bg-sign text-on-sign">
        <div className="mx-auto flex max-w-6xl flex-wrap items-center gap-x-8 gap-y-2 px-4 py-3 sm:px-6">
          <p className="flex items-center gap-2.5 text-2xl font-extrabold tracking-tight">
            <img src="/icon.svg" alt="" className="size-8 rounded-md ring-2 ring-white" />
            <span className="pt-1">Tollgate</span>
          </p>
          <nav aria-label="Screens" className="order-last w-full py-1 md:order-none md:w-auto md:flex-1">
            <ul className="-mx-1.5 flex flex-wrap gap-y-1 sm:mx-0 sm:gap-x-1">
              {Object.entries(SCREENS).filter(([name]) => !demo || name !== 'teams').map(([name, label]) => (
                <li key={name}>
                  <a href={`#/${name}`} aria-current={name === screen ? 'page' : undefined}
                    className="block rounded-md px-1.5 pt-2 pb-1.5 text-[0.9rem] font-semibold sm:px-3 sm:text-base whitespace-nowrap not-aria-[current=page]:hover:bg-white/15 aria-[current=page]:bg-on-sign aria-[current=page]:text-sign-ink">
                    {label}
                  </a>
                </li>
              ))}
            </ul>
          </nav>
          <button type="button" onClick={onLeave}
            className="ml-auto min-h-10 rounded-md px-3 pt-0.5 font-semibold hover:bg-white/15">{demo ? 'Sign in' : 'Sign out'}</button>
        </div>
      </header>
      <main id="main" tabIndex={-1} className="mx-auto max-w-6xl px-4 py-8 outline-none sm:px-6">
        {screen === 'playground' && <Playground client={client} demo={demo} asked={asked} setAsked={setAsked} />}
        {screen === 'overview' && <Overview client={client} />}
        {screen === 'teams' && <TeamsAndKeys client={client} />}
        {screen === 'requests' && <Requests client={client} />}
      </main>
    </>
  );
}
