import Link from "next/link";

// Admin Portal — ARCHITECTURE.md §4.3.
const SECTIONS = [
  ["/customers", "Customer lookup"],
  ["/kyc", "KYC review"],
  ["/support", "Support cases"],
  ["/fraud", "Fraud investigations"],
  ["/audit", "Audit log"],
  ["/ai-agent", "Admin Operations AI Agent"],
] as const;

export default function Home() {
  return (
    <main style={{ padding: 32 }}>
      <h1>Fortis Admin Portal</h1>
      <ul>
        {SECTIONS.map(([href, label]) => (
          <li key={href}>
            <Link href={href}>{label}</Link>
          </li>
        ))}
      </ul>
    </main>
  );
}
