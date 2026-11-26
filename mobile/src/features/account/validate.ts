// Sign-up / log-in input checks. Pure functions so they are easy to test; the server re-validates
// everything once the identity module exists (ARCHITECTURE.md §5, §11.3).

export type ContactKind = "email" | "phone";

const EMAIL = /^[^\s@]+@[^\s@]+\.[^\s@]{2,}$/;

/** "name@example.com" → email; "+212 6 12 34 56 78" / "0612345678" → phone; anything else → null. */
export function contactKind(raw: string): ContactKind | null {
  const value = raw.trim();
  if (EMAIL.test(value)) return "email";
  const digits = value.replace(/[\s().-]/g, "");
  if (/^\+?\d{8,15}$/.test(digits)) return "phone";
  return null;
}

/** Normalised contact: lower-case email, or the phone number without spaces/dashes. */
export function normaliseContact(raw: string): string {
  const value = raw.trim();
  return contactKind(value) === "email" ? value.toLowerCase() : value.replace(/[\s().-]/g, "");
}

export const MIN_PASSWORD = 8;

export interface SignUpInput {
  name: string;
  contact: string;
  password: string;
  acceptedTerms: boolean;
}

export type SignUpField = "name" | "contact" | "password" | "terms";

/** Fields that are not valid yet, in screen order (so the first one can take focus). */
export function signUpErrors(input: SignUpInput): SignUpField[] {
  const errors: SignUpField[] = [];
  if (input.name.trim().length < 2) errors.push("name");
  if (!contactKind(input.contact)) errors.push("contact");
  if (input.password.length < MIN_PASSWORD) errors.push("password");
  if (!input.acceptedTerms) errors.push("terms");
  return errors;
}

export function logInErrors(input: Pick<SignUpInput, "contact" | "password">): Exclude<SignUpField, "name" | "terms">[] {
  const errors: Exclude<SignUpField, "name" | "terms">[] = [];
  if (!contactKind(input.contact)) errors.push("contact");
  if (input.password.length === 0) errors.push("password");
  return errors;
}

/** "Yassine Alaoui" → "Yassine". */
export function firstName(name: string): string {
  return name.trim().split(/\s+/)[0] ?? "";
}

/** A 6-digit code is exactly six digits. */
export function isCompleteCode(code: string): boolean {
  return /^\d{6}$/.test(code);
}

/** "0:42" for 42 seconds. */
export function formatCountdown(seconds: number): string {
  const s = Math.max(0, Math.ceil(seconds));
  return `${Math.floor(s / 60)}:${String(s % 60).padStart(2, "0")}`;
}

/** Forwarding address from the account name: "Yassine Alaoui" → "yassine.alaoui@receipts.fortis.ma". */
export function forwardingAddressFor(name: string): string {
  const local = name
    .normalize("NFKD")
    .replace(/[̀-ͯ]/g, "")
    .toLowerCase()
    .replace(/[^a-z0-9]+/g, ".")
    .replace(/^\.+|\.+$/g, "");
  return `${local || "me"}@receipts.fortis.ma`;
}
