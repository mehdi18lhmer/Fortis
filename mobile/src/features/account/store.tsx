// Account state for sign-up, verification and log-in.
//
// DEMO ONLY: there is no identity service yet (ARCHITECTURE.md §5, §20 — the auth provider is an open
// decision). Nothing leaves the phone, no email or SMS is sent, and the 6-digit code is generated here and
// shown on screen labelled "Demo mode" (§21.8). Passwords are never stored. Replace this module with calls
// to the backend's /v1/auth endpoints when they exist; screens only use the hook below.
import { createContext, useContext, useMemo, useState, type ReactNode } from "react";
import { DEMO_USER } from "../subscriptions/mockData";
import type { Interest } from "./interests";
import { contactKind, forwardingAddressFor, normaliseContact, type ContactKind } from "./validate";

export interface Account {
  name: string;
  contact: string;
  contactKind: ContactKind;
  verified: boolean;
  forwardingAddress: string;
  /** True for the sample account behind "I already have an account". */
  sample: boolean;
}

/** How long before "Resend code" is offered again. */
export const RESEND_SECONDS = 60;

interface AccountStore {
  account: Account | null;
  /** The code a verification would compare against (demo: shown on screen). */
  pendingCode: string | null;
  /** When the current code was sent (ms since epoch). */
  codeSentAt: number | null;
  /** Categories picked in Setup 4 ("What do you pay for?"). Empty when skipped. */
  interests: Interest[];
  setInterests(interests: Interest[]): void;
  signUp(input: { name: string; contact: string }): void;
  resendCode(): void;
  /** True when the code matches; marks the account verified. */
  verify(code: string): boolean;
  logIn(contact: string): void;
  signOut(): void;
}

const AccountContext = createContext<AccountStore | null>(null);

function newCode(): string {
  return String(Math.floor(100000 + Math.random() * 900000));
}

export function AccountProvider({ children }: { children: ReactNode }) {
  const [account, setAccount] = useState<Account | null>(null);
  const [pendingCode, setPendingCode] = useState<string | null>(null);
  const [codeSentAt, setCodeSentAt] = useState<number | null>(null);
  const [interests, setInterests] = useState<Interest[]>([]);

  const store = useMemo<AccountStore>(
    () => ({
      account,
      pendingCode,
      codeSentAt,
      interests,
      setInterests,
      signUp: ({ name, contact }) => {
        const kind = contactKind(contact) ?? "email";
        setAccount({ name: name.trim(), contact: normaliseContact(contact), contactKind: kind, verified: false, forwardingAddress: forwardingAddressFor(name), sample: false });
        setPendingCode(newCode());
        setCodeSentAt(Date.now());
        setInterests([]);
      },
      resendCode: () => {
        setPendingCode(newCode());
        setCodeSentAt(Date.now());
      },
      verify: (code) => {
        if (!account || code !== pendingCode) return false;
        setAccount({ ...account, verified: true });
        setPendingCode(null);
        setCodeSentAt(null);
        return true;
      },
      logIn: (contact) => {
        // Demo: any well-formed contact opens the sample account and its sample data.
        setAccount({
          name: DEMO_USER.fullName,
          contact: normaliseContact(contact),
          contactKind: contactKind(contact) ?? "email",
          verified: true,
          forwardingAddress: DEMO_USER.forwardingAddress,
          sample: true,
        });
        setPendingCode(null);
        setCodeSentAt(null);
      },
      signOut: () => {
        setAccount(null);
        setPendingCode(null);
        setCodeSentAt(null);
        setInterests([]);
      },
    }),
    [account, pendingCode, codeSentAt, interests],
  );

  return <AccountContext.Provider value={store}>{children}</AccountContext.Provider>;
}

export function useAccount(): AccountStore {
  const store = useContext(AccountContext);
  if (!store) throw new Error("useAccount must be used inside <AccountProvider>");
  return store;
}

/** The person shown in Profile and Home: the signed-in account, or the sample user before sign-in. */
export function useDisplayUser(): { name: string; contact: string; forwardingAddress: string } {
  const { account } = useAccount();
  return account
    ? { name: account.name, contact: account.contact, forwardingAddress: account.forwardingAddress }
    : { name: DEMO_USER.fullName, contact: DEMO_USER.email, forwardingAddress: DEMO_USER.forwardingAddress };
}
