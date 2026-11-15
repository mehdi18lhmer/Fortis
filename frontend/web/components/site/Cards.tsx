"use client";

import Image from "next/image";
import { useRef, useState } from "react";
import { photos } from "@/content/photos";
import { cards, type CardMode } from "@/content/site";
import { clamp01, gsap, prefersReducedMotion, ScrollTrigger, useGSAP } from "@/lib/gsap";
import { FortisMark } from "./FortisMark";
import { Statement } from "./Statement";
import styles from "./Cards.module.css";

// Fan positions for slots 0, 1, 2 (centre card on top).
const FAN = [
  { x: -150, r: -10, y: 20, z: 1 },
  { x: 0, r: 0, y: -10, z: 3 },
  { x: 150, r: 10, y: 20, z: 2 },
] as const;

const MODES: { mode: CardMode; label: string }[] = [
  { mode: "physical", label: "Physical cards" },
  { mode: "virtual", label: "Virtual cards" },
];

export function Cards() {
  const [mode, setModeState] = useState<CardMode>("physical");
  const section = useRef<HTMLElement>(null);
  const stage = useRef<HTMLDivElement>(null);
  const cardEls = useRef<(HTMLDivElement | null)[]>([]);
  const modeRef = useRef<CardMode>("physical");
  const spread = useRef(1); // 0 = stacked in 3D, 1 = fanned out
  const userPicked = useRef(false);

  // Positions are written straight to the DOM: this runs on every scroll frame.
  const layout = () => {
    const k = window.innerWidth < 640 ? 0.45 : 1;
    const s = spread.current;
    cards.items.forEach((card, i) => {
      const el = cardEls.current[i];
      if (!el) return;
      if (card.mode !== modeRef.current) {
        el.style.opacity = "0";
        el.style.zIndex = "0";
        el.style.transform = "translate(-50%,-50%) translateY(140px) scale(.8)";
        el.setAttribute("aria-hidden", "true");
        return;
      }
      const f = FAN[card.slot];
      el.style.opacity = "1";
      el.style.zIndex = String(f.z);
      el.removeAttribute("aria-hidden");
      el.style.transform = `translate(-50%,-50%) translate(${f.x * k * s}px,${f.y * s}px) rotate(${f.r * s}deg) rotateX(${22 * (1 - s)}deg) rotateY(${-26 * (1 - s)}deg)`;
    });
  };

  // animate: glide the cards with a CSS transition (clicks). Scroll-driven updates stay instant,
  // otherwise the cards trail behind the scrollbar.
  const glideTimer = useRef<ReturnType<typeof setTimeout> | undefined>(undefined);
  const setMode = (m: CardMode, animate = false) => {
    modeRef.current = m;
    setModeState(m);
    if (animate && stage.current) {
      stage.current.classList.add(styles.animating!);
      clearTimeout(glideTimer.current);
      glideTimer.current = setTimeout(() => stage.current?.classList.remove(styles.animating!), 650);
    }
    layout();
  };

  useGSAP(
    () => {
      layout();
      const onResize = () => layout();
      window.addEventListener("resize", onResize);
      if (prefersReducedMotion()) return () => window.removeEventListener("resize", onResize);

      gsap.to(stage.current, { y: -10, duration: 2.4, yoyo: true, repeat: -1, ease: "sine.inOut" });
      const fanEase = gsap.parseEase("power2.out");
      const mm = gsap.matchMedia();

      // Desktop: pin the section, fan the cards out, then switch to virtual cards.
      mm.add("(min-width: 768px) and (min-height: 640px)", () => {
        const sec = section.current!;
        spread.current = 0;
        layout();
        const st = ScrollTrigger.create({
          trigger: sec,
          pin: true,
          anticipatePin: 1,
          start: () => (sec.offsetHeight > window.innerHeight ? "bottom bottom" : "top top"),
          end: "+=120%",
          onUpdate: (self) => {
            spread.current = fanEase(clamp01(self.progress / 0.45));
            if (!userPicked.current) {
              const next: CardMode = self.progress > 0.62 ? "virtual" : "physical";
              if (next !== modeRef.current) setMode(next, true);
            }
            layout();
          },
        });
        return () => {
          st.kill();
          spread.current = 1;
          layout();
        };
      });

      // Mobile / short screens: fan out once when the stage comes into view (not tied to scroll).
      mm.add("(max-width: 767px), (max-height: 639px)", () => {
        const state = { s: 0 };
        spread.current = 0;
        layout();
        const tween = gsap.to(state, {
          s: 1,
          duration: 1,
          ease: "power2.out",
          paused: true,
          onUpdate: () => {
            spread.current = state.s;
            layout();
          },
        });
        const st = ScrollTrigger.create({ trigger: stage.current, start: "top 80%", once: true, onEnter: () => void tween.play() });
        return () => {
          st.kill();
          tween.kill();
          spread.current = 1;
          layout();
        };
      });

      return () => window.removeEventListener("resize", onResize);
    },
    { scope: section },
  );

  return (
    <section ref={section} className={`band band-dark ${styles.section}`} id="cards">
      <div className={styles.backdrop} aria-hidden="true">
        <Image
          src={photos.cardsContactless.src}
          alt=""
          fill
          quality={85}
          sizes="100vw"
          placeholder="blur"
          style={{ objectFit: "cover", objectPosition: photos.cardsContactless.position }}
        />
      </div>
      <div className={styles.shade} aria-hidden="true" />
      <div className={`wrap ${styles.inner}`}>
        <Statement tone="dark" title={cards.title} body={cards.body} fine={cards.fine} cta={{ label: cards.cta, href: "#plans", variant: "white" }} />
        <div ref={stage} className={styles.stage}>
          {cards.items.map((card, i) => (
            <div
              key={card.last4}
              ref={(el) => {
                cardEls.current[i] = el;
              }}
              className={`${styles.card} ${styles[card.style]}`}
              data-mode={card.mode}
              role="img"
              aria-label={`Fortis ${card.type} card ending ${card.last4}, ${card.label}`}
            >
              <div className={styles.row}>
                <span className={styles.brand}>
                  <FortisMark stem="currentColor" className={styles.brandMark} />
                  Fortis
                </span>
                <span className={styles.type}>{card.type}</span>
              </div>
              <span className={card.chip ? styles.emv : undefined} />
              <div className={styles.row}>
                <span className={styles.pan}>•••• {card.last4}</span>
                <span className={styles.type}>{card.label}</span>
              </div>
            </div>
          ))}
        </div>
        <div className={styles.toggle} role="tablist" aria-label="Card type">
          {MODES.map((m) => (
            <button
              key={m.mode}
              className={styles.tab}
              role="tab"
              aria-selected={mode === m.mode}
              onClick={() => {
                userPicked.current = true;
                setMode(m.mode, true);
              }}
            >
              {m.label}
            </button>
          ))}
        </div>
      </div>
    </section>
  );
}
