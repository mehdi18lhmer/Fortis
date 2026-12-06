import { createContext, useContext, useMemo, useState, type ReactNode } from "react";
import { useApiSession } from "../../api/session";
import type { Interest } from "./interests";

export interface Account {
  name: string;
  contact: string;
  /** Personal receipt-forwarding address, assigned by the backend. Null until it has one. */
  forwardingAddress: string | null;
}

interface AccountStore {
  account: Account | null;
  /** Categories picked in Setup 3 ("What do you pay for?"). Empty when skipped. */
  interests: Interest[];
  setInterests(interests: Interest[]): void;
  signOut(): Promise<void>;
}

const AccountContext = createContext<AccountStore | null>(null);

export function AccountProvider({ children }: { children: ReactNode }) {
  const { session, signOut } = useApiSession();
  const [interests, setInterests] = useState<Interest[]>([]);

  const store = useMemo<AccountStore>(
    () => ({
      account: session?.kind === "oidc" ? {
        name: session.name, contact: session.email, forwardingAddress: null,
      } : null,
      interests,
      setInterests,
      signOut: async () => {
        await signOut();
        setInterests([]);
      },
    }),
    [session, signOut, interests],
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
