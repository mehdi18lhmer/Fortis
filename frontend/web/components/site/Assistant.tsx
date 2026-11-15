"use client";

import { Fragment, useRef, type ReactNode } from "react";
import { assistant } from "@/content/site";
import { gsap, prefersReducedMotion, ScrollTrigger, useGSAP } from "@/lib/gsap";
import { FortisMark } from "./FortisMark";
import { Statement } from "./Statement";
import styles from "./Assistant.module.css";

const SPARK = [60, 80, 95, 70, 52];

// The whole conversation is in Darija (Latin script, the way people text in Morocco).
// AI prepares, the customer confirms (ARCHITECTURE.md §8.1): the last reply asks for Face ID.
const CHAT: { from: "me" | "bot"; content: ReactNode; spark?: boolean; confirm?: string }[] = [
  { from: "me", content: "Ch7al sreft f l9hwa had chher?" },
  {
    from: "bot",
    content: (
      <>
        Sreft <b>412 DH</b> f l9hawi f chtenber, 17 merra. Ya3ni <b>18% 9el</b> mn ghocht.
      </>
    ),
    spark: true,
  },
  { from: "me", content: "Sift 500 DH l Yassine" },
  {
    from: "bot",
    content: (
      <>
        Safi, wajda: <b>500 DH</b> l Yassine B. Akked bach nsiftha.
      </>
    ),
    confirm: "Akked b Face ID",
  },
];

function StatusIcons() {
  return (
    <span className={styles.statusIcons} aria-hidden="true">
      <svg viewBox="0 0 18 12" width="18" height="12">
        <rect x="0" y="8" width="3" height="4" rx="1" />
        <rect x="5" y="5.5" width="3" height="6.5" rx="1" />
        <rect x="10" y="3" width="3" height="9" rx="1" />
        <rect x="15" y="0" width="3" height="12" rx="1" />
      </svg>
      <svg viewBox="0 0 16 12" width="16" height="12">
        <path d="M8 11.5l2.2-2.6a3.4 3.4 0 0 0-4.4 0zM3.3 6.3l1.5 1.7a5 5 0 0 1 6.4 0l1.5-1.7a7.3 7.3 0 0 0-9.4 0zM.5 3.3L2 5a9.2 9.2 0 0 1 12 0l1.5-1.7a11.5 11.5 0 0 0-15 0z" />
      </svg>
      <span className={styles.battery}>
        <i />
      </span>
    </span>
  );
}

function FaceIdIcon() {
  return (
    <svg viewBox="0 0 24 24" width="16" height="16" aria-hidden="true">
      <path d="M4 8V6a2 2 0 0 1 2-2h2M16 4h2a2 2 0 0 1 2 2v2M20 16v2a2 2 0 0 1-2 2h-2M8 20H6a2 2 0 0 1-2-2v-2M9 9.5v1M15 9.5v1M12 9.5v3.5h-1M9.5 16c1.4 1 3.6 1 5 0" />
    </svg>
  );
}

export function Assistant() {
  const root = useRef<HTMLDivElement>(null);
  const device = useRef<HTMLDivElement>(null);

  useGSAP(
    () => {
      if (prefersReducedMotion() || !device.current) return;
      // Phone rises and turns toward the reader as it scrolls in.
      gsap.fromTo(
        device.current,
        { y: 160, rotateY: -24, rotateX: 10, scale: 0.92, opacity: 0.3 },
        {
          y: 0,
          rotateY: -9,
          rotateX: 3,
          scale: 1,
          opacity: 1,
          ease: "none",
          scrollTrigger: { trigger: device.current, start: "top bottom", end: "center 60%", scrub: 0.6 },
        },
      );

      const msgs = gsap.utils.toArray<HTMLElement>(`.${styles.msg}`, device.current);
      const typers = gsap.utils.toArray<HTMLElement>(`.${styles.typing}`, device.current);
      gsap.set(msgs, { display: "none" });

      const tl = gsap.timeline({ paused: true });
      const pop = (el: HTMLElement) =>
        tl.set(el, { display: "block" }).fromTo(el, { opacity: 0, y: 14, scale: 0.94 }, { opacity: 1, y: 0, scale: 1, duration: 0.4, ease: "back.out(1.8)" });
      const type = (el: HTMLElement) => tl.set(el, { display: "flex" }).to({}, { duration: 0.9 }).set(el, { display: "none" });

      let bot = 0;
      msgs.forEach((m, i) => {
        if (CHAT[i]?.from === "bot") type(typers[bot++]!);
        pop(m);
        if (CHAT[i]?.spark) {
          tl.from(m.querySelectorAll(`.${styles.spark} i`), { scaleY: 0, transformOrigin: "50% 100%", stagger: 0.07, duration: 0.4, ease: "power2.out" });
          tl.to({}, { duration: 0.5 });
        }
        if (CHAT[i]?.confirm) {
          tl.from(m.querySelector(`.${styles.confirm}`), { y: 8, opacity: 0, duration: 0.35, ease: "power2.out" });
        }
      });

      ScrollTrigger.create({ trigger: device.current, start: "top 55%", once: true, onEnter: () => void tl.play() });
    },
    { scope: root },
  );

  return (
    <section className="band band-dark">
      <div ref={root} className={`wrap ${styles.grid}`}>
        <Statement tone="dark" align="start" title={assistant.title} body={assistant.body} cta={{ label: assistant.cta, href: "#plans", variant: "white" }} />
        <div className={styles.stage}>
          <div ref={device} className={styles.device} role="img" aria-label="Phone showing a chat in Darija with the Fortis assistant">
            <span className={`${styles.key} ${styles.action}`} />
            <span className={`${styles.key} ${styles.volUp}`} />
            <span className={`${styles.key} ${styles.volDown}`} />
            <span className={`${styles.key} ${styles.power}`} />
            <div className={styles.screen}>
              <div className={styles.status} aria-hidden="true">
                <span className={styles.time}>9:41</span>
                <span className={styles.island} />
                <StatusIcons />
              </div>
              <div className={styles.appbar} aria-hidden="true">
                <span className={styles.avatar}>
                  <FortisMark stem="#ffffff" leaf="#8fb4ff" className={styles.avatarMark} />
                </span>
                <span className={styles.who}>
                  <b>Fortis AI</b>
                  <em>Kayjaweb b Darija</em>
                </span>
              </div>
              <div className={styles.thread} lang="ary-Latn">
                {CHAT.map((m, i) => (
                  <Fragment key={i}>
                    {m.from === "bot" && (
                      <div className={styles.typing}>
                        <i />
                        <i />
                        <i />
                      </div>
                    )}
                    <div className={`${styles.msg} ${m.from === "me" ? styles.me : styles.bot}`}>
                      {m.content}
                      {m.spark && (
                        <div className={styles.spark} aria-hidden="true">
                          {SPARK.map((h, j) => (
                            <i key={j} className={j === SPARK.length - 1 ? styles.hi : undefined} style={{ height: `${h}%` }} />
                          ))}
                        </div>
                      )}
                      {m.confirm && (
                        <span className={styles.confirm}>
                          <FaceIdIcon />
                          {m.confirm}
                        </span>
                      )}
                    </div>
                  </Fragment>
                ))}
              </div>
              <div className={styles.composer} aria-hidden="true">
                <span lang="ary-Latn">Kteb ay so2al…</span>
                <span className={styles.send}>
                  <svg viewBox="0 0 24 24" width="14" height="14">
                    <path d="M12 19V5M5 12l7-7 7 7" />
                  </svg>
                </span>
              </div>
              <span className={styles.homeBar} aria-hidden="true" />
              <span className={styles.glare} aria-hidden="true" />
            </div>
          </div>
        </div>
      </div>
    </section>
  );
}
