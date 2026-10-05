"use client";

import { useRef, type ReactNode } from "react";
import { gsap, prefersReducedMotion, useGSAP } from "@/lib/gsap";
import styles from "./Statement.module.css";

interface StatementProps {
  title: ReactNode;
  body?: ReactNode;
  fine?: ReactNode;
  cta?: { label: string; href: string; variant: "dark" | "white" };
  tone: "light" | "dark";
  align?: "center" | "start";
  as?: "h1" | "h2";
}

/** Centered headline block used by every band; rises in as it scrolls into view. */
export function Statement({ title, body, fine, cta, tone, align = "center", as: Heading = "h2" }: StatementProps) {
  const ref = useRef<HTMLDivElement>(null);

  useGSAP(
    () => {
      if (prefersReducedMotion() || !ref.current) return;
      // Plays once when the block scrolls into view, so nothing is left offset mid-scroll.
      gsap.from(ref.current.children, {
        y: 40,
        opacity: 0,
        stagger: 0.08,
        duration: 0.8,
        ease: "power3.out",
        scrollTrigger: { trigger: ref.current, start: "top 85%", once: true },
      });
    },
    { scope: ref },
  );

  return (
    <div ref={ref} className={`${styles.statement} ${styles[tone]} ${align === "start" ? styles.start : ""}`}>
      <Heading className={styles.title}>{title}</Heading>
      {body && <p className={styles.body}>{body}</p>}
      {fine && <p className={styles.fine}>{fine}</p>}
      {cta && (
        // The wrapper is what animates: .btn has its own CSS transform transition (hover lift),
        // which fights GSAP and left the button stuck 50px low.
        <div className={styles.cta}>
          <a className={`btn ${cta.variant === "dark" ? "btn-dark" : "btn-white"}`} href={cta.href}>
            {cta.label}
          </a>
        </div>
      )}
    </div>
  );
}
