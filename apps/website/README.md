# Fortis website

This folder contains the complete existing Fortis landing page. It is a static French-language website built with HTML, CSS, JavaScript and GSAP. It has only been relocated; its design and behavior are unchanged.

## Files

```text
website/
  README.md
  dist/
    index.html          Landing-page content
    assets/
      site.css          Styles and responsive layouts
      main.js           Menu, tabs and GSAP animations
      favicon.svg       Fortis icon
      photos/           All images used by the website
  reference-images/     Original supplied images, outside the deployed site
```

`dist/` is the existing website source and deployable static directory. There is no package manager, framework build step or second copy of the site.

The supplied `IMG_0838.JPG` is retained as an original reference file; this relocation does not add it to the rendered website. The platform architecture diagram remains at the repository root because it describes all Fortis applications.

## Preview

From the repository root:

```sh
python3 -m http.server 8000 --directory apps/website/dist
```

Open `http://localhost:8000`. Serve this directory as the site root because stylesheet, script and photo URLs start with `/assets/`.

GSAP, ScrollTrigger and the existing web fonts load from their original CDNs. No dependencies need to be installed for this static site.

## Hosting

The repository-level [hosting configuration](../../.openai/hosting.json) points to `apps/website/dist`. The hosting project identifier is unchanged. No remote deployment is triggered by the local preview command.

## Scope

This is an existing front-end concept, not a connected banking product. The app, portal and service folders elsewhere in the repository remain architecture documentation only.
