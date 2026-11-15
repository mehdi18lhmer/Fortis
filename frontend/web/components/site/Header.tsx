"use client";

import { useEffect, useRef, useState } from "react";
import { nav } from "@/content/site";
import { Logo } from "./Logo";
import styles from "./Header.module.css";

export function Header() {
  // "top": sits on the hero. "hidden": scrolled past it. "peek": slides back in while scrolling up.
  const [mode, setMode] = useState<"top" | "hidden" | "peek">("top");
  const [menuOpen, setMenuOpen] = useState(false);
  const burgerRef = useRef<HTMLButtonElement>(null);
  const closeRef = useRef<HTMLButtonElement>(null);

  useEffect(() => {
    let lastY = window.scrollY;
    const onScroll = () => {
      const y = window.scrollY;
      const heroEnd = window.innerHeight * 0.6;
      if (y < heroEnd) setMode("top");
      else if (y < lastY - 4) setMode("peek");
      else if (y > lastY + 4) setMode("hidden");
      lastY = y;
    };
    onScroll();
    window.addEventListener("scroll", onScroll, { passive: true });
    return () => window.removeEventListener("scroll", onScroll);
  }, []);

  useEffect(() => {
    if (!menuOpen) return;
    const previous = document.body.style.overflow;
    document.body.style.overflow = "hidden";
    closeRef.current?.focus();
    const onKey = (e: KeyboardEvent) => e.key === "Escape" && setMenuOpen(false);
    window.addEventListener("keydown", onKey);
    return () => {
      document.body.style.overflow = previous;
      window.removeEventListener("keydown", onKey);
      burgerRef.current?.focus();
    };
  }, [menuOpen]);

  return (
    <>
      <header className={`${styles.header} ${styles[mode]}`}>
        <div className={styles.inner}>
          <Logo />
          <nav className={styles.nav} aria-label="Main">
            {nav.map((item) => (
              <a key={item.href} href={item.href}>
                {item.label}
              </a>
            ))}
          </nav>
          <div className={styles.right}>
            <span className={styles.lang} aria-label="Language: English (also French and Arabic)">
              EN
              <svg viewBox="0 0 10 10" aria-hidden="true">
                <path d="M2 3.5l3 3 3-3" />
              </svg>
            </span>
            <a className={`btn ${styles.login}`} href="#plans">
              Log in
            </a>
            <a className={`btn ${styles.signup}`} href="#plans">
              Open account
            </a>
            <button
              ref={burgerRef}
              className={styles.burger}
              aria-label="Open menu"
              aria-expanded={menuOpen}
              aria-controls="mobile-menu"
              onClick={() => setMenuOpen(true)}
            >
              <svg width="22" height="22" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2" aria-hidden="true">
                <path d="M4 7h16M4 12h16M4 17h16" />
              </svg>
            </button>
          </div>
        </div>
      </header>
      <div id="mobile-menu" className={styles.menu} hidden={!menuOpen} role="dialog" aria-modal="true" aria-label="Menu">
        <button ref={closeRef} className={styles.close} aria-label="Close menu" onClick={() => setMenuOpen(false)}>
          ×
        </button>
        {[...nav, { href: "#plans", label: "Open account" }].map((item) => (
          <a key={item.label} href={item.href} onClick={() => setMenuOpen(false)}>
            {item.label}
          </a>
        ))}
      </div>
    </>
  );
}
