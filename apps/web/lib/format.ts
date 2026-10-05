// Moroccan / French number style: "12 480" and "5 425,00".
// Hand-rolled (not toLocaleString) so server and client render the same characters.

const group = (digits: string) => digits.replace(/\B(?=(\d{3})+(?!\d))/g, " ");

export function formatInt(n: number): string {
  const sign = n < 0 ? "−" : "";
  return sign + group(String(Math.round(Math.abs(n))));
}

export function formatDecimal(n: number, decimals = 2): string {
  const sign = n < 0 ? "−" : "";
  const [int, frac] = Math.abs(n).toFixed(decimals).split(".");
  return `${sign}${group(int ?? "0")}${frac ? `,${frac}` : ""}`;
}

/** Parses "1 000,50" or "1000.50". Returns NaN for anything else. */
export function parseAmount(input: string): number {
  const cleaned = input.replace(/[\s  ]/g, "").replace(",", ".");
  return /^\d*\.?\d*$/.test(cleaned) && cleaned !== "" && cleaned !== "." ? Number(cleaned) : Number.NaN;
}
