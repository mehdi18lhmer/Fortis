# Fortis — Web

[ARCHITECTURE.md §4.2](../../ARCHITECTURE.md) — Next.js, port 3000.

Right now this is the public landing page at `/`. Customer web banking (statements, profile, self-service) comes later.

```
pnpm --filter @fortis/web dev     # http://localhost:3000
pnpm --filter @fortis/web build
pnpm --filter @fortis/web test
```

## Structure

```
app/                 layout (fonts, metadata), page, global tokens
components/site/     one component + CSS module per landing section
content/site.ts      all copy and figures (components only render)
lib/format.ts        "12 480" / "5 425,00" number formatting
lib/gsap.ts          GSAP + ScrollTrigger setup (scroll animations)
```

Animations respect `prefers-reduced-motion`: with it on, the page renders statically.
