"use client";

import { useRef, useState } from "react";
import { transfers } from "@/content/site";
import { formatDecimal, parseAmount } from "@/lib/format";
import { gsap, prefersReducedMotion, ScrollTrigger, useGSAP } from "@/lib/gsap";
import { Statement } from "./Statement";
import styles from "./Transfers.module.css";

const MAX_INPUT = 12;

export function Transfers() {
  const [input, setInput] = useState(transfers.defaultAmount);
  const root = useRef<HTMLDivElement>(null);
  const output = useRef<HTMLDivElement>(null);
  const countUp = useRef<gsap.core.Tween | null>(null);

  const eur = parseAmount(input);
  const mad = Number.isFinite(eur) ? formatDecimal(eur * transfers.rate) : "—";

  useGSAP(
    () => {
      if (prefersReducedMotion()) return;
      gsap.from(`.${styles.calc}`, {
        y: 90,
        scale: 0.94,
        opacity: 0,
        ease: "power2.out",
        scrollTrigger: { trigger: `.${styles.calc}`, start: "top 98%", end: "top 66%", scrub: 0.6 },
      });
      ScrollTrigger.create({
        trigger: `.${styles.calc}`,
        start: "top 75%",
        once: true,
        onEnter: () => {
          const target = parseAmount(transfers.defaultAmount);
          const state = { v: 0 };
          countUp.current = gsap.to(state, {
            v: target,
            duration: 1.3,
            ease: "power3.out",
            onUpdate: () => {
              if (output.current) output.current.textContent = formatDecimal(state.v * transfers.rate);
            },
          });
        },
      });
    },
    { scope: root },
  );

  return (
    <section className="band band-dark" id="transfers">
      <div ref={root} className="wrap">
        <Statement tone="dark" title={transfers.title} body={transfers.body} fine={transfers.fine} />
        <div className={styles.calc}>
          <div className={styles.row}>
            <div className={styles.field}>
              <label htmlFor="send-eur">You send</label>
              <input
                id="send-eur"
                className="num"
                inputMode="decimal"
                autoComplete="off"
                maxLength={MAX_INPUT}
                value={input}
                onChange={(e) => {
                  countUp.current?.kill();
                  setInput(e.target.value);
                }}
              />
            </div>
            <span className={styles.ccy}>
              <span className={`${styles.flag} ${styles.eu}`} aria-hidden="true" />
              EUR
            </span>
          </div>
          <div className={styles.row}>
            <div className={styles.field}>
              <span className={styles.label} id="receive-mad">
                They receive
              </span>
              <div ref={output} className={`${styles.out} num`} aria-labelledby="receive-mad" aria-live="polite">
                {mad}
              </div>
            </div>
            <span className={styles.ccy}>
              <span className={`${styles.flag} ${styles.ma}`} aria-hidden="true" />
              MAD
            </span>
          </div>
          <div className={styles.meta}>
            <span>
              Rate <b className="num">1 EUR = {formatDecimal(transfers.rate)} MAD</b>
            </span>
            <span>
              Fee <b>0 €</b>
            </span>
          </div>
        </div>
      </div>
    </section>
  );
}
