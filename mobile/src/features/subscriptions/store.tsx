// Guest-only on-device receipt state. Signed-in subscription records come from the Fortis API,
// with PostgreSQL as the source of truth (ARCHITECTURE.md §5, §11).

import type { PlanOption, Subscription, SubscriptionAlert, SubscriptionCategory } from "@fortis/contracts";
import { createContext, useCallback, useContext, useEffect, useMemo, useReducer, useRef, type ReactNode } from "react";
import { useApiSession } from "../../api/session";
import type { ReceiptDraft } from "./receipt";
import { slug } from "./selectors";

export type SourceKey = "forwarding" | "gmail" | "appUsage";

export interface SubscriptionsState {
  subscriptions: Subscription[];
  alerts: SubscriptionAlert[];
  /** Monthly totals for the months before this one, oldest first (minor units). */
  spendHistory: number[];
  sources: Record<SourceKey, boolean>;
  monitoringPaused: boolean;
  hideAmounts: boolean;
  /** Days before a renewal that reminders fire. */
  reminderDays: number;
  /** Subscriptions whose AI insight the customer dismissed with "Not now". */
  dismissedInsights: string[];
}

type Action =
  | { type: "KEEP_PLAN"; id: string }
  | { type: "SET_REMINDER"; id: string; at: string | undefined }
  | { type: "CHOOSE_PLAN"; id: string; option: PlanOption }
  | { type: "SAVE_RECEIPT"; id: string; draft: Required<Pick<ReceiptDraft, "merchant" | "price" | "cycle" | "nextRenewalAt">> & ReceiptDraft; text: string; now: string }
  | { type: "MARK_READ"; id: string }
  | { type: "MARK_ALL_READ" }
  | { type: "DISMISS_INSIGHT"; id: string }
  | { type: "SET_SOURCE"; key: SourceKey; on: boolean }
  | { type: "SET_PAUSED"; on: boolean }
  | { type: "TOGGLE_HIDE_AMOUNTS" }
  | { type: "SET_REMINDER_DAYS"; days: number };

type ProfileAction = { profileKey: string; action: Action } | { type: "CLEAR_PROFILE"; profileKey: string };
type ProfileStates = Record<string, SubscriptionsState>;

const CATEGORY_HINTS: Record<string, SubscriptionCategory[]> = {
  canva: ["DESIGN"], adobe: ["DESIGN"], figma: ["DESIGN"],
  netflix: ["STREAMING", "VIDEO"], "disney+": ["STREAMING", "VIDEO"], shahid: ["STREAMING", "VIDEO"], osn: ["STREAMING", "VIDEO"], youtube: ["STREAMING", "VIDEO"],
  spotify: ["STREAMING", "MUSIC"], deezer: ["STREAMING", "MUSIC"], anghami: ["STREAMING", "MUSIC"],
  notion: ["PRODUCTIVITY"], microsoft: ["PRODUCTIVITY"], dropbox: ["PRODUCTIVITY"], chatgpt: ["PRODUCTIVITY"], openai: ["PRODUCTIVITY"],
};

function reducer(state: SubscriptionsState, action: Action): SubscriptionsState {
  const update = (id: string, patch: (s: Subscription) => Subscription) => state.subscriptions.map((s) => (s.id === id ? patch(s) : s));

  switch (action.type) {
    case "KEEP_PLAN":
      return { ...state, subscriptions: update(action.id, (s) => ({ ...s, review: "NONE" })) };

    case "SET_REMINDER":
      return { ...state, subscriptions: update(action.id, (s) => ({ ...s, reminderAt: action.at })) };

    case "CHOOSE_PLAN":
      return {
        ...state,
        subscriptions: update(action.id, (s) => ({
          ...s,
          plan: action.option.name,
          name: `${s.merchant} ${action.option.name}`.replace(`${s.merchant} ${s.merchant}`, s.merchant),
          price: action.option.price,
          cycle: action.option.cycle,
          review: "NONE",
        })),
        alerts: state.alerts.map((a) => (a.subscriptionId === action.id && a.kind === "NEEDS_INFO" ? { ...a, read: true } : a)),
      };

    case "SAVE_RECEIPT": {
      const { draft, id } = action;
      const existing = state.subscriptions.find((s) => s.id === id);
      const name = draft.plan ? `${draft.merchant} ${draft.plan}` : draft.merchant;
      const saved: Subscription = {
        id,
        merchant: draft.merchant,
        plan: draft.plan ?? existing?.plan ?? "",
        name,
        price: draft.price,
        cycle: draft.cycle,
        nextRenewalAt: draft.nextRenewalAt,
        categories: existing?.categories ?? CATEGORY_HINTS[draft.merchant.toLowerCase()] ?? ["OTHER"],
        review: existing?.review ?? "NONE",
        source: "PASTED_TEXT",
        receiptText: action.text,
        reminderAt: existing?.reminderAt,
        usage: existing?.usage ?? null,
      };
      const alert: SubscriptionAlert = { id: `saved-${id}-${action.now}`, kind: "SAVED", subscriptionId: id, createdAt: action.now, read: true };
      return {
        ...state,
        subscriptions: existing ? update(id, () => saved) : [...state.subscriptions, saved],
        alerts: [alert, ...state.alerts],
      };
    }

    case "MARK_READ":
      return { ...state, alerts: state.alerts.map((a) => (a.id === action.id ? { ...a, read: true } : a)) };

    case "MARK_ALL_READ":
      return { ...state, alerts: state.alerts.map((a) => ({ ...a, read: true })) };

    case "DISMISS_INSIGHT":
      return { ...state, dismissedInsights: [...state.dismissedInsights, action.id] };

    case "SET_SOURCE":
      if (state.sources[action.key] === action.on) return state; // no change, no re-render
      return { ...state, sources: { ...state.sources, [action.key]: action.on } };

    case "SET_PAUSED":
      return { ...state, monitoringPaused: action.on };

    case "TOGGLE_HIDE_AMOUNTS":
      return { ...state, hideAmounts: !state.hideAmounts };

    case "SET_REMINDER_DAYS":
      return { ...state, reminderDays: action.days };

  }
}

export function subscriptionsProfileKey(userId: string | null): string {
  return userId ? `account:${userId}` : "guest";
}

export function subscriptionsProfilesReducer(state: ProfileStates, action: ProfileAction): ProfileStates {
  if ("type" in action) {
    if (!Object.hasOwn(state, action.profileKey)) return state;
    const next = { ...state };
    delete next[action.profileKey];
    return next;
  }
  const profile = state[action.profileKey] ?? initialState();
  return { ...state, [action.profileKey]: reducer(profile, action.action) };
}

function initialState(): SubscriptionsState {
  return {
    subscriptions: [],
    alerts: [],
    spendHistory: [],
    sources: { forwarding: false, gmail: false, appUsage: false },
    monitoringPaused: false,
    hideAmounts: false,
    reminderDays: 3,
    dismissedInsights: [],
  };
}

const EMPTY_STATE = initialState();

interface Store {
  state: SubscriptionsState;
  keepPlan(id: string): void;
  setReminder(id: string, at: string | undefined): void;
  choosePlan(id: string, option: PlanOption): void;
  /** Saves an on-device receipt entry; returns its local id. */
  saveReceipt(draft: Required<Pick<ReceiptDraft, "merchant" | "price" | "cycle" | "nextRenewalAt">> & ReceiptDraft, text: string): string;
  markRead(id: string): void;
  markAllRead(): void;
  dismissInsight(id: string): void;
  setSource(key: SourceKey, on: boolean): void;
  setPaused(on: boolean): void;
  toggleHideAmounts(): void;
  setReminderDays(days: number): void;
  deleteAll(): void;
}

const StoreContext = createContext<Store | null>(null);

export function SubscriptionsProvider({ children }: { children: ReactNode }) {
  const { session } = useApiSession();
  const profileKey = subscriptionsProfileKey(session?.userId ?? null);
  const previousProfileKey = useRef(profileKey);
  const [profiles, dispatch] = useReducer(
    subscriptionsProfilesReducer,
    undefined,
    () => ({ guest: initialState() }),
  );
  useEffect(() => {
    const previous = previousProfileKey.current;
    previousProfileKey.current = profileKey;
    if (previous !== profileKey && previous !== "guest") {
      dispatch({ type: "CLEAR_PROFILE", profileKey: previous });
    }
  }, [profileKey]);
  const state = profiles[profileKey] ?? EMPTY_STATE;
  const apply = useCallback((action: Action) => dispatch({ profileKey, action }), [dispatch, profileKey]);

  const store = useMemo<Store>(
    () => ({
      state,
      keepPlan: (id) => apply({ type: "KEEP_PLAN", id }),
      setReminder: (id, at) => apply({ type: "SET_REMINDER", id, at }),
      choosePlan: (id, option) => apply({ type: "CHOOSE_PLAN", id, option }),
      saveReceipt: (draft, text) => {
        const existing = state.subscriptions.find((s) => s.merchant.toLowerCase() === draft.merchant.toLowerCase());
        const id = existing?.id ?? slug(draft.merchant);
        apply({ type: "SAVE_RECEIPT", id, draft, text, now: new Date().toISOString() });
        return id;
      },
      markRead: (id) => apply({ type: "MARK_READ", id }),
      markAllRead: () => apply({ type: "MARK_ALL_READ" }),
      dismissInsight: (id) => apply({ type: "DISMISS_INSIGHT", id }),
      setSource: (key, on) => apply({ type: "SET_SOURCE", key, on }),
      setPaused: (on) => apply({ type: "SET_PAUSED", on }),
      toggleHideAmounts: () => apply({ type: "TOGGLE_HIDE_AMOUNTS" }),
      setReminderDays: (days) => apply({ type: "SET_REMINDER_DAYS", days }),
      deleteAll: () => dispatch({ type: "CLEAR_PROFILE", profileKey }),
    }),
    [state, apply, dispatch, profileKey],
  );

  return <StoreContext.Provider value={store}>{children}</StoreContext.Provider>;
}

export function useSubscriptions(): Store {
  const store = useContext(StoreContext);
  if (!store) throw new Error("useSubscriptions must be used inside <SubscriptionsProvider>");
  return store;
}

export function useSubscription(id: string | undefined): Subscription | undefined {
  const { state } = useSubscriptions();
  return state.subscriptions.find((s) => s.id === id);
}
