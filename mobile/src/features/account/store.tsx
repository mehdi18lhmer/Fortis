import { createContext, useContext, useMemo, useState, type ReactNode } from "react";
import { useApiSession } from "../../api/session";
import type { Interest } from "./interests";
import type { ContactKind } from "./validate";

export interface Account {
  name: string;
  contact: string;
  contactKind: ContactKind;
  verified: boolean;
  /** Personal receipt-forwarding address, assigned by the backend. Null until it has one. */
  forwardingAddress: string | null;
}

/** How long before "Resend code" is offered again. */
export const RESEND_SECONDS = 60;

/** What an auth call returned. "unavailable" means the Fortis server can't handle it (yet). */
export type AuthResult = "ok" | "wrong-code" | "unavailable";

interface AccountStore {
  account: Account | null;
  /** When the current verification code was sent (ms since epoch). */
  codeSentAt: number | null;
  /** Categories picked in Setup 4 ("What do you pay for?"). Empty when skipped. */
  interests: Interest[];
  setInterests(interests: Interest[]): void;
  signUp(input: { name: string; contact: string; password: string }): Promise<AuthResult>;
  resendCode(): Promise<AuthResult>;
  /** "ok" when the code matches and the account is now verified. */
  verify(code: string): Promise<AuthResult>;
  logIn(input: { contact: string; password: string }): Promise<AuthResult>;
  signOut(): Promise<void>;
}

const AccountContext = createContext<AccountStore | null>(null);

/** Placeholder for the identity service calls. Replace with requests to the backend's auth endpoints. */
async function notConnected(): Promise<AuthResult> {
  return "unavailable";
}

export function AccountProvider({ children }: { children: ReactNode }) {
  const { session, signOut } = useApiSession();
  const [codeSentAt, setCodeSentAt] = useState<number | null>(null);
  const [interests, setInterests] = useState<Interest[]>([]);

  const store = useMemo<AccountStore>(
    () => ({
      account: session?.kind === "oidc" ? {
        name: session.name, contact: session.email, contactKind: "email",
        verified: true, forwardingAddress: null,
      } : null,
      codeSentAt,
      interests,
      setInterests,
      signUp: notConnected,
      resendCode: notConnected,
      verify: notConnected,
      logIn: notConnected,
      signOut: async () => {
        await signOut();
        setCodeSentAt(null);
        setInterests([]);
      },
    }),
    [session, signOut, codeSentAt, interests],
  );

  return <AccountContext.Provider value={store}>{children}</AccountContext.Provider>;
}

export function useAccount(): AccountStore {
  const store = useContext(AccountContext);
  if (!store) throw new Error("useAccount must be used inside <AccountProvider>");
  return store;
}

/** The person shown in Profile and Home. Empty values until someone is signed in. */
export function useDisplayUser(): { name: string; contact: string; forwardingAddress: string | null } {
  const { account } = useAccount();
  return {
    name: account?.name ?? "",
    contact: account?.contact ?? "",
    forwardingAddress: account?.forwardingAddress ?? null,
  };
}
