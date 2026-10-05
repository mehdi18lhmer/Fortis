"use client";

import { useRef } from "react";
import { plans, plansIntro, type CardFinish } from "@/content/site";
import { gsap, prefersReducedMotion, useGSAP } from "@/lib/gsap";
import { CardArt } from "./CardArt";
import styles from "./Plans.module.css";

// Back to front: metal, black, navy.
const STACK: { finish: CardFinish; open: { x: number; y: number; r: number } }[] = [
  { finish: "metal", open: { x: 70, y: -120, r: -16 } },
  { finish: "black", open: { x: 35, y: -60, r: -8 } },
  { finish: "navy", open: { x: 0, y: 0, r: 0 } },
];

// 3D tilt: the card leans toward the cursor (max ±14°) and a shine follows it.
function onTilt(e: React.PointerEvent<HTMLElement>) {
  const el = e.currentTarget;
  const r = el.getBoundingClientRect();
  const x = (e.clientX - r.left) / r.width - 0.5;
  const y = (e.clientY - r.top) / r.height - 0.5;
  el.style.setProperty("--ry", `${x * 28}deg`);
  el.style.setProperty("--rx", `${-y * 22}deg`);
  el.style.setProperty("--gx", `${(x + 0.5) * 100}%`);
  el.style.setProperty("--gy", `${(y + 0.5) * 100}%`);
  el.style.setProperty("--shine", "1");
}

function onTiltEnd(e: React.PointerEvent<HTMLElement>) {
  const el = e.currentTarget;
  el.style.setProperty("--ry", "0deg");
  el.style.setProperty("--rx", "0deg");
  el.style.setProperty("--shine", "0");
}

export function Plans() {
  const root = useRef<HTMLElement>(null);

  // The card stack is static (fanned, fixed 3D pose); only the plan boxes fade in once.
  useGSAP(
    () => {
      if (prefersReducedMotion()) return;
      gsap.from(`.${styles.plan}`, {
        y: 60,
        opacity: 0,
        stagger: 0.08,
        duration: 0.8,
        ease: "power3.out",
        scrollTrigger: { trigger: `.${styles.grid}`, start: "top 85%", once: true },
      });
    },
    { scope: root },
  );

  const [t1, t2, accent, t3] = plansIntro.title;

  return (
    <section ref={root} className={`band ${styles.plans}`} id="plans" aria-labelledby="plans-title">
      <div className="wrap">
        <div className={styles.intro}>
          <div className={styles.copy}>
            <h2 id="plans-title" className={styles.title}>
              {t1}
              <br />
              {t2}
              <span className={styles.accent}>{accent}</span>
              {t3}
            </h2>
            <p className={styles.lead}>{plansIntro.lead}</p>
            <a className={`btn btn-ink ${styles.cta}`} href="#plans">
              {plansIntro.cta} <span aria-hidden="true">→</span>
            </a>
          </div>
          <div className={styles.stage}>
            <div className={styles.stack}>
              {STACK.map((c) => (
                <div
                  key={c.finish}
                  className={styles.stackCard}
                  style={{ transform: `translate(${c.open.x}px, ${c.open.y}px) rotate(${c.open.r}deg)` }}
                >
                  <CardArt finish={c.finish} />
                </div>
              ))}
            </div>
          </div>
        </div>

        <div className={styles.grid}>
          {plans.map((plan) => (
            <a
              key={plan.name}
              className={`${styles.plan} ${plan.featured ? styles.featured : ""}`}
              href="#plans"
              onPointerMove={onTilt}
              onPointerLeave={onTiltEnd}
            >
              <div className={styles.tiltStage}>
                <div className={styles.tilt}>
                  <CardArt finish={plan.finish} className={styles.planCard} />
                  <span className={styles.shine} aria-hidden="true" />
                </div>
              </div>
              <h3>{plan.name}</h3>
              <span className={styles.tagline}>{plan.tagline}</span>
              <span className={`${styles.price} num`}>{plan.price}</span>
              <p>{plan.text}</p>
              <span className={styles.arrow} aria-hidden="true">
                →
              </span>
            </a>
          ))}
        </div>
      </div>
    </section>
  );
}
