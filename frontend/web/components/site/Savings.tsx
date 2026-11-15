"use client";

import Image from "next/image";
import { useEffect, useRef, useState } from "react";
import { savings } from "@/content/site";
import { formatDecimal, formatInt } from "@/lib/format";
import { gsap, prefersReducedMotion, ScrollTrigger, useGSAP } from "@/lib/gsap";
import { Statement } from "./Statement";
import styles from "./Savings.module.css";

const CYCLE_MS = 3400;

export function Savings() {
  const [index, setIndex] = useState(0);
  const section = useRef<HTMLElement>(null);
  const goalCard = useRef<HTMLDivElement>(null);
  const amount = useRef<HTMLSpanElement>(null);
  const bar = useRef<HTMLElement>(null);
  const revealed = useRef(false); // goal card has scrolled into view
  const userPicked = useRef(false); // stop auto-cycling once the visitor clicks a tab

  const goal = savings.goals[index]!;
  const pct = Math.round((goal.saved / goal.target) * 100);
  const earnedToday = (goal.saved * savings.rate) / 365;

  // Count the amount up and fill the bar for goal `i`.
  const play = (i: number) => {
    const g = savings.goals[i]!;
    const target = Math.round((g.saved / g.target) * 100);
    const counter = { v: 0 };
    gsap.fromTo(goalCard.current, { y: 12, opacity: 0.4 }, { y: 0, opacity: 1, duration: 0.45, ease: "power2.out", overwrite: "auto" });
    gsap.fromTo(bar.current, { width: "0%" }, { width: `${target}%`, duration: 1, ease: "power3.out", overwrite: "auto" });
    gsap.to(counter, {
      v: g.saved,
      duration: 1,
      ease: "power3.out",
      onUpdate: () => {
        if (amount.current) amount.current.textContent = formatInt(counter.v);
      },
    });
  };
  const indexRef = useRef(index);

  useEffect(() => {
    indexRef.current = index;
    if (revealed.current && !prefersReducedMotion()) play(index);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [index]);

  useGSAP(
    () => {
      if (prefersReducedMotion() || !section.current) {
        revealed.current = true;
        return;
      }
      gsap.from(`.${styles.tab}`, {
        y: 24,
        opacity: 0,
        stagger: 0.06,
        duration: 0.6,
        ease: "power3.out",
        scrollTrigger: { trigger: `.${styles.tabs}`, start: "top 90%", once: true },
      });
      // Rises in once instead of following the scrollbar (which lagged behind the scroll).
      gsap.from(goalCard.current, {
        y: 60,
        opacity: 0,
        duration: 0.9,
        ease: "power3.out",
        scrollTrigger: { trigger: goalCard.current, start: "top 92%", once: true },
      });
      gsap.set(bar.current, { width: "0%" });
      ScrollTrigger.create({
        trigger: goalCard.current,
        start: "top 72%",
        once: true,
        onEnter: () => {
          revealed.current = true;
          play(indexRef.current);
        },
      });

      // Auto-cycle goals while the section is on screen.
      let timer: ReturnType<typeof setInterval> | undefined;
      ScrollTrigger.create({
        trigger: section.current,
        start: "top 55%",
        end: "bottom 45%",
        onToggle: (self) => {
          clearInterval(timer);
          if (self.isActive && !userPicked.current) {
            timer = setInterval(() => {
              if (userPicked.current) return clearInterval(timer);
              setIndex((i) => (i + 1) % savings.goals.length);
            }, CYCLE_MS);
          }
        },
      });
      return () => clearInterval(timer);
    },
    { scope: section },
  );

  return (
    <section ref={section} className={`band band-dark ${styles.savings}`} id="savings">
      <div className={styles.glow} aria-hidden="true" />
      <div className={`wrap ${styles.inner}`}>
        <Statement
          tone="dark"
          title={savings.title}
          body={savings.body}
          fine={savings.fine}
          cta={{ label: savings.cta, href: "#plans", variant: "white" }}
        />
        <div className={styles.tabs} role="tablist" aria-label="Savings goals">
          {savings.goals.map((g, i) => (
            <button
              key={g.tab}
              className={styles.tab}
              role="tab"
              aria-selected={i === index}
              aria-controls="savings-goal"
              onClick={() => {
                userPicked.current = true;
                setIndex(i);
              }}
            >
              {g.tab}
            </button>
          ))}
        </div>
        <div ref={goalCard} id="savings-goal" className={styles.goal} role="tabpanel" aria-live="polite">
          <div className={styles.photos}>
            {savings.goals.map((g, i) => (
              <Image
                key={g.tab}
                src={g.photo.src}
                alt={i === index ? g.photo.alt : ""}
                aria-hidden={i !== index}
                fill
                quality={85}
                sizes="(max-width: 480px) 90vw, 380px"
                placeholder="blur"
                className={`${styles.photo} ${i === index ? styles.active : ""}`}
                style={{ objectPosition: g.photo.position }}
              />
            ))}
          </div>
          <div className={styles.top}>
            <div>
              <h3>{goal.name}</h3>
              <div className={styles.meta}>
                Target {formatInt(goal.target)} DH · by {goal.by}
              </div>
            </div>
            <span className={styles.rate}>3,5% / yr</span>
          </div>
          <div className={`${styles.amt} num`}>
            <span ref={amount}>{formatInt(goal.saved)}</span> <small>DH</small>
          </div>
          <div className={styles.bar}>
            <i ref={bar} style={{ width: `${pct}%` }} />
          </div>
          <div className={styles.earn}>
            <span>{pct}% there</span>
            <span>
              Earned today <b className="num">+{formatDecimal(earnedToday)} DH</b>
            </span>
          </div>
        </div>
      </div>
    </section>
  );
}
