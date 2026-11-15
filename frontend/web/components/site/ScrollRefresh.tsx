"use client";

import { useEffect } from "react";
import { ScrollTrigger } from "@/lib/gsap";

/**
 * Keeps scroll animations in sync with the real layout. Pinned sections (Hero, Cards)
 * measure their start/end once; if anything above them changes height later — web fonts,
 * images, content updates — those measurements go stale and sections overlap. So we
 * re-measure whenever the page height changes.
 */
export function ScrollRefresh() {
  useEffect(() => {
    let cancelled = false;
    let timer: ReturnType<typeof setTimeout> | undefined;
    let lastHeight = document.body.scrollHeight;

    const refresh = () => {
      clearTimeout(timer);
      timer = setTimeout(() => {
        if (!cancelled) ScrollTrigger.refresh();
      }, 150);
    };

    document.fonts?.ready.then(refresh);
    window.addEventListener("load", refresh);

    // Pin spacers change the body height too, so only react to real content changes in <main>.
    const main = document.getElementById("main");
    const observer = new ResizeObserver(() => {
      const height = document.body.scrollHeight;
      if (Math.abs(height - lastHeight) > 1) {
        lastHeight = height;
        refresh();
      }
    });
    if (main) observer.observe(main);

    // Smooth scrolling for in-page links only (#cards, #plans…). CSS scroll-behavior: smooth
    // would also animate ScrollTrigger's own re-measuring and make the page jump.
    const onClick = (e: MouseEvent) => {
      const link = (e.target as Element | null)?.closest?.('a[href^="#"]');
      const id = link?.getAttribute("href")?.slice(1);
      const target = id ? document.getElementById(id) : null;
      if (!target) return;
      e.preventDefault();
      const reduce = window.matchMedia("(prefers-reduced-motion: reduce)").matches;
      target.scrollIntoView({ behavior: reduce ? "auto" : "smooth" });
      history.replaceState(null, "", `#${id}`);
    };
    document.addEventListener("click", onClick);

    return () => {
      cancelled = true;
      clearTimeout(timer);
      observer.disconnect();
      document.removeEventListener("click", onClick);
      window.removeEventListener("load", refresh);
    };
  }, []);
  return null;
}
