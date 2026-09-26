# Fortis website

A responsive, French-language concept landing page for Fortis. The financial dashboard and figures shown on the page are illustrative mock data.

## Open the project

Open the fortis-website folder in VS Code, WebStorm, or another editor. The page is static:

- dist/index.html — page content and interface mockups
- dist/assets/site.css — visual design and responsive layouts
- dist/assets/main.js — navigation and GSAP animations
- dist/assets/favicon.svg — Fortis icon
- .openai/hosting.json — configuration for the hosted Site

To preview locally, run a static server from the project folder, for example:

    python3 -m http.server 8000 --directory dist

Then visit http://localhost:8000.

GSAP ScrollTrigger and the Manrope/DM Sans web fonts load from CDNs, so those effects and fonts need an internet connection. The site content remains readable if a CDN is unavailable.

## Notes

This is a front-end concept, not a connected banking product. It does not process payments or connect to accounts.
# Fortis
