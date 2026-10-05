"use client";

import { useRef } from "react";
import { facts } from "@/content/site";
import { gsap, prefersReducedMotion, ScrollTrigger, useGSAP } from "@/lib/gsap";
import styles from "./Trust.module.css";

export function Trust() {
  const root = useRef<HTMLDivElement>(null);

  useGSAP(
    () => {
      if (prefersReducedMotion() || !root.current) return;
      gsap.from(`.${styles.fact}`, {
        y: 40,
        opacity: 0,
        stagger: 0.12,
        duration: 0.8,
        ease: "power3.out",
        scrollTrigger: { trigger: root.current, start: "top 85%" },
      });
      // Count-ups: 60 → 5 min, 250 → 0 DH.
      gsap.utils.toArray<HTMLElement>("[data-count]", root.current).forEach((el) => {
        const state = { v: Number(el.dataset.from) };
        el.textContent = String(state.v);
        ScrollTrigger.create({
          trigger: el,
          start: "top 90%",
          once: true,
          onEnter: () =>
            gsap.to(state, {
              v: Number(el.dataset.count),
              duration: 1.6,
              ease: "power3.out",
              onUpdate: () => {
                el.textContent = String(Math.round(state.v));
              },
            }),
        });
      });
    },
    { scope: root },
  );

  return (
    <section className={styles.trust}>
      <div ref={root} className="wrap">
        <h2 className={styles.heading}>Made for everyday life in Morocco, and for Moroccans abroad</h2>
        <div className={styles.facts}>
          {facts.map((fact) => (
            <div key={fact.text} className={styles.fact}>
              <span className={styles.big}>
                {"label" in fact ? (
                  fact.label
                ) : (
                  <>
                    <span className="num" data-count={fact.to} data-from={fact.from}>
                      {fact.to}
                    </span>{" "}
                    {fact.unit}
                  </>
                )}
              </span>
              <p>{fact.text}</p>
            </div>
          ))}
        </div>
      </div>
    </section>
  );
}
