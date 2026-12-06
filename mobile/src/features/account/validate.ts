// Email account form checks. Credentials and verification are handled by Auth0.

const EMAIL = /^[^\s@]+@[^\s@]+\.[^\s@]{2,}$/;

export type EmailAuthField = "email" | "terms";

export interface EmailAuthInput {
  email: string;
  mode: "signup" | "login";
  acceptedTerms: boolean;
}

/** Fields that are invalid, in screen order. */
export function emailAuthErrors(input: EmailAuthInput): EmailAuthField[] {
  const errors: EmailAuthField[] = [];
  if (!EMAIL.test(input.email.trim())) errors.push("email");
  if (input.mode === "signup" && !input.acceptedTerms) errors.push("terms");
  return errors;
}

/** "Yassine Alaoui" → "Yassine". */
export function firstName(name: string): string {
  return name.trim().split(/\s+/)[0] ?? "";
}
