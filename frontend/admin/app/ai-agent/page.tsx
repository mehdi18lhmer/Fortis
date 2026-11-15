// Admin Operations AI Agent interface — ARCHITECTURE.md §8.8.
// Copilot only: it explains and recommends; humans act through the normal workflows.
export default function Page() {
  return (
    <main style={{ padding: 32, maxWidth: 720 }}>
      <h1>Admin Operations AI Agent</h1>
      <p>
        Ask about a customer, KYC case, fraud alert, or support history. The agent explains and recommends next
        steps. It cannot approve KYC, unblock transfers, override fraud decisions, or edit audit logs.
      </p>
      <p style={{ color: "#666" }}>Example: “Why can customer FT-18931 not send money?”</p>
      {/* TODO: chat UI wired to @fortis/ai-admin-agent */}
    </main>
  );
}
