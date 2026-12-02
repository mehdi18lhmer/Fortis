// A small data-loading hook with the four screen states (loading, error, empty, content).
//
// - The first load shows `loading`; a reload keeps the old `data` on screen (`refreshing`).
// - A failed reload keeps the old data AND sets `error`, so the screen can show a small banner.
// - Leaving the screen (or changing what is loaded) cancels the request (AbortController).
//
// How it avoids flicker and stale data without setState inside the effect: every load has a KEY.
//   dataKey    = what is being loaded (the deps). Data for another dataKey is never shown.
//   requestKey = dataKey + reload count. While the last settled request is not the current one, a load
//                is running.
// Enough for a few read screens; if the app grows many queries, TanStack Query is the next step.
import { useCallback, useEffect, useEffectEvent, useMemo, useState } from "react";

export interface Remote<T> {
  data: T | undefined;
  error: unknown;
  /** True only while the FIRST load for these deps runs (no data yet). */
  loading: boolean;
  /** True while a reload runs and the previous data is still shown. */
  refreshing: boolean;
  reload(): void;
}

interface Settled<T> {
  dataKey: object;
  requestKey: object;
  data: T | undefined;
  error: unknown;
}

/**
 * @param load    fetches the data; receives an AbortSignal
 * @param deps    up to two values; when one changes, the data is loaded again (e.g. [session, id]).
 *                A fixed size keeps the hook's dependency list static, as React requires.
 * @param enabled false = do not load (e.g. not signed in yet)
 */
export function useRemote<T>(
  load: (signal: AbortSignal) => Promise<T>,
  deps: readonly [unknown, unknown?],
  enabled = true,
): Remote<T> {
  const [reloads, setReloads] = useState(0);
  const [settled, setSettled] = useState<Settled<T> | null>(null);

  // A new object each time the deps change / each reload: its identity IS the key.
  const [first, second] = deps;
  // eslint-disable-next-line react-hooks/exhaustive-deps -- the identity of the deps is the whole point
  const dataKey = useMemo(() => ({}), [enabled, first, second]);
  const requestKey = useMemo(() => ({ dataKey, reloads }), [dataKey, reloads]);

  // Always calls the latest `load` without making it an effect dependency.
  const run = useEffectEvent((signal: AbortSignal) => load(signal));

  useEffect(() => {
    if (!enabled) return;
    const controller = new AbortController();
    run(controller.signal).then(
      (data) => {
        if (!controller.signal.aborted) setSettled({ dataKey, requestKey, data, error: undefined });
      },
      (error: unknown) => {
        if (controller.signal.aborted) return;
        // Keep the previous data of the SAME deps, so a failed refresh does not blank the screen.
        setSettled((previous) => ({
          dataKey,
          requestKey,
          data: previous?.dataKey === dataKey ? previous.data : undefined,
          error,
        }));
      },
    );
    return () => controller.abort();
  }, [enabled, dataKey, requestKey]);

  const reload = useCallback(() => setReloads((n) => n + 1), []);

  const sameData = enabled && settled?.dataKey === dataKey;
  const data = sameData ? settled.data : undefined;
  const running = enabled && settled?.requestKey !== requestKey;
  return {
    data,
    error: sameData && !running ? settled.error : undefined,
    loading: running && data === undefined,
    refreshing: running && data !== undefined,
    reload,
  };
}
