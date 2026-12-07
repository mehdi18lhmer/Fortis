# Fortis website

Static subscription landing page with branded app icons, phone previews, and a scroll-driven glass lens and app-gathering animation.

## Preview

From the repository root:

```sh
python3 -m http.server 9000 --directory website
```

Open http://localhost:9000/. Scroll to “Keeping track shouldn’t feel like work” to see the glass lens and branded icons gathering into the plus. The icon flow starts at the section entrance. The phone overview contains clearly labeled sample subscription data.

## Configuration

Set the `SITE` object in `index.html` before publishing download links, pricing, contact information, and legal pages. Those destinations are currently unconfigured. This page does not connect to the mobile app or backend.

There is no build step. Serve this directory on any static host. Images are local; vector app marks are embedded in the HTML. Fonts, Lenis, and QRCode are loaded from external CDNs. Reduced-motion preferences disable animation.

## Checks

Browser verification should cover desktop and mobile, the three phone-preview tabs, the glass lens halfway through its scroll, and the icon flow at the entrance and after the lens collapses.

## Vercel hosting

Production: https://fortis-website-two.vercel.app

The Vercel project is `fortis-website` in team `mehdis-projects-116a15ee`. It serves this folder directly using the included `vercel.json`, with no install or build step.

From this directory, after authenticating with Vercel:

```sh
vercel link --project fortis-website --scope mehdis-projects-116a15ee
vercel deploy --prod --scope mehdis-projects-116a15ee
```

The local `.vercel/` project link is excluded from Git. Production was deployed through the CLI; automatic GitHub deployments are not configured.
